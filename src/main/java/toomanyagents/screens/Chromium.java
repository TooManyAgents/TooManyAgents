package toomanyagents.screens;

import toomanyagents.screens.Screen.Place;

import com.mojang.logging.LogUtils;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import me.friwi.jcefmaven.CefAppBuilder;
import me.friwi.jcefmaven.MavenCefAppHandlerAdapter;
import net.minecraft.client.Minecraft;
import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.CefSettings;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.browser.CefMessageRouter;
import org.cef.browser.CefRequestContext;
import org.cef.browser.ScreenBrowser;
import org.cef.callback.CefBeforeDownloadCallback;
import org.cef.callback.CefContextMenuParams;
import org.cef.callback.CefDownloadItem;
import org.cef.callback.CefDownloadItemCallback;
import org.cef.callback.CefFileDialogCallback;
import org.cef.callback.CefJSDialogCallback;
import org.cef.callback.CefMenuModel;
import org.cef.callback.CefQueryCallback;
import org.cef.callback.CefSchemeRegistrar;
import org.cef.handler.CefContextMenuHandlerAdapter;
import org.cef.handler.CefKeyboardHandler;
import org.cef.handler.CefKeyboardHandlerAdapter;
import org.cef.handler.CefDialogHandler;
import org.cef.handler.CefDisplayHandlerAdapter;
import org.cef.handler.CefDownloadHandlerAdapter;
import org.cef.handler.CefJSDialogHandlerAdapter;
import org.cef.handler.CefLoadHandlerAdapter;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.cef.handler.CefMessageRouterHandlerAdapter;
import org.cef.handler.CefRequestHandler;
import org.cef.handler.CefRequestHandlerAdapter;
import org.cef.handler.CefRequestContextHandlerAdapter;
import org.cef.handler.CefResourceRequestHandler;
import org.cef.handler.CefResourceRequestHandlerAdapter;
import org.cef.misc.BoolRef;
import org.cef.network.CefRequest;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.linux.DynamicLinkLoader;
import org.slf4j.Logger;

/**
 * The one embedded Chromium shared by every screen, started on first use off the render thread. It is downloaded only
 * once the player agrees, which also covers the newer builds later versions of the mod pin: those download in the
 * background as Minecraft starts. Each build is pinned to its checksum in chromium.json and installed beside the
 * player's other downloads, shared by every Minecraft on this computer.
 * macOS loads its native libraries on the main thread before a world starts (preload); startup needs the main event loop.
 */
final class Chromium {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Path HOME = toomanyagents.BbSetup.home();
    private static final Path PROFILE = toomanyagents.LocalState.root().resolve("browser-profile");
    /** Present while the profile's data waits to be removed as the browser next starts. */
    private static final Path CLEAR = PROFILE.resolveSibling("browser-profile-clear");
    /** Whether Chromium has opened the profile in this game, after which its files can't be removed until the next. */
    private static volatile boolean profileOpen;
    /** Held while the profile is opened or its data removed, which can take a while; never by the render thread for long. */
    private static final Object PROFILE_LOCK = new Object();
    static final int FPS = 60;

    /** WAITING: starting needs a download the player hasn't agreed to yet. FAILED: starting failed; see installFailed. */
    /** UPDATE_MOD: a newer release of the mod replaced the build this one pins; screens wait for the mod's update. */
    enum Phase { OFF, WAITING, STARTING, READY, FAILED, STOPPED, UPDATE_MOD }
    /** What starting would download: nothing, the browser, or the newer one this version of the mod needs. */
    enum Download { NONE, INSTALL, UPDATE }
    private static volatile Phase phase = Phase.OFF;
    private static volatile Download download;
    private static volatile String progress = "Starting browser";
    /** The download's stage and percentage while one is under way; -1 when unknown. */
    private static volatile toomanyagents.Downloads.Stage stage = toomanyagents.Downloads.Stage.DOWNLOADING;
    private static volatile int percent = -1;
    /** The download under way, or the last one; null before any. */
    private static java.util.concurrent.CompletableFuture<Void> installation;
    /** Downloading or extracting the browser, which nothing can cut short. */
    private static volatile boolean installing;
    /** The last download failed, so it can be tried again in this game. */
    private static volatile boolean installFailed;
    private static volatile CefApp app;
    private static volatile CefClient client;
    private static final Map<CefBrowser, ScreenView> views = new ConcurrentHashMap<>();
    private static final java.util.Set<ScreenBrowser> closing = ConcurrentHashMap.newKeySet();
    /** Hidden pages playing other players' shared screens' sound (ScreenHearing). They load bundled files and nothing else. */
    private static final java.util.Set<ScreenBrowser> hearing = ConcurrentHashMap.newKeySet();
    /** Browsers showing pages other players share as links (ScreenLink). They never reach this machine's network. */
    private static final java.util.Set<CefBrowser> shared = ConcurrentHashMap.newKeySet();
    private static final AtomicLong deniedNavigations = new AtomicLong(), deniedRequests = new AtomicLong();

    // Reports focused fields and trees, so clicking one routes keyboard input to the page. Every page emulates
    // focus (ScreenBrowser.freeze), so clicking a field that already has focus moves none; each click reports as well.
    // Focus inside an iframe never reaches the top document. New windows open in the same screen:
    // jcef cancels popups from windowless browsers before we could redirect them.
    private static final String PAGE_SCRIPT = """
        (() => {
          if (window.__screen || !window.cefQuery) return;
          window.__screen = true;
          document.addEventListener('click', e => {
            const link = e.target.closest && e.target.closest('a[target]');
            if (!link || /^_(self|parent|top)$/i.test(link.target)) return;
            let named = false;
            try { named = link.target !== '_blank' && !!top.frames[link.target]; } catch {}
            if (!named) link.target = '_top';
          }, true);
          window.open = url => { if (url) top.location.href = new URL(url, location.href).href; return top; };
          const takesKeys = e => !!e && (e.matches('[role="tree"], [role="treeitem"]') || e.isContentEditable || e.tagName === 'TEXTAREA' || (e.tagName === 'INPUT' &&
            !/^(button|checkbox|radio|submit|reset|file|image|color|range|hidden)$/i.test(e.type)));
          const report = () => {
            let e = document.activeElement;
            while (e && e.shadowRoot && e.shadowRoot.activeElement) e = e.shadowRoot.activeElement;
            window.cefQuery({request: 'screen-editing:' + (document.hasFocus() && takesKeys(e) ? 1 : 0)});
          };
          document.addEventListener('focusin', report, true);
          document.addEventListener('focusout', () => setTimeout(report, 0), true);
          document.addEventListener('pointerdown', () => setTimeout(report, 0), true);
        })();
        """;

    private static final String CAPTURE_SCRIPT = script("capture.js");

    /** A script this mod runs in pages. */
    static String script(String name) {
        try (var stream = Chromium.class.getResourceAsStream("/assets/too_many_agents/browser/" + name)) {
            return new String(java.util.Objects.requireNonNull(stream).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    static Phase phase() { return phase; }

    /** Startup runs on its own thread and the game can close meanwhile, so each change checks the phase it leaves. */
    private static synchronized boolean advance(Phase from, Phase to) {
        if (phase != from) return false;
        phase = to;
        return true;
    }
    /** The player's own pages, and the copies of pages others share as links, which don't take the room of their own. */
    static int browsers() { return views.size() - shared.size(); }
    static int sharedBrowsers() { return shared.size(); }
    static String progress() { return progress; }
    static toomanyagents.Downloads.Stage stage() { return stage; }
    static int percent() { return percent; }

    private static void step(toomanyagents.Downloads.Step step) {
        stage = step.stage();
        percent = step.percent();
        progress = step.message();
    }
    static long deniedNavigations() { return deniedNavigations.get(); }
    static long deniedRequests() { return deniedRequests.get(); }

    /**
     * Chromium's PDF viewer, which a web page's PDF loads in a frame of its own. Allowed only there, never as the
     * page itself; agents' DevTools can't reach that frame's separate process without the refused Target domain.
     */
    private static boolean pdfViewer(String url, CefFrame frame) {
        return frame != null && !frame.isMain() && url.startsWith("chrome-extension://mhjfbmdgcfjbbpaeojofohoefgiehjai/");
    }

    static void start() {
        if (installFailed || !advance(Phase.OFF, Phase.STARTING)) return;
        // Before any use: a newer release may have replaced this one's build, even one still installed.
        if (updateRequired()) return;
        if (!agreed() && download() != Download.NONE) {
            advance(Phase.STARTING, Phase.WAITING);
            return;
        }
        Thread.ofPlatform().daemon().name("too-many-agents-chromium").start(Chromium::startNow);
    }

    static boolean agreed() { return toomanyagents.Downloads.agreed(HOME, toomanyagents.Downloads.Part.BROWSER); }

    /** The player's yes to downloading the browser and its updates, which then starts, or tries again after the download failed. */
    static synchronized void agree() {
        if (installing || phase != Phase.WAITING && phase != Phase.OFF && !retryable()) return;
        progress = "Starting browser";
        percent = -1;
        installFailed = false;
        phase = Phase.STARTING;
        Thread.ofPlatform().daemon().name("too-many-agents-chromium").start(() -> {
            if (updateRequired()) return;
            try {
                if (!agreed()) toomanyagents.Downloads.agree(HOME, toomanyagents.Downloads.Part.BROWSER);
            } catch (java.io.IOException failure) {
                LOG.error("Could not record the browser download's consent", failure);
                progress = "Could not save your choice in " + HOME + ".";
                installFailed = true;
                advance(Phase.STARTING, Phase.FAILED);
                return;
            }
            startNow();
        });
    }

    /** A retry, or another instance agreed while this one was waiting. The installer rechecks under its lock. */
    static void resume() {
        refresh();
        if (phase == Phase.UPDATE_MOD) return;
        if (retryable() || download() != Download.NONE && !installing && agreed()) agree();
    }

    /** Another game may have installed or replaced the browser since this game opened. */
    static synchronized void refresh() {
        if (installing || phase != Phase.OFF && phase != Phase.WAITING && !retryable()) return;
        if (updateRequired()) return;
        if (download() == Download.NONE) return;
        download = check();
        if (download != Download.NONE) return;
        installFailed = false;
        if (phase != Phase.OFF) {
            phase = Phase.OFF;
            start();
        }
    }

    /** As Minecraft starts: downloads the build this mod pins in the background, if the player has agreed and it is missing. */
    static void installEarly() {
        if (updateRequired()) return;
        if (download() == Download.NONE) Thread.ofPlatform().daemon().name("too-many-agents-chromium-record").start(() -> {
            recordInstalled();
            prune();
        });
        else if (agreed()) install();
    }

    /** Why this release can't install its build: a newer release of the mod replaced it. Null when it can. */
    private static String updateMod() {
        return toomanyagents.Components.updateMod(HOME, toomanyagents.Downloads.Part.BROWSER, toomanyagents.BbSetup.version(), release());
    }

    private static synchronized boolean updateRequired() {
        if (phase == Phase.UPDATE_MOD) return true;
        String update = updateMod();
        if (update == null) return false;
        if (phase != Phase.STOPPED && phase != Phase.READY) {
            installFailed = false;
            progress = update;
            phase = Phase.UPDATE_MOD;
        }
        return true;
    }

    /** Clears the builds this one replaced. On the thread that installed or recorded it, which let go of its lock. */
    private static void prune() { toomanyagents.Components.pruneBrowser(HOME, release()); }

    /** This game uses its build from now until it closes, so no other game clears it away. Before its first use. */
    private static Path use() {
        var dir = installDir();
        try { toomanyagents.Components.use(HOME, dir); }
        catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
        return dir;
    }

    /** This release's build is installed, which an older release must not replace. */
    private static void recordInstalled() {
        try { toomanyagents.Components.installed(HOME, toomanyagents.Downloads.Part.BROWSER, toomanyagents.BbSetup.version(), release()); }
        catch (toomanyagents.Components.UpdateRequired newer) { updateRequired(); }
        catch (java.io.IOException failure) { LOG.warn("Could not record the browser's install", failure); }
    }

    /**
     * Removes screens' sign-ins, site data, history and cache. Once Chromium has the profile open, cookies go at once
     * and the rest as the browser next starts; this answers whether some waits. The marker comes first, so data a
     * removal couldn't reach goes at the next start.
     */
    static boolean clearBrowsingData() throws java.io.IOException {
        java.nio.file.Files.createDirectories(PROFILE.getParent());
        java.nio.file.Files.writeString(CLEAR, "");
        if (profileOpen) {
            if (phase == Phase.READY) org.cef.network.CefCookieManager.getGlobalManager().deleteCookies("", "");
            return true;
        }
        // Another game may have the profile open: then it waits for a start of this browser.
        if (inUse()) return true;
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            synchronized (PROFILE_LOCK) {
                if (profileOpen) return;
                try { deleteProfile(); }
                catch (java.io.IOException failure) { LOG.warn("Could not clear screens' browsing data", failure); }
            }
        });
        return false;
    }

    /** Whether cleared data waits for the browser's next start. */
    static boolean clearWaiting() { return (profileOpen || inUse()) && java.nio.file.Files.exists(CLEAR); }

    /** Whether a Chromium, in this game or another, has the profile open: it holds a lock file there meanwhile. */
    private static boolean inUse() {
        return java.nio.file.Files.exists(PROFILE.resolve("SingletonLock"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
            || java.nio.file.Files.exists(PROFILE.resolve("lockfile"));
    }

    /** The bytes of sign-ins, site data, history and cache the profile keeps. Reads the disk, skipping what goes meanwhile. */
    static long browsingDataSize() {
        var total = new java.util.concurrent.atomic.AtomicLong();
        try {
            java.nio.file.Files.walkFileTree(PROFILE.resolve("Default"), new java.nio.file.SimpleFileVisitor<>() {
                @Override public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attributes) {
                    total.addAndGet(attributes.size());
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
                @Override public java.nio.file.FileVisitResult visitFileFailed(Path file, java.io.IOException failure) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (java.io.IOException ignored) {}
        return total.get();
    }

    /** Opens the saved profile, or one in memory when sign-ins last only until you quit, removing what was cleared first. */
    private static void openProfile(CefSettings settings) {
        boolean keep = !toomanyagents.TooManyAgentsClientSettings.get().keepSignIns().equals("session");
        synchronized (PROFILE_LOCK) {
            try {
                if (!keep || java.nio.file.Files.exists(CLEAR)) deleteProfile();
            } catch (java.io.IOException failure) {
                LOG.warn("Could not clear screens' browsing data", failure);
            }
            profileOpen = true;
        }
        settings.root_cache_path = PROFILE.toString();
        // An empty cache path keeps cookies, storage and cache in memory.
        settings.cache_path = keep ? settings.root_cache_path : "";
    }

    /** Deletes the profile's own data, then the marker. Chromium's components beside it, the same for anyone, stay. */
    private static void deleteProfile() throws java.io.IOException {
        var profile = PROFILE.resolve("Default");
        if (java.nio.file.Files.exists(profile)) try (var paths = java.nio.file.Files.walk(profile)) {
            for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(path);
        }
        java.nio.file.Files.deleteIfExists(CLEAR);
    }

    /** The download failed, and the player can try it again. A failed start of Chromium itself can't be redone in this game. */
    static boolean retryable() { return installFailed && !installing && phase != Phase.READY; }
    static boolean installing() { return installing; }

    private static volatile Path installDir;

    /**
     * Where this mod's pinned build is. Earlier versions of the mod installed theirs in home/cef: when that is the same
     * build for this computer, it is used where it is instead of downloading it again.
     */
    private static Path installDir() {
        var known = installDir;
        if (known != null) return known;
        try {
            var legacy = HOME.resolve("cef");
            if (java.nio.file.Files.exists(legacy) && installed(legacy)) return installDir = legacy;
        } catch (me.friwi.jcefmaven.UnsupportedPlatformException notUsable) { /* Our own then. */ }
        return installDir = toomanyagents.Downloads.components(HOME).resolve("chromium").resolve(release() + "-" + jcefPlatform());
    }

    private static String jcefPlatform() {
        try { return me.friwi.jcefmaven.EnumPlatform.getCurrentPlatform().getIdentifier(); }
        catch (me.friwi.jcefmaven.UnsupportedPlatformException unsupported) { return "unsupported"; }
    }

    private static final com.google.gson.JsonObject PINS = readPins();

    private static com.google.gson.JsonObject readPins() {
        try (var stream = Chromium.class.getResourceAsStream("/too_many_agents/chromium.json")) {
            return com.google.gson.JsonParser.parseString(new String(java.util.Objects.requireNonNull(stream).readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private static String release() { return PINS.get("release").getAsString(); }

    /** The size of this computer's download, rounded to megabytes; 150 when there is none. */
    static int downloadMegabytes() {
        var pin = PINS.getAsJsonObject("platforms").getAsJsonObject(jcefPlatform());
        return pin == null ? 150 : (int) Math.round(pin.get("size").getAsLong() / 1e6);
    }

    /** Starts the download, or returns the one under way. */
    private static synchronized java.util.concurrent.CompletableFuture<Void> install() {
        if (installing) return installation;
        installing = true;
        installFailed = false;
        String label = download() == Download.UPDATE ? "Updating browser" : "Downloading browser";
        step(new toomanyagents.Downloads.Step(toomanyagents.Downloads.Stage.DOWNLOADING, -1, label));
        installation = new java.util.concurrent.CompletableFuture<>();
        var done = installation;
        Thread.ofPlatform().daemon().name("too-many-agents-chromium-download").start(() -> {
            try {
                installNow(label);
                download = Download.NONE;
                progress = "Starting browser";
                installing = false;
                done.complete(null);
                prune();
            } catch (toomanyagents.Components.UpdateRequired newer) {
                // A newer release replaced the build while this game waited to install its own.
                progress = newer.getMessage();
                synchronized (Chromium.class) { if (phase == Phase.OFF || phase == Phase.STARTING) phase = Phase.UPDATE_MOD; }
                installing = false;
                done.completeExceptionally(newer);
            } catch (Throwable failure) {
                LOG.error("Could not download the browser", failure);
                progress = toomanyagents.ui.Errors.reasonOr(failure, "Could not download the browser.");
                installFailed = true;
                installing = false;
                done.completeExceptionally(failure);
            }
        });
        return done;
    }

    /**
     * Downloads this platform's pinned natives from Maven Central, checks them against chromium.json, and unpacks them as
     * jcefmaven would. One game at a time installs; another waits, then finds it installed.
     */
    private static void installNow(String label) throws Exception {
        String platform = me.friwi.jcefmaven.EnumPlatform.getCurrentPlatform().getIdentifier();
        var pin = PINS.getAsJsonObject("platforms").getAsJsonObject(platform);
        if (pin == null) throw new java.io.IOException("Too Many Agents has no browser for this computer (" + platform + ").");
        String release = release();
        if (!release.equals(me.friwi.jcefmaven.CefBuildInfo.fromClasspath().getReleaseTag()))
            throw new IllegalStateException("chromium.json pins " + release + " but the mod's jcef is another release.");
        Path dir = installDir(), folder = toomanyagents.Downloads.components(HOME).resolve("chromium");
        java.nio.file.Files.createDirectories(folder);
        try (var channel = java.nio.channels.FileChannel.open(folder.resolve("install.lock"), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)) {
            var free = channel.tryLock();
            if (free == null) step(new toomanyagents.Downloads.Step(toomanyagents.Downloads.Stage.WAITING, -1, "Waiting for another Minecraft to finish downloading"));
            try (var lock = free != null ? free : channel.lock()) {
                String update = updateMod();
                if (update != null) throw new toomanyagents.Components.UpdateRequired(update);
                if (!installed(dir)) fetchBuild(folder, dir, platform, release, pin, label);
                // Before letting go, so an older game waiting here finds it.
                toomanyagents.Components.write(HOME, toomanyagents.Downloads.Part.BROWSER, toomanyagents.BbSetup.version(), release);
            }
        }
    }

    /** Downloads, checks and unpacks the build. The caller holds the install lock. */
    private static void fetchBuild(Path folder, Path dir, String platform, String release, com.google.gson.JsonObject pin, String label) throws Exception {
        toomanyagents.Downloads.clearAbandoned(folder);
        Path jar = folder.resolve(platform + ".jar");
        String path = PINS.get("path").getAsString().replace("{platform}", platform).replace("{release}", release);
        try {
            toomanyagents.Downloads.fetchMaven(path, jar, pin.get("size").getAsLong(), pin.get("sha256").getAsString(),
                (bytes, total) -> step(toomanyagents.Downloads.Step.of(toomanyagents.Downloads.Stage.DOWNLOADING, label, bytes, total)));
            step(new toomanyagents.Downloads.Step(toomanyagents.Downloads.Stage.UNPACKING, -1, "Unpacking browser"));
            Path pending = java.nio.file.Files.createTempDirectory(folder, "extract-");
            try {
                boolean found = false;
                try (var zip = new java.util.zip.ZipInputStream(java.nio.file.Files.newInputStream(jar))) {
                    for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry())
                        if (entry.getName().endsWith(".tar.gz")) {
                            // The extractor closes the stream when it is done.
                            me.friwi.jcefmaven.impl.step.extract.TarGzExtractor.extractTarGZ(pending.toFile(), zip);
                            found = true;
                            break;
                        }
                }
                if (!found) throw new java.io.IOException("The browser download has no archive in it.");
                if (MAC) me.friwi.jcefmaven.impl.util.macos.UnquarantineUtil.unquarantine(pending.toFile());
                // jcefmaven's mark of a finished install, which its own check looks for.
                java.nio.file.Files.createFile(pending.resolve("install.lock"));
                if (!installed(pending)) throw new java.io.IOException("The browser download is incomplete. Try again.");
                // A damaged or older install under the same name goes first.
                toomanyagents.Downloads.delete(dir);
                toomanyagents.Downloads.publish(pending, dir);
            } finally {
                toomanyagents.Downloads.discard(pending);
            }
        } finally {
            toomanyagents.Downloads.discard(jar);
        }
    }

    private static final boolean MAC = System.getProperty("os.name", "").startsWith("Mac"), LINUX = System.getProperty("os.name", "").startsWith("Linux");
    /** Render thread only. */
    private static boolean preloadTried, preloaded;

    /**
     * macOS: loads Chromium's libraries on the main thread once the game has loaded, before a world starts, if the
     * browser is installed, so every Mac game with it maps them then. Chromium's allocator replaces the system malloc
     * zone as its framework loads; for a moment the system zone is unregistered, and another thread freeing memory then
     * aborts the game. Out of a world, few threads are. JCEF's own load of the framework later finds it loaded.
     */
    static void preloadEarly() {
        if (preloadTried || !MAC) return;
        preloadTried = true;
        try { preload(); }
        // Starting the browser tries again, and fails with the reason.
        catch (Throwable failure) { LOG.warn("Could not load Chromium's libraries early", failure); }
    }

    /**
     * On the main thread: JCEF's +load installs a mouse listener before its C++ globals are constructed, so loading it
     * on the event thread keeps mouse events from reaching it half-initialized (SIGSEGV).
     */
    private static void preload() {
        if (preloaded || phase == Phase.UPDATE_MOD || download() != Download.NONE) return;
        long started = System.nanoTime();
        var dir = use().toAbsolutePath();
        if (updateRequired()) return;
        System.load(dir.resolve("libjcef.dylib").toString());
        // RTLD_LAZY | RTLD_LOCAL | RTLD_FIRST, as JCEF's cef_load_library. 1.21.1's LWJGL lacks RTLD_FIRST.
        var framework = dir.resolve("Chromium Embedded Framework.framework/Chromium Embedded Framework").toString();
        if (org.lwjgl.system.macosx.DynamicLinkLoader.dlopen(framework, 0x105) == 0)
            throw new IllegalStateException("Could not load Chromium's framework: " + org.lwjgl.system.macosx.DynamicLinkLoader.dlerror());
        preloaded = true;
        LOG.debug("Loaded Chromium's libraries in {} ms", (System.nanoTime() - started) / 1_000_000);
    }

    /** Read once from the install itself, as jcefmaven decides whether to download, and nothing once it has installed. */
    static Download download() {
        var known = download;
        if (known == null) download = known = check();
        return known;
    }

    private static Download check() {
        try {
            if (installed(installDir())) return Download.NONE;
        } catch (me.friwi.jcefmaven.UnsupportedPlatformException unsupported) {
            return Download.NONE; // Starting reports it.
        }
        // Another build, which an earlier version of the mod installed.
        boolean earlier = java.nio.file.Files.exists(HOME.resolve("cef/build_meta.json"));
        try (var builds = java.nio.file.Files.list(toomanyagents.Downloads.components(HOME).resolve("chromium"))) {
            earlier |= builds.anyMatch(build -> java.nio.file.Files.isDirectory(build) && !build.getFileName().toString().startsWith("extract-"));
        } catch (java.io.IOException none) { /* None yet. */ }
        return earlier ? Download.UPDATE : Download.INSTALL;
    }

    /** Whether a folder holds this mod's build for this computer, whole. A damaged one is installed again. */
    private static boolean installed(Path dir) throws me.friwi.jcefmaven.UnsupportedPlatformException {
        try {
            if (!me.friwi.jcefmaven.impl.step.check.CefInstallationChecker.checkInstallation(dir.toFile())) return false;
            String framework = MAC ? "Chromium Embedded Framework.framework/Chromium Embedded Framework" : "libcef." + (jcefPlatform().startsWith("windows") ? "dll" : "so");
            return java.nio.file.Files.isRegularFile(dir.resolve(System.mapLibraryName("jcef")))
                && java.nio.file.Files.isRegularFile(dir.resolve(framework));
        } catch (RuntimeException damaged) {
            LOG.warn("The browser's install is damaged and will be installed again", damaged);
            return false;
        }
    }

    private static void startNow() {
        String display = System.getenv("DISPLAY");
        if (LINUX && (display == null || display.isEmpty())) {
            // jcef ends the whole game without an X display, even on Wayland.
            progress = "Screens need XWayland, which isn't running.";
            LOG.error("Could not start Chromium for screens: DISPLAY is not set");
            advance(Phase.STARTING, Phase.FAILED);
            return;
        }
        boolean installed = false;
        try {
            if (download() != Download.NONE) {
                try { install().join(); }
                catch (java.util.concurrent.CompletionException failed) { throw failed.getCause(); }
            }
            installed = true;
            var contextReady = new java.util.concurrent.CompletableFuture<Void>();
            var builder = new CefAppBuilder();
            Path installDir = use();
            if (updateRequired()) return;
            builder.setInstallDir(installDir.toFile());
            builder.addJcefArgs("--disable-component-update");
            progress = "Starting browser";
            // M152 soft-navigation metrics CHECK on stale NSApp timestamps from synthetic macOS input.
            // Disable only those metrics; retain native OSR input routing, including select popups.
            if (MAC) builder.addJcefArgs("--disable-features=SoftNavigationDetection");
            if (LINUX) {
                // Linux first-run handling on a new profile ends CEF initialization with exit code 28.
                builder.addJcefArgs("--no-first-run");
                // The desktop keyring would otherwise prompt outside the game for the profile's cookie key.
                builder.addJcefArgs("--password-store=basic");
                // On Wayland, Chromium replaces a page's scale with its window's, and a windowless page has none, so every
                // Screen detail would paint at 1. Without this protocol it keeps ours.
                builder.addJcefArgs("--disable-features=WaylandFractionalScaleV1");
                separateTempDir();
            }
            builder.setAppHandler(new MavenCefAppHandlerAdapter() {
                // Standard, so pages have an origin; display-isolated, so only tma: pages can link, frame or embed tma:
                // URLs; not local, so tma: pages can't reach file: URLs. jcef passes this to every Chromium process.
                @Override public void onRegisterCustomSchemes(CefSchemeRegistrar registrar) {
                    registrar.addCustomScheme(Builtin.SCHEME, true, false, true, true, true, false, true);
                }
                @Override public void onContextInitialized() { contextReady.complete(null); }
                // Otherwise a failed initialization would only show as the timeout below; browser.log has the cause.
                @Override public void stateHasChanged(CefApp.CefAppState state) {
                    if (state == CefApp.CefAppState.INITIALIZATION_FAILED || state == CefApp.CefAppState.TERMINATED)
                        contextReady.completeExceptionally(new IllegalStateException("Chromium " + state + ", see browser.log"));
                }
                // macOS: Cmd+Q reaches Chromium first. Quit through Minecraft so the world saves.
                @Override public boolean onBeforeTerminate() {
                    Minecraft.getInstance().execute(() -> Minecraft.getInstance().stop());
                    return true;
                }
            });
            CefSettings settings = builder.getCefSettings();
            settings.windowless_rendering_enabled = true;
            openProfile(settings);
            settings.log_file = PROFILE.resolveSibling("browser.log").toString();
            settings.log_severity = CefSettings.LogSeverity.LOGSEVERITY_WARNING;
            // The game may have closed meanwhile, and would never run the task below.
            if (phase != Phase.STARTING) return;
            // Installed above from the pinned download; jcefmaven never downloads on its own, and has nowhere to.
            builder.setSkipInstallation(true);
            builder.setMirrors(java.util.List.of());
            // Already done unless the browser was installed in this game, which loads them in the world.
            // builder.build() waits on the main loop and must stay off it.
            if (MAC) Minecraft.getInstance().submit(() -> { if (phase == Phase.STARTING) preload(); }).get();
            if (phase != Phase.STARTING) return;
            long started = System.nanoTime();
            var app = builder.build();
            var client = app.createClient();
            handle(client);
            synchronized (Chromium.class) {
                // Once the game has closed, shutdown has already looked for these; the exiting process ends them.
                if (phase != Phase.STARTING) return;
                Chromium.app = app;
                Chromium.client = client;
            }
            // createClient returning is not the browser-process context-ready callback.
            contextReady.get(30, java.util.concurrent.TimeUnit.SECONDS);
            if (!advance(Phase.STARTING, Phase.READY)) return;
            // Cleared while the browser started, after its profile was opened.
            if (java.nio.file.Files.exists(CLEAR)) org.cef.network.CefCookieManager.getGlobalManager().deleteCookies("", "");
            LOG.info("Chromium {} ready in {} ms", app.getVersion(), (System.nanoTime() - started) / 1_000_000);
        } catch (Throwable e) {
            if (installed) progress = "Could not start the browser.";
            advance(Phase.STARTING, Phase.FAILED);
            LOG.error("Could not start Chromium for screens", e);
        }
    }

    /**
     * jcef passes custom schemes to Chromium's helper processes in a file whose name it appends to the temp directory
     * without a separator. Linux's default /tmp makes that /tmpjcef-p..., which can't be written, so helpers never learn
     * tma: is standard: the network service rejects every tma: origin and tma: pages never load. Helpers inherit this
     * process's environment, and Chromium has not started yet.
     */
    private static void separateTempDir() {
        String dir = System.getenv("TMPDIR");
        if (dir == null || dir.isEmpty()) dir = "/tmp";
        if (dir.endsWith("/")) return;
        long setenv = DynamicLinkLoader.dlsym(DynamicLinkLoader.dlopen((CharSequence) null, DynamicLinkLoader.RTLD_LAZY), "setenv");
        if (setenv == 0) {
            LOG.warn("Could not find setenv; built-in screens will not load");
            return;
        }
        try (var stack = MemoryStack.stackPush()) {
            JNI.invokePPI(MemoryUtil.memAddress(stack.ASCII("TMPDIR")), MemoryUtil.memAddress(stack.UTF8(dir + "/")), 1, setenv);
        }
    }

    private static void handle(CefClient client) {
        client.addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
            @Override public void onAfterCreated(CefBrowser browser) {
                // Closed while Chromium was still creating it. Left open, it would also keep the game from quitting.
                if (((ScreenBrowser) browser).closing()) { closeLater((ScreenBrowser) browser); return; }
                // A page's print() opens the system's print dialog, which stops the whole game until someone answers it.
                // Chromium takes settings only on this thread.
                String refused = browser.getRequestContext().setPreference("printing.enabled", false);
                if (refused != null && !refused.isEmpty()) LOG.warn("Could not turn off printing on a screen: {}", refused);
                ((ScreenBrowser) browser).initialize(CAPTURE_SCRIPT + ScreenAudio.SCRIPT + ScreenDrawing.SCRIPT + ScreenClipboard.SCRIPT).exceptionally(error -> {
                    LOG.error("Could not initialize screen input", error);
                    var view = views.get(browser);
                    if (view != null) view.crashed((ScreenBrowser) browser);
                    return null;
                });
            }
            // Only the mod closes its browsers. Chromium asks here for every close, the mod's own included.
            @Override public boolean doClose(CefBrowser browser) { return !((ScreenBrowser) browser).closing(); }
        });
        client.addLoadHandler(new CefLoadHandlerAdapter() {
            @Override public void onLoadingStateChange(CefBrowser browser, boolean loading, boolean back, boolean forward) {
                if (!((ScreenBrowser) browser).ready()) return;
                var view = views.get(browser);
                if (view != null) view.loading((ScreenBrowser) browser, loading);
            }
            @Override public void onLoadStart(CefBrowser browser, CefFrame frame, CefRequest.TransitionType transition) {
                if (!((ScreenBrowser) browser).pageStarted(frame)) return;
                // A frame in another process doesn't get the script installed for new documents, and its sound must be
                // routed before it plays. This reaches it a few milliseconds after its first script starts.
                if (!frame.isMain()) frame.executeJavaScript(ScreenAudio.SCRIPT, "", 0);
                var view = views.get(browser);
                if (view != null && frame.isMain()) view.loadStarted((ScreenBrowser) browser, frame.getURL());
            }
            @Override public void onLoadError(CefBrowser browser, CefFrame frame, ErrorCode code, String text, String failedUrl) {
                if (!((ScreenBrowser) browser).ready() && frame.isMain()) ((ScreenBrowser) browser).startPageDone();
                // An aborted load is only the previous page giving way to the next.
                var view = views.get(browser);
                if (view != null && frame.isMain() && code != ErrorCode.ERR_ABORTED && Screen.place(failedUrl) != Place.NOWHERE) {
                    view.loadStarted((ScreenBrowser) browser, failedUrl);
                    view.loadFinished((ScreenBrowser) browser, failedUrl);
                }
            }
            @Override public void onLoadEnd(CefBrowser browser, CefFrame frame, int status) {
                if (!((ScreenBrowser) browser).ready()) {
                    if (frame.isMain()) ((ScreenBrowser) browser).startPageDone();
                    return;
                }
                frame.executeJavaScript(PAGE_SCRIPT + CAPTURE_SCRIPT + ScreenClipboard.SCRIPT, "", 0);
                var view = views.get(browser);
                if (view != null && frame.isMain()) view.loadFinished((ScreenBrowser) browser, frame.getURL());
            }
        });
        client.addDisplayHandler(new CefDisplayHandlerAdapter() {
            @Override public void onAddressChange(CefBrowser browser, CefFrame frame, String url) {
                if (!((ScreenBrowser) browser).ready()) return;
                var view = views.get(browser);
                if (view != null && frame.isMain()) view.address((ScreenBrowser) browser, url);
            }
            @Override public void onTitleChange(CefBrowser browser, String title) {
                if (!((ScreenBrowser) browser).ready()) return;
                var view = views.get(browser);
                if (view != null) view.title((ScreenBrowser) browser, title);
            }
        });
        client.addRequestHandler(new CefRequestHandlerAdapter() {
            @Override public void onRenderProcessTerminated(CefBrowser browser, CefRequestHandler.TerminationStatus status, int code, String message) {
                var view = views.get(browser);
                if (view != null) {
                    LOG.warn("Screen renderer terminated: {} (code {}): {}", status, code, message);
                    view.crashed((ScreenBrowser) browser);
                }
            }
            @Override public boolean onBeforeBrowse(CefBrowser browser, CefFrame frame, CefRequest request, boolean userGesture, boolean redirect) {
                if (frame.isMain() && shared.contains(browser) && !ScreenLink.mayBrowse(request.getURL())) {
                    deniedNavigations.incrementAndGet();
                    return true;
                }
                var view = views.get(browser);
                var screen = (ScreenBrowser) browser;
                var place = pdfViewer(request.getURL(), frame) ? Place.WEB : Screen.place(request.getURL());
                // A browser never changes between web and built-in content; nothing loads file: URLs. Only the
                // player's own click on a built-in page's link follows it out, into a new web browser.
                if (place != Place.EITHER && place != (screen.builtin ? Place.BUILTIN : Place.WEB)) {
                    deniedNavigations.incrementAndGet();
                    if (view != null && frame.isMain() && screen.builtin && place == Place.WEB && userGesture && !redirect)
                        view.follow(screen, request.getURL());
                    return true;
                }
                if (view != null && frame.isMain() && screen.builtin && screen.ready() && TerminalPages.location(request.getURL())) {
                    var access = view.access;
                    if (access == null || !TerminalPages.id(request.getURL()).equals(access.terminal())) {
                        deniedNavigations.incrementAndGet();
                        return true;
                    }
                }
                if (view != null && frame.isMain() && screen.builtin && screen.ready() && FilePages.location(request.getURL())) {
                    if (userGesture && !redirect) {
                        view.filesIntent(screen, request.getURL());
                        return true;
                    }
                    var access = view.access;
                    // A script can change presentation within its root; it cannot choose a new root.
                    if (access != null && !FilePages.sameRoot(access, request.getURL())) {
                        deniedNavigations.incrementAndGet();
                        return true;
                    }
                }
                if (view != null && frame.isMain()) {
                    if (screen.builtin) view.documentStarting(screen, request.getURL());
                    view.browsing((ScreenBrowser) browser, request.getURL());
                    if (userGesture && !redirect) view.gesture((ScreenBrowser) browser);
                }
                return false;
            }
            // Runs on Chromium's IO thread for every request. tma: content goes only to a screen's current built-in
            // browser, under the access granted for it, and to that browser's main frame and the tma: documents in it.
            // A URL alone grants nothing; browsers set aside or closing have no access.
            @Override public CefResourceRequestHandler getResourceRequestHandler(CefBrowser browser, CefFrame frame, CefRequest request,
                                                                                boolean navigation, boolean download, String initiator, BoolRef disableDefault) {
                String url = request.getURL();
                var place = pdfViewer(url, frame) ? Place.WEB : Screen.place(url);
                if (place == Place.NOWHERE) return DENY;
                if (shared.contains(browser) && ScreenLink.local(url)) return DENY;
                // A hidden page has its bundled files and the sound it plays, held in blobs of its own, and nothing else.
                if (hearing.contains(browser))
                    return url.startsWith(ScreenHearing.FILES) ? Builtin.hearing() : url.startsWith("blob:") ? null : DENY;
                if (place != Place.BUILTIN) return null;
                var view = views.get(browser);
                var access = view == null ? null : view.access;
                boolean allowed = access != null && access.browser() == browser && access.generation() == view.generation
                    && ((ScreenBrowser) browser).builtin && frame != null
                    && (frame.isMain() || !navigation && Screen.builtin(frame.getURL()));
                if (!allowed) return DENY;
                // The preload scanner can request CSS before CEF publishes the main frame's URL. Its native
                // browser kind and current grant identify it; consulting that provisional URL loses early assets.
                // Blob URLs the page made itself load as usual.
                return url.regionMatches(true, 0, Builtin.SCHEME + ":", 0, Builtin.SCHEME.length() + 1) ? Builtin.requests(view, access, frame) : null;
            }
        });
        client.addKeyboardHandler(new CefKeyboardHandlerAdapter() {
            // Keys the page leaves unhandled would otherwise go back to the game window as native events, where
            // macOS can treat them as menu shortcuts (e.g. entering full screen). The page has had its turn.
            @Override public boolean onKeyEvent(CefBrowser browser, CefKeyboardHandler.CefKeyEvent event) { return true; }
        });
        client.addContextMenuHandler(new CefContextMenuHandlerAdapter() {
            // Chromium's own menu would open as a native window; pages' own menus still work.
            @Override public void onBeforeContextMenu(CefBrowser browser, CefFrame frame, CefContextMenuParams params, CefMenuModel model) { model.clear(); }
        });
        client.addDialogHandler(new CefDialogHandler() {
            // A native file picker would open outside the game.
            @Override public boolean onFileDialog(CefBrowser browser, FileDialogMode mode, String title, String path,
                                                  java.util.Vector<String> filters, java.util.Vector<String> extensions,
                                                  java.util.Vector<String> descriptions, CefFileDialogCallback callback) {
                callback.Cancel();
                return true;
            }
        });
        client.addJSDialogHandler(new CefJSDialogHandlerAdapter() {
            // There is no window to show a page's dialog in, and one left open stops its page. Each is dismissed at
            // once, as if cancelled: alert returns, confirm answers false and prompt null.
            @Override public boolean onJSDialog(CefBrowser browser, String origin, JSDialogType type, String message, String prompt,
                                                CefJSDialogCallback callback, BoolRef suppress) {
                suppress.set(true);
                return false;
            }
            // Nothing holds up leaving a page, or closing it.
            @Override public boolean onBeforeUnloadDialog(CefBrowser browser, String message, boolean reload, CefJSDialogCallback callback) {
                callback.Continue(true, "");
                return true;
            }
        });
        client.addDownloadHandler(new CefDownloadHandlerAdapter() {
            // Downloads being saved, by id, with where each goes.
            private final Map<Integer, Path> saving = new ConcurrentHashMap<>();
            // Only a web page on one of your own screens saves files to this computer. Declining leaves CEF to cancel the download.
            @Override public boolean onBeforeDownload(CefBrowser browser, CefDownloadItem item, String name, CefBeforeDownloadCallback callback) {
                var view = views.get(browser);
                if (view == null || !view.owned || ((ScreenBrowser) browser).builtin) return false;
                try {
                    var target = ScreenDownloads.target(name, saving::containsValue);
                    // Continue can report the download's first update before it returns.
                    saving.put(item.getId(), target);
                    callback.Continue(target.toString(), false);
                } catch (java.io.IOException | RuntimeException failure) {
                    saving.remove(item.getId());
                    LOG.warn("Could not save the download {}", name, failure);
                    ScreenDownloads.finished(view, name, null);
                    return false;
                }
                return true;
            }
            @Override public void onDownloadUpdated(CefBrowser browser, CefDownloadItem item, CefDownloadItemCallback callback) {
                // The first update can come before onBeforeDownload. One no longer in progress has finished, been
                // cancelled or been interrupted.
                var target = saving.get(item.getId());
                if (target == null || item.isInProgress()) return;
                saving.remove(item.getId());
                ScreenDownloads.finished(views.get(browser), target.getFileName().toString(), item.isComplete() ? target : null);
            }
        });
        var router = CefMessageRouter.create();
        router.addHandler(new CefMessageRouterHandlerAdapter() {
            @Override public boolean onQuery(CefBrowser browser, CefFrame frame, long id, String request, boolean persistent, CefQueryCallback callback) {
                if (request.startsWith("screen-terminal:")) {
                    if (persistent) callback.failure(1, "Terminal requests must be one-shot.");
                    else TerminalPages.query(views.get(browser), (ScreenBrowser) browser, frame, request.substring("screen-terminal:".length()), callback);
                    return true;
                }
                if (request.startsWith("screen-files:watch")) {
                    var view = views.get(browser);
                    var access = view == null ? null : view.access;
                    if (persistent || frame == null || !frame.isMain() || !((ScreenBrowser) browser).builtin || access == null
                        || access.browser() != browser || view.browser != browser || !FilePages.current(view, access)
                        || !request.equals("screen-files:watch:" + access.document()) || !FilePages.location(frame.getURL()))
                        callback.failure(1, "Only the current files page can watch files.");
                    else if (access.remote() != null) RemoteFiles.watch(view, access, callback);
                    else FileWatches.subscribe(view, access, id, callback);
                    return true;
                }
                if (request.startsWith("screen-capture:")) {
                    var view = views.get(browser);
                    String frameId = frame.getIdentifier();
                    if (view != null) Minecraft.getInstance().execute(() -> {
                        if (view.browser != browser) return;
                        ScreenInput.pointerLock(view, frameId, request.equals("screen-capture:locked"));
                        if (request.equals("screen-capture:ready")) {
                            var loaded = browser.getFrameByIdentifier(frameId);
                            if (loaded != null) ScreenInput.captureLoaded(view, loaded);
                        }
                    });
                    callback.success("");
                    return true;
                }
                if (request.startsWith("screen-audio:")) {
                    ScreenAudio.listen((ScreenBrowser) browser, id, request.substring("screen-audio:".length()), callback);
                    return true;
                }
                if (request.startsWith("screen-sound:")) {
                    var view = views.get(browser);
                    if (view != null && frame != null) ScreenShare.sound(view, (ScreenBrowser) browser, frame.getIdentifier(), request.substring("screen-sound:".length()));
                    callback.success("");
                    return true;
                }
                if (request.startsWith("screen-copied:")) {
                    var view = views.get(browser);
                    if (view != null) Minecraft.getInstance().execute(() -> ScreenClipboard.copied(view, request.substring("screen-copied:".length())));
                    callback.success("");
                    return true;
                }
                if (request.startsWith("screen-draw:")) {
                    var view = views.get(browser);
                    if (view != null && frame != null && frame.isMain()) ScreenDrawing.report(view, (ScreenBrowser) browser, request.substring("screen-draw:".length()));
                    callback.success("");
                    return true;
                }
                if (request.startsWith("screen-hear:")) {
                    if (persistent || frame == null || !frame.isMain() || !hearing.contains(browser)) callback.failure(1, "Only a hearing page can ask for sound.");
                    else ScreenHearing.pull((ScreenBrowser) browser, request.substring("screen-hear:".length()), callback);
                    return true;
                }
                if (!request.startsWith("screen-editing:")) return false;
                var view = views.get(browser);
                if (view != null) view.editing((ScreenBrowser) browser, request.endsWith("1"));
                callback.success("");
                return true;
            }
            @Override public void onQueryCanceled(CefBrowser browser, CefFrame frame, long id) {
                ScreenAudio.cancelled((ScreenBrowser) browser, id);
                FileWatches.queryCancelled(browser, id);
            }
        }, true);
        client.addMessageRouter(router);
    }

    private static final CefResourceRequestHandler DENY = new CefResourceRequestHandlerAdapter() {
        @Override public boolean onBeforeResourceLoad(CefBrowser browser, CefFrame frame, CefRequest request) {
            deniedRequests.incrementAndGet();
            return true;
        }
    };

    /**
     * A browser for the page at url: built-in for tma: pages, web for everything else. Another player's shared page
     * runs apart from the player's own logins and cookies. The caller creates it.
     */
    static ScreenBrowser open(ScreenView view, String url, int width, int height) {
        boolean builtin = Screen.builtin(url), others = !view.owned;
        // CefBrowser_N.onBeforeClose disposes the request context passed to its constructor. Each built-in browser,
        // and each showing another player's page, therefore owns a fresh in-memory context, separate from the web profile.
        var context = builtin || others ? java.util.Objects.requireNonNull(
            CefRequestContext.createContext(new CefRequestContextHandlerAdapter() {}), "Could not create a separate browser context") : null;
        var browser = new ScreenBrowser(client, context, builtin, url, width, height, scale(), FPS, view);
        if (others) shared.add(browser);
        views.put(browser, view);
        browser.setCloseAllowed();
        return browser;
    }

    /** The highest Screen detail's scale. */
    static final double HIGH_SCALE = 1.5;

    /** The pixels a page paints for each of its layout's, by the player's Screen detail, as its browser opens. */
    static double scale() {
        return switch (toomanyagents.TooManyAgentsClientSettings.get().screenDetail()) {
            case "low" -> 0.5;
            case "high" -> HIGH_SCALE;
            default -> 1;
        };
    }

    /** A hidden page that plays a shared screen's sound: the smallest, at the slowest rate, drawn nowhere. The caller creates it. */
    static ScreenBrowser hear() {
        var context = java.util.Objects.requireNonNull(
            CefRequestContext.createContext(new CefRequestContextHandlerAdapter() {}), "Could not create the hearing page's context");
        var browser = new ScreenBrowser(client, context, true, ScreenHearing.PAGE, 1, 1, 1, 1, UNSEEN);
        hearing.add(browser);
        browser.setCloseAllowed();
        return browser;
    }

    private static final ScreenBrowser.View UNSEEN = new ScreenBrowser.View() {
        @Override public void paint(ScreenBrowser source, boolean popup, java.awt.Rectangle[] dirty, java.nio.ByteBuffer frame, int width, int height) {}
        @Override public void popup(ScreenBrowser source, boolean shown, java.awt.Rectangle bounds) {}
        @Override public void cursor(ScreenBrowser source, int type) {}
    };

    /**
     * Detaches the browser now, so its callbacks find no view, and closes it natively on a later task. Closing it
     * from inside one of its own callbacks, such as a DevTools answer, aborts the whole game.
     */
    static void close(ScreenBrowser browser) {
        shared.remove(browser);
        if (views.remove(browser) == null && !hearing.remove(browser)) return;
        closeLater(browser);
    }

    private static void closeLater(ScreenBrowser browser) {
        closing.add(browser);
        Minecraft.getInstance().schedule(Chromium::closeWaiting);
    }

    /** Every one, as leaving a world drops what was scheduled. */
    private static void closeWaiting() {
        for (var browser : closing) if (closing.remove(browser)) browser.close(true);
    }

    /** Called on the render thread as the game closes, after the world has saved. */
    static void shutdown() {
        if (phase == Phase.OFF || phase == Phase.STOPPED) return;
        long deadline = System.nanoTime() + 10_000_000_000L;
        // Startup may still be waiting on this thread. A download in progress is left to end with the game.
        while (phase == Phase.STARTING && !installing && System.nanoTime() < deadline) pump();
        synchronized (Chromium.class) { phase = Phase.STOPPED; }
        // CefApp.dispose ignores a failed initialization, so the wait for TERMINATED below would run out.
        if (app == null || CefApp.getState() == CefApp.CefAppState.INITIALIZATION_FAILED) return;
        views.keySet().forEach(browser -> browser.close(true));
        views.clear();
        hearing.forEach(browser -> browser.close(true));
        hearing.clear();
        shared.clear();
        client.dispose();
        app.dispose();
        // Chromium's shutdown finishes on the main thread, so keep its run loop turning until it does.
        while (CefApp.getState() != CefApp.CefAppState.TERMINATED && System.nanoTime() < deadline) {
            closeWaiting();
            pump();
        }
        LOG.debug("Chromium stopped: {}", CefApp.getState());
    }

    private static void pump() {
        //? if >=26.3 {
        org.lwjgl.sdl.SDLEvents.SDL_PumpEvents();
        //?} else
        //org.lwjgl.glfw.GLFW.glfwPollEvents();
        try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
