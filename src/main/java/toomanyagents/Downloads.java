package toomanyagents;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/**
 * What the mod downloads instead of carrying in its JAR: the agent runtime (Node.js and BB) and the browser screens use.
 * Each is downloaded only once the player agrees, and that one agreement covers the versions later releases of the mod
 * pin, which then install as Minecraft starts. Every download is pinned to a checksum. All of it lives in one home,
 * shared by every Minecraft instance and version on this computer. Nothing here needs Minecraft, so the installers run
 * on their own too.
 */
public final class Downloads {
    /** The two downloads the player agrees to separately. */
    public enum Part {
        AGENTS("agents"), BROWSER("browser");
        final String file;
        Part(String file) { this.file = file; }
    }

    /** Bytes so far and the total, or -1 while it isn't known. */
    public interface Progress { void bytes(long done, long total); }

    /** What an installation is doing. WAITING: another Minecraft is installing the same thing. */
    public enum Stage { WAITING, DOWNLOADING, UNPACKING, INSTALLING }

    /** An installation's progress: its stage, a percentage or -1 when unknown, and a line for the player. */
    public record Step(Stage stage, int percent, String message) {
        public static Step of(Stage stage, String what, long done, long total) {
            int percent = total > 0 ? (int) Math.min(99, done * 100 / total) : -1;
            return new Step(stage, percent, percent >= 0 ? what + " " + percent + "%" : what);
        }
    }

    /** How long a download may wait to connect, and then for each next byte, before it fails and can be tried again. */
    private static final int CONNECT_MS = 20_000, READ_MS = 30_000;
    /** Where Maven Central's files are: Google's mirror of it, then Maven Central itself. */
    private static final String[] MAVEN = {"https://maven-central.storage-download.googleapis.com/maven2/", "https://repo.maven.apache.org/maven2/"};
    /** How long to wait before asking them all again, each time. */
    private static final int[] AGAIN_MS = {2_000, 10_000};

    private Downloads() {}

    /** Where downloaded parts live in a home, apart from the player's own data there. */
    public static Path components(Path home) { return home.resolve("components"); }

    /** Each part's agreement is a file of its own, so two games agreeing at once can't undo each other's. */
    public static boolean agreed(Path home, Part part) { return Files.isRegularFile(home.resolve("consent").resolve(part.file)); }

    /** Records the agreement whole or not at all: a failed write leaves no file that would count. */
    public static void agree(Path home, Part part) throws IOException {
        Path file = home.resolve("consent").resolve(part.file);
        Files.createDirectories(file.getParent());
        Path pending = Files.createTempFile(file.getParent(), part.file, ".part");
        try {
            Files.writeString(pending, Instant.now() + "\n");
            try { Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { discard(pending); }
    }

    /** Publish a finished installation under the install lock. On Windows a scanner may briefly hold a new binary. */
    public static void publish(Path pending, Path target) throws IOException, InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                try { Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE); }
                catch (AtomicMoveNotSupportedException unavailable) { Files.move(pending, target); }
                return;
            } catch (AccessDeniedException busy) {
                if (attempt >= 7 || !System.getProperty("os.name").startsWith("Windows")) throw busy;
                Thread.sleep(100L * attempt);
            }
        }
    }

    /** Only our temporary directories and archives. The caller holds this component's install lock. */
    public static void clearAbandoned(Path folder) throws IOException {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return;
        try (var entries = Files.list(folder)) {
            for (var entry : entries.toList()) {
                String name = entry.getFileName().toString();
                if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    if (name.matches("extract-\\d+")) discard(entry);
                } else if (name.matches("node-v\\d+\\.\\d+\\.\\d+-(darwin|linux|win)-(arm64|x64)\\.(tar\\.gz|zip)(\\.part)?")
                    || name.matches("(macosx|linux|windows)-(arm64|amd64|arm|i386)\\.jar(\\.part)?")) discard(entry);
            }
        }
    }

    /** Leftover staging files can wait for the next install. Don't hide the original error, or fail a successful install. */
    public static void discard(Path path) {
        try { delete(path); }
        catch (IOException failure) {
            System.getLogger(Downloads.class.getName()).log(System.Logger.Level.WARNING, "Could not clear " + path, failure);
        }
    }

    /** Why a source didn't give a download, as the player reads it. Another try or another source may do better. */
    public static final class Unavailable extends IOException {
        Unavailable(String message) { super(message); }
    }

    /** Downloads a file of Maven Central's, by its path there, from whichever source has it whole, asking each a few times. */
    public static void fetchMaven(String path, Path target, long size, String sha256, Progress progress) throws IOException, InterruptedException {
        for (int round = 0; ; round++) {
            Unavailable last = null;
            for (var source : MAVEN) {
                try { fetch(URI.create(source + path), target, size, sha256, progress); return; }
                catch (Unavailable failure) {
                    System.getLogger(Downloads.class.getName()).log(System.Logger.Level.WARNING, "Could not download " + source + path, failure);
                    last = failure;
                }
            }
            if (round == AGAIN_MS.length) throw last;
            Thread.sleep(AGAIN_MS[round]);
        }
    }

    /** Downloads url into target, which only takes its name once the bytes match the pinned size and SHA-256. */
    public static void fetch(URI url, Path target, long size, String sha256, Progress progress) throws IOException, InterruptedException {
        Files.createDirectories(target.getParent());
        Path pending = target.resolveSibling(target.getFileName() + ".part");
        // URLConnection, unlike HttpClient's streamed bodies, fails a read that waits too long.
        var connection = (HttpURLConnection) url.toURL().openConnection();
        connection.setConnectTimeout(CONNECT_MS);
        connection.setReadTimeout(READ_MS);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("User-Agent", "Too Many Agents");
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        long done = 0;
        // Anything that fails before an answer, such as a proxy refusing the tunnel, is the network's.
        int status;
        try { status = connection.getResponseCode(); }
        catch (IOException failure) {
            connection.disconnect();
            throw network(failure, "Could not reach " + url.getHost() + ". Check your internet connection and try again.");
        }
        if (status != 200) {
            connection.disconnect();
            throw new Unavailable(url.getHost() + " couldn't provide the download (HTTP " + status + "). Try again later.");
        }
        try (var input = connection.getInputStream(); var output = Files.newOutputStream(pending, StandardOpenOption.CREATE_NEW)) {
            long total = size > 0 ? size : connection.getContentLengthLong();
            var buffer = new byte[1 << 16];
            long reported = 0;
            while (true) {
                int read;
                try { read = input.read(buffer); }
                catch (IOException failure) {
                    throw network(failure, "The connection to " + url.getHost() + " stopped. Check your internet connection and try again.");
                }
                if (read < 0) break;
                if (Thread.interrupted()) throw new InterruptedException();
                output.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                done += read;
                if (size > 0 && done > size) throw new Unavailable("The download from " + url.getHost() + " arrived damaged. Try again.");
                if (done - reported >= 1 << 20) { progress.bytes(done, total); reported = done; }
            }
        } catch (IOException | InterruptedException | RuntimeException failure) {
            discard(pending);
            throw failure;
        } finally { connection.disconnect(); }
        String found = HexFormat.of().formatHex(digest.digest());
        if (size > 0 && done != size || !found.equalsIgnoreCase(sha256)) {
            discard(pending);
            throw new Unavailable("The download from " + url.getHost() + " arrived damaged. Try again.");
        }
        Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * A network failure as the player reads it. The original stays attached as suppressed, so logs keep it while the
     * player's message, which a cause would replace, comes first.
     */
    private static Unavailable network(IOException failure, String message) {
        var friendly = new Unavailable(message);
        friendly.addSuppressed(failure);
        return friendly;
    }

    public static void delete(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        // Walk without following symbolic links. On Windows also keep junctions from taking us outside the install.
        Path parent = FileSystems.getDefault().getSeparator().equals("\\") ? directory.getParent().toRealPath() : null;
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (parent != null && !dir.toRealPath().equals(parent.resolve(directory.getParent().relativize(dir)))) {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
