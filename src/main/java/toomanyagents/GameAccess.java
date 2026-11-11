package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.serialization.JsonOps;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.entity.PartEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.Rabbit;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import toomanyagents.screens.ScreenTools;
import toomanyagents.stations.StationIndex;

/** All live world access runs on the integrated server thread. */
final class GameAccess implements World {
    private static final Logger LOG = LogUtils.getLogger();
    private static final long QUEUE_SECONDS = 5;
    enum Operation { SCRIPT,
        SCREEN_LIST, SCREEN_OPEN, SCREEN_CDP, SCREEN_SCREENSHOT, SCREEN_CLOSE }
    // What an agent's body perceives by default.
    private static final double LOOK_DISTANCE = 16;
    private static final int ENTITY_LIMIT = 128;
    record Body(String entityUuid, String world, String dimension) {}
    /** Where a body first stood, kept as its respawn point. */
    record SpawnPoint(String dimension, double x, double y, double z, float yaw) {
        static SpawnPoint of(Mob mob) {
            return new SpawnPoint(mob.level().dimension().location().toString(), mob.getX(), mob.getY(), mob.getZ(), mob.getYRot());
        }
    }
    /**
     * An agent's project, activity, Minecraft access and body settings, published by AgentService, whose records own
     * them. finishedAt is when BB was last read showing its turn finished, or 0 while that isn't known.
     * Readers must not modify behaviors.
     */
    record AgentState(String projectId, String activity, boolean minecraftAccess, long finishedAt, Body body,
                      String threadId, boolean active, BodySettings.Mode mode, String behavior, String follows, JsonObject behaviors) {}
    private record PublishedWorld(String path, String session) {}

    private final Supplier<MinecraftServer> server;
    private final Supplier<String> worldSession;
    private final BooleanSupplier paused;
    private volatile PublishedWorld publishedWorld;
    private volatile JsonObject worldInfo = new JsonObject();
    private static final String OWNER = "too_many_agents_owner";
    /** The most bodies one player's agents may have in a world at once; stored bodies of archived agents don't count. */
    static final int MAX_BODIES = 64;
    /** How far from a guest a body of theirs may be put when it isn't where their summoning rod's cast landed; as far as the spawn ghost shows. */
    private static final int SPAWN_REACH = 16;
    /** Gives one of an owner's agents what another player said to it: by agent id, from whom, their name, and what they said. */
    interface Told { void accept(String agentId, UUID from, String name, String text); }
    /** A player's agent service, as the world reaches it: their records and agent states, and where to report their bodies. */
    static final class Owner {
        final Supplier<BodyRecords> records;
        final Supplier<Map<String, AgentState>> states;
        final BiConsumer<String, Body> observed;
        final BiConsumer<Body, Boolean> lost;
        /** Loaded bodies of this owner without records, and the world session in which the owner chose to remove them. */
        volatile int unowned;
        String removeUnownedSession;
        /** Agents whose bodies were just made here for a guest, until the guest's records have them: the answer is still on its way. */
        final Set<String> making = ConcurrentHashMap.newKeySet();
        /** Who its agents hear besides it, by player, "talk" or "direct", as its owner set them. */
        volatile Map<UUID, String> listens = Map.of();
        /** Gives one of this owner's agents a message another player addressed to it. Server thread. */
        volatile Told told = (agentId, from, name, text) -> {};
        /** Gives the hosting player what happened to their things while they were away, as StationIndex.takeNews words it. */
        volatile java.util.function.Consumer<JsonArray> news = rows -> {};
        /** Lost bodies this owner was told of while connected here; each is told again on the owner's next connection. */
        final Set<UUID> toldLost = ConcurrentHashMap.newKeySet();

        Owner(Supplier<BodyRecords> records, Supplier<Map<String, AgentState>> states, BiConsumer<String, Body> observed, BiConsumer<Body, Boolean> lost) {
            this.records = records;
            this.states = states;
            this.observed = observed;
            this.lost = lost;
        }

        /** Listening levels as an owner publishes them, by player id: only "talk" and "direct" are kept. */
        static Map<UUID, String> levels(JsonObject published) {
            var levels = new HashMap<UUID, String>();
            for (var entry : published.entrySet()) {
                String level = entry.getValue().getAsString();
                if (level.equals("talk") || level.equals("direct")) levels.put(UUID.fromString(entry.getKey()), level);
            }
            return Map.copyOf(levels);
        }
    }
    private volatile Owner host;
    // Server thread: the world session in which the host was told their news.
    private String hostToldNews;
    private final Map<UUID, Owner> guests = new ConcurrentHashMap<>();
    /** The player a World call acts for, while a call made through as() runs on its calling thread. */
    private final ThreadLocal<UUID> acting = new ThreadLocal<>();
    private final Map<Body, AgentActions> actions = new HashMap<>();
    /** The same controllers by mob, for events that name only the mob. Kept with actions: removed only through drop. */
    private final Map<Mob, AgentActions> byMob = new java.util.IdentityHashMap<>();
    /**
     * Mobs that joined a level carrying an agent's tags and aren't removed yet: every body is one, so the tick needn't walk
     * every entity. Server thread.
     */
    private final Set<Mob> tagged = new java.util.LinkedHashSet<>();
    // Server thread: the body being ticked and its state, worked out once for its whole tick.
    private Mob ticking;
    private AgentState tickingState;
    /** Agent id -> when its latest physical work began, for this world session. */
    private final Map<String, Long> behaviorHolds = new HashMap<>();
    // Each connected owner's own agents, so a body only ever runs on its owner's state.
    private Map<Owner, Map<String, AgentState>> ownerStates = Map.of();
    /** Projects stations may name, with their colors, by player: each connected owner's, as their AgentService sends them. */
    private final Map<UUID, StationIndex.Catalog> catalogs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Body, JsonObject> bodySnapshots = new ConcurrentHashMap<>();
    // Where each active body is, by entity UUID, for finding it from the HUD.
    private volatile Map<String, JsonObject> bodyPositions = Map.of();
    private String actionSession;
    private ScriptScoreboard scriptScoreboard;
    private Set<UUID> failedBodyCleanup;
    private String cleanupSession;
    private final Object queueLock = new Object();
    private final Set<ToolScope> toolScopes = new HashSet<>();
    private final ArrayDeque<PendingCall> toolQueue = new ArrayDeque<>();
    private record ActionStop(Body body, String session, String scriptId) {}
    private final Set<ActionStop> actionStops = ConcurrentHashMap.newKeySet();
    // The game clock runs only while the game does. Every bound on agent work uses it,
    // so pausing never expires a queued call, a script or its lease.
    private static final Object clock = new Object();
    private static long activeNanos, clockNanos = System.nanoTime();
    private static boolean clockPaused = true;
    private volatile CompletableFuture<Void> resumed = new CompletableFuture<>();

    /** One registered agent turn. Closing it revokes every call that has not started. */
    final class ToolScope implements World.Scope {
        private final String session;
        private final MinecraftServer current;
        // The player whose turn it is, for their share of the world's queue.
        private final UUID player;
        private String closed;
        private int pending;
        private final Set<CompletableFuture<JsonObject>> waits = new HashSet<>();

        private ToolScope(String session, MinecraftServer current, UUID player) {
            this.session = session;
            this.current = current;
            this.player = player;
        }

        public int pendingCount() { synchronized (queueLock) { return pending; } }

        public void close(String reason) {
            var rejected = new ArrayList<PendingCall>();
            var waiting = new ArrayList<CompletableFuture<JsonObject>>();
            synchronized (queueLock) {
                if (closed != null) return;
                closed = reason == null ? "turn_closed" : reason;
                toolScopes.remove(this);
                waiting.addAll(waits);
                waits.clear();
                toolQueue.removeIf(call -> {
                    if (call.scope != this) return false;
                    pending--;
                    rejected.add(call);
                    return true;
                });
            }
            // Completion can call AgentService; never run those callbacks with queueLock held.
            for (var call : rejected) call.result.completeExceptionally(error(closed));
            for (var wait : waiting) wait.completeExceptionally(error(closed));
        }
    }

    private final class PendingCall {
        final ToolScope scope;
        final Body body;
        final Operation operation;
        final JsonObject args;
        long deadline;
        CompletableFuture<Void> terrain;
        final long expiresAt;
        final ScriptStream stream;
        final CompletableFuture<JsonObject> result = new CompletableFuture<>();

        PendingCall(ToolScope scope, Body body, Operation operation, JsonObject args, long expiresAt, ScriptStream stream) {
            this.scope = scope;
            this.body = body;
            this.operation = operation;
            this.args = args;
            this.stream = stream;
            deadline = activeNanos() + TimeUnit.SECONDS.toNanos(QUEUE_SECONDS);
            this.expiresAt = expiresAt;
        }
    }

    public boolean isPaused() { return paused.getAsBoolean(); }

    /** Nanoseconds the game has run unpaused. */
    static long activeNanos() {
        synchronized (clock) {
            long now = System.nanoTime();
            if (!clockPaused) activeNanos += now - clockNanos;
            clockNanos = now;
            return activeNanos;
        }
    }

    /** BB's wall-clock expiresAt as a game-clock deadline: the time left now is game time. */
    static long gameDeadline(long expiresAtMillis) {
        if (expiresAtMillis == Long.MAX_VALUE) return Long.MAX_VALUE;
        return activeNanos() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, expiresAtMillis - System.currentTimeMillis()));
    }

    static boolean expired(long gameDeadline) { return activeNanos() >= gameDeadline; }

    private static ToolScope own(World.Scope scope) {
        if (scope == null || scope instanceof ToolScope) return (ToolScope) scope;
        throw new IllegalArgumentException("Not a scope of this game.");
    }

    public ToolScope newToolScope(String expectedSession) {
        synchronized (queueLock) {
            var scope = new ToolScope(expectedSession, server.get(), actor());
            if (scope.current == null || expectedSession == null || !expectedSession.equals(worldSession.get())) {
                scope.closed = "world_session_changed";
            } else toolScopes.add(scope);
            return scope;
        }
    }

    public CompletableFuture<JsonObject> callInTurn(World.Scope scope, Body body, Operation operation, JsonObject args) {
        return callInTurn(scope,body,operation,args,Long.MAX_VALUE);
    }

    public CompletableFuture<JsonObject> callInTurn(World.Scope scope, Body body, Operation operation, JsonObject args, long expiresAt) {
        return callInTurn(scope, body, operation, args, expiresAt, null);
    }

    public CompletableFuture<JsonObject> callInTurn(World.Scope turn, Body body, Operation operation, JsonObject args, long expiresAt, ScriptStream stream) {
        var scope = own(turn);
        var arguments = args == null ? new JsonObject() : args.deepCopy();
        // A script keeps its lease and can finish while the game is paused; neither moves anything.
        if (operation == Operation.SCRIPT && stream == null && arguments.has("operation")
            && Set.of("heartbeat", "end").contains(arguments.get("operation").getAsString())) {
            if (scope.closed != null) return CompletableFuture.failedFuture(error(scope.closed));
            return schedule(scope.session, expiresAt, true, current -> executeOperation(current, body, operation, arguments));
        }
        synchronized (queueLock) {
            updateQueueClock();
            if (scope.closed != null) return CompletableFuture.failedFuture(error(scope.closed));
            if (scope.current != server.get() || !Objects.equals(scope.session, worldSession.get())) {
                return CompletableFuture.failedFuture(error("world_session_changed"));
            }
            // Each player with a turn open gets an equal share of the world's queue, so one can't fill it for everyone.
            long players = toolScopes.stream().map(open -> open.player).distinct().count();
            long mine = toolQueue.stream().filter(queued -> Objects.equals(queued.scope.player, scope.player)).count();
            if (scope.pending >= 16 || toolQueue.size() >= 256 || mine >= 256 / Math.max(1, players)) {
                return CompletableFuture.failedFuture(error("world_tool_queue_full"));
            }
            var call = new PendingCall(scope, body, operation, arguments, expiresAt, stream);
            toolQueue.addLast(call);
            scope.pending++;
            return call.result;
        }
    }

    /** Only serialized session/pause metadata is read here; the client never touches world objects. */
    void clientTick() {
        var rejected = new ArrayList<PendingCall>();
        var reasons = new ArrayList<String>();
        var waiting = new ArrayList<CompletableFuture<JsonObject>>();
        synchronized (queueLock) {
            updateQueueClock();
            for (var scope : toolScopes) {
                if (scope.current != server.get() || !Objects.equals(scope.session, worldSession.get())) {
                    scope.closed = "world_session_changed";
                    waiting.addAll(scope.waits);
                    scope.waits.clear();
                }
            }
            toolScopes.removeIf(scope -> scope.closed != null);
            toolQueue.removeIf(call -> {
                String reason = call.scope.closed;
                if (reason == null && call.result.isCancelled()) reason = "tool_call_cancelled";
                if (reason == null && (expired(call.deadline) || expired(call.expiresAt))) reason = "expired_before_execution";
                if (reason == null) return false;
                call.scope.pending--;
                rejected.add(call);
                reasons.add(reason);
                return true;
            });
        }
        for (int i = 0; i < rejected.size(); i++) rejected.get(i).result.completeExceptionally(error(reasons.get(i)));
        for (var wait : waiting) wait.completeExceptionally(error("world_session_changed"));
    }

    private void updateQueueClock() {
        boolean nowPaused = isPaused();
        synchronized (clock) {
            activeNanos();
            clockPaused = nowPaused;
        }
        if (nowPaused && resumed.isDone()) resumed = new CompletableFuture<>();
        else if (!nowPaused) resumed.complete(null);
    }

    private void drainTools(MinecraftServer current) {
        clientTick();
        int queued;
        synchronized (queueLock) { queued = toolQueue.size(); }
        for (int i = 0; i < queued; i++) {
            PendingCall call;
            String rejection = null;
            synchronized (queueLock) {
                updateQueueClock();
                if (isPaused() || server.get() != current) return;
                call = toolQueue.pollFirst();
                if (call == null) return;
                call.scope.pending--;
                // This is the start/close linearization point; started calls are never replayed.
                if (call.scope.closed != null) rejection = call.scope.closed;
                else if (call.scope.current != current || !Objects.equals(call.scope.session, worldSession.get())) rejection = "world_session_changed";
                else if (expired(call.deadline) || expired(call.expiresAt)) rejection = "expired_before_execution";
            }
            if (call.result.isCancelled()) continue;
            if (rejection != null) { call.result.completeExceptionally(error(rejection)); continue; }
            try {
                if (call.terrain == null) {
                    call.terrain = prepareOperation(current, call.body, call.operation, call.args, () -> {
                        synchronized (queueLock) {
                            return !call.result.isDone() && call.scope.closed == null && server.get() == current
                                && Objects.equals(call.scope.session, worldSession.get()) && !expired(call.expiresAt);
                        }
                    });
                    synchronized (queueLock) { call.deadline = activeNanos() + TimeUnit.SECONDS.toNanos(25); }
                }
                if (!call.terrain.isDone()) {
                    synchronized (queueLock) { toolQueue.addLast(call); call.scope.pending++; }
                    continue;
                }
                call.terrain.join();
                synchronized (queueLock) { if (call.scope.closed != null) throw error(call.scope.closed); }
                if (call.operation == Operation.SCRIPT && "camera".equals(JsonState.text(call.args, "operation"))) {
                    var mob = body(current, call.body);
                    var controller = actions(call.body, mob);
                    controller.requireScript(string(call.args, "scriptId", 80));
                    var view = CameraCapture.View.of(call.args, controller.cameraPlan(call.args));
                    // Like a player standing there: a camera near the body, of what is around it, unless its owner may see anywhere.
                    boolean near = !controller.seesAll();
                    if (near && view.plan() == null) { controller.requireNear(view.from(), view.at()); controller.requireSeen(view.from()); }
                    CameraCapture.capture((ServerLevel) mob.level(), mob.getUUID(), view, near).whenComplete((result, failure) -> {
                        if (failure != null) call.result.completeExceptionally(failure);
                        else call.result.complete(result);
                    });
                } else if (call.operation == Operation.SCRIPT && "schematic".equals(JsonState.text(call.args, "operation")) && call.args.has("base64")) {
                    readSchematic(current, call).whenComplete((result, failure) -> {
                        if (failure != null) call.result.completeExceptionally(failure);
                        else call.result.complete(result);
                    });
                } else if (call.stream != null || scriptWait(call.operation, call.args)) {
                    synchronized (queueLock) {
                        if (call.scope.closed != null) throw error(call.scope.closed);
                        call.scope.waits.add(call.result);
                    }
                    call.result.whenComplete((result, failure) -> {
                        synchronized (queueLock) { call.scope.waits.remove(call.result); }
                    });
                    // Register on the owning thread; the result itself contains only JSON.
                    var waiting = call.stream == null ? awaitScript(current, call.body, call.args)
                        : streamScript(current, call.body, call.args, call.stream);
                    waiting.whenComplete((result, failure) -> {
                        if (failure != null) call.result.completeExceptionally(failure);
                        else call.result.complete(result);
                    });
                } else call.result.complete(executeOperation(current, call.body, call.operation, call.args));
            } catch (Exception | LinkageError failure) { call.result.completeExceptionally(failure); }
        }
    }

    /**
     * A screen tool call: resolved and leased on the server, carried out on the client, and settled off both threads.
     * Closing the scope fails the wait; work already handed to a page can't be recalled, and its lease still ends.
     */
    public CompletableFuture<JsonObject> screen(World.Scope turn, ScreenTools.Caller caller, String tool, JsonObject args, long expiresAt) {
        var scope = own(turn);
        var arguments = args == null ? new JsonObject() : args.deepCopy();
        var actor = actor();
        var resolved = schedule(scope.session, expiresAt, true, current -> {
            synchronized (queueLock) { if (scope.closed != null) throw error(scope.closed); }
            BooleanSupplier live = () -> {
                synchronized (queueLock) { return scope.closed == null && server.get() == current && Objects.equals(scope.session, worldSession.get()); }
            };
            return ScreenTools.begin(current, actor, caller, tool, arguments, live);
        });
        // Bounded overall, even if a game thread stalls before a step starts. Once the result is in, the scope closes,
        // so no step still queued can run, and the call's waits and lease end.
        var result = resolved.thenCompose(ScreenTools.Call::run).orTimeout(ScreenTools.CALL_SECONDS, TimeUnit.SECONDS);
        var closed = result.whenComplete((done, failure) -> scope.close("tool_finished"));
        resolved.thenAccept(call -> result.whenComplete((done, failure) -> {
            scope.close("tool_finished");
            call.finish();
        }));
        synchronized (queueLock) {
            if (scope.closed != null) result.completeExceptionally(error(scope.closed));
            else scope.waits.add(result);
        }
        result.whenComplete((done, failure) -> { synchronized (queueLock) { scope.waits.remove(result); } });
        // Settled only after the scope is closed, so nothing of the call runs after its answer.
        return ScreenTools.settle(closed);
    }

    /** Ends a thread's screen leases early, or, when thread is null, those of every thread that isn't another owner's. */
    public void releaseScreenLeases(String thread, String expectedSession) {
        var current = server.get();
        var actor = actor();
        if (current == null || expectedSession == null || !expectedSession.equals(worldSession.get())) return;
        current.execute(() -> {
            if (server.get() != current || !current.isRunning()) return;
            if (thread != null) ScreenTools.release(current, thread::equals);
            else {
                var others = othersThreads(actor);
                ScreenTools.release(current, held -> !others.contains(held));
            }
        });
    }

    /** Stop is accepted even while paused, and applied before the next action controller tick. */
    public void requestActionStop(Body body, String expectedSession) {
        requestActionStop(body, expectedSession, null);
    }

    public void requestActionStop(Body body, String expectedSession, String scriptId) {
        if (body != null && expectedSession != null && expectedSession.equals(worldSession.get())) {
            actionStops.add(new ActionStop(body, expectedSession, scriptId));
        }
    }

    private void drainActionStops() {
        for (var stop : actionStops) {
            if (!actionStops.remove(stop) || !stop.session.equals(worldSession.get())) continue;
            var controller = actions.get(stop.body);
            if (controller != null && (stop.scriptId == null || controller.controlsScript(stop.scriptId))) controller.releaseScript();
        }
    }

    public JsonObject cached(Body body) { var value = bodySnapshots.get(body); return value == null ? new JsonObject() : value.deepCopy(); }

    /** A body's dimension and position, its top when loaded; an unloaded body has only its last chunk's x and z. */
    public JsonObject position(Body body) { var value = bodyPositions.get(body.entityUuid()); return value == null ? null : value.deepCopy(); }

    private static JsonObject position(AgentLocations.Location location, Entity entity) {
        var result = new JsonObject();
        result.addProperty("dimension", location.dimension());
        var center = location.center();
        result.addProperty("x", entity == null ? center.getX() + 0.5 : entity.getX());
        if (entity != null) result.addProperty("y", entity.getY() + entity.getBbHeight());
        result.addProperty("z", entity == null ? center.getZ() + 0.5 : entity.getZ());
        return result;
    }

    public JsonObject settings(Body body) {
        var state = cached(body);
        state.remove("action");
        return state;
    }

    /** World identity published by the server thread, safe for UI and HTTP readers, as the acting player may see it. */
    public JsonObject worldInfo() { return view(worldInfo.deepCopy(), actor()); }

    /** The world info as published, only to compare: it is replaced, never changed, whenever anything in it changes. */
    JsonObject worldVersion() { return worldInfo; }

    /** The world info as one player gets it, with their unowned bodies. */
    private JsonObject view(JsonObject info, UUID actor) {
        var owner = owner(actor);
        info.addProperty("unownedBodies", owner == null ? 0 : owner.unowned);
        // Others' stations show only what every player sees; their settings, instructions and projects are their owners'.
        for (var row : JsonState.array(info, "stations")) {
            String placer = JsonState.text(row.getAsJsonObject(), "owner");
            if (!toomanyagents.stations.Stations.owns(server.get(), actor, placer.isBlank() ? null : UUID.fromString(placer)))
                toomanyagents.stations.Station.hide(row.getAsJsonObject());
        }
        // Where the world is saved is the host's computer's business.
        if (guest(actor)) { info.remove("directory"); info.remove("previousDirectory"); }
        return info;
    }

    /** Read just the occupant from the published snapshot, without copying the world for each agent. */
    public String stationId(String agentId) { return stationId(worldInfo, agentId); }

    static String stationId(JsonObject world, String agentId) {
        for (var row : JsonState.array(world, "stations")) {
            var station = row.getAsJsonObject();
            if (agentId.equals(JsonState.text(station, "agentId"))) return JsonState.text(station, "id");
        }
        return "";
    }

    /** Read after a completed world edit, without waiting for the next tick's published snapshot. */
    public CompletableFuture<JsonObject> worldMetadata(String expectedSession, long expiresAt) {
        var actor = actor();
        return schedule(expectedSession, expiresAt, true, current -> {
            worldInfo = worldSnapshot(current);
            return view(worldInfo.deepCopy(), actor);
        });
    }

    /**
     * What the world info is made of. The station index, and the screen links and wards, are published anew whenever they
     * change, and the names of owners change only as players come and go, so it is built again only when one of these differs.
     */
    private record WorldSources(MinecraftServer server, JsonObject state, long stations, List<ScreenTools.Link> links,
                                List<toomanyagents.wards.Wards.Ward> wards, Set<UUID> online, String defaultMode, String host, JsonObject settings) {
        /** Server thread. */
        static WorldSources of(MinecraftServer current) {
            StationIndex.get(current);
            var rules = current.getGameRules();
            return new WorldSources(current, WorldState.get(current).snapshot(), StationIndex.version(), ScreenTools.links(current),
                toomanyagents.wards.Wards.all(current), current.getPlayerList().getPlayers().stream().map(Entity::getUUID).collect(java.util.stream.Collectors.toSet()),
                BodySettings.forWorld(current).id, toomanyagents.stations.Stations.hostName(current),
                // What the host or operators decide for every player's agents here, for guests to see.
                JsonState.object("undoAgentEdits", AgentEdits.keeping(current), "agentWorkingDistance", workingRadius(current),
                    "keepInventory", rules.getBoolean(AgentRules.KEEP_INVENTORY), "respawnLikePlayers", rules.getBoolean(AgentRules.RESPAWN_LIKE_PLAYERS),
                    "hostilesHunt", rules.getBoolean(AgentRules.HOSTILES_HUNT)));
        }
    }
    // Server thread: what the tick last built worldInfo from.
    private WorldSources worldSources;

    /** Server thread: world.json's record, with the current stations and their linked screens, the wards and new players' mode for readers. */
    private static JsonObject worldSnapshot(MinecraftServer current) { return worldSnapshot(WorldSources.of(current)); }

    private static JsonObject worldSnapshot(WorldSources sources) {
        var current = sources.server();
        var snapshot = sources.state().deepCopy();
        var index = StationIndex.snapshot(current);
        var stations = index == null ? new JsonArray() : index.getAsJsonArray("stations");
        // For a refusal or a card that names its owner, online or not.
        for (var row : stations) {
            String owner = JsonState.text(row.getAsJsonObject(), "owner");
            row.getAsJsonObject().addProperty("ownerName", toomanyagents.stations.Stations.ownerName(current, owner.isBlank() ? null : UUID.fromString(owner)));
        }
        snapshot.add("stations", stations);
        var links = new JsonArray();
        // No pages: each is its owner's alone, and only their client knows it.
        for (var link : sources.links()) {
            var row = new JsonObject();
            row.addProperty("screenId", link.screenId());
            row.addProperty("screenName", link.screenName());
            row.addProperty("stationId", link.stationId());
            row.addProperty("owner", link.owner() == null ? "" : link.owner().toString());
            links.add(row);
        }
        snapshot.add("screenLinks", links);
        var wards = new JsonArray();
        for (var ward : sources.wards()) {
            var row = ward.json();
            // For a refusal that names its owner, online or not.
            row.addProperty("ownerName", toomanyagents.stations.Stations.ownerName(current, ward.owner()));
            wards.add(row);
        }
        snapshot.add("wards", wards);
        snapshot.addProperty("defaultMode", sources.defaultMode());
        // Blank on a dedicated server, which no player hosts.
        snapshot.addProperty("host", sources.host());
        snapshot.add("hostSettings", sources.settings().deepCopy());
        return snapshot;
    }

    /** BB's projects, as AgentService last synced them. Stations and project blocks may name any but a world project. */
    public void stationProjects(String instanceId, JsonArray rows) {
        var actor = actor();
        boolean guest = guest(actor);
        // A guest's BB that isn't connected yet says nothing: their stations keep the projects they last had. And it is bounded.
        if (guest && (instanceId.isBlank() || instanceId.length() > 200 || rows.size() > 1024)) return;
        var colors = new HashMap<String, String>();
        for (var value : rows) {
            var row = value.getAsJsonObject();
            String id = JsonState.text(row, "id");
            if (!JsonState.text(row, "kind").equals("world") && id.length() <= 200) colors.put(id, ProjectColor.of(row));
        }
        if (owner(actor) != null) catalogs.put(actor, new StationIndex.Catalog(instanceId, Map.copyOf(colors)));
    }

    private void stationCatalog(MinecraftServer server) {
        StationIndex.get(server).catalogs(server, Map.copyOf(catalogs));
    }

    /** Frees the agent's station, if any. Archiving, deleting and removing a body all end its occupancy. */
    public CompletableFuture<Void> releaseStation(String agentId, String expectedSession) {
        var actor = actor();
        return schedule(expectedSession, current -> { release(current, actor, agentId, false); return null; });
    }

    /** Close the archived occupant's built-in pages before its station loses that association. */
    public CompletableFuture<Void> releaseArchivedStation(String agentId, String expectedSession) {
        var actor = actor();
        return schedule(expectedSession, current -> {
            // An archived agent's turns can't be undone.
            if (madeFor(current, actor, agentId)) AgentEdits.forget(agentId);
            release(current, actor, agentId, true);
            return null;
        });
    }

    /** Server thread: frees the station the agent occupies, when it is the asking player's own; asking again changes nothing. */
    private static void release(MinecraftServer current, UUID player, String agentId, boolean archived) {
        var stations = StationIndex.get(current);
        var station = stations.occupiedBy(agentId);
        if (station == null || !toomanyagents.stations.Stations.owns(current, player, stations.owner(station.station().id()))) return;
        if (archived) ScreenTools.closeStationBuiltins(current, station.station().id());
        stations.release(current, agentId);
    }

    /** Server thread: whether this world made a body for this player's agent. */
    private boolean madeFor(MinecraftServer current, UUID player, String agentId) {
        return AgentLocations.get(current).entries.values().stream().anyMatch(location -> location.agent().equals(agentId) && location.ownedBy(current, player));
    }

    /** How a body's owner is recorded on it and in AgentLocations: a player id, or blank for the world's owner (Stations.owner). */
    private String ownerKey(UUID player) {
        var recorded = toomanyagents.stations.Stations.recorded(server.get(), player);
        return recorded == null ? "" : recorded.toString();
    }

    public int undoable(String agentId) { return AgentEdits.undoable(agentId); }

    /** Puts back the blocks the agent changed in its latest turn. */
    public CompletableFuture<JsonObject> undo(String agentId, String expectedSession) {
        return schedule(expectedSession, current -> AgentEdits.undo(current, agentId));
    }

    /** A BB project was removed: its stations and project blocks become blank. */
    public CompletableFuture<Void> projectRemoved(String projectId, String expectedSession) {
        var actor = actor();
        return schedule(expectedSession, current -> { StationIndex.get(current).projectRemoved(current, actor, projectId); return null; });
    }
    /** Player block screens: owning-thread edits and native inventory menus, bounded to this world session. */
    public CompletableFuture<JsonObject> blockUi(JsonObject request, String session) {
        var actor = actor();
        return schedule(session, activeNanos() + TimeUnit.SECONDS.toNanos(5), current -> {
            var viewer=player(current, actor);
            var xyz=request.getAsJsonArray("pos");
            var pos=new net.minecraft.core.BlockPos(xyz.get(0).getAsInt(),xyz.get(1).getAsInt(),xyz.get(2).getAsInt());
            var level=viewer.serverLevel();
            if (!level.dimension().location().toString().equals(JsonState.text(request,"dimension"))
                || !level.isLoaded(pos) || viewer.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(pos))>64)
                throw error("Move within eight blocks of the block.");
            String refusal = toomanyagents.stations.Stations.refusal(level, pos, viewer.getUUID());
            if (refusal != null) throw error(refusal);
            if (level.getBlockState(pos).getBlock() instanceof toomanyagents.wards.WardBlock) {
                if (!JsonState.text(request,"operation").equals("save")) throw error("Unknown block UI operation.");
                var ward=toomanyagents.wards.Wards.get(current).configure(level,pos,request.getAsJsonObject("fields"));
                worldInfo=worldSnapshot(current);
                return ward.json();
            }
            var block=level.getBlockEntity(pos);
            var station=block instanceof toomanyagents.stations.StationBlockEntity b ? b : null;
            var project=block instanceof toomanyagents.stations.ProjectBlockEntity b ? b : null;
            if (station==null && project==null) throw error("That block no longer exists.");
            if (station!=null && !station.station().id().equals(JsonState.text(request,"id"))) throw error("That station was replaced.");
            String operation=JsonState.text(request,"operation");
            if (operation.equals("save")) {
                // A just-created project can reach this action before the next server tick publishes its allowlist.
                stationCatalog(current);
                var fields=request.getAsJsonObject("fields");
                if (station!=null) station.configure(viewer.getUUID(), fields);
                else project.setProject(viewer.getUUID(), JsonState.text(fields,"projectId"));
            } else if (operation.equals("items")) {
                java.util.function.BooleanSupplier valid=()->session.equals(worldSession.get()) && viewer.isAlive()
                    && viewer.level()==level && level.getBlockEntity(pos)==block
                    && viewer.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(pos))<=64;
                viewer.openMenu(new net.minecraft.world.MenuProvider() {
                    @Override public net.minecraft.network.chat.Component getDisplayName() {
                        return net.minecraft.network.chat.Component.literal(station==null?"Project":station.station().name().isBlank()?"Station":station.station().name());
                    }
                    @Override public net.minecraft.world.inventory.AbstractContainerMenu createMenu(int id,
                            net.minecraft.world.entity.player.Inventory inventory, net.minecraft.world.entity.player.Player player) {
                        return new toomanyagents.stations.StationItemMenu(station!=null?toomanyagents.stations.Stations.ITEM_MENU.get():toomanyagents.stations.Stations.PROJECT_MENU.get(),id,inventory,valid,stack -> station!=null
                            ? toomanyagents.stations.StationItemMenu.copy(stack,station.station(),viewer.getUUID())
                            : project.projectRef().isBlank()?net.minecraft.world.item.ItemStack.EMPTY
                            : toomanyagents.stations.StationItemMenu.project(stack,project,viewer.getUUID()));
                    }
                    @Override public boolean shouldTriggerClientSideContainerClosingOnOpen() { return false; }
                });
            } else throw error("Unknown block UI operation.");
            worldInfo=worldSnapshot(current);
            if (station!=null) return station.station().json();
            return project.json();
        });
    }

    /** Configures a station by id or name, anywhere in the world, as the station screen saves it. */
    public CompletableFuture<JsonObject> configureStation(String idOrName, JsonObject fields, String expectedSession, long expiresAt) {
        var actor = actor();
        return schedule(expectedSession, expiresAt, true, current -> {
            var entry = StationIndex.get(current).find(idOrName, actor);
            if (entry == null) throw error("Unknown station: " + idOrName + ". Run bb tma stations for the list.");
            String refused = toomanyagents.stations.Stations.refusal(current, actor, StationIndex.get(current).owner(entry.station().id()), "station", entry.station().name());
            if (refused != null) throw error(refused);
            var level = StationIndex.level(current, entry);
            if (level == null) throw error("That station's dimension no longer exists.");
            String id = entry.station().id();
            if (level.isLoaded(entry.pos())) return CompletableFuture.completedFuture(id);
            // Load the station's block so its own record changes, as when the player saves it. Loading needs ticks.
            if (paused.getAsBoolean()) throw error("That station is in an unloaded area, which can't load while the game is paused. Unpause it and try again.");
            return RemoteChunks.get(current).prepare(level, entry.pos(), 0, ownerKey(actor), () -> server.get() == current
                && expectedSession.equals(worldSession.get()) && !expired(expiresAt)).thenApply(loaded -> id);
        }).thenCompose(ready -> ready).thenCompose(id -> schedule(expectedSession, expiresAt, true, current -> {
            var entry = StationIndex.get(current).find(id);
            var level = entry == null ? null : StationIndex.level(current, entry);
            if (level == null || !(level.getBlockEntity(entry.pos()) instanceof toomanyagents.stations.StationBlockEntity block)
                || !block.station().id().equals(id)) throw error("That station no longer exists.");
            String refusal = toomanyagents.stations.Stations.refusal(level, entry.pos(), actor);
            if (refusal != null) throw error(refusal);
            stationCatalog(current);
            block.configure(actor, fields);
            worldInfo = worldSnapshot(current);
            return new StationIndex.Entry(block.station(), level.dimension().location().toString(), block.getBlockPos()).json();
        }));
    }

    public CompletableFuture<JsonObject> worldCommand(JsonObject request, String expectedSession) {
        return worldCommand(request,expectedSession,null,Long.MAX_VALUE);
    }

    CompletableFuture<JsonObject> worldCommand(JsonObject request, String expectedSession, ToolScope scope, long expiresAt) {
        var actor = actor();
        return schedule(expectedSession, expiresAt, current -> {
            synchronized(queueLock) { if(scope!=null && scope.closed!=null) throw error(scope.closed); }
            var state = WorldState.get(current);
            JsonObject result;
            String operation = JsonState.text(request,"operation");
            try { result = switch (operation) {
                case "world-resolve" -> {
                    // A moved world is asked about only on the computer that hosts it from its client.
                    if (!isHost(actor)) throw new IllegalStateException("host_only");
                    yield state.resolve(JsonState.text(request,"choice"));
                }
                case "world-remove-unowned" -> {
                    var owner = owner(actor);
                    if (owner != null) owner.removeUnownedSession = worldSession.get();
                    yield new JsonObject();
                }
                default -> throw new IllegalArgumentException("Unknown world operation.");
            };
            } catch (java.io.IOException failure) { throw new IllegalStateException("Could not save world data.",failure); }
            worldInfo = worldSnapshot(current);
            publishedWorld = new PublishedWorld(state.activeId(),worldSession.get());
            return result;
        });
    }

    public String currentWorldId() {
        var current = publishedWorld;
        if (JsonState.flag(worldInfo,"newerFormat")) throw new IllegalStateException(TooManyAgents.NEWER_FORMAT);
        if (worldInfo.has("needsDecision") && worldInfo.get("needsDecision").getAsBoolean()) throw new IllegalStateException(guest(actor())
            ? hostName(worldInfo) + " has to choose how to open this world first. Your agents wait until then."
            : "This world was moved or copied. Choose how to open it in Projects.");
        return current != null && Objects.equals(current.session(),worldSession.get()) ? current.path() : null;
    }

    /** The host's name from the world info, or "This server's operator" when no player hosts it. */
    private static String hostName(JsonObject info) {
        String name = JsonState.text(info, "host");
        return name.isBlank() ? "This server's operator" : name;
    }

    private boolean worldMatches(String saved, String current) {
        return Objects.equals(saved,current);
    }

    public boolean belongsToCurrentWorld(Body body) {
        var current = publishedWorld;
        return body != null && current != null && current.session() != null && server.get() != null
            && Objects.equals(current.session(), worldSession.get()) && worldMatches(body.world(),current.path());
    }

    /** Inspect existing hands only: opening a view never creates or changes an action controller. */
    public CompletableFuture<Void> openInventory(Body ref, String expectedSession, String agentId, String name) {
        var actor = actor();
        return schedule(expectedSession, current -> {
            var viewer = player(current, actor);
            requireInReach(current, ref, viewer, name);
            var mob = body(current, ref);
            var controller = actions.get(ref);
            if (controller == null || controller.mob != mob) throw error(name + " is still loading. Try again in a moment.");
            java.util.function.BooleanSupplier valid = () -> expectedSession.equals(worldSession.get())
                && actions.get(ref) == controller && mob.isAlive() && !mob.isRemoved()
                && !mob.getPersistentData().getBoolean("too_many_agents_removing")
                && viewer.isAlive() && viewer.level() == mob.level() && viewer.distanceToSqr(mob) <= 64;
            if (!valid.getAsBoolean()) throw error("Move within eight blocks of the agent to exchange items.");
            viewer.openMenu(new net.minecraft.world.MenuProvider() {
                    @Override public net.minecraft.network.chat.Component getDisplayName() { return mob.getName(); }
                    @Override public net.minecraft.world.inventory.AbstractContainerMenu createMenu(int id,
                            net.minecraft.world.entity.player.Inventory inventory, net.minecraft.world.entity.player.Player player) {
                        return new AgentInventoryMenu(id, inventory, controller.hands.getInventory(), mob.getId(), agentId, valid, controller.hands::save,
                            new net.minecraft.world.inventory.ContainerData() {
                                @Override public int get(int index) {
                                    if (!mortal(mob)) return 0;
                                    return switch (index) {
                                        case 0 -> net.minecraft.util.Mth.ceil(mob.getHealth());
                                        case 1 -> net.minecraft.util.Mth.ceil(mob.getMaxHealth());
                                        default -> controller.hands.getFoodData().getFoodLevel();
                                    };
                                }
                                @Override public void set(int index, int value) {}
                                @Override public int getCount() { return 3; }
                            });
                    }
                    // Native cleanup still runs; omit the intermediate close-screen packet.
                    @Override public boolean shouldTriggerClientSideContainerClosingOnOpen() { return false; }
                }, data -> { data.writeVarInt(mob.getId()); data.writeUtf(agentId); });
            return null;
        });
    }

    /** Check distance first: a far body may be loaded or not, and either way it is simply out of reach. */
    private static void requireInReach(MinecraftServer current, Body ref, ServerPlayer viewer, String name) {
        var id = UUID.fromString(ref.entityUuid());
        var entity = viewer.serverLevel().getEntity(id);
        var location = AgentLocations.get(current).entries.get(id);
        BlockPos at;
        if (entity != null) at = entity.blockPosition();
        else if (location != null && location.dimension().equals(viewer.level().dimension().location().toString())) at = location.center();
        else if (location != null) throw error(name + " is in another dimension.");
        else return;
        double distance = Math.sqrt(viewer.distanceToSqr(at.getX() + 0.5, viewer.getY(), at.getZ() + 0.5));
        if (distance > 8) throw error(name + " is about " + Math.round(distance) + " blocks away. Move within eight blocks to exchange items.");
    }

    public CompletableFuture<JsonObject> inventory(Body ref, String expectedSession) {
        return prepareBody(ref, expectedSession, null, Long.MAX_VALUE, 0).thenCompose(ready -> schedule(expectedSession, current -> {
            var mob = body(current, ref);
            // The area may have loaded this tick, before the world tick creates the body's controller.
            var hands = actions(ref, mob).hands;
            var inventory = hands.getInventory();
            var result = new JsonObject();
            result.addProperty("available", true);
            result.addProperty("session", expectedSession);
            result.addProperty("entityUuid", ref.entityUuid());
            result.addProperty("name", mob.getName().getString());
            result.addProperty("tick", current.getTickCount());
            result.addProperty("selected", inventory.selected);
            var slots = new JsonArray();
            for (int index = 0; index < inventory.items.size(); index++) {
                var entry = inventoryItem(current, inventory.getItem(index));
                entry.addProperty("slot", index);
                slots.add(entry);
            }
            result.add("slots", slots);
            var equipment = new JsonArray();
            for (var slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
                EquipmentSlot.FEET, EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND}) {
                var entry = inventoryItem(current, hands.getItemBySlot(slot));
                entry.addProperty("slot", slot.getName());
                // Equipment references these same inventory stacks, never additional holdings.
                entry.addProperty("inventorySlot", slot == EquipmentSlot.MAINHAND ? inventory.selected
                    : slot == EquipmentSlot.OFFHAND ? 40 : 36 + slot.getIndex());
                equipment.add(entry);
            }
            result.add("equipment", equipment);
            result.add("carried", inventoryItem(current, hands.containerMenu.getCarried()));
            return result;
        }));
    }

    private static JsonObject inventoryItem(MinecraftServer current, ItemStack stack) {
        var entry = new JsonObject();
        entry.addProperty("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        entry.addProperty("count", stack.getCount());
        entry.add("nativeItemStack", ItemStack.OPTIONAL_CODEC.encodeStart(
            current.registryAccess().createSerializationContext(JsonOps.INSTANCE), stack).getOrThrow());
        return entry;
    }

    private AgentActions actions(Body ref, Mob mob) {
        if (!Objects.equals(actionSession, worldSession.get())) {
            actions.values().forEach(a -> a.close("world_session_changed"));
            actions.clear(); byMob.clear(); bodySnapshots.clear(); bodyPositions = Map.of(); behaviorHolds.clear(); actionSession = worldSession.get();
        }
        var existing = actions.get(ref);
        if (existing != null && existing.mob != mob) { existing.close("body_reloaded"); drop(ref); }
        return actions.computeIfAbsent(ref, ignored -> {
            var controller = new AgentActions(mob, actionSession, behaviorHolds,
                () -> mob.getServer().getPlayerList().getPlayer(ownerId(mob)), () -> agentState(mob).mode(),
                request -> scriptChat(mob, request), request -> tabComplete(mob, request));
            controller.hands.mortal = () -> mortal(mob);
            byMob.put(mob, controller);
            return controller;
        });
    }

    /** Forgets a body's controller, which its caller closes. */
    private AgentActions drop(Body ref) {
        var controller = actions.remove(ref);
        if (controller != null) byMob.remove(controller.mob, controller);
        return controller;
    }

    public CompletableFuture<Body> updateSettings(Body initialRef, String expectedSession, JsonObject settings) {
        var values = settings.deepCopy();
        return prepareBody(initialRef, expectedSession, null, Long.MAX_VALUE, 0).thenCompose(ready -> schedule(expectedSession, current -> {
            Body ref = initialRef;
            var mob = body(current, ref);
            if (values.has("mode")) BodySettings.mode(values.get("mode").getAsString());
            String name = values.has("name") ? bodyName(string(values,"name",80)) : mob.getName().getString();
            AgentActions controller = actions(ref,mob);
            boolean physicalChange = List.of("name", "body", "mode").stream()
                .anyMatch(key -> values.has(key) && !Objects.equals(values.get(key), settings(initialRef).get(key)));
            if (controller.busy() && physicalChange) throw error("interrupt_action_before_changing_settings");
            String typeName = values.has("body") ? string(values,"body",200) : BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString();
            if (!typeName.equals(BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString())) {
                var typeId = ResourceLocation.tryParse(typeName);
                if (typeId == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(typeId)) throw error("unknown_entity_type");
                var type = BuiltInRegistries.ENTITY_TYPE.get(typeId);
                if (!type.canSummon() || !type.canSerialize() || !type.isEnabled(mob.level().enabledFeatures()) || !(type.create(mob.level()) instanceof Mob replacement)) throw error("invalid_body_type");
                replacement.moveTo(mob.getX(),mob.getY(),mob.getZ(),mob.getYRot(),mob.getXRot());
                if (!mob.level().noCollision(replacement, replacement.getBoundingBox().deflate(0.01))) {
                    // Existing body overlaps the same location; block collision is the relevant check.
                    if (mob.level().getBlockCollisions(replacement,replacement.getBoundingBox()).iterator().hasNext()) throw error("new_body_does_not_fit");
                }
                controller.close("body_changed");
                replacement.getPersistentData().merge(mob.getPersistentData().copy());
                // A new body is the same agent: it keeps its effects, then its wounds and absorption, which effects would refill.
                for (var effect : mob.getActiveEffects()) replacement.addEffect(new net.minecraft.world.effect.MobEffectInstance(effect));
                replacement.setHealth(Math.min(mob.getHealth(), replacement.getMaxHealth()));
                replacement.setAbsorptionAmount(mob.getAbsorptionAmount());
                if (!addBody((ServerLevel) mob.level(), replacement)) { drop(ref); throw error("replacement_spawn_rejected"); }
                restoreBody(replacement);
                mob.getPersistentData().putBoolean("too_many_agents_removing", true);
                mob.discard(); drop(ref); bodySnapshots.remove(ref);
                AgentLocations.get(current).remove(mob.getUUID());
                mob = replacement;
                ref = new Body(mob.getStringUUID(),world(current),mob.level().dimension().location().toString());
            }
            mob.setCustomName(Component.literal(name)); mob.setCustomNameVisible(true);
            actions(ref,mob).hands.syncBody();
            cacheBody(ref,mob);
            return ref;
        }));
    }

    private void cacheBody(Body ref, Mob mob) {
        var state = agentState(mob);
        var result = new JsonObject();
        result.addProperty("name",mob.getName().getString());
        result.addProperty("body",BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString());
        result.addProperty("mode",state.mode().id);
        // Shared, not copied: no one changes an agent state's behaviors, and cached() copies the whole on the way out.
        result.add("behaviors",state.behaviors());
        result.addProperty("behavior",state.behavior());
        var controller = actions(ref,mob);
        result.add("action",controller.status(""));
        if (mortal(mob)) result.add("vitals", JsonState.object("health", mob.getHealth(), "maxHealth", mob.getMaxHealth(),
            "food", controller.hands.getFoodData().getFoodLevel()));
        bodySnapshots.put(ref,result);
    }

    GameAccess(Supplier<MinecraftServer> server, Supplier<String> worldSession, BooleanSupplier paused) {
        this.server = server;
        this.worldSession = worldSession;
        this.paused = paused;
        // Last, so a join another listener cancels never counts.
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class, this::joined);
        // A reload sends every player the datapacks again, naming none.
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.OnDatapackSyncEvent event) -> {
            if (event.getPlayer() == null) scriptRegistries = null;
        });
    }

    /** A mob joining a level with an agent's tags may be a body; the tick checks that it is one. */
    private void joined(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof Mob mob
            && !mob.getPersistentData().getString("too_many_agents_agent").isBlank()) tagged.add(mob);
    }

    /**
     * Server thread: the mobs in a level carrying an agent's tags, in the order they joined, as the level lists them now:
     * one whose chunk is unloading is left out, and comes back if the chunk stays.
     */
    private List<Mob> tagged(ServerLevel level) {
        var result = new ArrayList<Mob>();
        for (var mobs = tagged.iterator(); mobs.hasNext(); ) {
            var mob = mobs.next();
            if (mob.isRemoved() || mob.getServer() != level.getServer()) mobs.remove();
            else if (mob.level() == level && level.getEntity(mob.getUUID()) == mob) result.add(mob);
        }
        return result;
    }

    /** The agent service of the player whose client hosts the world, which calls this directly (see Stations.host). */
    void host(Owner owner) { host = owner; }

    void guest(UUID player, Owner owner) { guests.put(player, owner); }

    /** Server thread: a guest left. Their scripts end with them, and so do the plans those held. */
    void guestLeft(UUID player) {
        guests.remove(player); catalogs.remove(player); landings.remove(player);
        for (var controller : actions.values()) if (player.equals(ownerId(controller.mob)) && controller.scripted()) controller.releaseScript();
    }

    /** This world as one player reaches it: each call acts as that player. */
    World as(UUID player) {
        return (World) java.lang.reflect.Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, (proxy, method, args) -> {
            var previous = acting.get();
            acting.set(player);
            try { return method.invoke(this, args); }
            catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
            finally { acting.set(previous); }
        });
    }

    private boolean guest(UUID player) { return player != null && guests.containsKey(player); }
    private Owner guestOwner(UUID player) { return player == null ? null : guests.get(player); }

    /** The player the current World call acts for: a guest's through as(), else the host's own. Read it before scheduling: it is only set on the calling thread. */
    private UUID actor() {
        var player = acting.get();
        return player != null ? player : toomanyagents.stations.Stations.host(server.get());
    }

    private boolean isHost(UUID player) { return toomanyagents.stations.Stations.isHost(server.get(), player); }

    /** The player a body belongs to. An untagged body is the world's owner's, or no one's (null). */
    UUID ownerId(Entity entity) { return AgentHands.owner(entity); }

    /** Server thread. Removes a guest's loaded bodies for an agent its records don't know: a spawn whose answer never reached it. */
    void discardSpawn(MinecraftServer current, UUID player, String agentId) {
        var owner = guestOwner(player);
        var known = owner == null ? null : owner.records.get();
        if (known == null) throw error("That player's records haven't arrived yet.");
        owner.making.remove(agentId);
        if (agentId == null || agentId.isBlank() || known.known().contains(agentId)) return;
        for (var level : current.getAllLevels()) {
            var bodies = new ArrayList<Mob>();
            for (var mob : tagged(level))
                if (AgentRules.isAgent(mob) && mob.getPersistentData().getString("too_many_agents_agent").equals(agentId)
                    && player.equals(ownerId(mob))) bodies.add(mob);
            for (var mob : bodies) removeBody(mob, current, false);
        }
        // Its station too, though its body may be unloaded.
        release(current, player, agentId, false);
    }

    /**
     * Server thread: stops a guest naming an agent that isn't theirs. The host decides from what it knows itself: a body this
     * world made for another player's agent, another player's station it occupies, a body being made for another player,
     * or the host's own records; never from another guest's claims. Unless the agent is only now being made, the guest's
     * own records must have it.
     */
    void requireAgent(MinecraftServer current, UUID player, String agentId, boolean making) {
        var mine = guestOwner(player);
        var known = mine == null ? null : mine.records.get();
        boolean theirs = !making && (known == null || !known.known().contains(agentId));
        if (host != null && host.records.get() instanceof BodyRecords records) theirs |= records.known().contains(agentId);
        for (var other : guests.entrySet()) theirs |= other.getValue() != mine && other.getValue().making.contains(agentId);
        for (var location : AgentLocations.get(current).entries.values())
            theirs |= location.agent().equals(agentId) && !location.ownedBy(current, player);
        var stations = StationIndex.get(current);
        var station = stations.occupiedBy(agentId);
        theirs |= station != null && !toomanyagents.stations.Stations.owns(current, player, stations.owner(station.station().id()));
        if (theirs) throw error("That agent belongs to another player.");
    }

    /** Whether an agent of some owner other than this player runs in the thread. */
    boolean othersThread(UUID player, String thread) { return othersThreads(player).contains(thread); }

    /** The threads agents of owners other than this player run in. */
    Set<String> othersThreads(UUID player) {
        var owners = new ArrayList<Owner>(guests.values());
        if (host != null) owners.add(host);
        owners.remove(owner(player));
        var threads = new HashSet<String>();
        for (var owner : owners) for (var state : owner.states.get().values()) threads.add(state.threadId());
        return threads;
    }

    /** Whether the body is one this world made for an agent of some owner other than this player. */
    boolean othersBody(UUID player, Body body) {
        var location = AgentLocations.get(server.get()).entries.get(UUID.fromString(body.entityUuid()));
        return location != null && !location.ownedBy(server.get(), player);
    }

    /** A player's registered owner, or null while they are offline, or for no player. */
    private Owner owner(UUID player) { return isHost(player) ? host : guestOwner(player); }

    Owner owner(Mob mob) { return owner(ownerId(mob)); }

    /** What an owner's agents take from a player: "owner" for the owner, else "none", "talk" or "direct" as the owner set it. */
    String listens(UUID owner, UUID player) {
        if (owner != null && owner.equals(player)) return "owner";
        String level = player != null && owner(owner) instanceof Owner known ? known.listens.get(player) : null;
        return level == null ? "none" : level;
    }

    void stopped(MinecraftServer current) {
        AgentEdits.clear();
        publishedWorld = null;
        worldInfo = new JsonObject();
        var host = this.host;
        if (host != null) host.unowned = 0;
        guests.values().forEach(owner -> owner.unowned = 0);
        List<ToolScope> scopes;
        synchronized (queueLock) { scopes = List.copyOf(toolScopes); }
        scopes.forEach(scope -> scope.close("world_closed"));
        actionStops.clear();
        actions.values().forEach(a -> a.close("world_closed"));
        actions.clear(); byMob.clear(); tagged.clear(); ticking = null; bodySnapshots.clear(); bodyPositions = Map.of(); actionSession = null;
        scriptScoreboard = null;
        scriptRegistries = null;
        worldSources = null;
        // Counted in this server's ticks, which start again at zero with the next.
        told.clear();
        landings.clear();
    }

    CompletableFuture<JsonObject> development(JsonObject request) {
        if (!DevelopmentWorld.ENABLED) return CompletableFuture.failedFuture(error("development_interface_disabled"));
        String session=worldSession.get(),action=request.get("action").getAsString();
        if (action.equals("camera")) return developmentCamera(session, request);
        if (action.equals("pov")) return developmentPov(session);
        return schedule(session, current -> {
            var human = player(current, toomanyagents.stations.Stations.host(current));
            if (!current.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString().equals(DevelopmentWorld.NAME)) throw error("not_development_world");
            return switch (action) {
                case "native_checks" -> DevelopmentChecks.start(human.serverLevel(),human);
                case "presentation", "sounds" -> {
                    var uuid = UUID.fromString(string(request, "bodyUuid", 36));
                    var entity = human.serverLevel().getEntity(uuid);
                    if (!(entity instanceof Mob mob)) throw error("development_body_missing");
                    var ref = new Body(mob.getStringUUID(), world(current), mob.level().dimension().location().toString());
                    var controller = actions.get(ref);
                    if (controller == null || !controller.scripted()) throw error("development_script_not_active");
                    var latest = controller.status("");
                    String readyId = string(request, "readyAction", 36);
                    if (!latest.has("id") || !readyId.equals(latest.get("id").getAsString())
                        || !"look".equals(latest.get("type").getAsString())
                        || !"completed".equals(latest.get("status").getAsString()))
                        throw error("development_listener_not_ready");
                    yield action.equals("presentation") ? DevelopmentChecks.presentation(controller.hands)
                        : DevelopmentChecks.sounds(controller.hands);
                }
                case "save" -> { current.saveEverything(false,true,true); yield new JsonObject(); }
                case "station" -> {
                    // Match native edits when a project arrives before the next server tick.
                    stationCatalog(current);
                    yield toomanyagents.stations.StationDevelopment.run(human, request);
                }
                default -> throw error("unknown_development_action");
            };
        });
    }

    /** The native fixture body's own view. */
    private CompletableFuture<JsonObject> developmentPov(String session) {
        return schedule(session, current -> {
            if (!current.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString().equals(DevelopmentWorld.NAME)) throw error("not_development_world");
            var level = player(current, toomanyagents.stations.Stations.host(current)).serverLevel();
            var snapshot = DevelopmentChecks.snapshot();
            if (!snapshot.has("bodyUuid")) throw error("run_native_checks_first");
            var fixture = level.getEntity(UUID.fromString(snapshot.get("bodyUuid").getAsString()));
            if (fixture == null || !fixture.getPersistentData().getBoolean("too_many_agents_development_fixture")) throw error("development_fixture_missing");
            return CameraCapture.capture(level, fixture.getUUID(), CameraCapture.View.EYES, false);
        }).thenCompose(image -> image);
    }

    /** One body's camera image from any viewpoint, or of a plan captured from the world. */
    private CompletableFuture<JsonObject> developmentCamera(String session, JsonObject request) {
        return schedule(session, current -> {
            var level = player(current, toomanyagents.stations.Stations.host(current)).serverLevel();
            if (!(level.getEntity(UUID.fromString(string(request, "bodyUuid", 36))) instanceof Mob mob)) throw error("development_body_missing");
            CameraCapture.Plan plan = null;
            if (request.has("planFrom")) {
                var a = request.getAsJsonObject("planFrom");
                var b = request.getAsJsonObject("planTo");
                var schematic = Schematic.capture(level, BlockPos.containing(a.get("x").getAsDouble(), a.get("y").getAsDouble(), a.get("z").getAsDouble()),
                    BlockPos.containing(b.get("x").getAsDouble(), b.get("y").getAsDouble(), b.get("z").getAsDouble()));
                plan = new CameraCapture.Plan(schematic, new Schematic.Placement(BlockPos.ZERO,
                    net.minecraft.world.level.block.Rotation.NONE, net.minecraft.world.level.block.Mirror.NONE));
            }
            return CameraCapture.capture(level, mob.getUUID(), CameraCapture.View.of(request, plan), false);
        }).thenCompose(image -> image);
    }

    // Every summonable mob type, found once per world: it builds one of each.
    private volatile JsonArray bodyTypes;
    private volatile MinecraftServer bodyTypesServer;

    public CompletableFuture<JsonArray> bodies() {
        var actor = actor();
        var current = server.get();
        var known = bodyTypes;
        if (known != null && bodyTypesServer == current) return CompletableFuture.completedFuture(known.deepCopy());
        return schedule(worldSession.get(), Long.MAX_VALUE, true, ignored -> {
            var level = player(current, actor).serverLevel();
            var result = new JsonArray();
            BuiltInRegistries.ENTITY_TYPE.stream()
                .filter(type -> type.canSummon() && type.canSerialize() && type.isEnabled(level.enabledFeatures()))
                .sorted(Comparator.comparing(type -> BuiltInRegistries.ENTITY_TYPE.getKey(type).toString()))
                .forEach(type -> {
                    // Factories are the only reliable Mob test for custom types. Never add these probes to the world.
                    try {
                        if (type.create(level) instanceof Mob) {
                            var entry = new JsonObject();
                            entry.addProperty("id", BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
                            entry.addProperty("label", type.getDescription().getString());
                            result.add(entry);
                        }
                    } catch (RuntimeException | LinkageError exception) {
                        LOG.warn("Cannot inspect NPC body type {}", BuiltInRegistries.ENTITY_TYPE.getKey(type), exception);
                    }
                });
            bodyTypes = result;
            bodyTypesServer = current;
            return result.deepCopy();
        });
    }

    static final class SpawnRejected extends IllegalStateException {
        SpawnRejected() { super("spawn_rejected"); }
    }

    /**
     * Spawns beside the player: at target when given, otherwise where they look. A target is near the player, or where
     * their own summoning rod's cast landed.
     */
    public CompletableFuture<Body> spawn(String name, String entityType, String agentId, BlockPos target, String expectedSession, long expiresAt,
                                         BiConsumer<Body, SpawnPoint> remember) {
        var actor = actor();
        return schedule(expectedSession, expiresAt, current -> {
            var player = player(current, actor);
            // A guest's agent goes where the guest is, or where their rod's cast landed: never into someone else's place from afar.
            if (target != null && guest(actor) && player.position().distanceToSqr(Vec3.atBottomCenterOf(target)) > SPAWN_REACH * SPAWN_REACH
                && !landedNear(player, target))
                throw error("Spawn within " + SPAWN_REACH + " blocks of yourself, or where your summoning rod's cast landed.");
            requireRoom(current, actor);
            // A chosen spot, such as where its ghost stood, is used as is; otherwise it appears where the player looks, clear of them.
            var mob = target != null ? createBody(player.serverLevel(), null, target, name, entityType, agentId, actor)
                : createBody(player.serverLevel(), player, lookedAt(player), name, entityType, agentId, actor);
            // Face the player who spawned it.
            float yaw = (float) (Math.toDegrees(Math.atan2(player.getZ() - mob.getZ(), player.getX() - mob.getX())) - 90);
            mob.moveTo(mob.getX(), mob.getY(), mob.getZ(), yaw, 0);
            mob.setYHeadRot(yaw);
            mob.setYBodyRot(yaw);
            var ref = new Body(mob.getStringUUID(), world(current), mob.level().dimension().location().toString());
            remember.accept(ref, SpawnPoint.of(mob));
            if (!addBody(player.serverLevel(), mob)) throw new SpawnRejected();
            return ref;
        });
    }

    // Where each player's summoning rod casts landed lately, newest last. Server thread only.
    private record Landing(BlockPos pos, String dimension, long tick) {}
    private final Map<UUID, ArrayDeque<Landing>> landings = new HashMap<>();

    /** Server thread: a player's summoning rod cast landed here, so an agent may be spawned there for them. */
    void landed(ServerPlayer caster, BlockPos pos) {
        var recent = landings.computeIfAbsent(caster.getUUID(), id -> new ArrayDeque<>());
        recent.addLast(new Landing(pos.immutable(), caster.level().dimension().location().toString(), caster.server.getTickCount()));
        while (recent.size() > 8) recent.removeFirst();
    }

    /** Whether one of the player's casts landed near target in the last ten minutes. Its ghost stands within a few blocks of it. */
    private boolean landedNear(ServerPlayer player, BlockPos target) {
        var recent = landings.get(player.getUUID());
        String dimension = player.level().dimension().location().toString();
        return recent != null && recent.stream().anyMatch(landing -> landing.dimension().equals(dimension)
            && player.server.getTickCount() - landing.tick() < 20 * 60 * 10 && landing.pos().distSqr(target) <= 8 * 8);
    }

    /** Server thread: refuses a new body once the player's agents have MAX_BODIES in this world. */
    private void requireRoom(MinecraftServer current, UUID player) {
        // The world's own player has as many as they like, as in singleplayer.
        if (isHost(player)) return;
        if (AgentLocations.get(current).bodies(player, world(current)) >= MAX_BODIES)
            throw error("Each player's agents may have only " + MAX_BODIES + " bodies in this world. Remove or archive one first.");
    }

    /** Server thread: adds a body this world made, recorded first, so it counts as an agent's from the moment it joins. */
    private static boolean addBody(ServerLevel level, Mob mob) {
        var locations = AgentLocations.get(level.getServer());
        var before = locations.entries.get(mob.getUUID());
        locations.observe(mob);
        if (level.addFreshEntity(mob)) return true;
        if (before == null) locations.remove(mob.getUUID());
        else locations.entries.put(mob.getUUID(), before);
        return false;
    }

    /** Spawns beside the calling agent: near target when given, which must be within its navigation radius, otherwise in front of it. */
    public CompletableFuture<Body> spawnNear(String name, String entityType, String agentId, Body parent, BlockPos target,
                                             String expectedSession, World.Scope turn, long expiresAt, BiConsumer<Body, SpawnPoint> remember) {
        var callerScope = own(turn);
        var actor = actor();
        var ready = prepareBody(parent, expectedSession, callerScope, expiresAt, target == null ? 16 : 0);
        if (target != null) ready = ready.thenCompose(loaded -> schedule(expectedSession, expiresAt, current -> {
            var anchor = body(current, parent);
            if (anchor.position().distanceToSqr(Vec3.atBottomCenterOf(target)) > 64 * 64) throw error("target_outside_navigation_radius_64");
            return RemoteChunks.get(current).prepare((ServerLevel) anchor.level(), target, 16, ownerKey(actor), () -> {
                synchronized (queueLock) {
                    return server.get() == current && expectedSession.equals(worldSession.get())
                        && !expired(expiresAt) && (callerScope == null || callerScope.closed == null);
                }
            });
        }).thenCompose(Function.identity()));
        return ready.thenCompose(prepared -> schedule(expectedSession, expiresAt, current -> {
            synchronized (queueLock) {
                if (callerScope != null) {
                    if (callerScope.closed != null) throw error(callerScope.closed);
                    if (callerScope.current != current || !Objects.equals(callerScope.session, expectedSession))
                        throw error("world_session_changed");
                }
            }
            var anchor = body(current, parent);
            requireRoom(current, actor);
            var mob = createBody((ServerLevel) anchor.level(), anchor, target, name, entityType, agentId, actor);
            // Closing the caller's turn revokes a spawn until this mutation begins.
            synchronized (queueLock) {
                if (callerScope != null && callerScope.closed != null) throw error(callerScope.closed);
            }
            var ref = new Body(mob.getStringUUID(), world(current), mob.level().dimension().location().toString());
            remember.accept(ref, SpawnPoint.of(mob));
            if (!addBody((ServerLevel) anchor.level(), mob)) throw new SpawnRejected();
            return ref;
        }));
    }

    /**
     * Claims a free station in the agent's project and spawns the body inside its area, as one step: a body that
     * can't be added leaves the station free. Prepare its terrain before claiming it. A blank entity type uses the station's body,
     * then the given fallback.
     */
    public CompletableFuture<Body> spawnAtStation(String name, String entityType, String fallbackType, String agentId, String projectId,
                                                  String stationId, String expectedSession, World.Scope turn, long expiresAt, BiConsumer<Body, SpawnPoint> remember) {
        var callerScope = own(turn);
        var actor = actor();
        return schedule(expectedSession, expiresAt, current -> {
            var entry = StationIndex.get(current).find(stationId, actor);
            if (entry == null) throw error("Unknown station: " + stationId);
            String refusal = toomanyagents.stations.Stations.refusal(current, actor, StationIndex.get(current).owner(entry.station().id()), "station", entry.station().name());
            if (refusal != null) throw error(refusal);
            if (!entry.station().projectId().equals(projectId)) throw error("Station belongs to another project.");
            var level = StationIndex.level(current, entry);
            if (level == null) throw error("That station's dimension no longer exists.");
            return RemoteChunks.get(current).prepare(level, entry.pos(), 16, ownerKey(actor), () -> {
                synchronized (queueLock) {
                    return server.get() == current && expectedSession.equals(worldSession.get())
                        && !expired(expiresAt) && (callerScope == null || callerScope.closed == null);
                }
            });
        }).thenCompose(ready -> ready).thenCompose(ignored -> schedule(expectedSession, expiresAt, current -> {
            synchronized (queueLock) {
                if (callerScope != null && callerScope.closed != null) throw error(callerScope.closed);
            }
            requireRoom(current, actor);
            var index = StationIndex.get(current);
            var entry = index.claim(current, stationId, actor, agentId, projectId);
            try {
                var level = StationIndex.level(current, entry);
                String type = !entityType.isBlank() ? entityType : !entry.station().body().isBlank() ? entry.station().body() : fallbackType;
                // Search outward from standing on the station block, inside its area.
                var mob = createBody(level, null, entry.pos().above(), name, type, agentId, actor);
                var ref = new Body(mob.getStringUUID(), world(current), mob.level().dimension().location().toString());
                remember.accept(ref, SpawnPoint.of(mob));
                if (!addBody(level, mob)) throw new SpawnRejected();
                return ref;
            } catch (RuntimeException failure) {
                index.release(current, agentId);
                throw failure;
            }
        }));
    }

    /** The space on top of the block under the player's crosshair, or null when not looking at a block. */
    private static BlockPos lookedAt(ServerPlayer player) {
        return player.pick(64, 1, false) instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK ? hit.getBlockPos().above() : null;
    }

    /** A new body of owner's near the anchor, or near target when given; the anchor may be null only with a target. */
    private Mob createBody(ServerLevel level, Entity anchor, BlockPos target, String name, String entityType, String agentId, UUID owner) {
        // A body's name is made fit, not refused: an agent named before these rules still gets its body back.
        name = name == null ? "" : name.codePoints().filter(c -> !toomanyagents.stations.Station.unprintable(c))
            .limit(80).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString().strip();
        if (name.isEmpty()) name = "Agent";
        if (agentId == null || agentId.isBlank()) throw error("invalid_agent_id");
        var id = ResourceLocation.tryParse(entityType);
        if (id == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(id)) throw error("unknown_entity_type: " + entityType);
        var type = BuiltInRegistries.ENTITY_TYPE.get(id);
        if (!type.canSummon() || !type.canSerialize() || !type.isEnabled(level.enabledFeatures())) throw error("entity_type_not_spawnable: " + entityType);
        if (!(type.create(level) instanceof Mob mob)) throw error("entity_type_is_not_a_mob: " + entityType);
        mob.setCustomName(Component.literal(name));
        mob.setCustomNameVisible(true);
        mob.setPersistenceRequired();
        mob.setInvulnerable(true);
        mob.setNoAi(true);
        playerFloors(mob);
        mob.getPersistentData().putString("too_many_agents_agent", agentId);
        mob.getPersistentData().putString("too_many_agents_world",WorldState.get(level.getServer()).id());
        tag(mob, owner);
        if (guestOwner(owner) instanceof Owner guest) {
            // Each waits for the guest's records to name it, which a guest that never publishes them leaves waiting.
            if (guest.making.size() >= MAX_BODIES && !guest.making.contains(agentId))
                throw error("Too many of your new agents are still waiting for your client to record them. Try again in a moment.");
            guest.making.add(agentId);
        }
        // A stationed body starts inside its station's area.
        placeNear(level, anchor, target, mob, box(level.getServer(), agentId, level.dimension().location().toString()));
        return mob;
    }

    /**
     * A body's name: shown over it and in chat, and read by other agents, so it can't break lines or carry formatting.
     * Trimmed, 1 to 80 characters.
     */
    static String bodyName(String name) {
        name = name == null ? "" : name.strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 80 || name.codePoints().anyMatch(toomanyagents.stations.Station::unprintable))
            throw error("invalid_agent_name: 1 to 80 characters, with no control characters or formatting codes");
        return name;
    }

    /** Server thread: whether the body takes damage and gets hungry. Only world agents' bodies can. */
    boolean mortal(Mob mob) {
        if (!AgentRules.isAgent(mob)) return false;
        var state = agentState(mob);
        return state.minecraftAccess() && state.mode().mortal;
    }

    private AgentHands hands(Mob mob) {
        var controller = byMob.get(mob);
        return controller == null ? null : controller.hands;
    }

    /** Mortal bodies take what a player would; others take nothing, not even creative attacks, the void or /kill. */
    void incomingDamage(net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent event) {
        var source = event.getSource();
        var hands = event.getEntity() instanceof Mob mob && mob.level() instanceof ServerLevel level
            && level.getServer() == server.get() && mortal(mob) && !speciesOnly(mob, source) ? hands(mob) : null;
        if (hands == null || playerSpared(hands.level().getGameRules(), source)) { event.setCanceled(true); return; }
        float amount = source.type().scaling().getScalingFunction().scaleDamage(source, hands, event.getAmount(), hands.level().getDifficulty());
        if (amount <= 0) event.setCanceled(true);
        else event.setAmount(amount);
    }

    // Damage only the body's species takes: drying out, drowning in air or rain, melting without fire.
    private static boolean speciesOnly(Mob mob, net.minecraft.world.damagesource.DamageSource source) {
        if (source.is(net.minecraft.world.damagesource.DamageTypes.DRY_OUT)) return true;
        if (source.is(net.minecraft.world.damagesource.DamageTypes.DROWN))
            return !mob.isEyeInFluid(net.minecraft.tags.FluidTags.WATER) || mob.getAirSupply() > 0;
        return source.is(net.minecraft.world.damagesource.DamageTypes.ON_FIRE) && !mob.isOnFire();
    }

    // The gamerules that spare players damage, as in Player.isInvulnerableTo; the hands can't ask it, since FakePlayer is always invulnerable.
    private static boolean playerSpared(GameRules rules, net.minecraft.world.damagesource.DamageSource source) {
        return source.is(net.minecraft.tags.DamageTypeTags.IS_DROWNING) && !rules.getBoolean(GameRules.RULE_DROWNING_DAMAGE)
            || source.is(net.minecraft.tags.DamageTypeTags.IS_FALL) && !rules.getBoolean(GameRules.RULE_FALL_DAMAGE)
            || source.is(net.minecraft.tags.DamageTypeTags.IS_FIRE) && !rules.getBoolean(GameRules.RULE_FIRE_DAMAGE)
            || source.is(net.minecraft.tags.DamageTypeTags.IS_FREEZING) && !rules.getBoolean(GameRules.RULE_FREEZE_DAMAGE);
    }

    /** Damage wears a mortal body's armor and tires it, as it does a player. */
    void bodyHurt(net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof Mob mob) || !mortal(mob)) return;
        var hands = hands(mob);
        if (hands == null) return;
        if (!event.getSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_ARMOR)) {
            // Armor wears by the damage it was given, before its own and later reductions.
            float worn = event.getNewDamage();
            for (var reduction : List.of(net.neoforged.neoforge.common.damagesource.DamageContainer.Reduction.ARMOR,
                    net.neoforged.neoforge.common.damagesource.DamageContainer.Reduction.ENCHANTMENTS,
                    net.neoforged.neoforge.common.damagesource.DamageContainer.Reduction.MOB_EFFECTS,
                    net.neoforged.neoforge.common.damagesource.DamageContainer.Reduction.ABSORPTION))
                worn += event.getReduction(reduction);
            hands.wearArmor(event.getSource(), worn);
        }
        // As for players, a hit that absorption or armor fully stopped neither tires nor counts as hurt.
        if (event.getNewDamage() <= 0) return;
        hands.causeFoodExhaustion(event.getSource().getFoodExhaustion());
    }

    /** Jumping tires a mortal body as it does a player. */
    void bodyJumped(LivingEntity entity) {
        if (entity instanceof Mob mob && mortal(mob) && hands(mob) instanceof AgentHands hands)
            hands.causeFoodExhaustion(mob.isSprinting() ? 0.2F : 0.05F);
    }

    /** A blocking shield wears, and an axe disables it, as for a player; vanilla does neither for mobs. */
    void shieldBlocked(net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent event) {
        if (!event.getBlocked() || !(event.getEntity() instanceof Mob mob) || !mortal(mob) || !(mob.level() instanceof ServerLevel level)) return;
        // While the body uses the shield, its stack is the real one; the hands copy it back.
        var shield = mob.getUseItem();
        if (event.shieldDamage() >= 3) shield.hurtAndBreak(1 + net.minecraft.util.Mth.floor(event.shieldDamage()), level, mob, item -> mob.stopUsingItem());
        var source = event.getDamageSource();
        if (!source.is(net.minecraft.tags.DamageTypeTags.IS_PROJECTILE) && source.getDirectEntity() instanceof LivingEntity attacker
            && attacker.canDisableShield() && !shield.isEmpty() && hands(mob) instanceof AgentHands hands) {
            hands.getCooldowns().addCooldown(shield.getItem(), 100);
            mob.stopUsingItem();
            level.broadcastEntityEvent(mob, (byte) 30);
        }
    }

    /** The body holds copies of the hands' items, so a totem it uses comes out of the hands. */
    void useTotem(net.neoforged.neoforge.event.entity.living.LivingUseTotemEvent event) {
        if (!(event.getEntity() instanceof Mob mob) || !AgentRules.isAgent(mob)) return;
        var hands = hands(mob);
        var totem = hands == null ? ItemStack.EMPTY : hands.getItemInHand(event.getHandHolding());
        if (totem.is(event.getTotem().getItem())) totem.shrink(1);
        else event.setCanceled(true);
    }

    /** Without hunting, mobs leave agents alone unless an agent angered them. */
    void changeTarget(net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent event) {
        var target = event.getNewAboutToBeSetTarget();
        if (target == null || !AgentRules.isAgent(target)
            || !(target.level() instanceof ServerLevel level) || level.getGameRules().getBoolean(AgentRules.HOSTILES_HUNT)
            || event.getEntity().getLastHurtByMob() == target || angryAt(event.getEntity(), target)) return;
        event.setCanceled(true);
    }

    // Grudges outlast the last hit: a neutral mob's anger, and a brain's, such as a piglin's.
    private static boolean angryAt(LivingEntity mob, LivingEntity target) {
        if (mob instanceof net.minecraft.world.entity.NeutralMob neutral && target.getUUID().equals(neutral.getPersistentAngerTarget())) return true;
        var brain = mob.getBrain();
        return brain.hasMemoryValue(net.minecraft.world.entity.ai.memory.MemoryModuleType.ANGRY_AT)
            && brain.getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ANGRY_AT).get().equals(target.getUUID());
    }

    /** A body is at least as tough as a player, starting at full health; stronger species keep their own. */
    private static void playerFloors(Mob mob) {
        var health = mob.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
        if (health != null && health.getBaseValue() < 20) { health.setBaseValue(20); mob.setHealth(mob.getMaxHealth()); }
    }

    /** Native item effects have completed; the next frame carries the resulting hand stack. */
    void nativeUseFinished(net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent.Finish event) {
        var entity = event.getEntity();
        if (!(entity.level() instanceof ServerLevel level) || level.getServer() != server.get()) return;
        var animation = event.getItem().getUseAnimation();
        if (animation == net.minecraft.world.item.UseAnim.EAT || animation == net.minecraft.world.item.UseAnim.DRINK)
            entityEvent("entityEat", entity, null, null);
        if (byMob.get(entity) instanceof AgentActions controller) controller.hands.nativeUseFinished(event);
    }

    /**
     * A destroyed body is lost until it exists again. Its owner is told on the next tick, and again on each later connection
     * while their agents still name it, since a message to a player whose connection just died is lost too.
     */
    void bodyLeft(Entity entity) {
        if (destroyedBody(entity) != null) AgentLocations.get(entity.getServer()).untold(entity.getUUID(), true);
    }

    /** Only destructive removal proves loss; chunk unloading and dimension changes do not. */
    private Body destroyedBody(Entity entity) {
        if (!(entity instanceof Mob mob) || !(mob.level() instanceof ServerLevel level)
            || mob.getRemovalReason() == null || !mob.getRemovalReason().shouldDestroy()
            || !AgentRules.isAgent(mob)
            || mob.getPersistentData().getBoolean("too_many_agents_removing")) return null;
        return new Body(mob.getStringUUID(), world(level.getServer()), level.dimension().location().toString());
    }

    /** Close hands before vanilla copies the entity and its saved inventory to another dimension. */
    void changingDimension(Entity entity, ResourceKey<net.minecraft.world.level.Level> destination) {
        if (!(entity instanceof Mob mob) || !(mob.level() instanceof ServerLevel level)
            || level.getServer() != server.get() || destination.equals(level.dimension())
            || !AgentRules.isAgent(mob)
            || !mob.getPersistentData().getString("too_many_agents_world").equals(world(level.getServer()))) return;
        forgetDimension(new Body(mob.getStringUUID(), world(level.getServer()), level.dimension().location().toString()));
    }

    /** Server thread only. Revoke old-reference work without running completion callbacks under queueLock. */
    public void forgetDimension(Body previous) {
        var controller = drop(previous);
        if (controller != null) controller.close("body_dimension_changed");
        bodySnapshots.remove(previous);
        actionStops.removeIf(stop -> stop.body.equals(previous));
        var rejected = new ArrayList<PendingCall>();
        synchronized (queueLock) {
            toolQueue.removeIf(call -> {
                if (!previous.equals(call.body)) return false;
                call.scope.pending--;
                rejected.add(call);
                return true;
            });
        }
        for (var call : rejected) call.result.completeExceptionally(error("body_dimension_changed"));
    }

    /** The body the agent has now: the lost one made again, or a fresh one when this world no longer records it. */
    public CompletableFuture<Body> recoverBody(Body ref, String agentId, JsonObject settings, String expectedSession) {
        var saved = settings.deepCopy();
        var actor = actor();
        return schedule(expectedSession, current -> {
            if (!Objects.equals(ref.world(), world(current))) throw error("body_world_mismatch");
            if (!reusable(current, actor, UUID.fromString(ref.entityUuid()), agentId))
                return freshBody(current, actor, agentId, string(saved, "name", 80), string(saved, "body", 200));
            // Reusing the UUID also makes recovery safe if its last save was interrupted.
            for (var level : current.getAllLevels()) {
                var existing = level.getEntity(UUID.fromString(ref.entityUuid()));
                if (existing != null) {
                    if (!(existing instanceof Mob mob) || !mob.isAlive() || !agentId.equals(mob.getPersistentData().getString("too_many_agents_agent")))
                        throw error("body_recovery_conflict");
                    cacheBody(ref, mob);
                    return ref;
                }
            }
            requireRoom(current, actor);
            var player = player(current, actor);
            if (!player.level().dimension().location().toString().equals(ref.dimension()))
                throw error("Return to the agent's original dimension to restore it.");
            var mob = createBody(player.serverLevel(), player, null, string(saved,"name",80), string(saved,"body",200), agentId, actor);
            mob.setUUID(UUID.fromString(ref.entityUuid()));
            // A body that died and couldn't respawn keeps what its death left it.
            var death = deaths.get(mob.getUUID());
            if (death != null) mob.getPersistentData().put("too_many_agents_hands", death.hands());
            if (!addBody(player.serverLevel(), mob)) throw error("body_recovery_spawn_rejected");
            deaths.remove(mob.getUUID());
            cacheBody(ref, mob);
            return ref;
        });
    }

    /**
     * Server thread: a new body beside the player for an agent whose old one this world no longer records, as when a
     * player's oldest are forgotten. Its id is chosen here, never by the owner. One made before, whose answer never
     * reached its owner, is given again.
     */
    private Body freshBody(MinecraftServer current, UUID actor, String agentId, String name, String type) {
        var locations = AgentLocations.get(current);
        if (locations.body(agentId, actor) instanceof UUID made)
            return new Body(made.toString(), world(current), locations.entries.get(made).dimension());
        requireRoom(current, actor);
        var player = player(current, actor);
        var mob = createBody(player.serverLevel(), player, null, name, type, agentId, actor);
        if (!addBody(player.serverLevel(), mob)) throw error("body_recovery_spawn_rejected");
        var ref = new Body(mob.getStringUUID(), world(current), mob.level().dimension().location().toString());
        cacheBody(ref, mob);
        return ref;
    }

    public CompletableFuture<JsonObject> call(Body body, String expectedSession, Operation operation, JsonObject args) {
        // Do not allow callers to mutate queued arguments after validation.
        var arguments = args == null ? new JsonObject() : args.deepCopy();
        return schedule(expectedSession, current -> prepareOperation(current, body, operation, arguments,
            () -> server.get() == current && Objects.equals(expectedSession, worldSession.get())))
            .thenCompose(Function.identity()).thenCompose(ready -> {
        if (scriptWait(operation, arguments))
            return schedule(expectedSession, current -> awaitScript(current, body, arguments)).thenCompose(Function.identity());
        return schedule(expectedSession, current -> executeOperation(current, body, operation, arguments));
        });
    }

    /**
     * Server thread: a body made again under an old UUID may reuse only one this world recorded for this player's agent, or
     * one whose death names them: any other entity's UUID would delete that entity, or lock a player out. False for an id
     * this world has no record of, whose agent gets a fresh body instead.
     */
    private boolean reusable(MinecraftServer current, UUID player, UUID id, String agentId) {
        var location = AgentLocations.get(current).entries.get(id);
        var death = deaths.get(id);
        if (location != null && location.agent().equals(agentId) && location.ownedBy(current, player)) return true;
        if (death != null && death.agent().equals(agentId) && Objects.equals(death.owner(), player)) return true;
        if (location != null || death != null) throw error("That body was never this agent's.");
        // The world's owner's bodies from before these records, when they host it themselves: it is their world, their
        // game decides, and no entity has the id now (the callers check). Never for a guest, who could name any unloaded mob.
        return isHost(player) && ownerKey(player).isEmpty();
    }

    static int workingRadius(MinecraftServer current) { return AgentRules.workingDistance(current); }

    private CompletableFuture<Void> prepareOperation(MinecraftServer current, Body ref, Operation operation, JsonObject args, BooleanSupplier valid) {
        return prepareBody(current, ref, workingRadius(current), valid).thenCompose(ready -> {
            if (!valid.getAsBoolean()) throw error("world_request_cancelled");
            var mob = body(current, ref);
            var level = (ServerLevel) mob.level();
            var action = operation == Operation.SCRIPT && "action".equals(JsonState.text(args,"operation")) ? args.getAsJsonObject("action") : null;
            if (action != null && "chat".equals(JsonState.text(action,"type")) && !action.has("target")
                && JsonState.text(action,"message").startsWith("/"))
                return prepareCommand(current, mob, JsonState.text(action,"message"), valid);
            if (action != null && action.has("position") && !"look".equals(JsonState.text(action, "type"))) {
                var target = AgentActions.position(action);
                if (mob.position().distanceToSqr(target) > 64 * 64) throw error("target_outside_navigation_radius_64");
                var point = BlockPos.containing(target);
                var from = mob.blockPosition();
                var min = new BlockPos(Math.min(from.getX(), point.getX()) - 2, Math.min(from.getY(), point.getY()), Math.min(from.getZ(), point.getZ()) - 2);
                var max = new BlockPos(Math.max(from.getX(), point.getX()) + 2, Math.max(from.getY(), point.getY()), Math.max(from.getZ(), point.getZ()) + 2);
                return RemoteChunks.get(current).prepareBox(level, min, max, mob.getPersistentData().getString(OWNER), valid);
            }
            return CompletableFuture.completedFuture(null);
        });
    }

    /** Explicit block commands have bounded coordinates. Selectors and execute redirects retain vanilla semantics. */
    private CompletableFuture<Void> prepareCommand(MinecraftServer current, Mob mob, String command, BooleanSupplier valid) {
        if (!agentState(mob).mode().commands) throw error("world_commands_disabled");
        String text = command.strip();
        if (text.startsWith("/")) text = text.substring(1);
        String root = text.split(" ", 2)[0];
        if (!Set.of("setblock", "fill", "data").contains(root)) return CompletableFuture.completedFuture(null);
        var source = player(current, ownerId(mob)).createCommandSourceStack().withEntity(mob).withLevel((ServerLevel) mob.level())
            .withPosition(mob.position()).withRotation(mob.getRotationVector());
        var parsed = current.getCommands().getDispatcher().parse(text, source);
        if (!parsed.getExceptions().isEmpty() || parsed.getReader().canRead()) return CompletableFuture.completedFuture(null);
        var points = new ArrayList<BlockPos>();
        for (var argument : parsed.getContext().getArguments().values())
            if (argument.getResult() instanceof net.minecraft.commands.arguments.coordinates.Coordinates coordinates)
                points.add(coordinates.getBlockPos(source));
        if (points.isEmpty()) return CompletableFuture.completedFuture(null);
        BlockPos min = points.getFirst(), max = min;
        for (var point : points) {
            min = new BlockPos(Math.min(min.getX(), point.getX()), Math.min(min.getY(), point.getY()), Math.min(min.getZ(), point.getZ()));
            max = new BlockPos(Math.max(max.getX(), point.getX()), Math.max(max.getY(), point.getY()), Math.max(max.getZ(), point.getZ()));
        }
        return RemoteChunks.get(current).prepareBox((ServerLevel) mob.level(), min, max, mob.getPersistentData().getString(OWNER), valid);
    }

    private CompletableFuture<Void> prepareBody(Body ref, String session, ToolScope scope, long expiresAt, int radius) {
        return schedule(session, expiresAt, current -> prepareBody(current, ref, radius, () -> {
            synchronized (queueLock) {
                return server.get() == current && Objects.equals(session, worldSession.get())
                    && !expired(expiresAt) && (scope == null || scope.closed == null);
            }
        })).thenCompose(Function.identity());
    }

    private CompletableFuture<Void> prepareBody(MinecraftServer current, Body ref, int radius, BooleanSupplier valid) {
        if (ref == null || !worldMatches(ref.world(), world(current))) throw error("body_world_mismatch");
        var level = current.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(ref.dimension())));
        if (level == null) throw error("body_dimension_unavailable");
        var id = UUID.fromString(ref.entityUuid());
        var entity = level.getEntity(id);
        var location = AgentLocations.get(current).entries.get(id);
        if (entity == null && (location == null || !worldMatches(location.world(), world(current))
            || !location.dimension().equals(ref.dimension()))) throw ScriptRequestRejection.bodyUnavailable();
        String owner = entity == null ? location.owner() : entity.getPersistentData().getString(OWNER);
        return RemoteChunks.get(current).prepare(level, entity == null ? location.center() : entity.blockPosition(), radius, owner, valid);
    }

    private static boolean scriptWait(Operation operation, JsonObject args) {
        return operation == Operation.SCRIPT && args.has("operation")
            && args.get("operation").getAsString().equals("awaitAction");
    }

    private CompletableFuture<JsonObject> awaitScript(MinecraftServer current, Body body, JsonObject args) {
        var controller = actions(body, body(current, body));
        controller.requireScript(string(args, "scriptId", 80));
        return controller.awaitAction(string(args, "id", 80));
    }

    private CompletableFuture<JsonObject> streamScript(MinecraftServer current, Body body, JsonObject args, ScriptStream stream) {
        var mob = body(current, body);
        var controller = actions(body, mob);
        controller.requireScript(string(args, "scriptId", 80));
        if (!string(args, "operation", 40).equals("stream")) throw error("invalid_script_stream_operation");
        return controller.stream(stream, terminalDeath -> scriptSnapshot(current, mob, controller, terminalDeath));
    }

    private JsonObject scriptSnapshot(MinecraftServer current, Mob mob, AgentActions controller) {
        return scriptSnapshot(current, mob, controller, false);
    }

    private JsonObject scriptSnapshot(MinecraftServer current, Mob mob, AgentActions controller, boolean terminalDeath) {
        var snapshot = observe(current, mob);
        var level = (ServerLevel) mob.level();
        var worldState = new JsonObject();
        // Decimal strings preserve all signed-long bits through JSON/QuickJS.
        worldState.addProperty("dayTime", Long.toString(level.getDayTime()));
        worldState.addProperty("gameTime", Long.toString(level.getGameTime()));
        worldState.addProperty("doDaylightCycle", level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DAYLIGHT));
        worldState.addProperty("isRaining", level.isRaining());
        worldState.addProperty("rainState", level.getRainLevel(1.0F));
        // getThunderLevel multiplies by rain; it is not the raw protocol value.
        worldState.addProperty("thunderState", level.thunderLevel);
        worldState.addProperty("difficulty", level.getDifficulty().getKey());
        worldState.addProperty("hardcore", current.isHardcore());
        var spawn = level.getSharedSpawnPos();
        worldState.add("spawnPoint", JsonState.object("x", spawn.getX(), "y", spawn.getY(), "z", spawn.getZ()));
        snapshot.add("worldState", worldState);
        snapshot.add("stationBlocks", ScriptStations.snapshot(mob, ownerId(mob)));
        snapshot.add("players", ScriptEntities.players(level));
        if (scriptScoreboard == null || scriptScoreboard.source != current.getScoreboard())
            scriptScoreboard = new ScriptScoreboard(current.getScoreboard());
        snapshot.add("scoreboard", scriptScoreboard.snapshot(level));
        snapshot.add("bossBars", ScriptBossBars.snapshot(level, mob, controller.hands, snapshot.getAsJsonArray("entities")));
        var items = new ScriptItems(level);
        snapshot.add("hands", controller.hands.scriptSnapshot(items, terminalDeath));
        snapshot.add("messages", controller.drainMessages());
        snapshot.add("entityEvents", controller.drainEntityEvents());
        snapshot.add("sounds", controller.drainSounds());
        snapshot.add("particles", controller.drainParticles());
        snapshot.add("blockEvents", controller.drainBlockEvents());
        ScriptEntities.enrich(mob, snapshot.getAsJsonObject("body"), items);
        for (var value : snapshot.getAsJsonArray("entities")) {
            var observed = value.getAsJsonObject();
            var entity = level.getEntity(observed.get("id").getAsInt());
            if (entity != null) ScriptEntities.enrich(entity, observed, items);
        }
        snapshot.add("action", controller.status(""));
        snapshot.add("columnView", controller.columns.snapshot(level, mob, workingRadius(current)));
        snapshot.addProperty("minY", mob.level().getMinBuildHeight());
        snapshot.addProperty("height", mob.level().getHeight());
        snapshot.addProperty("revision", controller.nextSnapshotRevision());
        snapshot.addProperty("completedActionSequence", controller.completedActionSequence());
        return snapshot;
    }

    private JsonObject executeOperation(MinecraftServer current, Body body, Operation operation, JsonObject arguments) {
        var mob = body(current, body);
        var controller = actions(body,mob);
        return switch (operation) {
            case SCRIPT -> AgentEdits.as(controller.hands, agentState(mob).active(), () -> script(current, body, mob, controller, arguments));
            case SCREEN_LIST, SCREEN_OPEN, SCREEN_CDP, SCREEN_SCREENSHOT, SCREEN_CLOSE -> throw error("screen_tools_use_their_own_callback");
        };
    }

    private JsonObject script(MinecraftServer current, Body body, Mob mob, AgentActions controller, JsonObject args) {
        String id = string(args, "scriptId", 80);
        String operation = string(args, "operation", 40);
        if (operation.equals("end")) { controller.endScript(id); return new JsonObject(); }
        if (operation.equals("begin")) {
            int timeout = args.get("timeoutMs").getAsInt();
            controller.claimScript(id, timeout, args.has("idle") && args.get("idle").getAsBoolean());
        } else controller.requireScript(id);
        return switch (operation) {
            case "begin", "snapshot" -> {
                var snapshot = scriptSnapshot(current, mob, controller);
                if (operation.equals("begin")) {
                    var registries = scriptRegistries((ServerLevel) mob.level());
                    snapshot.add("itemRegistries", registries.items());
                    snapshot.add("registryCodecs", registries.codecs());
                    snapshot.add("ownBlocks", registries.ownBlocks());
                }
                yield snapshot;
            }
            case "configureProjectBlock" -> {
                var block = ScriptStations.configureProjectBlock(mob,args,ownerId(mob));
                // The guest waits for a stream frame captured after this server-thread mutation.
                yield JsonState.object("block",block,"revision",controller.nextSnapshotRevision());
            }
            case "findPath" -> controller.findPath(args);
            case "resumeBehavior" -> { controller.resumeBehavior(); yield new JsonObject(); }
            case "schematic" -> {
                var plan = controller.plan(args);
                requirePlanRoom(mob, controller, plan);
                yield controller.keep(plan);
            }
            case "diff" -> controller.diff(args);
            case "schematicFile" -> controller.schematicFile(args);
            case "heartbeat" -> JsonState.object("pausedMs", controller.scriptPausedMillis(), "paused", isPaused());
            case "cadence" -> { controller.cadence(args.get("wakeTick").getAsLong(), args.get("listening").getAsBoolean()); yield new JsonObject(); }
            case "action" -> controller.startScriptAction(args.getAsJsonObject("action"));
            case "status" -> controller.status(args.has("id") ? string(args, "id", 80) : "");
            case "cancel" -> controller.cancel(args.has("id") ? string(args, "id", 80) : "");
            case "stopMovement" -> controller.stopScriptMovement(args.has("id") ? string(args, "id", 80) : null);
            default -> throw error("unknown_script_operation");
        };
    }

    /** The server's registries as a script's begin gives them. Every begin shares them, so they are read-only. */
    private record ScriptRegistries(MinecraftServer server, JsonObject items, JsonArray codecs, JsonArray ownBlocks) {}
    // Server thread: built once per server, whose registries are fixed while it runs; dropped when it stops or reloads.
    private ScriptRegistries scriptRegistries;

    private ScriptRegistries scriptRegistries(ServerLevel level) {
        var known = scriptRegistries;
        if (known != null && known.server() == level.getServer()) return known;
        scriptRegistries = new ScriptRegistries(level.getServer(), ScriptItems.registries(level), ScriptRegistryData.snapshot(level),
            ScriptRegistryData.ownBlocks(level));
        return scriptRegistries;
    }

    /** The most memory one guest's agents' loaded plans may take here, across all their bodies. */
    private static final long MAX_PLAN_BYTES = 32L * 1024 * 1024;
    // Schematic files are unpacked and upgraded here, one at a time, never on the server thread.
    private static final java.util.concurrent.ExecutorService PLANS = java.util.concurrent.Executors.newSingleThreadExecutor(work -> {
        var thread = new Thread(work, "too_many_agents-plans");
        thread.setDaemon(true);
        return thread;
    });
    // Players with a schematic file being read: each guest waits for one before the next.
    private final Set<UUID> reading = ConcurrentHashMap.newKeySet();

    /** Server thread: a guest's plans, across all their bodies, stay within MAX_PLAN_BYTES. The host's and operators' are their own. */
    private void requirePlanRoom(Mob mob, AgentActions controller, Schematic plan) {
        if (controller.seesAll()) return;
        var owner = ownerId(mob);
        long held = plan.bytes();
        for (var other : actions.values()) if (Objects.equals(owner, ownerId(other.mob))) held += other.planBytes();
        if (held > MAX_PLAN_BYTES) throw error("schematics_memory_full: your agents' loaded plans would take more than "
            + MAX_PLAN_BYTES / (1024 * 1024) + " MB here; end scripts that hold plans, or load smaller ones");
    }

    /** Server thread: reads a queued call's schematic file off this thread, then keeps it for its script if that still runs. */
    private CompletableFuture<JsonObject> readSchematic(MinecraftServer current, PendingCall call) {
        var mob = body(current, call.body);
        var controller = actions(call.body, mob);
        String scriptId = string(call.args, "scriptId", 80), base64 = string(call.args, "base64", Integer.MAX_VALUE);
        controller.requireScript(scriptId);
        controller.requireSchematicRoom();
        var owner = ownerId(mob);
        boolean limited = !controller.seesAll();
        if (limited && owner != null && !reading.add(owner)) throw error("schematic_loading: a plan for one of your player's agents, maybe another agent's, is still loading here; try again in a few seconds");
        var blocks = ((ServerLevel) mob.level()).registryAccess().lookupOrThrow(Registries.BLOCK);
        var fixer = current.getFixerUpper();
        long limit = controller.planLimit();
        CompletableFuture<Schematic> read;
        try { read = CompletableFuture.supplyAsync(() -> Schematic.read(java.util.Base64.getDecoder().decode(base64), blocks, fixer, limit), PLANS); }
        catch (RuntimeException rejected) { read = CompletableFuture.failedFuture(rejected); }
        return read.whenComplete((plan, failure) -> { if (limited && owner != null) reading.remove(owner); })
            .thenCompose(plan -> schedule(call.scope.session, Long.MAX_VALUE, true, now -> {
                var body = body(now, call.body);
                var held = actions(call.body, body);
                held.requireScript(scriptId);
                requirePlanRoom(body, held, plan);
                return held.keep(plan);
            }));
    }

    /** Server thread: the body's agent state, or idle with no project before AgentService has loaded. */
    AgentState agentState(Mob mob) {
        if (mob == ticking) return tickingState;
        var owner = owner(mob);
        var states = owner == null ? null : ownerStates.get(owner);
        var state = states == null ? null : states.get(mob.getPersistentData().getString("too_many_agents_agent"));
        if (state == null) return new AgentState("", "idle", false, 0, null, "", false, BodySettings.Mode.SURVIVAL, "stand", "", new JsonObject());
        // An agent gets no more of the game than its owner has. Operators choose freely: with cheats on, that is the singleplayer player.
        var player = mob.getServer().getPlayerList().getPlayer(ownerId(mob));
        if (player == null) return state;
        var cap = BodySettings.cap(player.gameMode.getGameModeForPlayer(), player.gameMode.getPreviousGameModeForPlayer(), player.hasPermissions(2));
        return !state.mode().above(cap) ? state : new AgentState(state.projectId(), state.activity(), state.minecraftAccess(), state.finishedAt(),
            state.body(), state.threadId(), state.active(), cap, state.behavior(), state.follows(), state.behaviors());
    }

    /** Server thread: the box confining this body, its station's area, or null. */
    BodyBox box(Mob mob) {
        return box(mob.getServer(), mob.getPersistentData().getString("too_many_agents_agent"), mob.level().dimension().location().toString());
    }

    /** Server thread: an agent's station area when it is in this dimension, else null. Only stationed agents are confined. */
    static BodyBox box(MinecraftServer current, String agentId, String dimension) {
        var entry = StationIndex.get(current).occupiedBy(agentId);
        return entry != null && entry.dimension().equals(dimension) ? BodyBox.of(entry) : null;
    }

    /** Called on the server's EntityJoinLevelEvent, before a restored body can run ordinary AI. */
    void restoreBody(Entity entity) {
        if (!(entity instanceof Mob mob) || !(mob.level() instanceof ServerLevel level) || !AgentRules.isAgent(mob)) return;
        publishedWorld = new PublishedWorld(world(level.getServer()), worldSession.get());
        mob.setNoAi(true);
        mob.setCanPickUpLoot(false);
        mob.setTarget(null);
        mob.setPersistenceRequired();
        mob.setInvulnerable(true);
        playerFloors(mob);
        var locations = AgentLocations.get(level.getServer());
        locations.observe(mob);
        // It exists again, so it is no longer lost, and a later loss is told anew.
        if (locations.untold.contains(mob.getUUID())) {
            locations.untold(mob.getUUID(), false);
            if (host != null) host.toldLost.remove(mob.getUUID());
            guests.values().forEach(guest -> guest.toldLost.remove(mob.getUUID()));
        }
    }

    /** Called every ServerTick.Post. No references to live entities escape this method. */
    /** Agents with local records, and those whose bodies should still exist. */
    record BodyRecords(Set<String> retained, Set<String> known) {}

    void tick(MinecraftServer current) {
        if (server.get() != current || worldSession.get() == null) return;
        ScriptChunkChangeEvent.drainLight(current);
        // Every connected owner's records, null until loaded, and their agents' states: each guest's, and the host player's.
        var connected = new HashMap<UUID, Owner>(guests);
        var hostId = toomanyagents.stations.Stations.host(current);
        if (hostId != null && host != null) connected.put(hostId, host);
        var records = new HashMap<Owner, BodyRecords>();
        var byOwner = new HashMap<Owner, Map<String, AgentState>>();
        var players = new HashMap<Owner, UUID>();
        for (var entry : connected.entrySet()) {
            var owner = entry.getValue();
            byOwner.put(owner, owner.states.get());
            players.put(owner, entry.getKey());
            var ownerRecords = owner.records.get();
            if (ownerRecords != null) records.put(owner, ownerRecords);
        }
        ownerStates = byOwner;
        // What happened to the host's things while someone else hosted the world, told once their records are here, as a
        // returning guest is.
        if (hostId != null && host != null && records.containsKey(host) && !Objects.equals(hostToldNews, worldSession.get())) {
            hostToldNews = worldSession.get();
            var news = StationIndex.get(current).takeNews(hostId);
            if (!news.isEmpty()) host.news.accept(news);
        }
        var locations = AgentLocations.get(current);
        reconcile(current, locations, byOwner, players);
        // Every owner's own running threads: one guest's claims never hide another's.
        ScreenTools.activeThreads(current, byOwner.values().stream().flatMap(own -> own.values().stream()).filter(AgentState::active)
            .map(AgentState::threadId).filter(id -> !id.isBlank()).collect(java.util.stream.Collectors.toSet()));
        var sources = WorldSources.of(current);
        if (!sources.equals(worldSources)) {
            worldInfo = worldSnapshot(sources);
            worldSources = sources;
        }
        publishedWorld = new PublishedWorld(world(current), worldSession.get());
        drainActionStops();
        AgentEdits.tick(current);
        ScriptChunkChangeEvent.watched = actions.values().stream().anyMatch(AgentActions::scripted);
        var stations = StationIndex.get(current);
        stationCatalog(current);
        connected.forEach((id, owner) -> {
            if (records.get(owner) instanceof BodyRecords ownerRecords) stations.releaseOrphans(current, id, ownerRecords.retained());
        });
        if (!Objects.equals(cleanupSession,worldSession.get()) || failedBodyCleanup == null) {
            cleanupSession = worldSession.get();
            failedBodyCleanup = new HashSet<>();
        }
        var seen = new HashSet<Body>();
        var unowned = new HashMap<Owner, Integer>();
        String world = world(current);
        var chunks = RemoteChunks.get(current);
        var positions = new HashMap<String, JsonObject>();
        var levels = new HashMap<String, ServerLevel>();
        int radius = workingRadius(current);
        // Each owner's own states: a body's position is known, and its area kept loaded, only for the owner it was made for.
        byOwner.forEach((owner, own) -> own.forEach((agentId, state) -> {
            if (state.body() == null || !state.body().world().equals(world)) return;
            var id = UUID.fromString(state.body().entityUuid());
            var location = locations.entries.get(id);
            if (location == null || !location.world().equals(world) || !location.agent().equals(agentId) || !location.ownedBy(current, players.get(owner))) return;
            var level = levels.computeIfAbsent(location.dimension(),
                dimension -> current.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(dimension))));
            if (level == null) return;
            var entity = level.getEntity(id);
            positions.put(state.body().entityUuid(), position(location, entity));
            if (!state.minecraftAccess() || !state.active()) return;
            try {
                chunks.retain("body:" + state.body().entityUuid(), location.owner(), level,
                    entity == null ? location.center() : entity.blockPosition(), radius);
            } catch (RuntimeException capacity) {
                // Tool preparation reports the limit; existing owners keep their area until its grace period ends.
                // A body outside the world border has no area to keep.
            }
        }));
        bodyPositions = Map.copyOf(positions);
        // Without its owner's record, a body waits for the owner's confirmation before it is removed.
        records.forEach((owner, known) -> owner.making.removeIf(known.known()::contains));
        for (var level : current.getAllLevels()) {
            // Actions add/remove entities (fishing hooks, loot, orphaned bodies).
            // Snapshot bodies before running them; the live entity iterator is not mutation-safe.
            var bodies = new ArrayList<Mob>();
            for (var mob : tagged(level)) if (AgentRules.isAgent(mob) || adopt(current, mob, connected, records)) bodies.add(mob);
            for (var mob : bodies) {
                if (!mob.isAlive() || mob.isRemoved()) continue;
                // Its agent was removed while it was unloaded.
                if (locations.gone.contains(mob.getUUID())) {
                    try { removeBody(mob, current); locations.forgotten(mob.getUUID()); }
                    catch (RuntimeException failure) { LOG.warn("Could not remove agent body {}", mob.getStringUUID(), failure); }
                    continue;
                }
                // The host or an operator removed its player's agents while it was unloaded.
                if (locations.evicted.contains(mob.getUUID())) {
                    try { evict(mob, current); }
                    catch (RuntimeException failure) { LOG.warn("Could not remove agent body {}", mob.getStringUUID(), failure); }
                    continue;
                }
                if (mob instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon dragon) DragonBody.pose(dragon);
                // A body whose owner is offline, or whose records haven't loaded, waits frozen.
                var ownerId = ownerId(mob);
                var owner = ownerId == null ? null : connected.get(ownerId);
                var ownerRecords = owner == null ? null : records.get(owner);
                if (world.startsWith("unresolved:") || ownerRecords == null) { mob.setNoAi(true); mob.setInvulnerable(true); mob.setDeltaMovement(Vec3.ZERO); continue; }
                var saved = mob.getPersistentData();
                String agent = saved.getString("too_many_agents_agent");
                boolean making = owner.making.contains(agent);
                boolean copied = !saved.getString("too_many_agents_world").equals(world), known = making || ownerRecords.known().contains(agent);
                if (!copied && !known && !Objects.equals(owner.removeUnownedSession, worldSession.get())) {
                    unowned.merge(owner, 1, Integer::sum);
                    mob.setNoAi(true); mob.setDeltaMovement(Vec3.ZERO);
                    continue;
                }
                if (copied || !making && !ownerRecords.retained().contains(agent)) {
                    if (!failedBodyCleanup.contains(mob.getUUID())) {
                        // Records removed a known body while it was unloaded; it keeps its items like any removal.
                        try { removeBody(mob,current,known && !copied); }
                        catch (RuntimeException | LinkageError failure) {
                            failedBodyCleanup.add(mob.getUUID());
                            LOG.warn("Could not clean up orphaned agent body {}; not automatically retrying",mob.getStringUUID(),failure);
                        }
                    }
                    continue;
                }
                if (saved.getBoolean("too_many_agents_removing")) continue;
                locations.observe(mob);
                var body = new Body(mob.getStringUUID(), world, level.dimension().location().toString());
                owner.observed.accept(saved.getString("too_many_agents_agent"), body);
                seen.add(body);
                try {
                    // Worked out once for its whole tick: agentState answers this for it until the tick ends.
                    var state = agentState(mob);
                    ticking = mob;
                    tickingState = state;
                    mob.setNoAi(true);
                    // Vanilla's flag also keeps hostile mobs from targeting bodies that can't be hurt.
                    mob.setInvulnerable(!mortal(mob));
                    var physical = actions.get(body);
                    if (physical != null && physical.busy()) {
                        try { chunks.retain("body:" + mob.getStringUUID(), saved.getString(OWNER), level, mob.blockPosition(), workingRadius(current)); }
                        catch (RuntimeException capacity) { /* The current area remains held until its grace period ends. */ }
                    }
                    if (!paused.getAsBoolean() && level.isPositionEntityTicking(mob.blockPosition())) {
                        var controller = actions(body,mob);
                        // Just after its owner joins or makes it, its agent's state may not have arrived: it waits a little, keeping its script.
                        if (!byOwner.get(owner).containsKey(agent)) {
                            if (controller.awaitsState(current.getTickCount())) { mob.setDeltaMovement(Vec3.ZERO); continue; }
                        } else controller.stateKnown();
                        drainActionStops();
                        boolean wasBusy = controller.busy();
                        // Only a finished turn read after the latest physical work ends the hold.
                        if (state.finishedAt() > controller.heldSince()) controller.releaseBehavior();
                        AgentEdits.as(controller.hands, state.active(), () -> controller.tick(state.minecraftAccess()));
                        if (!wasBusy && !controller.drivesBody()) idle(current,mob,controller);
                        cacheBody(body,mob);
                    }
                } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                    // One body's failure stops only that body; the stack has unwound to here, so the tick goes on.
                    mob.setNoAi(true);
                    actions(body,mob).ambient.failed = true;
                    mob.setDeltaMovement(Vec3.ZERO);
                    LOG.warn("Movement stopped for agent body {}", mob.getStringUUID(), failure);
                    var player = ownerId == null ? null : current.getPlayerList().getPlayer(ownerId);
                    if (player != null) player.sendSystemMessage(Component.literal("Movement stopped for "
                        + mob.getName().getString() + ": its movement controller failed. See the game log."));
                } finally {
                    ticking = null;
                    tickingState = null;
                }
            }
        }
        for (var owner : connected.values()) owner.unowned = unowned.getOrDefault(owner, 0);
        var unloaded = actions.keySet().stream().filter(ref -> !seen.contains(ref)).toList();
        for (var ref : unloaded) {
            var controller = drop(ref);
            var mob = controller.mob;
            // A dead body in its original world can publish one final state.
            // Unloading, discard and cross-dimension replacement are not death.
            if (mob.isDeadOrDying() && mob.getStringUUID().equals(ref.entityUuid())
                && ref.world().equals(world) && mob.level() instanceof ServerLevel level
                && level.getServer() == current && level.dimension().location().toString().equals(ref.dimension())
                && (mob.getRemovalReason() == null || mob.getRemovalReason() == Entity.RemovalReason.KILLED)
                && (level.getEntity(mob.getUUID()) == mob || mob.getRemovalReason() == Entity.RemovalReason.KILLED
                    && level.getEntity(mob.getUUID()) == null))
                controller.closeAfterDeath(worldSession.get());
            else controller.close("body_unloaded");
            bodySnapshots.remove(ref);
        }
        drainTools(current);
    }

    /**
     * Server thread: a body of the world's owner saved before bodies were recorded here, which their records still know, is
     * recorded now, so it stays an agent's and can be recovered: one whose agent they keep, only when its state names this
     * very body; one they don't keep, to be removed with its items, as it was then. A mob given an agent's tags by hand
     * can't take a body's place, since it can't have that body's UUID.
     */
    private boolean adopt(MinecraftServer current, Mob mob, Map<UUID, Owner> connected, Map<Owner, BodyRecords> records) {
        var data = mob.getPersistentData();
        String agent = data.getString("too_many_agents_agent");
        if (agent.isBlank() || data.contains(OWNER) || !data.getString("too_many_agents_world").equals(world(current))) return false;
        var locations = AgentLocations.get(current);
        var worldOwner = WorldState.owner(current);
        var owner = worldOwner == null ? null : connected.get(worldOwner);
        var known = owner == null ? null : records.get(owner);
        if (known == null || !known.known().contains(agent) || locations.entries.containsKey(mob.getUUID())) return false;
        var state = owner.states.get().get(agent);
        if (known.retained().contains(agent) && (state == null || state.body() == null || !state.body().entityUuid().equals(mob.getStringUUID())))
            return false;
        locations.observe(mob);
        restoreBody(mob);
        return true;
    }

    /**
     * Server thread: what owners' agents name that the world knows otherwise. A lost body's owner is told once per
     * connection while their agents name it (see bodyLeft); a body the world last saw in another dimension is reported there,
     * so an owner who missed that while away doesn't keep the old one.
     */
    private void reconcile(MinecraftServer current, AgentLocations locations, Map<Owner, Map<String, AgentState>> byOwner, Map<Owner, UUID> players) {
        byOwner.forEach((owner, own) -> own.forEach((agentId, state) -> {
            var body = state.body();
            var id = body == null ? null : UUID.fromString(body.entityUuid());
            var location = id == null ? null : locations.entries.get(id);
            if (location == null || !location.agent().equals(agentId) || !location.ownedBy(current, players.get(owner)) || !location.world().equals(body.world())) return;
            if (locations.untold.contains(id)) { if (owner.toldLost.add(id)) owner.lost.accept(body, died(body)); }
            else if (!location.dimension().equals(body.dimension()) && !locations.stored.contains(id))
                owner.observed.accept(agentId, new Body(body.entityUuid(), body.world(), location.dimension()));
        }));
    }

    /** Physical actions take precedence; otherwise run the current activity's behavior. */
    private void idle(MinecraftServer current, Mob mob, AgentActions controller) {
        if (controller.ambient.failed) { stopFollowingMotion(mob); return; }
        try {
            // A stationed agent behaves as its station says; others as their own settings say.
            var station = StationIndex.get(current).occupiedBy(mob.getPersistentData().getString("too_many_agents_agent"));
            boolean worldAgent = agentState(mob).minecraftAccess();
            if (worldAgent && controller.behaviorHeld()) { stopFollowingMotion(mob); return; }
            JsonElement behavior = worldAgent ? JsonState.object("type",agentState(mob).behavior())
                : (station != null ? station.station().behaviors() : agentState(mob).behaviors()).get(agentState(mob).activity());
            boolean follows = behavior instanceof JsonObject b && "follow".equals(b.has("type") ? b.get("type").getAsString() : "");
            // Following leaves the station.
            var box = worldAgent || follows ? null : box(mob);
            if (controller.ambient.returnInside(box)) return;
            // A body follows only its owner, whoever else its settings name: following would carry it into others' places.
            var id = ownerId(mob);
            var player = id == null ? null : current.getPlayerList().getPlayer(id);
            controller.ambient.tick(box, behavior, player);
        } catch (RuntimeException | LinkageError | StackOverflowError failure) {
            // Behaviors are cosmetic: stop them for this body rather than failing every tick.
            controller.ambient.failed = true;
            stopFollowingMotion(mob);
            LOG.warn("Behaviors stopped for agent body {}", mob.getStringUUID(), failure);
        }
    }

    static void follow(Mob mob, BodyBox box, ServerPlayer owner) {
        var current = mob.getServer();
        if (owner == null || !owner.isAlive() || owner.isSpectator() || owner.level() != mob.level()
            || mob.isPassenger() || mob.isVehicle() || mob.isLeashed()) {
            stopFollowingMotion(mob);
            travelFollowingBody(mob, box);
            return;
        }
        var level = (ServerLevel) mob.level();
        // A confined body follows to the spot in its box nearest the player and waits there.
        boolean confined = box != null && !box.holds(owner.position());
        var goal = confined ? inside(mob, box, owner.position()) : owner.position();
        // Like pets, catch up from twelve blocks away without needing a navigable route.
        if (mob.position().distanceToSqr(goal) >= 12 * 12 && current.getTickCount() % 10 == 0
            && teleportNear(mob, BlockPos.containing(goal), box)) return;
        if (mob.position().distanceToSqr(goal) > 64 * 64) {
            stopFollowingMotion(mob);
            return;
        }
        // Leave room for the next physics step and never navigate into an unloaded chunk.
        if (!loaded(level, mob.getBoundingBox().inflate(2)) || !level.hasChunkAt(BlockPos.containing(goal))) {
            stopFollowingMotion(mob);
            return;
        }
        var navigation = mob.getNavigation();
        mob.getLookControl().setLookAt(owner, 30, 30);
        // The further behind, the faster: a walking player is kept within about five blocks, a sprinting one within seven.
        double speed = 1 + Math.clamp((Math.sqrt(mob.position().distanceToSqr(goal)) - 3) / 2.5, 0, 1.4);
        if (mob.distanceToSqr(owner) <= 9 || confined && mob.position().distanceToSqr(goal) <= 1) {
            stopFollowingMotion(mob);
            mob.getLookControl().tick();
            travelFollowingBody(mob, box);
            return;
        }
        if (mob.tickCount % 10 == 0) {
            // Vanilla PathNavigationRegion uses getChunkNow, so pathfinding never loads chunks.
            var path = confined ? navigation.createPath(BlockPos.containing(goal), 0) : navigation.createPath(owner, 1);
            if (path == null || !staysInside(path, box) || !navigation.moveTo(path, speed)) stopFollowingMotion(mob);
        }
        navigation.setSpeedModifier(speed);
        var path = navigation.getPath();
        if (path != null && !path.isDone() && !level.hasChunkAt(path.getNextNodePos())) {
            stopFollowingMotion(mob);
            return;
        }
        steer(mob);
        travelFollowingBody(mob, box);
    }

    private static boolean teleportNear(Mob mob, BlockPos center, BodyBox confined) {
        var level = (ServerLevel) mob.level();
        var random = mob.getRandom();
        for (int attempt = 0; attempt < 10; attempt++) {
            int dx = random.nextIntBetweenInclusive(-3, 3), dz = random.nextIntBetweenInclusive(-3, 3);
            if (Math.abs(dx) < 2 && Math.abs(dz) < 2) continue;
            var pos = center.offset(dx, random.nextIntBetweenInclusive(-1, 1), dz);
            if (confined != null && !confined.holdsFeet(pos)) continue;
            var target = Vec3.atBottomCenterOf(pos);
            var box = mob.getBoundingBox().move(target.subtract(mob.position()));
            if (!loaded(level, box.inflate(1)) || !level.getWorldBorder().isWithinBounds(box)
                || box.minY < level.getMinBuildHeight() || box.maxY > level.getMaxBuildHeight()) continue;
            if (net.minecraft.world.level.pathfinder.WalkNodeEvaluator.getPathTypeStatic(mob, pos)
                != net.minecraft.world.level.pathfinder.PathType.WALKABLE) continue;
            if (!(mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.FlyingPathNavigation)
                && level.getBlockState(pos.below()).getBlock() instanceof net.minecraft.world.level.block.LeavesBlock) continue;
            if (!level.noCollision(mob, box) || level.containsAnyLiquid(box)
                || !level.getEntities(mob, box, Entity::isAlive).isEmpty()) continue;
            stopFollowingMotion(mob);
            mob.moveTo(target.x, target.y, target.z, mob.getYRot(), mob.getXRot());
            mob.setDeltaMovement(Vec3.ZERO);
            mob.fallDistance = 0;
            mob.setOnGround(true);
            return true;
        }
        return false;
    }

    /** Move a body one physics step. The step is undone if it would leave its box, or move further out of it. */
    static void travelFollowingBody(Mob mob, BodyBox box) {
        if (mob.isPassenger() || mob.isSleeping()) return; // Native riding/sleep owns its position.
        // A dragon has no block collision (noPhysics), so travel's gravity would sink it through the world; without AI it hovers.
        if (mob instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon) return;
        var before = mob.position();
        // NoAI disables physics as well as goals. Enable only travel(), never a mob/brain AI tick.
        mob.setNoAi(false);
        try {
            mob.travel(new Vec3(mob.xxa, mob.yya, mob.zza));
        } finally {
            mob.setNoAi(true);
        }
        if (box != null && outside(box, mob.position()) > outside(box, before) + 0.001) {
            mob.setPos(before);
            mob.setDeltaMovement(0, mob.getDeltaMovement().y, 0);
            mob.getNavigation().stop();
        }
    }

    /** How far a body position is outside its box, ignoring depth below it so the body can still fall. */
    private static double outside(BodyBox box, Vec3 position) {
        var inside = box.clamp(position);
        return Math.hypot(Math.hypot(position.x - inside.x, position.z - inside.z), Math.max(0, position.y - inside.y));
    }

    /** The target itself if a body there would be inside the box, else the nearest standing spot inside it. */
    static Vec3 inside(Mob mob, BodyBox box, Vec3 target) {
        if (box == null || box.holds(target)) return target;
        var spot = box.clamp(BlockPos.containing(target));
        for (int dy : new int[]{0, -1, 1, -2, 2, -3, 3}) {
            var pos = spot.offset(0, dy, 0);
            if (box.holdsFeet(pos) && mob.level().hasChunkAt(pos) && net.minecraft.world.level.pathfinder.WalkNodeEvaluator.getPathTypeStatic(mob, pos)
                == net.minecraft.world.level.pathfinder.PathType.WALKABLE) return Vec3.atBottomCenterOf(pos);
        }
        return Vec3.atBottomCenterOf(spot);
    }

    /** Whether a path, once inside the box, never leaves it. A path may start outside to return a body. */
    static boolean staysInside(net.minecraft.world.level.pathfinder.Path path, BodyBox box) {
        if (box == null) return true;
        boolean entered = false;
        for (int i = 0; i < path.getNodeCount(); i++) {
            boolean in = box.holdsFeet(path.getNodePos(i));
            if (entered && !in) return false;
            entered |= in;
        }
        return true;
    }

    /** Advance navigation and the movement controls, in the order of a vanilla AI tick. */
    static void steer(Mob mob) {
        mob.getNavigation().tick();
        // Rabbits only move by hopping, which their own AI step starts.
        if (mob instanceof Rabbit rabbit) rabbit.customServerAiStep();
        // Slimes hop the way their move control is turned, not toward where it wants to go.
        if (mob.getMoveControl() instanceof net.minecraft.world.entity.monster.Slime.SlimeMoveControl hop && hop.hasWanted())
            hop.setDirection((float) (Math.toDegrees(Math.atan2(hop.getWantedZ() - mob.getZ(), hop.getWantedX() - mob.getX())) - 90), false);
        // Walking bodies float up in deep water and lava, as most species' own AI makes them.
        if (mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.GroundPathNavigation
            && (mob.isInWater() && mob.getFluidHeight(net.minecraft.tags.FluidTags.WATER) > mob.getFluidJumpThreshold() || mob.isInLava()))
            mob.getJumpControl().jump();
        mob.getMoveControl().tick(); mob.getLookControl().tick(); mob.getJumpControl().tick();
    }

    static void stopFollowingMotion(Mob mob) {
        mob.stopInPlace();
        mob.getMoveControl().setWantedPosition(mob.getX(), mob.getY(), mob.getZ(), 0);
        mob.getJumpControl().tick();
        mob.setJumping(false);
        mob.setDeltaMovement(0, mob.getDeltaMovement().y, 0);
    }

    /** Drop belongings, then save the empty body for restoration after an archive. */
    public CompletableFuture<String> saveBody(Body ref, String session) {
        return prepareBody(ref, session, null, Long.MAX_VALUE, 0).thenCompose(ready -> schedule(session, current -> {
            var mob = body(current, ref);
            var controller = actions(ref, mob);
            // Minecraft doesn't save a rider, and saves a vehicle with its riders, so the body goes alone.
            mob.stopRiding();
            mob.ejectPassengers();
            // Freeze the body while its snapshot is written, including across a failed disk save.
            mob.getPersistentData().putBoolean("too_many_agents_removing", true);
            stopFollowingMotion(mob);
            drop(ref);
            controller.close("thread_archived");
            dropInventory(mob, controller.hands);
            var tag = new net.minecraft.nbt.CompoundTag();
            if (!mob.save(tag)) {
                // Nothing was stored, so the body stays in the world, unfrozen.
                mob.getPersistentData().remove("too_many_agents_removing");
                throw error("body_save_failed");
            }
            // Minecraft never upgrades this snapshot, so this lets a later port upgrade it itself.
            tag.putInt("DataVersion", net.minecraft.SharedConstants.getCurrentVersion().getDataVersion().getVersion());
            return tag.toString();
        }));
    }

    public CompletableFuture<Void> suspendBody(Body ref, String saved, String session) {
        var actor = actor();
        return schedule(session, current -> {
            // Nothing is loaded for this: a body that isn't loaded stays where it is, frozen by its removing mark.
            var entity = savedBodyLevel(current, ref).getEntity(UUID.fromString(ref.entityUuid()));
            if (entity == null) return null;
            requireBody(entity, actor);
            var controller = drop(ref);
            if (controller != null) controller.close("thread_archived");
            entity.getPersistentData().putBoolean("too_many_agents_removing", true);
            entity.discard();
            bodySnapshots.remove(ref);
            // Kept on its owner's computer now: it no longer counts toward their bodies here, and may come back once.
            AgentLocations.get(current).stored(entity.getUUID(), true);
            return null;
        });
    }

    /** The body the agent has now: the stored one, or a fresh one when this world no longer records it. */
    public CompletableFuture<Body> restoreSavedBody(Body ref, String saved, String session) {
        var actor = actor();
        CompoundTag tag;
        try { tag = net.minecraft.nbt.TagParser.parseTag(saved); }
        catch (CommandSyntaxException failure) { return CompletableFuture.failedFuture(error("invalid_saved_body")); }
        var position = tag.getList("Pos", net.minecraft.nbt.Tag.TAG_DOUBLE);
        var at = BlockPos.containing(position.getDouble(0), position.getDouble(1), position.getDouble(2));
        // A guest's area loads as any other their agents need, in their share, never at once on the server thread. The
        // host's loads at once, as in singleplayer: while the game is paused too, and outside the world border.
        return schedule(session, current -> guest(actor) ? RemoteChunks.get(current).prepare(savedBodyLevel(current, ref), at, 0, ownerKey(actor),
            () -> server.get() == current && session.equals(worldSession.get())) : CompletableFuture.<Void>completedFuture(null))
            .thenCompose(Function.identity()).thenCompose(ready -> schedule(session, current -> {
            var level = savedBodyLevel(current, ref);
            if (!guest(actor)) level.getChunk(at);
            var id = UUID.fromString(ref.entityUuid());
            var locations = AgentLocations.get(current);
            var existing = level.getEntity(id);
            if (existing instanceof Mob mob) {
                requireBody(mob, actor);
                mob.getPersistentData().remove("too_many_agents_removing");
                locations.stored(id, false);
                cacheBody(ref,mob);
                return ref;
            }
            // One body per agent: never a copy of one loaded anywhere, one still in the world, or one last seen in another dimension.
            boolean loaded = false;
            for (var other : current.getAllLevels()) loaded |= other.getEntity(id) != null;
            var location = locations.entries.get(id);
            if (loaded || location != null && (!locations.stored.contains(id) || !location.dimension().equals(ref.dimension())
                || !location.ownedBy(current, actor))) throw error("body_exists_elsewhere");
            // A guest's stored body comes back once, as this world recorded it; one forgotten since gives its agent a fresh body,
            // named and shaped as the saved one, which this world signed. The host restores its own as saved, whether stored before
            // these records or forgotten since: it is their world, and nothing of a guest's is trusted for it.
            if (location == null && guest(actor)) {
                if (!(net.minecraft.world.entity.EntityType.create(tag, level).orElse(null) instanceof Mob old) || !old.getUUID().equals(id))
                    throw error("invalid_saved_body");
                return freshBody(current, actor, old.getPersistentData().getString("too_many_agents_agent"), old.getName().getString(),
                    BuiltInRegistries.ENTITY_TYPE.getKey(old.getType()).toString());
            }
            requireRoom(current, actor);
            var entity = net.minecraft.world.entity.EntityType.loadEntityRecursive(tag, level, Function.identity());
            if (!(entity instanceof Mob mob) || !mob.getUUID().equals(id)) throw error("invalid_saved_body");
            mob.getPersistentData().remove("too_many_agents_removing");
            mob.getPersistentData().putString("too_many_agents_world",world(current));
            tag(mob, actor);
            if (!addBody(level, mob)) throw error("body_restore_rejected");
            locations.stored(id, false);
            locations.evicted(id, false);
            restoreBody(mob); cacheBody(ref,mob);
            return ref;
        }));
    }

    /** Tags a body with its owner, as ownerKey records them: the world's owner's carries none, so it is theirs wherever the world goes. */
    private void tag(Mob mob, UUID owner) {
        String key = ownerKey(owner);
        if (key.isEmpty()) mob.getPersistentData().remove(OWNER);
        else mob.getPersistentData().putString(OWNER, key);
    }

    /** The entity must be an agent body of the acting player's. */
    private void requireBody(Entity entity, UUID actor) {
        if (!(entity instanceof Mob body) || !AgentRules.isAgent(body) || !Objects.equals(actor, ownerId(entity)) || actor == null) throw error("entity_is_not_your_agent_body");
    }

    private ServerLevel savedBodyLevel(MinecraftServer current, Body ref) {
        if (!worldMatches(ref.world(),world(current))) throw error("body_world_mismatch");
        var level = current.getLevel(ResourceKey.create(Registries.DIMENSION,ResourceLocation.parse(ref.dimension())));
        if (level == null) throw error("body_dimension_unavailable");
        return level;
    }

    /** Remove a loaded agent body, retaining every remaining inventory stack as a world item. */
    public CompletableFuture<Void> removeAgent(Body ref, String expectedSession, String agentId, boolean knownRemoved) {
        AgentEdits.forget(agentId);
        var actor = actor();
        var ready = knownRemoved ? CompletableFuture.<Void>completedFuture(null) : prepareBody(ref, expectedSession, null, Long.MAX_VALUE, 0);
        return ready.thenCompose(ignored -> schedule(expectedSession, current -> {
            if (ref == null || !worldMatches(ref.world(), world(current))) throw error("body_world_mismatch");
            var bodies = new ArrayList<Mob>();
            for (var level : current.getAllLevels()) for (var mob : tagged(level)) {
                if (!mob.isRemoved() && AgentRules.isAgent(mob)
                    && agentId.equals(mob.getPersistentData().getString("too_many_agents_agent"))
                    && actor != null && actor.equals(ownerId(mob))
                    && (mob.getPersistentData().getString("too_many_agents_world").isBlank()
                        || worldMatches(mob.getPersistentData().getString("too_many_agents_world"),world(current)))) bodies.add(mob);
            }
            if (bodies.isEmpty() && !knownRemoved) throw error("body_missing_or_unloaded");
            for (var mob : bodies) removeBody(mob, current);
            // A body already gone, or kept on its owner's computer, is forgotten with its agent.
            AgentLocations.get(current).forget(agentId, actor);
            return null;
        }));
    }

    private void removeBody(Mob mob, MinecraftServer current) { removeBody(mob,current,true); }

    private void removeBody(Mob mob, MinecraftServer current, boolean dropItems) {
        var ref = new Body(mob.getStringUUID(), world(current), mob.level().dimension().location().toString());
        var controller = actions(ref, mob);
        mob.getPersistentData().putBoolean("too_many_agents_removing", true);
        stopFollowingMotion(mob);
        drop(ref);
        bodySnapshots.remove(ref);
        controller.close("agent_removed");
        if (dropItems) dropInventory(mob, controller.hands);
        AgentLocations.get(current).remove(mob.getUUID());
        RemoteChunks.get(current).release("body:" + mob.getStringUUID());
        // Its station is free again, even when its owner never learned of the body.
        release(current, ownerId(mob), mob.getPersistentData().getString("too_many_agents_agent"), false);
        mob.discard();
        if (!mob.isRemoved()) throw error("body_removal_not_confirmed");
    }

    /**
     * Removes a body for the host or an operator while its owner is away: it drops what it carried and frees its station,
     * and its owner is told it is lost, so its agent comes back beside them when they next open its chat.
     */
    private void evict(Mob mob, MinecraftServer current) {
        var locations = AgentLocations.get(current);
        var location = locations.entries.get(mob.getUUID());
        locations.evicted(mob.getUUID(), false);
        removeBody(mob, current, true);
        if (location != null) locations.keep(mob.getUUID(), location);
        locations.untold(mob.getUUID(), true);
    }

    /** /agents remove-player: the host or an operator clears an absent player's agents from the world. */
    void registerCommands(net.neoforged.neoforge.event.RegisterCommandsEvent event) {
        event.getDispatcher().register(net.minecraft.commands.Commands.literal("agents")
            .requires(source -> source.hasPermission(2)
                || source.getPlayer() != null && toomanyagents.stations.Stations.isHost(source.getServer(), source.getPlayer().getUUID()))
            .then(net.minecraft.commands.Commands.literal("remove-player")
                .then(net.minecraft.commands.Commands.argument("name", com.mojang.brigadier.arguments.StringArgumentType.word()).executes(context -> {
                    var source = context.getSource();
                    try {
                        // Who did it, as its player is told on return: a player by name, else the server's console.
                        String by = source.getPlayer() != null ? source.getPlayer().getGameProfile().getName() : "an operator";
                        String done = removePlayer(source.getServer(), com.mojang.brigadier.arguments.StringArgumentType.getString(context, "name"), by);
                        source.sendSuccess(() -> Component.literal(done), true);
                        return 1;
                    } catch (IllegalStateException refused) {
                        source.sendFailure(Component.literal(refused.getMessage()));
                        return 0;
                    }
                }))));
    }

    /** Server thread: removes an absent player's agents' bodies, now or as each loads, and frees their stations. */
    private String removePlayer(MinecraftServer current, String name, String by) {
        if (current.getPlayerList().getPlayerByName(name) != null) throw error(name + " is here, and can remove their own agents.");
        // An offline-mode server makes up an id for any name, so a player is known here only by what their agents left.
        var profile = current.getProfileCache() == null ? null : current.getProfileCache().get(name).orElse(null);
        UUID id = profile != null ? profile.getId() : null;
        if (id == null) try { id = UUID.fromString(name); } catch (IllegalArgumentException unknown) { /* No such player. */ }
        String nobody = "No player called " + name + " has agents here.";
        if (id == null) throw error(nobody);
        if (toomanyagents.stations.Stations.isHost(current, id)) throw error("That is this world's host.");
        var player = id;
        var locations = AgentLocations.get(current);
        var stations = StationIndex.get(current);
        var owned = stations.entries().stream().filter(entry -> player.equals(toomanyagents.stations.Stations.owner(current, stations.owner(entry.station().id())))).toList();
        if (owned.isEmpty() && locations.entries.values().stream().noneMatch(location -> location.ownedBy(current, player))) throw error(nobody);
        // Each agent whose body goes is told when its player returns, and so is the player.
        var agents = new java.util.LinkedHashSet<String>();
        int now = 0, later = 0, freed = 0;
        for (var level : current.getAllLevels()) {
            var bodies = new ArrayList<Mob>();
            for (var mob : tagged(level))
                if (AgentRules.isAgent(mob) && player.equals(ownerId(mob))) bodies.add(mob);
            for (var mob : bodies) { agents.add(mob.getPersistentData().getString("too_many_agents_agent")); evict(mob, current); now++; }
        }
        // Bodies kept on the player's computer may still come back; one that turns out to be in the world goes when it loads.
        for (var entry : List.copyOf(locations.entries.entrySet()))
            if (entry.getValue().ownedBy(current, player) && !locations.untold.contains(entry.getKey())) {
                locations.evicted(entry.getKey(), true);
                if (!locations.stored.contains(entry.getKey())) { later++; agents.add(entry.getValue().agent()); }
            }
        for (var entry : owned)
            if (entry.station().occupied()) {
                stations.setOccupant(current, entry.station().id(), "");
                freed++;
            }
        String who = profile != null ? profile.getName() : name;
        if (now + later + freed > 0) {
            stations.tell(player, new StationIndex.News("", toomanyagents.stations.Stations.atStart(by) + " removed your agents from this world while you were away"
                + (freed > 0 ? ", and freed their stations" : "") + ". Each comes back beside you when you open its chat.", ""));
            var stationed = owned.stream().map(entry -> entry.station().agentId()).collect(java.util.stream.Collectors.toSet());
            for (var agent : agents) stations.tell(player, new StationIndex.News(agent, "", "While your player was away, " + by
                + " removed your body from this world" + (stationed.contains(agent) ? " and freed your station" : "")
                + ". You come back beside your player when they next open your chat."));
        }
        return "Removed " + now + " of " + who + "'s agent bodies" + (later > 0 ? ", and " + later + " more as their areas next load" : "")
            + (freed > 0 ? ". Freed " + freed + (freed == 1 ? " station" : " stations") : "")
            + ". Their agents come back beside them when they return and open their chats.";
    }

    private void dropInventory(Mob mob, AgentHands hands) {
        var inventory = hands.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            var drop = new net.minecraft.world.entity.item.ItemEntity(mob.level(), mob.getX(), mob.getY() + 0.25, mob.getZ(), stack.copy());
            drop.setDefaultPickUpDelay();
            if (!((ServerLevel) mob.level()).addFreshEntity(drop)) throw error("inventory_drop_rejected_retry_removal");
            inventory.setItem(slot, net.minecraft.world.item.ItemStack.EMPTY);
            hands.save();
        }
    }

    /** Roll back a newly created body when agent creation fails. */
    CompletableFuture<Void> remove(Body body, String expectedSession) {
        return schedule(expectedSession, current -> {
            var controller = drop(body);
            if (controller != null) controller.close("body_removed");
            bodySnapshots.remove(body);
            body(current, body).discard();
            return null;
        });
    }

    private <T> CompletableFuture<T> schedule(String expectedSession, Function<MinecraftServer, T> work) {
        return schedule(expectedSession,Long.MAX_VALUE,work);
    }

    private <T> CompletableFuture<T> schedule(String expectedSession, long expiresAt, Function<MinecraftServer, T> work) {
        return schedule(expectedSession, expiresAt, false, work);
    }

    /** Screens and read-only metadata remain available while paused; physical actions wait for the game. */
    private <T> CompletableFuture<T> schedule(String expectedSession, long expiresAt, boolean whilePaused, Function<MinecraftServer, T> work) {
        var current = server.get();
        if (current == null || expectedSession == null || !expectedSession.equals(worldSession.get())) {
            return CompletableFuture.failedFuture(error("world_session_changed"));
        }
        // Physical work waits for the game; its expiry is in game time, so the wait costs nothing.
        if (!whilePaused && paused.getAsBoolean()) return resumed.thenCompose(ignored -> schedule(expectedSession, expiresAt, false, work));
        var result = new CompletableFuture<T>();
        var state = new AtomicReference<>("queued");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(QUEUE_SECONDS);
        // Expiration only cancels work that has not started. Running mutations never receive a false timeout.
        CompletableFuture.delayedExecutor(QUEUE_SECONDS, TimeUnit.SECONDS).execute(() -> {
            if (state.compareAndSet("queued", "expired")) result.completeExceptionally(error("expired_before_execution"));
        });
        try {
            current.execute(() -> {
                if (!state.compareAndSet("queued", "running")) return;
                if (result.isCancelled()) return;
                try {
                    if (System.nanoTime() > deadline || expired(expiresAt)) throw error("expired_before_execution");
                    if (server.get() != current || !expectedSession.equals(worldSession.get())) throw error("world_session_changed");
                    if (!whilePaused && paused.getAsBoolean()) {
                        // Paused after queueing: nothing ran, so wait for the game again.
                        resumed.thenCompose(ignored -> schedule(expectedSession, expiresAt, false, work)).whenComplete((value, failure) -> {
                            if (failure != null) result.completeExceptionally(failure);
                            else result.complete(value);
                        });
                        return;
                    }
                    result.complete(work.apply(current));
                } catch (Exception | LinkageError exception) {
                    result.completeExceptionally(exception);
                }
            });
        } catch (RuntimeException exception) {
            state.set("rejected");
            result.completeExceptionally(exception);
        }
        return result;
    }

    private static String world(MinecraftServer server) {
        return WorldState.get(server).activeId();
    }

    private static ServerPlayer player(MinecraftServer server, UUID id) {
        var player = id == null ? null : server.getPlayerList().getPlayer(id);
        if (player == null) throw error("local_player_unavailable");
        return player;
    }

    private static Mob body(MinecraftServer server, Body body) { return body(server, body, false); }

    private static Mob body(MinecraftServer server, Body body, boolean allowRemoving) {
        if (body == null || !Objects.equals(body.world(), world(server))) throw error("body_world_mismatch");
        var id = ResourceLocation.tryParse(body.dimension());
        if (id == null) throw error("invalid_body_dimension");
        var level = server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        if (level == null) throw error("body_dimension_unavailable");
        var entity = level.getEntity(UUID.fromString(body.entityUuid()));
        if (!(entity instanceof Mob mob) || !mob.isAlive() || mob.isRemoved()) throw ScriptRequestRejection.bodyUnavailable();
        if (!AgentRules.isAgent(mob)) throw error("entity_is_not_an_agent_body");
        if (!allowRemoving && mob.getPersistentData().getBoolean("too_many_agents_removing")) throw error("agent_body_removal_pending");
        return mob;
    }

    private static boolean operator(MinecraftServer server, String owner) {
        try { return toomanyagents.stations.Stations.operates(server, UUID.fromString(owner)); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    static void placeNear(ServerLevel level, Entity anchor, BlockPos target, Mob mob, BodyBox confined) {
        // Another player's body appears only where its player, its parent or its rod's landing can see: never through a wall.
        String owner = mob.getPersistentData().getString(OWNER);
        boolean limited = confined == null && !owner.isBlank() && level.getServer().isPublished() && !operator(level.getServer(), owner);
        if (!(limited ? SpawnSpot.find(level, anchor, target, mob, null, true) : SpawnSpot.find(level, anchor, target, mob, confined)))
            throw error((confined != null ? "no_clear_spawn_space_in_station_area" : target != null ? "no_clear_spawn_space_near_target"
                : anchor instanceof ServerPlayer ? "no_clear_spawn_space_near_player" : "no_clear_spawn_space_near_agent")
                + (limited ? ": in a world your player joined, a body appears only where it can be seen from, never behind a wall" : ""));
    }

    private static boolean loaded(ServerLevel level, AABB box) {
        return level.hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ));
    }

    /** A body sees what a vanilla client would track: each type's tracking range, within the working distance. */
    private static boolean observes(Mob mob, Entity entity) {
        if (entity.level() != mob.level()) return false;
        double range = Math.min(mob.getServer().getScaledTrackingDistance(entity.getType().clientTrackingRange() * 16), workingRadius(mob.getServer()));
        return entity.position().subtract(mob.position()).horizontalDistanceSqr() <= range * range;
    }

    private JsonObject observe(MinecraftServer current, Mob mob) {
        int radius = workingRadius(current);
        var result = new JsonObject();
        result.addProperty("session", worldSession.get());
        result.addProperty("world", world(current));
        result.addProperty("dimension", mob.level().dimension().location().toString());
        result.addProperty("tick", current.getTickCount());
        result.addProperty("timeOfDay", mob.level().getDayTime());
        result.add("body", Observations.entity(mob));
        // The body's owner, under the name scripts know.
        var owner = player(current, ownerId(mob));
        result.add("localPlayer", Observations.entity(owner));
        result.addProperty("localPlayerDimension", owner.level().dimension().location().toString());
        result.addProperty("radius", radius);
        var nearby = mob.level().getEntities(mob, mob.getBoundingBox().inflate(radius, mob.level().getHeight(), radius), entity -> entity.isAlive() && !(entity instanceof PartEntity<?>) && observes(mob, entity));
        nearby.sort(Comparator.comparingDouble(mob::distanceToSqr));
        var entities = new JsonArray();
        nearby.stream().limit(ENTITY_LIMIT).forEach(entity -> entities.add(Observations.entity(entity)));
        result.add("entities", entities);
        result.addProperty("entitiesTruncated", nearby.size() > ENTITY_LIMIT);
        var from = mob.getEyePosition();
        var to = from.add(mob.getLookAngle().scale(LOOK_DISTANCE));
        var target = new JsonObject();
        if (!loaded((ServerLevel) mob.level(), new AABB(from, to))) {
            target.addProperty("kind", "unloaded");
        } else {
            var hit = mob.level().clip(new ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mob));
            if (hit.getType() == HitResult.Type.BLOCK) {
                target.addProperty("kind", "block");
                target.add("position", Observations.coordinates(hit.getBlockPos().getX(), hit.getBlockPos().getY(), hit.getBlockPos().getZ()));
                target.addProperty("block", BuiltInRegistries.BLOCK.getKey(mob.level().getBlockState(hit.getBlockPos()).getBlock()).toString());
                target.addProperty("face", hit.getDirection().getName());
            } else target.addProperty("kind", "miss");
        }
        result.add("bodyLookTarget", target);
        return result;
    }

    static JsonObject chatRecord(ServerLevel level, Component message, String position, UUID sender) {
        var result = new JsonObject();
        result.add("message", net.minecraft.network.chat.ComponentSerialization.CODEC.encodeStart(
            level.registryAccess().createSerializationContext(JsonOps.INSTANCE), message).getOrThrow());
        result.addProperty("position", position);
        if (sender != null) result.addProperty("sender", sender.toString());
        return result;
    }

    void forcedMoveAttempt(ScriptForcedMoveEvent event) {
        if (event.level.getServer() != server.get() || !event.level.getServer().isSameThread()) return;
        for (var controller : actions.values()) {
            var body = controller.mob;
            String lease = controller.currentScriptId();
            if (lease == null || body.level() != event.level || body.isRemoved()) continue;
            try {
                if (event.root != body && !event.root.hasIndirectPassenger(body)) continue;
                java.util.function.BooleanSupplier active = () -> controller.controlsScript(lease)
                    && body.level() == event.level && !body.isRemoved();
                event.watch(body, active, () -> controller.recordEntityEvent(
                    JsonState.object("name", "forcedMove", "subject", body.getId(), "entities", new JsonArray()), active),
                    reason -> { if (controller.controlsScript(lease)) controller.failObservation(reason); });
            } catch (RuntimeException failed) {
                controller.failObservation("script_forced_move_observation_failed");
            }
        }
    }

    void containerOpeners(ScriptContainerOpenersEvent event) {
        if (event.level.getServer() != server.get() || !event.level.getServer().isSameThread()
            || worldSession.get() == null) return;
        String currentWorld = world(event.level.getServer());
        String dimension = event.level.dimension().location().toString();
        // Menus survive script release and are also opened by physical tools.
        for (var entry : actions.entrySet()) {
            var ref = entry.getKey();
            var controller = entry.getValue();
            var body = controller.mob;
            var hands = controller.hands;
            if (!ref.world().equals(currentWorld) || !ref.dimension().equals(dimension)
                || !ref.entityUuid().equals(body.getStringUUID()) || hands.visibleBody() != body
                || event.level.getEntity(body.getUUID()) != body || !hands.isContainerOpener(event.level, event.bounds)
                || event.players.stream().anyMatch(player -> player == hands)) continue;
            if (event.ownsContainer.test(hands)) event.players.add(hands);
        }
    }

    void blockEvent(ScriptBlockEvent event) {
        if (event.level.getServer() != server.get() || !event.level.getServer().isSameThread()) return;
        for (var controller : actions.values()) controller.recordBlockEvent(event);
    }

    void chunkChange(ScriptChunkChangeEvent event) {
        if (event.level.getServer() != server.get() || !event.level.getServer().isSameThread()) return;
        for (var controller : actions.values()) if (controller.scripted()) controller.columns.changed(event);
    }

    void particleEvent(ScriptParticleEvent event) {
        if (event.level.getServer() != server.get() || !event.level.getServer().isSameThread()) return;
        var position = event.position;
        // Made only once a script is near enough to see it.
        JsonObject data = null;
        for (var controller : actions.values()) {
            if (!controller.scripted() || controller.mob.level() != event.level
                || event.recipient != null && event.recipient != controller.hands) continue;
            if (!controller.mob.blockPosition().closerToCenterThan(position, event.longDistance ? 512 : 32)) continue;
            if (data == null) {
                var type = BuiltInRegistries.PARTICLE_TYPE.getKey(event.options.getType());
                data = JsonState.object("name", type.getNamespace().equals("minecraft") ? type.getPath() : type.toString(),
                    "x", position.x, "y", position.y, "z", position.z,
                    "offsetX", event.offset.x, "offsetY", event.offset.y, "offsetZ", event.offset.z,
                    "amount", event.count, "velocityOffset", event.speed, "longDistance", event.longDistance);
            }
            controller.recordParticle(data);
        }
    }

    void soundEvent(net.neoforged.neoforge.event.PlayLevelSoundEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.getServer() != server.get()
            || !level.getServer().isSameThread()) return;
        Vec3 position;
        if (event instanceof net.neoforged.neoforge.event.PlayLevelSoundEvent.AtPosition at) position = at.getPosition();
        else if (event instanceof net.neoforged.neoforge.event.PlayLevelSoundEvent.AtEntity at) position = at.getEntity().position();
        else return;
        for (var controller : actions.values()) {
            if (controller.scripted() && controller.mob.level() == level) controller.recordSound(event, position);
        }
    }

    void entitySignal(ScriptEntitySignalEvent event) {
        String name = event.animation ? switch (event.code) {
            case 0, 3 -> "entitySwingArm";
            case 4 -> "entityCriticalEffect";
            case 5 -> "entityMagicCriticalEffect";
            default -> null;
        } : switch (event.code) {
            case 6 -> "entityTaming";
            case 7 -> "entityTamed";
            case 8 -> "entityShakingOffWater";
            case 10 -> "entityEatingGrass";
            default -> null;
        };
        // Damage/death and wake already have native or observed-state sources.
        if (name != null) entityEvent(name, event.entity, null, null);
    }

    void entityEvent(String kind, Entity subject, Entity cause, ItemStack originalItem) {
        entityEvent(kind, subject, cause, originalItem, () -> true);
    }

    void collectionEvent(ScriptCollectionEvent event) {
        if (!(event.collector.level() instanceof ServerLevel level) || level.getServer() != server.get()
            || !level.getServer().isSameThread()) return;
        // AgentHands forwards take to its body; its item post-event already emitted.
        if (event.collected instanceof net.minecraft.world.entity.item.ItemEntity
            && byMob.get(event.collector) instanceof AgentActions controller && controller.hands.forwardedTakes > 0) return;
        entityEvent("playerCollect", event.collector, event.collected, event.originalItem);
    }

    void deathEvent(net.neoforged.neoforge.event.entity.living.LivingDeathEvent event) {
        if (!event.isCanceled() && event.getEntity() instanceof Mob mob && mob.level() instanceof ServerLevel level
            && level.getServer() == server.get() && mortal(mob)) bodyDied(mob, level);
        entityEvent("entityDead", event.getEntity(), null, null, () -> !event.isCanceled());
    }

    /** Whose agent's body died, where it comes back (null: next to its owner), and what its agent is told about the death. */
    private record Death(UUID owner, String agent, CompoundTag hands, net.minecraft.world.level.portal.DimensionTransition respawn, String where, String notice) {}
    // Oldest first: each player keeps at most MAX_LOST, as for lost bodies.
    private final Map<UUID, Death> deaths = new java.util.LinkedHashMap<>();

    private void bodyDied(Mob mob, ServerLevel level) {
        var rules = level.getGameRules();
        boolean keep = rules.getBoolean(AgentRules.KEEP_INVENTORY);
        var hands = hands(mob);
        var respawn = hands != null && rules.getBoolean(AgentRules.RESPAWN_LIKE_PLAYERS)
            ? hands.findRespawnPositionAndUseSpawnBlock(false, net.minecraft.world.level.portal.DimensionTransition.DO_NOTHING) : null;
        String where = respawn == null ? null : hands.getRespawnPosition() == null ? "at the world spawn"
            : respawn.missingRespawnBlock() ? "at the world spawn, since your bed or respawn anchor was missing or blocked" : "at your spawn point";
        // As for players, a missing or blocked bed stops being the spawn point.
        if (respawn != null && respawn.missingRespawnBlock()) hands.setRespawnPosition(net.minecraft.world.level.Level.OVERWORLD, null, 0, false, false);
        if (hands != null) hands.bodyDied(keep);
        var message = mob.getCombatTracker().getDeathMessage();
        if (rules.getBoolean(GameRules.RULE_SHOWDEATHMESSAGES)) level.getServer().getPlayerList().broadcastSystemMessage(message, false);
        deaths.put(mob.getUUID(), new Death(ownerId(mob), mob.getPersistentData().getString("too_many_agents_agent"),
            mob.getPersistentData().getCompound("too_many_agents_hands").copy(), respawn, where,
            "You died: " + message.getString() + ". " + (keep ? "You kept your inventory" : "You dropped what you carried where you died")));
        // Each player's oldest are forgotten past the limit, the host's too.
        var owner = ownerId(mob);
        if (deaths.values().stream().filter(death -> Objects.equals(death.owner(), owner)).count() > AgentLocations.MAX_LOST)
            deaths.entrySet().stream().filter(death -> Objects.equals(death.getValue().owner(), owner)).findFirst()
                .ifPresent(oldest -> deaths.remove(oldest.getKey()));
    }

    /** Server thread: whether this lost body died as a mortal body, so it respawns. */
    boolean died(Body ref) { return deaths.containsKey(UUID.fromString(ref.entityUuid())); }

    /** A respawned body's reference, which may be in another dimension, and what to tell its agent. */
    record Respawn(Body body, String notice) {}

    /** Brings a dead body back right away: next to its owner, or at its spawn point or the world spawn (AgentRules). */
    public CompletableFuture<Respawn> respawnBody(Body ref, String agentId, JsonObject settings, String expectedSession) {
        var saved = settings.deepCopy();
        var actor = actor();
        var uuid = UUID.fromString(ref.entityUuid());
        // Removal calls this on the server thread, where schedule runs at once; queue it so vanilla frees the UUID first.
        return CompletableFuture.supplyAsync(() -> schedule(expectedSession, current -> {
            var death = deaths.get(uuid);
            if (death == null || death.respawn() == null || !Objects.equals(death.owner(), actor)) return CompletableFuture.<Void>completedFuture(null);
            return RemoteChunks.get(current).prepare(death.respawn().newLevel(), BlockPos.containing(death.respawn().pos()), 16, ownerKey(actor), () -> {
                synchronized (queueLock) { return server.get() == current && expectedSession.equals(worldSession.get()); }
            });
        })).thenCompose(Function.identity()).thenCompose(Function.identity()).thenCompose(ready -> schedule(expectedSession, current -> {
            if (!Objects.equals(ref.world(), world(current))) throw error("body_world_mismatch");
            if (!reusable(current, actor, uuid, agentId)) throw error("That body was never this agent's.");
            requireRoom(current, actor);
            var death = deaths.get(uuid);
            var respawn = death == null ? null : death.respawn();
            var player = player(current, actor);
            var level = respawn == null ? player.serverLevel() : respawn.newLevel();
            var mob = createBody(level, respawn == null ? player : null, respawn == null ? null : BlockPos.containing(respawn.pos()),
                string(saved, "name", 80), string(saved, "body", 200), agentId, actor);
            mob.setUUID(uuid);
            if (death != null) mob.getPersistentData().put("too_many_agents_hands", death.hands());
            if (!addBody(level, mob)) throw error("body_respawn_rejected");
            deaths.remove(uuid);
            var body = new Body(ref.entityUuid(), ref.world(), level.dimension().location().toString());
            cacheBody(body, mob);
            String where = death != null && death.where() != null ? death.where() : "next to " + player.getName().getString();
            return new Respawn(body, (death == null ? "You died" : death.notice()) + ", and respawned " + where + ".");
        }));
    }

    private void entityEvent(String kind, Entity subject, Entity cause, ItemStack originalItem,
                             java.util.function.BooleanSupplier accepted) {
        if (!(subject.level() instanceof ServerLevel level) || level.getServer() != server.get()) return;
        if (!level.getServer().isSameThread()) return;
        if (subject instanceof AgentHands hands) subject = hands.visibleBody();
        if (cause instanceof AgentHands hands) cause = hands.visibleBody();
        for (var controller : actions.values()) {
            if (!controller.scripted() || !observes(controller.mob, subject)) continue;
            try {
                var event = new JsonObject(); event.addProperty("name", kind);
                var entities = new JsonArray();
                var items = new ScriptItems(level);
                var primary = Observations.entity(subject);
                ScriptEntities.enrich(subject, primary, items);
                entities.add(primary);
                event.addProperty("subject", subject.getId());
                if (cause != null && observes(controller.mob, cause)) {
                    event.addProperty("cause", cause.getId());
                    var secondary = Observations.entity(cause);
                    ScriptEntities.enrich(cause, secondary, items);
                    if (originalItem != null) secondary.add("droppedItem", JsonState.object("wire", items.wire(originalItem)));
                    entities.add(secondary);
                }
                event.add("entities", entities);
                controller.recordEntityEvent(event, accepted);
            } catch (RuntimeException failure) {
                // Observation errors terminate only this lease, not native gameplay.
                controller.failObservation("script_entity_event_serialization_failed");
            }
        }
    }

    void publicChat(ServerPlayer sender, Component message) {
        if (sender.getServer() != server.get()) return;
        if (!sender.getServer().isSameThread()) throw error("chat_requires_server_thread");
        var formatted = Component.translatable("chat.type.text", sender.getDisplayName(), message);
        var record = chatRecord(sender.serverLevel(), formatted, "chat", sender.getUUID());
        // A player's chat reaches only the agents whose owner hears them.
        for (var controller : actions.values())
            if (!listens(ownerId(controller.mob), sender.getUUID()).equals("none")) controller.recordMessage(record);
    }

    /** The acting player's message to another player's agent, by body. False when its owner doesn't take their messages. */
    public CompletableFuture<Boolean> tell(String body, String text, String expectedSession) {
        var actor = actor();
        return schedule(expectedSession, Long.MAX_VALUE, true, current -> {
            if (text.isBlank() || text.length() > 256 || text.codePoints().anyMatch(c -> c < 32 || c == 127 || c == 167)) throw error("invalid_chat_message");
            var speaker = player(current, actor);
            var id = UUID.fromString(body);
            Mob mob = null;
            for (var level : current.getAllLevels()) if (level.getEntity(id) instanceof Mob found && AgentRules.isAgent(found)) mob = found;
            if (mob == null) throw error("That agent is no longer in this world.");
            var ownerId = ownerId(mob);
            var owner = owner(ownerId);
            String agentId = null;
            if (owner != null) for (var state : owner.states.get().entrySet())
                if (state.getValue().body() != null && body.equals(state.getValue().body().entityUuid())) agentId = state.getKey();
            if (agentId == null) throw error("That agent's owner isn't here.");
            String level = listens(ownerId, actor);
            if (level.equals("owner")) throw error("own_agent");
            // The speaker's client explains a refusal.
            if (!level.equals("direct")) return false;
            // Each message starts a turn its owner pays for, so one player can't send another's agents many at once.
            if (!told.computeIfAbsent(actor + "\n" + ownerId, key -> new Bucket()).take(current.getTickCount()))
                throw error("You're messaging " + toomanyagents.stations.Stations.ownerName(current, ownerId) + "'s agents too often. Wait a little and try again.");
            owner.told.accept(agentId, actor, speaker.getGameProfile().getName(), text);
            return true;
        });
    }

    /** Messages one player may send another's agents: five at once, then one every six seconds. Server thread. */
    private static final class Bucket {
        private double tokens = 5;
        private long tick = Long.MIN_VALUE;

        boolean take(long now) {
            if (tick != Long.MIN_VALUE) tokens = Math.min(5, tokens + (now - tick) / 120.0);
            tick = now;
            if (tokens < 1) return false;
            tokens--;
            return true;
        }
    }
    // By sender and owner. A few hundred players at most; the server's lifetime.
    private final Map<String, Bucket> told = new HashMap<>();

    /** An agent's speech reaches its owner's agents, and those of owners who hear its owner. */
    private void broadcastScriptChat(Mob speaker, JsonObject message) {
        var owner = ownerId(speaker);
        for (var controller : actions.values())
            if (!listens(ownerId(controller.mob), owner).equals("none")) controller.recordMessage(message);
    }

    private CompletableFuture<Suggestions> tabComplete(Mob mob, JsonObject args) {
        String text = string(args, "text", 4096);
        if (text.codePoints().anyMatch(c -> c < 32 || c == 127)) throw error("invalid_completion_text");
        var current = mob.getServer();
        var source = player(current, ownerId(mob)).createCommandSourceStack().withSuppressedOutput()
            .withEntity(mob).withLevel((ServerLevel) mob.level()).withPosition(mob.position()).withRotation(mob.getRotationVector());
        if (!agentState(mob).mode().commands)
            source = source.withPermission(0);
        var reader = new com.mojang.brigadier.StringReader(text);
        if (reader.canRead() && reader.peek() == '/') reader.skip();
        var dispatcher = current.getCommands().getDispatcher();
        var parsed = dispatcher.parse(reader, source);
        var context = parsed.getContext();
        var suggestion = context.findSuggestionContext(text.length());
        var futures = new ArrayList<CompletableFuture<Suggestions>>();
        var command = context.build(text);
        int start = Math.min(suggestion.startPos, text.length());
        // Brigadier's completion loop omits the permission check used when parsing.
        // Apply it here before invoking providers, including nested argument providers.
        for (var child : suggestion.parent.getChildren()) {
            if (!child.canUse(source)) continue;
            try {
                futures.add(child.listSuggestions(command, new SuggestionsBuilder(text, start)));
            } catch (CommandSyntaxException ignored) {
                // Invalid partial input has no suggestions from this child.
            }
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
            .thenApply(ignored -> Suggestions.merge(text, futures.stream().map(CompletableFuture::join).toList()));
    }

    private JsonObject scriptChat(Mob mob, JsonObject args) {
        String text = string(args, "message", 4096);
        if (text.isBlank() || text.codePoints().anyMatch(c -> c < 32 || c == 127 || c == 167)) throw error("invalid_chat_message");
        var current = mob.getServer();
        if ((args.has("target") || !text.startsWith("/")) && text.length() > 256) throw error("chat_message_too_long");
        if (args.has("target")) {
            String target = string(args, "target", 256);
            var recipient = current.getPlayerList().getPlayerByName(target);
            var speaker = ownerId(mob);
            var named = actions.values().stream().filter(a -> a.mob.getName().getString().equals(target) && a.mob.isAlive()
                && !listens(ownerId(a.mob), speaker).equals("none")).toList();
            // Names aren't unique across players: one of the speaker's own agents is meant first, so no one else's can take its whispers.
            var own = named.stream().filter(a -> Objects.equals(ownerId(a.mob), speaker)).toList();
            var matches = own.isEmpty() ? named : own;
            if (recipient == null && matches.size() != 1 || recipient != null && !matches.isEmpty()) throw error("whisper_target_missing_or_ambiguous");
            var incoming = Component.translatable("commands.message.display.incoming", agentName(mob), Component.literal(text));
            if (recipient != null) recipient.sendSystemMessage(incoming);
            else matches.get(0).recordMessage(chatRecord((ServerLevel) mob.level(), incoming, "chat", mob.getUUID()));
            var outgoing = Component.translatable("commands.message.display.outgoing", Component.literal(target), Component.literal(text));
            var owner = java.util.Optional.ofNullable(byMob.get(mob)).orElseThrow();
            owner.recordMessage(chatRecord((ServerLevel) mob.level(), outgoing, "system", null));
        } else if (text.startsWith("/")) {
            var request = new JsonObject(); request.addProperty("command", text);
            var result = command(current, mob, request);
            var owner = java.util.Optional.ofNullable(byMob.get(mob)).orElseThrow();
            for (var feedback : result.getAsJsonArray("feedback"))
                owner.recordMessage(chatRecord((ServerLevel) mob.level(), Component.literal(feedback.getAsString()), "system", null));
            return result;
        } else {
            var formatted = Component.translatable("chat.type.text", agentName(mob), Component.literal(text));
            // Like its speech bubble, an agent's chat reaches its owner and the players its owner lets hear it.
            var speaker = ownerId(mob);
            for (var player : current.getPlayerList().getPlayers())
                if (!listens(speaker, player.getUUID()).equals("none")) player.sendSystemMessage(formatted);
            current.sendSystemMessage(formatted);
            var record = chatRecord((ServerLevel) mob.level(), formatted, "chat", mob.getUUID());
            record.addProperty("verified", false); // Native body speech has no player signature.
            broadcastScriptChat(mob, record);
        }
        return JsonState.object("status", "sent");
    }

    /** An agent's name in chat: in italics, which no player's name has, and whose agent it is on hover, so it can't pass for a player's line. */
    private static Component agentName(Mob mob) {
        var whose = Component.literal(toomanyagents.stations.Stations.atStart(toomanyagents.stations.Stations.ownerName(mob.getServer(), AgentHands.owner(mob))) + "'s agent");
        return mob.getName().copy().withStyle(style -> style.withItalic(true)
            .withHoverEvent(new net.minecraft.network.chat.HoverEvent(net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT, whose)));
    }

    private JsonObject command(MinecraftServer current, Mob mob, JsonObject args) {
        if (!agentState(mob).mode().commands) throw error("world_commands_disabled");
        var text = string(args, "command", 4096).strip();
        if (text.startsWith("/")) text = text.substring(1);
        if (text.isBlank() || text.contains("\n") || text.contains("\r")) throw error("invalid_command");
        var feedback = new JsonArray();
        var callbacks = new JsonArray();
        var output = new CommandSource() {
            @Override public void sendSystemMessage(Component message) { feedback.add(message.getString()); }
            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        };
        // Keep the owner's permissions. @s and relative coordinates refer to the NPC body.
        var source = player(current, ownerId(mob)).createCommandSourceStack().withSource(output)
            .withEntity(mob).withLevel((ServerLevel) mob.level()).withPosition(mob.position())
            .withRotation(mob.getRotationVector()).withCallback((success, value) -> {
                var callback = new JsonObject();
                callback.addProperty("success", success);
                callback.addProperty("result", value);
                callbacks.add(callback);
            });
        int warded = AgentEdits.warded();
        current.getCommands().performPrefixedCommand(source, text);
        warded = AgentEdits.warded() - warded;
        if (warded > 0) feedback.add("A ward kept " + warded + (warded == 1 ? " block" : " blocks") + " from changing.");
        var result = new JsonObject();
        result.add("feedback", feedback.deepCopy());
        result.add("results", callbacks.deepCopy());
        // Some commands do not call the result callback. Feedback remains authoritative; do not invent success.
        result.addProperty("status", callbacks.isEmpty() ? "no_result_reported" : "completed");
        return result;
    }

    /** Tells the sender's owner. Only the host's messages follow this client's setting. */
    public CompletableFuture<Void> announceCommunication(Body sender, Body recipient, String session, String summary) {
        var actor = actor();
        return schedule(session, current -> {
            var from = body(current, sender);
            var to = body(current, recipient);
            player(current, ownerId(from)).sendSystemMessage(Component.literal(from.getName().getString())
                .append(Component.literal(" → ").withStyle(style -> style.withColor(0xAAAAAA)))
                .append(Component.literal(to.getName().getString()))
                .append(Component.literal(": " + summary).withStyle(style -> style.withColor(0xDDDDDD))));
            return null;
        });
    }

    private static String string(JsonObject args, String key, int maxLength) {
        var value = args.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw error(key + "_must_be_a_string");
        var text = value.getAsString();
        if (text.length() > maxLength) throw error(key + "_too_long_max_" + maxLength);
        return text;
    }

    private static IllegalStateException error(String message) { return new IllegalStateException(message); }
}
