package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.ZipInputStream;

/**
 * The agent runtime: Node.js from nodejs.org and BB from npm, installed with the lockfile this JAR pins, then run by our
 * supervisor script. It is kept apart from any Node.js, npm or BB the player installed, and every Minecraft on this
 * computer shares it. A newer pin installs beside the old one, downloading only what changed: Node.js when its version
 * did, and from npm only the packages its cache doesn't hold.
 *
 * <pre>
 * home/components/
 *   node/RELEASE/   Node.js as released, with the npm that installs BB
 *   bb/ID-PLATFORM/ BB's packages for one pin on one platform, with our supervisor; runtime.json names its Node.js
 *                   release. An Intel Java on Apple silicon has its own beside the native one, as their packages differ.
 *   npm-cache/      npm's cache
 *   npmrc-user, npmrc-global   empty, so npm reads nobody's settings
 * </pre>
 *
 * Once BB runs from the newest pins, Components clears what they replaced.
 *
 * Runs without Minecraft to try the installer alone: {@code java -cp <mod jar>:<gson jar> toomanyagents.BbRuntime <home>}.
 */
public final class BbRuntime {
    private static final String PINS = "/too_many_agents/bb-runtime/";
    private static final long NPM_MINUTES = 20;

    private BbRuntime() {}

    /** This JAR's pins for this computer: the runtime's id, and the Node.js release it runs on. */
    record Pins(String id, String platform, String node, String archive, long size, String sha256, String os, String cpu) {
        /** The release's folder: its archive's name without the extension. */
        String release() { return archive.replaceFirst("\\.(tar\\.gz|zip)$", ""); }
        boolean windows() { return os.equals("win32"); }
    }

    private static volatile Pins cachedPins;

    static Pins pins() throws IOException {
        if (cachedPins != null) return cachedPins;
        JsonObject manifest;
        try (var stream = BbRuntime.class.getResourceAsStream(PINS + "runtime.json")) {
            if (stream == null) throw new IOException("This mod JAR has no agent runtime pins. Download the complete Too Many Agents JAR.");
            manifest = JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
        var node = manifest.getAsJsonObject("node");
        String name = platform();
        var platform = name == null ? null : node.getAsJsonObject("platforms").getAsJsonObject(name);
        if (platform == null) throw new IOException("Too Many Agents has no agent runtime for this computer ("
            + System.getProperty("os.name") + " " + System.getProperty("os.arch") + ").");
        return cachedPins = new Pins(manifest.get("id").getAsString(), name, node.get("version").getAsString(), platform.get("archive").getAsString(),
            platform.get("size").getAsLong(), platform.get("sha256").getAsString(), platform.get("os").getAsString(), platform.get("cpu").getAsString());
    }

    /** This Java's platform as bb-runtime/platforms.json names them, or null for one it can't name. */
    private static String platform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT), arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        String system = os.startsWith("mac") ? "macos" : os.startsWith("windows") ? "windows" : os.equals("linux") ? "linux" : null;
        String cpu = switch (arch) { case "aarch64", "arm64" -> "arm64"; case "amd64", "x86_64" -> "x64"; default -> null; };
        return system == null || cpu == null ? null : system + "-" + cpu;
    }

    /** The runtime this JAR pins, if it is installed whole in home. */
    static Path installed(Path home) throws IOException {
        Path runtime = runtime(home);
        return bbIntact(runtime) && nodeIntact(home) ? runtime : null;
    }

    static Path runtime(Path home) throws IOException {
        var pins = pins();
        return Downloads.components(home).resolve("bb").resolve(pins.id() + "-" + pins.platform());
    }

    private static boolean bbIntact(Path runtime) {
        return Files.isRegularFile(runtime.resolve("runtime.json")) && Files.isRegularFile(runtime.resolve("supervisor.ts"))
            && Files.isRegularFile(runtime.resolve("node_modules/bb-app/dist/bb-app.js"))
            && Files.isRegularFile(runtime.resolve("node_modules/bb-app/dist/bb.js"));
    }

    /** The pinned Node.js release's folder. */
    static Path release(Path home) throws IOException { return Downloads.components(home).resolve("node").resolve(pins().release()); }

    /** The pinned Node.js. */
    static Path node(Path home) throws IOException { return release(home).resolve(pins().windows() ? "node.exe" : "bin/node"); }

    private static Path npm(Path home) throws IOException {
        return release(home).resolve(pins().windows() ? "node_modules/npm/bin/npm-cli.js" : "lib/node_modules/npm/bin/npm-cli.js");
    }

    private static boolean nodeIntact(Path home) throws IOException {
        return Files.isRegularFile(node(home)) && Files.isExecutable(node(home)) && Files.isRegularFile(npm(home));
    }

    /** The environment Node.js runs in: none of the player's own settings for Node.js, npm or BB. */
    static void isolate(Map<String, String> environment) {
        environment.keySet().removeIf(key -> {
            String name = key.toUpperCase(Locale.ROOT);
            return name.startsWith("NODE_") || name.startsWith("NPM_") || name.startsWith("BB_") || name.startsWith("COREPACK_")
                || name.equals("ELECTRON_RUN_AS_NODE");
        });
    }

    /**
     * Installs the pinned runtime into home unless it is there, and returns it. Takes minutes the first time. One game at
     * a time installs; another waits for it, then finds the runtime installed.
     */
    static Path install(Path home, Consumer<Downloads.Step> progress) throws IOException, InterruptedException {
        return install(home, null, progress);
    }

    /**
     * As above for a release of the mod, which first checks under the lock whether a newer release replaced these pins
     * while this game waited, and records its own before it lets go.
     */
    static Path install(Path home, String mod, Consumer<Downloads.Step> progress) throws IOException, InterruptedException {
        var pins = pins();
        Path components = Downloads.components(home);
        Files.createDirectories(components);
        try (var channel = FileChannel.open(components.resolve("install.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            var free = channel.tryLock();
            if (free == null) progress.accept(new Downloads.Step(Downloads.Stage.WAITING, -1, "Waiting for another Minecraft to finish downloading"));
            try (var lock = free != null ? free : channel.lock()) {
                if (mod != null) {
                    String refused = Components.updateMod(home, Downloads.Part.AGENTS, mod, pins.id());
                    if (refused != null) throw new Components.UpdateRequired(refused);
                }
                Path installed = installed(home);
                if (installed == null) installed = installNow(home, components, pins, progress);
                if (mod != null) Components.write(home, Downloads.Part.AGENTS, mod, pins.id());
                return installed;
            }
        }
    }

    /** Installs BB's packages for these pins afresh, from npm's cache where it can: for an installation that won't start. */
    static void reinstallBb(Path home, Consumer<Downloads.Step> progress) throws IOException, InterruptedException {
        Path components = Downloads.components(home);
        try (var channel = FileChannel.open(components.resolve("install.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            installBb(home, components, pins(), progress);
        }
    }

    /** The caller holds the install lock. */
    private static Path installNow(Path home, Path components, Pins pins, Consumer<Downloads.Step> progress) throws IOException, InterruptedException {
        // Under the lock nobody else is installing, so any unfinished folder was abandoned.
        for (var folder : List.of("node", "bb")) Downloads.clearAbandoned(components.resolve(folder));
        // Each part is repaired alone: a damaged Node.js release is replaced without reinstalling BB.
        if (!nodeIntact(home)) {
            Downloads.delete(release(home));
            installNode(components, pins, progress);
        }
        Path runtime = runtime(home);
        if (bbIntact(runtime)) return runtime;
        Downloads.delete(runtime);
        return installBb(home, components, pins, progress);
    }

    private static void installNode(Path components, Pins pins, Consumer<Downloads.Step> progress) throws IOException, InterruptedException {
        Path folder = components.resolve("node"), archive = folder.resolve(pins.archive());
        Downloads.fetch(URI.create("https://nodejs.org/dist/v" + pins.node() + "/" + pins.archive()), archive, pins.size(), pins.sha256(),
            (done, total) -> progress.accept(Downloads.Step.of(Downloads.Stage.DOWNLOADING, "Downloading Node.js", done, total)));
        progress.accept(new Downloads.Step(Downloads.Stage.UNPACKING, -1, "Unpacking Node.js"));
        Path pending = Files.createTempDirectory(folder, "extract-");
        try {
            if (pins.windows()) unzip(archive, pending);
            else {
                // tar keeps the release's links and file modes, which Java's own archives don't.
                String executable = Files.isExecutable(Path.of("/usr/bin/tar")) ? "/usr/bin/tar"
                    : Files.isExecutable(Path.of("/bin/tar")) ? "/bin/tar" : "tar";
                var tar = new ProcessBuilder(executable, "-xzf", archive.toString(), "-C", pending.toString());
                tar.environment().remove("TAR_OPTIONS");
                if (executable.startsWith("/")) tar.environment().put("PATH", "/usr/bin:/bin");
                tar.redirectError(ProcessBuilder.Redirect.INHERIT);
                if (run(tar, 5, "unpack Node.js", null) != 0) throw new IOException("Could not unpack Node.js.");
            }
            Path release = pending.resolve(pins.release());
            if (!Files.isDirectory(release)) throw new IOException("The Node.js archive has no " + pins.release() + " folder.");
            Downloads.publish(release, folder.resolve(pins.release()));
        } finally {
            Downloads.discard(pending);
            Downloads.discard(archive);
        }
    }

    /** An installer must let go of its working folder and cache before another game can take over, even on quit. */
    private static int run(ProcessBuilder command, long minutes, String task, Consumer<InputStream> output)
            throws IOException, InterruptedException {
        var process = command.start();
        var stop = new Thread(() -> {
            if (!process.isAlive()) return;
            process.destroyForcibly();
            try { process.waitFor(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }, "too-many-agents-installer-stop");
        try {
            Runtime.getRuntime().addShutdownHook(stop);
            process.getOutputStream().close();
            var reader = output == null ? null : Thread.ofPlatform().daemon().name("too-many-agents-npm").start(() -> output.accept(process.getInputStream()));
            if (!process.waitFor(minutes, TimeUnit.MINUTES)) throw new IOException("Could not " + task + " within " + minutes + " minutes.");
            if (reader != null) reader.join(5_000);
            return process.exitValue();
        } finally {
            stop.run();
            try { Runtime.getRuntime().removeShutdownHook(stop); }
            catch (IllegalStateException closing) { /* The game is already closing. */ }
        }
    }

    private static void unzip(Path archive, Path target) throws IOException {
        try (var zip = new ZipInputStream(Files.newInputStream(archive))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                Path file = target.resolve(entry.getName()).normalize();
                if (!file.startsWith(target)) throw new IOException("The Node.js archive has an invalid path.");
                if (entry.isDirectory()) Files.createDirectories(file);
                else { Files.createDirectories(file.getParent()); Files.copy(zip, file); }
            }
        }
    }

    private static Path installBb(Path home, Path components, Pins pins, Consumer<Downloads.Step> progress) throws IOException, InterruptedException {
        Path folder = components.resolve("bb");
        Files.createDirectories(folder);
        Path pending = Files.createTempDirectory(folder, "extract-");
        try {
            for (var file : List.of("package.json", "package-lock.json", "supervisor.ts"))
                try (var stream = BbRuntime.class.getResourceAsStream(PINS + file)) {
                    if (stream == null) throw new IOException("This mod JAR has no " + file + " for its agent runtime.");
                    Files.copy(stream, pending.resolve(file));
                }
            // npm refuses to load one file as both.
            Path userConfig = components.resolve("npmrc-user"), globalConfig = components.resolve("npmrc-global");
            for (var config : List.of(userConfig, globalConfig)) Files.writeString(config, "");
            // ci installs exactly the lockfile, checking every package against its integrity. Scripts never run: every
            // native module BB needs ships prebuilt. Only npm's public registry, with nobody's settings.
            var command = List.of(node(home).toString(), npm(home).toString(), "ci", "--omit=dev", "--ignore-scripts", "--no-audit", "--no-fund",
                "--prefer-offline", "--cache", components.resolve("npm-cache").toString(), "--userconfig", userConfig.toString(),
                "--globalconfig", globalConfig.toString(), "--registry", "https://registry.npmjs.org/", "--update-notifier", "false",
                "--progress", "false", "--loglevel", "http");
            var builder = new ProcessBuilder(command).directory(pending.toFile()).redirectErrorStream(true);
            isolate(builder.environment());
            // Cached packages do not generate fetch events, so show activity instead of a misleading fraction on updates.
            int expected = Files.isDirectory(components.resolve("npm-cache")) ? 0 : packages(pending.resolve("package-lock.json"), pins);
            String label = "Installing BB";
            Path runtime = runtime(home);
            if (bbIntact(runtime)) label = "Reinstalling BB";
            else if (expected == 0) try (var entries = Files.list(folder)) {
                if (entries.anyMatch(BbRuntime::bbIntact)) label = "Updating BB";
            }
            progress.accept(new Downloads.Step(Downloads.Stage.INSTALLING, expected > 0 ? 0 : -1, label));
            // npm's whole output, for when the player's short reason isn't enough.
            Path log = components.resolve("npm-install.log");
            var errors = new ArrayList<String>();
            int exit = run(builder, NPM_MINUTES, "install BB", output -> {
                int fetched = 0;
                try (var lines = new BufferedReader(new InputStreamReader(output, StandardCharsets.UTF_8));
                     var out = Files.newBufferedWriter(log)) {
                    for (String line; (line = lines.readLine()) != null; ) {
                        out.write(line);
                        out.newLine();
                        if (line.contains("http fetch GET") && line.contains(".tgz") && expected > 0) {
                            int percent = Math.min(99, ++fetched * 100 / expected);
                            progress.accept(new Downloads.Step(Downloads.Stage.INSTALLING, percent, "Installing BB " + percent + "%"));
                        } else if (line.startsWith("npm error") || line.startsWith("npm ERR!")) synchronized (errors) {
                            if (errors.size() < 40) errors.add(line);
                        }
                    }
                } catch (IOException ignored) { /* npm ended. */ }
            });
            if (exit != 0) synchronized (errors) {
                throw new IOException(npmFailure(String.join("\n", errors), exit, log));
            }

            if (pins.os().equals("darwin")) {
                // node-pty's install script would mark its helper executable; terminals in BB fail without it.
                var helper = pending.resolve("node_modules/node-pty/prebuilds/darwin-" + pins.cpu() + "/spawn-helper").toFile();
                if (helper.isFile() && !helper.setExecutable(true)) throw new IOException("Could not mark node-pty's spawn-helper executable.");
            }
            var record = new JsonObject();
            record.addProperty("node", pins.release());
            Files.writeString(pending.resolve("runtime.json"), record + "\n");
            if (!bbIntact(pending)) throw new IOException("npm did not install a complete copy of BB.");
            // A reinstall moves the copy it replaces aside, where the next install clears it, and puts it back on failure.
            Path replaced = Files.exists(runtime) ? Files.createTempDirectory(folder, "extract-").resolve("replaced") : null;
            if (replaced != null) Files.move(runtime, replaced);
            try { Downloads.publish(pending, runtime); }
            catch (IOException | InterruptedException failure) {
                if (replaced != null) Files.move(replaced, runtime);
                throw failure;
            }
            if (replaced != null) Downloads.discard(replaced.getParent());
            prunePackageCache(components.resolve("npm-cache"), runtime.resolve("package-lock.json"));
            return runtime;
        } finally {
            Downloads.discard(pending);
        }
    }

    /**
     * npm ci looks up archives by the lockfile's integrity, even offline. Keep every platform's pinned hashes, including
     * optional dependencies. Only recognize the pinned npm's SHA-512 cache layout. A different layout stays untouched.
     * Called under the install lock, after the new BB is in place.
     */
    private static void prunePackageCache(Path cache, Path lockfile) {
        try {
            var packages = JsonParser.parseString(Files.readString(lockfile)).getAsJsonObject().getAsJsonObject("packages");
            var keep = new HashSet<String>();
            for (var value : packages.asMap().values()) {
                var row = value.getAsJsonObject();
                if (!row.has("integrity")) continue;
                String integrity = row.get("integrity").getAsString();
                if (!integrity.startsWith("sha512-")) return;
                keep.add(HexFormat.of().formatHex(Base64.getDecoder().decode(integrity.substring(7))));
            }
            if (keep.isEmpty() || !Files.isDirectory(cache, LinkOption.NOFOLLOW_LINKS)) return;
            Path content = cache;
            for (String folder : List.of("_cacache", "content-v2", "sha512")) {
                content = content.resolve(folder);
                if (!Files.isDirectory(content, LinkOption.NOFOLLOW_LINKS)) return;
            }
            try (var paths = Files.walk(content, 3)) {
                for (var file : paths.toList()) {
                    String key = content.relativize(file).toString().replace(File.separatorChar, '/');
                    if (key.matches("[0-9a-f]{2}/[0-9a-f]{2}/[0-9a-f]{124}") && !keep.contains(key.replace("/", ""))
                            && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(file);
                }
            }
            // npm rebuilds the URL index on fetch. A stale entry would point to an archive we just removed.
            Downloads.discard(cache.resolve("_cacache/index-v5"));
        } catch (IOException | RuntimeException failure) {
            System.getLogger(BbRuntime.class.getName()).log(System.Logger.Level.WARNING, "Could not clean up cached BB packages", failure);
        }
    }

    /** Why npm failed, as the player reads it, from its error lines. */
    static String npmFailure(String errors, int exit, Path log) {
        var code = java.util.regex.Pattern.compile("(?:npm error|npm ERR!) code (\\S+)").matcher(errors);
        return switch (code.find() ? code.group(1) : "") {
            case "EINTEGRITY" -> "A BB package from npm arrived damaged. Try again.";
            case "ENOTFOUND", "EAI_AGAIN", "ECONNREFUSED", "ECONNRESET", "ETIMEDOUT", "ENETUNREACH", "EHOSTUNREACH",
                 "ERR_SOCKET_TIMEOUT", "UNABLE_TO_GET_ISSUER_CERT_LOCALLY", "SELF_SIGNED_CERT_IN_CHAIN", "CERT_HAS_EXPIRED" ->
                "Could not reach npm (registry.npmjs.org). Check your internet connection and try again.";
            case "ENOSPC" -> "There isn't enough disk space to install BB.";
            case "EACCES", "EPERM", "EBUSY" -> "npm couldn't write BB's files. Check the permissions of " + log.getParent() + ".";
            default -> errors.contains("network") || errors.contains("fetch failed")
                ? "Could not reach npm (registry.npmjs.org). Check your internet connection and try again."
                : "npm could not install BB (exit " + exit + "). Its log is " + log + ".";
        };
    }

    /** How many package archives the lockfile installs on this computer, which npm fetches one by one. */
    private static int packages(Path lockfile, Pins pins) throws IOException {
        var packages = JsonParser.parseString(Files.readString(lockfile)).getAsJsonObject().getAsJsonObject("packages");
        int count = 0;
        for (var entry : packages.entrySet()) {
            var row = entry.getValue().getAsJsonObject();
            if (entry.getKey().isEmpty() || !row.has("resolved") || row.has("dev") && row.get("dev").getAsBoolean()) continue;
            if (matches(row.getAsJsonArray("os"), pins.os()) && matches(row.getAsJsonArray("cpu"), pins.cpu())) count++;
        }
        return count;
    }

    /** npm's rule for a package's os and cpu lists: allowed unless listed as !name, or unless only others are listed. */
    private static boolean matches(JsonArray list, String value) {
        if (list == null || list.isEmpty()) return true;
        boolean onlyAllowed = false;
        for (var item : list) {
            String name = item.getAsString();
            if (name.equals("!" + value)) return false;
            if (!name.startsWith("!")) { onlyAllowed = true; if (name.equals(value)) return true; }
        }
        return !onlyAllowed;
    }

    /** Installs the runtime into the given home, outside Minecraft, printing its progress. */
    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("Usage: java -cp <mod jar>:<gson jar> toomanyagents.BbRuntime <home>");
            System.exit(2);
        }
        Path home = Path.of(args[0]).toAbsolutePath().normalize();
        long started = System.nanoTime();
        var last = new String[] {""};
        Path runtime = install(home, step -> {
            if (!step.message().equals(last[0])) System.out.println(last[0] = step.message());
        });
        System.out.println("Installed " + runtime + " with " + node(home) + " in " + (System.nanoTime() - started) / 1_000_000_000 + " s");
    }
}
