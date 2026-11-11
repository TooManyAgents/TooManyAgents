package toomanyagents;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import toomanyagents.screens.ScreenTools;
import toomanyagents.ui.TooManyAgentsSettingsScreen;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.Optional;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

@Mod(value = "too_many_agents", dist = Dist.CLIENT)
public final class TooManyAgents {
    /**
     * The format of everything this mod saves, in worlds and on this computer. Raise it only when a saved shape
     * changes in a way older versions can't read, and upgrade older records when loading them.
     */
    public static final int SAVE_FORMAT = 2;
    /** A record saved by a newer version. It is written back as it was, so a downgrade can't strip what it doesn't know. */
    public static boolean newer(net.minecraft.nbt.CompoundTag tag) { return tag.getInt("format") > SAVE_FORMAT; }
    public static final String NEWER_FORMAT = "A newer version of Too Many Agents saved this world's agents. Update the mod to use them here.";

    /** Decodes a saved record whose bad fields fall back to their defaults, with a warning, instead of losing the whole record. */
    public static <A> Codec<A> tolerant(Codec<A> codec) {
        return Codec.of(codec, new Decoder<A>() {
            @Override public <T> DataResult<Pair<A, T>> decode(DynamicOps<T> ops, T input) {
                var result = codec.decode(ops, input);
                var partial = result.isError() ? result.resultOrPartial() : Optional.<Pair<A, T>>empty();
                if (partial.isEmpty()) return result;
                LOG.warn("Reset unreadable saved fields to their defaults: {}", result.error().orElseThrow().message());
                return DataResult.success(partial.get());
            }
        });
    }
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson JSON = new Gson();
    /** Long enough for a screen call's own limits to answer first. */
    private static final int SCREEN_WAIT_SECONDS = 45;
    private record WorldSession(MinecraftServer server, String id) {}
    private final AtomicReference<WorldSession> session = new AtomicReference<>();
    // JSON objects are completed on their owning game thread, then never mutated.
    private volatile JsonObject serverSnapshot;
    private volatile String snapshot = "{\"protocol\":1,\"state\":\"starting\"}";
    private volatile boolean paused = true;
    private volatile UUID localPlayer;
    private final ArrayDeque<String> chat = new ArrayDeque<>();
    private int clientTicks;
    private AgentService agents;
    private GameAccess game;
    private WorldServer worldServer;
    /** The world this client joined, when it is a guest. */
    private static volatile RemoteWorld remote;
    // Client thread: the joined world's session the agents last saw.
    private String joinedSession;
    private final ClientControls controls;

    private MinecraftServer currentServer() {
        var current = session.get();
        return current == null ? null : current.server();
    }

    /** This client's integrated server's session, while it hosts a world. */
    private String hostedSession() {
        var current = session.get();
        return current == null ? null : current.id();
    }

    /** The world session this client's agents live in, hosted or joined. */
    private String currentSession() {
        var hosted = hostedSession();
        return hosted != null ? hosted : remote.session();
    }

    /** The name of the player whose world this is, or blank when unknown. */
    public static String hostName() { return JsonState.text(worldInfo(), "host"); }

    /** The joined world's proof of its host, which keys this player's records for it; blank when not joined. */
    public static String hostSecret() {
        var joined = remote;
        return joined == null ? "" : joined.hostSecret();
    }

    /** This client has a world session, hosted or joined. */
    public static boolean inWorld() {
        var joined = remote;
        return Minecraft.getInstance().hasSingleplayerServer() || joined != null && joined.session() != null;
    }

    // Read from this client's own player each tick.
    private static volatile BodySettings.Mode modeCap;

    /** The highest game mode this player's agents may have, from their own game mode and operator level; null outside a world. */
    public static BodySettings.Mode modeCap() { return modeCap; }

    /** The world this client's agents live in, hosted or joined. */
    private static volatile World world;

    /** That world's published info, empty before the mod is set up. */
    static JsonObject worldInfo() {
        var current = world;
        return current == null ? new JsonObject() : current.worldInfo();
    }

    public TooManyAgents(IEventBus modBus, ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, (IConfigScreenFactory) (mod, parent) -> TooManyAgentsSettingsScreen.open(parent));
        AgentInventoryMenu.MENUS.register(modBus);
        BodyFishingHook.ENTITIES.register(modBus);
        modBus.addListener((net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers event) ->
            event.registerEntityRenderer(BodyFishingHook.TYPE.get(), net.minecraft.client.renderer.entity.FishingHookRenderer::new));
        toomanyagents.mobs.Mobs.register(modBus);
        toomanyagents.screens.Screens.register(modBus);
        toomanyagents.stations.Stations.register(modBus);
        toomanyagents.wards.Wards.register(modBus);
        Link.register(modBus);
        remote = new RemoteWorld((id, body) -> { if (agents != null) agents.bodyObserved(id, body, currentSession()); },
            (body, died) -> { if (agents != null) agents.bodyLost(body, died); },
            tags -> { if (agents != null) agents.otherAgents(tags, localPlayer); },
            (agentId, from, name, text) -> { if (agents != null) agents.told(agentId, from, name, text); });
        NeoForge.EVENT_BUS.addListener(AgentEdits::explosion);
        RemoteChunks.register();
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterMenuScreensEvent event) ->
            event.register(AgentInventoryMenu.TYPE.get(), toomanyagents.ui.AgentInventoryScreen::new));
        controls = new ClientControls(modBus, () -> agents);
        modBus.addListener(this::setup);
        NeoForge.EVENT_BUS.addListener(this::serverStarted);
        NeoForge.EVENT_BUS.addListener(this::serverStopping);
        NeoForge.EVENT_BUS.addListener(this::serverTick);
        NeoForge.EVENT_BUS.addListener(this::clientTick);
        NeoForge.EVENT_BUS.addListener(this::chatReceived);
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST,
            (net.neoforged.neoforge.event.ServerChatEvent event) -> {
                if (game != null && !event.isCanceled()) game.publicChat(event.getPlayer(), event.getMessage());
            });
        NeoForge.EVENT_BUS.addListener(this::despawn);
        // A dead body drops what its agent carried, as a player does, not its species' loot.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingDropsEvent event) -> {
            if (AgentRules.isAgent(event.getEntity())) event.setCanceled(true);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingExperienceDropEvent event) -> {
            if (AgentRules.isAgent(event.getEntity())) event.setCanceled(true);
        });
        // A body stays the species it was made as: lightning, drowning or growing up never turns it into another mob.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingConversionEvent.Pre event) -> {
            if (AgentRules.isAgent(event.getEntity())) event.setCanceled(true);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.RegisterCommandsEvent event) -> {
            if (game != null) game.registerCommands(event);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingEvent.LivingJumpEvent event) -> {
            if (game != null && !event.getEntity().level().isClientSide) game.bodyJumped(event.getEntity());
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent event) -> {
            if (game != null && !event.getEntity().level().isClientSide) game.shieldBlocked(event);
        });
        AgentRules.register();
        NeoForge.EVENT_BUS.addListener(this::incomingDamage);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingUseTotemEvent event) -> {
            if (game != null) game.useTotem(event);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent event) -> {
            if (game != null) game.changeTarget(event);
        });
        NeoForge.EVENT_BUS.addListener((ScriptForcedMoveEvent event) -> {
            if (game != null) game.forcedMoveAttempt(event);
        });
        NeoForge.EVENT_BUS.addListener((ScriptBlockEvent event) -> {
            if (game != null) game.blockEvent(event);
        });
        NeoForge.EVENT_BUS.addListener((ScriptChunkChangeEvent event) -> {
            if (game != null) game.chunkChange(event);
        });
        NeoForge.EVENT_BUS.addListener((ScriptContainerOpenersEvent event) -> {
            if (game != null) game.containerOpeners(event);
        });
        NeoForge.EVENT_BUS.addListener((ScriptParticleEvent event) -> {
            if (game != null) game.particleEvent(event);
        });
        NeoForge.EVENT_BUS.addListener((ScriptEntitySignalEvent event) -> {
            if (game != null) game.entitySignal(event);
        });
        NeoForge.EVENT_BUS.addListener((ScriptCollectionEvent event) -> {
            if (game != null) game.collectionEvent(event);
        });
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.NORMAL, true,
            (net.neoforged.neoforge.event.PlayLevelSoundEvent event) -> {
            if (game != null) game.soundEvent(event);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post event) -> {
            if (game == null || event.getEntity().level().isClientSide) return;
            game.bodyHurt(event);
            game.entityEvent("entityHurt", event.getEntity(), event.getSource().getEntity(), null);
        });
        // Last, so a death another mod cancels never reaches the body's drops and respawn.
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST, true,
            (net.neoforged.neoforge.event.entity.living.LivingDeathEvent event) -> {
                if (game != null) game.deathEvent(event);
            });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent.Post event) -> {
            if (game != null) game.entityEvent("playerCollect", event.getPlayer(), event.getItemEntity(), event.getOriginalStack());
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent.Finish event) -> {
            if (game != null && !event.getEntity().level().isClientSide) game.nativeUseFinished(event);
        });
        NeoForge.EVENT_BUS.addListener(this::entityJoined);
        NeoForge.EVENT_BUS.addListener(this::entityLeft);
        NeoForge.EVENT_BUS.addListener(this::entityChangingDimension);
    }

    private void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            try {
                var directory = FMLPaths.GAMEDIR.get().resolve("too-many-agents");
                game = new GameAccess(this::currentServer, this::hostedSession, () -> localPlayer, () -> paused);
                // A guest's agents reach the host's world; everyone else's, this game's own.
                var world = (World) java.lang.reflect.Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, (proxy, method, args) -> {
                    try { return method.invoke(session.get() == null && remote.session() != null ? remote : game, args); }
                    catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                });
                TooManyAgents.world = world;
                agents = new AgentService(world, this::currentSession);
                var host = new GameAccess.Owner(agents::bodyRecords, agents::agentStates,
                    (id, body) -> agents.bodyObserved(id, body, currentSession()), agents::bodyLost);
                host.told = agents::told;
                game.host(host);
                worldServer = new WorldServer(game, this::currentServer, this::hostedSession, agents::publicTags, tags -> agents.otherAgents(tags, localPlayer));
                Link.serve(worldServer);
                ScreenTools.environments(agents::environment);
                ScreenTools.screenFolders(agents::screenFolder);
                ScreenTools.terminals(agents::terminal, agents::bbConnected);
                var bridge = new LocalBridge(directory, () -> snapshot, this::command, this::agentRoute);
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

    private void despawn(MobDespawnEvent event) {
        if (AgentRules.isAgent(event.getEntity())) {
            event.setResult(MobDespawnEvent.Result.DENY);
        }
    }

    private void incomingDamage(LivingIncomingDamageEvent event) {
        if (!AgentRules.isAgent(event.getEntity())) return;
        // Until the game knows the body's mode, it is invulnerable.
        if (game == null) event.setCanceled(true);
        else game.incomingDamage(event);
    }

    private void entityJoined(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && game != null) game.restoreBody(event.getEntity());
    }

    private void entityLeft(EntityLeaveLevelEvent event) {
        if (game != null) game.bodyLeft(event.getEntity());
    }

    private void entityChangingDimension(EntityTravelToDimensionEvent event) {
        if (game != null) game.changingDimension(event.getEntity(), event.getDimension());
    }

    /** Waits up to this much game time, so a call waiting out a pause doesn't time out. */
    private static <T> T awaitGameTime(java.util.concurrent.CompletableFuture<T> reply, long seconds) throws Exception {
        long deadline = GameAccess.activeNanos() + TimeUnit.SECONDS.toNanos(seconds);
        while (true) {
            try { return reply.get(1, TimeUnit.SECONDS); }
            catch (java.util.concurrent.TimeoutException waiting) {
                if (GameAccess.activeNanos() >= deadline) throw waiting;
            }
        }
    }

    private LocalBridge.Reply agentRoute(String method, String path, JsonObject request) {
        try {
            Object result;
            if (path.equals("/v1/dev") && DevelopmentWorld.ENABLED) {
                result = method.equals("GET") ? DevelopmentChecks.snapshot() : game.development(request).get(10,TimeUnit.SECONDS);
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
                catch(java.util.concurrent.TimeoutException failure) { return new LocalBridge.Reply(504,JSON.toJson(JsonState.object("ok",false,"error",JsonState.object("message","callback_outcome_unknown_do_not_retry")))); }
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
                        case "tool" -> agents.call(id, field(request, "tool"), request.getAsJsonObject("arguments"))
                            .get(field(request, "tool").startsWith("screen_") ? SCREEN_WAIT_SECONDS : 10, TimeUnit.SECONDS);
                        default -> throw new IllegalArgumentException("unknown_endpoint");
                    };
                    if (result == null) result = new JsonObject();
                } else return LocalBridge.error(404, "unknown_endpoint");
            } else return LocalBridge.error(404, "unknown_endpoint");
            return new LocalBridge.Reply(200, JSON.toJson(result));
        } catch (TimeoutException exception) {
            return LocalBridge.error(504, "outcome_unknown_do_not_retry");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return LocalBridge.error(503, "interrupted_outcome_unknown");
        } catch (Exception exception) {
            Throwable cause = exception;
            while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) cause = cause.getCause();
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

    private static boolean flag(JsonObject object, String key) {
        if (!object.has(key)) return false;
        if (!object.get(key).isJsonPrimitive() || !object.getAsJsonPrimitive(key).isBoolean()) {
            throw new IllegalArgumentException(key + "_must_be_a_boolean");
        }
        return object.get(key).getAsBoolean();
    }

    private void serverStarted(ServerStartedEvent event) {
        if (event.getServer().isDedicatedServer()) return;
        serverSnapshot = null;
        session.set(new WorldSession(event.getServer(), UUID.randomUUID().toString()));
        CameraCapture.prepare(event.getServer().overworld());
    }

    private void serverStopping(ServerStoppingEvent event) {
        var current = session.get();
        if (current != null && current.server() == event.getServer()) {
            session.compareAndSet(current, null);
            if (game != null) game.stopped(event.getServer());
            if (agents != null) agents.worldClosed(current.id());
            serverSnapshot = null;
        }
        LocalState.flush();
    }

    private void serverTick(ServerTickEvent.Post event) {
        if (game != null && !event.getServer().isDedicatedServer()) game.tick(event.getServer());
        if (worldServer != null && !event.getServer().isDedicatedServer()) worldServer.tick(event.getServer());
        if (DevelopmentWorld.ENABLED) DevelopmentChecks.tick(event.getServer());
        var current = session.get();
        if (current == null || current.server() != event.getServer() || event.getServer().getTickCount() % 5 != 0) return;
        var player = localPlayer == null ? null : event.getServer().getPlayerList().getPlayer(localPlayer);
        if (player == null) return;
        var result = new JsonObject();
        result.addProperty("session", current.id());
        result.addProperty("sampledAtMs", System.currentTimeMillis());
        result.addProperty("tick", event.getServer().getTickCount());
        result.addProperty("dimension", player.level().dimension().location().toString());
        result.add("player", Observations.entity(player));
        var nearby = player.serverLevel().getEntities(player, player.getBoundingBox().inflate(32), Entity::isAlive);
        nearby.sort(Comparator.comparingDouble(player::distanceToSqr));
        var entities = new JsonArray();
        nearby.stream().limit(64).forEach(entity -> entities.add(Observations.entity(entity)));
        result.add("entities", entities);
        result.addProperty("entitiesTruncated", nearby.size() > 64);
        result.addProperty("radius", 32);
        result.add("remoteChunks", RemoteChunks.get(event.getServer()).snapshot());
        result.addProperty("averageTickMs", event.getServer().getAverageTickTimeNanos() / 1_000_000.0);
        int loadedChunks = 0;
        for (var level : event.getServer().getAllLevels()) loadedChunks += level.getChunkSource().getLoadedChunksCount();
        result.addProperty("loadedChunks", loadedChunks);
        serverSnapshot = result;
    }

    private void clientTick(ClientTickEvent.Post event) {
        DevelopmentWorld.tick();
        var mc = Minecraft.getInstance();
        paused = mc.isPaused();
        if (game != null) game.clientTick();
        localPlayer = mc.player == null ? null : mc.player.getUUID();
        modeCap = mc.player == null || mc.gameMode == null ? null : BodySettings.cap(mc.gameMode.getPlayerMode(), mc.gameMode.getPreviousPlayerMode(), mc.player.hasPermissions(2));
        if (agents != null) agents.ownerCap(modeCap);
        if (!mc.isLocalServer()) remote.tick();
        String joined = session.get() == null ? remote.session() : null;
        if (!java.util.Objects.equals(joined, joinedSession)) {
            // As serverStopping does for a hosted world.
            if (joinedSession != null) {
                if (agents != null) agents.worldClosed(joinedSession);
                LocalState.flush();
            }
            joinedSession = joined;
        }
        if (++clientTicks % 5 != 0) return;
        if (joined != null && agents != null) remote.publishOwner(agents.bodyRecords(), agents.agentStates());
        if (joined != null && agents != null) remote.publishTags(agents.publicTags());
        var result = new JsonObject();
        var current = session.get();
        result.addProperty("protocol", 1);
        result.addProperty("pid", ProcessHandle.current().pid());
        result.addProperty("sampledAtMs", System.currentTimeMillis());
        result.addProperty("state", mc.level == null ? "menu" : current == null && joined == null ? "multiplayer_unsupported" : "world");
        if (mc.level != null && joined != null) result.addProperty("guest", true);
        result.addProperty("paused", paused);
        result.addProperty("screen", mc.screen == null ? "game" : mc.screen.getClass().getSimpleName());
        result.addProperty("fps", mc.getFps());
        result.addProperty("heapUsedBytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        if (DevelopmentClient.enabled()) result.add("development", DevelopmentClient.snapshot());
        if ((current != null || joined != null) && mc.level != null) {
            result.addProperty("session", current != null ? current.id() : joined);
            var authoritative = serverSnapshot;
            if (current != null && authoritative != null && authoritative.get("session").getAsString().equals(current.id())) {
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
        snapshot = JSON.toJson(result);
    }

    private void chatReceived(ClientChatReceivedEvent event) {
        synchronized (chat) {
            chat.addLast(event.getMessage().getString());
            while (chat.size() > 20) chat.removeFirst();
        }
    }

    private LocalBridge.Reply command(JsonObject request) {
        var current = session.get();
        if (current == null && remote.session() != null) return LocalBridge.error(409, "commands_run_on_the_host_only");
        if (current == null || !current.id().equals(request.get("session").getAsString())) {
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
        current.server().execute(() -> {
            if (System.nanoTime() > deadline || !state.compareAndSet("queued", "running")) {
                reply.complete(LocalBridge.error(408, "expired_before_execution"));
                return;
            }
            if (session.get() != current || paused) {
                reply.complete(LocalBridge.error(409, "world_changed_or_paused"));
                return;
            }
            var player = localPlayer == null ? null : current.server().getPlayerList().getPlayer(localPlayer);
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
                current.server().getCommands().performPrefixedCommand(player.createCommandSourceStack().withSource(source)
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
        } catch (java.util.concurrent.ExecutionException exception) {
            return LocalBridge.error(500, "command_failed");
        }
    }
}
