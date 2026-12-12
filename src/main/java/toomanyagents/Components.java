package toomanyagents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Which release of the mod last installed each download, so an older release doesn't bring back what a newer one
 * replaced. Each part has its own record in home/components: the newest mod release that installed it, and its pins.
 * Since the in-game updater, the newest client launched also sets a minimum even when both pins are unchanged.
 *
 * Once a game runs the newest pins, it clears away what they replaced: older runtimes, Node.js releases and browser
 * builds, and those earlier versions of the mod kept in home/runtime and home/cef. Only folders with names it knows,
 * never through a link, and never one that an open game has locked. Anything that can't be
 * cleared, such as a folder Windows keeps open, stays for the next time.
 */
public final class Components {
    /** A newer release of the mod replaced this one's pins: the part waits for the mod's update. The message says so. */
    public static final class UpdateRequired extends IOException {
        public UpdateRequired(String message) { super(message); }
    }

    /** A mod release and the pins it installed: the agent runtime's id, or the browser's Chromium release. */
    public record Release(String mod, String pins) {}

    private Components() {}

    private static Path file(Path home, Downloads.Part kind) { return Downloads.components(home).resolve(kind.file + ".json"); }

    /** Record a launch, never a download. The short lock is independent of any installation in progress. */
    public static void launched(Path home, String mod) throws IOException {
        if (compare(mod, latest(home)) <= 0) return;
        Path folder = Files.createDirectories(Downloads.components(home));
        try (var channel = FileChannel.open(folder.resolve("mod.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            if (compare(mod, latest(home)) <= 0) return;
            writeRecord(folder.resolve("mod.version"), mod);
        }
    }

    public static String latest(Path home) {
        try {
            String version = Files.readString(Downloads.components(home).resolve("mod.version")).strip();
            if (version.matches("\\d+\\.\\d+\\.\\d+")) return version;
        } catch (IOException missing) { /* No client with the updater has run here yet. */ }
        return "0.0.0";
    }

    /** The lock a part's installs hold, which its record is written under too. */
    static Path installLock(Path home, Downloads.Part kind) {
        return (kind == Downloads.Part.AGENTS ? Downloads.components(home) : Downloads.components(home).resolve("chromium")).resolve("install.lock");
    }

    /** The newest release that installed a part, or null before any did. */
    public static Release recorded(Path home, Downloads.Part kind) {
        try {
            var json = JsonParser.parseString(Files.readString(file(home, kind))).getAsJsonObject();
            return new Release(json.get("mod").getAsString(), json.get("pins").getAsString());
        } catch (IOException | RuntimeException none) { return null; }
    }

    /** Why this release can't use a part: a newer release of the mod replaced its pins. Null when it can. */
    public static String updateMod(Path home, Downloads.Part kind, String mod, String pins) {
        String latest = latest(home);
        if (compare(latest, mod) > 0)
            return "Another Minecraft used Too Many Agents " + latest + ". Update this installation to use agents and screens.";
        var newer = newer(home, kind, mod, pins);
        return newer == null ? null : updateMessage(kind, newer);
    }

    private static String updateMessage(Downloads.Part kind, Release newer) {
        boolean agents = kind == Downloads.Part.AGENTS;
        return "Too Many Agents " + newer.mod() + " updated " + (agents ? "the agent runtime" : "the browser")
            + " on this computer. Update the mod in this Minecraft installation to use " + (agents ? "agents" : "screens") + ".";
    }

    /** The newer release whose pins this one would replace, or null when this one may install its own. */
    public static Release newer(Path home, Downloads.Part kind, String mod, String pins) {
        var recorded = recorded(home, kind);
        return recorded != null && !recorded.pins().equals(pins) && compare(recorded.mod(), mod) > 0 ? recorded : null;
    }

    /**
     * Records that this release has its pins installed, unless a newer release already recorded its own. Called after
     * each install and as a game finds its pins installed, before it uses them. Waits for the part's install lock, which
     * another game may hold for minutes, so never on the render thread.
     */
    public static void installed(Path home, Downloads.Part kind, String mod, String pins) throws IOException {
        var recorded = recorded(home, kind);
        if (recorded != null && recorded.pins().equals(pins) && compare(recorded.mod(), mod) >= 0) return;
        Path lock = installLock(home, kind);
        Files.createDirectories(lock.getParent());
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE); var held = channel.lock()) {
            write(home, kind, mod, pins);
        }
    }

    /** As installed, from an installer that holds the part's install lock, so no older game gets in before the record. */
    public static void write(Path home, Downloads.Part kind, String mod, String pins) throws IOException {
        String update = updateMod(home, kind, mod, pins);
        if (update != null) throw new UpdateRequired(update);
        // Read again under the lock: another game may have recorded a newer release meanwhile.
        var recorded = recorded(home, kind);
        if (recorded != null && compare(recorded.mod(), mod) > 0) {
            if (!recorded.pins().equals(pins)) throw new UpdateRequired(updateMessage(kind, recorded));
            return;
        }
        if (new Release(mod, pins).equals(recorded)) return;
        var json = new JsonObject();
        json.addProperty("mod", mod);
        json.addProperty("pins", pins);
        writeRecord(file(home, kind), json + "\n");
    }

    private static void writeRecord(Path record, String contents) throws IOException {
        Files.createDirectories(record.getParent());
        Path pending = Files.createTempFile(record.getParent(), record.getFileName().toString(), ".part");
        try {
            Files.writeString(pending, contents);
            try { Files.move(pending, record, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(pending, record, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(pending); }
    }

    /** Negative when a is older than b. A version that isn't plain x.y.z is never newer than another. */
    public static int compare(String a, String b) {
        if (!a.matches("\\d+\\.\\d+\\.\\d+") || !b.matches("\\d+\\.\\d+\\.\\d+")) return 0;
        var left = a.split("\\."); var right = b.split("\\.");
        for (int i = 0; i < 3; i++) {
            int order = new java.math.BigInteger(left[i]).compareTo(new java.math.BigInteger(right[i]));
            if (order != 0) return order;
        }
        return 0;
    }

    private static final System.Logger LOG = System.getLogger(Components.class.getName());
    private static final Pattern RUNTIME = Pattern.compile("\\d+\\.\\d+\\.\\d+-[0-9a-f]{12}-(macos|linux|windows)-(arm64|x64)");
    private static final Pattern LEGACY_RUNTIME = Pattern.compile("\\d+\\.\\d+\\.\\d+-[0-9a-f]{12}");
    private static final Pattern NODE = Pattern.compile("node-v\\d+\\.\\d+\\.\\d+-(darwin|linux|win)-(arm64|x64)");
    private static final Pattern BROWSER = Pattern.compile("jcef-[0-9a-f]+\\+cef-[0-9A-Za-z.+-]+-(macosx|linux|windows)-(arm64|amd64|arm|i386)");
    /** The folders this game uses, as paths under home, each with the shared lock it holds until it closes. */
    private static final Map<String, FileChannel> USES = new HashMap<>();
    private static final Pattern RETIRED = Pattern.compile("extract-prune-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    /**
     * This game uses a folder from now until it closes: it holds a shared lock that keeps every other game from clearing
     * it, and the operating system lets go of it when the game ends however it ends. Take it before the folder's first use.
     */
    public static synchronized void use(Path home, Path folder) throws IOException {
        String name = relative(home, folder);
        if (USES.containsKey(name)) return;
        Path lock = lockFile(home, name);
        Files.createDirectories(lock.getParent());
        var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        try { channel.lock(0, Long.MAX_VALUE, true); }
        catch (IOException | RuntimeException failure) { channel.close(); throw failure; }
        USES.put(name, channel);
    }

    private static String relative(Path home, Path folder) { return home.relativize(folder).toString().replace('\\', '/'); }

    private static Path lockFile(Path home, String relative) { return Downloads.components(home).resolve("locks").resolve(relative.replace('/', '_') + ".lock"); }

    /** What a game's lease says: the time, so the file changes on every platform. Earlier versions wrote the bare number. */
    static String lease() { return "{\"at\":" + System.currentTimeMillis() + "}"; }

    /**
     * Whether a game of an earlier version of the mod may be open: those use home/runtime and home/cef, and take no locks.
     * Their leases are a bare number; tools/dev's are named tools-. The supervisor clears leases of games that ended.
     */
    private static boolean legacyOpen(Path home) throws IOException {
        Path games = home.resolve("server/games");
        if (!Files.isDirectory(games, LinkOption.NOFOLLOW_LINKS)) return false;
        try (var leases = Files.list(games)) {
            for (var lease : leases.toList()) {
                if (lease.getFileName().toString().startsWith("tools-")) continue;
                try { if (!Files.readString(lease).strip().startsWith("{")) return true; }
                catch (NoSuchFileException closed) { /* Gone meanwhile. */ }
                catch (IOException unreadable) { return true; }
            }
        }
        return false;
    }

    /**
     * A folder under home this may clear in: none of it from home down is a link, so it is where its name says. Null
     * when it isn't.
     */
    private static Path owned(Path home, String relative) throws IOException {
        Path real = home.toRealPath(), path = home;
        for (var name : relative.split("/")) {
            path = path.resolve(name);
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return path;
            if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return null;
        }
        // Catches what isn't a link but leads elsewhere, such as a Windows junction.
        return path.toRealPath().equals(real.resolve(relative)) ? path : null;
    }

    /** Takes a lock without waiting. Null when another game holds it. */
    private static java.nio.channels.FileLock tryLock(FileChannel channel) throws IOException {
        try { return channel.tryLock(); }
        catch (OverlappingFileLockException ours) { return null; }
    }

    /**
     * Clears the agent runtimes and Node.js releases this game's pins replaced, and the runtimes earlier versions of
     * the mod kept in home/runtime. Holds the locks that starting BB and installing take, giving way when another game
     * holds either, and goes on only while BB runs from this game's own runtime, which running asks the supervisor.
     * Never fails.
     */
    public static void pruneAgents(Path home, String id, String node, Path runtime, java.util.concurrent.Callable<Path> running) {
        var retired = new ArrayList<Path>();
        try {
            Path server = owned(home, "server"), components = owned(home, "components"), bb = owned(home, "components/bb"),
                nodes = owned(home, "components/node"), legacy = owned(home, "runtime");
            if (server == null || components == null || bb == null || nodes == null || owned(home, "components/locks") == null || !Files.isDirectory(bb)) return;
            try (var ensure = FileChannel.open(server.resolve("ensure.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var starting = tryLock(ensure)) {
                if (starting == null) return;
                try (var install = FileChannel.open(components.resolve("install.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     var installing = tryLock(install)) {
                    if (installing == null) return;
                    // Only the newest pins clear anything, and only while no supervisor runs another runtime.
                    var recorded = recorded(home, Downloads.Part.AGENTS);
                    if (recorded == null || !recorded.pins().equals(id)) return;
                    Path bbRuns = running.call();
                    if (bbRuns == null || !bbRuns.toRealPath().equals(runtime.toRealPath())) return;
                    var kept = new HashSet<String>();
                    for (var folder : list(bb)) {
                        String name = folder.getFileName().toString();
                        if (RETIRED.matcher(name).matches()) retired.add(folder);
                        else if (!RUNTIME.matcher(name).matches() || !marked(folder, "supervisor.ts", "package.json")) continue;
                        // An Intel Java on Apple silicon keeps its own copy of the current pins.
                        else if (name.startsWith(id + "-") || !retire(home, folder, bb, retired)) kept.add(nodeOf(folder));
                    }
                    for (var folder : list(nodes)) {
                        String name = folder.getFileName().toString();
                        if (RETIRED.matcher(name).matches()) retired.add(folder);
                        else if (NODE.matcher(name).matches() && marked(folder, "bin/node", "node.exe") && !name.startsWith("node-v" + node + "-")
                            && !kept.contains(name)) retire(home, folder, nodes, retired);
                    }
                    if (legacy != null && Files.isDirectory(legacy) && !legacyOpen(home)) {
                        for (var folder : list(legacy))
                            if (LEGACY_RUNTIME.matcher(folder.getFileName().toString()).matches() && marked(folder, "supervisor.ts")) retire(home, folder, bb, retired);
                        try { Files.deleteIfExists(legacy); }
                        catch (DirectoryNotEmptyException unknown) { /* What we don't recognize stays. */ }
                    }
                }
            }
        } catch (Exception failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not clear old agent runtimes", failure);
        }
        // Moved aside under the locks, so they can go after.
        for (var folder : retired) Downloads.discard(folder);
    }

    /**
     * Clears the browser builds this game's pin replaced, and the one earlier versions of the mod kept in home/cef unless
     * this game uses it. Holds the browser's install lock, giving way when another game holds it. Never fails.
     */
    public static void pruneBrowser(Path home, String release) {
        var retired = new ArrayList<Path>();
        try {
            Path components = owned(home, "components"), chromium = owned(home, "components/chromium"), legacy = owned(home, "cef");
            if (components == null || chromium == null || owned(home, "components/locks") == null || !Files.isDirectory(chromium)) return;
            try (var install = FileChannel.open(chromium.resolve("install.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var installing = tryLock(install)) {
                if (installing == null) return;
                var recorded = recorded(home, Downloads.Part.BROWSER);
                if (recorded == null || !recorded.pins().equals(release)) return;
                for (var folder : list(chromium)) {
                    String name = folder.getFileName().toString();
                    if (RETIRED.matcher(name).matches()) retired.add(folder);
                    // jcefmaven's marks of an install, which ours leave too.
                    else if (BROWSER.matcher(name).matches() && !name.startsWith(release + "-") && marked(folder, "install.lock", "build_meta.json"))
                        retire(home, folder, chromium, retired);
                }
                if (legacy != null && replacedBrowser(legacy, release) && !legacyOpen(home))
                    retire(home, legacy, chromium, retired);
            }
        } catch (Exception failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not clear old browser builds", failure);
        }
        for (var folder : retired) Downloads.discard(folder);
    }

    /** A matching legacy build can still be the active install, even before the first screen opens. */
    private static boolean replacedBrowser(Path legacy, String release) {
        if (!marked(legacy, "build_meta.json")) return false;
        try {
            var meta = JsonParser.parseString(Files.readString(legacy.resolve("build_meta.json"))).getAsJsonObject();
            String previous = meta.get("release_tag").getAsString();
            return previous.startsWith("jcef-") && !previous.equals(release);
        } catch (IOException | RuntimeException unknown) { return false; }
    }

    private static List<Path> list(Path folder) throws IOException {
        try (var entries = Files.list(folder)) {
            return entries.filter(entry -> Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)).toList();
        }
    }

    /** Whether a folder holds any of these files, which only our installs and jcefmaven's leave. */
    private static boolean marked(Path folder, String... files) {
        for (var file : files) if (Files.isRegularFile(folder.resolve(file), LinkOption.NOFOLLOW_LINKS)) return true;
        return false;
    }

    /** The Node.js release a runtime names. */
    private static String nodeOf(Path runtime) {
        try { return JsonParser.parseString(Files.readString(runtime.resolve("runtime.json"))).getAsJsonObject().get("node").getAsString(); }
        catch (IOException | RuntimeException unreadable) { return ""; }
    }

    /**
     * Moves a folder aside to be deleted, at once and whole, unless a game holds its lock: an installer's clearing of
     * abandoned work removes it if this game stops first. A folder Windows keeps open can't move, and stays. Says whether
     * it went.
     */
    private static synchronized boolean retire(Path home, Path folder, Path into, List<Path> retired) throws IOException {
        String name = relative(home, folder);
        // This game's own lock: opening it again here would let go of it.
        if (USES.containsKey(name)) return false;
        Path aside = into.resolve("extract-prune-" + UUID.randomUUID());
        Path lock = lockFile(home, name);
        Files.createDirectories(lock.getParent());
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
             var free = tryLock(channel)) {
            if (free == null) {
                LOG.log(System.Logger.Level.INFO, "Keeping " + folder + ", which another Minecraft uses");
                return false;
            }
            try { Files.move(folder, aside, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(folder, aside); }
        } catch (IOException inUse) {
            LOG.log(System.Logger.Level.INFO, "Keeping " + folder + " for now: " + inUse);
            return false;
        }
        retired.add(aside);
        LOG.log(System.Logger.Level.INFO, "Clearing " + folder);
        // Keep the empty lock file. Someone may already have it open, waiting on the same inode.
        return true;
    }
}
