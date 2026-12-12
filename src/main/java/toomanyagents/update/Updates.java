package toomanyagents.update;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.*;
import java.security.SignatureException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.language.IModInfo;
import toomanyagents.BbSetup;
import toomanyagents.Components;
import toomanyagents.Downloads;
import toomanyagents.ui.UpdateScreen;

/** One update per client. Only a verified release the player accepted can be scheduled. */
public final class Updates {
    public enum Phase { CHECKING, CURRENT, AVAILABLE, DOWNLOADING, READY, FAILED, BLOCKED }
    public record View(Phase phase, String version, String notes, String size, String message, int percent, boolean prompt) {}

    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private static final Path GAME = FMLPaths.GAMEDIR.get().toAbsolutePath().normalize();
    private static volatile View view = new View(Phase.CHECKING, "", "", "", "", -1, false);
    private static Path home, jar;
    private static String current, target, game, loader;
    private static String original;
    private static AutoCloseable playing;
    private static Release release;
    private static String acceptedDigest;
    // Only the client thread decides when to show the screen. It never republishes a worker's result.
    private static boolean shown, required;

    private Updates() {}

    /** Before either shared component starts. The instance lease is released by the OS when the game exits. */
    public static void start(IModInfo mod, Path sharedHome) {
        home = sharedHome;
        current = mod.getVersion().toString();
        target = String.valueOf(mod.getModProperties().get("minecraft"));
        game = net.minecraft.SharedConstants.getCurrentVersion()./*? if >=1.21.6 {*/name/*?} else {*//*getName*//*?}*/();
        loader = ModList.get().getModContainerById("neoforge").orElseThrow().getModInfo().getVersion().toString();
        jar = mod.getOwningFile().getFile().getFilePath().toAbsolutePath().normalize();
        try { Components.launched(home, current); }
        catch (IOException e) { LOG.warn("Could not record this Too Many Agents version", e); }
        Thread.ofPlatform().daemon().name("too-many-agents-update").start(() -> {
            try {
                playing = Install.playing(GAME);
                original = Install.sha256(jar);
                String error = Install.failure(GAME, original);
                if (error != null) {
                    status(Phase.FAILED, error, -1, true);
                    return;
                }
            } catch (Exception e) { LOG.warn("Could not prepare for in-game updates", e); }
            check();
        });
    }

    public static View view() { return view; }

    public static boolean required() { return required; }

    /** Defer the first-run prompt while checking. The vanilla menu remains usable even on a slow connection. */
    public static TitleScreen tick() {
        var mc = Minecraft.getInstance();
        if (!required && BbSetup.get().view().action() == BbSetup.Action.UPDATE_MOD) {
            required = true;
            shown = mc.gui.screen() instanceof UpdateScreen;
            if (view.phase() == Phase.CURRENT) retry();
        }
        if (mc.gui.overlay() != null || !(mc.gui.screen() instanceof TitleScreen title)) return null;
        var result = view;
        if (result.phase() == Phase.CHECKING) return null;
        boolean failed = result.phase() == Phase.FAILED || result.phase() == Phase.BLOCKED;
        if (result.phase() == Phase.DOWNLOADING || result.phase() == Phase.READY
            || !shown && (result.prompt() || required && failed)) {
            open(title);
            return null;
        }
        return title;
    }

    public static void open(Screen back) {
        shown = true;
        if (view.phase() == Phase.CURRENT) retry();
        Minecraft.getInstance().gui.setScreen(new UpdateScreen(back));
    }

    public static void retry() {
        if (view.phase() != Phase.CURRENT && view.phase() != Phase.FAILED) return;
        status(acceptedDigest == null ? Phase.CHECKING : Phase.DOWNLOADING, "Checking for updates…", -1);
        Thread.ofPlatform().daemon().name("too-many-agents-recheck").start(Updates::check);
    }

    private static void check() {
        try {
            if (!Release.signedBuild()) {
                status(Phase.BLOCKED, "This build has no release key. Install a published version to get in-game updates.", -1);
                return;
            }
            release = Release.check(current, target, game, loader, home);
            String latest = Components.latest(home);
            if (Components.compare(latest, release == null ? current : release.version()) > 0)
                status(Phase.FAILED, "This computer needs Too Many Agents " + latest + " or later. Check again when it's available.", -1);
            else if (release != null && release.sha256().equals(acceptedDigest)) stage();
            else {
                acceptedDigest = null;
                status(release == null ? Phase.CURRENT : Phase.AVAILABLE, "", -1);
            }
        } catch (Release.Incompatible e) {
            status(Phase.BLOCKED, e.getMessage(), -1, e.updateLoader);
        } catch (Exception e) {
            LOG.warn("Could not check for Too Many Agents updates", e);
            String message = e instanceof SignatureException ? "Could not verify the update signature. Nothing was installed."
                : "Could not check for updates. Check your connection and try again.";
            status(Phase.FAILED, message, -1);
        }
    }

    private static void status(Phase phase, String message, int percent) {
        status(phase, message, percent, phase == Phase.AVAILABLE);
    }

    private static void status(Phase phase, String message, int percent, boolean prompt) {
        var item = release;
        view = new View(phase, item == null ? "" : item.version(), item == null ? "" : item.notes(),
            item == null ? "" : item.size(), message, percent, prompt);
    }

    public static void download() {
        if (view.phase() != Phase.AVAILABLE) return;
        acceptedDigest = release.sha256();
        status(Phase.DOWNLOADING, "Starting download…", 0);
        Thread.ofPlatform().daemon().name("too-many-agents-download").start(Updates::stage);
    }

    /** Retry the same bytes on request. A different release always needs its own Update now click. */
    private static void stage() {
        try {
            if (playing == null || original == null) {
                status(Phase.BLOCKED, "This installation could not be checked. Update it through your launcher.", -1);
                return;
            }
            var folder = Install.folder(GAME);
            try (var reservation = Install.reserve(folder)) {
                if (reservation == null) throw new IOException("Another game is already updating this installation.");
                Install.preflight(GAME, jar, original);
                Path file = folder.resolve("download.jar");
                // A launcher may have terminated a previous helper. Only reuse today's signed bytes.
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != release.bytes()
                    || !release.sha256().equals(Install.sha256(file))) {
                    Downloads.fetch(release.url(), file, release.bytes(), release.sha256(), (done, total) -> {
                        int percent = (int) (100 * done / total);
                        status(Phase.DOWNLOADING, "Downloading " + percent + "%", percent);
                    });
                }
                status(Phase.DOWNLOADING, "Verifying the update…", 100);
                release.validate(file);
                if (Components.compare(Components.latest(home), release.version()) > 0)
                    throw new IOException("Another game has a newer release. Check for updates again.");
                Install.schedule(GAME, jar, file, original, release.sha256(), release.filename());
            }
            status(Phase.READY, "", 100);
        } catch (Install.Refusal e) {
            status(Phase.BLOCKED, e.getMessage(), -1);
        } catch (Exception e) {
            LOG.warn("Could not stage Too Many Agents update", e);
            status(Phase.FAILED, e instanceof IOException && !(e instanceof FileSystemException) && e.getMessage() != null
                ? e.getMessage() : "Could not prepare the update. Your current mod is unchanged.", -1);
        }
    }
}
