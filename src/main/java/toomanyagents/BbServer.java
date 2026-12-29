package toomanyagents;

import com.google.gson.*;
import java.io.*;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.ZipInputStream;
import static toomanyagents.JsonState.*;

/**
 * The BB this mod runs: the agent runtime BbRuntime installs beside the player's other Too Many Agents files, started
 * by its supervisor script. Every game on this computer shares the one BB its home folder holds. The supervisor starts
 * it for the first game and stops it after the last, unless the player keeps it running. Nothing here touches a BB,
 * Node.js or npm the player installed themselves.
 */
final class BbServer {
    /** With the player's other files. tools/dev gives its test clients one BB to share, apart from the player's. */
    static final Path HOME = Path.of(System.getProperty("too_many_agents.bbHome", LocalState.root().toString())).toAbsolutePath().normalize();
    private static final Path SERVER = HOME.resolve("server");
    private static final Path KEEP_RUNNING = SERVER.resolve("keep-running");
    /** This game's claim on BB, rewritten while the game is open. The supervisor counts the fresh ones. */
    private static final Path LEASE = SERVER.resolve("games").resolve(UUID.randomUUID().toString());
    private static boolean claimed, released;

    private BbServer() {}

    /** The running BB: where its server is, its host daemon's port, and BB's version. */
    record Running(URI address, String daemonPort, String version) {}

    /** Starts BB, which must be installed, if it isn't running and says where it is. */
    static Running ensure() throws Exception {
        Files.createDirectories(SERVER);
        // One game at a time starts BB. The lock is the operating system's, so a game that dies lets go of it.
        try (var channel = FileChannel.open(SERVER.resolve("ensure.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            String update = Components.updateMod(HOME, Downloads.Part.AGENTS, BbSetup.version(), BbRuntime.pins().id());
            if (update != null) throw new Components.UpdateRequired(update);
            claim();
            var reply = run(150, "start", Map.of(), "supervisor.ts", "ensure", HOME.toString(), LEASE.getFileName().toString());
            if (!text(reply, "error").isBlank()) throw new IOException(text(reply, "error"));
            if (text(reply, "url").isBlank()) throw new IOException("BB could not start on this computer.");
            return new Running(URI.create(text(reply, "url")), text(reply, "daemon"), text(reply, "bb"));
        }
    }

    /** The runtime BB runs from now, as its supervisor says. Fails when it isn't running. */
    static Path running() throws Exception {
        String runtime = text(run(15, "status", Map.of(), "supervisor.ts", "status", HOME.toString()), "runtime");
        return runtime.isBlank() ? null : Path.of(runtime);
    }

    /** Only games starting or using BB should keep it alive or hold up its replacement. */
    private static synchronized void claim() throws IOException {
        if (released) throw new IOException("Minecraft is closing.");
        Files.createDirectories(LEASE.getParent());
        Files.writeString(LEASE, Components.lease());
        claimed = true;
    }

    static synchronized void renew() throws IOException {
        if (!claimed) return;
        try { Files.setLastModifiedTime(LEASE, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis())); }
        catch (NoSuchFileException expired) { claim(); }
    }

    static synchronized void unclaim() {
        if (!claimed) return;
        claimed = false;
        try { Files.deleteIfExists(LEASE); }
        catch (IOException ignored) { /* The supervisor stops counting it within seconds anyway. */ }
    }

    /** The game is closing; BB stops soon after the last one does. */
    static synchronized void release() {
        released = true;
        unclaim();
    }

    static boolean keepRunning() { return Files.exists(KEEP_RUNNING); }

    static void keepRunning(boolean keep) throws IOException {
        Files.createDirectories(SERVER);
        if (keep) Files.writeString(KEEP_RUNNING, "");
        else Files.deleteIfExists(KEEP_RUNNING);
    }

    /** Runs BB's own CLI against the running BB, and returns its JSON. */
    static JsonObject cli(Running bb, String... args) throws Exception { return cli(45, bb, args); }

    static JsonObject cli(int seconds, Running bb, String... args) throws Exception {
        String label = String.join(" ", List.of(args).subList(0, 2));
        var command = new ArrayList<String>(List.of("node_modules/bb-app/dist/bb.js"));
        command.addAll(List.of(args));
        command.add("--json");
        // Without all three, BB's CLI reads the settings in ~/.bb and talks to a BB the player installed.
        var target = Map.of("BB_SERVER_URL", bb.address().toString(), "BB_HOST_DAEMON_PORT", bb.daemonPort(), "BB_DATA_DIR", HOME.resolve("bb-data").toString());
        var result = run(seconds, label, target, command.toArray(String[]::new));
        if (result.has("ok") && !flag(result, "ok")) {
            // Plugin activation can return a plain error string instead of BB's usual error object.
            String reason = text(result, "error");
            if (reason.isBlank()) reason = text(obj(result, "error"), "message");
            if (reason.isBlank()) reason = text(obj(result, "plugin"), "statusDetail");
            // A failed path install includes both installation paths. Show the incompatibility itself.
            var sdk = java.util.regex.Pattern.compile("requires bb plugin SDK ([^,]+), running SDK is ([0-9.]+)").matcher(reason);
            if (sdk.find()) throw new IOException("The agent plugin needs BB plugin SDK " + sdk.group(1)
                + ". This BB provides " + sdk.group(2) + ". Check for a Too Many Agents update.");
            throw new IOException("BB could not complete '" + label + "'." + (reason.isBlank() ? "" : " " + reason));
        }
        return result;
    }

    /** One command on the pinned Node.js, from the runtime folder. Its output is JSON. */
    private static JsonObject run(int seconds, String label, Map<String, String> environment, String... args) throws Exception {
        // Another version of the mod may clear it away while this game is open, so it is looked for each time.
        Path runtime = BbRuntime.installed(HOME);
        if (runtime == null) throw new IOException("The agent runtime isn't installed.");
        var command = new ArrayList<String>(List.of(BbRuntime.node(HOME).toString()));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(runtime.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        // A launcher may itself be a BB thread, whose context must not reach this BB or its CLI, and the player's own
        // Node.js and npm settings must not reach the pinned ones.
        BbRuntime.isolate(builder.environment());
        builder.environment().putAll(environment);
        var process = builder.start();
        process.getOutputStream().close();
        var output = CompletableFuture.supplyAsync(() -> {
            try (var stream = process.getInputStream()) { return new String(stream.readNBytes(8 * 1024 * 1024), StandardCharsets.UTF_8); }
            catch (IOException failure) { throw new CompletionException(failure); }
        });
        if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("BB did not finish '" + label + "' in " + seconds + " seconds.");
        }
        String text = output.get(5, TimeUnit.SECONDS).strip();
        // A command that fails says why in its JSON. One that fails without any leaves nothing to go on.
        try { if (!text.isEmpty() || process.exitValue() == 0) return JsonParser.parseString(text.isEmpty() ? "{}" : text).getAsJsonObject(); }
        catch (RuntimeException unreadable) { /* Reported below. */ }
        throw new IOException("BB could not complete '" + label + "'.");
    }

    /** Extracts archives into one folder of its own that only takes the final name once it is complete. */
    static void unzip(Path target, InputStream... archives) throws IOException {
        Files.createDirectories(target.getParent());
        Path pending = Files.createTempDirectory(target.getParent(), "extract-");
        try {
            for (var archive : archives) try (var zip = new ZipInputStream(archive)) {
                for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                    Path file = pending.resolve(entry.getName()).normalize();
                    if (!file.startsWith(pending)) throw new IOException("Invalid path in a bundled archive.");
                    if (entry.isDirectory()) Files.createDirectories(file);
                    else { Files.createDirectories(file.getParent()); Files.copy(zip, file); }
                }
            }
            try { Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE); }
            catch (IOException taken) { if (!Files.isDirectory(target)) throw taken; /* Another game extracted it first. */ }
        } finally { delete(pending); }
    }

    static void delete(Path directory) throws IOException { Downloads.delete(directory); }
}
