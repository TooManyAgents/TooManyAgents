package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.slf4j.Logger;
import toomanyagents.PackChecks.Effect;
import toomanyagents.PackChecks.Findings;
import toomanyagents.PackChecks.PackFile;

/**
 * A pack's kubejs/ part, for KubeJS when the player has installed it. KubeJS reads scripts and assets only from the
 * game folder's kubejs/, for every world, so an enabled pack's part is copied there and the pack in the world keeps
 * the canonical copy: scripts to <type>_scripts/too_many_agents/<pack>/, assets to assets/<namespace>/. A record lists
 * what this mod wrote; nothing else in kubejs/ is ever replaced or removed.
 */
public final class KubePacks {
    private KubePacks() {}

    private static final Logger LOG = LogUtils.getLogger();
    private static final Path ROOT = FMLPaths.GAMEDIR.get().toAbsolutePath().normalize().resolve("kubejs");
    private static final Path RECORD = FMLPaths.GAMEDIR.get().resolve("too-many-agents").resolve("kubejs-packs.json");
    private static final List<String> SCRIPTS = List.of("server", "client", "startup");
    // An installed script as KubeJS names it in errors: too_many_agents/<pack>/<path in the pack's script folder>.
    private static final Pattern OURS = Pattern.compile("too_many_agents/([a-z0-9][a-z0-9_.-]*)/([a-z0-9_./-]+?\\.js)");

    static boolean installed() { return ModList.get().isLoaded("kubejs"); }

    /** Why a pack can't carry this kubejs/ file, or null. */
    static String problem(String path) {
        if (!installed()) return "KubeJS is not installed";
        String unsupported = KubeJS.missing();
        if (unsupported != null) return "This KubeJS version isn't supported: " + unsupported;
        String kind = kind(path);
        if (kind == null) {
            if (path.startsWith("kubejs/data/")) return "Pack data goes in the pack's own data/ folder, not kubejs/data/.";
            if (path.startsWith("kubejs/config/")) return "kubejs/config/ holds the player's KubeJS settings; a pack can't change them.";
            return "A pack's kubejs/ holds only server_scripts/, startup_scripts/, client_scripts/ and assets/<namespace>/.";
        }
        String rest = path.substring(folder(kind).length());
        if (kind.equals("assets")) {
            int slash = rest.indexOf('/');
            if (slash < 0 || !ResourceLocation.isValidNamespace(rest.substring(0, slash)) || !ResourceLocation.isValidPath(rest.substring(slash + 1)))
                return "Assets go in kubejs/assets/<namespace>/..., named with only a-z 0-9 _ - . and /.";
            // KubeJS adds its assets to every resource reload, where the game's recovery can't take them out again.
            if (rest.startsWith("shaders/", slash + 1))
                return "Shaders can't go in kubejs/assets/, where one that fails to load would crash the game at every start. Put them in a resource pack with bot.resourcePack.apply, which the game can turn off.";
            return null;
        }
        if (!rest.endsWith(".js")) return "Only .js files go in kubejs/" + kind + "_scripts/.";
        if (!ResourceLocation.isValidPath(rest)) return "Script names may use only a-z 0-9 _ - . and /.";
        // With KubeJS's error screen off, it stops the game for any startup error before this mod could take the script out.
        if (kind.equals("startup") && !hooked && !KubeJS.startupErrorScreen())
            return "KubeJS would stop the game starting if this script failed, as its startup error screen is off: in the game folder's"
                + " kubejs/config/common.json, set \"startup_error_gui\" to true and restart the game, or leave out startup scripts.";
        return null;
    }

    static Effect effect(String path) { return "startup".equals(kind(path)) ? Effect.RESTART : Effect.LIVE; }

    /** server, client, startup or assets, by where the file is in the pack; null anywhere else. */
    private static String kind(String path) {
        for (var kind : SCRIPTS) if (path.startsWith(folder(kind))) return kind;
        return path.startsWith(folder("assets")) ? "assets" : null;
    }

    private static String folder(String kind) { return "kubejs/" + (kind.equals("assets") ? "assets" : kind + "_scripts") + "/"; }

    /** Where a pack's file goes in kubejs/. Names and paths may come from the record, so each is checked again here. */
    private static Path target(String pack, String path) {
        String kind = kind(path);
        if (!Packs.validName(pack) || kind == null || Packs.pathProblem(path) != null) throw new IllegalStateException("not a pack's kubejs file: " + pack + " " + path);
        var root = ROOT.resolve(kind.equals("assets") ? "assets" : kind + "_scripts/too_many_agents/" + pack).normalize();
        var target = root.resolve(path.substring(folder(kind).length())).normalize();
        if (!target.startsWith(root) || target.equals(root)) throw new IllegalStateException("not a pack's kubejs file: " + pack + " " + path);
        return target;
    }

    /**
     * A pack's kubejs/ part, put in place or taken out, with what was there before so it can be put back. The record
     * names every file a change may write before it writes any, and marks the pack pending until the change has taken
     * (finish) or is undone; a pack a crash leaves pending gets its part from the world's pack when that world next
     * opens (reconcile).
     */
    static final class Change {
        private final String pack;
        private final JsonObject before;
        /** The pack's files that were in kubejs/ before; those this change replaced or took out wait in aside(pack). */
        private final Set<String> existed;
        /** The kinds whose files changed, and whether the new version has server scripts. */
        private final Set<String> changed;
        private final boolean server, removing, wrote;

        private Change(String pack, JsonObject before, Set<String> existed, Set<String> changed, boolean server, boolean removing) {
            this.pack = pack; this.before = before; this.existed = existed; this.changed = changed; this.server = server; this.removing = removing;
            wrote = existed != null;
        }

        /** A change that changed nothing. */
        private static Change none(String pack) { return new Change(pack, null, null, Set.of(), false, false); }

        /** After the server reload: KubeJS's errors and warnings for this pack's server scripts. */
        void serverFindings(Findings findings) {
            if (!server) return;
            report(failures("SERVER", "server", true), pack, findings::error);
            report(failures("SERVER", "server", false), pack, findings::warn);
        }

        /** Whether the server must reload for kubejs/ to match what is now on disk. */
        boolean serverChanged() { return changed.contains("server"); }

        /** Puts kubejs/ back as it was and reloads the scripts this change reloaded. */
        void undo() {
            if (!wrote) return;
            synchronized (KubePacks.class) {
                try {
                    var record = record();
                    for (var path : files(packs(record).get(pack) instanceof JsonObject now ? now : null)) if (!existed.contains(path)) delete(target(pack, path));
                    for (var path : existed) {
                        var kept = aside(pack).resolve(path);
                        if (Files.isRegularFile(kept, LinkOption.NOFOLLOW_LINKS)) move(kept, target(pack, path));
                    }
                    if (before == null) packs(record).remove(pack); else packs(record).add(pack, before);
                    save(record);
                    Packs.delete(aside(pack));
                } catch (IOException | RuntimeException failure) {
                    // Still pending: the world's pack puts it right when the world next opens.
                    LOG.error("Couldn't put back pack {}'s KubeJS files", pack, failure);
                }
            }
            reloadScripts(changed, null, null);
        }

        /** Once the change has taken: the record says so, and the game's resources reload when its assets changed. */
        void finish() {
            if (!wrote) return;
            synchronized (KubePacks.class) {
                try {
                    var record = record();
                    if (removing) {
                        packs(record).remove(pack);
                        Packs.delete(good(pack));
                    } else if (packs(record).get(pack) instanceof JsonObject entry) {
                        entry.remove("pending");
                        // A version without KubeJS files leaves nothing to record.
                        if (files(entry).isEmpty()) packs(record).remove(pack);
                    }
                    save(record);
                    Packs.delete(aside(pack));
                } catch (IOException | RuntimeException failure) {
                    LOG.warn("Couldn't record that pack {}'s KubeJS change took", pack, failure);
                }
            }
            if (changed.contains("assets") && FMLEnvironment.dist.isClient()) OnClient.reloadResources();
        }
    }

    /**
     * Puts the pack's kubejs/ files in place of what it had there, with the agent that applied it, then reloads startup
     * and client scripts if theirs changed, adding KubeJS's errors for them to findings. Files that can't go in are
     * errors, and then nothing changes.
     */
    static Change install(MinecraftServer server, String pack, String agent, List<PackFile> files, Findings findings) throws IOException {
        var kube = files.stream().filter(file -> kind(file.path()) != null).toList();
        synchronized (KubePacks.class) {
            var record = record();
            var entry = packs(record).get(pack) instanceof JsonObject found ? found : null;
            if (entry == null && kube.isEmpty()) return Change.none(pack);
            String world = world(server);
            if (entry != null && !JsonState.text(entry, "world").equals(world)) {
                // Another world's pack of this name owns the folder; leave it alone.
                for (var file : kube) findings.error(file.path(), "A pack named " + pack + " in the world " + worldName(JsonState.text(entry, "world"))
                    + " has its KubeJS files installed in this game. Give this pack another name, or disable that one there.");
                return Change.none(pack);
            }
            var installed = new HashSet<>(files(entry));
            boolean taken = false;
            for (var file : kube) {
                var target = target(pack, file.path());
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !installed.contains(file.path())) {
                    taken = true;
                    findings.error(file.path(), "kubejs/" + ROOT.relativize(target).toString().replace('\\', '/')
                        + " is already there and this mod didn't put it there, so it is left alone: use another name.");
                }
            }
            if (taken) return Change.none(pack);
            var existed = new HashSet<String>();
            for (var path : installed) if (Files.isRegularFile(target(pack, path), LinkOption.NOFOLLOW_LINKS)) existed.add(path);
            var now = new LinkedHashMap<String, Path>();
            for (var file : kube) now.put(file.path(), file.source());
            var differ = new HashSet<String>();
            for (var path : union(existed, now.keySet()))
                if (!existed.contains(path) || !now.containsKey(path) || Files.mismatch(target(pack, path), now.get(path)) != -1) differ.add(path);
            var changed = new HashSet<String>();
            differ.forEach(path -> changed.add(kind(path)));
            launchErrors(entry, findings);
            var change = new Change(pack, entry, existed, changed, kube.stream().anyMatch(file -> "server".equals(kind(file.path()))), false);
            try {
                // Every file this may write is named before any is written.
                packs(record).add(pack, entry(world, agent, union(installed, now.keySet())));
                save(record);
                Packs.delete(aside(pack));
                // Unchanged files stay as they are, so a startup script's age says whether this launch loaded it. Replaced ones wait aside for undo.
                for (var path : differ) {
                    if (existed.contains(path)) move(target(pack, path), aside(pack).resolve(path));
                    delete(target(pack, path));
                }
                for (var path : differ) if (now.containsKey(path)) copy(now.get(path), target(pack, path));
                packs(record).add(pack, entry(world, agent, now.keySet()));
                save(record);
            } catch (IOException | RuntimeException failure) {
                change.undo();
                throw failure;
            }
            reloadScripts(changed, pack, findings);
            // A startup script this launch already loaded, unchanged, is in effect now.
            long started = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime();
            for (var file : kube) {
                if (!"startup".equals(kind(file.path())) || differ.contains(file.path())) continue;
                if (Files.getLastModifiedTime(target(pack, file.path())).toMillis() < started) findings.effects.put(file.path(), Effect.LIVE);
            }
            return change;
        }
    }

    /** A record entry, pending: its world, agent and files, by pack path. */
    private static JsonObject entry(String world, String agent, Collection<String> files) {
        var list = new JsonArray();
        files.forEach(list::add);
        return JsonState.object("world", world, "agent", agent, "files", list, "pending", true);
    }

    /** Takes the pack's kubejs/ files out, for disable; startup scripts' removal takes effect at the next launch. */
    static Change remove(MinecraftServer server, String pack, Findings findings) throws IOException {
        return remove(world(server), pack, findings);
    }

    private static Change remove(String world, String pack, Findings findings) throws IOException {
        synchronized (KubePacks.class) {
            var record = record();
            var entry = packs(record).get(pack) instanceof JsonObject found ? found : null;
            if (entry == null || !JsonState.text(entry, "world").equals(world)) return Change.none(pack);
            var existed = new HashSet<String>();
            var changed = new HashSet<String>();
            for (var path : files(entry)) {
                if (Files.isRegularFile(target(pack, path), LinkOption.NOFOLLOW_LINKS)) existed.add(path);
                changed.add(kind(path));
                if (kind(path).equals("startup")) findings.effects.put(path, Effect.RESTART);
            }
            if (changed.contains("startup"))
                findings.warn("", "Its startup scripts are gone at the next game start: blocks and items they registered then disappear from every world.");
            launchErrors(entry, findings);
            var change = new Change(pack, entry, existed, changed, false, true);
            // The record keeps the pack, pending, until the change has taken.
            var pending = entry.deepCopy();
            pending.addProperty("pending", true);
            packs(record).add(pack, pending);
            save(record);
            try {
                Packs.delete(aside(pack));
                for (var path : existed) {
                    move(target(pack, path), aside(pack).resolve(path));
                    delete(target(pack, path));
                }
            } catch (IOException | RuntimeException failure) {
                change.undo();
                throw failure;
            }
            reloadScripts(changed, null, null);
            return change;
        }
    }

    /**
     * As a world opens and after each datapack reload, kubejs/ follows the packs: a pack of this world that is no
     * longer enabled (turned off with /datapack, or as the world opened) loses its part, as does a pack whose world is
     * gone; one put back as the world opened (rolledBack), or left pending by a crash, gets its version's part again.
     * Server thread, when no pack change is under way.
     */
    static void reconcile(MinecraftServer server, Collection<String> rolledBack) {
        if (!installed() || KubeJS.missing() != null) return;
        var changes = new ArrayList<Change>();
        String world = world(server);
        var selected = server.getPackRepository().getSelectedIds();
        var names = new LinkedHashSet<>(packs(record()).keySet());
        names.addAll(rolledBack);
        for (var name : names) {
            try {
                var entry = packs(record()).get(name) instanceof JsonObject found ? found : null;
                String owner = entry == null ? world : JsonState.text(entry, "world");
                var folder = Packs.folder(server, name);
                boolean on = owner.equals(world) && selected.contains(Packs.id(name)) && Packs.ours(folder);
                if (entry != null && (gone(owner) || owner.equals(world) && !on)) {
                    changes.add(remove(owner, name, new Findings()));
                    LOG.info("Took pack {}'s KubeJS files out, as {}", name, gone(owner) ? "its world is gone" : "the pack is off");
                } else if (on && (rolledBack.contains(name) || entry != null && JsonState.flag(entry, "pending"))) {
                    var findings = new Findings();
                    changes.add(install(server, name, Packs.agent(folder), Packs.readPack(folder), findings));
                    if (findings.failed()) LOG.warn("Pack {}'s KubeJS files couldn't follow it: {}", name, findings.errors);
                }
            } catch (IOException | RuntimeException failure) {
                LOG.error("Couldn't bring pack {}'s KubeJS files in line with its world", name, failure);
            }
        }
        changes.forEach(Change::finish);
        if (changes.stream().anyMatch(Change::serverChanged)) {
            try { server.reloadResources(selected).join(); }
            catch (RuntimeException failure) { LOG.error("Couldn't reload the game's data after KubeJS's files changed", failure); }
        }
    }

    /** Whether a recorded world is gone: its folder isn't there, though the folder it was in still is. */
    private static boolean gone(String world) {
        try {
            var path = Path.of(world);
            return path.isAbsolute() && path.getParent() != null && Files.isDirectory(path.getParent()) && !Files.exists(path);
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    /** For list: what KubeJS reported for this world's pack's scripts at the last game start. */
    static synchronized JsonArray launchErrors(MinecraftServer server, String pack) {
        var entry = JsonState.obj(packs(record()), pack);
        return JsonState.text(entry, "world").equals(world(server)) ? JsonState.array(entry, "launchErrors") : new JsonArray();
    }

    /** Reports the pack's recorded launch errors as warnings; the caller's change replaces the record that held them. */
    private static void launchErrors(JsonObject entry, Findings findings) {
        if (entry == null) return;
        for (var error : JsonState.array(entry, "launchErrors"))
            if (error instanceof JsonObject failed) findings.warn(JsonState.text(failed, "file"),
                "This script failed as the game last started, so it was taken out of KubeJS: " + JsonState.text(failed, "message"));
    }

    /** Reloads startup and client scripts if they changed, and with a pack, adds KubeJS's errors for its files. */
    private static void reloadScripts(Set<String> changed, String pack, Findings findings) {
        // With KubeJS gone, its files are only files.
        if (!installed() || KubeJS.missing() != null) return;
        try {
            if (changed.contains("startup")) {
                KubeJS.capturing("STARTUP", KubeJS::reloadStartup);
                if (pack != null) report(failures("STARTUP", "startup", true), pack, findings::error);
            }
            if (changed.contains("client") && FMLEnvironment.dist.isClient()) {
                OnClient.run(() -> KubeJS.capturing("CLIENT", KubeJS::reloadClient));
                if (pack != null) report(failures("CLIENT", "client", true), pack, findings::error);
            }
        } catch (RuntimeException failure) {
            LOG.error("Reloading KubeJS scripts failed", failure);
            if (findings != null) findings.error("", "KubeJS couldn't reload its scripts: " + PackChecks.message(failure));
        }
    }

    /** One of KubeJS's console lines that names a script of this mod's: its pack, pack-relative file, and what went wrong. */
    private record Failure(String pack, String file, String message, Object line) {}

    /** Each of a pack's failures once. */
    private static void report(List<Failure> failures, String pack, java.util.function.BiConsumer<String, String> to) {
        var seen = new HashSet<String>();
        for (var failure : failures)
            if (failure.pack().equals(pack) && seen.add(failure.file() + "\n" + failure.message())) to.accept(failure.file(), failure.message());
    }

    /** KubeJS's errors (or warnings) in a console for this mod's scripts, with pack-relative files and lines. */
    private static List<Failure> failures(String console, String kind, boolean errors) {
        var found = new ArrayList<Failure>();
        for (var line : KubeJS.lines(console, errors)) {
            java.util.regex.Matcher match = null;
            int at = 0;
            for (var source : line.sources()) {
                var candidate = OURS.matcher(source.getKey());
                if (candidate.find()) { match = candidate; at = source.getValue(); break; }
            }
            if (match == null) {
                var candidate = OURS.matcher(line.message());
                if (candidate.find()) match = candidate;
            }
            if (match == null) continue;
            // Rhino's class names say nothing to an agent.
            String message = line.message().replaceAll("(?:[a-z]+\\.)+[A-Z]\\w*(?:Exception|Error): ", "").strip();
            if (message.isEmpty()) message = "failed";
            // A syntax error carries the line of code it is in.
            for (var source : line.sources())
                if (at > 0 && source.getValue() == at && !source.getKey().contains(".js")) { message += ": " + source.getKey().strip(); break; }
            found.add(new Failure(match.group(1), folder(kind) + match.group(2), (at > 0 ? "line " + at + ": " : "") + message, line.raw()));
        }
        return found;
    }

    // Whether the launch check ran from KubeJSLaunchMixin, and what it found.
    private static boolean hooked, launchChecked, restartNeeded;

    /**
     * From KubeJSLaunchMixin, as the game finishes loading: just before KubeJS stops the game (with its error screen
     * off) or picks its error screen for startup errors.
     */
    public static synchronized void launched() {
        if (KubeJS.missing() != null) return;
        hooked = true;
        checkLaunchOnce();
    }

    private static synchronized void checkLaunchOnce() {
        if (launchChecked) return;
        launchChecked = true;
        restartNeeded = checkLaunch();
    }

    /**
     * Once the game has loaded, before KubeJS decides on its error screen. A startup or client script of this mod's
     * that KubeJS reported errors for is taken out of kubejs/ and its errors out of KubeJS's list, so the game starts as
     * normal without it; the pack's record keeps the errors for its agent. A pack's startup scripts that started cleanly
     * are kept as its last good version, which comes back when a newer one fails. True when that leaves this session
     * without blocks or items the last clean start had, as the game must then restart before a world opens.
     */
    private static synchronized boolean checkLaunch() {
        boolean restart = false, anyRestored = false;
        try {
            var record = record();
            var handled = new ArrayList<Failure>();
            var failedPacks = new HashSet<String>();
            for (var kind : List.of("startup", "client")) {
                for (var failure : failures(kind.toUpperCase(java.util.Locale.ROOT), kind, true)) {
                    if (!(packs(record).get(failure.pack()) instanceof JsonObject entry) || !files(entry).contains(failure.file())) continue;
                    handled.add(failure);
                    if (kind.equals("startup")) failedPacks.add(failure.pack());
                }
            }
            for (var name : packs(record).keySet()) {
                var entry = packs(record).getAsJsonObject(name);
                var failed = handled.stream().filter(failure -> failure.pack().equals(name)).toList();
                if (failed.isEmpty()) {
                    keepGood(name, entry);
                    continue;
                }
                // Failures already told of are superseded by this launch's.
                var errors = JsonState.flag(entry, "told") ? new JsonArray() : JsonState.array(entry, "launchErrors");
                var seen = new HashSet<String>();
                for (var failure : failed) if (seen.add(failure.file())) {
                    errors.add(JsonState.object("file", failure.file(), "message", failure.message()));
                    LOG.error("Pack {}'s KubeJS script {} failed as the game started, so the game is going on without it: {}", name, failure.file(), failure.message());
                }
                entry.add("launchErrors", errors);
                entry.addProperty("told", false);
                var files = new ArrayList<>(files(entry));
                for (var file : seen) { delete(target(name, file)); files.remove(file); }
                boolean restored = failedPacks.contains(name) && restoreGood(name, files);
                entry.addProperty("restored", restored);
                anyRestored |= restored;
                var list = new JsonArray();
                files.forEach(list::add);
                entry.add("files", list);
            }
            // What KubeJS registered at a clean start, to tell later whether a failed one lacks any of it. Only a pack
            // put back to an earlier version can lack what that version registered; others may be gone by choice.
            var registered = registered();
            if (failedPacks.isEmpty()) record.add("registered", registered);
            else if (anyRestored) for (var id : JsonState.array(record, "registered")) if (!registered.contains(id)) restart = true;
            save(record);
            KubeJS.forget(handled.stream().map(Failure::line).toList());
        } catch (IOException | RuntimeException failure) {
            LOG.error("Couldn't check KubeJS's launch errors for agents' scripts", failure);
        }
        return restart;
    }

    /** Where a change keeps the files it replaced or took out until it has taken or is undone. */
    private static Path aside(String pack) {
        if (!Packs.validName(pack)) throw new IllegalStateException("not a pack's name: " + pack);
        return RECORD.resolveSibling("kubejs-aside").resolve(pack);
    }

    private static Path good(String pack) {
        if (!Packs.validName(pack)) throw new IllegalStateException("not a pack's name: " + pack);
        return RECORD.resolveSibling("kubejs-good").resolve(pack);
    }

    /** Keeps the pack's startup scripts, which just started cleanly, as its last good version. */
    private static void keepGood(String pack, JsonObject entry) throws IOException {
        var startup = files(entry).stream().filter(path -> kind(path).equals("startup")).toList();
        if (startup.isEmpty()) return;
        Packs.delete(good(pack));
        for (var path : startup) {
            var target = target(pack, path);
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) write(good(pack).resolve(path), Files.readAllBytes(target));
        }
    }

    /** Puts the pack's last good startup scripts in place of its others; false when it has none. */
    private static boolean restoreGood(String pack, List<String> files) throws IOException {
        var root = good(pack);
        if (!Files.isDirectory(root)) return false;
        var kept = new ArrayList<String>();
        try (var walk = Files.walk(root)) {
            for (var file : walk.filter(Files::isRegularFile).toList()) kept.add(root.relativize(file).toString().replace('\\', '/'));
        }
        if (kept.isEmpty()) return false;
        for (var path : List.copyOf(files)) if (kind(path).equals("startup")) { delete(target(pack, path)); files.remove(path); }
        for (var path : kept) { write(target(pack, path), Files.readAllBytes(root.resolve(path))); files.add(path); }
        return true;
    }

    /** Blocks and items KubeJS can have made: in its own namespace or one no loaded mod has. */
    private static JsonArray registered() {
        var ids = new JsonArray();
        for (var registry : List.of(net.minecraft.core.registries.BuiltInRegistries.BLOCK, net.minecraft.core.registries.BuiltInRegistries.ITEM))
            for (var id : registry.keySet())
                if (id.getNamespace().equals("kubejs") || !ModList.get().isLoaded(id.getNamespace()) && !id.getNamespace().equals("minecraft")) ids.add(id.toString());
        return ids;
    }

    /** What failed at the last launch in this world's packs, not yet told: for the agent that applied each, and the player. */
    record Told(String agent, String text, String line) {}

    static synchronized List<Told> untold(MinecraftServer server) {
        var told = new ArrayList<Told>();
        try {
            var record = record();
            String world = world(server);
            for (var name : packs(record).keySet()) {
                var entry = packs(record).getAsJsonObject(name);
                if (!JsonState.text(entry, "world").equals(world) || !entry.has("told") || JsonState.flag(entry, "told")) continue;
                var errors = JsonState.array(entry, "launchErrors").asList().stream().filter(JsonObject.class::isInstance).map(JsonObject.class::cast).toList();
                String failures = String.join("\n", errors.stream().map(error -> "- " + JsonState.text(error, "file") + ": " + JsonState.text(error, "message")).toList());
                boolean restored = JsonState.flag(entry, "restored");
                told.add(new Told(JsonState.text(entry, "agent"),
                    "Your pack " + name + "'s KubeJS scripts failed as the game started, so the game left them out:\n" + failures
                        + (restored ? "\nIts last startup scripts that started cleanly are back in their place." : "")
                        + "\nThe world's pack still has your version: fix it and apply the pack again.",
                    "Pack " + name + "'s KubeJS script failed, so it was left out. Its agent was told."));
                entry.addProperty("told", true);
            }
            if (!told.isEmpty()) save(record);
        } catch (IOException | RuntimeException failure) {
            LOG.error("Couldn't read KubeJS launch errors to tell agents", failure);
        }
        return told;
    }

    /** The world's folder, which names it in the record. */
    private static String world(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().toString();
    }

    private static String worldName(String world) {
        try { return Path.of(world).getFileName().toString(); }
        catch (RuntimeException unreadable) { return world; }
    }

    private static JsonObject record() {
        try {
            if (Files.isRegularFile(RECORD) && JsonParser.parseString(Files.readString(RECORD)) instanceof JsonObject record && record.get("packs") instanceof JsonObject packs) {
                // Names become paths; a record is never trusted with others (files() checks its paths).
                packs.keySet().removeIf(name -> !Packs.validName(name) || !(packs.get(name) instanceof JsonObject));
                return record;
            }
        } catch (IOException | RuntimeException unreadable) {
            LOG.warn("Couldn't read {}; treating every KubeJS file as not this mod's", RECORD, unreadable);
        }
        return JsonState.object("packs", new JsonObject());
    }

    private static JsonObject packs(JsonObject record) { return record.getAsJsonObject("packs"); }

    private static List<String> files(JsonObject entry) {
        var files = new ArrayList<String>();
        if (entry != null) for (var file : JsonState.array(entry, "files"))
            if (file.isJsonPrimitive() && kind(file.getAsString()) != null && Packs.pathProblem(file.getAsString()) == null) files.add(file.getAsString());
        return files;
    }

    private static void save(JsonObject record) throws IOException { JsonState.write(RECORD, record); }

    private static void write(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Files.write(target, bytes);
    }

    private static void copy(Path from, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        Files.copy(from, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static void move(Path from, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        Files.move(from, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** A file, then its folders up to kubejs/'s own while they are empty. */
    private static void delete(Path target) throws IOException {
        Files.deleteIfExists(target);
        var stop = Set.of(ROOT.resolve("assets"), ROOT.resolve("server_scripts"), ROOT.resolve("client_scripts"), ROOT.resolve("startup_scripts"));
        for (var folder = target.getParent(); folder != null && folder.startsWith(ROOT) && !stop.contains(folder); folder = folder.getParent()) {
            try (var entries = Files.list(folder)) { if (entries.findAny().isPresent()) break; }
            catch (IOException gone) { break; }
            Files.deleteIfExists(folder);
        }
    }

    private static Set<String> union(Collection<String> a, Collection<String> b) {
        var all = new LinkedHashSet<>(a);
        all.addAll(b);
        return all;
    }

    /** The client's side: its thread, its resources and the launch check. Only ever loaded on a client. */
    static final class OnClient {
        private static boolean asked;

        /** Runs work on the client thread and waits for it, at most 10 s; the server thread never waits longer. */
        static void run(Runnable work) {
            try { Minecraft.getInstance().submit(work).get(10, TimeUnit.SECONDS); }
            catch (java.util.concurrent.ExecutionException failure) { throw new IllegalStateException(PackChecks.message(failure.getCause()), failure.getCause()); }
            catch (java.util.concurrent.TimeoutException late) { throw new IllegalStateException("the game's window didn't answer within 10 seconds"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("interrupted"); }
        }

        static void reloadResources() { Minecraft.getInstance().execute(() -> Minecraft.getInstance().reloadResourcePacks()); }

        /**
         * At the first title screen, before KubeJS looks for errors to show: the launch check, if KubeJSLaunchMixin
         * didn't run it. Only when it leaves the game without blocks or items a world may hold does a screen ask for one
         * more restart.
         */
        static void opening(ScreenEvent.Opening event) {
            if (asked || !(event.getScreen() instanceof TitleScreen) || !installed() || KubeJS.missing() != null) return;
            checkLaunchOnce();
            if (!restartNeeded) return;
            asked = true;
            event.setNewScreen(new AlertScreen(() -> Minecraft.getInstance().stop(), Component.literal("Restart the game once more"),
                Component.literal("An agent's KubeJS startup script failed, so blocks or items it added are missing. Opening a world now"
                    + " would lose them. The earlier script is back in place, so quit and start the game again."), Component.translatable("menu.quit"), false));
        }
    }

    /**
     * KubeJS itself, reached by name as this mod doesn't depend on it. If a member is missing, as in another KubeJS
     * version, missing() says which and every kubejs/ file is refused with it; nothing here throws into the game.
     */
    private static final class KubeJS {
        record Line(String message, List<Map.Entry<String, Integer>> sources, Object raw) {}

        private static boolean looked;
        private static String missing;
        private static Class<?> console;
        private static Field errors, warnings, message, sourceLines;
        private static Method start, stop, source, line, startupManager, reload, reloadClient;

        static synchronized String missing() {
            if (looked) return missing;
            looked = true;
            try {
                console = type("dev.latvian.mods.kubejs.script.ConsoleJS");
                errors = field(console, "errors"); warnings = field(console, "warnings");
                for (var name : List.of("STARTUP", "SERVER", "CLIENT")) field(console, name);
                start = method(console, "startCapturingErrors"); stop = method(console, "stopCapturingErrors");
                var consoleLine = type("dev.latvian.mods.kubejs.script.ConsoleLine");
                message = field(consoleLine, "message"); sourceLines = field(consoleLine, "sourceLines");
                var sourceLine = type("dev.latvian.mods.kubejs.script.SourceLine");
                source = method(sourceLine, "source"); line = method(sourceLine, "line");
                startupManager = method(type("dev.latvian.mods.kubejs.KubeJS"), "getStartupScriptManager");
                reload = method(type("dev.latvian.mods.kubejs.script.ScriptManager"), "reload");
                if (FMLEnvironment.dist.isClient()) reloadClient = method(type("dev.latvian.mods.kubejs.client.KubeJSClient"), "reloadClientScripts");
            } catch (IllegalStateException absent) {
                missing = absent.getMessage();
                LOG.warn("KubeJS packs are off: this KubeJS version isn't supported: {}", missing);
            }
            return missing;
        }

        /** Whether KubeJS shows a screen for startup errors rather than stopping the game; false when that can't be read. */
        static boolean startupErrorScreen() {
            try {
                var properties = type("dev.latvian.mods.kubejs.CommonProperties");
                return properties.getField("startupErrorGUI").getBoolean(invoke(method(properties, "get"), null));
            } catch (ReflectiveOperationException | RuntimeException unknown) {
                return false;
            }
        }

        static void reloadStartup() { invoke(reload, invoke(startupManager, null)); }

        static void reloadClient() { invoke(reloadClient, null); }

        /** Runs work with KubeJS keeping a console's errors, as it does only while loading otherwise. */
        static void capturing(String name, Runnable work) {
            var target = consoleNamed(name);
            invoke(start, target);
            try { work.run(); } finally { invoke(stop, target); }
        }

        static List<Line> lines(String name, boolean errorLines) {
            var lines = new ArrayList<Line>();
            if (missing() != null) return lines;
            var target = consoleNamed(name);
            if (target == null) return lines;
            try {
                for (var entry : ((Collection<?>) (errorLines ? errors : warnings).get(target)).toArray()) {
                    var sources = new ArrayList<Map.Entry<String, Integer>>();
                    for (var each : ((Collection<?>) sourceLines.get(entry)).toArray())
                        sources.add(Map.entry(String.valueOf(invoke(source, each)), (Integer) invoke(line, each)));
                    lines.add(new Line(String.valueOf(message.get(entry)), sources, entry));
                }
            } catch (IllegalAccessException | ClassCastException failure) {
                throw new IllegalStateException("KubeJS's console couldn't be read: " + failure, failure);
            }
            return lines;
        }

        /** Takes these lines out of the startup and client consoles' errors, so KubeJS doesn't show them at launch. */
        static void forget(List<Object> lines) {
            if (lines.isEmpty()) return;
            var forgotten = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
            forgotten.addAll(lines);
            try {
                for (var name : List.of("STARTUP", "CLIENT")) ((Collection<?>) errors.get(consoleNamed(name))).removeIf(forgotten::contains);
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException(failure.toString(), failure);
            }
        }

        private static Object consoleNamed(String name) {
            try { return console.getField(name).get(null); }
            catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure.toString(), failure); }
        }

        private static Object invoke(Method method, Object target) {
            try { return method.invoke(target); }
            catch (InvocationTargetException failure) { throw new IllegalStateException(PackChecks.message(failure.getCause()), failure.getCause()); }
            catch (IllegalAccessException failure) { throw new IllegalStateException(failure.toString(), failure); }
        }

        private static Class<?> type(String name) {
            try { return Class.forName(name, true, KubePacks.class.getClassLoader()); }
            catch (ClassNotFoundException | LinkageError absent) { throw new IllegalStateException(name + " is missing"); }
        }

        private static Field field(Class<?> type, String name) {
            try { return type.getField(name); }
            catch (NoSuchFieldException absent) { throw new IllegalStateException(type.getName() + "." + name + " is missing"); }
        }

        private static Method method(Class<?> type, String name) {
            try { return type.getMethod(name); }
            catch (NoSuchMethodException absent) { throw new IllegalStateException(type.getName() + "." + name + "() is missing"); }
        }
    }
}
