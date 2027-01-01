package toomanyagents.screens;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
//? if <26.4
//import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * This client's views of the screens around its player. A screen's page runs on its owner's client, and on another
 * player's only while its owner shares it as a link. Client only.
 */
public final class ScreenViews {
    /** Screens farther than this keep their last frame. */
    static final double LIVE_DISTANCE = 32;
    /** A finished mining that hasn't reached the server by then is dropped. */
    private static final long EXPIRY_NANOS = 2_000_000_000L;
    static final int MAX_BROWSERS = 8;
    static final String FULL = "All screen browsers are in use.";

    private static final Map<UUID, ScreenView> views = new HashMap<>();
    /** The world the views are of: the integrated server when hosting, else the joined world's id. */
    private static Object viewsWorld;
    private static long lastPagePoll;

    private ScreenViews() {}

    /**
     * Downloads the browser, or tries again after a failed download. The first time, the player is asked: their yes covers
     * later updates too. back is the screen the question returns to.
     */
    public static void downloadBrowser(net.minecraft.client.gui.screens.Screen back) {
        Chromium.resume();
        int megabytes = Chromium.downloadMegabytes();
        toomanyagents.ui.DownloadPrompt.browser(back, megabytes, Chromium::agree);
    }

    public static void register(IEventBus modBus) {
        //? if >=26.4 {
        var renderers = net.neoforged.neoforge.client.registries.DependentDeferredRegister.createEntityRenderers("too_many_agents");
        renderers.registerRenderer(Screens.ENTITY, ScreenRenderer::new);
        renderers.register(modBus);
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent event) ->
            event.registerStaticPipeline(ScreenView.Texture.SWAP_RED_BLUE, net.minecraft.client.renderer.RenderPassLayouts.COLOR_ONLY));
        //?} else {
        /*modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> event.registerEntityRenderer(Screens.ENTITY.get(), ScreenRenderer::new));
        *///?}
        //? if >=26.3 {
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterPictureInPictureRenderersEvent event) -> event.register(ScreenGui.Page.class, ScreenGui.PageRenderer::new));
        //?}
        //? if >=26.3 && <26.4
        //modBus.addListener((net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent event) -> event.registerPipeline(ScreenView.Texture.SWAP_RED_BLUE));
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, event -> tick());
        // At the start of a tick, before the development client or a click can open a world in it. Quick play opens
        // one as loading finishes, before this.
        toomanyagents.Contained.listen(ClientTickEvent.Pre.class, event -> { if (Minecraft.getInstance().gui.overlay() == null) Chromium.preloadEarly(); });
        // Once the player has agreed, the build this mod pins downloads as Minecraft starts.
        Chromium.installEarly();
        ScreenInput.register();
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, event -> ScreenMining.tick());
        // After ScreenInput's own frame step, so pickers draw with this frame's pointer.
        toomanyagents.Contained.listen(net.neoforged.neoforge.client.event.RenderFrameEvent.Pre.class, event -> views.values().forEach(ScreenView::renderPicker));
        ScreenPlacement.register();
        ScreenStream.toClient = message -> {
            switch (message.op()) {
                case WANT, IDLE, RECORD -> ScreenShare.receive(message);
                case SOUND -> ScreenHearing.receive(message);
                case LINK -> ScreenLink.receive(message);
                case RELAY -> ScreenShare.relay(message);
                default -> ScreenPicture.receive(message);
            }
        };
        // Hosting, the player relays live screens at their own Sharing quality, while they have Screen sharing on.
        ScreenStream.relays = () -> {
            var settings = toomanyagents.TooManyAgentsClientSettings.get();
            return settings.shareScreens() ? ScreenStream.Level.of(settings.shareQuality()) : ScreenStream.Level.OFF;
        };
    }

    /** The view drawn for a screen, created the first time it is seen. Another player's screen shows a page only while they share it. */
    static ScreenView view(ScreenEntity screen) {
        checkWorld();
        var view = views.get(screen.getUUID());
        if (view != null && !view.matches(screen)) {
            ScreenInput.forget(view);
            view.close();
            view = null;
        }
        if (view == null) {
            view = new ScreenView(screen);
            views.put(screen.getUUID(), view);
        }
        // The same screen comes back as a new entity when it is tracked again.
        view.screen = screen;
        view.entry = records().getOrDefault(screen.getUUID(), entry(screen));
        view.owned = owned(view.entry.owner());
        view.sync(view.entry.screen());
        // An idle screen, or one showing the native file picker, needs no browser, so it never starts Chromium.
        if (view.owned && !view.url.isBlank() && !FilePages.picker(view.url)) Chromium.start();
        if (inSight(screen, view)) view.lastSeen = System.nanoTime();
        return view;
    }

    /** Whether the player can see a screen's page. Shader packs also draw what is behind the camera, for its shadow. */
    private static boolean inSight(ScreenEntity screen, ScreenView view) {
        var mc = Minecraft.getInstance();
        //? if >=26.3 {
        var camera = mc.gameRenderer.mainCamera();
        var eye = camera.position();
        var frustum = camera.getCullFrustum();
        //?} else {
        /*var eye = mc.gameRenderer.getMainCamera().getPosition();
        var frustum = mc.levelRenderer.getFrustum();
        *///?}
        return eye.subtract(view.topLeft).dot(view.normal) > 0 && frustum.isVisible(screen.getBoundingBox());
    }

    /** A screen as its entity has it: id, name and owner, with no page. */
    static ScreenIndex.Entry entry(ScreenEntity screen) {
        return new ScreenIndex.Entry(screen.getUUID(), screen.record(), screen.level().dimension().identifier().toString(),
            screen.getPos(), screen.facing().getName(), screen.up().getName(), screen.width(), screen.height(), screen.owner());
    }

    /** This client's screen records, with the pages of its own: the integrated server's index when hosting, else this guest's. */
    static Map<UUID, ScreenIndex.Entry> records() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        return server != null ? ScreenIndex.visibleRecords(server) : GuestScreens.records();
    }

    /** Whether an agent has used the screen lately. */
    private static boolean awake(UUID screen) {
        var server = Minecraft.getInstance().getSingleplayerServer();
        return server != null ? ScreenIndex.awake(server, screen) : GuestScreens.awake(screen);
    }

    /** Whether the host says this client's player owns the screen: its owner is their id in this world. */
    static boolean owned(UUID owner) {
        var mc = Minecraft.getInstance();
        return mc.player != null && mc.player.getUUID().equals(owner);
    }

    static boolean owned(ScreenEntity screen) { return owned(screen.owner()); }

    /**
     * Another player's name as this client knows it, else "another player", or "no one" for null: lowercase, for the
     * middle of a sentence.
     */
    static String ownerName(UUID owner) {
        if (owner == null) return "no one";
        var connection = Minecraft.getInstance().getConnection();
        var info = connection == null ? null : connection.getPlayerInfo(owner);
        //? if >=26.3 {
        String online = info == null ? null : info.getProfile().name();
        //?} else
        //String online = info == null ? null : info.getProfile().getName();
        if (online != null) { knownNames.put(owner, online); return online; }
        // Someone who isn't here now: as last seen, or as the host's world remembers them. A name found is kept, since
        // labels ask every frame.
        String known = knownNames.get(owner);
        if (known != null) return known;
        known = namedInWorld(owner);
        if (known.isBlank()) {
            var server = Minecraft.getInstance().getSingleplayerServer();
            //? if >=26.3 {
            var cached = server == null ? null : server.services().nameToIdCache().get(owner).orElse(null);
            if (cached != null) known = cached.name();
            //?} else {
            /*var cached = server == null || server.getProfileCache() == null ? null : server.getProfileCache().get(owner).orElse(null);
            if (cached != null) known = cached.getName();
            *///?}
        }
        if (known.isBlank()) return "another player";
        knownNames.put(owner, known);
        return known;
    }

    /** The name the host gives owner on their stations, online or not, or blank. */
    private static String namedInWorld(UUID owner) {
        var world = toomanyagents.TooManyAgentsClient.worldInfo();
        for (var row : world.has("stations") && world.get("stations").isJsonArray() ? world.getAsJsonArray("stations") : new com.google.gson.JsonArray()) {
            var fields = row.getAsJsonObject();
            String name = ScreenTools.text(fields, "ownerName");
            if (owner.toString().equals(ScreenTools.text(fields, "owner")) && !name.isBlank() && !name.equals("another player")) return name;
        }
        return "";
    }
    private static final Map<UUID, String> knownNames = new java.util.concurrent.ConcurrentHashMap<>();

    /** What this client's own screen shows, by id, or blank: other players' pages aren't known here. */
    public static String url(String screenId) {
        try {
            var record = records().get(UUID.fromString(screenId));
            return record == null || !owned(record.owner()) ? "" : record.screen().url();
        } catch (IllegalArgumentException invalid) { return ""; }
    }

    /** Tool access does not need a tracked client entity or Minecraft terrain graphics. Only the screen's owner calls this. */
    static ScreenView view(ScreenIndex.Entry entry) {
        checkWorld();
        // The latest this client has of it, which may be newer than when the call began.
        entry = records().getOrDefault(entry.entity(), entry);
        var view = views.get(entry.entity());
        if (view != null && !view.matches(entry)) {
            ScreenInput.forget(view);
            view.close();
            views.remove(entry.entity());
            view = null;
        }
        // The file picker is drawn natively, so the browser limit doesn't apply to it.
        boolean picker = FilePages.picker(entry.screen().url()) || (view != null && view.picker != null);
        if ((view == null || view.browser == null) && !picker && !canOpen())
            throw new ScreenTools.ScreenError("resource_limit", FULL);
        if (view == null) { view = new ScreenView(entry); views.put(entry.entity(), view); }
        view.entry = entry;
        view.owned = true;
        if (!entry.screen().url().isBlank() && !FilePages.picker(entry.screen().url())) Chromium.start();
        view.sync(entry.screen());
        return view;
    }

    /** Counts every browser, including one briefly finishing its history snapshot. */
    static boolean canOpen() { return Chromium.browsers() < MAX_BROWSERS; }

    /** Stops Chromium on the render thread as the game closes. */
    public static void shutdown() {
        closeAll(null);
        Chromium.shutdown();
    }

    static List<ScreenView> views() { return new ArrayList<>(views.values()); }

    /** The view already made for a screen, if any. */
    static ScreenView existing(UUID screen) { return views.get(screen); }

    /** Persists a screen's page. A player navigating takes the page over from whichever thread opened it. */
    static void saveUrl(ScreenView view, String url, boolean byPlayer) {
        edit(view, view.urlEdit(), record -> new Screen(record.id(), record.name(), url, byPlayer ? "" : record.openedBy()));
    }

    /**
     * Changes the record of this client's own screen: in the integrated server's index when hosting, else the page
     * here and its name on the host. editor is the view's urlEdit() for a change to the URL, else blank. A late edit
     * is still applied in its order.
     */
    static void edit(ScreenView view, String editor, UnaryOperator<Screen> change) {
        var mc = Minecraft.getInstance();
        if (!view.owned || mc.level == null) return;
        MinecraftServer server = mc.getSingleplayerServer();
        String id = view.entry.screen().id();
        if (server == null) {
            try {
                GuestScreens.edit(id, editor, change).whenComplete((done, failure) -> {
                    if (failure != null) mc.execute(() -> tell(failure));
                });
            } catch (ScreenTools.ScreenError gone) {
                // Removed meanwhile; the view closes with it.
            }
            return;
        }
        UUID playerId = mc.player == null ? null : mc.player.getUUID();
        server.execute(() -> {
            if (!server.isRunning()) return;
            try {
                ScreenIndex.get(server).edit(server, id, editor, change);
            } catch (ScreenTools.ScreenError error) {
                // A screen removed meanwhile closes its view with it.
                if (error.code.equals("not_found")) return;
                var player = playerId == null ? null : server.getPlayerList().getPlayer(playerId);
                if (player != null) toomanyagents.Compat.tell(player, net.minecraft.network.chat.Component.literal(toomanyagents.ui.Errors.sentence(error.getMessage())), true);
            }
        });
    }

    private static void tell(Throwable failure) {
        while (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null) failure = failure.getCause();
        if (failure instanceof ScreenTools.ScreenError error && error.code.equals("not_found")) return;
        var player = Minecraft.getInstance().player;
        if (player != null && failure.getMessage() != null) toomanyagents.Compat.tell(player, net.minecraft.network.chat.Component.literal(toomanyagents.ui.Errors.sentence(failure.getMessage())), true);
    }

    /** Breaks a screen the player finished mining. The server checks the player can still reach it and may break it, and only once. */
    static void mined(ScreenEntity screen) {
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        UUID id = screen.getUUID(), playerId = mc.player.getUUID();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            var data = new com.google.gson.JsonObject();
            data.addProperty("screen", id.toString());
            toomanyagents.GuestLink.publish("screen.mine", data);
            return;
        }
        long deadline = System.nanoTime() + EXPIRY_NANOS;
        server.execute(() -> {
            if (System.nanoTime() <= deadline && server.isRunning()) ScreenServer.mine(server, playerId, id);
        });
    }

    /** Views belong to one world: a new one closes them all. */
    private static void checkWorld() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        Object world = server != null ? server : GuestScreens.world();
        if (!Objects.equals(world, viewsWorld)) closeAll(world);
    }

    private static void tick() {
        var mc = Minecraft.getInstance();
        checkWorld();
        if (mc.level == null || mc.player == null) return;
        //? if >=26.3 {
        var camera = mc.gameRenderer.mainCamera().position();
        //?} else
        //var camera = mc.gameRenderer.getMainCamera().getPosition();
        double keep = (mc.options.getEffectiveRenderDistance() + 1) * 16;
        long now = System.nanoTime();
        // Pages watch their files about once a second, also while the game is paused.
        boolean pollPages = now - lastPagePoll > 1_000_000_000L;
        if (pollPages) lastPagePoll = now;
        var records = records();
        for (var iterator = views.values().iterator(); iterator.hasNext(); ) {
            var view = iterator.next();
            double distance = view.center().distanceTo(camera);
            boolean tracked = view.screen != null && !view.screen.isRemoved() && view.screen.level() == mc.level;
            // A guest has records of its own screens only; another's it knows from the entity alone.
            var record = records.get(view.entry.entity());
            if (record == null && tracked) record = entry(view.screen);
            boolean held = awake(view.entry.entity());
            if (record == null || !view.matches(record) || (!held && (!tracked || distance > keep))) {
                ScreenInput.forget(view);
                view.close();
                iterator.remove();
                continue;
            }
            if (!tracked && view.screen != null) { ScreenInput.forget(view); view.screen = null; }
            view.entry = record;
            view.owned = owned(record.owner());
            // Pages change from elsewhere too, such as agents' calls; follow them even while the screen isn't drawn.
            view.sync(record.screen());
            boolean drawn = tracked && now - view.lastSeen < 500_000_000L;
            // A shared page keeps drawing while someone else watches it, wherever its owner is.
            view.setLive(drawn && distance <= LIVE_DISTANCE || ScreenShare.watched(view));
            if (view.owned) ScreenShare.tick(view);
            else {
                // With sharing off, or no one to share with, nothing is watched or heard.
                boolean shares = tracked && ScreenShare.available();
                ScreenPicture.tick(view, shares, distance, drawn);
                ScreenLink.tick(view, shares, distance, drawn);
                ScreenHearing.tick(view, shares, distance);
            }
            ScreenAudio.tick(view);
            // A paused game's pages stand still with it: scripts, drawing, media and sound. Only a singleplayer game
            // pauses. A browser still being created takes no DevTools calls yet, so it follows once its page has begun.
            if (view.browser != null && view.browser.ready()) view.browser.freeze(mc.isPaused());
            if (pollPages) HtmlPages.poll(view);
        }
    }

    private static void closeAll(Object world) {
        views.values().forEach(view -> {
            ScreenInput.forget(view);
            view.close();
        });
        views.clear();
        viewsWorld = world;
    }
}
