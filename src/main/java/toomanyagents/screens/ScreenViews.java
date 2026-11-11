package toomanyagents.screens;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.common.NeoForge;

/** This client's views of the screens around its player. A screen's page shows only on its owner's client. Client only. */
public final class ScreenViews {
    /** Screens farther than this keep their last frame. */
    static final double LIVE_DISTANCE = 32;
    /** A record change that hasn't reached the server by then is dropped. */
    private static final long EXPIRY_NANOS = 2_000_000_000L;

    private static final Map<UUID, ScreenView> views = new HashMap<>();
    /** The world the views are of: the integrated server when hosting, else the joined world's id. */
    private static Object viewsWorld;
    private static final int MAX_BROWSERS = 8;
    private static long lastPagePoll;

    private ScreenViews() {}

    public static void register(IEventBus modBus) {
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> event.registerEntityRenderer(Screens.ENTITY.get(), ScreenRenderer::new));
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> tick());
        ScreenInput.register(modBus);
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> ScreenMining.tick());
        // After ScreenInput's own frame step, so pickers draw with this frame's pointer.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) -> views.values().forEach(ScreenView::renderPicker));
        ScreenPlacement.register();
    }

    /** The view drawn for a screen, created the first time it is seen. Another player's screen shows no page here. */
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
        boolean trusted = view.owned && Trust.allowedHere();
        view.sync(view.entry.screen(), trusted);
        // An idle screen, or one showing the native file picker, needs no browser, so it never starts Chromium.
        if (trusted && !view.url.isBlank() && !FilePages.picker(view.url)) Chromium.start();
        view.lastSeen = System.nanoTime();
        return view;
    }

    /** A screen as its entity has it: id, name and owner, with no page. */
    static ScreenIndex.Entry entry(ScreenEntity screen) {
        return new ScreenIndex.Entry(screen.getUUID(), screen.record(), screen.level().dimension().location().toString(),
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

    /** Whether this client's player placed the screen. One without an owner is the world's owner's (Stations.owner). */
    static boolean owned(UUID owner) {
        var mc = Minecraft.getInstance();
        if (owner == null) owner = toomanyagents.TooManyAgentsClient.worldOwner();
        return mc.player != null && mc.player.getUUID().equals(owner);
    }

    static boolean owned(ScreenEntity screen) { return owned(screen.owner()); }

    /**
     * Another player's name as this client knows it, else "another player", or "no one": lowercase, for the middle of a
     * sentence. One without an owner is the world's owner's.
     */
    static String ownerName(UUID owner) {
        if (owner == null) owner = toomanyagents.TooManyAgentsClient.worldOwner();
        if (owner == null) return "no one";
        var connection = Minecraft.getInstance().getConnection();
        var info = connection == null ? null : connection.getPlayerInfo(owner);
        if (info != null) { away.put(owner, info.getProfile().getName()); return info.getProfile().getName(); }
        // Someone who isn't here now: as last seen, by the name they had when this player chose how to hear them, or as
        // the host's world remembers them. A name found is kept, since labels ask every frame.
        String known = away.get(owner);
        if (known != null) return known;
        known = toomanyagents.TooManyAgentsClientSettings.get().listenPlayers().get(owner);
        if (known == null || known.isBlank()) known = namedInWorld(owner);
        if (known.isBlank()) {
            var server = Minecraft.getInstance().getSingleplayerServer();
            var cached = server == null || server.getProfileCache() == null ? null : server.getProfileCache().get(owner).orElse(null);
            if (cached != null) known = cached.getName();
        }
        if (known.isBlank()) return "another player";
        away.put(owner, known);
        return known;
    }

    /** The name the host gives owner on their stations and wards, online or not, or blank. */
    private static String namedInWorld(UUID owner) {
        var world = toomanyagents.TooManyAgentsClient.worldInfo();
        for (var key : java.util.List.of("stations", "wards")) for (var row : world.has(key) && world.get(key).isJsonArray() ? world.getAsJsonArray(key) : new com.google.gson.JsonArray()) {
            var fields = row.getAsJsonObject();
            String name = text(fields, "ownerName");
            if (owner.toString().equals(text(fields, "owner")) && !name.isBlank() && !name.equals("another player")) return name;
        }
        return "";
    }
    private static final java.util.Map<UUID, String> away = new java.util.concurrent.ConcurrentHashMap<>();

    private static String text(com.google.gson.JsonObject row, String key) {
        return row.has(key) && row.get(key).isJsonPrimitive() ? row.get(key).getAsString() : "";
    }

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
            throw new ScreenTools.ScreenError("resource_limit", "All screen browsers are in use. Release a screen before opening another.");
        if (view == null) { view = new ScreenView(entry); views.put(entry.entity(), view); }
        view.entry = entry;
        view.owned = true;
        if (!entry.screen().url().isBlank() && !FilePages.picker(entry.screen().url())) Chromium.start();
        view.sync(entry.screen(), Trust.allowedHere());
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
                var player = playerId == null ? null : server.getPlayerList().getPlayer(playerId);
                if (player != null) player.displayClientMessage(net.minecraft.network.chat.Component.literal(toomanyagents.ui.AgentModels.sentence(error.getMessage())), false);
            }
        });
    }

    private static void tell(Throwable failure) {
        while (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null) failure = failure.getCause();
        var player = Minecraft.getInstance().player;
        if (player != null && failure.getMessage() != null) player.displayClientMessage(net.minecraft.network.chat.Component.literal(toomanyagents.ui.AgentModels.sentence(failure.getMessage())), false);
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
            toomanyagents.Link.publish("screen.mine", data);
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
        if (!java.util.Objects.equals(world, viewsWorld)) closeAll(world);
    }

    private static void tick() {
        var mc = Minecraft.getInstance();
        checkWorld();
        if (mc.level == null || mc.player == null) return;
        var camera = mc.gameRenderer.getMainCamera().getPosition();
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
            view.sync(record.screen(), view.owned && Trust.allowedHere());
            view.setLive(tracked && distance <= LIVE_DISTANCE && now - view.lastSeen < 500_000_000L);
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
