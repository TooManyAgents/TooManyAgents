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
 * The BB this mod brings: Node, the bb-app package and a supervisor script, carried in the JAR and extracted beside
 * the player's other Too Many Agents files. Every game on this computer shares the one BB its home folder holds. The
 * supervisor starts it for the first game and stops it after the last, unless the player keeps it running.
 * Nothing here touches a BB the player installed themselves.
 */
final class BbServer {
    /** With the player's other files. tools/dev gives its test clients one BB to share, apart from the player's. */
    static final Path HOME = Path.of(System.getProperty("too_many_agents.bbHome", LocalState.root().toString())).toAbsolutePath();
    private static final Path SERVER = HOME.resolve("server");
    private static final Path KEEP_RUNNING = SERVER.resolve("keep-running");
    /** This game's claim on BB, rewritten while the game is open. The supervisor counts the fresh ones. */
    private static final Path LEASE = SERVER.resolve("games").resolve(UUID.randomUUID().toString());
    private static final String NO_BB = "This mod JAR has no BB. Download the complete Too Many Agents JAR.";
    private static Path runtime;
    private static volatile boolean released;

    private BbServer() {}

    /** The running BB: where its server is, its host daemon's port, and BB's version. */
    record Running(URI address, String daemonPort, String version) {}

    /** Starts BB if it isn't running and says where it is. Takes seconds the first time, when it also extracts BB. */
    static Running ensure() throws Exception {
        claim();
        // One game at a time starts BB. The lock is the operating system's, so a game that dies lets go of it.
        try (var channel = FileChannel.open(SERVER.resolve("ensure.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            var reply = run(150, "start", Map.of(), "supervisor.ts", "ensure", HOME.toString(), LEASE.getFileName().toString());
            if (!text(reply, "error").isBlank()) throw new IOException(text(reply, "error"));
            if (text(reply, "url").isBlank()) throw new IOException("BB could not start on this computer.");
            return new Running(URI.create(text(reply, "url")), text(reply, "daemon"), text(reply, "bb"));
        }
    }

    /** Tells the supervisor this game is still open. The time is written so the file changes on every platform. */
    static void claim() throws IOException {
        if (released) return;
        Files.createDirectories(LEASE.getParent());
        Files.writeString(LEASE, Long.toString(System.currentTimeMillis()));
    }

    /** The game is closing; BB stops soon after the last one does. */
    static void release() {
        released = true;
        try { Files.deleteIfExists(LEASE); }
        catch (IOException ignored) { /* The supervisor stops counting it within seconds anyway. */ }
    }

    static boolean keepRunning() { return Files.exists(KEEP_RUNNING); }

    static void keepRunning(boolean keep) throws IOException {
        Files.createDirectories(SERVER);
        if (keep) Files.writeString(KEEP_RUNNING, "");
        else Files.deleteIfExists(KEEP_RUNNING);
    }

    /** Runs the bundled BB's own CLI against the running BB, and returns its JSON. */
    static JsonObject cli(Running bb, String... args) throws Exception {
        String label = String.join(" ", List.of(args).subList(0, 2));
        var command = new ArrayList<String>(List.of("node_modules/bb-app/dist/bb.js"));
        command.addAll(List.of(args));
        command.add("--json");
        // Without all three, BB's CLI reads the settings in ~/.bb and talks to a BB the player installed.
        var target = Map.of("BB_SERVER_URL", bb.address().toString(), "BB_HOST_DAEMON_PORT", bb.daemonPort(), "BB_DATA_DIR", HOME.resolve("bb-data").toString());
        var result = run(45, label, target, command.toArray(String[]::new));
        if (result.has("ok") && !flag(result, "ok")) throw new IOException("BB refused '" + label + "': " + text(obj(result, "error"), "message"));
        return result;
    }

    /** One command on the bundled Node, from the runtime folder. Its output is JSON. */
    private static JsonObject run(int seconds, String label, Map<String, String> environment, String... args) throws Exception {
        Path runtime = runtime();
        var command = new ArrayList<String>(List.of(runtime.resolve(windows() ? "node.exe" : "node").toString()));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(runtime.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        // A launcher may itself be a BB thread, whose context must not reach this BB or its CLI.
        builder.environment().keySet().removeIf(key -> key.startsWith("BB_") || key.equals("ELECTRON_RUN_AS_NODE"));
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

    private static boolean windows() { return System.getProperty("os.name").startsWith("Windows"); }

    /** This computer's name among bb-runtime/platforms.json. */
    private static String platform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT), arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        return (os.contains("mac") ? "macos" : os.contains("win") ? "windows" : "linux") + "-" + (arch.equals("aarch64") || arch.equals("arm64") ? "arm64" : "x64");
    }

    /**
     * This computer's BB from the JAR, extracted once into a folder named for its contents: the files every platform
     * shares, then this platform's own. Another version of the mod may clear it away while this game is open, so it is
     * looked for each time.
     */
    private static synchronized Path runtime() throws IOException {
        if (runtime != null && Files.isDirectory(runtime)) return runtime;
        JsonObject platforms;
        try (var stream = BbServer.class.getResourceAsStream("/too_many_agents/bb-runtime/runtime.json")) {
            if (stream == null) throw new IOException(NO_BB);
            platforms = obj(JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject(), "platforms");
        }
        String name = platform();
        if (!platforms.has(name))
            throw new IOException("Too Many Agents has no BB for this computer (" + System.getProperty("os.name") + " " + System.getProperty("os.arch") + ").");
        JsonObject manifest = obj(platforms, name);
        Path target = HOME.resolve("runtime").resolve(text(manifest, "id"));
        if (!Files.isDirectory(target))
            try (var common = BbServer.class.getResourceAsStream("/too_many_agents/bb-runtime/common.zip");
                 var own = BbServer.class.getResourceAsStream("/too_many_agents/bb-runtime/" + name + ".zip")) {
                if (common == null || own == null) throw new IOException(NO_BB);
                unzip(target, array(manifest, "executables"), common, own);
            }
        return runtime = target;
    }

    /**
     * Extracts archives into one folder of its own that only takes the final name once it is complete. Zip readers drop
     * Unix permissions, so the archives' executables are named and marked again.
     */
    static void unzip(Path target, JsonArray executables, InputStream... archives) throws IOException {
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
            for (var file : executables) pending.resolve(file.getAsString()).toFile().setExecutable(true);
            try { Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE); }
            catch (IOException taken) { if (!Files.isDirectory(target)) throw taken; /* Another game extracted it first. */ }
        } finally { delete(pending); }
    }

    static void delete(Path directory) throws IOException {
        if (!Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }
}
