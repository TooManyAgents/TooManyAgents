package toomanyagents.screens;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Screen entities and items, and the client's views of the screens around the player. */
public final class Screens {
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("too_many_agents");
    private static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(Registries.ENTITY_TYPE, "too_many_agents");

    /** A screen in an inventory carries nothing: each placement starts blank, with a fresh id and name. */
    public static final DeferredItem<Item> ITEM = ITEMS.registerItem("screen", properties -> new Item(properties) {
        @Override public InteractionResult useOn(UseOnContext context) {
            if (context.getHand() != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
            if (context.getLevel().isClientSide) ScreenPlacement.start(context.getClickedPos(), context.getClickedFace());
            return InteractionResult.sidedSuccess(context.getLevel().isClientSide);
        }
    });
    public static final DeferredHolder<EntityType<?>, EntityType<ScreenEntity>> ENTITY = ENTITIES.register("screen",
        () -> EntityType.Builder.<ScreenEntity>of(ScreenEntity::new, MobCategory.MISC).sized(0.5F, 0.5F)
            .clientTrackingRange(10).updateInterval(Integer.MAX_VALUE).build("too_many_agents:screen"));

    /** Screens farther than this keep their last frame. */
    static final double LIVE_DISTANCE = 32;
    /** A record change that hasn't reached the server by then is dropped. */
    private static final long EXPIRY_NANOS = 2_000_000_000L;

    private static final Map<UUID, ScreenView> views = new HashMap<>();
    private static MinecraftServer viewsServer;
    private static final int MAX_BROWSERS = 8;
    private static long lastPagePoll;

    private Screens() {}

    public static void register(IEventBus modBus) {
        ITEMS.register(modBus);
        ENTITIES.register(modBus);
        modBus.addListener((BuildCreativeModeTabContentsEvent event) -> {
            if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) event.accept(ITEM);
        });
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> event.registerEntityRenderer(ENTITY.get(), ScreenRenderer::new));
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> tick());
        ScreenInput.register(modBus);
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> ScreenMining.tick());
        // After ScreenInput's own frame step, so pickers draw with this frame's pointer.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) -> views.values().forEach(ScreenView::renderPicker));
        ScreenPlacement.register();
        // Leases run out on the server's clock.
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> {
            if (event.getServer().getTickCount() % 10 == 0) ScreenIndex.get(event.getServer()).expire(event.getServer());
        });
    }

    /** The view drawn for a screen, created the first time it is seen. */
    static ScreenView view(ScreenEntity screen) {
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server != viewsServer) closeAll(server);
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
        view.entry = ScreenIndex.visibleRecords(server).getOrDefault(screen.getUUID(), entry(screen));
        boolean trusted = Trust.allowedHere();
        view.sync(view.entry.screen(), trusted);
        // An idle screen, or one showing the native file picker, needs no browser, so it never starts Chromium.
        if (trusted && !view.url.isBlank() && !FilePages.picker(view.url)) Chromium.start();
        view.lastSeen = System.nanoTime();
        return view;
    }

    static ScreenIndex.Entry entry(ScreenEntity screen) {
        return new ScreenIndex.Entry(screen.getUUID(), screen.record(), screen.level().dimension().location().toString(),
            screen.getPos(), screen.facing().getName(), screen.up().getName(), screen.width(), screen.height());
    }

    /** Tool access does not need a tracked client entity or Minecraft terrain graphics. */
    static ScreenView view(ScreenIndex.Entry entry) {
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server != viewsServer) closeAll(server);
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
     * Changes a screen's record. Singleplayer: the integrated server owns the entity, and the change syncs back.
     * editor is the view's urlEdit() for a change to the URL, else blank. A late edit is still applied in its order.
     */
    static void edit(ScreenView view, String editor, UnaryOperator<Screen> change) {
        var mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null || mc.level == null) return;
        UUID id = view.entry.entity();
        UUID playerId = mc.player == null ? null : mc.player.getUUID();
        server.execute(() -> {
            if (!server.isRunning()) return;
            try {
                ScreenIndex.get(server).edit(server, id.toString(), editor, change);
            } catch (ScreenTools.ScreenError error) {
                var player = playerId == null ? null : server.getPlayerList().getPlayer(playerId);
                if (player != null) player.displayClientMessage(net.minecraft.network.chat.Component.literal(error.getMessage()), false);
            }
        });
    }

    /** Breaks a screen the player finished mining. The server checks the player can still reach it, and only once. */
    static void mined(ScreenEntity screen) {
        var mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null || mc.level == null || mc.player == null) return;
        var dimension = mc.level.dimension();
        UUID id = screen.getUUID(), playerId = mc.player.getUUID();
        long deadline = System.nanoTime() + EXPIRY_NANOS;
        server.execute(() -> {
            if (System.nanoTime() > deadline || !server.isRunning()) return;
            var level = server.getLevel(dimension);
            var player = server.getPlayerList().getPlayer(playerId);
            if (level == null || player == null || player.level() != level || !player.isAlive() || player.isSpectator()) return;
            if (!(level.getEntity(id) instanceof ScreenEntity placed) || placed.isRemoved()) return;
            double reach = player.entityInteractionRange() + 1;
            if (placed.getBoundingBox().distanceToSqr(player.getEyePosition()) > reach * reach) return;
            placed.mined(player);
        });
    }

    private static void tick() {
        var mc = Minecraft.getInstance();
        var server = mc.getSingleplayerServer();
        if (server != viewsServer) closeAll(server);
        if (mc.level == null || mc.player == null) return;
        var camera = mc.gameRenderer.getMainCamera().getPosition();
        double keep = (mc.options.getEffectiveRenderDistance() + 1) * 16;
        long now = System.nanoTime();
        // Pages watch their files about once a second, also while the game is paused.
        boolean pollPages = now - lastPagePoll > 1_000_000_000L;
        if (pollPages) lastPagePoll = now;
        for (var iterator = views.values().iterator(); iterator.hasNext(); ) {
            var view = iterator.next();
            var record = ScreenIndex.visibleRecords(server).get(view.entry.entity());
            double distance = view.center().distanceTo(camera);
            boolean tracked = view.screen != null && !view.screen.isRemoved() && view.screen.level() == mc.level;
            boolean held = ScreenIndex.awake(server, view.entry.entity());
            if (record == null || !view.matches(record) || (!held && (!tracked || distance > keep))) {
                ScreenInput.forget(view);
                view.close();
                iterator.remove();
                continue;
            }
            if (!tracked && view.screen != null) { ScreenInput.forget(view); view.screen = null; }
            view.entry = record;
            // Pages change on the server too; follow them even while the screen isn't drawn.
            view.sync(record.screen(), Trust.allowedHere());
            view.setLive(tracked && distance <= LIVE_DISTANCE && now - view.lastSeen < 500_000_000L);
            if (pollPages) HtmlPages.poll(view);
        }
    }

    private static void closeAll(MinecraftServer server) {
        views.values().forEach(view -> {
            ScreenInput.forget(view);
            view.close();
        });
        views.clear();
        viewsServer = server;
    }
}
