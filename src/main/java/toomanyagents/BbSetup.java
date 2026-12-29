package toomanyagents;

import com.google.gson.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import toomanyagents.ui.Errors;
import static toomanyagents.JsonState.*;

/**
 * Keeps this game connected to the mod's own BB: installs the agent runtime once the player agrees, has BbServer start
 * it, then keeps this mod's plugin installed and current in it. All of it runs off the game thread.
 */
public final class BbSetup {
    /**
     * DOWNLOAD: the agent runtime isn't installed, and downloading it waits for the player's yes. RETRY: setup failed and
     * the player can ask again. UPDATE_MOD: a newer release of the mod has run on this computer.
     * Agents wait for the update while gameplay continues.
     */
    public enum Action { NONE, DOWNLOAD, RETRY, UPDATE_MOD }
    public record Connection(String instanceId, URI address, String pluginId, String developmentFingerprint) {}
    /**
     * Where setup is. CONSENT: the agent runtime waits for the player's yes. WAITING: another Minecraft is installing it.
     * DOWNLOADING, UNPACKING, INSTALLING: installing it, with a percentage when known. STARTING: starting BB or installing
     * the plugin. FAILED: see the action.
     */
    public enum Phase { CONSENT, WAITING, DOWNLOADING, UNPACKING, INSTALLING, STARTING, CONNECTED, FAILED }
    /** percent is 0 to 99 while a step can say, else -1. */
    public record View(String message, String address, boolean ready, boolean busy, Action action, Phase phase, int percent) {}
    private static final BbSetup INSTANCE = new BbSetup();
    public static BbSetup get() { return INSTANCE; }
    /** Where this player's downloads, consent and BB live, shared by every Minecraft on this computer. */
    public static Path home() { return BbServer.HOME; }
    public static String version() {
        return ModList.get().getModContainerById("too_many_agents").orElseThrow().getModInfo().getVersion().toString();
    }
    /** How long a failed start or installation rests before it is tried again unasked. */
    private static final long RETRY_MS = 60_000;
    /** How long BB may take to change a plugin. It does one at a time, so another game's download can be ahead. */
    private static final int PLUGIN_SECONDS = 180;
    private final Path plugins = BbServer.HOME.resolve("plugins");
    // tools/dev pins its game to the plugin instance it installed for that game.
    private final String developmentClient = System.getProperty("too_many_agents.devClient", "");
    private final String developmentPluginId = System.getProperty("too_many_agents.devPluginId", "");
    private final Path developmentStatus = FMLPaths.GAMEDIR.get().resolve("too-many-agents/development.json");
    public boolean development() { return !developmentClient.isBlank(); }
    public String pluginId() { return development() ? developmentPluginId : "tma"; }
    private String setupPath() { return "/api/v1/plugins/" + pluginId() + "/http/v1/setup"; }
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("minecraft-bb-setup").factory());
    // Setup can block for a long while, on a slow first installation for one. The game's claim on BB must not wait for it.
    private final ScheduledExecutorService lease = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("minecraft-bb-lease").factory());
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
    private volatile View view = new View("Starting BB…", "", false, true, Action.NONE, Phase.STARTING, -1);
    private Action action = Action.NONE;
    private volatile String instanceId = "";
    private volatile BbServer.Running bb;
    private long retryAt;
    /** An installation that failed may have half happened, so only the player starts another. */
    private boolean installFailed;
    /** A download that failed is only tried again when the player asks, or when Minecraft next starts. */
    private boolean downloadFailed;
    private boolean consentFailed;
    /** BB's packages were installed afresh since BB last started. */
    private boolean reinstalled;
    private Connection connection;
    private volatile boolean installing;
    private volatile AgentService agents;

    void setAgents(AgentService agents) { this.agents = agents; }
    boolean installing() { return installing; }

    private BbSetup() {
        Runtime.getRuntime().addShutdownHook(new Thread(BbServer::release, "too_many_agents-bb-release"));
        lease.scheduleWithFixedDelay(() -> {
            try { BbServer.renew(); }
            catch (IOException ignored) { /* The next one is seconds away. */ }
        }, 0, 5, TimeUnit.SECONDS);
        worker.scheduleWithFixedDelay(() -> check(false), 0, 5, TimeUnit.SECONDS);
    }

    public View view() { return view; }
    /** This game's BB, by the identity its plugin reports. Blank until the first connection. */
    public String instanceId() { return instanceId; }
    public synchronized Connection connection() {
        if (installing || connection == null) throw new IllegalStateException(view.busy()
            ? "BB isn't ready yet. Try again in a moment." : "Minecraft isn't connected to BB yet. Open Mod settings.");
        return connection;
    }
    /** The BB this game is connected to. */
    BbServer.Running running() {
        connection();
        return bb;
    }
    public synchronized boolean isCurrent(String instanceId) { return !installing && connection != null && connection.instanceId().equals(instanceId); }
    /** The player asks for setup now. */
    public void retry() {
        if (view.action() == Action.RETRY) view = new View("Trying again…", "", false, true, Action.NONE, Phase.STARTING, -1);
        worker.execute(() -> {
            if (consentFailed) saveConsent();
            else check(true);
        });
    }
    /** The player agrees to download the agent runtime, and the updates later versions of the mod need. */
    public void agree() { worker.execute(this::saveConsent); }

    private void saveConsent() {
        try { Downloads.agree(BbServer.HOME, Downloads.Part.AGENTS); }
        catch (IOException failure) {
            consentFailed = true;
            action = Action.RETRY;
            publish(reason(failure), false, false);
            return;
        }
        consentFailed = false;
        check(true);
    }

    public boolean keepRunning() { return BbServer.keepRunning(); }
    /** Whether BB outlives the game, for every game on this computer. */
    public void keepRunning(boolean keep) throws IOException { BbServer.keepRunning(keep); }

    private void check(boolean explicit) {
        if (view.action() == Action.UPDATE_MOD) return;
        String installed = "";
        action = Action.NONE;
        try {
            // A second instance can upgrade this computer while the first one is still connected.
            if (updateRequired()) return;
            if (bb == null || !healthy()) {
                if (!explicit && System.currentTimeMillis() < retryAt) return;
                // BB is gone, so nothing that reached it is connected any more.
                String message = bb == null ? "Starting BB…" : "Restarting BB…";
                bb = null;
                BbServer.unclaim();
                if (BbRuntime.installed(BbServer.HOME) == null && !download(explicit)) return;
                // Held from before its first use until the game closes, so no other game clears it away.
                Components.use(BbServer.HOME, BbRuntime.runtime(BbServer.HOME));
                Components.use(BbServer.HOME, BbRuntime.release(BbServer.HOME));
                // This release's runtime is installed, which an older release must not replace.
                Components.installed(BbServer.HOME, Downloads.Part.AGENTS, version(), BbRuntime.pins().id());
                publish(message, false, true);
                bb = start(explicit);
                reinstalled = false;
                worker.execute(this::prune);
            }
            if (development()) { connectDevelopment(); return; }
            var status = pluginStatus();
            if (status != null) installed = text(status, "pluginVersion");
            if (version().equals(installed)) { connect(status, ""); return; }
            if (!explicit && (installFailed || System.currentTimeMillis() < retryAt)) return;
            // Games in other Minecraft installations share this BB; one of them changes its plugin at a time.
            try (var channel = FileChannel.open(BbServer.HOME.resolve("server/plugin.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                status = pluginStatus();
                installed = status == null ? "" : text(status, "pluginVersion");
                if (version().equals(installed)) { connect(status, ""); return; }
                JsonObject plugin = null;
                for (var row : array(BbServer.cli(bb, "plugin", "list"), "plugins"))
                    if (text(row.getAsJsonObject(), "id").equals("tma")) plugin = row.getAsJsonObject();
                if (plugin != null) installed = text(plugin, "version");
                if (updateRequired()) return;
                if (Components.compare(installed, version()) > 0) {
                    requireUpdate("Another Minecraft installed Too Many Agents " + installed + ". Update this installation to use agents.");
                    return;
                }
                // A BB that has only just started may not have loaded its plugins yet.
                for (int attempt = 0; attempt < 20 && status == null && version().equals(installed); attempt++) {
                    Thread.sleep(500);
                    status = pluginStatus();
                }
                if (status != null && version().equals(text(status, "pluginVersion"))) { connect(status, ""); return; }
                installPlugin(plugin, status, installed);
            }
        } catch (Components.UpdateRequired newer) {
            // A newer release replaced the runtime while this game waited to install its own.
            requireUpdate(newer.getMessage());
        } catch (Exception failure) {
            if (bb == null) BbServer.unclaim();
            retryAt = System.currentTimeMillis() + RETRY_MS;
            action = Action.RETRY;
            publish(reason(failure), false, false);
        }
    }

    /**
     * Starts BB. An installation can look whole and still fail to start, with one of its packages damaged, so when the
     * player tries again BB's packages are installed afresh, once until BB starts again.
     */
    private BbServer.Running start(boolean explicit) throws Exception {
        try { return BbServer.ensure(); }
        catch (Components.UpdateRequired newer) { throw newer; }
        catch (Exception failure) {
            if (!explicit || reinstalled) throw failure;
            reinstalled = true;
            // The installed copy stays unless the fresh one is complete. If none can be made, the start's reason stands.
            try { BbRuntime.reinstallBb(BbServer.HOME, this::progress); }
            catch (IOException | RuntimeException unhelpful) {
                System.getLogger(BbSetup.class.getName()).log(System.Logger.Level.WARNING, "Could not reinstall BB", unhelpful);
                throw failure;
            }
            publish("Starting BB…", false, true);
            return BbServer.ensure();
        }
    }

    private void progress(Downloads.Step step) {
        view = new View(step.message(), "", false, true, Action.NONE, Phase.valueOf(step.stage().name()), step.percent());
    }

    /** Clears what this game's runtime replaced, once BB runs from it: then no supervisor runs an older one. */
    private void prune() {
        try {
            Path runtime = BbRuntime.installed(BbServer.HOME);
            if (bb == null || runtime == null) return;
            var pins = BbRuntime.pins();
            Components.pruneAgents(BbServer.HOME, pins.id(), pins.node(), runtime, BbServer::running);
        } catch (IOException | RuntimeException unknown) { /* Nothing is cleared. */ }
    }

    /** Why this release can't use agents: a newer release of the mod replaced its runtime. Null when it can. */
    private static String updateMod() throws IOException {
        return Components.updateMod(BbServer.HOME, Downloads.Part.AGENTS, version(), BbRuntime.pins().id());
    }

    /** Shows UPDATE_MOD when a newer release replaced this one's runtime, and says whether it did. */
    private boolean updateRequired() throws IOException {
        String update = updateMod();
        if (update == null) return false;
        requireUpdate(update);
        return true;
    }

    private void requireUpdate(String message) {
        if (bb != null && agents != null) agents.disconnectBb();
        bb = null;
        BbServer.unclaim();
        action = Action.UPDATE_MOD;
        publish(message, false, false);
    }

    /**
     * Installs the agent runtime this mod pins, once the player has agreed: on their yes, or as Minecraft starts when a
     * new version of the mod pins a newer one. Says whether it is installed.
     */
    private boolean download(boolean explicit) throws Exception {
        if (!Downloads.agreed(BbServer.HOME, Downloads.Part.AGENTS)) {
            if (consentFailed) return false;
            action = Action.DOWNLOAD;
            publish("Agents need a one-time download of Node.js and BB, about " + DOWNLOAD_MB + " MB.", false, false);
            return false;
        }
        consentFailed = false;
        if (downloadFailed && !explicit) return false;
        downloadFailed = true;
        view = new View("Downloading agents…", "", false, true, Action.NONE, Phase.DOWNLOADING, -1);
        BbRuntime.install(BbServer.HOME, version(), this::progress);
        downloadFailed = false;
        return true;
    }

    /** Node.js's archive and BB's packages together, roughly. */
    public static final int DOWNLOAD_MB = 110;

    /** Why setup failed, as the player reads it. A file failure's own message is a bare path. */
    private static String reason(Exception failure) {
        if (Errors.cause(failure) instanceof FileSystemException)
            return "Too Many Agents can't write its files in " + BbServer.HOME + ". Check that folder's permissions.";
        return Errors.reasonOr(failure, "Could not connect to BB.");
    }

    /** A tools/dev game only connects to the exact plugin its launcher installed; it never installs or replaces one. */
    private void connectDevelopment() throws Exception {
        if (developmentPluginId.isBlank()) throw new IOException("tools/dev did not name this game's development plugin.");
        String waiting = "Waiting for tools/dev to install this game's plugin.";
        JsonObject expected;
        try { expected = JsonParser.parseString(Files.readString(developmentStatus)).getAsJsonObject(); }
        catch (NoSuchFileException missing) { publish(waiting, false, true); return; }
        String fingerprint = text(expected, "fingerprint");
        var status = pluginStatus();
        var staged = status == null ? new JsonObject() : obj(status, "development");
        if (!developmentClient.equals(text(expected, "client")) || !developmentPluginId.equals(text(expected, "pluginId")) || fingerprint.isBlank()
            || status == null || !developmentPluginId.equals(text(status, "pluginId"))
            || !developmentClient.equals(text(staged, "client")) || !fingerprint.equals(text(staged, "fingerprint"))) {
            publish(waiting, false, true);
            return;
        }
        if (!version().equals(text(status, "pluginVersion")))
            throw new IOException("Development plugin " + text(status, "pluginVersion") + " does not match this game's mod " + version() + ". Restart through tools/dev.");
        connect(status, fingerprint);
    }

    private void connect(JsonObject status, String fingerprint) {
        instanceId = text(status, "instanceId");
        synchronized (this) { connection = new Connection(instanceId, bb.address(), pluginId(), fingerprint); }
        retryAt = 0;
        installFailed = false;
        publish("Connected to BB", true, false);
        MouthpiecePlugin.update();
    }

    /** Puts this mod's bundled plugin into BB and waits until BB runs it. The caller holds the plugin lock. */
    private void installPlugin(JsonObject plugin, JsonObject status, String installed) throws Exception {
        installing = true;
        try {
            var service = agents;
            if (service != null) service.disconnectBb();
            publish("Installing the Too Many Agents plugin…", false, true);
            String generation = "";
            if (status != null) {
                // A running plugin knows whether a game in another installation is using it.
                generation = text(request("/api/v1/plugins/tma/http/v1/setup/prepare", new JsonObject()), "generation");
            }
            // A refusal above changed nothing, so that is tried again by itself. From here it is the player's to retry.
            installFailed = true;
            String replacedRoot = plugin == null ? "" : text(plugin, "rootDir");
            // An installation that failed left its release behind.
            pruneReleases(replacedRoot);
            Path directory = plugins.resolve(version() + "-" + UUID.randomUUID());
            try (var bundle = BbSetup.class.getResourceAsStream("/too_many_agents/bb-plugin.zip")) {
                if (bundle == null) throw new IOException("This mod JAR has no BB plugin. Download the complete Too Many Agents JAR.");
                // Never overwrite the release BB runs now; it can fall back to it.
                BbServer.unzip(directory, bundle);
            }
            Path root = directory.toRealPath();
            BbServer.cli(PLUGIN_SECONDS, bb, "plugin", "install", "path:" + directory, "--yes");
            // A path move keeps a disabled plugin disabled.
            BbServer.cli(PLUGIN_SECONDS, bb, "plugin", "enable", "tma");
            for (int attempt = 0; attempt < 60; attempt++) {
                Thread.sleep(500);
                var verified = pluginStatus();
                if (verified != null && version().equals(text(verified, "pluginVersion")) && root.equals(real(text(verified, "pluginRoot")))
                    && !text(verified, "generation").isBlank() && !generation.equals(text(verified, "generation"))) {
                    installing = false;
                    connect(verified, "");
                    // BB can fall back to the release it ran before.
                    pruneReleases(root.toString(), replacedRoot);
                    return;
                }
            }
            throw new IOException("BB did not start the Too Many Agents plugin. Its log is in " + BbServer.HOME.resolve("bb-data/logs") + ".");
        } finally { installing = false; }
    }

    /** Removes every extracted release but these, and extractions a game abandoned. */
    private void pruneReleases(String... keep) {
        var kept = Arrays.stream(keep).filter(root -> !root.isBlank()).map(BbSetup::real).filter(Objects::nonNull).toList();
        try (var releases = Files.newDirectoryStream(plugins)) {
            for (var release : releases) {
                // A folder being extracted belongs to an installation under way. One an hour old was left by a game that stopped.
                boolean go = release.getFileName().toString().startsWith("extract-")
                    ? System.currentTimeMillis() - Files.getLastModifiedTime(release).toMillis() > 3_600_000 : !kept.contains(release.toRealPath());
                if (go) BbServer.delete(release);
            }
        } catch (Exception ignored) { /* Old releases only cost disk space; the next installation tries again. */ }
    }

    /**
     * A folder BB names, as this computer finds it: BB keeps the path it was given, which differs from the real one in a
     * home reached through a link or written in another case. Null when it isn't a path at all.
     */
    private static Path real(String path) {
        try {
            var folder = Path.of(path).toAbsolutePath().normalize();
            try { return folder.toRealPath(); }
            catch (IOException missing) { return folder; }
        } catch (RuntimeException unreadable) { return null; }
    }

    private void publish(String message, boolean ready, boolean busy) {
        if (!ready) synchronized (this) { connection = null; }
        var shown = busy ? Action.NONE : action;
        var phase = ready ? Phase.CONNECTED : busy ? Phase.STARTING : shown == Action.DOWNLOAD ? Phase.CONSENT : Phase.FAILED;
        view = new View(message, bb == null ? "" : bb.address().toString(), ready, busy, shown, phase, -1);
    }

    private boolean healthy() {
        try { return flag(request("/health", null), "ok"); }
        catch (Exception unreachable) { return false; }
    }

    /** What this game's plugin reports about itself, or null while BB isn't running it. */
    private JsonObject pluginStatus() {
        try { return request(setupPath(), null); }
        catch (Exception notRunning) { return null; }
    }

    private JsonObject request(String path, JsonObject body) throws Exception {
        var request = HttpRequest.newBuilder(bb.address().resolve(path)).timeout(Duration.ofSeconds(10));
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        JsonObject result;
        try { result = JsonParser.parseString(response.body()).getAsJsonObject(); }
        catch (RuntimeException failure) { throw new IOException("BB returned an unreadable setup response."); }
        // The plugin gives its reason for refusing as a sentence.
        if (response.statusCode() != 200) throw new IOException(result.has("error") && result.get("error").isJsonPrimitive()
            ? text(result, "error") : "BB setup failed (HTTP " + response.statusCode() + ").");
        return result;
    }

}
