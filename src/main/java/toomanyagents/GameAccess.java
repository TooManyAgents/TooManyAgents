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
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.EntityType;
//? if >=26.2
import net.minecraft.world.entity.EntityTypes;
import net.neoforged.neoforge.entity.PartEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.rabbit.Rabbit;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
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
import toomanyagents.screens.ScreenCalls;
import toomanyagents.screens.ScreenTools;
import toomanyagents.stations.StationIndex;

/** All live world access runs on the server thread. */
final class GameAccess {
    private static final Logger LOG = LogUtils.getLogger();
    private static final long QUEUE_SECONDS = 5;
    /** How long a screen call waits for a paused game. Its own limit of 40 seconds counts the wait, so this leaves it some to run in. */
    private static final long SCREEN_PAUSE_SECONDS = 25;
    enum Operation { SCRIPT,
        SCREEN_LIST, SCREEN_OPEN, SCREEN_CDP, SCREEN_SCREENSHOT, SCREEN_ERASE, SCREEN_CLOSE }
    // What an agent's body perceives by default.
    private static final double LOOK_DISTANCE = 16;
    private static final int ENTITY_LIMIT = 128;
    // An agent plays a character: its body is this entity, of the type its "mob" setting names.
    record Body(String entityUuid, String world, String dimension) {}
    /** Where a body first stood, kept as its respawn point. */
    record SpawnPoint(String dimension, double x, double y, double z, float yaw) {
        static SpawnPoint of(Mob mob) {
            return new SpawnPoint(mob.level().dimension().identifier().toString(), mob.getX(), mob.getY(), mob.getZ(), mob.getYRot());
        }
        /** Whether JSON can carry it: a hand-edited record may hold NaN or an infinity. */
        boolean finite() { return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Float.isFinite(yaw); }
    }
    /**
     * An agent's project, activity, Minecraft access and body settings, published by AgentService, whose records own
     * them. finishedAt is when BB was last read showing its turn finished, or 0 while that isn't known.
     * Readers must not modify behaviors.
     */
    record AgentState(String projectId, String activity, boolean minecraftAccess, long finishedAt, Body body,
                      String threadId, boolean active, BodySettings.Mode mode, boolean modder, String behavior, String reflex, String swim, JsonObject behaviors) {}
    private record PublishedWorld(String path, String session) {}

    private final Supplier<MinecraftServer> server;
    private final Supplier<String> worldSession;
    private final BooleanSupplier paused;
    private volatile PublishedWorld publishedWorld;
    private volatile JsonObject worldInfo = new JsonObject();
    private static final String OWNER = "too_many_agents_owner";
    /**
     * Who addressed one of an owner's agents: a player, or one of a player's agents (agent is its id, blank for the
     * player). reply: that agent answering the addressed agent's own mention of it.
     */
    record Speaker(UUID player, String name, String agent, boolean reply) {}
    /** from is null when the world itself tells an agent what happened to its body; wake has it act on it now. */
    interface Told { void accept(String agentId, Speaker from, String text, boolean wake); }
    /** A player's agent service, as the world reaches it: their records and agent states, and where to report their bodies. */
    static final class Owner {
        final Supplier<BodyRecords> records;
        final Supplier<Map<String, AgentState>> states;
        final BiConsumer<String, Body> observed;
        final BiConsumer<Body, Boolean> lost;
        /** Gives one of this owner's agents a message another player addressed to it. Server thread. */
        final Told told;
        /** Loaded bodies of this owner without records, and the world session in which the owner chose to remove them. */
        volatile int unowned;
        String removeUnownedSession;
        /** Agents whose bodies were just made here for a guest, until the guest's records have them: the answer is still on its way. */
        final Set<String> making = ConcurrentHashMap.newKeySet();
        /** What its agents take from every other player in this world, as its owner set it. */
        volatile Listen others = Listen.NONE;
        /** Lost bodies this owner was told of while connected here; each is told again on the owner's next connection. */
        final Set<UUID> toldLost = ConcurrentHashMap.newKeySet();

        Owner(Supplier<BodyRecords> records, Supplier<Map<String, AgentState>> states, BiConsumer<String, Body> observed, BiConsumer<Body, Boolean> lost, Told told) {
            this.records = records;
            this.states = states;
            this.observed = observed;
            this.lost = lost;
            this.told = told;
        }
    }
    private volatile Owner host;
    private final Map<UUID, Owner> guests = new ConcurrentHashMap<>();
    private final Map<Body, AgentActions> actions = new HashMap<>();
    /** The same controllers by mob, for events that name only the mob. Kept with actions: removed only through drop. */
    private final Map<Mob, AgentActions> byMob = new java.util.IdentityHashMap<>();
    /** What each body has seen of the ground, by body and dimension: it outlives a controller, so a body that dies or unloads keeps it. */
    private final Map<Body, GroundSight> sights = new HashMap<>();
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
    // A stop without a script id stops what runs when it was asked for, not a script begun after it.
    private record ActionStop(Body body, String session, String scriptId, long at) {}
    private final Set<ActionStop> actionStops = ConcurrentHashMap.newKeySet();
    // The game clock runs only while the game does. Every bound on agent work uses it,
    // so pausing never expires a queued call, a script or its lease.
    private static final Object clock = new Object();
    private static long activeNanos, clockNanos = System.nanoTime();
    private static boolean clockPaused = true;
    // Work holding the server thread, as a pack's checks and reload do: the clock stops for it as for a pause.
    private static int clockHeld;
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

    boolean isPaused() { return paused.getAsBoolean(); }

    /** Nanoseconds the game has run unpaused. */
    static long activeNanos() {
        synchronized (clock) {
            long now = System.nanoTime();
            if (!clockPaused && clockHeld == 0) activeNanos += now - clockNanos;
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

    /** Runs work that holds the server thread longer than a heartbeat may take: no script's lease or queued call lapses meanwhile. */
    static <T> T holdingClock(Supplier<T> work) {
        synchronized (clock) { activeNanos(); clockHeld++; }
        try { return work.get(); }
        finally { synchronized (clock) { activeNanos(); clockHeld--; } }
    }

    private static ToolScope own(World.Scope scope) {
        if (scope == null || scope instanceof ToolScope) return (ToolScope) scope;
        throw new IllegalArgumentException("Not a scope of this game.");
    }

    ToolScope newToolScope(UUID actor, String expectedSession) {
        synchronized (queueLock) {
            var scope = new ToolScope(expectedSession, server.get(), actor);
            if (scope.current == null || expectedSession == null || !expectedSession.equals(worldSession.get())) {
                scope.closed = "world_session_changed";
            } else toolScopes.add(scope);
            return scope;
        }
    }

    CompletableFuture<JsonObject> callInTurn(World.Scope turn, Body body, Operation operation, JsonObject args, long expiresAt, ScriptStream stream) {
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
    void expireQueued() {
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
        expireQueued();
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
                    call.terrain = prepareOperation(current, call.body, call.operation, call.args,
                        () -> !call.result.isDone() && live(current, call.scope.session, call.expiresAt, call.scope));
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
                    CameraCapture.capture((ServerLevel) mob.level(), mob.getUUID(), view, controller.groundSight()).whenComplete((result, failure) -> {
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
            } catch (Exception | LinkageError | StackOverflowError failure) { call.result.completeExceptionally(failure); }
        }
    }

    /**
     * A screen tool call: resolved and leased on the server, carried out on the client, and settled off both threads.
     * Closing the scope fails the wait; work already handed to a page can't be recalled, and its lease still ends.
     * A paused game's screens are frozen, so the call waits for the game as physical work does and counts as pending
     * meanwhile. A pause that outlasts the wait fails it, before anything has run.
     */
    CompletableFuture<JsonObject> screen(UUID actor, World.Scope turn, ScreenTools.Caller caller, String tool, JsonObject args, long expiresAt) {
        var scope = own(turn);
        var arguments = args == null ? new JsonObject() : args.deepCopy();
        var resolved = schedule(scope.session, expiresAt, false, current -> {
            synchronized (queueLock) { if (scope.closed != null) throw error(scope.closed); }
            return ScreenCalls.begin(current, actor, caller, tool, arguments, () -> live(current, scope.session, Long.MAX_VALUE, scope));
        });
        synchronized (queueLock) { scope.pending++; }
        resolved.whenComplete((call, failure) -> { synchronized (queueLock) { scope.pending--; } });
        // Closing the scope fails the call and keeps it from beginning when the game resumes.
        CompletableFuture.delayedExecutor(SCREEN_PAUSE_SECONDS, TimeUnit.SECONDS).execute(() -> {
            if (paused.getAsBoolean() && !resolved.isDone()) scope.close("game_paused");
        });
        // Bounded overall, even if a game thread stalls before a step starts. Once the result is in, the scope closes,
        // so no step still queued can run, and the call's waits and lease end.
        var result = ScreenCalls.run(resolved, () -> scope.close("tool_finished"));
        var closed = result.whenComplete((done, failure) -> scope.close("tool_finished"));
        synchronized (queueLock) {
            if (scope.closed != null) result.completeExceptionally(error(scope.closed));
            else scope.waits.add(result);
        }
        result.whenComplete((done, failure) -> { synchronized (queueLock) { scope.waits.remove(result); } });
        // Settled only after the scope is closed, so nothing of the call runs after its answer.
        return ScreenCalls.settle(closed);
    }

    /** Ends a thread's screen leases early, or, when thread is null, those of every thread that isn't another owner's. */
    void releaseScreenLeases(UUID actor, String thread, String expectedSession) {
        var current = server.get();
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
    void requestActionStop(Body body, String expectedSession, String scriptId) {
        if (body != null && expectedSession != null && expectedSession.equals(worldSession.get())) {
            actionStops.add(new ActionStop(body, expectedSession, scriptId, System.nanoTime()));
        }
    }

    private void drainActionStops() {
        for (var stop : actionStops) {
            if (!actionStops.remove(stop) || !stop.session.equals(worldSession.get())) continue;
            var controller = actions.get(stop.body);
            if (controller != null && (stop.scriptId == null ? !controller.scriptBeganAfter(stop.at) : controller.controlsScript(stop.scriptId))) controller.releaseScript();
        }
    }

    /** The body as last cached, its top level copied: a cached body is replaced whole, never changed, and no reader changes what is in it. */
    JsonObject cached(Body body) {
        var copy = new JsonObject();
        var value = bodySnapshots.get(body);
        if (value != null) for (var entry : value.entrySet()) copy.add(entry.getKey(), entry.getValue());
        return copy;
    }

    /** A body's dimension and position, its top when loaded; an unloaded body has only its last chunk's x and z. */
    JsonObject position(Body body) { var value = bodyPositions.get(body.entityUuid()); return value == null ? null : value.deepCopy(); }

    private static JsonObject position(AgentLocations.Location location, Entity entity) {
        var result = new JsonObject();
        result.addProperty("dimension", location.dimension());
        var center = location.center();
        result.addProperty("x", entity == null ? center.getX() + 0.5 : entity.getX());
        if (entity != null) result.addProperty("y", entity.getY() + entity.getBbHeight());
        result.addProperty("z", entity == null ? center.getZ() + 0.5 : entity.getZ());
        return result;
    }

    JsonObject settings(Body body) {
        var state = cached(body);
        state.remove("action");
        return state;
    }

    /** World identity published by the server thread, safe for UI and HTTP readers, as the acting player may see it. */
    JsonObject worldInfo(UUID actor) { return view(worldInfo.deepCopy(), actor); }

    /** The world info as published, not to be changed: it is replaced whenever anything in it changes. */
    JsonObject publishedInfo() { return worldInfo; }

    /** The world info as one player gets it, with their unowned bodies, and which stations and screens are theirs (mine). */
    private JsonObject view(JsonObject info, UUID actor) {
        var owner = owner(actor);
        info.addProperty("unownedBodies", owner == null ? 0 : owner.unowned);
        String self = String.valueOf(actor);
        for (var row : JsonState.array(info, "screenLinks"))
            row.getAsJsonObject().addProperty("mine", self.equals(JsonState.text(row.getAsJsonObject(), "owner")));
        // Others' stations show only what every player sees; their settings, instructions and projects are their owners'.
        for (var row : JsonState.array(info, "stations")) {
            boolean mine = self.equals(JsonState.text(row.getAsJsonObject(), "owner"));
            row.getAsJsonObject().addProperty("mine", mine);
            if (!mine) toomanyagents.stations.Station.hide(row.getAsJsonObject());
        }
        // Where the world is saved is the host's computer's business.
        if (guest(actor)) { info.remove("directory"); info.remove("previousDirectory"); }
        return info;
    }

    /** Read just the occupant from the published snapshot, without copying the world for each agent. */
    String stationId(String agentId) { return stationId(worldInfo, agentId); }

    static String stationId(JsonObject world, String agentId) {
        for (var row : JsonState.array(world, "stations")) {
            var station = row.getAsJsonObject();
            if (agentId.equals(JsonState.text(station, "agentId"))) return JsonState.text(station, "id");
        }
        return "";
    }

    /** Read after a completed world edit, without waiting for the next tick's published snapshot. */
    CompletableFuture<JsonObject> worldMetadata(UUID actor, String expectedSession, long expiresAt) {
        return schedule(expectedSession, expiresAt, true, current -> {
            worldInfo = worldSnapshot(current);
            return view(worldInfo.deepCopy(), actor);
        });
    }

    /**
     * What the world info is made of. The station index, and the screen links and wards, are published anew whenever they
     * change, and the names of owners change only as players come and go, so it is built again only when one of these differs.
     */
    private record WorldSources(MinecraftServer server, JsonObject state, long stations, List<ScreenTools.ScreenLink> links,
                                List<toomanyagents.wards.Wards.Ward> wards, Set<UUID> online, String defaultMode, String host, JsonObject rules) {
        /** Server thread. */
        static WorldSources of(MinecraftServer current) {
            StationIndex.get(current);
            // The world's agent gamerules, by id, for every player to see.
            var rules = new JsonObject();
            for (var key : List.of(AgentRules.UNDO, AgentRules.KEEP_INVENTORY, AgentRules.RESPAWN_LIKE_PLAYERS, AgentRules.HOSTILES_HUNT, AgentRules.PREVENT_XRAY))
                rules.addProperty(key.name(), key.on(current));
            for (var key : List.of(AgentRules.WORKING_DISTANCE, AgentRules.VOICE_DISTANCE, AgentRules.BODIES, AgentRules.STATIONS, AgentRules.SCREENS, AgentRules.ARCHIVED_BODIES))
                rules.addProperty(key.name(), AgentRules.limit(current, key));
            return new WorldSources(current, WorldState.get(current).snapshot(), StationIndex.version(), ScreenTools.links(current),
                toomanyagents.wards.Wards.all(current), current.getPlayerList().getPlayers().stream().map(Entity::getUUID).collect(java.util.stream.Collectors.toSet()),
                BodySettings.forWorld(current).id, toomanyagents.stations.Stations.hostName(current), rules);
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
        // For a refusal or a nametag that names its owner, online or not.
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
        for (var ward : sources.wards()) wards.add(ward.json());
        snapshot.add("wards", wards);
        snapshot.addProperty("defaultMode", sources.defaultMode());
        // Blank on a dedicated server, which no player hosts.
        snapshot.addProperty("host", sources.host());
        snapshot.add("rules", sources.rules().deepCopy());
        return snapshot;
    }

    /** BB's projects, as AgentService last synced them. Stations and project blocks may name any but a world project. */
    void stationProjects(UUID actor, String instanceId, JsonArray rows) {
        boolean guest = guest(actor);
        // A guest's BB that isn't connected yet says nothing: their stations keep the projects they last had.
        if (guest && (instanceId.isBlank() || instanceId.length() > 200)) return;
        var colors = new HashMap<String, String>();
        var refs = new HashMap<String, String>();
        for (var value : rows) {
            var row = value.getAsJsonObject();
            String id = JsonState.text(row, "id"), ref = JsonState.text(row, "ref");
            if (JsonState.text(row, "kind").equals("world") || id.length() > 200) continue;
            colors.put(id, ProjectColor.of(row));
            if (!ref.isEmpty() && ref.length() <= 200) refs.put(ref, id);
        }
        if (owner(actor) != null) catalogs.put(actor, new StationIndex.Catalog(instanceId, Map.copyOf(colors), Map.copyOf(refs)));
    }

    private void stationCatalog(MinecraftServer server) {
        StationIndex.get(server).catalogs(server, Map.copyOf(catalogs));
    }

    /** Frees the agent's station, if any. Archiving, deleting and removing a body all end its occupancy. */
    CompletableFuture<Void> releaseStation(UUID actor, String agentId, String expectedSession) {
        return schedule(expectedSession, current -> { release(current, actor, agentId, false); return null; });
    }

    /** Close the archived occupant's built-in pages before its station loses that association. */
    CompletableFuture<Void> releaseArchivedStation(UUID actor, String agentId, String expectedSession) {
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
        if (station == null || !toomanyagents.stations.Stations.owns(player, station.owner())) return;
        if (archived) ScreenTools.closeStationBuiltins(current, station.station().id());
        stations.release(current, agentId);
    }

    /** Server thread: whether this world made a body for this player's agent. */
    private boolean madeFor(MinecraftServer current, UUID player, String agentId) {
        return AgentLocations.get(current).entries.values().stream().anyMatch(location -> location.agent().equals(agentId) && location.ownedBy(player));
    }

    /** How a body's owner is saved on it, and keys their share of loaded terrain: their id, or blank for no one. */
    private static String ownerKey(UUID player) { return player == null ? "" : player.toString(); }

    int undoable(String agentId) { return AgentEdits.undoable(agentId); }

    /** Puts back the blocks the agent changed in its latest turn. */
    CompletableFuture<JsonObject> undo(String agentId, String expectedSession) {
        return schedule(expectedSession, current -> AgentEdits.undo(current, agentId));
    }

    /** A BB project was removed: its stations and project blocks become blank. */
    CompletableFuture<Void> projectRemoved(UUID actor, String projectId, String expectedSession) {
        return schedule(expectedSession, current -> { StationIndex.get(current).projectRemoved(current, actor, projectId); return null; });
    }
    /** Player block screens: owning-thread edits and native inventory menus, bounded to this world session. */
    CompletableFuture<JsonObject> blockUi(UUID actor, JsonObject request, String session) {
        return schedule(session, activeNanos() + TimeUnit.SECONDS.toNanos(5), current -> {
            var viewer=player(current, actor);
            var xyz=request.getAsJsonArray("pos");
            var pos=new BlockPos(xyz.get(0).getAsInt(),xyz.get(1).getAsInt(),xyz.get(2).getAsInt());
            var level = (ServerLevel) viewer.level();
            if (!level.dimension().identifier().toString().equals(JsonState.text(request,"dimension"))
                || !level.isLoaded(pos) || viewer.distanceToSqr(Vec3.atCenterOf(pos))>64)
                throw error("That block is too far away.");
            String refusal = toomanyagents.stations.Stations.refusal(level, pos, viewer.getUUID());
            if (refusal != null) throw error(refusal);
            if (level.getBlockState(pos).getBlock() instanceof toomanyagents.wards.GuardianWardBlock) {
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
                BooleanSupplier valid=()->session.equals(worldSession.get()) && viewer.isAlive()
                    && viewer.level()==level && level.getBlockEntity(pos)==block
                    && viewer.distanceToSqr(Vec3.atCenterOf(pos))<=64;
                String stationId=station==null?"":station.station().id();
                viewer.openMenu(new net.minecraft.world.MenuProvider() {
                    @Override public Component getDisplayName() {
                        return Component.literal(station==null?"Project Block":station.station().name().isBlank()?"Station":station.station().name());
                    }
                    @Override public net.minecraft.world.inventory.AbstractContainerMenu createMenu(int id,
                            net.minecraft.world.entity.player.Inventory inventory, net.minecraft.world.entity.player.Player player) {
                        return new toomanyagents.stations.StationItemMenu(station!=null?toomanyagents.stations.Stations.ITEM_MENU.get():toomanyagents.stations.Stations.PROJECT_MENU.get(),id,inventory,pos,stationId,valid,stack -> station!=null
                            ? toomanyagents.stations.StationItemMenu.copy(stack,station.station(),viewer.getUUID())
                            : project.projectRef().isBlank()?ItemStack.EMPTY
                            : toomanyagents.stations.StationItemMenu.project(stack,project,viewer.getUUID()));
                    }
                    @Override public boolean shouldTriggerClientSideContainerClosingOnOpen() { return false; }
                    // The screen shows the block the server opened, whatever else the player has asked for since.
                    @Override public void writeClientSideData(net.minecraft.world.inventory.AbstractContainerMenu menu, net.minecraft.network.RegistryFriendlyByteBuf opened) {
                        opened.writeBlockPos(pos); opened.writeUtf(stationId);
                    }
                });
            } else throw error("Unknown block UI operation.");
            worldInfo=worldSnapshot(current);
            if (station!=null) return station.station().json();
            return project.json();
        });
    }

    /** Configures a station by id or name, anywhere in the world, as the station screen saves it. */
    CompletableFuture<JsonObject> configureStation(UUID actor, String idOrName, JsonObject fields, String expectedSession, long expiresAt) {
        return schedule(expectedSession, expiresAt, true, current -> {
            var entry = StationIndex.get(current).find(idOrName);
            if (entry == null) throw error("No station is called " + idOrName + ".");
            String refused = toomanyagents.stations.Stations.refusal(current, actor, entry.owner(), "station", entry.station().name());
            if (refused != null) throw error(refused);
            var level = StationIndex.level(current, entry);
            if (level == null) throw error("That station's dimension no longer exists.");
            String id = entry.station().id();
            if (level.isLoaded(entry.pos())) return CompletableFuture.completedFuture(id);
            // Load the station's block so its own record changes, as when the player saves it. Loading needs ticks.
            if (paused.getAsBoolean()) throw error("That station can't load while the game is paused.");
            return RemoteChunks.get(current).prepare(level, entry.pos(), 0, ownerKey(actor), () -> live(current, expectedSession, expiresAt, null))
                .thenApply(loaded -> id);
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
            return new StationIndex.Entry(block.station(), level.dimension().identifier().toString(), block.getBlockPos(), block.owner()).json();
        }));
    }

    CompletableFuture<JsonObject> worldCommand(UUID actor, JsonObject request, String expectedSession) {
        return schedule(expectedSession, current -> {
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

    String currentWorldId(UUID actor) {
        var current = publishedWorld;
        if (JsonState.flag(worldInfo,"newerFormat")) throw new IllegalStateException(TooManyAgents.NEWER_FORMAT);
        if (worldInfo.has("needsDecision") && worldInfo.get("needsDecision").getAsBoolean()) throw new IllegalStateException(guest(actor)
            ? hostName(worldInfo) + " has to choose how to open this world first. Your agents wait until then."
            : "This world was moved or copied. Choose how to open it in Projects.");
        return current != null && Objects.equals(current.session(),worldSession.get()) ? current.path() : null;
    }

    /** The host's name from the world info, or "This server's operator" when no player hosts it. */
    private static String hostName(JsonObject info) {
        String name = JsonState.text(info, "host");
        return name.isBlank() ? "This server's operator" : name;
    }

    boolean belongsToCurrentWorld(Body body) {
        var current = publishedWorld;
        return body != null && current != null && current.session() != null && server.get() != null
            && Objects.equals(current.session(), worldSession.get()) && Objects.equals(body.world(),current.path());
    }

    /** Inspect existing hands only: opening a view never creates or changes an action controller. */
    CompletableFuture<Void> openInventory(UUID actor, Body ref, String expectedSession, String agentId, String name) {
        return schedule(expectedSession, current -> {
            var viewer = player(current, actor);
            requireInReach(current, ref, viewer, name);
            var mob = body(current, ref);
            var controller = actions.get(ref);
            if (controller == null || controller.mob != mob) throw error(name + " is still loading.");
            BooleanSupplier valid = () -> expectedSession.equals(worldSession.get())
                && actions.get(ref) == controller && mob.isAlive() && !mob.isRemoved()
                && !Nbt.flag(mob.getPersistentData(), "too_many_agents_removing", false)
                && viewer.isAlive() && viewer.level() == mob.level() && viewer.distanceToSqr(mob) <= 64;
            if (!valid.getAsBoolean()) throw error("Get within 8 blocks of " + name + ".");
            viewer.openMenu(new net.minecraft.world.MenuProvider() {
                    @Override public Component getDisplayName() { return mob.getName(); }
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
                    @Override public void writeClientSideData(net.minecraft.world.inventory.AbstractContainerMenu menu, net.minecraft.network.RegistryFriendlyByteBuf data) {
                        data.writeVarInt(mob.getId()); data.writeUtf(agentId);
                    }
                });
            return null;
        });
    }

    /** Check distance first: a far body may be loaded or not, and either way it is simply out of reach. */
    private static void requireInReach(MinecraftServer current, Body ref, ServerPlayer viewer, String name) {
        var id = UUID.fromString(ref.entityUuid());
        var entity = ((ServerLevel) viewer.level()).getEntity(id);
        var location = AgentLocations.get(current).entries.get(id);
        BlockPos at;
        if (entity != null) at = entity.blockPosition();
        else if (location != null && location.dimension().equals(viewer.level().dimension().identifier().toString())) at = location.center();
        else if (location != null) throw error(name + " is in another dimension.");
        else return;
        double distance = Math.sqrt(viewer.distanceToSqr(at.getX() + 0.5, viewer.getY(), at.getZ() + 0.5));
        if (distance > 8) throw error("Get within 8 blocks of " + name + ".");
    }

    CompletableFuture<JsonObject> inventory(Body ref, String expectedSession) {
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
            result.addProperty("selected", Compat.selectedSlot(inventory));
            var slots = new JsonArray();
            for (int index = 0; index < net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE; index++) {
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
                entry.addProperty("inventorySlot", slot == EquipmentSlot.MAINHAND ? Compat.selectedSlot(inventory)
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
            actions.clear(); byMob.clear(); sights.clear(); unheard.clear(); bodySnapshots.clear(); bodyPositions = Map.of(); behaviorHolds.clear(); actionSession = worldSession.get();
        }
        var existing = actions.get(ref);
        if (existing != null && existing.mob != mob) { existing.close("character_reloaded"); drop(ref); }
        return actions.computeIfAbsent(ref, ignored -> {
            var controller = new AgentActions(mob, sights.computeIfAbsent(ref, known -> new GroundSight()), actionSession, behaviorHolds,
                () -> mob.level().getServer().getPlayerList().getPlayer(ownerId(mob)), () -> agentState(mob).mode(),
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

    CompletableFuture<Body> updateSettings(Body initialRef, String expectedSession, JsonObject settings) {
        var values = settings.deepCopy();
        return prepareBody(initialRef, expectedSession, null, Long.MAX_VALUE, 0).thenCompose(ready -> schedule(expectedSession, current -> {
            Body ref = initialRef;
            var mob = body(current, ref);
            if (values.has("mode")) BodySettings.mode(values.get("mode").getAsString());
            String name = values.has("name") ? bodyName(string(values,"name",80)) : mob.getName().getString();
            AgentActions controller = actions(ref,mob);
            boolean physicalChange = List.of("name", "mob", "mode").stream()
                .anyMatch(key -> values.has(key) && !Objects.equals(values.get(key), settings(initialRef).get(key)));
            if (controller.busy() && physicalChange) throw error("interrupt_action_before_changing_settings");
            String typeName = values.has("mob") ? string(values,"mob",200) : BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString();
            if (!typeName.equals(BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString())) {
                var typeId = Identifier.tryParse(typeName);
                if (typeId == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(typeId)) throw error("unknown_entity_type");
                var type = BuiltInRegistries.ENTITY_TYPE.getOptional(typeId).orElseThrow();
                if (!bodyType(type, mob.level().enabledFeatures()) || !(Compat.create(type, mob.level()) instanceof Mob replacement)) throw error("invalid_mob");
                leaveBed(mob);
                replacement.snapTo(mob.getX(),mob.getY(),mob.getZ(),mob.getYRot(),mob.getXRot());
                // Initialized before the fit is checked, since it may change the mob's size.
                Variants.initialize(replacement, Nbt.string(mob.getPersistentData(), "too_many_agents_agent"), replacement.position());
                if (!mob.level().noCollision(replacement, replacement.getBoundingBox().deflate(0.01))) {
                    // Existing body overlaps the same location; block collision is the relevant check.
                    if (mob.level().getBlockCollisions(replacement,replacement.getBoundingBox()).iterator().hasNext()) throw error("new_mob_does_not_fit");
                }
                controller.close("mob_changed");
                replacement.getPersistentData().merge(mob.getPersistentData().copy());
                Variants.spawn(replacement, Nbt.string(mob.getPersistentData(), "too_many_agents_agent"));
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
                ref = ref(mob);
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
        result.addProperty("mob",BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString());
        result.addProperty("variant",Nbt.string(mob.getPersistentData(), "too_many_agents_variant"));
        result.addProperty("mode",state.mode().id);
        // Shared, not copied: no one changes an agent state's behaviors.
        result.add("behaviors",state.behaviors());
        result.addProperty("behavior",state.behavior());
        result.addProperty("reflex",state.reflex());
        result.addProperty("swim",state.swim());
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
        Contained.listen(net.neoforged.bus.api.EventPriority.LOWEST, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class, this::joined);
        // A reload sends every player the datapacks again, naming none.
        Contained.listen(net.neoforged.neoforge.event.OnDatapackSyncEvent.class, event -> {
            if (event.getPlayer() == null) scriptRegistries = null;
        });
    }

    /** A mob joining a level with an agent's tags may be a body; the tick checks that it is one. */
    private void joined(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof Mob mob
            && !Nbt.string(mob.getPersistentData(), "too_many_agents_agent").isBlank()) tagged.add(mob);
    }

    /**
     * Server thread: the mobs in a level carrying an agent's tags, in the order they joined, as the level lists them now:
     * one whose chunk is unloading is left out, and comes back if the chunk stays.
     */
    private List<Mob> tagged(ServerLevel level) {
        var result = new ArrayList<Mob>();
        for (var mobs = tagged.iterator(); mobs.hasNext(); ) {
            var mob = mobs.next();
            if (mob.isRemoved() || mob.level().getServer() != level.getServer()) mobs.remove();
            else if (mob.level() == level && level.getEntity(mob.getUUID()) == mob) result.add(mob);
        }
        return result;
    }

    /** The agent service of the player whose client hosts the world, which calls this directly (see Stations.host). */
    void host(Owner owner) { host = owner; }

    void guest(UUID player, Owner owner) { guests.put(player, owner); }

    /** Server thread: a guest left. Their scripts end with them, and so do the plans those held. */
    void guestLeft(UUID player) {
        guests.remove(player); catalogs.remove(player);
        for (var controller : actions.values()) if (player.equals(ownerId(controller.mob)) && controller.scripted()) controller.releaseScript();
    }

    /** This world as one player reaches it: each call acts for that player. */
    World as(UUID player) {
        var game = this;
        return new World() {
            public boolean isPaused() { return game.isPaused(); }
            public Scope newToolScope(String session) { return game.newToolScope(player, session); }
            public CompletableFuture<JsonObject> callInTurn(Scope scope, Body body, Operation operation, JsonObject args, long expiresAt, ScriptStream stream) {
                return game.callInTurn(scope, body, operation, args, expiresAt, stream);
            }
            public CompletableFuture<JsonObject> call(Body body, String session, Operation operation, JsonObject args) { return game.call(body, session, operation, args); }
            public CompletableFuture<JsonObject> screen(Scope scope, ScreenTools.Caller caller, String tool, JsonObject args, long expiresAt) {
                return game.screen(player, scope, caller, tool, args, expiresAt);
            }
            public void releaseScreenLeases(String thread, String session) { game.releaseScreenLeases(player, thread, session); }
            public void requestActionStop(Body body, String session, String scriptId) { game.requestActionStop(body, session, scriptId); }
            public JsonObject cached(Body body) { return game.cached(body); }
            public int undoable(String agentId) { return game.undoable(agentId); }
            public JsonObject position(Body body) { return game.position(body); }
            public JsonObject settings(Body body) { return game.settings(body); }
            public JsonObject worldInfo() { return game.worldInfo(player); }
            public String stationId(String agentId) { return game.stationId(agentId); }
            public String currentWorldId() { return game.currentWorldId(player); }
            public boolean belongsToCurrentWorld(Body body) { return game.belongsToCurrentWorld(body); }
            public void stationProjects(String instanceId, JsonArray rows) { game.stationProjects(player, instanceId, rows); }
            public CompletableFuture<JsonObject> worldMetadata(String session, long expiresAt) { return game.worldMetadata(player, session, expiresAt); }
            public CompletableFuture<Void> releaseStation(String agentId, String session) { return game.releaseStation(player, agentId, session); }
            public CompletableFuture<Void> releaseArchivedStation(String agentId, String session) { return game.releaseArchivedStation(player, agentId, session); }
            public CompletableFuture<JsonObject> undo(String agentId, String session) { return game.undo(agentId, session); }
            public CompletableFuture<Void> projectRemoved(String projectId, String session) { return game.projectRemoved(player, projectId, session); }
            public CompletableFuture<JsonObject> blockUi(JsonObject request, String session) { return game.blockUi(player, request, session); }
            public CompletableFuture<JsonObject> configureStation(String idOrName, JsonObject fields, String session, long expiresAt) {
                return game.configureStation(player, idOrName, fields, session, expiresAt);
            }
            public CompletableFuture<JsonObject> worldCommand(JsonObject request, String session) { return game.worldCommand(player, request, session); }
            public CompletableFuture<Void> openInventory(Body ref, String session, String agentId, String name) { return game.openInventory(player, ref, session, agentId, name); }
            public CompletableFuture<JsonObject> inventory(Body ref, String session) { return game.inventory(ref, session); }
            public CompletableFuture<Body> updateSettings(Body ref, String session, JsonObject settings) { return game.updateSettings(ref, session, settings); }
            public CompletableFuture<JsonArray> mobs() { return game.mobs(player); }
            public CompletableFuture<String> look(String entityType, String agentId, BlockPos at) { return game.look(player, entityType, agentId, at); }
            public CompletableFuture<Body> spawn(String name, String entityType, String agentId, BlockPos target, String session, long expiresAt,
                                                 BiConsumer<Body, SpawnPoint> remember) {
                return game.spawn(player, name, entityType, agentId, target, session, expiresAt, remember);
            }
            public CompletableFuture<Body> spawnNear(String name, String entityType, String agentId, Body parent, BlockPos target,
                                                     String session, Scope scope, long expiresAt, BiConsumer<Body, SpawnPoint> remember) {
                return game.spawnNear(player, name, entityType, agentId, parent, target, session, scope, expiresAt, remember);
            }
            public CompletableFuture<Body> spawnAtStation(String name, String entityType, String fallbackType, String agentId, String projectId,
                                                          String stationId, String session, Scope scope, long expiresAt, BiConsumer<Body, SpawnPoint> remember) {
                return game.spawnAtStation(player, name, entityType, fallbackType, agentId, projectId, stationId, session, scope, expiresAt, remember);
            }
            public CompletableFuture<Respawn> recoverBody(Body ref, String agentId, JsonObject settings, String session) { return game.recoverBody(player, ref, agentId, settings, session); }
            public CompletableFuture<Respawn> respawnBody(Body ref, String agentId, JsonObject settings, String session) { return game.respawnBody(player, ref, agentId, settings, session); }
            public CompletableFuture<Void> archiveBody(Body ref, String session) { return game.archiveBody(player, ref, session); }
            public CompletableFuture<Respawn> unarchiveBody(Body ref, String agentId, JsonObject settings, String session) {
                return game.unarchiveBody(player, ref, agentId, settings, session);
            }
            public CompletableFuture<Void> removeAgent(Body ref, String session, String agentId, boolean knownRemoved) {
                return game.removeAgent(player, ref, session, agentId, knownRemoved);
            }
            public CompletableFuture<Boolean> tell(String body, String text, String session) { return game.tell(player, body, text, session); }
            public CompletableFuture<Void> say(String body, String text, long askedAgo, String session) { return game.say(player, body, text, askedAgo, session); }
            public void forgetDimension(Body previous) { game.forgetDimension(previous); }
        };
    }

    private boolean guest(UUID player) { return player != null && guests.containsKey(player); }
    private Owner guestOwner(UUID player) { return player == null ? null : guests.get(player); }

    private boolean isHost(UUID player) { return toomanyagents.stations.Stations.isHost(server.get(), player); }

    /** The player a body belongs to, or null for no one (Stations.owner). */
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
                if (AgentRules.isAgent(mob) && Nbt.string(mob.getPersistentData(), "too_many_agents_agent").equals(agentId)
                    && player.equals(ownerId(mob))) bodies.add(mob);
            for (var mob : bodies) removeBody(mob, current, false);
        }
        // Its station too, though its body may be unloaded.
        release(current, player, agentId, false);
    }

    /**
     * Server thread: stops a guest naming an agent that isn't theirs. The host decides from what it knows itself: a body this
     * world made for another player's agent, another player's station it occupies, a body being made for another player,
     * or the host's own records; never from another guest's claims. Unless the guest's records needn't have it yet
     * (unrecorded: it is being made or removed), they must.
     */
    void requireAgent(MinecraftServer current, UUID actor, String agentId, boolean unrecorded) {
        var mine = guestOwner(actor);
        var known = mine == null ? null : mine.records.get();
        boolean foreign = !unrecorded && (known == null || !known.known().contains(agentId));
        if (host != null && host.records.get() instanceof BodyRecords records) foreign |= records.known().contains(agentId);
        for (var other : guests.entrySet()) foreign |= other.getValue() != mine && other.getValue().making.contains(agentId);
        for (var location : AgentLocations.get(current).entries.values())
            foreign |= location.agent().equals(agentId) && !location.ownedBy(actor);
        var stations = StationIndex.get(current);
        var station = stations.occupiedBy(agentId);
        foreign |= station != null && !toomanyagents.stations.Stations.owns(actor, station.owner());
        if (foreign) throw error("not_your_agent");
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
        return location != null && !location.ownedBy(player);
    }

    /** A player's registered owner, or null while they are offline, or for no player. */
    private Owner owner(UUID player) { return isHost(player) ? host : guestOwner(player); }

    Owner owner(Mob mob) { return owner(ownerId(mob)); }

    /** What an owner's agents take from another player, as the owner set it for every other player. */
    Listen listens(UUID owner, UUID player) {
        return player != null && owner(owner) instanceof Owner known ? known.others : Listen.NONE;
    }

    /** Whether an owner's agents hear a player: their own always, any other as the owner set it. */
    boolean hears(UUID owner, UUID player) {
        return owner != null && owner.equals(player) || listens(owner, player) != Listen.NONE;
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
        actions.clear(); byMob.clear(); sights.clear(); unheard.clear(); tagged.clear(); ticking = null; bodySnapshots.clear(); bodyPositions = Map.of(); actionSession = null;
        scriptScoreboard = null;
        scriptRegistries = null;
        worldSources = null;
        deaths.clear();
    }

    CompletableFuture<JsonObject> development(JsonObject request) {
        if (!DevelopmentWorld.ENABLED) return CompletableFuture.failedFuture(error("development_interface_disabled"));
        String session=worldSession.get(),action=request.get("action").getAsString();
        if (action.equals("camera")) return developmentCamera(session, request);
        if (action.equals("pov")) return developmentPov(session);
        // Planning a flight changes nothing, so it runs in any world.
        if (action.equals("flight")) return schedule(session, current -> developmentFlight(player(current, toomanyagents.stations.Stations.host(current)), request));
        return schedule(session, current -> {
            var human = player(current, toomanyagents.stations.Stations.host(current));
            if (!current.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString().equals(DevelopmentWorld.NAME)) throw error("not_development_world");
            return switch (action) {
                case "native_checks" -> DevelopmentChecks.start((ServerLevel) human.level(),human);
                case "presentation", "sounds" -> {
                    var uuid = UUID.fromString(string(request, "bodyUuid", 36));
                    var entity = ((ServerLevel) human.level()).getEntity(uuid);
                    if (!(entity instanceof Mob mob)) throw error("development_body_missing");
                    var ref = ref(mob);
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
                default -> throw error("unknown_development_action");
            };
        });
    }

    /**
     * Plans a flight for a body of a mob type from one point to another without flying it, as often as asked, and says
     * how the planner did: for measuring it. The body is made for this and never enters the world.
     */
    private static JsonObject developmentFlight(ServerPlayer human, JsonObject request) {
        var level = (ServerLevel) human.level();
        var type = java.util.Optional.ofNullable(Identifier.tryParse(string(request, "mob", 80))).flatMap(BuiltInRegistries.ENTITY_TYPE::getOptional).orElseThrow(() -> error("unknown_mob"));
        if (!(Compat.create(type, level) instanceof Mob mob)) throw error("not_a_mob");
        if (request.has("pairs")) return developmentFlights(human, mob, request);
        java.util.function.Function<String, Vec3> point = key -> {
            var p = request.getAsJsonArray(key);
            return new Vec3(p.get(0).getAsDouble(), p.get(1).getAsDouble(), p.get(2).getAsDouble());
        };
        return developmentFlight(mob, point.apply("from"), point.apply("to"), request);
    }

    // Plans between random pairs of points with room for the body around the player, each within a radius of them
    // and up to 30 blocks above or below the ground there: the starts and ends of a stress test.
    private static JsonObject developmentFlights(ServerPlayer human, Mob mob, JsonObject request) {
        var level = (ServerLevel) human.level();
        var random = new java.util.Random(request.has("seed") ? request.get("seed").getAsLong() : 1);
        int pairs = Math.clamp(request.get("pairs").getAsInt(), 1, 500), radius = request.has("radius") ? request.get("radius").getAsInt() : 60;
        java.util.function.Supplier<Vec3> somewhere = () -> {
            for (int attempt = 0; attempt < 200; attempt++) {
                int x = human.getBlockX() + random.nextInt(-radius, radius + 1), z = human.getBlockZ() + random.nextInt(-radius, radius + 1);
                if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
                int ground = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
                int low = request.has("minDy") ? request.get("minDy").getAsInt() : -30, high = request.has("maxDy") ? request.get("maxDy").getAsInt() : 30;
                var feet = new Vec3(x + 0.5, ground + random.nextInt(low, high + 1), z + 0.5);
                if (level.isOutsideBuildHeight(BlockPos.containing(feet))) continue;
                if (level.noCollision(mob, mob.getDimensions(mob.getPose()).makeBoundingBox(feet)) && level.getFluidState(BlockPos.containing(feet)).isEmpty()) return feet;
            }
            throw error("no_room_found");
        };
        var results = new JsonArray();
        for (int i = 0; i < pairs; i++) {
            var from = somewhere.get();
            var to = somewhere.get();
            if (from.distanceTo(to) > FlightRoute.RANGE) { i--; continue; }
            var row = developmentFlight(mob, from, to, request);
            row.remove("waypoints");
            row.add("from", Observations.position(from));
            row.add("to", Observations.position(to));
            row.addProperty("distance", from.distanceTo(to));
            results.add(row);
        }
        var result = new JsonObject();
        result.add("flights", results);
        return result;
    }

    private static JsonObject developmentFlight(Mob mob, Vec3 from, Vec3 to, JsonObject request) {
        mob.setPos(from);
        var pace = request.has("species") && request.get("species").getAsBoolean() ? Gait.flight(mob) : FlightRoute.CREATIVE;
        int repeat = request.has("repeat") ? Math.clamp(request.get("repeat").getAsInt(), 1, 50) : 1;
        var times = new double[repeat];
        FlightRoute route = null;
        FlightRoute.Plan plan = null;
        for (int i = 0; i < repeat; i++) {
            long started = System.nanoTime();
            route = new FlightRoute(mob, to, pace, FlightRoute.Arrival.EXACT);
            plan = route.search(Long.MAX_VALUE);
            times[i] = (System.nanoTime() - started) / 1e6;
        }
        java.util.Arrays.sort(times);
        double length = 0, ticks = 0;
        var at = from;
        for (var leg : plan.waypoints()) { length += at.distanceTo(leg); ticks += pace.time(leg.subtract(at)); at = leg; }
        var result = new JsonObject();
        result.addProperty("outcome", plan.reached() ? "arrived" : plan.failure().name());
        result.addProperty("fastestMs", times[0]);
        result.addProperty("medianMs", times[repeat / 2]);
        result.addProperty("searched", route.searched());
        result.addProperty("legs", plan.waypoints().size());
        result.addProperty("length", length);
        result.addProperty("seconds", ticks / 20);
        result.add("end", Observations.position(plan.end()));
        var legs = new JsonArray();
        for (var leg : plan.waypoints()) legs.add(Observations.position(leg));
        result.add("waypoints", legs);
        return result;
    }

    /** The native fixture body's own view. */
    private CompletableFuture<JsonObject> developmentPov(String session) {
        return schedule(session, current -> {
            if (!current.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString().equals(DevelopmentWorld.NAME)) throw error("not_development_world");
            var level = (ServerLevel) player(current, toomanyagents.stations.Stations.host(current)).level();
            var snapshot = DevelopmentChecks.snapshot();
            if (!snapshot.has("bodyUuid")) throw error("run_native_checks_first");
            var fixture = level.getEntity(UUID.fromString(snapshot.get("bodyUuid").getAsString()));
            if (fixture == null || !Nbt.flag(fixture.getPersistentData(), "too_many_agents_development_fixture", false)) throw error("development_fixture_missing");
            return CameraCapture.capture(level, fixture.getUUID(), CameraCapture.View.EYES, null);
        }).thenCompose(image -> image);
    }

    /** One body's camera image from any viewpoint, or of a plan captured from the world. */
    private CompletableFuture<JsonObject> developmentCamera(String session, JsonObject request) {
        return schedule(session, current -> {
            var level = (ServerLevel) player(current, toomanyagents.stations.Stations.host(current)).level();
            if (!(level.getEntity(UUID.fromString(string(request, "bodyUuid", 36))) instanceof Mob mob)) throw error("development_body_missing");
            CameraCapture.Plan plan = null;
            if (request.has("planFrom")) {
                var a = request.getAsJsonObject("planFrom");
                var b = request.getAsJsonObject("planTo");
                var schematic = Schematic.capture(level, BlockPos.containing(a.get("x").getAsDouble(), a.get("y").getAsDouble(), a.get("z").getAsDouble()),
                    BlockPos.containing(b.get("x").getAsDouble(), b.get("y").getAsDouble(), b.get("z").getAsDouble()), null);
                plan = new CameraCapture.Plan(schematic, new Schematic.Placement(BlockPos.ZERO,
                    net.minecraft.world.level.block.Rotation.NONE, net.minecraft.world.level.block.Mirror.NONE));
            }
            return CameraCapture.capture(level, mob.getUUID(), CameraCapture.View.of(request, plan), byMob.get(mob) instanceof AgentActions controller ? controller.groundSight() : null);
        }).thenCompose(image -> image);
    }

    // Every summonable mob type, found once per world: it builds one of each.
    private record MobTypes(String session, JsonArray types) {}
    private volatile MobTypes mobTypes;

    // Mobs that can't be sent anywhere, pass through walls, can't move, or tear up the world.
    private static final Set<EntityType<?>> NEVER_BODIES = Set.of(EntityTypes.GHAST, EntityTypes.PHANTOM, EntityTypes.BAT, EntityTypes.SLIME,
        EntityTypes.MAGMA_CUBE, EntityTypes.ENDER_DRAGON, EntityTypes.GIANT, EntityTypes.VEX, EntityTypes.SHULKER, EntityTypes.WITHER,
        EntityTypes.SQUID, EntityTypes.GLOW_SQUID/*? if >=26.2 {*/, EntityTypes.HAPPY_GHAST, EntityTypes.SULFUR_CUBE/*?}*/);

    private static boolean bodyType(EntityType<?> type, net.minecraft.world.flag.FeatureFlagSet features) {
        return type.canSummon() && type.canSerialize() && type.isEnabled(features) && !NEVER_BODIES.contains(type);
    }

    CompletableFuture<JsonArray> mobs(UUID actor) {
        var current = server.get();
        var known = mobTypes;
        String session = worldSession.get();
        if (known != null && known.session().equals(session)) return CompletableFuture.completedFuture(known.types().deepCopy());
        return schedule(session, Long.MAX_VALUE, true, ignored -> {
            var level = (ServerLevel) player(current, actor).level();
            var result = new JsonArray();
            BuiltInRegistries.ENTITY_TYPE.stream()
                .filter(type -> bodyType(type, level.enabledFeatures()))
                .sorted(Comparator.comparing(type -> BuiltInRegistries.ENTITY_TYPE.getKey(type).toString()))
                .forEach(type -> {
                    // Factories are the only reliable Mob test for custom types. Never add these probes to the world.
                    try {
                        if (Compat.create(type, level) instanceof Mob) {
                            var entry = new JsonObject();
                            entry.addProperty("id", BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
                            entry.addProperty("label", type.getDescription().getString());
                            result.add(entry);
                        }
                    } catch (RuntimeException | LinkageError exception) {
                        LOG.warn("Cannot inspect NPC body type {}", BuiltInRegistries.ENTITY_TYPE.getKey(type), exception);
                    }
                });
            mobTypes = new MobTypes(session, result);
            return result.deepCopy();
        });
    }

    /** How a new body of this mob for this agent would look at a loaded spot in the player's level, saved; "" when it can't be one. */
    CompletableFuture<String> look(UUID actor, String entityType, String agentId, BlockPos at) {
        return schedule(worldSession.get(), Long.MAX_VALUE, true, current -> {
            var level = (ServerLevel) player(current, actor).level();
            var id = Identifier.tryParse(entityType);
            var type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
            if (type == null || at == null || agentId.isBlank() || !bodyType(type, level.enabledFeatures()) || !level.isLoaded(at)) return "";
            return Variants.look(type, level, agentId, Vec3.atBottomCenterOf(at)).toString();
        });
    }

    static final class SpawnRejected extends IllegalStateException {
        SpawnRejected() { super("spawn_rejected"); }
    }

    /** Spawns beside the player: at target when given, such as where their bow's cast landed, otherwise where they look. */
    CompletableFuture<Body> spawn(UUID actor, String name, String entityType, String agentId, BlockPos target, String expectedSession, long expiresAt,
                                         BiConsumer<Body, SpawnPoint> remember) {
        return schedule(expectedSession, expiresAt, current -> {
            var player = player(current, actor);
            requireRoom(current, actor);
            // A chosen spot, such as where its ghost stood, is used as is; otherwise it appears where the player looks, clear of them.
            var mob = target != null ? createBody((ServerLevel) player.level(), null, target, name, entityType, agentId, actor)
                : createBody((ServerLevel) player.level(), player, lookedAt(player), name, entityType, agentId, actor);
            // Face the player who spawned it.
            float yaw = (float) (Math.toDegrees(Math.atan2(player.getZ() - mob.getZ(), player.getX() - mob.getX())) - 90);
            mob.snapTo(mob.getX(), mob.getY(), mob.getZ(), yaw, 0);
            mob.setYHeadRot(yaw);
            mob.setYBodyRot(yaw);
            return spawned(mob, remember);
        });
    }

    /** Server thread: refuses a new body once the player's agents have as many in this world as its rule allows. */
    private void requireRoom(MinecraftServer current, UUID player) {
        int most = AgentRules.limit(current, AgentRules.BODIES);
        if (AgentLocations.get(current).bodies(player, world(current)) >= most)
            throw error(toomanyagents.stations.Stations.limitReached(most, most == 1 ? "agent" : "agents", "agentBodiesPerPlayer"));
    }

    /** Server thread: adds a body this world made, recorded first, so it counts as an agent's from the moment it joins. */
    private static boolean addBody(ServerLevel level, Mob mob) {
        var locations = AgentLocations.get(level.getServer());
        var before = locations.entries.get(mob.getUUID());
        var died = locations.died.get(mob.getUUID());
        locations.observe(mob);
        if (level.addFreshEntity(mob)) return true;
        // Joining forgets what it died with, even when another mod then keeps it out.
        if (died != null) locations.died.put(mob.getUUID(), died);
        if (before == null) locations.remove(mob.getUUID());
        else locations.entries.put(mob.getUUID(), before);
        return false;
    }

    /** Adds a body createBody made. Only once it is in the world does it wait for its guest's records to name its agent. */
    private boolean addNewBody(ServerLevel level, Mob mob) {
        if (!addBody(level, mob)) return false;
        if (guestOwner(ownerId(mob)) instanceof Owner guest) guest.making.add(Nbt.string(mob.getPersistentData(), "too_many_agents_agent"));
        return true;
    }

    /** Server thread: adds a spawned body, once its owner remembers where it first stands. */
    private Body spawned(Mob mob, BiConsumer<Body, SpawnPoint> remember) {
        var ref = ref(mob);
        remember.accept(ref, SpawnPoint.of(mob));
        if (!addNewBody((ServerLevel) mob.level(), mob)) throw new SpawnRejected();
        return ref;
    }

    /** Spawns beside the calling agent: near target when given, which must be within its navigation radius, otherwise in front of it. */
    CompletableFuture<Body> spawnNear(UUID actor, String name, String entityType, String agentId, Body parent, BlockPos target,
                                             String expectedSession, World.Scope turn, long expiresAt, BiConsumer<Body, SpawnPoint> remember) {
        var callerScope = own(turn);
        var ready = prepareBody(parent, expectedSession, callerScope, expiresAt, target == null ? 16 : 0);
        if (target != null) ready = ready.thenCompose(loaded -> schedule(expectedSession, expiresAt, current -> {
            var anchor = body(current, parent);
            if (anchor.position().distanceToSqr(Vec3.atBottomCenterOf(target)) > 64 * 64) throw error(AgentActions.tooFar(false, 64));
            return RemoteChunks.get(current).prepare((ServerLevel) anchor.level(), target, 16, ownerKey(actor),
                () -> live(current, expectedSession, expiresAt, callerScope));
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
            return spawned(mob, remember);
        }));
    }

    /**
     * Claims a free station in the agent's project and spawns the body inside its area, as one step: a body that
     * can't be added leaves the station free. Prepare its terrain before claiming it. A blank entity type uses the station's body,
     * then the given fallback.
     */
    CompletableFuture<Body> spawnAtStation(UUID actor, String name, String entityType, String fallbackType, String agentId, String projectId,
                                                  String stationId, String expectedSession, World.Scope turn, long expiresAt, BiConsumer<Body, SpawnPoint> remember) {
        var callerScope = own(turn);
        return schedule(expectedSession, expiresAt, current -> {
            var entry = StationIndex.get(current).find(stationId);
            if (entry == null) throw error("That station no longer exists.");
            String refusal = toomanyagents.stations.Stations.refusal(current, actor, entry.owner(), "station", entry.station().name());
            if (refusal != null) throw error(refusal);
            if (!entry.station().projectId().equals(projectId)) throw error("That station belongs to another project.");
            var level = StationIndex.level(current, entry);
            if (level == null) throw error("That station's dimension no longer exists.");
            return RemoteChunks.get(current).prepare(level, entry.pos(), 16, ownerKey(actor), () -> live(current, expectedSession, expiresAt, callerScope));
        }).thenCompose(ready -> ready).thenCompose(ignored -> schedule(expectedSession, expiresAt, current -> {
            synchronized (queueLock) {
                if (callerScope != null && callerScope.closed != null) throw error(callerScope.closed);
            }
            requireRoom(current, actor);
            var index = StationIndex.get(current);
            var entry = index.claim(current, stationId, actor, agentId, projectId);
            try {
                var level = StationIndex.level(current, entry);
                String type = !entityType.isBlank() ? entityType : !entry.station().mob().isBlank() ? entry.station().mob() : fallbackType;
                // Search outward from standing on the station block, inside its area.
                return spawned(createBody(level, null, entry.pos().above(), name, type, agentId, actor), remember);
            } catch (RuntimeException failure) {
                index.release(current, agentId);
                throw failure;
            }
        }));
    }

    /** The space in front of the block face under the player's crosshair, or null when not looking at a block. */
    private static BlockPos lookedAt(ServerPlayer player) {
        return player.pick(64, 1, false) instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK ? hit.getBlockPos().relative(hit.getDirection()) : null;
    }

    /** A new body of owner's near the anchor, or near target when given; the anchor may be null only with a target. */
    private Mob createBody(ServerLevel level, Entity anchor, BlockPos target, String name, String entityType, String agentId, UUID owner) {
        // A body's name is made fit, not refused: an agent named before these rules still gets its body back.
        name = toomanyagents.stations.Station.printable(name, 80, false).strip();
        if (name.isEmpty()) name = "Agent";
        if (agentId == null || agentId.isBlank()) throw error("invalid_agent_id");
        var id = Identifier.tryParse(entityType);
        if (id == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(id)) throw error("unknown_entity_type: " + entityType);
        var type = BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElseThrow();
        if (!bodyType(type, level.enabledFeatures())) throw error("entity_type_not_spawnable: " + entityType);
        if (!(Compat.create(type, level) instanceof Mob mob)) throw error("entity_type_is_not_a_mob: " + entityType);
        // Another mod's mob is initialized where it is meant to stand, and may change size, so it is placed after.
        Variants.initialize(mob, agentId, Vec3.atBottomCenterOf(target != null ? target : anchor.blockPosition()));
        mob.setCustomName(Component.literal(name));
        mob.setCustomNameVisible(true);
        mob.setPersistenceRequired();
        mob.setPermanentlyInvulnerable(true);
        mob.setNoAi(true);
        playerFloors(mob);
        mob.getPersistentData().putString("too_many_agents_agent", agentId);
        mob.getPersistentData().putString("too_many_agents_world",WorldState.get(level.getServer()).id());
        tag(mob, owner);
        // A stationed body starts inside its station's area.
        placeNear(level, anchor, target, mob, box(level.getServer(), agentId, level.dimension().identifier().toString()));
        Variants.spawn(mob, agentId);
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
        if (hands == null || playerSpared(hands.level().getServer(), source)) { event.setCanceled(true); return; }
        float amount = source.type().scaling().getScalingFunction().scaleDamage(source, hands, event.getAmount(), hands.level().getDifficulty());
        if (amount <= 0) event.setCanceled(true);
        else event.setAmount(amount);
    }

    /** A body that can't be hurt is still pushed by a hit, as a punch pushes a mob, so players can move it about. */
    void punched(net.minecraft.world.entity.player.Player attacker, Entity target) {
        if (!(target instanceof Mob mob) || !AgentRules.isAgent(mob) || mob.level().getServer() != server.get() || mortal(mob)) return;
        // Once per hurt cooldown, as a hit that hurts is.
        if (mob.damageCooldownTime > 10) return;
        mob.damageCooldownTime = 20;
        double x = attacker.getX() - mob.getX(), z = attacker.getZ() - mob.getZ();
        mob.knockback(0.4, x, z /*? if >=26.3 {*/, mob.damageSources().playerAttack(attacker), 0 /*?}*/);
    }

    // Damage only the body's species takes: drying out, drowning in air or rain, melting without fire.
    private static boolean speciesOnly(Mob mob, net.minecraft.world.damagesource.DamageSource source) {
        if (source.is(net.minecraft.world.damagesource.DamageTypes.DRY_OUT)) return true;
        if (source.is(net.minecraft.world.damagesource.DamageTypes.DROWN))
            return !mob.isEyeInFluid(net.minecraft.tags.FluidTags.WATER) || mob.getAirSupply() > 0;
        return source.is(net.minecraft.world.damagesource.DamageTypes.ON_FIRE) && !mob.isOnFire();
    }

    // The gamerules that spare players damage, as in Player.isInvulnerableTo; the hands can't ask it, since FakePlayer is always invulnerable.
    private static boolean playerSpared(MinecraftServer server, net.minecraft.world.damagesource.DamageSource source) {
        return source.is(net.minecraft.tags.DamageTypeTags.IS_DROWNING) && !AgentRules.DROWNING_DAMAGE.on(server)
            || source.is(net.minecraft.tags.DamageTypeTags.IS_FALL) && !AgentRules.FALL_DAMAGE.on(server)
            || source.is(net.minecraft.tags.DamageTypeTags.IS_FIRE) && !AgentRules.FIRE_DAMAGE.on(server)
            || source.is(net.minecraft.tags.DamageTypeTags.IS_FREEZING) && !AgentRules.FREEZE_DAMAGE.on(server);
    }

    /** Damage wears a mortal body's armor and tires it, as it does a player. */
    void bodyHurt(net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof Mob mob) || !mortal(mob)) return;
        var hands = hands(mob);
        if (hands == null) return;
        if (!event.getSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_ARMOR)) {
            // Armor wears by the damage it was given, before its own and later reductions.
            float worn = event.getHealthDamage();
            for (var reduction : List.of(net.neoforged.neoforge.common.damagesource.DamageContainer.Reduction.ARMOR,
                    net.neoforged.neoforge.common.damagesource.DamageContainer.Reduction.ENCHANTMENTS,
                    net.neoforged.neoforge.common.damagesource.DamageContainer.Reduction.MOB_EFFECTS,
                    net.neoforged.neoforge.common.damagesource.DamageContainer.Reduction.ABSORPTION))
                worn += event.getReduction(reduction);
            hands.wearArmor(event.getSource(), worn);
        }
        // As for players, a hit that absorption or armor fully stopped neither tires nor counts as hurt.
        if (event.getHealthDamage() <= 0) return;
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
        //? if >=1.21.5 {
        var blocks = shield.get(net.minecraft.core.component.DataComponents.BLOCKS_ATTACKS);
        int wear = event.shieldDamage() >= 0 ? event.shieldDamage() : blocks == null ? 0 : blocks.itemDamage().apply(event.getBlockedDamage());
        if (wear > 0) shield.hurtAndBreak(wear, level, mob, item -> mob.stopUsingItem());
        //?} else
        //if (event.shieldDamage() >= 3) shield.hurtAndBreak(1 + net.minecraft.util.Mth.floor(event.shieldDamage()), level, mob, item -> mob.stopUsingItem());
        var source = event.getDamageSource();
        if (!source.is(net.minecraft.tags.DamageTypeTags.IS_PROJECTILE) && source.getDirectEntity() instanceof LivingEntity attacker
            && attacker./*? if >=1.21.5 {*/getSecondsToDisableBlocking() > 0/*?} else {*//*canDisableShield()*//*?}*/ && !shield.isEmpty() && hands(mob) instanceof AgentHands hands) {
            Compat.cooldown(hands, shield, 100);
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

    /**
     * Without hunting, mobs leave agents alone unless an agent angered them. What goes for the player behind a deed, as
     * the bees of a robbed hive do and whatever its arrow hit, goes for the agent's body: its hands are that player, and
     * aren't in the world to be found. Nothing looks for hands, so that is always an agent's own doing.
     */
    void changeTarget(net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent event) {
        var target = event.getNewAboutToBeSetTarget();
        if (target instanceof AgentHands hands) { event.setNewAboutToBeSetTarget(hands.body()); return; }
        if (target == null || !AgentRules.isAgent(target)
            || !(target.level() instanceof ServerLevel level) || AgentRules.HOSTILES_HUNT.on(level.getServer())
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
        if (animation == net.minecraft.world.item.ItemUseAnimation.EAT || animation == net.minecraft.world.item.ItemUseAnimation.DRINK)
            entityEvent("entityEat", entity, null, null);
        if (byMob.get(entity) instanceof AgentActions controller) controller.hands.nativeUseFinished(event);
    }

    /**
     * A destroyed body is lost until it exists again. Its owner is told on the next tick, and again on each later connection
     * while their agents still name it, since a message to a player whose connection just died is lost too.
     */
    void bodyLeft(Entity entity) {
        if (destroyedBody(entity) != null) AgentLocations.get(entity.level().getServer()).lost(entity.getUUID(), true);
        // A body that unloads, as one teleported where nothing is loaded, is recorded where it went.
        else if (entity instanceof Mob mob && mob.level() instanceof ServerLevel level && AgentRules.isAgent(mob)
            && (mob.getRemovalReason() == null || mob.getRemovalReason() == Entity.RemovalReason.UNLOADED_TO_CHUNK))
            AgentLocations.get(level.getServer()).observe(mob);
    }

    /** Only destructive removal proves loss; chunk unloading and dimension changes do not. */
    private Body destroyedBody(Entity entity) {
        if (!(entity instanceof Mob mob) || !(mob.level() instanceof ServerLevel level)
            || mob.getRemovalReason() == null || !mob.getRemovalReason().shouldDestroy()
            || !AgentRules.isAgent(mob)
            || Nbt.flag(mob.getPersistentData(), "too_many_agents_removing", false)) return null;
        return ref(mob);
    }

    /** Close hands before vanilla copies the entity and its saved inventory to another dimension. */
    void changingDimension(Entity entity, ResourceKey<net.minecraft.world.level.Level> destination) {
        if (!(entity instanceof Mob mob) || !(mob.level() instanceof ServerLevel level)
            || level.getServer() != server.get() || destination.equals(level.dimension())
            || !AgentRules.isAgent(mob)
            || !Nbt.string(mob.getPersistentData(), "too_many_agents_world").equals(world(level.getServer()))) return;
        forgetDimension(ref(mob));
    }

    /** Server thread only. Revoke old-reference work without running completion callbacks under queueLock. */
    void forgetDimension(Body previous) {
        var controller = drop(previous);
        if (controller != null) controller.close("character_dimension_changed");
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
        for (var call : rejected) call.result.completeExceptionally(error("character_dimension_changed"));
    }

    /** The body the agent has now: the lost one made again, or another when this world no longer records it (freshBody). */
    CompletableFuture<Respawn> recoverBody(UUID actor, Body ref, String agentId, JsonObject settings, String expectedSession) {
        var saved = settings.deepCopy();
        return schedule(expectedSession, current -> {
            if (!Objects.equals(ref.world(), world(current))) throw error("character_world_mismatch");
            if (!reusable(current, actor, UUID.fromString(ref.entityUuid()), agentId))
                return freshBody(current, actor, agentId, string(saved, "name", 80), string(saved, "mob", 200), variant(saved), "lost");
            // Reusing the UUID also makes recovery safe if its last save was interrupted.
            for (var level : current.getAllLevels()) {
                var existing = level.getEntity(UUID.fromString(ref.entityUuid()));
                if (existing != null) {
                    if (!(existing instanceof Mob mob) || !mob.isAlive() || !agentId.equals(Nbt.string(mob.getPersistentData(), "too_many_agents_agent")))
                        throw error("character_recovery_conflict");
                    cacheBody(ref, mob);
                    return new Respawn(ref, "");
                }
            }
            requireRoom(current, actor);
            var player = player(current, actor);
            if (!player.level().dimension().identifier().toString().equals(ref.dimension()))
                throw error("Go to the agent's dimension to restore it.");
            var mob = createBody((ServerLevel) player.level(), player, null, string(saved,"name",80), string(saved, "mob", 200), agentId, actor);
            mob.setUUID(UUID.fromString(ref.entityUuid()));
            asItDied(current, mob, saved);
            if (!addNewBody((ServerLevel) player.level(), mob)) throw error("character_recovery_spawn_rejected");
            deaths.remove(mob.getUUID());
            cacheBody(ref, mob);
            return new Respawn(ref, "");
        });
    }

    /**
     * Server thread: for an agent whose old body (lost or archived, the kind) this world no longer records, the body this
     * world has for it, as one a copy of the world made or one whose answer never reached its owner, or else a new one
     * beside the player, chosen here, never by the owner. Only a new one has something to tell its agent.
     */
    private Respawn freshBody(MinecraftServer current, UUID actor, String agentId, String name, String type, String variant, String kind) {
        var locations = AgentLocations.get(current);
        if (locations.body(agentId, actor) instanceof UUID made)
            return new Respawn(new Body(made.toString(), world(current), locations.entries.get(made).dimension()), "");
        requireRoom(current, actor);
        var player = player(current, actor);
        var mob = createBody((ServerLevel) player.level(), player, null, name, type, agentId, actor);
        Variants.apply(mob, variant);
        if (!addNewBody((ServerLevel) player.level(), mob)) throw error("character_recovery_spawn_rejected");
        var ref = ref(mob);
        cacheBody(ref, mob);
        return new Respawn(ref, "This world no longer kept your " + kind + " character, so you're back as a new one beside your player. Your ender chest, experience and health start over.");
    }

    CompletableFuture<JsonObject> call(Body body, String expectedSession, Operation operation, JsonObject args) {
        // Do not allow callers to mutate queued arguments after validation.
        var arguments = args == null ? new JsonObject() : args.deepCopy();
        return schedule(expectedSession, current -> prepareOperation(current, body, operation, arguments,
            () -> live(current, expectedSession, Long.MAX_VALUE, null)))
            .thenCompose(Function.identity()).thenCompose(ready -> {
        if (scriptWait(operation, arguments))
            return schedule(expectedSession, current -> awaitScript(current, body, arguments)).thenCompose(Function.identity());
        return schedule(expectedSession, current -> executeOperation(current, body, operation, arguments));
        });
    }

    /**
     * Server thread: a body made again under an old UUID may reuse only one this world recorded for the actor's agent, or
     * one whose death names them: any other entity's UUID would delete that entity, or lock a player out. False for an id
     * this world has no record of, whose agent gets a fresh body instead.
     */
    private boolean reusable(MinecraftServer current, UUID actor, UUID id, String agentId) {
        var location = AgentLocations.get(current).entries.get(id);
        var death = deaths.get(id);
        if (location != null && location.agent().equals(agentId) && location.ownedBy(actor)) return true;
        if (death != null && death.agent().equals(agentId) && Objects.equals(death.owner(), actor)) return true;
        if (location != null || death != null) throw error("That character was never this agent's.");
        return false;
    }

    static int workingRadius(MinecraftServer current) { return AgentRules.workingDistance(current); }

    private CompletableFuture<Void> prepareOperation(MinecraftServer current, Body ref, Operation operation, JsonObject args, BooleanSupplier valid) {
        CompletableFuture<Void> prepared;
        try { prepared = prepareBody(current, ref, workingRadius(current), valid); }
        catch (ScriptRequestRejection dead) {
            // A script refused because its body died has told its agent, so the turn's next script isn't refused again.
            if (operation == Operation.SCRIPT && dead.code.equals("character_dead")) unheard.remove(UUID.fromString(ref.entityUuid()));
            throw dead;
        }
        return prepared.thenCompose(ready -> {
            if (!valid.getAsBoolean()) throw error("world_request_cancelled");
            var mob = body(current, ref);
            var level = (ServerLevel) mob.level();
            var action = operation == Operation.SCRIPT && "action".equals(JsonState.text(args,"operation")) ? args.getAsJsonObject("action") : null;
            if (action != null && "chat".equals(JsonState.text(action,"type")) && !action.has("target") && !action.has("to")
                && JsonState.text(action,"message").startsWith("/"))
                return prepareCommand(current, mob, JsonState.text(action,"message"), valid);
            if (action != null && action.has("position") && !"look".equals(JsonState.text(action, "type"))) {
                var target = AgentActions.position(action);
                // Nothing has started yet, so a script can catch these and go on.
                boolean flight = "creative_fly".equals(JsonState.text(action, "type"));
                int radius = flight ? FlightRoute.RANGE : 64;
                if (mob.position().distanceToSqr(target) > radius * radius)
                    throw ScriptRequestRejection.beforeStart(AgentActions.tooFar(flight || Gait.flies(mob), radius));
                var point = BlockPos.containing(target);
                var from = mob.blockPosition();
                var min = new BlockPos(Math.min(from.getX(), point.getX()) - 2, Math.min(from.getY(), point.getY()), Math.min(from.getZ(), point.getZ()) - 2);
                var max = new BlockPos(Math.max(from.getX(), point.getX()) + 2, Math.max(from.getY(), point.getY()), Math.max(from.getZ(), point.getZ()) + 2);
                return RemoteChunks.get(current).prepareBox(level, min, max, ownerKey(ownerId(mob)), valid);
            }
            return CompletableFuture.completedFuture(null);
        });
    }

    /** Explicit block commands have bounded coordinates. Selectors and execute redirects retain vanilla semantics. */
    private CompletableFuture<Void> prepareCommand(MinecraftServer current, Mob mob, String command, BooleanSupplier valid) {
        // Nothing has started yet, so a script can catch this and go on.
        if (!agentState(mob).mode().commands) throw ScriptRequestRejection.beforeStart(NO_COMMANDS);
        String text = command.strip();
        if (text.startsWith("/")) text = text.substring(1);
        String root = text.split(" ", 2)[0];
        if (!Set.of("setblock", "fill", "data").contains(root)) return CompletableFuture.completedFuture(null);
        var source = player(current, ownerId(mob)).createCommandSourceStack().withEntity(mob).withLevel((ServerLevel) mob.level())
            .withPosition(mob.position()).withRotation(mob.getRotationVector());
        //? if >=26.4 {
        var parsed = current.getCommands().parseBox().parse(text, net.minecraft.commands.ParseContext.of(source)).getParseResults();
        //?} else
        //var parsed = current.getCommands().getDispatcher().parse(text, source);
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
        return RemoteChunks.get(current).prepareBox((ServerLevel) mob.level(), min, max, ownerKey(ownerId(mob)), valid);
    }

    private CompletableFuture<Void> prepareBody(Body ref, String session, ToolScope scope, long expiresAt, int radius) {
        return schedule(session, expiresAt, current -> prepareBody(current, ref, radius, () -> live(current, session, expiresAt, scope)))
            .thenCompose(Function.identity());
    }

    private CompletableFuture<Void> prepareBody(MinecraftServer current, Body ref, int radius, BooleanSupplier valid) {
        if (ref == null || !Objects.equals(ref.world(), world(current))) throw error("character_world_mismatch");
        var level = current.getLevel(ResourceKey.create(Registries.DIMENSION, Identifier.parse(ref.dimension())));
        if (level == null) throw error("character_dimension_unavailable");
        var id = UUID.fromString(ref.entityUuid());
        var entity = level.getEntity(id);
        var locations = AgentLocations.get(current);
        var location = locations.entries.get(id);
        if (entity == null && deaths.get(id) instanceof Death death) throw ScriptRequestRejection.bodyDead(death.notice());
        if (entity == null && (location == null || !Objects.equals(location.world(), world(current))
            || !location.dimension().equals(ref.dimension()))) throw ScriptRequestRejection.bodyUnavailable();
        String owner = ownerKey(entity == null ? location.owner() : ownerId(entity));
        var ready = RemoteChunks.get(current).prepare(level, entity == null ? location.center() : entity.blockPosition(), radius, owner, valid);
        // A body put away while its owner was away is back as soon as its area is loaded.
        return entity == null && locations.away.containsKey(id) ? ready.thenRun(() -> giveBack(current, id)) : ready;
    }

    /** Whether work begun in this world session may go on: the same server and session, before expiresAt, its scope (if any) open. */
    private boolean live(MinecraftServer current, String session, long expiresAt, ToolScope scope) {
        synchronized (queueLock) {
            return server.get() == current && Objects.equals(session, worldSession.get()) && !expired(expiresAt) && (scope == null || scope.closed == null);
        }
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
        var level = (ServerLevel) mob.level();
        // First, as this is when the body looks around: which entities it sees goes by the ground it knows.
        var columns = controller.columns.snapshot(level, mob, workingRadius(current), controller.groundSight());
        var snapshot = observe(current, controller);
        var worldState = new JsonObject();
        // Decimal strings preserve all signed-long bits through JSON/QuickJS.
        worldState.addProperty("dayTime", Long.toString(level./*? if >=26.1 {*/getOverworldClockTime()/*?} else {*//*getDayTime()*//*?}*/));
        worldState.addProperty("gameTime", Long.toString(level.getGameTime()));
        worldState.addProperty("doDaylightCycle", AgentRules.DAYLIGHT.on(current));
        worldState.addProperty("isRaining", level.isRaining());
        worldState.addProperty("rainState", level.getRainLevel(1.0F));
        // getThunderLevel multiplies by rain; it is not the raw protocol value.
        worldState.addProperty("thunderState", level.thunderLevel);
        worldState.addProperty("difficulty", level.getDifficulty().getSerializedName());
        worldState.addProperty("hardcore", current.isHardcore());
        var spawn = level./*? if >=1.21.9 {*/getRespawnData().pos()/*?} else {*//*getSharedSpawnPos()*//*?}*/;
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
        snapshot.add("columnView", columns);
        snapshot.addProperty("minY", mob.level().getMinY());
        snapshot.addProperty("height", mob.level().getHeight());
        snapshot.addProperty("revision", controller.nextSnapshotRevision());
        snapshot.addProperty("completedActionSequence", controller.completedActionSequence());
        return snapshot;
    }

    private JsonObject executeOperation(MinecraftServer current, Body body, Operation operation, JsonObject arguments) {
        var mob = body(current, body);
        var controller = actions(body,mob);
        return switch (operation) {
            // A pack's reload runs other queued server work while it blocks, which must not count as this agent's edits.
            case SCRIPT -> "pack".equals(JsonState.text(arguments, "operation")) ? script(current, body, mob, controller, arguments)
                : AgentEdits.as(controller.hands, agentState(mob).active(), () -> script(current, body, mob, controller, arguments));
            case SCREEN_LIST, SCREEN_OPEN, SCREEN_CDP, SCREEN_SCREENSHOT, SCREEN_ERASE, SCREEN_CLOSE -> throw error("screen_tools_use_their_own_callback");
        };
    }

    private JsonObject script(MinecraftServer current, Body body, Mob mob, AgentActions controller, JsonObject args) {
        String id = string(args, "scriptId", 80);
        String operation = string(args, "operation", 40);
        if (operation.equals("end")) { controller.endScript(id); return new JsonObject(); }
        if (operation.equals("begin")) {
            int timeout = args.get("timeoutMs").getAsInt();
            boolean idle = args.has("idle") && args.get("idle").getAsBoolean();
            // Its agent may not know yet that it died since its last script; a turn that has finished since was told.
            var missed = idle ? null : unheard.remove(mob.getUUID());
            if (missed != null && agentState(mob).finishedAt() < missed.at())
                throw ScriptRequestRejection.of("character_dead", "character_dead: " + missed.told()
                    + " That was after your last script, so this one didn't run: check where you are now before you send it again.");
            controller.claimScript(id, timeout, idle);
        } else controller.requireScript(id);
        return switch (operation) {
            case "begin", "snapshot" -> {
                var snapshot = scriptSnapshot(current, mob, controller);
                if (operation.equals("begin")) {
                    var registries = scriptRegistries((ServerLevel) mob.level());
                    snapshot.add("itemRegistries", registries.items());
                    snapshot.add("registryCodecs", registries.codecs());
                    snapshot.addProperty("gameData", registries.gameData().fingerprint());
                    snapshot.add("recipes", registries.recipes());
                }
                yield snapshot;
            }
            case "configureProjectBlock" -> {
                var block = ScriptStations.configureProjectBlock(mob,args,ownerId(mob));
                // The guest waits for a stream frame captured after this server-thread mutation.
                yield JsonState.object("block",block,"revision",controller.nextSnapshotRevision());
            }
            case "findPath" -> controller.findPath(args);
            case "agents" -> agents(current, mob);
            case "pack" -> holdingClock(() -> Packs.run(current, agentState(mob).modder(), Nbt.string(mob.getPersistentData(), "too_many_agents_agent"), args,
                () -> controller.holdsScript(id)));
            // After a pack change: the reload dropped the old registries, so these are the new recipes.
            case "recipes" -> JsonState.object("recipes", scriptRegistries((ServerLevel) mob.level()).recipes());
            // The tables begin named by their fingerprint, for a plugin that doesn't have them yet.
            case "gameData" -> scriptRegistries((ServerLevel) mob.level()).gameData().tables();
            case "resumeBehavior" -> { controller.resumeBehavior(); yield new JsonObject(); }
            case "schematic" -> {
                var plan = controller.plan(args);
                requirePlanRoom(mob, plan);
                yield controller.keep(plan, args.has("blocks"));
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

    /**
     * Server thread: the other agents this body can reach. Its player's at any distance, where each is when loaded,
     * else only the dimension it was last in; other players' only within the working distance, as players can't see
     * each other across the map, with what they're doing.
     */
    private JsonObject agents(MinecraftServer current, Mob self) {
        var me = ownerId(self);
        var rows = new JsonArray();
        if (me == null) return JsonState.object("agents", rows);
        double range = workingRadius(current);
        for (var entry : AgentLocations.get(current).entries.entrySet()) {
            var location = entry.getValue();
            if (entry.getKey().equals(self.getUUID())) continue;
            boolean mine = location.ownedBy(me);
            net.minecraft.world.entity.Entity body = null;
            for (var level : current.getAllLevels()) {
                var found = level.getEntity(entry.getKey());
                if (found != null && found.isAlive()) body = found;
            }
            if (!mine && (body == null || body.level() != self.level() || body.distanceToSqr(self) > range * range)) continue;
            var row = JsonState.object("id", location.agent(), "mine", mine,
                "dimension", body == null ? location.dimension() : body.level().dimension().identifier().toString());
            if (location.owner() != null) row.addProperty("owner", toomanyagents.stations.Stations.ownerName(current, location.owner()));
            if (body != null) {
                row.addProperty("name", body.getName().getString());
                var position = new JsonArray();
                position.add(body.getX());
                position.add(body.getY());
                position.add(body.getZ());
                row.add("position", position);
            }
            if (!mine) {
                var state = owner(location.owner()) instanceof Owner known ? known.states.get().get(location.agent()) : null;
                if (state == null) continue;
                row.addProperty("status", switch (state.activity()) { case "working" -> "working"; case "wants_you" -> "waiting"; default -> "idle"; });
            }
            rows.add(row);
        }
        return JsonState.object("agents", rows);
    }

    /** The server's registries as a script's begin gives them. Every begin shares them, so they are read-only. */
    private record ScriptRegistries(MinecraftServer server, JsonObject items, JsonArray codecs, GameData gameData, JsonArray recipes) {}
    /** The game's static tables, which scripts read, and a fingerprint that changes with them. */
    private record GameData(JsonObject tables, String fingerprint) {
        static GameData of(ServerLevel level) {
            var tables = ScriptGameData.build(level);
            var digest = com.google.common.hash.Hashing.sha256().hashString(JsonState.wire(tables), java.nio.charset.StandardCharsets.UTF_8).toString();
            return new GameData(tables, digest);
        }
    }
    // Server thread: built once per server, whose registries are fixed while it runs; dropped when it stops or reloads.
    private ScriptRegistries scriptRegistries;

    private ScriptRegistries scriptRegistries(ServerLevel level) {
        var known = scriptRegistries;
        if (known != null && known.server() == level.getServer()) return known;
        scriptRegistries = new ScriptRegistries(level.getServer(), ScriptItems.registries(level), ScriptRegistryData.snapshot(level),
            GameData.of(level), ScriptRecipes.snapshot(level.getServer()));
        return scriptRegistries;
    }

    /** The most memory one player's agents' loaded plans may take here, across all their bodies: two of the largest. */
    private static final long MAX_PLAN_BYTES = 2 * AgentActions.PLAN_LIMIT;
    // Schematic files are unpacked and upgraded here, one at a time, never on the server thread.
    private static final java.util.concurrent.ExecutorService PLANS = java.util.concurrent.Executors.newSingleThreadExecutor(work -> {
        var thread = new Thread(work, "too_many_agents-plans");
        thread.setDaemon(true);
        return thread;
    });

    /** Server thread: a player's plans, across all their bodies, stay within MAX_PLAN_BYTES. */
    private void requirePlanRoom(Mob mob, Schematic plan) {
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
        var blocks = ((ServerLevel) mob.level()).registryAccess().lookupOrThrow(Registries.BLOCK);
        var fixer = current.getFixerUpper();
        CompletableFuture<Schematic> read;
        try { read = CompletableFuture.supplyAsync(() -> Schematic.read(java.util.Base64.getDecoder().decode(base64), blocks, fixer, AgentActions.PLAN_LIMIT), PLANS); }
        catch (RuntimeException rejected) { read = CompletableFuture.failedFuture(rejected); }
        return read.thenCompose(plan -> schedule(call.scope.session, Long.MAX_VALUE, true, now -> {
                var body = body(now, call.body);
                var held = actions(call.body, body);
                held.requireScript(scriptId);
                requirePlanRoom(body, plan);
                return held.keep(plan, false);
            }));
    }

    /** Server thread: the body's agent state, or idle with no project before AgentService has loaded. */
    AgentState agentState(Mob mob) {
        if (mob == ticking) return tickingState;
        var owner = owner(mob);
        var states = owner == null ? null : ownerStates.get(owner);
        var state = states == null ? null : states.get(Nbt.string(mob.getPersistentData(), "too_many_agents_agent"));
        if (state == null) return new AgentState("", "idle", false, 0, null, "", false, BodySettings.Mode.SURVIVAL, false, "stand", "flee", "on", new JsonObject());
        // An agent gets no more of the game than its owner has. Operators choose freely: with cheats on, that is the singleplayer player.
        var player = mob.level().getServer().getPlayerList().getPlayer(ownerId(mob));
        var cap = player != null ? BodySettings.cap(player.gameMode.getGameModeForPlayer(), player.gameMode.getPreviousGameModeForPlayer(), Compat.gamemaster(player)) : null;
        return !state.mode().above(cap) ? state : new AgentState(state.projectId(), state.activity(), state.minecraftAccess(), state.finishedAt(),
            state.body(), state.threadId(), state.active(), cap, state.modder(), state.behavior(), state.reflex(), state.swim(), state.behaviors());
    }

    /** Server thread: the box confining this body, its station's area, or null. */
    BodyBox box(Mob mob) {
        return box(mob.level().getServer(), Nbt.string(mob.getPersistentData(), "too_many_agents_agent"), mob.level().dimension().identifier().toString());
    }

    /** Server thread: an agent's station area when it is in this dimension, else null. Only stationed agents are confined. */
    static BodyBox box(MinecraftServer current, String agentId, String dimension) {
        var entry = StationIndex.get(current).occupiedBy(agentId);
        return entry != null && entry.dimension().equals(dimension) ? BodyBox.of(entry) : null;
    }

    /** Notes a body's variants on it, for its owner's record of it: when it joins a level, and when a player's click changes them. */
    static void remember(Mob body) {
        body.getPersistentData().putString("too_many_agents_variant", Variants.of(body));
    }

    /** Called on the server's EntityJoinLevelEvent, before a restored body can run ordinary AI. */
    void restoreBody(Entity entity) {
        if (!(entity instanceof Mob mob) || !(mob.level() instanceof ServerLevel level) || !AgentRules.isAgent(mob)) return;
        publishedWorld = new PublishedWorld(world(level.getServer()), worldSession.get());
        mob.setNoAi(true);
        mob.setCanPickUpLoot(false);
        mob.setTarget(null);
        mob.setPersistenceRequired();
        mob.setPermanentlyInvulnerable(true);
        remember(mob);
        // A chicken's egg timer runs even without AI, and its eggs would fill the hands of agents nearby.
        if (mob instanceof net.minecraft.world.entity.animal.chicken.Chicken chicken) chicken.eggTime = Integer.MAX_VALUE;
        playerFloors(mob);
        var locations = AgentLocations.get(level.getServer());
        locations.observe(mob);
        if (mob.isAlive()) locations.lives(mob.getUUID());
        // It exists again, so it is no longer lost, and a later loss is told anew.
        if (locations.lost.contains(mob.getUUID())) {
            locations.lost(mob.getUUID(), false);
            if (host != null) host.toldLost.remove(mob.getUUID());
            guests.values().forEach(guest -> guest.toldLost.remove(mob.getUUID()));
        }
    }

    /** Agents with local records, and those whose bodies should still exist. */
    record BodyRecords(Set<String> retained, Set<String> known) {}

    /** Called every ServerTick.Post. No references to live entities escape this method. */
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
        var locations = AgentLocations.get(current);
        // Bodies put away while their owner was away come back once their owner is here, as each one's area loads.
        for (var id : List.copyOf(locations.away.keySet()))
            if (!(locations.entries.get(id) instanceof AgentLocations.Location location) || connected.containsKey(location.owner()))
                giveBack(current, id);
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
            if (location == null || !location.world().equals(world) || !location.agent().equals(agentId) || !location.ownedBy(players.get(owner))) return;
            var level = levels.computeIfAbsent(location.dimension(), dimension -> savedLevel(current, dimension));
            if (level == null) return;
            var entity = level.getEntity(id);
            positions.put(state.body().entityUuid(), position(location, entity));
            if (!state.minecraftAccess()) return;
            try {
                var center = entity == null ? location.center() : entity.blockPosition();
                if (state.active()) chunks.retain("body:" + state.body().entityUuid(), ownerKey(location.owner()), level, center, radius);
                // As a player's area stays loaded while they idle, so does the body's, while no working agent needs the room.
                else chunks.retainIdle("body:" + state.body().entityUuid(), ownerKey(location.owner()), level, center, radius);
            } catch (RuntimeException capacity) {
                // Tool preparation reports the limit; existing owners keep their area until its grace period ends.
                // A body outside the world border has no area to keep.
            }
        }));
        bodyPositions = Map.copyOf(positions);
        // Without its owner's record, a body waits for the owner's confirmation before it is removed.
        records.forEach((owner, known) -> owner.making.removeIf(known.known()::contains));
        AgentPresence.begin();
        for (var level : current.getAllLevels()) {
            // Actions add/remove entities (fishing hooks, loot, orphaned bodies).
            // Snapshot bodies before running them; the live entity iterator is not mutation-safe.
            var bodies = new ArrayList<Mob>();
            for (var mob : tagged(level)) if (AgentRules.isAgent(mob)) bodies.add(mob);
            for (var mob : bodies) {
                if (!mob.isAlive() || mob.isRemoved()) continue;
                // Its agent was removed while it was unloaded.
                if (locations.gone.contains(mob.getUUID())) {
                    try { removeBody(mob, current); locations.forgotten(mob.getUUID()); }
                    catch (RuntimeException failure) { LOG.warn("Could not remove agent body {}", mob.getStringUUID(), failure); }
                    continue;
                }
                // A body is in the world only while its owner is: it goes with them, and comes back with them.
                var ownerId = ownerId(mob);
                // Not while a newer version's record is kept unchanged: the body would be in neither the world nor the record.
                if (ownerId != null && !connected.containsKey(ownerId) && !isHost(ownerId) && !failedBodyCleanup.contains(mob.getUUID()) && !locations.newer()) {
                    try { takeOut(mob, current, "world_closed", false); continue; }
                    catch (RuntimeException failure) {
                        failedBodyCleanup.add(mob.getUUID());
                        LOG.warn("Could not put away agent body {}; not automatically retrying", mob.getStringUUID(), failure);
                    }
                }
                // A body whose records haven't loaded, or that is no one's, waits frozen.
                var owner = ownerId == null ? null : connected.get(ownerId);
                var ownerRecords = owner == null ? null : records.get(owner);
                if (world.startsWith("unresolved:") || ownerRecords == null) { mob.setNoAi(true); mob.setPermanentlyInvulnerable(true); mob.setDeltaMovement(Vec3.ZERO); continue; }
                var saved = mob.getPersistentData();
                String agent = Nbt.string(saved, "too_many_agents_agent");
                boolean making = owner.making.contains(agent);
                boolean copied = !Nbt.string(saved, "too_many_agents_world").equals(world), known = making || ownerRecords.known().contains(agent);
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
                if (Nbt.flag(saved, "too_many_agents_removing", false)) continue;
                locations.observe(mob);
                var body = new Body(mob.getStringUUID(), world, level.dimension().identifier().toString());
                owner.observed.accept(Nbt.string(saved, "too_many_agents_agent"), body);
                seen.add(body);
                try {
                    // Worked out once for its whole tick: agentState answers this for it until the tick ends.
                    var state = agentState(mob);
                    AgentPresence.observe(mob, state);
                    CameraCapture.prepare(mob);
                    ticking = mob;
                    tickingState = state;
                    mob.setNoAi(true);
                    // Vanilla's flag also keeps hostile mobs from targeting bodies that can't be hurt.
                    mob.setPermanentlyInvulnerable(!mortal(mob));
                    var physical = actions.get(body);
                    if (physical != null && physical.busy()) {
                        try { chunks.retain("body:" + mob.getStringUUID(), ownerKey(ownerId(mob)), level, mob.blockPosition(), workingRadius(current)); }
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
                        boolean defends = state.minecraftAccess() && mortal(mob);
                        var hungry = defends ? controller.ambient.hunger(controller.hands) : null;
                        if (hungry != null) tell(mob, agent, hungry, true);
                        AgentEdits.as(controller.hands, state.active(), () -> {
                            if (defends) controller.interruptWhenAttacked(state.reflex());
                            controller.tick(state.minecraftAccess());
                        });
                        if (!wasBusy && !controller.drivesBody()) idle(current,mob,controller);
                        // A script that only waits is defended too, from what is on top of it.
                        else if (defends && controller.waits() && !controller.ambient.failed) {
                            try { controller.ambient.react(state.reflex(), controller.hands, true); }
                            catch (RuntimeException | LinkageError | StackOverflowError failure) { controller.ambient.failed = true; }
                        }
                        // Left standing in deep water or lava, a walking body keeps its head up rather than sink and drown,
                        // and stops jumping once out of it, unless its swim reflex is off.
                        if (!controller.drivesBody() || controller.waits()) {
                            boolean up = state.swim().equals("on") && sinks(mob);
                            if (up) mob.setJumping(true);
                            else if (controller.ambient.swamUp) mob.setJumping(false);
                            controller.ambient.swamUp = up;
                        }
                        if (defends) {
                            boolean waits = controller.waits();
                            var hurt = controller.ambient.hurt(state.reflex(), !controller.drivesBody() || waits, controller.turnScripted() && !waits, controller.fightsItself());
                            if (hurt != null) tell(mob, agent, hurt.text(), hurt.wake());
                        }
                        cacheBody(body,mob);
                    }
                } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                    // One body's failure stops only that body; the stack has unwound to here, so the tick goes on.
                    mob.setNoAi(true);
                    // Its controller may be what failed to be made.
                    if (byMob.get(mob) instanceof AgentActions controller) controller.ambient.failed = true;
                    mob.setDeltaMovement(Vec3.ZERO);
                    LOG.warn("Movement stopped for agent body {}", mob.getStringUUID(), failure);
                    var player = ownerId == null ? null : current.getPlayerList().getPlayer(ownerId);
                    if (player != null) player.sendSystemMessage(Component.literal(mob.getName().getString() + " stopped moving after an error."));
                } finally {
                    ticking = null;
                    tickingState = null;
                }
            }
        }
        AgentPresence.finish();
        for (var owner : connected.values()) owner.unowned = unowned.getOrDefault(owner, 0);
        var unloaded = actions.keySet().stream().filter(ref -> !seen.contains(ref)).toList();
        for (var ref : unloaded) {
            var controller = drop(ref);
            var mob = controller.mob;
            // A dead body in its original world can publish one final state.
            // Unloading, discard and cross-dimension replacement are not death.
            if (mob.isDeadOrDying() && mob.getStringUUID().equals(ref.entityUuid())
                && ref.world().equals(world) && mob.level() instanceof ServerLevel level
                && level.getServer() == current && level.dimension().identifier().toString().equals(ref.dimension())
                && (mob.getRemovalReason() == null || mob.getRemovalReason() == Entity.RemovalReason.KILLED)
                && (level.getEntity(mob.getUUID()) == mob || mob.getRemovalReason() == Entity.RemovalReason.KILLED
                    && level.getEntity(mob.getUUID()) == null))
                controller.closeAfterDeath(worldSession.get(), deaths.get(mob.getUUID()) instanceof Death death ? death.notice() : null);
            else controller.close("character_unloaded");
            bodySnapshots.remove(ref);
        }
        drainTools(current);
    }

    /**
     * Server thread: what owners' agents name that the world knows otherwise. A lost body's owner is told once per
     * connection while their agents name it (see bodyLeft); a body the world last saw in another dimension is reported there,
     * so an owner who missed that while away doesn't keep the old one. A body this world never made, as one made in another
     * copy of it, is lost here: its agent gets back the body this world made for it, or a new one (recoverBody).
     */
    private void reconcile(MinecraftServer current, AgentLocations locations, Map<Owner, Map<String, AgentState>> byOwner, Map<Owner, UUID> players) {
        String world = world(current);
        byOwner.forEach((owner, own) -> own.forEach((agentId, state) -> {
            var body = state.body();
            var id = body == null ? null : UUID.fromString(body.entityUuid());
            var location = id == null ? null : locations.entries.get(id);
            if (location == null && id != null && body.world().equals(world) && !died(body)) { if (owner.toldLost.add(id)) owner.lost.accept(body, false); return; }
            if (location == null || !location.agent().equals(agentId) || !location.ownedBy(players.get(owner)) || !location.world().equals(body.world())) return;
            if (locations.lost.contains(id)) { if (owner.toldLost.add(id)) owner.lost.accept(body, died(body)); }
            else if (!location.dimension().equals(body.dimension()) && !locations.archived.containsKey(id))
                owner.observed.accept(agentId, new Body(body.entityUuid(), body.world(), location.dimension()));
        }));
    }

    /** Server thread: tells a body's agent what happened to its character; wake has it act on it now. */
    private void tell(Mob mob, String agent, String text, boolean wake) {
        var whose = ownerId(mob) == null ? null : owner(ownerId(mob));
        if (whose != null) whose.told.accept(agent, null, text, wake);
    }

    /** Physical actions take precedence; otherwise run the current activity's behavior. */
    private void idle(MinecraftServer current, Mob mob, AgentActions controller) {
        if (controller.ambient.failed) { stopFollowingMotion(mob); return; }
        try {
            // A stationed agent behaves as its station says; others as their own settings say.
            var station = StationIndex.get(current).occupiedBy(Nbt.string(mob.getPersistentData(), "too_many_agents_agent"));
            boolean worldAgent = agentState(mob).minecraftAccess();
            String reflex = agentState(mob).reflex();
            if (worldAgent && mortal(mob) && controller.ambient.react(reflex, controller.hands, false)) return;
            // Held for its turn between scripts, a body stays put, hovering if a script left it flying, else it falls
            // and keeps its head up in deep water below.
            if (worldAgent && controller.behaviorHeld()) {
                if (controller.hover(true)) return;
                stopFollowingMotion(mob); rest(mob); travelFollowingBody(mob, null); return;
            }
            // A state the station leaves unset is the agent's own.
            String activity = agentState(mob).activity();
            JsonElement behavior = worldAgent ? JsonState.object("type",agentState(mob).behavior())
                : station != null && station.station().behaviors().has(activity) ? station.station().behaviors().get(activity)
                : agentState(mob).behaviors().get(activity);
            String type = behavior instanceof JsonObject b && b.has("type") ? b.get("type").getAsString() : "stand";
            // A standing body keeps hovering; following or wandering lands it.
            if (controller.hover("stand".equals(type))) return;
            boolean follows = "follow".equals(type);
            // Following leaves the station.
            var box = worldAgent || follows ? null : box(mob);
            if (controller.ambient.returnInside(box)) return;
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

    /** Follow the owner wherever they go; a following body is not kept to a station's area. */
    static void follow(Mob mob, ServerPlayer owner) {
        var current = mob.level().getServer();
        // A body on a mount it can steer rides it after its player.
        var moving = moving(mob);
        boolean riding = moving != mob;
        if (owner == null || !owner.isAlive() || owner.isSpectator() || owner.level() != mob.level()
            || mob.isPassenger() && !riding || mob.isVehicle() || mob.isLeashed() || moving.isLeashed()) {
            stopFollowingMotion(mob);
            rest(mob);
            travelFollowingBody(mob, null);
            return;
        }
        var level = (ServerLevel) mob.level();
        var goal = owner.position();
        // A body that keeps up on foot only falls this far behind a player who flies or glides, or when there is
        // no route: then it catches up as pets do, without needing one.
        if (moving.position().distanceToSqr(goal) >= 32 * 32 && current.getTickCount() % 10 == 0
            && teleportNear(moving, BlockPos.containing(goal))) return;
        if (moving.position().distanceToSqr(goal) > 64 * 64) {
            stopFollowingMotion(mob);
            return;
        }
        // Leave room for the next physics step and never navigate into an unloaded chunk.
        if (!loaded(level, moving.getBoundingBox().inflate(2)) || !level.hasChunkAt(BlockPos.containing(goal))) {
            stopFollowingMotion(mob);
            return;
        }
        var navigation = mob.getNavigation();
        mob.getLookControl().setLookAt(owner, 30, 30);
        // The further behind, the faster, up to a sprint, or a mount's gallop.
        double travel = Gait.travel(moving), behind = Math.sqrt(moving.position().distanceToSqr(goal));
        double top = riding ? Gait.gallop(moving) : Gait.SPRINT;
        double pace = travel + (top - travel) * Math.clamp((behind - 3) / 3, 0, 1);
        if (moving.distanceToSqr(owner) <= 9) {
            stopFollowingMotion(mob);
            rest(mob);
            mob.getLookControl().tick();
            travelFollowingBody(mob, null);
            return;
        }
        if (mob.tickCount % 10 == 0) {
            // Vanilla PathNavigationRegion uses getChunkNow, so pathfinding never loads chunks.
            // To the ground under a player who flies or glides, as far as it catches up from, whatever the species' own
            // follow range.
            var target = owner.blockPosition();
            while (target.getY() > level.getMinY() && level.getBlockState(target.below()).isAir()) target = target.below();
            var path = navigation.createPath(target, 1, 32);
            if (path == null || !navigation.moveTo(path, 1.0)) stopFollowingMotion(mob);
        }
        var path = navigation.getPath();
        if (path != null && !path.isDone() && !level.hasChunkAt(path.getNextNodePos())) {
            stopFollowingMotion(mob);
            return;
        }
        steer(mob, pace);
        travelFollowingBody(mob, null);
    }

    static boolean teleportNear(Mob mob, BlockPos center) {
        var level = (ServerLevel) mob.level();
        var random = mob.getRandom();
        for (int attempt = 0; attempt < 10; attempt++) {
            int dx = random.nextIntBetweenInclusive(-3, 3), dz = random.nextIntBetweenInclusive(-3, 3);
            if (Math.abs(dx) < 2 && Math.abs(dz) < 2) continue;
            var pos = center.offset(dx, random.nextIntBetweenInclusive(-1, 1), dz);
            var target = Vec3.atBottomCenterOf(pos);
            var box = mob.getBoundingBox().move(target.subtract(mob.position()));
            if (!loaded(level, box.inflate(1)) || !level.getWorldBorder().isWithinBounds(box)
                || box.minY < level.getMinY() || box.maxY > level.getMinY() + level.getHeight()) continue;
            if (net.minecraft.world.level.pathfinder.WalkNodeEvaluator.getPathTypeStatic(mob, pos)
                != net.minecraft.world.level.pathfinder.PathType.WALKABLE) continue;
            if (!(mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.FlyingPathNavigation)
                && level.getBlockState(pos.below()).getBlock() instanceof net.minecraft.world.level.block.LeavesBlock) continue;
            if (!level.noCollision(mob, box) || level.containsAnyLiquid(box)
                || !level.getEntities(mob, box, Entity::isAlive).isEmpty()) continue;
            stopFollowingMotion(mob);
            mob.snapTo(target.x, target.y, target.z, mob.getYRot(), mob.getXRot());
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
        var before = mob.position();
        var swept = mob.getBoundingBox();
        // NoAI disables physics as well as goals. Enable only travel(), never a mob/brain AI tick.
        mob.setNoAi(false);
        try {
            var input = new Vec3(mob.xxa, mob.yya, mob.zza);
            boolean airborne = !mob.onGround() && !mob.isInWater() && !mob.isInLava();
            if (airborne && Gait.flies(mob)) fly(mob, input);
            else if (airborne) {
                // LivingEntity gives a walker almost no push in the air. Push it by its speed, as on the ground,
                // so a jump or a rabbit's hop keeps its pace.
                mob.moveRelative(mob.getSpeed(), input);
                mob.travel(Vec3.ZERO);
            } else mob.travel(input);
        } finally {
            mob.setNoAi(true);
        }
        // A Riptide spin hits what the body passes through. Its own tick checks only where it stood, since it moves here.
        if (mob.isAutoSpinAttack()) mob.checkAutoSpinAttack(swept, mob.getBoundingBox());
        if (box != null && outside(box, mob.position()) > outside(box, before) + 0.001) {
            mob.setPos(before);
            mob.setDeltaMovement(0, mob.getDeltaMovement().y, 0);
            mob.getNavigation().stop();
        }
    }

    // Allay.travel's flight, for every flyer: LivingEntity's own gives bees and parrots almost no push in the air.
    // Gravity still pulls one that isn't hovering, so a parrot comes down to perch.
    private static void fly(Mob mob, Vec3 input) {
        mob.moveRelative(mob.getSpeed(), input);
        mob.setDeltaMovement(mob.getDeltaMovement().add(0, -mob.getGravity(), 0));
        mob.move(net.minecraft.world.entity.MoverType.SELF, mob.getDeltaMovement());
        mob.setDeltaMovement(mob.getDeltaMovement().scale(0.91));
        mob.calculateEntityAnimation(false);
    }

    /** At rest a flying body hangs in the air, taking off again if it has come down; a parrot drops to perch. */
    static void rest(Mob mob) {
        if (!Gait.flies(mob)) return;
        boolean perches = mob instanceof net.minecraft.world.entity.animal.parrot.Parrot;
        mob.setNoGravity(!perches);
        // Rises most of a block against the air's drag.
        if (!perches && mob.onGround() && !mob.isSleeping()) mob.setDeltaMovement(mob.getDeltaMovement().add(0, 0.1, 0));
    }

    /** How far a body position is outside its box, ignoring depth below it so the body can still fall. */
    private static double outside(BodyBox box, Vec3 position) {
        var inside = box.clamp(position);
        return Math.hypot(Math.hypot(position.x - inside.x, position.z - inside.z), Math.max(0, position.y - inside.y));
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

    /**
     * The mount a body steers as a player would, or null. Its navigation and move control are the body's own then,
     * and its own AI walks the path its rider gives it, as a jockey's mount does.
     */
    static Mob mount(Mob mob) {
        if (!(mob.getControlledVehicle() instanceof Mob mount)) return null;
        var hands = AgentHands.of(mob);
        return hands != null && ScriptVehicleControls.ineligible(mob, hands, mount) == null ? mount : null;
    }

    /** What moves the body: the mount it steers, or the body itself. */
    static Mob moving(Mob mob) {
        var mount = mount(mob);
        return mount != null ? mount : mob;
    }

    /** Advance navigation and the movement controls, in the order of a vanilla AI tick. */
    static void steer(Mob mob, double pace) {
        // A mount's own AI tick walks it; its rider only sets the pace. Ridden by a mob, it no longer floats by itself.
        var mount = mount(mob);
        if (mount != null) {
            mount.getNavigation().setSpeedModifier(Gait.riding(mount, pace));
            if (sinks(mount)) mount.getJumpControl().jump();
            mob.getLookControl().tick();
            return;
        }
        mob.getNavigation().setSpeedModifier(Gait.modifier(mob, pace));
        mob.getNavigation().tick();
        // Rabbits only move by hopping, which their own AI step starts.
        if (mob instanceof Rabbit rabbit) rabbit.customServerAiStep(/*? if >=1.21.2 {*/(ServerLevel) rabbit.level()/*?}*/);
        // Walking bodies float up in deep water and lava, as most species' own AI makes them.
        if (sinks(mob)) mob.getJumpControl().jump();
        mob.getMoveControl().tick();
        Gait.set(mob, pace);
        mob.getLookControl().tick(); mob.getJumpControl().tick();
        Doorways.walk(mob);
    }

    // Mob.stopInPlace, keeping the body's motion: 26.3's also zeroes it, which takes a standing body off the ground
    // for a tick and slows a fall.
    static void stopInPlace(Mob mob) {
        var motion = mob.getDeltaMovement();
        mob.stopInPlace();
        mob.setDeltaMovement(motion);
    }

    // A walker deep in water or lava, which swims up.
    private static boolean sinks(Mob mob) {
        return mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.GroundPathNavigation
            && (mob.isInWater() && mob.getFluidHeight(net.minecraft.tags.FluidTags.WATER) > mob.getFluidJumpThreshold() || mob.isInLava());
    }

    static void stopFollowingMotion(Mob mob) {
        stopInPlace(mob);
        // A rider's move control is its mount's. Held where the rider sits, above it, the mount would jump up for it.
        var moving = mob.getControlledVehicle() instanceof Mob mount ? mount : mob;
        mob.getMoveControl().setWantedPosition(moving.getX(), moving.getY(), moving.getZ(), 0);
        mob.getJumpControl().tick();
        mob.setJumping(false);
        mob.setDeltaMovement(0, mob.getDeltaMovement().y, 0);
    }

    /**
     * Archives a body: what it carries drops where it stands, and the rest of it (its ender chest, experience, health,
     * place) is kept in the world's data until its agent is restored. Asking again changes nothing.
     */
    CompletableFuture<Void> archiveBody(UUID actor, Body ref, String session) {
        return prepareBody(ref, session, null, Long.MAX_VALUE, 0).thenCompose(ready -> schedule(session, current -> {
            if (AgentLocations.get(current).archived.containsKey(UUID.fromString(ref.entityUuid()))) return null;
            var mob = body(current, ref);
            requireBody(mob, actor);
            dropInventory(mob, actions(ref, mob).hands);
            takeOut(mob, current, "thread_archived", true);
            return null;
        }));
    }

    /**
     * The body an archived agent has now: its archived one back as it was, or a fresh one beside its player when this world
     * no longer keeps it.
     */
    CompletableFuture<Respawn> unarchiveBody(UUID actor, Body ref, String agentId, JsonObject settings, String session) {
        var id = UUID.fromString(ref.entityUuid());
        var named = settings.deepCopy();
        return schedule(session, current -> {
            // Its area loads first, as any other its agent needs.
            var location = AgentLocations.get(current).entries.get(id);
            if (location == null || !location.agent().equals(agentId) || !location.ownedBy(actor)) return CompletableFuture.<Void>completedFuture(null);
            return RemoteChunks.get(current).prepare(savedBodyLevel(current, ref), location.center(), 0, ownerKey(actor),
                () -> live(current, session, Long.MAX_VALUE, null));
        }).thenCompose(Function.identity()).thenCompose(ready -> schedule(session, current -> {
            var level = savedBodyLevel(current, ref);
            var locations = AgentLocations.get(current);
            var location = locations.entries.get(id);
            if (location != null && (!location.agent().equals(agentId) || !location.ownedBy(actor))) throw error("That character was never this agent's.");
            if (location != null && !location.dimension().equals(ref.dimension())) throw error("character_exists_elsewhere");
            // One still in the world, as after an archive whose save was cut short, stays as it is.
            if (level.getEntity(id) instanceof Mob mob) {
                requireBody(mob, actor);
                mob.getPersistentData().remove("too_many_agents_removing");
                locations.unarchive(id);
                cacheBody(ref, mob);
                return new Respawn(ref, "");
            }
            for (var other : current.getAllLevels()) if (other.getEntity(id) != null) throw error("character_exists_elsewhere");
            var tag = locations.archived.get(id);
            if (tag == null) {
                // The old record goes only once the fresh body is made: a refusal changes nothing.
                locations.remove(id);
                try { return freshBody(current, actor, agentId, string(named, "name", 80), string(named, "mob", 200), variant(named), "archived"); }
                catch (RuntimeException refused) {
                    if (location != null) locations.keep(id, location);
                    throw refused;
                }
            }
            requireRoom(current, actor);
            // A mob that no longer exists comes back as the one its agent's record has in its place.
            if (!BuiltInRegistries.ENTITY_TYPE.containsKey(Identifier.parse(Nbt.string(tag, "id")))) tag.putString("id", string(named, "mob", 200));
            var entity = Nbt.loadEntity(tag, level);
            if (!(entity instanceof Mob mob) || !mob.getUUID().equals(id)) throw error("invalid_saved_character");
            mob.getPersistentData().remove("too_many_agents_removing");
            mob.getPersistentData().putString("too_many_agents_world", world(current));
            tag(mob, actor);
            if (!addBody(level, mob)) throw error("character_restore_rejected");
            locations.unarchive(id);
            restoreBody(mob); cacheBody(ref, mob);
            return new Respawn(ref, "");
        }));
    }

    /** Tags a body with its owner's id. */
    private void tag(Mob mob, UUID owner) {
        String key = ownerKey(owner);
        if (key.isEmpty()) mob.getPersistentData().remove(OWNER);
        else mob.getPersistentData().putString(OWNER, key);
    }

    /** The entity must be an agent body of the acting player's. */
    private void requireBody(Entity entity, UUID actor) {
        if (!(entity instanceof Mob body) || !AgentRules.isAgent(body) || !Objects.equals(actor, ownerId(entity)) || actor == null) throw error("entity_is_not_your_agent");
    }

    private ServerLevel savedBodyLevel(MinecraftServer current, Body ref) {
        if (!Objects.equals(ref.world(),world(current))) throw error("character_world_mismatch");
        var level = current.getLevel(ResourceKey.create(Registries.DIMENSION,Identifier.parse(ref.dimension())));
        if (level == null) throw error("character_dimension_unavailable");
        return level;
    }

    /** Remove a loaded agent body, retaining every remaining inventory stack as a world item. */
    CompletableFuture<Void> removeAgent(UUID actor, Body ref, String expectedSession, String agentId, boolean knownRemoved) {
        AgentEdits.forget(agentId);
        var ready = knownRemoved ? CompletableFuture.<Void>completedFuture(null) : prepareBody(ref, expectedSession, null, Long.MAX_VALUE, 0);
        return ready.thenCompose(ignored -> schedule(expectedSession, current -> {
            if (ref == null || !Objects.equals(ref.world(), world(current))) throw error("character_world_mismatch");
            var bodies = new ArrayList<Mob>();
            for (var level : current.getAllLevels()) for (var mob : tagged(level)) {
                if (!mob.isRemoved() && AgentRules.isAgent(mob)
                    && agentId.equals(Nbt.string(mob.getPersistentData(), "too_many_agents_agent"))
                    && actor != null && actor.equals(ownerId(mob))
                    && (Nbt.string(mob.getPersistentData(), "too_many_agents_world").isBlank()
                        || Objects.equals(Nbt.string(mob.getPersistentData(), "too_many_agents_world"),world(current)))) bodies.add(mob);
            }
            if (bodies.isEmpty() && !knownRemoved) throw error("character_missing_or_unloaded");
            for (var mob : bodies) removeBody(mob, current);
            // A body already gone is forgotten with its agent.
            AgentLocations.get(current).forget(agentId, actor);
            return null;
        }));
    }

    /** A bed stays taken until its sleeper gets up, so a body does before it goes. */
    private static void leaveBed(Mob mob) { if (mob.isSleeping()) mob.stopSleeping(); }

    private void removeBody(Mob mob, MinecraftServer current) { removeBody(mob,current,true); }

    private void removeBody(Mob mob, MinecraftServer current, boolean dropItems) {
        var ref = ref(mob);
        var controller = actions(ref, mob);
        mob.getPersistentData().putBoolean("too_many_agents_removing", true);
        stopFollowingMotion(mob);
        drop(ref);
        bodySnapshots.remove(ref);
        sights.keySet().removeIf(seen -> seen.entityUuid().equals(ref.entityUuid()));
        controller.close("agent_removed");
        leaveBed(mob);
        if (dropItems) dropInventory(mob, controller.hands);
        AgentLocations.get(current).remove(mob.getUUID());
        RemoteChunks.get(current).release("body:" + mob.getStringUUID());
        // Its station is free again, even when its owner never learned of the body.
        release(current, ownerId(mob), Nbt.string(mob.getPersistentData(), "too_many_agents_agent"), false);
        mob.discard();
        if (!mob.isRemoved()) throw error("character_removal_not_confirmed");
    }

    /**
     * Server thread: takes a body out of the world whole, into the world's data: archived until its agent is restored, or
     * else away until its owner returns, for giveBack. What it carries, its ender chest, experience, health, place and
     * station stay as they were. What it was doing ends, for the reason given.
     */
    private void takeOut(Mob mob, MinecraftServer current, String reason, boolean archived) {
        var ref = ref(mob);
        var controller = drop(ref);
        if (controller != null) controller.close(reason);
        bodySnapshots.remove(ref);
        // Minecraft doesn't save a rider, and saves a vehicle with its riders, so the body goes alone.
        mob.stopRiding();
        mob.ejectPassengers();
        leaveBed(mob);
        var saved = Nbt.saveEntity(mob);
        if (saved == null) throw error("character_save_failed");
        var locations = AgentLocations.get(current);
        locations.observe(mob);
        if (archived) locations.archive(mob.getUUID(), saved);
        else locations.putAway(mob.getUUID(), saved);
        RemoteChunks.get(current).release("body:" + mob.getStringUUID());
        mob.getPersistentData().putBoolean("too_many_agents_removing", true);
        mob.discard();
    }

    /**
     * Server thread: a body put away comes back into the world as it was, once its area is loaded. One in the world already,
     * as after a save cut short, stays as it is; one that can't come back is lost, so its agent gets it again beside its player.
     */
    private void giveBack(MinecraftServer current, UUID id) {
        var locations = AgentLocations.get(current);
        var location = locations.entries.get(id);
        var level = location == null ? null : savedLevel(current, location.dimension());
        if (level != null && !level.areEntitiesLoaded(Compat.key(location.chunk()))) return;
        var saved = locations.giveBack(id);
        if (location == null) return;
        for (var other : current.getAllLevels()) if (other.getEntity(id) != null) return;
        if (level != null && Nbt.loadEntity(saved, level) instanceof Mob mob
            && mob.getUUID().equals(id) && addBody(level, mob)) return;
        LOG.warn("Could not bring back agent body {}", id);
        locations.lost(id, true);
    }

    /** A dimension named in this world's saved records, or null when it is malformed or no longer exists. */
    private static ServerLevel savedLevel(MinecraftServer current, String dimension) {
        var id = Identifier.tryParse(dimension);
        return id == null ? null : current.getLevel(ResourceKey.create(Registries.DIMENSION, id));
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

    private <T> CompletableFuture<T> schedule(String expectedSession, Function<MinecraftServer, T> work) {
        return schedule(expectedSession,Long.MAX_VALUE,work);
    }

    private <T> CompletableFuture<T> schedule(String expectedSession, long expiresAt, Function<MinecraftServer, T> work) {
        return schedule(expectedSession, expiresAt, false, work);
    }

    /** Read-only metadata and a script's upkeep remain available while paused; physical actions and screen calls wait for the game. */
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

    /** A body's reference, where it is now. */
    private static Body ref(Mob mob) {
        return new Body(mob.getStringUUID(), world(mob.level().getServer()), mob.level().dimension().identifier().toString());
    }

    private static ServerPlayer player(MinecraftServer server, UUID id) {
        var player = id == null ? null : server.getPlayerList().getPlayer(id);
        if (player == null) throw error("local_player_unavailable");
        return player;
    }

    private Mob body(MinecraftServer server, Body body) { return body(server, body, false); }

    private Mob body(MinecraftServer server, Body body, boolean allowRemoving) {
        if (body == null || !Objects.equals(body.world(), world(server))) throw error("character_world_mismatch");
        var id = Identifier.tryParse(body.dimension());
        if (id == null) throw error("invalid_character_dimension");
        var level = server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        if (level == null) throw error("character_dimension_unavailable");
        var entity = level.getEntity(UUID.fromString(body.entityUuid()));
        // A body that died is told apart from one that is only out of reach.
        var death = deaths.get(UUID.fromString(body.entityUuid()));
        if (entity instanceof Mob dying && dying.isDeadOrDying() || death != null)
            throw ScriptRequestRejection.bodyDead(death == null ? null : death.notice());
        if (!(entity instanceof Mob mob) || !mob.isAlive() || mob.isRemoved()) throw ScriptRequestRejection.bodyUnavailable();
        if (!AgentRules.isAgent(mob)) throw error("entity_is_not_an_agent");
        if (!allowRemoving && Nbt.flag(mob.getPersistentData(), "too_many_agents_removing", false)) throw error("agent_removal_pending");
        return mob;
    }

    static void placeNear(ServerLevel level, Entity anchor, BlockPos target, Mob mob, BodyBox confined) {
        if (!SpawnSpot.find(level, anchor, target, mob, confined))
            throw error(confined != null ? "no_clear_spawn_space_in_station_area" : target != null ? "no_clear_spawn_space_near_target"
                : anchor instanceof ServerPlayer ? "no_clear_spawn_space_near_player" : "no_clear_spawn_space_near_agent");
    }

    private static boolean loaded(ServerLevel level, AABB box) {
        return level.hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ));
    }

    /** A body sees what a vanilla client would track: each type's tracking range, within the working distance, but not in ground it hasn't seen. */
    private static boolean observes(AgentActions controller, Entity entity) {
        var mob = controller.mob;
        if (entity.level() != mob.level()) return false;
        double range = Math.min(mob.level().getServer().getScaledTrackingDistance(entity.getType().clientTrackingRange() * 16), workingRadius(mob.level().getServer()));
        return entity.position().subtract(mob.position()).horizontalDistanceSqr() <= range * range && controller.perceives(entity);
    }

    private JsonObject observe(MinecraftServer current, AgentActions controller) {
        var mob = controller.mob;
        int radius = workingRadius(current);
        var result = new JsonObject();
        result.addProperty("session", worldSession.get());
        result.addProperty("world", world(current));
        result.addProperty("dimension", mob.level().dimension().identifier().toString());
        result.addProperty("tick", current.getTickCount());
        result.addProperty("timeOfDay", mob.level()./*? if >=26.1 {*/getOverworldClockTime()/*?} else {*//*getDayTime()*//*?}*/);
        result.add("body", Observations.entity(mob));
        // The body's owner, under the name scripts know.
        var owner = player(current, ownerId(mob));
        result.add("localPlayer", Observations.entity(owner));
        result.addProperty("localPlayerDimension", owner.level().dimension().identifier().toString());
        result.addProperty("radius", radius);
        var nearby = mob.level().getEntities(mob, mob.getBoundingBox().inflate(radius, mob.level().getHeight(), radius), entity -> entity.isAlive() && !(entity instanceof PartEntity<?>) && observes(controller, entity));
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
        String dimension = event.level.dimension().identifier().toString();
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
        // JSON can't carry these, and a spread or speed this far out tells a script nothing.
        if (!Double.isFinite(event.offset.x) || !Double.isFinite(event.offset.y) || !Double.isFinite(event.offset.z) || !Float.isFinite(event.speed)) return;
        var position = event.position;
        // Made only once a script is near enough to see it.
        JsonObject data = null;
        for (var controller : actions.values()) {
            if (!controller.scripted() || controller.mob.level() != event.level
                || event.recipient != null && event.recipient != controller.hands) continue;
            if (!controller.mob.blockPosition().closerToCenterThan(position, event.longDistance ? 512 : 32) || controller.unseen(BlockPos.containing(position))) continue;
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
            case 35 -> "entityTotemUsed";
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

    /**
     * Whose agent's body died, where it comes back (a null dimension: next to its owner), and what its agent is told about
     * the death. Kept only while its server runs.
     */
    private record Death(UUID owner, String agent, ResourceKey<net.minecraft.world.level.Level> dimension, Vec3 respawn, String where, String notice) {}
    // Oldest first: each player keeps at most MAX_LOST, as for lost bodies.
    private final Map<UUID, Death> deaths = new java.util.LinkedHashMap<>();
    /**
     * Deaths between scripts in their agent's turn, by body, and when: the turn's next script is refused with what to
     * tell, since news sent into a working turn may reach it only after that script has acted on a body somewhere else.
     */
    private record Unheard(String told, long at) {}
    private final Map<UUID, Unheard> unheard = new HashMap<>();

    private void bodyDied(Mob mob, ServerLevel level) {
        AgentPresence.died(mob);
        var server = level.getServer();
        boolean keep = AgentRules.KEEP_INVENTORY.on(server);
        var hands = hands(mob);
        var respawn = hands != null && AgentRules.RESPAWN_LIKE_PLAYERS.on(server)
            ? hands.findRespawnPositionAndUseSpawnBlock(false, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING) : null;
        String where = respawn == null ? null : hands./*? if >=1.21.9 {*/getRespawnConfig()/*?} else {*//*getRespawnPosition()*//*?}*/ == null ? "at the world spawn"
            : respawn.missingRespawnBlock() ? "at the world spawn, since your bed or respawn anchor was missing or blocked" : "at your spawn point";
        // As for players, a missing or blocked bed stops being the spawn point.
        if (respawn != null && respawn.missingRespawnBlock()) hands./*? if >=1.21.9 {*/setRespawnPosition(null, false)/*?} else {*//*setRespawnPosition(net.minecraft.world.level.Level.OVERWORLD, null, 0, false, false)*//*?}*/;
        if (hands != null) hands.bodyDied(keep);
        var message = mob.getCombatTracker().getDeathMessage();
        if (AgentRules.SHOW_DEATH_MESSAGES.on(server)) server.getPlayerList().broadcastSystemMessage(message, false);
        String told = "You died: " + message.getString() + " at " + mob.getBlockX() + ", " + mob.getBlockY() + ", " + mob.getBlockZ() + ". "
            + (keep ? "You kept your inventory" + worn(hands) : "You dropped what you carried there");
        AgentLocations.get(server).died(mob.getUUID(), Nbt.compound(mob.getPersistentData(), "too_many_agents_hands").copy(), Variants.of(mob));
        deaths.put(mob.getUUID(), new Death(ownerId(mob), Nbt.string(mob.getPersistentData(), "too_many_agents_agent"),
            respawn == null ? null : respawn.newLevel().dimension(),
            respawn == null ? null : respawn./*? if >=1.21.2 {*/position()/*?} else {*//*pos()*//*?}*/, where, told));
        // An agent that killed another, which looks like any mob of its kind, is told whom it killed; its script's hits and shots come from its hands.
        Entity credit = mob.getKillCredit() instanceof AgentHands its ? its.body() : mob.getKillCredit();
        if (credit instanceof Mob killer && killer != mob && AgentRules.isAgent(killer) && owner(killer) instanceof Owner whose)
            whose.told.accept(Nbt.string(killer.getPersistentData(), "too_many_agents_agent"), null, "You killed " + mob.getName().getString() + ", another agent's character"
                // The mod's own character looks like no creature.
                + (BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).getNamespace().equals("too_many_agents") ? ""
                    : " that looks like any other " + mob.getType().getDescription().getString().toLowerCase(java.util.Locale.ROOT))
                + ", so it drops no creature loot. An entity with entity.agent set is an agent.", false);
        // A script of the turn's own hears of it as it ends.
        if (!(byMob.get(mob) instanceof AgentActions controller && controller.turnScripted()) && "working".equals(agentState(mob).activity()))
            unheard.put(mob.getUUID(), new Unheard(told, System.currentTimeMillis()));
        // Each player's oldest are forgotten past the limit, the host's too.
        var owner = ownerId(mob);
        if (deaths.values().stream().filter(death -> Objects.equals(death.owner(), owner)).count() > AgentLocations.MAX_LOST)
            deaths.entrySet().stream().filter(death -> Objects.equals(death.getValue().owner(), owner)).findFirst()
                .ifPresent(oldest -> deaths.remove(oldest.getKey()));
    }

    // What a body kept on, said with its death so an agent that lost track doesn't go looking for more.
    private static String worn(AgentHands hands) {
        if (hands == null) return "";
        var names = new ArrayList<String>();
        for (var slot : new EquipmentSlot[] {EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD})
            if (hands.getItemBySlot(slot) instanceof ItemStack piece && !piece.isEmpty()) names.add(piece.getHoverName().getString());
        return names.isEmpty() ? ", and you wear no armor" : ", still wearing " + String.join(", ", names.reversed());
    }

    /** Server thread: whether this lost body died as a mortal body, so it respawns. */
    boolean died(Body ref) {
        var id = UUID.fromString(ref.entityUuid());
        return deaths.containsKey(id) || AgentLocations.get(server.get()).died.containsKey(id);
    }

    /** A body given back, respawned, recovered or restored, which may be in another dimension, and what to tell its agent: blank for nothing. */
    record Respawn(Body body, String notice) {}

    /** Gives a body made again what it had when it died, if it did. Its owner's record may not know how it looked: a sheep dyed since, a villager given a trade. */
    private static void asItDied(MinecraftServer current, Mob mob, JsonObject settings) {
        var left = AgentLocations.get(current).died.get(mob.getUUID());
        if (left != null) mob.getPersistentData().put("too_many_agents_hands", Nbt.compound(left, "hands").copy());
        Variants.apply(mob, left != null ? Nbt.string(left, "variant") : variant(settings));
    }

    /** Brings a dead body back right away: next to its owner, or at its spawn point or the world spawn (AgentRules). */
    CompletableFuture<Respawn> respawnBody(UUID actor, Body ref, String agentId, JsonObject settings, String expectedSession) {
        var saved = settings.deepCopy();
        var uuid = UUID.fromString(ref.entityUuid());
        // Removal calls this on the server thread, where schedule runs at once; queue it so vanilla frees the UUID first.
        return CompletableFuture.supplyAsync(() -> schedule(expectedSession, current -> {
            var death = deaths.get(uuid);
            var level = death == null || death.dimension() == null ? null : current.getLevel(death.dimension());
            if (level == null || !Objects.equals(death.owner(), actor)) return CompletableFuture.<Void>completedFuture(null);
            return RemoteChunks.get(current).prepare(level, BlockPos.containing(death.respawn()), 16, ownerKey(actor),
                () -> live(current, expectedSession, Long.MAX_VALUE, null));
        })).thenCompose(Function.identity()).thenCompose(Function.identity()).thenCompose(ready -> schedule(expectedSession, current -> {
            if (!Objects.equals(ref.world(), world(current))) throw error("character_world_mismatch");
            if (!reusable(current, actor, uuid, agentId)) throw error("That character was never this agent's.");
            requireRoom(current, actor);
            var death = deaths.get(uuid);
            var at = death == null || death.dimension() == null ? null : current.getLevel(death.dimension());
            var player = player(current, actor);
            var level = at == null ? (ServerLevel) player.level() : at;
            var mob = createBody(level, at == null ? player : null, at == null ? null : BlockPos.containing(death.respawn()),
                string(saved, "name", 80), string(saved, "mob", 200), agentId, actor);
            mob.setUUID(uuid);
            asItDied(current, mob, saved);
            if (!addNewBody(level, mob)) throw error("character_respawn_rejected");
            deaths.remove(uuid);
            var body = new Body(ref.entityUuid(), ref.world(), level.dimension().identifier().toString());
            cacheBody(body, mob);
            String where = at != null ? death.where() : "next to " + player.getName().getString();
            String told = (death == null ? "You died" : death.notice()) + ", and respawned " + where + ".";
            unheard.computeIfPresent(uuid, (id, missed) -> new Unheard(told, missed.at()));
            return new Respawn(body, told);
        }));
    }

    private void entityEvent(String kind, Entity subject, Entity cause, ItemStack originalItem,
                             java.util.function.BooleanSupplier accepted) {
        if (!(subject.level() instanceof ServerLevel level) || level.getServer() != server.get()) return;
        if (!level.getServer().isSameThread()) return;
        if (subject instanceof AgentHands hands) subject = hands.visibleBody();
        if (cause instanceof AgentHands hands) cause = hands.visibleBody();
        for (var controller : actions.values()) {
            if (!controller.scripted() || !observes(controller, subject)) continue;
            try {
                var event = new JsonObject(); event.addProperty("name", kind);
                var entities = new JsonArray();
                var items = new ScriptItems(level);
                var primary = Observations.entity(subject);
                ScriptEntities.enrich(subject, primary, items);
                entities.add(primary);
                event.addProperty("subject", subject.getId());
                // What hurt the body is always told: 1.21.1 notes its attacker only after this event.
                if (cause != null && (subject == controller.mob && cause.level() == level || observes(controller, cause))) {
                    event.addProperty("cause", cause.getId());
                    var secondary = Observations.entity(cause);
                    ScriptEntities.enrich(cause, secondary, items);
                    if (originalItem != null) secondary.add("droppedItem", JsonState.object("stack", items.stack(originalItem)));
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
        if (sender.level().getServer() != server.get()) return;
        if (!sender.level().getServer().isSameThread()) throw error("chat_requires_server_thread");
        var formatted = Component.translatable("chat.type.text", sender.getDisplayName(), message);
        var record = chatRecord((ServerLevel) sender.level(), formatted, "chat", sender.getUUID());
        // A player's chat reaches only the agents whose owner hears them.
        for (var controller : actions.values())
            if (hears(ownerId(controller.mob), sender.getUUID())) controller.recordMessage(record);
    }

    /** The acting player's message to another player's agent, by body. False when its owner's agents don't answer them. */
    CompletableFuture<Boolean> tell(UUID actor, String body, String text, String expectedSession) {
        return schedule(expectedSession, Long.MAX_VALUE, true, current -> {
            requireChatLine(text);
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
            if (actor.equals(ownerId)) throw error("own_agent");
            // The speaker's client explains a refusal.
            if (listens(ownerId, actor) != Listen.DIRECT) return false;
            owner.told.accept(agentId, new Speaker(actor, speaker.getScoreboardName(), "", false), text, false);
            return true;
        });
    }

    /** An agent's speech reaches its owner's agents, and those of owners who hear its owner. */
    private void broadcastScriptChat(Mob speaker, JsonObject message) {
        var owner = ownerId(speaker);
        for (var controller : actions.values())
            if (hears(ownerId(controller.mob), owner)) controller.recordMessage(message);
    }

    private CompletableFuture<Suggestions> tabComplete(Mob mob, JsonObject args) {
        String text = string(args, "text", 4096);
        if (text.codePoints().anyMatch(c -> c < 32 || c == 127)) throw error("invalid_completion_text");
        var current = mob.level().getServer();
        //? if >=26.4 {
        boolean commands = agentState(mob).mode().commands;
        var source = new net.minecraft.commands.ServerPlayerSuggestionContext(player(current, ownerId(mob))) {
            @Override public net.minecraft.server.permissions.PermissionSet permissions() {
                return commands ? super.permissions() : net.minecraft.server.permissions.LevelBasedPermissionSet.ALL;
            }
            @Override public Vec3 position() { return mob.position(); }
            @Override public Entity entity() { return mob; }
            @Override public ServerLevel level() { return (ServerLevel) mob.level(); }
        };
        //?} else {
        /*var source = player(current, ownerId(mob)).createCommandSourceStack().withSuppressedOutput()
            .withEntity(mob).withLevel((ServerLevel) mob.level()).withPosition(mob.position()).withRotation(mob.getRotationVector());
        if (!agentState(mob).mode().commands)
            source = source.withPermission(/^? if >=1.21.11 {^/net.minecraft.server.permissions.LevelBasedPermissionSet.ALL/^?} else {^//^0^//^?}^/);
        *///?}
        var reader = new com.mojang.brigadier.StringReader(text);
        if (reader.canRead() && reader.peek() == '/') reader.skip();
        //? if >=26.4 {
        var parsed = current.getCommands().suggestionBox().parse(reader, source).parseResults();
        //?} else
        //var parsed = current.getCommands().getDispatcher().parse(reader, source);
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
        var current = mob.level().getServer();
        if ((args.has("target") || !text.startsWith("/")) && text.length() > 256) throw error("chat_message_too_long");
        if (args.has("to")) mention(mob, string(args, "to", 80), text);
        else if (args.has("target")) {
            String target = string(args, "target", 256);
            var recipient = current.getPlayerList().getPlayerByName(target);
            var speaker = ownerId(mob);
            var named = actions.values().stream().filter(a -> a.mob.getName().getString().equals(target) && a.mob.isAlive()
                && hears(ownerId(a.mob), speaker)).toList();
            // Names aren't unique across players: one of the speaker's own agents is meant first, so no one else's can take its whispers.
            var own = named.stream().filter(a -> Objects.equals(ownerId(a.mob), speaker)).toList();
            var matches = own.isEmpty() ? named : own;
            if (recipient == null && matches.size() != 1 || recipient != null && !matches.isEmpty()) throw error("whisper_target_missing_or_ambiguous");
            // As its chat and speech: another player gets it only if the speaker's player lets other players hear their agents.
            if (recipient != null && !hears(speaker, recipient.getUUID()))
                throw error("Your player doesn't let other players in this world hear you, so " + target + " can't get your whisper.");
            var incoming = Component.translatable("commands.message.display.incoming", agentName(mob), Component.literal(text));
            if (recipient != null) recipient.sendSystemMessage(Component.translatable("commands.message.display.incoming", agentName(mob, true), Component.literal(text)));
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
            // Agents talk to each other by name far more often than they address a message, so a line that names one
            // of the speaker's player's other agents is given to that agent too. Refused, it is still said.
            String named = namedAgent(mob, text);
            if (named == null) chat(mob, text);
            else try { mention(mob, named, text.replaceFirst("^@?" + java.util.regex.Pattern.quote(agentBody(named).getName().getString()) + "[,:]\\s*", "")); }
            catch (RuntimeException refused) { chat(mob, text); }
        }
        return JsonState.object("status", "sent");
    }

    /** The one other agent of the speaker's player that a chat line speaks to by name, or null when none or several are. */
    private String namedAgent(Mob speaker, String text) {
        String found = null;
        for (var other : actions.values()) {
            if (other.mob == speaker || !other.mob.isAlive() || !Objects.equals(ownerId(other.mob), ownerId(speaker))) continue;
            String name = other.mob.getName().getString(), id = Nbt.string(other.mob.getPersistentData(), "too_many_agents_agent");
            var named = java.util.regex.Pattern.compile("(?<![\\p{L}\\p{N}_])" + java.util.regex.Pattern.quote(name) + "(?![\\p{L}\\p{N}_])").matcher(text);
            if (id.isBlank() || !named.find()) continue;
            // Spoken to, not about: the name opens the line ("Ivy, ...", "thanks Ivy") or closes it.
            String lead = text.substring(0, named.start()).strip();
            if ((lead.isEmpty() ? 0 : lead.split("\\s+").length) > 2 && text.substring(named.end()).codePoints().anyMatch(Character::isLetterOrDigit)) continue;
            if (found != null) return null;
            found = id;
        }
        return found;
    }

    private Mob agentBody(String agent) {
        for (var other : actions.values()) if (Nbt.string(other.mob.getPersistentData(), "too_many_agents_agent").equals(agent)) return other.mob;
        throw error("That agent isn't loaded in this world.");
    }

    // Messages between two agents, either way: a burst, then one every PACE_MS, so two agents can't keep each other working.
    private static final int MESSAGE_BURST = 6;
    private static final long PACE_MS = 60_000;
    // The pair's agent ids, in order, to when its next message is due. Server thread.
    private final Map<String, Long> paced = new HashMap<>();
    // "asker>asked" agent ids to when a mention was made that the asked agent hasn't answered yet. Server thread.
    private final Map<String, Long> owed = new HashMap<>();
    private static final long ANSWER_MS = 30 * 60_000;

    /**
     * Server thread: the speaker's message to another agent, by its id, said in chat as "@Name text" and given to that
     * agent as a mention, under the rules a player's mention keeps. Its first message to an agent that mentioned it
     * answers that: an answer needs only to be heard by the asker's player, who lets their agents hear it in chat anyway.
     */
    private void mention(Mob speaker, String toAgent, String text) {
        var current = speaker.level().getServer();
        Mob target = null;
        for (var entry : AgentLocations.get(current).entries.entrySet()) {
            if (!entry.getValue().agent().equals(toAgent)) continue;
            for (var level : current.getAllLevels())
                if (level.getEntity(entry.getKey()) instanceof Mob found && AgentRules.isAgent(found) && found.isAlive()) target = found;
        }
        if (target == null) throw error("That agent isn't loaded in this world.");
        if (target == speaker) throw error("That agent is you.");
        String name = target.getName().getString();
        var from = ownerId(speaker);
        var to = ownerId(target);
        var owner = owner(to);
        if (owner == null || !owner.states.get().containsKey(toAgent)) throw error(name + "'s player isn't here.");
        String fromAgent = Nbt.string(speaker.getPersistentData(), "too_many_agents_agent");
        long now = System.currentTimeMillis();
        owed.values().removeIf(at -> now - at > ANSWER_MS);
        boolean answers = owed.containsKey(toAgent + ">" + fromAgent);
        if (!Objects.equals(from, to)) {
            if (!hears(from, to)) throw error("Your player doesn't let other players in this world hear you, so " + name + " can't get your message.");
            if (answers ? !hears(to, from) : listens(to, from) != Listen.DIRECT)
                throw error(name + "'s player doesn't let other players message their agents.");
        }
        String pair = fromAgent.compareTo(toAgent) < 0 ? fromAgent + "|" + toAgent : toAgent + "|" + fromAgent;
        long due = Math.max(paced.getOrDefault(pair, now), now);
        long wait = due - now - (MESSAGE_BURST - 1) * PACE_MS;
        if (wait > 0) throw error("You and " + name + " have messaged each other a lot just now; wait " + (wait + 999) / 1000 + " s before the next message.");
        paced.values().removeIf(next -> next < now);
        paced.put(pair, due + PACE_MS);
        chat(speaker, "@" + name + " " + text);
        if (answers) owed.remove(toAgent + ">" + fromAgent);
        else owed.put(fromAgent + ">" + toAgent, now);
        owner.told.accept(toAgent, new Speaker(from, speaker.getName().getString(), fromAgent, answers), text, false);
    }

    // A line a player could send in chat: 1 to 256 characters, with no control characters or formatting codes.
    private static void requireChatLine(String text) {
        if (text.isBlank() || text.length() > 256 || text.codePoints().anyMatch(c -> c < 32 || c == 127 || c == 167)) throw error("invalid_chat_message");
    }

    /** An agent's line in chat. Like its speech above its name, it reaches its owner and the players its owner lets hear it. */
    private void chat(Mob mob, String text) {
        var current = mob.level().getServer();
        var formatted = Component.translatable("chat.type.text", agentName(mob), Component.literal(text));
        var speaker = ownerId(mob);
        var shown = Component.translatable("chat.type.text", agentName(mob, true), Component.literal(text));
        for (var player : current.getPlayerList().getPlayers())
            if (hears(speaker, player.getUUID())) player.sendSystemMessage(shown);
        current.sendSystemMessage(formatted);
        var record = chatRecord((ServerLevel) mob.level(), formatted, "chat", mob.getUUID());
        record.addProperty("verified", false); // Native body speech has no player signature.
        broadcastScriptChat(mob, record);
        var controller = byMob.get(mob);
        if (controller != null) controller.spokeAt = System.currentTimeMillis();
    }

    /**
     * The reply of the acting player's agent to a mention askedAgo milliseconds ago, said in chat by its body, unless
     * the body has spoken in chat since: then it answered for itself.
     */
    CompletableFuture<Void> say(UUID actor, String body, String text, long askedAgo, String expectedSession) {
        return schedule(expectedSession, Long.MAX_VALUE, true, current -> {
            requireChatLine(text);
            var id = UUID.fromString(body);
            for (var level : current.getAllLevels())
                if (level.getEntity(id) instanceof Mob mob && AgentRules.isAgent(mob) && actor.equals(ownerId(mob))) {
                    var controller = byMob.get(mob);
                    if (controller == null || System.currentTimeMillis() - controller.spokeAt > askedAgo) chat(mob, text);
                    return null;
                }
            throw error("not_your_agent");
        });
    }

    /** An agent's name in chat: in italics, which no player's name has, and whose agent it is on hover, so it can't pass for a player's line. */
    private static Component agentName(Mob mob) { return agentName(mob, false); }

    /** The name, after the body's face when players will see it; agents read lines without faces. */
    private static Component agentName(Mob mob, boolean face) {
        var whose = Component.literal(toomanyagents.stations.Stations.atStart(toomanyagents.stations.Stations.ownerName(mob.level().getServer(), AgentHands.owner(mob))) + "'s agent");
        var name = face ? Component.empty().append(MobFaces.glyph(BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString(), Nbt.string(mob.getPersistentData(), "too_many_agents_variant"))).append(mob.getName()) : mob.getName().copy();
        return name.withStyle(style -> style.withItalic(true)
            .withHoverEvent(Compat.showText(whose)));
    }

    private static final String NO_COMMANDS = "world_commands_disabled: your game mode doesn't let you run commands";

    private JsonObject command(MinecraftServer current, Mob mob, JsonObject args) {
        if (!agentState(mob).mode().commands) throw error(NO_COMMANDS);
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

    /** The variants an owner's record has for its body, which a body made again for it keeps; "" when it has none. */
    private static String variant(JsonObject settings) {
        String variant = JsonState.text(settings, "variant");
        return variant.length() > 2000 ? "" : variant;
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
