package toomanyagents;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import toomanyagents.screens.ScreenCalls;
import toomanyagents.ui.TooManyAgentsSettingsScreen;

/**
 * The player's own half, on their client: their agents and BB, the panels, and how the mod's things look. It reaches
 * the world this client hosts directly, and any other through RemoteWorld.
 */
@Mod(value = "too_many_agents", dist = Dist.CLIENT)
public final class TooManyAgentsClient {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson JSON = new Gson();
    /** Long enough for a screen call's own limits to answer first. */
    private static final int SCREEN_WAIT_SECONDS = 45;
    // JSON objects are completed on their owning game thread, then never mutated.
    private volatile JsonObject serverSnapshot;
    private volatile String snapshot = "{\"protocol\":1,\"state\":\"starting\"}";
    // Only development tools read the state, so it is built only until 30 s after they last asked.
    private static final long STATE_QUIET_NANOS = TimeUnit.SECONDS.toNanos(30);
    private volatile long stateWantedUntil = System.nanoTime();
    private volatile boolean paused = true;
    private final ArrayDeque<String> chat = new ArrayDeque<>();
    private int clientTicks;
    private AgentService agents;
    /** This player's agents as the world they host reaches them. */
    private GameAccess.Owner host;
    /** The world this client joined, when it is a guest. */
    private static volatile RemoteWorld remote;
    // Client thread: the joined world's session the agents last saw.
    private String joinedSession;
    private final ClientControls controls;

    /** This client's integrated server's session, while it hosts a world. */
    private static String hostedSession() { return TooManyAgents.session(); }

    /** The joined world's session while this client is a guest, else null. */
    private static String joined() { return hostedSession() == null ? remote.session() : null; }

    /** The world session this client's agents live in, hosted or joined. */
    public static String currentSession() {
        var hosted = hostedSession();
        return hosted != null ? hosted : remote.session();
    }

    /** The name of the player whose world this is, or blank when unknown. */
    public static String hostName() { return JsonState.text(worldInfo(), "host"); }

    /** This client has a world session, hosted or joined. */
    public static boolean inWorld() {
        var joined = remote;
        return Minecraft.getInstance().hasSingleplayerServer() || joined != null && joined.session() != null;
    }

    // Read from this client's own player each tick.
    private static volatile BodySettings.Mode modeCap;

    /** The highest game mode this player's agents may have, from their own game mode and operator level; null outside a world. */
    public static BodySettings.Mode modeCap() { return modeCap; }

    /** The published info of the world this client's agents live in, hosted or joined: only to read, never to change. */
    public static JsonObject worldInfo() { return joined() != null ? remote.publishedInfo() : TooManyAgents.game.publishedInfo(); }

    public TooManyAgentsClient(IEventBus modBus, ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, (IConfigScreenFactory) (mod, parent) -> TooManyAgentsSettingsScreen.open(parent));
        //? if >=26.4 {
        var renderers = net.neoforged.neoforge.client.registries.DependentDeferredRegister.createEntityRenderers("too_many_agents");
        renderers.registerRenderer(BodyFishingHook.TYPE, net.minecraft.client.renderer.entity.FishingHookRenderer::new);
        renderers.register(modBus);
        var screens = net.neoforged.neoforge.client.registries.DependentDeferredRegister.createMenuScreens("too_many_agents");
        screens.registerScreen(AgentInventoryMenu.TYPE, toomanyagents.ui.AgentInventoryScreen::new);
        screens.<toomanyagents.stations.StationItemMenu, toomanyagents.ui.BlockScreen>registerScreen(toomanyagents.stations.Stations.ITEM_MENU,
            (menu, inventory, title) -> new toomanyagents.ui.BlockScreen(agents, menu, inventory, title));
        screens.<toomanyagents.stations.StationItemMenu, toomanyagents.ui.BlockScreen>registerScreen(toomanyagents.stations.Stations.PROJECT_MENU,
            (menu, inventory, title) -> new toomanyagents.ui.BlockScreen(agents, menu, inventory, title));
        screens.register(modBus);
        //?} else {
        /*modBus.addListener((net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers event) ->
            event.registerEntityRenderer(BodyFishingHook.TYPE.get(), net.minecraft.client.renderer.entity.FishingHookRenderer::new));
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterMenuScreensEvent event) -> {
            event.register(AgentInventoryMenu.TYPE.get(), toomanyagents.ui.AgentInventoryScreen::new);
            event.<toomanyagents.stations.StationItemMenu, toomanyagents.ui.BlockScreen>register(toomanyagents.stations.Stations.ITEM_MENU.get(),
                (menu, inventory, title) -> new toomanyagents.ui.BlockScreen(agents, menu, inventory, title));
            event.<toomanyagents.stations.StationItemMenu, toomanyagents.ui.BlockScreen>register(toomanyagents.stations.Stations.PROJECT_MENU.get(),
                (menu, inventory, title) -> new toomanyagents.ui.BlockScreen(agents, menu, inventory, title));
        });
        *///?}
        //? if >=26.3 {
        // The project item's tint is in its item model, items/project_block.json.
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.BlockTintSources event) -> {
            event.register(java.util.List.of(new net.minecraft.client.color.block.BlockTintSource() {
                @Override public int color(net.minecraft.world.level.block.state.BlockState state) { return 0xFF3C3F45; }
                @Override public int colorInWorld(net.minecraft.world.level.block.state.BlockState state, net.minecraft.client.renderer.block.BlockAndTintGetter level, net.minecraft.core.BlockPos pos) {
                    return state.getValue(toomanyagents.stations.ProjectBlock.LINKED)
                        && level.getBlockEntity(pos) instanceof toomanyagents.stations.ProjectBlockEntity block && !block.color().isEmpty()
                            ? 0xFF000000 | ProjectColor.worldRgb(block.color()) : 0xFF3C3F45;
                }
            }), toomanyagents.stations.Stations.PROJECT.get());
            event.register(java.util.List.of(new net.minecraft.client.color.block.BlockTintSource() {
                @Override public int color(net.minecraft.world.level.block.state.BlockState state) { return 0xFFFFFFFF; }
                @Override public int colorInWorld(net.minecraft.world.level.block.state.BlockState state, net.minecraft.client.renderer.block.BlockAndTintGetter level, net.minecraft.core.BlockPos pos) {
                    return level.getBlockEntity(pos) instanceof toomanyagents.stations.StationBlockEntity block
                        ? 0xFF000000 | ProjectColor.worldRgb(block.projectColor()) : 0xFFFFFFFF;
                }
            }), toomanyagents.stations.Stations.STATION.get());
        });
        //?} else {
        /*modBus.addListener((net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Block event) -> {
            event.register((state, level, pos, tint) -> tint == 0 && state.getValue(toomanyagents.stations.ProjectBlock.LINKED)
                && level != null && pos != null && level.getBlockEntity(pos) instanceof toomanyagents.stations.ProjectBlockEntity block && !block.color().isEmpty()
                    ? ProjectColor.worldRgb(block.color()) : 0x3C3F45, toomanyagents.stations.Stations.PROJECT.get());
            event.register((state, level, pos, tint) -> tint == 0 && level != null && pos != null
                && level.getBlockEntity(pos) instanceof toomanyagents.stations.StationBlockEntity block
                    ? ProjectColor.worldRgb(block.projectColor()) : 0xFFFFFF, toomanyagents.stations.Stations.STATION.get());
        });
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item event) -> {
            event.register((stack, tint) -> tint == 0 ? 0x3C3F45 : 0xFFFFFF, toomanyagents.stations.Stations.PROJECT_ITEM.get());
            toomanyagents.stations.Stations.BOWS.forEach(bow -> event.register(toomanyagents.stations.SummoningBow::tint, bow.get()));
        });
        *///?}
        // Break a project block like a whole block: vanilla spawns at least eight particles per box of its carved shape.
        modBus.addListener((net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent event) ->
            event.registerBlock(new net.neoforged.neoforge.client.extensions.common.IClientBlockExtensions() {
                @Override public boolean addDestroyEffects(net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.Level level,
                        net.minecraft.core.BlockPos pos, net.minecraft.client.particle.ParticleEngine particles) {
                    if (!(level instanceof net.minecraft.client.multiplayer.ClientLevel client)) return false;
                    for (int x = 0; x < 4; x++) for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) {
                        double dx = (x + 0.5) / 4, dy = (y + 0.5) / 4, dz = (z + 0.5) / 4;
                        particles.add(new net.minecraft.client.particle.TerrainParticle(client, pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz,
                            dx - 0.5, dy - 0.5, dz - 0.5, state, pos).updateSprite(state, pos));
                    }
                    return true;
                }
            }, toomanyagents.stations.Stations.PROJECT.get()));
        toomanyagents.mobs.MobRenderers.register(modBus);
        toomanyagents.update.Updates.start(container.getModInfo(), BbServer.HOME);
        Contained.listen(net.neoforged.neoforge.client.event.ScreenEvent.Init.Post.class, toomanyagents.ui.DownloadPrompt::title);
        toomanyagents.screens.ScreenViews.register(modBus);
        GuestLink.register();
        remote = new RemoteWorld((id, body) -> { if (agents != null) agents.bodyObserved(id, body, currentSession()); },
            (body, died) -> { if (agents != null) agents.bodyLost(body, died); },
            tags -> { if (agents != null) agents.otherAgents(tags); },
            (agentId, from, text, wake) -> { if (agents != null) agents.told(agentId, from, text, wake); });
        controls = new ClientControls(modBus, () -> agents);
        modBus.addListener(this::setup);
        Contained.listen(ServerTickEvent.Post.class, this::serverSnapshot);
        Contained.listen(ClientTickEvent.Post.class, this::clientTick);
        Contained.listen(ClientChatReceivedEvent.class, this::chatReceived);
        // Before KubeJS decides whether to show its error screen instead of the title screen.
        Contained.listen(net.neoforged.bus.api.EventPriority.HIGH, false, net.neoforged.neoforge.client.event.ScreenEvent.Opening.class, event -> KubePacks.OnClient.opening(event));
        // Agents' packs that stopped the world opening, and KubeJS scripts that failed as the game started: their agents and the player hear of it in the world.
        Contained.listen(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingIn.class, event -> {
            var server = Minecraft.getInstance().getSingleplayerServer();
            if (server == null) return;
            server.execute(() -> {
                var untold = new java.util.ArrayList<>(PackGuard.untold(server));
                if (KubePacks.installed()) untold.addAll(KubePacks.untold(server));
                for (var told : untold) {
                    AgentReplies.line(told.line());
                    if (agents != null && !told.agent().isBlank()) agents.wakingNotice(told.agent(), told.text());
                }
            });
        });
        Contained.listen(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class, event -> {
            if (event.getLevel().isClientSide() && event.getEntity() instanceof net.minecraft.world.entity.animal.bee.Bee bee)
                Minecraft.getInstance().getSoundManager().queueTickingSound(new BeeHoverSound(bee));
        });
        Contained.listen(net.neoforged.neoforge.event.server.ServerStartedEvent.class, event -> {
            var rolledBack = PackGuard.opened(event.getServer());
            KubePacks.reconcile(event.getServer(), rolledBack);
        });
        // A pack turned off with /datapack takes its KubeJS files with it; a pack change sees to its own.
        Contained.listen(net.neoforged.neoforge.event.OnDatapackSyncEvent.class, event -> {
            var server = event.getPlayerList().getServer();
            if (event.getPlayer() == null) server.execute(() -> { if (!Packs.busy()) KubePacks.reconcile(server, java.util.List.of()); });
        });
    }

    private void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            try {
                var user = Minecraft.getInstance().getUser();
                toomanyagents.stations.Stations.hostedBy(new GameProfile(user.getProfileId(), user.getName()));
                var directory = FMLPaths.GAMEDIR.get().resolve("too-many-agents");
                var game = TooManyAgents.game;
                var own = game.as(user.getProfileId());
                // A guest's agents reach the host's world; everyone else's, this game's own, as its player.
                agents = new AgentService(() -> joined() != null ? remote : own, TooManyAgentsClient::currentSession);
                host = new GameAccess.Owner(agents::bodyRecords, agents::agentStates,
                    (id, body) -> agents.bodyObserved(id, body, currentSession()), agents::bodyLost, agents::told);
                game.host(host);
                TooManyAgents.worldServer.host(agents::publicTags, agents::otherAgents);
                TooManyAgents.worldClosed = session -> {
                    agents.worldClosed(session);
                    serverSnapshot = null;
                };
                ScreenCalls.environments(agents::environment);
                ScreenCalls.screenFolders(agents::screenFolder);
                ScreenCalls.terminals(agents::terminal, agents::bbConnected);
                var bridge = new LocalBridge(directory, this::state, this::command, this::agentRoute);
                agents.bridgeConnection(bridge.url(),bridge.token());
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    bridge.close();
                    agents.close();
                }, "too_many_agents-shutdown"));
                LOG.info("Too Many Agents local interface ready; connection details in too-many-agents/connection.json");
            } catch (IOException exception) {
                LOG.error("Too Many Agents local interface could not start", exception);
            }
        });
    }

    /** A body's fishing hook draws its line from the body, through a stand-in player that never joins the world. */
    static Player fishingOwner(BodyFishingHook hook, Player standIn, LivingEntity visible) {
        if (standIn == null) standIn = new net.minecraft.client.player.RemotePlayer(
            (net.minecraft.client.multiplayer.ClientLevel) hook.level(), new GameProfile(visible.getUUID(), "[Body fishing]"));
        double eyeOffset = visible.getEyeHeight() - standIn.getEyeHeight();
        standIn.setPos(visible.getX(), visible.getY() + eyeOffset, visible.getZ());
        standIn.xo = visible.xo;
        standIn.yo = visible.yo + eyeOffset;
        standIn.zo = visible.zo;
        standIn.setYRot(visible.getYRot());
        standIn.setXRot(visible.getXRot());
        standIn.yBodyRot = visible.yBodyRot;
        standIn.yBodyRotO = visible.yBodyRotO;
        //? if >=26.3 {
        standIn.swingState.oldAnimation = visible.swingState.oldAnimation;
        standIn.swingState.animation = visible.swingState.animation;
        //?} else {
        /*standIn.attackAnim = visible.attackAnim;
        standIn.oAttackAnim = visible.oAttackAnim;
        *///?}
        standIn.setShiftKeyDown(visible.isShiftKeyDown());
        standIn.setMainArm(visible.getMainArm());
        standIn.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, visible.getMainHandItem());
        standIn.fishing = hook;
        return standIn;
    }

    /** Waits up to this much game time, so a call waiting out a pause doesn't time out. */
    private static <T> T awaitGameTime(CompletableFuture<T> reply, long seconds) throws Exception {
        long deadline = GameAccess.activeNanos() + TimeUnit.SECONDS.toNanos(seconds);
        while (true) {
            try { return reply.get(1, TimeUnit.SECONDS); }
            catch (TimeoutException waiting) {
                if (GameAccess.activeNanos() >= deadline) throw waiting;
            }
        }
    }

    private LocalBridge.Reply agentRoute(String method, String path, JsonObject request) {
        try {
            Object result;
            if (path.equals("/v1/dev") && DevelopmentWorld.ENABLED) {
                result = method.equals("GET") ? DevelopmentChecks.snapshot() : TooManyAgents.game.development(request).get(10,TimeUnit.SECONDS);
            } else if (path.equals("/v1/bb") && method.equals("POST")) {
                if ("script".equals(field(request, "op")) && request.has("arguments")
                    && request.get("arguments").isJsonObject()
                    && "stream".equals(field(request.getAsJsonObject("arguments"), "operation"))) {
                    var stream = new ScriptStream();
                    agents.callback(request, stream).whenComplete((done, failure) -> {
                        if (failure == null) stream.finish();
                        else stream.fail(failure);
                    });
                    return new LocalBridge.Reply(200, "", stream);
                }
                // Script completion waits hold an HTTP thread, never the
                // game thread. Their script deadline and scope cancellation still apply.
                boolean scriptWait = "script".equals(field(request, "op"))
                    && request.has("arguments") && request.get("arguments").isJsonObject()
                    && java.util.Set.of("awaitAction", "awaitTicks").contains(field(request.getAsJsonObject("arguments"), "operation"));
                // Screen calls bound their own waits: page loads at 15s, DevTools at 30s.
                boolean screen = "screen".equals(field(request, "op"));
                try {
                    var reply = agents.callback(request);
                    result = JsonState.object("ok",true,"result",screen ? reply.get(SCREEN_WAIT_SECONDS,TimeUnit.SECONDS) : awaitGameTime(reply, scriptWait ? 310 : 15));
                }
                catch(TimeoutException failure) { return new LocalBridge.Reply(504,JSON.toJson(JsonState.object("ok",false,"error",JsonState.object("message","callback_outcome_unknown_do_not_retry")))); }
                catch(InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    return new LocalBridge.Reply(503, JSON.toJson(JsonState.object("ok",false,"error",
                        JsonState.object("code","interrupted_outcome_unknown","message","interrupted_outcome_unknown"))));
                }
                catch(Exception failure) {
                    Throwable cause = failure;
                    while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) cause = cause.getCause();
                    boolean stale = cause instanceof AgentService.StaleSessionException;
                    var rejection = cause instanceof ScriptRequestRejection known ? known : null;
                    int status = stale ? 409 : rejection != null ? 400 : 500;
                    String code = stale ? "world_session_changed" : rejection != null ? rejection.code : "callback_failed";
                    return new LocalBridge.Reply(status, JSON.toJson(JsonState.object("ok",false,"error",
                        JsonState.object("code",code,"message",cause.getMessage()))));
                }
            } else if (path.equals("/v1/agents/providers")) result = agents.backendStatus().get(30,TimeUnit.SECONDS);
            else if (path.equals("/v1/agents/projects")) result = method.equals("GET") ? agents.projects() : agents.projectCommand(request).get(110,TimeUnit.SECONDS);
            else if (method.equals("GET") && path.equals("/v1/agents")) result = agents.list();
            else if (method.equals("GET") && path.equals("/v1/agents/catalog")) result = agents.catalog().get(100, TimeUnit.SECONDS);
            else if (method.equals("GET") && path.startsWith("/v1/agents/catalog/")) result = agents.catalog(path.substring("/v1/agents/catalog/".length())).get(100, TimeUnit.SECONDS);
            else if (method.equals("POST") && path.equals("/v1/agents/spawn")) {
                var id = agents.spawn(request).get(110, TimeUnit.SECONDS);
                var created = new JsonObject();
                created.addProperty("id", id);
                result = created;
            } else if (method.equals("POST") && path.equals("/v1/ui")) {
                String action = field(request, "action");
                result = switch (action) {
                    case "click", "drag", "hover", "text", "key", "close", "scroll" -> controls.input(request).get(10, TimeUnit.SECONDS);
                    default -> controls.inspect(request).get(10, TimeUnit.SECONDS);
                };
            } else if (path.startsWith("/v1/agents/")) {
                var parts = path.substring("/v1/agents/".length()).split("/");
                String id = parts[0];
                if (method.equals("GET") && parts.length == 1) result = agents.snapshot(id);
                else if (method.equals("POST") && parts.length == 2) {
                    result = switch (parts[1]) {
                        case "message" -> agents.send(id, request).get(100, TimeUnit.SECONDS);
                        case "cancel-queued" -> agents.cancelQueued(id, field(request, "messageId")).get(10, TimeUnit.SECONDS);
                        case "transcript" -> agents.transcript(id,request).get(10, TimeUnit.SECONDS);
                        case "inventory" -> agents.inventory(id).get(10, TimeUnit.SECONDS);
                        case "settings" -> agents.updateSettings(id,request).get(10,TimeUnit.SECONDS);
                        case "interrupt" -> agents.interrupt(id).get(100, TimeUnit.SECONDS);
                        case "remove" -> agents.remove(id, false).get(100, TimeUnit.SECONDS);
                        case "archive" -> agents.remove(id, true).get(100, TimeUnit.SECONDS);
                        case "conversation-archive" -> agents.archiveConversation(id, true).get(100, TimeUnit.SECONDS);
                        case "conversation-restore" -> agents.archiveConversation(id, false).get(100, TimeUnit.SECONDS);
                        case "respond" -> agents.respond(id, field(request, "requestId"), request.getAsJsonObject("resolution")).get(100, TimeUnit.SECONDS);
                        // A development game runs the plugin's own tool, as an agent's call would; raw reaches Java's operations directly.
                        case "tool" -> DevelopmentWorld.ENABLED && !request.has("raw")
                            ? agents.devTool(id, field(request, "tool"), request.getAsJsonObject("arguments")).get(300, TimeUnit.SECONDS)
                            : agents.call(id, field(request, "tool"), request.getAsJsonObject("arguments"))
                                .get(field(request, "tool").startsWith("screen_") ? SCREEN_WAIT_SECONDS : 10, TimeUnit.SECONDS);
                        default -> throw new IllegalArgumentException("unknown_endpoint");
                    };
                    if (result == null) result = new JsonObject();
                } else return LocalBridge.error(404, "unknown_endpoint");
            } else return LocalBridge.error(404, "unknown_endpoint");
            return new LocalBridge.Reply(200, JsonState.wire(JSON.toJsonTree(result)));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return LocalBridge.error(503, "interrupted_outcome_unknown");
        } catch (Exception exception) {
            Throwable cause = exception;
            while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) cause = cause.getCause();
            // Our wait running out, or the request's own timeout.
            if (cause instanceof TimeoutException) return LocalBridge.error(504, "outcome_unknown_do_not_retry");
            return LocalBridge.error(400, cause.getMessage() == null ? "agent_request_failed" : cause.getMessage());
        }
    }

    private static String field(JsonObject object, String key) {
        if (!object.has(key) || object.get(key).isJsonNull()) return "";
        if (!object.get(key).isJsonPrimitive() || !object.getAsJsonPrimitive(key).isString()) {
            throw new IllegalArgumentException(key + "_must_be_a_string");
        }
        return object.get(key).getAsString();
    }

    private boolean stateWanted() { return System.nanoTime() - stateWantedUntil < 0; }

    /**
     * GET /v1/state. After a quiet spell the owning threads build it afresh, the server's part first, before it answers.
     * One request at a time, so another that comes while it is built waits for it rather than read the old one.
     */
    private synchronized String state() {
        boolean cold = !stateWanted();
        if (cold) serverSnapshot = null;
        stateWantedUntil = System.nanoTime() + STATE_QUIET_NANOS;
        if (!cold) return snapshot;
        var server = TooManyAgents.server();
        var serverPart = server == null ? CompletableFuture.<Void>completedFuture(null) : CompletableFuture.runAsync(() -> serverSnapshot(server), server);
        try {
            serverPart.completeOnTimeout(null, 2, TimeUnit.SECONDS).exceptionally(failure -> null)
                .thenRunAsync(this::publishState, Minecraft.getInstance()).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException ignored) {
            // A client too busy to answer leaves its last state, as before.
        }
        return snapshot;
    }

    private void serverSnapshot(ServerTickEvent.Post event) {
        if (event.getServer().getTickCount() % 5 == 0 && stateWanted()) serverSnapshot(event.getServer());
    }

    /** The integrated server's own view for tools/game: its player and what is near them. Server thread. */
    private void serverSnapshot(net.minecraft.server.MinecraftServer server) {
        String current = TooManyAgents.session();
        // A stopped server runs what it is given on the caller's thread.
        if (current == null || TooManyAgents.server() != server || !server.isSameThread()) return;
        var player = server.getPlayerList().getPlayer(Minecraft.getInstance().getUser().getProfileId());
        if (player == null) return;
        var result = new JsonObject();
        result.addProperty("session", current);
        result.addProperty("sampledAtMs", System.currentTimeMillis());
        result.addProperty("tick", server.getTickCount());
        result.addProperty("dimension", player.level().dimension().identifier().toString());
        result.add("player", Observations.entity(player));
        var nearby = ((net.minecraft.server.level.ServerLevel) player.level()).getEntities(player, player.getBoundingBox().inflate(32), Entity::isAlive);
        nearby.sort(Comparator.comparingDouble(player::distanceToSqr));
        var entities = new JsonArray();
        nearby.stream().limit(64).forEach(entity -> entities.add(Observations.entity(entity)));
        result.add("entities", entities);
        result.addProperty("entitiesTruncated", nearby.size() > 64);
        result.addProperty("radius", 32);
        result.add("remoteChunks", RemoteChunks.get(server).snapshot());
        result.addProperty("averageTickMs", server.getAverageTickTimeNanos() / 1_000_000.0);
        int loadedChunks = 0;
        for (var level : server.getAllLevels()) loadedChunks += level.getChunkSource().getLoadedChunksCount();
        result.addProperty("loadedChunks", loadedChunks);
        serverSnapshot = result;
    }

    private void clientTick(ClientTickEvent.Post event) {
        // Offer any known mod update before installing the current release's runtime.
        var title = toomanyagents.update.Updates.tick();
        if (title != null) {
            toomanyagents.ui.DownloadPrompt.tickTitle(title);
            DevelopmentClient.openWorld();
        }
        var mc = Minecraft.getInstance();
        paused = mc.isPaused();
        TooManyAgents.paused = paused;
        TooManyAgents.game.expireQueued();
        modeCap = mc.player == null || mc.gameMode == null ? null : BodySettings.cap(mc.gameMode.getPlayerMode(), mc.gameMode.getPreviousPlayerMode(), Compat.gamemaster(mc.player), mc.hasSingleplayerServer());
        if (agents != null) {
            agents.tick();
            agents.ownerCap(modeCap);
            agents.ownerReflexes(TooManyAgentsClientSettings.get().reflexes());
        }
        if (!mc.isLocalServer()) remote.tick();
        String joined = joined();
        if (!Objects.equals(joined, joinedSession)) {
            // As serverStopping does for a hosted world.
            if (joinedSession != null) {
                if (agents != null) agents.worldClosed(joinedSession);
                LocalState.flush();
            }
            joinedSession = joined;
        }
        if (++clientTicks % 5 != 0) return;
        // Until this world's records load, its setting isn't known, so others aren't heard.
        String others = agents == null ? "none" : Objects.requireNonNullElse(agents.otherPlayers(), "none");
        if (joined != null && agents != null) remote.publishOwner(agents.bodyRecords(), agents.agentStates(), others);
        if (joined != null && agents != null) remote.publishTags(agents.publicTags());
        // The host player's agents hear others as this player set it for this world, as a guest's publish theirs.
        if (host != null) host.others = Listen.of(others);
        if (stateWanted()) publishState();
    }

    /** This client's state for GET /v1/state. Client thread. */
    private void publishState() {
        var mc = Minecraft.getInstance();
        String joined = joined();
        var result = new JsonObject();
        String current = hostedSession();
        result.addProperty("protocol", 1);
        result.addProperty("pid", ProcessHandle.current().pid());
        result.addProperty("sampledAtMs", System.currentTimeMillis());
        result.addProperty("state", mc.level == null ? "menu" : current == null && joined == null ? "multiplayer_unsupported" : "world");
        if (mc.level != null && joined != null) {
            // Which world this test client joined: its address, and the hosting player, blank on a dedicated server.
            result.addProperty("guest", true);
            if (mc.getCurrentServer() != null) result.addProperty("address", mc.getCurrentServer().ip);
            result.addProperty("host", hostName());
        }
        result.addProperty("paused", paused);
        result.addProperty("screen", mc.gui.screen() == null ? "game" : mc.gui.screen().getClass().getSimpleName());
        result.addProperty("fps", mc.getFps());
        result.addProperty("heapUsedBytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        if (DevelopmentClient.enabled()) result.add("development", DevelopmentClient.snapshot());
        if ((current != null || joined != null) && mc.level != null) {
            result.addProperty("session", current != null ? current : joined);
            var authoritative = serverSnapshot;
            if (current != null && authoritative != null && authoritative.get("session").getAsString().equals(current)) {
                result.add("server", authoritative);
            }
            var target = new JsonObject();
            if (mc.hitResult instanceof EntityHitResult hit) {
                target.addProperty("kind", "entity");
                target.addProperty("uuid", hit.getEntity().getUUID().toString());
            } else if (mc.hitResult instanceof BlockHitResult hit && hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS) {
                var pos = hit.getBlockPos();
                target.addProperty("kind", "block");
                target.add("position", Observations.coordinates(pos.getX(), pos.getY(), pos.getZ()));
                target.addProperty("face", hit.getDirection().getName());
                target.addProperty("block", BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(pos).getBlock()).toString());
            } else {
                target.addProperty("kind", "miss");
            }
            result.add("crosshair", target);
        }
        var messages = new JsonArray();
        synchronized (chat) { chat.forEach(messages::add); }
        result.add("recentChat", messages);
        snapshot = JsonState.wire(result);
    }

    private void chatReceived(ClientChatReceivedEvent event) {
        // Agents' lines come with their faces; this player can turn them off.
        if (!TooManyAgentsClientSettings.get().headsInChat()) event.setMessage(MobFaces.withoutFaces(event.getMessage()));
        var message = event.getMessage();
        //? if >=26.4 {
        // From 26.4 a player's message comes without the sender's name, which is added after.
        if (event.getBoundChatType() != null) message = event.getBoundChatType().decorate(message);
        //?}
        synchronized (chat) {
            chat.addLast(message.getString());
            while (chat.size() > 20) chat.removeFirst();
        }
    }

    private LocalBridge.Reply command(JsonObject request) {
        String current = hostedSession();
        var server = TooManyAgents.server();
        if (joined() != null) return LocalBridge.error(409, "commands_run_on_the_host_only");
        if (current == null || server == null || !current.equals(request.get("session").getAsString())) {
            return LocalBridge.error(409, "world_changed");
        }
        if (paused) return LocalBridge.error(409, "game_paused");
        String text = request.get("command").getAsString().strip();
        if (text.isEmpty() || text.length() > 4096 || text.contains("\n") || text.contains("\r")) {
            return LocalBridge.error(400, "invalid_command");
        }
        var reply = new CompletableFuture<LocalBridge.Reply>();
        var state = new AtomicReference<>("queued");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        server.execute(() -> {
            if (System.nanoTime() > deadline || !state.compareAndSet("queued", "running")) {
                reply.complete(LocalBridge.error(408, "expired_before_execution"));
                return;
            }
            if (!current.equals(TooManyAgents.session()) || paused) {
                reply.complete(LocalBridge.error(409, "world_changed_or_paused"));
                return;
            }
            var player = server.getPlayerList().getPlayer(Minecraft.getInstance().getUser().getProfileId());
            if (player == null) {
                reply.complete(LocalBridge.error(409, "player_unavailable"));
                return;
            }
            try {
                // Preserve the player's own permission level; never elevate to server console.
                // Feedback still reaches the player, and is also returned to the caller.
                var output = new JsonArray();
                var result = new JsonObject();
                var source = new net.minecraft.commands.CommandSource() {
                    @Override public void sendSystemMessage(net.minecraft.network.chat.Component message) {
                        output.add(message.getString());
                        player.sendSystemMessage(message);
                    }
                    @Override public boolean acceptsSuccess() { return true; }
                    @Override public boolean acceptsFailure() { return true; }
                    @Override public boolean shouldInformAdmins() { return false; }
                };
                server.getCommands().performPrefixedCommand(player.createCommandSourceStack().withSource(source)
                    .withCallback((success, value) -> { result.addProperty("success", success); result.addProperty("result", value); }), text);
                result.addProperty("status", "done");
                if (!result.has("success")) result.addProperty("success", false);
                result.add("output", output);
                reply.complete(new LocalBridge.Reply(200, result.toString()));
            } catch (RuntimeException exception) {
                LOG.error("Too Many Agents command failed", exception);
                reply.complete(LocalBridge.error(500, "command_failed"));
            }
        });
        try {
            return reply.get(4, TimeUnit.SECONDS);
        } catch (TimeoutException exception) {
            return state.compareAndSet("queued", "cancelled") ? LocalBridge.error(408, "expired_before_execution") :
                LocalBridge.error(504, "outcome_unknown_do_not_retry");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return state.compareAndSet("queued", "cancelled") ? LocalBridge.error(503, "interrupted") :
                LocalBridge.error(503, "interrupted_outcome_unknown");
        } catch (ExecutionException exception) {
            return LocalBridge.error(500, "command_failed");
        }
    }
}
