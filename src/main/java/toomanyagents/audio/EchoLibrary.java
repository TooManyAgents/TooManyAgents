package toomanyagents.audio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.zip.ZipFile;
import toomanyagents.BbSetup;
import toomanyagents.Downloads;

/**
 * WebRTC's native audio processing library for this platform, which cancels echo. It downloads once, the first time
 * the player talks, or from the Download button in settings: about 9 MB from Maven Central, pinned by size
 * and SHA-256 in echo.json. It lives with the mod's other downloads, shared by every Minecraft on this computer.
 */
public final class EchoLibrary {
    public enum State { UNSUPPORTED, MISSING, DOWNLOADING, READY, FAILED }

    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final JsonObject PINS = pins();
    /** What the player reads where it can't run, or was downloaded and didn't load. */
    public static final String CANT_RUN = "Can't run on this computer, you may get some background noise so you may want to use push to talk.";
    private static final String RELEASE = PINS.get("release").getAsString(), PLATFORM = platform();
    private static volatile boolean downloading;
    private static volatile int percent;
    private static volatile String failure = "";

    private EchoLibrary() {}

    public static State state() {
        if (!PINS.getAsJsonObject("platforms").has(PLATFORM)) return State.UNSUPPORTED;
        if (downloading) return State.DOWNLOADING;
        if (ready()) return State.READY;
        return failure.isEmpty() ? State.MISSING : State.FAILED;
    }

    /** How far the download is, 0 to 100. */
    public static int percent() { return percent; }

    /** Why the last download failed, as the player reads it. */
    public static String failure() { return failure; }

    /** The download's size in megabytes, for the button that starts it. */
    public static int megabytes() {
        var pin = PINS.getAsJsonObject("platforms").getAsJsonObject(PLATFORM);
        return pin == null ? 0 : Math.round(pin.get("size").getAsLong() / 1e6F);
    }

    /** The folder holding the library, once it is there. */
    static Path folder() { return Downloads.components(BbSetup.home()).resolve("echo").resolve(RELEASE + "-" + PLATFORM); }

    /** The library itself, named as webrtc-java's loader looks for it in {@link #folder}. */
    private static Path library() { return folder().resolve(System.mapLibraryName("webrtc-java-" + PLATFORM)); }

    // Asked often, so the folder is looked at only every couple of seconds until the library is there.
    private static volatile boolean ready;
    private static volatile long lookedAt;

    private static boolean ready() {
        if (ready || System.currentTimeMillis() - lookedAt < 2000) return ready;
        lookedAt = System.currentTimeMillis();
        return ready = Files.isRegularFile(library());
    }

    /** Downloads the library in the background. */
    public static synchronized void download() {
        if (state() != State.MISSING && state() != State.FAILED) return;
        downloading = true;
        percent = 0;
        failure = "";
        Thread.ofPlatform().daemon().name("Too Many Agents echo download").start(() -> {
            try { install(); }
            catch (Exception failed) {
                LOG.warn("Could not download the echo cancellation library", failed);
                failure = failed instanceof Downloads.Unavailable ? failed.getMessage() : "It couldn't be saved in " + folder().getParent() + ". Check that the disk has room and try again.";
            }
            finally {
                // Looked at again now, not a couple of seconds from now.
                lookedAt = 0;
                downloading = false;
            }
        });
    }

    /** One Minecraft at a time installs; another waits for it, then finds the library there. */
    private static void install() throws IOException, InterruptedException {
        Path parent = Files.createDirectories(folder().getParent());
        try (var channel = FileChannel.open(parent.resolve("install.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            if (!Files.isRegularFile(library())) installNow(parent);
        }
    }

    /** The caller holds the install lock, so whatever another install left here was abandoned. */
    private static void installNow(Path parent) throws IOException, InterruptedException {
        var pin = PINS.getAsJsonObject("platforms").getAsJsonObject(PLATFORM);
        Path folder = folder(), archive = parent.resolve(RELEASE + "-" + PLATFORM + ".jar"), unpacked = parent.resolve(folder.getFileName() + ".part");
        for (var abandoned : new Path[] {archive, archive.resolveSibling(archive.getFileName() + ".part"), unpacked, folder}) Downloads.discard(abandoned);
        String path = PINS.get("path").getAsString().replace("{release}", RELEASE).replace("{platform}", PLATFORM);
        try {
            Downloads.fetchMaven(path, archive, pin.get("size").getAsLong(), pin.get("sha256").getAsString(),
                (done, total) -> percent = total > 0 ? (int) Math.min(99, done * 100 / total) : 0);
            Files.createDirectories(unpacked);
            // Only the library itself, which sits at the archive's top.
            try (var zip = new ZipFile(archive.toFile())) {
                for (var entries = zip.entries(); entries.hasMoreElements(); ) {
                    var entry = entries.nextElement();
                    if (entry.isDirectory() || entry.getName().contains("/")) continue;
                    try (var in = zip.getInputStream(entry)) { Files.copy(in, unpacked.resolve(entry.getName())); }
                }
            }
            if (!Files.isRegularFile(unpacked.resolve(library().getFileName()))) throw new IOException("The download has no library for " + PLATFORM);
            Downloads.publish(unpacked, folder);
        } finally {
            Downloads.discard(archive);
            Downloads.discard(unpacked);
        }
    }

    private static JsonObject pins() {
        try (var in = EchoLibrary.class.getResourceAsStream("/too_many_agents/echo.json")) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException | RuntimeException failure) { throw new IllegalStateException("echo.json is unreadable", failure); }
    }

    /** This platform as the library's builds name it. */
    private static String platform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT), arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        String system = os.contains("win") ? "windows" : os.contains("mac") ? "macos" : "linux";
        String cpu = arch.equals("aarch64") || arch.equals("arm64") ? "aarch64" : arch.startsWith("arm") ? "aarch32" : "x86_64";
        return system + "-" + cpu;
    }
}
