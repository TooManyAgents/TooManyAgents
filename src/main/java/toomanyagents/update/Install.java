package toomanyagents.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.jar.JarOutputStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.*;

/**
 * Replaces the mod's JAR with a downloaded release once Minecraft has closed, since a running game holds its JAR.
 *
 * The game holds {@link #playing} for its whole life. {@link #schedule} starts a small helper JVM, which carries only
 * this class, and returns once the helper is waiting. When every game using this folder has closed, the helper checks
 * everything again and swaps the JAR in one atomic rename, so the mods folder always holds exactly one copy of the mod.
 * A failure leaves the current JAR as it was and a sentence for the player, read by {@link #failure}.
 *
 * Everything lives in gameDir/too-many-agents/update: the locks, the helper, its log, the failure and one backup.
 * The helper JAR carries only the classes in HELPER, so add any nested class there.
 */
final class Install {
    /** Our temporary file in mods. It never ends in .jar, so no loader takes it for a mod. */
    private static final String PART = ".too-many-agents-update-";
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,127}\\.jar");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    /** A line of mods.toml that starts a mod's own table, and one that names this mod. */
    private static final Pattern MODS = Pattern.compile("\\[\\[\\s*mods\\s*]]\\s*(#.*)?");
    private static final Pattern MOD_ID = Pattern.compile("modId\\s*=\\s*[\"']too_many_agents[\"']\\s*(#.*)?");
    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");
    /** The helper's exit code when another helper already waits on this folder. */
    private static final int ALREADY_WAITING = 3;
    private static final long ARM_MS = 30_000, PLAYING_MS = 60_000;
    private static final List<String> HELPER = List.of("Install.class", "Install$Refusal.class");

    /** A reason not to swap, as a sentence for the player. */
    static final class Refusal extends IOException {
        Refusal(String because) { super("Too Many Agents was not updated because " + because + "."); }
    }

    private Install() {}

    /** Hold for the game's whole life, so the helper waits until it has closed. */
    static AutoCloseable playing(Path gameDir) throws IOException {
        Path folder = folder(gameDir);
        FileChannel channel = FileChannel.open(folder.resolve("playing.lock"), READ, WRITE, CREATE, NOFOLLOW_LINKS);
        try {
            // The helper holds this exclusively only while it swaps, which takes moments.
            long deadline = System.currentTimeMillis() + PLAYING_MS;
            while (channel.tryLock(0, Long.MAX_VALUE, true) == null) {
                if (System.currentTimeMillis() > deadline) throw new IOException("An update of Too Many Agents is still being installed");
                pause(200);
            }
            sweep(plainDirectory(gameDir.toRealPath().resolve("mods")));
            return channel::close;
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    /**
     * Starts the helper that installs stagedJar in place of currentJar once the game has closed, named newFilename
     * when that name is free. Returns once the helper is waiting, or throws with a sentence for the player.
     */
    static void schedule(Path gameDir, Path currentJar, Path stagedJar, String currentSha256, String newSha256,
                                String newFilename) throws IOException {
        preflight(gameDir, currentJar, currentSha256);
        stagedJar = staged(gameDir, stagedJar, newSha256, newFilename);
        if (!newSha256.equals(sha256(stagedJar))) throw new Refusal("the downloaded update changed");
        Path folder = folder(gameDir);
        Path log = folder.resolve("helper.log");
        if (Files.exists(log, NOFOLLOW_LINKS) && !plainFile(log)) throw new IOException("Cannot safely open the updater log.");
        if (Files.isRegularFile(log, NOFOLLOW_LINKS) && Files.size(log) > 1 << 20) Files.delete(log);

        String nonce = HexFormat.of().formatHex(new SecureRandom().generateSeed(8));
        Path helper = folder.resolve("helper-" + nonce + ".jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(helper, CREATE_NEW, WRITE))) {
            for (String name : HELPER) {
                try (InputStream own = Install.class.getResourceAsStream(name)) {
                    if (own == null) throw new IOException(name + " is not readable");
                    jar.putNextEntry(new ZipEntry("toomanyagents/update/" + name));
                    own.transferTo(jar);
                }
            }
        }

        ProcessBuilder builder = new ProcessBuilder(java().toString(), "-Xmx32m", "-Djava.awt.headless=true",
                "-cp", helper.getFileName().toString(), Install.class.getName(), gameDir.toString(),
                currentJar.toString(), stagedJar.toString(), currentSha256, newSha256, newFilename,
                Long.toString(ProcessHandle.current().pid()), nonce)
                .directory(folder.toFile()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        builder.environment().keySet().removeIf(name -> {
            String key = name.toUpperCase(Locale.ROOT);
            return key.startsWith("LD_") || key.startsWith("DYLD_")
                || List.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "JAVA_OPTIONS", "CLASSPATH").contains(key);
        });
        Path armed = folder.resolve("armed");
        Process process = builder.start();
        try {
            process.getOutputStream().close();
            long deadline = System.nanoTime() + ARM_MS * 1_000_000;
            while (process.isAlive()) {
                try {
                    if (Files.isRegularFile(armed, NOFOLLOW_LINKS) && read(armed).startsWith(nonce + "\n")) return;
                } catch (FileSystemException busy) { /* The helper is still publishing the marker. */ }
                if (System.nanoTime() >= deadline) throw new IOException("The update helper did not start in time.");
                pause(50);
            }
            if (process.exitValue() == ALREADY_WAITING)
                throw new IOException("Another update of Too Many Agents is already waiting for Minecraft to close.");
            throw new IOException("The update helper stopped before it was ready. See helper.log for details.");
        } catch (IOException | RuntimeException failure) {
            // The caller still owns the download. No helper may survive to act on it after a failed handoff.
            process.destroyForcibly();
            try { process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            if (!process.isAlive()) try {
                if (Files.isRegularFile(armed, NOFOLLOW_LINKS) && read(armed).startsWith(nonce + "\n"))
                    Files.deleteIfExists(armed);
                Files.deleteIfExists(helper);
            } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** Hold from before staging through handoff. Once armed, the helper holds install.lock until it finishes. */
    static FileChannel reserve(Path folder) throws IOException {
        var channel = FileChannel.open(folder.resolve("download.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
        try (var helper = FileChannel.open(folder.resolve("install.lock"), CREATE, WRITE, NOFOLLOW_LINKS)) {
            if (channel.tryLock() != null && helper.tryLock() != null) return channel;
        } catch (IOException | RuntimeException failure) {
            channel.close();
            throw failure;
        }
        channel.close();
        return null;
    }

    /** Consume an interrupted install once. Never replay instructions from disk or blame a launcher-updated JAR. */
    static String failure(Path gameDir, String current) throws IOException {
        Path folder = folder(gameDir);
        try (var reservation = reserve(folder)) {
            if (reservation == null) return null;
            Path armed = folder.resolve("armed"), failure = folder.resolve("failure");
            String message = null;
            if (Files.isRegularFile(failure, NOFOLLOW_LINKS)) {
                String[] fields = read(failure).split("\n", 2);
                if (fields.length == 2 && current.equals(fields[0])) message = fields[1];
                Files.delete(failure);
            }
            if (Files.isRegularFile(armed, NOFOLLOW_LINKS)) {
                String[] fields = read(armed).split("\n");
                if (message == null && fields.length == 3 && current.equals(fields[1]))
                    message = "The update stopped when Minecraft closed. Try again or update through your launcher.";
                Files.delete(armed);
            }
            // No game is staging and no helper is active. Keep at most one download for a verified retry.
            try (Stream<Path> files = Files.list(folder)) {
                for (Path old : files.toList()) {
                    String name = old.getFileName().toString();
                    if (name.equals("download.jar.part") || name.equals("backup.part")
                        || name.equals("download.jar") && message == null
                        || name.matches("helper-[0-9a-f]{16}\\.jar|download-[0-9]+\\.jar(\\.part)?")) {
                        try { if (Files.isRegularFile(old, NOFOLLOW_LINKS)) Files.deleteIfExists(old); }
                        catch (IOException busy) { /* Try next time. */ }
                    }
                }
            }
            return message;
        }
    }

    /** The helper: gameDir currentJar stagedJar currentSha256 newSha256 newFilename parentPid nonce. */
    public static void main(String[] args) throws Exception {
        Path game = Path.of(args[0]);
        String nonce = args[7];
        if (!nonce.matches("[a-f0-9]{16}")) throw new IOException("Invalid helper name.");
        Path folder = folder(game), armed = folder.resolve("armed");
        try (FileChannel waiting = FileChannel.open(folder.resolve("install.lock"), READ, WRITE, CREATE, NOFOLLOW_LINKS)) {
            if (waiting.tryLock() == null) System.exit(ALREADY_WAITING);
            var parent = ProcessHandle.of(Long.parseLong(args[6]));
            try (FileChannel playing = FileChannel.open(folder.resolve("playing.lock"), READ, WRITE, CREATE, NOFOLLOW_LINKS)) {
                Files.deleteIfExists(folder.resolve("failure"));
                write(armed, nonce + "\n" + args[3] + "\n" + args[4]);
                log("Waiting for Minecraft to close");
                parent.ifPresent(handle -> handle.onExit().join());
                while (playing.tryLock() == null) pause(250);
                try {
                    swap(game, Path.of(args[1]), Path.of(args[2]), args[3], args[4], args[5], nonce);
                } catch (Refusal refusal) {
                    log(refusal.getMessage());
                    write(folder.resolve("failure"), args[3] + "\n" + refusal.getMessage());
                } catch (Exception e) {
                    log("Failed: " + e);
                    write(folder.resolve("failure"), args[3] + "\nThe current version is unchanged. See helper.log for details.");
                }
            } finally {
                Files.deleteIfExists(armed);
                // Windows keeps a running JAR, so the next launch clears what is left.
                try { Files.deleteIfExists(folder.resolve("helper-" + nonce + ".jar")); }
                catch (Exception ignored) {}
            }
        }
    }

    /**
     * Runs with every game in this folder closed, though the launcher may still change mods. So the slow work comes
     * first, and every attempt at the replacing rename follows a fresh, cheap check that nothing in mods changed.
     */
    private static void swap(Path game, Path current, Path staged, String currentSha, String newSha, String newName,
                             String nonce) throws IOException {
        Path mods = mods(game, current, currentSha), folder = folder(game);
        staged = staged(game, staged, newSha, newName);
        String name = current.getFileName().toString();
        current = mods.resolve(name);
        sweep(mods);
        var others = duplicates(mods, name);

        // Stamps either side of the hash tie these bytes to this file, so from then on its stamp alone shows it unchanged.
        String original = stamp(current, true);
        Path backupPart = folder.resolve("backup.part");
        Files.deleteIfExists(backupPart);
        copy(current, backupPart, currentSha, "its JAR in the mods folder changed");
        unchanged(current, original, mods, others);
        move(backupPart, folder.resolve("backup.jar"), ATOMIC_MOVE, REPLACE_EXISTING);
        sync(folder);

        Path part = mods.resolve(PART + nonce);
        String installed;
        try {
            copy(staged, part, newSha, "the downloaded update changed");
            installed = stamp(part, false);
            for (int attempt = 1; ; attempt++) {
                // Before every attempt, since Windows may wait out a scanner for seconds.
                if (!installed.equals(stamp(part, false))) throw new Refusal("the downloaded update changed");
                unchanged(current, original, mods, others);
                try { Files.move(part, current, ATOMIC_MOVE, REPLACE_EXISTING); break; }
                catch (FileSystemException e) { retry(e, attempt); }
            }
        } finally {
            Files.deleteIfExists(part);
        }
        sync(mods);
        log("Installed the update as " + name);
        if (!newName.equalsIgnoreCase(name)) rename(current, mods.resolve(newName), installed);
        try { Files.deleteIfExists(staged); } catch (IOException e) { log("Could not remove the download: " + e); }
    }

    /** A cosmetic rename must never create two loadable JARs. Do not retry it or request replacement. */
    private static void rename(Path current, Path named, String installed) {
        try {
            if (!installed.equals(stamp(current, false))) return;
            Files.move(current, named);
            sync(named.getParent());
            log("Renamed it to " + named.getFileName());
        } catch (IOException e) {
            log("Kept the name " + current.getFileName() + ": " + e);
        }
    }

    /** Refuses before any download when this installation cannot be updated in place, with a sentence for the player. */
    static void preflight(Path game, Path current, String currentSha) throws IOException {
        Path mods = mods(game, current, currentSha);
        String name = current.getFileName().toString();
        if (!currentSha.equals(sha256(mods.resolve(name)))) throw new Refusal("its JAR in the mods folder changed");
        duplicates(mods, name);
    }

    /** Refuses a JAR outside this game's mods folder, or a link there. Returns the real mods folder. */
    private static Path mods(Path game, Path current, String currentSha) throws IOException {
        if (!SHA256.matcher(currentSha).matches()) throw new IllegalArgumentException("A SHA-256 must be 64 lowercase hexadecimal digits");
        Path mods = plainDirectory(game.toRealPath().resolve("mods"));
        Path name = current.getFileName(), parent;
        try { parent = realParent(current); } catch (IOException missing) { parent = null; }
        if (name == null || !name.toString().toLowerCase(Locale.ROOT).endsWith(".jar") || !mods.equals(parent))
            throw new Refusal("it is not running from a JAR in " + mods + ". Update it through your launcher");
        current = mods.resolve(name.toString());
        if (!Files.exists(current, NOFOLLOW_LINKS)) throw new Refusal("its JAR is no longer in the mods folder");
        // Modrinth may hard-link a shared blob here. Rename over the directory entry, never write to that inode.
        if (!Files.isRegularFile(current, NOFOLLOW_LINKS))
            throw new Refusal("its JAR in the mods folder is a link, which your launcher manages. Update it through your launcher");
        return mods;
    }

    /** Refuses a download outside the update folder or linked, or a release with an unsafe name. Returns its real path. */
    private static Path staged(Path game, Path staged, String newSha, String newName) throws IOException {
        if (!SHA256.matcher(newSha).matches()) throw new IllegalArgumentException("A SHA-256 must be 64 lowercase hexadecimal digits");
        if (!NAME.matcher(newName).matches()) throw new IllegalArgumentException("Unsafe JAR name " + newName);
        Path folder = folder(game);
        if (!folder.equals(realParent(staged))) throw new IllegalArgumentException(staged + " is not directly in " + folder);
        staged = folder.resolve(staged.getFileName().toString());
        if (!plainFile(staged)) throw new Refusal("the downloaded update changed");
        return staged;
    }

    /** Read metadata only once. Before swapping, compare the files with this snapshot. */
    private static Map<Path, String> duplicates(Path mods, String name) throws IOException {
        var others = jars(mods, name);
        for (Path other : others.keySet()) {
            if (ours(other)) throw new Refusal("the mods folder also holds " + other.getFileName());
        }
        return others;
    }

    private static void unchanged(Path current, String original, Path mods, Map<Path, String> others) throws IOException {
        if (!others.equals(jars(mods, current.getFileName().toString()))) throw new Refusal("the mods folder changed during the update");
        if (!original.equals(stamp(current, true))) throw new Refusal("its JAR in the mods folder changed");
    }

    private static Map<Path, String> jars(Path mods, String except) throws IOException {
        Map<Path, String> files = new HashMap<>();
        try (var entries = Files.newDirectoryStream(plainDirectory(mods))) {
            for (Path file : entries) {
                String name = file.getFileName().toString();
                if (!name.equals(except) && name.toLowerCase(Locale.ROOT).endsWith(".jar"))
                    files.put(file, stamp(file, true));
            }
        }
        return files;
    }

    /**
     * Changes when a file is replaced or rewritten: its type, its device and inode where it has them, size and
     * modification time. With metadata also its change or creation time, which our own link or rename may change.
     */
    private static String stamp(Path file, boolean metadata) throws IOException {
        if (file.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            var unix = Files.readAttributes(file, "unix:isRegularFile,dev,ino,size,lastModifiedTime,ctime", NOFOLLOW_LINKS);
            return unix.get("isRegularFile") + " " + unix.get("dev") + " " + unix.get("ino") + " " + unix.get("size") + " "
                    + unix.get("lastModifiedTime") + (metadata ? " " + unix.get("ctime") : "");
        }
        BasicFileAttributes basic = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
        return basic.isRegularFile() + " " + basic.fileKey() + " " + basic.size() + " " + basic.lastModifiedTime()
                + (metadata ? " " + basic.creationTime() : "");
    }

    /** Whether a JAR declares this mod in a [[mods]] table, so the loader would find two copies. */
    private static boolean ours(Path file) {
        if (!Files.isRegularFile(file)) return false;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            for (String toml : List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml")) {
                ZipEntry entry = zip.getEntry(toml);
                if (entry == null) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    boolean mod = false;
                    for (String line : new String(in.readNBytes(1 << 20), StandardCharsets.UTF_8).split("\\R")) {
                        line = line.strip();
                        // Each header starts a mod's table or another, such as a mod's dependency on this one.
                        if (line.startsWith("[")) mod = MODS.matcher(line).matches();
                        else if (mod && MOD_ID.matcher(line).matches()) return true;
                    }
                }
            }
        } catch (IOException | IllegalArgumentException unreadable) {
            // A launcher may still be writing the file. Only fall back to its name when we can't read its metadata.
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            return name.startsWith("too-many-agents") || name.startsWith("too_many_agents");
        }
        return false;
    }

    /** Copies while hashing, refusing a copy whose digest differs, and makes it durable. */
    private static void copy(Path from, Path to, String sha, String changed) throws IOException {
        MessageDigest digest = digest();
        try (InputStream in = Files.newInputStream(from);
             FileChannel out = FileChannel.open(to, WRITE, CREATE_NEW)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
                ByteBuffer bytes = ByteBuffer.wrap(buffer, 0, n);
                while (bytes.hasRemaining()) out.write(bytes);
            }
            out.force(true);
        }
        if (!sha.equals(HexFormat.of().formatHex(digest.digest()))) {
            Files.deleteIfExists(to);
            throw new Refusal(changed);
        }
    }

    /** A move that waits out a scanner or a closing game briefly holding the file on Windows. */
    private static void move(Path from, Path to, CopyOption... options) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try { Files.move(from, to, options); return; }
            catch (FileSystemException e) { retry(e, attempt); }
        }
    }

    /** Rethrows unless Windows may be holding the file for a moment, then waits before the next attempt. */
    private static void retry(FileSystemException e, int attempt) throws IOException {
        if (!WINDOWS || attempt >= 20 || e instanceof FileAlreadyExistsException || e instanceof NoSuchFileException
                || e instanceof AtomicMoveNotSupportedException) throw e;
        pause(250L * Math.min(attempt, 4));
    }

    /** Our temporary files a crash left in mods. Only while no helper is swapping. */
    private static void sweep(Path mods) throws IOException {
        try (Stream<Path> files = Files.list(mods)) {
            for (Path file : files.filter(f -> f.getFileName().toString().matches(Pattern.quote(PART) + "[a-f0-9]{16}")).toList()) {
                if (Files.isRegularFile(file, NOFOLLOW_LINKS)) Files.delete(file);
            }
        }
    }

    static Path folder(Path game) throws IOException {
        Path base = plainDirectory(Files.createDirectories(game.toRealPath().resolve("too-many-agents")));
        return plainDirectory(Files.createDirectories(base.resolve("update")));
    }

    private static Path plainDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !path.toRealPath().equals(path)) throw new Refusal(path + " is not a plain folder");
        return path;
    }

    /** A regular file that is neither a symbolic link nor hard linked anywhere else. */
    private static boolean plainFile(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) return false;
        try { return ((Number) Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS)).intValue() == 1; }
        catch (UnsupportedOperationException | IllegalArgumentException noUnixView) { return true; }
    }

    private static Path realParent(Path path) throws IOException {
        Path parent = path.toAbsolutePath().normalize().getParent();
        return parent == null ? null : parent.toRealPath();
    }

    /** Makes a rename durable where the platform allows syncing a folder. */
    private static void sync(Path folder) {
        try (FileChannel channel = FileChannel.open(folder, READ)) { channel.force(true); }
        catch (IOException | UnsupportedOperationException unsupported) {}
    }

    private static Path java() throws IOException {
        Path bin = Path.of(System.getProperty("java.home")).toAbsolutePath().resolve("bin");
        for (String name : WINDOWS ? List.of("javaw.exe", "java.exe") : List.of("java")) {
            if (Files.isRegularFile(bin.resolve(name))) return bin.resolve(name);
        }
        throw new IOException("No java executable in " + bin);
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest = digest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Writes whole or not at all. */
    private static void write(Path file, String text) throws IOException {
        Path part = file.resolveSibling(file.getFileName() + ".part");
        Files.deleteIfExists(part);
        Files.writeString(part, text + "\n", CREATE_NEW);
        move(part, file, ATOMIC_MOVE, REPLACE_EXISTING);
    }

    private static String read(Path file) throws IOException {
        if (Files.size(file) > 4096) throw new IOException("Invalid update status.");
        return Files.readString(file).strip();
    }

    private static void log(String line) { System.out.println(Instant.now() + " " + line); }

    private static void pause(long ms) throws InterruptedIOException {
        try { Thread.sleep(ms); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }
}
