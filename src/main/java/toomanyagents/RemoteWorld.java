package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

import toomanyagents.GameAccess.AgentState;
import toomanyagents.GameAccess.Body;
import toomanyagents.GameAccess.BodyRecords;
import toomanyagents.GameAccess.Operation;
import toomanyagents.GameAccess.Respawn;
import toomanyagents.GameAccess.SpawnPoint;
import toomanyagents.screens.GuestScreens;
import toomanyagents.screens.ScreenTools;

/** A guest's world: the host's, reached over Link. Its getters answer from what the host last pushed. */
final class RemoteWorld implements World {
    private static final long CALL_MILLIS = 400_000, REQUEST_MILLIS = 60_000, SPAWN_MILLIS = 120_000;
    private final BiConsumer<String, Body> observed;
    private final BiConsumer<Body, Boolean> lost;
    private final java.util.function.Consumer<JsonObject> tags;
    private final GameAccess.Told told;
    // Published by the network thread; the objects are never changed after.
    private volatile String session;
    // What this world's host proves itself by; keys this player's records for the world. See LocalState.joined.
    private volatile String hostSecret = "";
    private volatile JsonObject world = new JsonObject();
    private volatile boolean paused;
    private volatile Map<String, JsonObject> bodies = Map.of();
    private final Map<String, ScriptStream> streams = new ConcurrentHashMap<>();
    // Agents whose spawn got no answer, with how often the host was asked to discard it. The host may have made their
    // bodies, which no record here knows. One ask at a time each, and only a few: past that, the host offers them as unowned.
    private final Map<String, Integer> unanswered = new ConcurrentHashMap<>();
    private final Set<String> discarding = ConcurrentHashMap.newKeySet();
    private static final int DISCARD_TRIES = 5;
    // Client thread only.
    private long helloAt, discardAt;
    private String sentOwner, ownerSession, sentTags, sentProjects;
    // Whether the host answered this connection's hello, which tells it this client's version.
    private volatile boolean introduced;
    // This owner's BB projects, as AgentService last listed them.
    private volatile JsonObject projects = JsonState.object("instanceId", "", "rows", new JsonArray());

    /** One agent turn's calls. Closing it fails the ones still in flight; the host revokes what hasn't started. */
    private final class Scope implements World.Scope {
        final String id = UUID.randomUUID().toString();
        final String session;
        final Set<CompletableFuture<?>> pending = new HashSet<>();
        String closed;

        Scope(String session) { this.session = session; }

        public synchronized int pendingCount() { return pending.size(); }

        public void close(String reason) {
            ArrayList<CompletableFuture<?>> failing;
            synchronized (this) {
                if (closed != null) return;
                closed = reason == null ? "turn_closed" : reason;
                failing = new ArrayList<>(pending);
                pending.clear();
            }
            Link.publish("scope.close", JsonState.object("scope", id, "reason", closed));
            for (var call : failing) call.completeExceptionally(new IllegalStateException(closed));
        }

        <T> CompletableFuture<T> track(Supplier<CompletableFuture<T>> call) {
            CompletableFuture<T> future;
            synchronized (this) {
                if (closed != null) return CompletableFuture.failedFuture(new IllegalStateException(closed));
                future = call.get();
                pending.add(future);
            }
            future.whenComplete((done, failure) -> { synchronized (this) { pending.remove(future); } });
            return future;
        }
    }

    /** told: a message another player addressed to one of this owner's agents, by agent id, with who said it. */
    // What happened to this player's things while they were away, as the host tells it once they're back.
    private final java.util.function.Consumer<com.google.gson.JsonArray> news;

    RemoteWorld(BiConsumer<String, Body> observed, BiConsumer<Body, Boolean> lost, java.util.function.Consumer<JsonObject> tags, GameAccess.Told told,
                java.util.function.Consumer<com.google.gson.JsonArray> news) {
        this.news = news;
        this.observed = observed;
        this.lost = lost;
        this.tags = tags;
        this.told = told;
        Link.listen(this::event);
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> clear());
    }

    /** The host's world session, or null when not joined to a world with Too Many Agents. */
    String session() { return session; }

    private void clear() {
        session = null;
        refusal = null;
        introduced = false;
        hostSecret = "";
        world = new JsonObject();
        paused = false;
        bodies = Map.of();
        streams.clear();
        GuestScreens.clear();
        // A rejoined host knows nothing of this owner, even in the same world session.
        sentProjects = sentOwner = ownerSession = sentTags = null;
    }

    /** Client thread, every tick while not hosting: asks the host for its world until it answers. */
    void tick() {
        if (Minecraft.getInstance().getConnection() == null) {
            if (session != null) clear();
            return;
        }
        publishProjects();
        long now = System.currentTimeMillis();
        if (session != null && !unanswered.isEmpty() && now - discardAt >= 2000) {
            discardAt = now;
            for (String agentId : unanswered.keySet()) {
                if (!discarding.add(agentId)) continue;
                Link.request("discardSpawn", args("agentId", agentId), REQUEST_MILLIS).whenComplete((done, failure) -> {
                    discarding.remove(agentId);
                    if (failure == null || unanswered.merge(agentId, 1, Integer::sum) >= DISCARD_TRIES) unanswered.remove(agentId);
                });
            }
        }
        // Asked until answered, even when the host's own hello came first, so the host learns this client's version.
        if (introduced || !Link.connected() || now - helloAt < 1000) return;
        helloAt = now;
        Link.request("hello", JsonState.object("version", Link.version()), 10_000).whenComplete((value, failure) -> {
            if (failure != null || !(value instanceof JsonObject hello)) return;
            introduced = true;
            welcome(hello);
        });
    }

    /** Client thread: this owner's records and agent states, for the host's tick, when they changed. */
    void publishOwner(BodyRecords records, Map<String, AgentState> states) {
        String current = session;
        if (current == null) return;
        var rows = new JsonObject();
        states.forEach((id, state) -> rows.add(id, WorldServer.json(state)));
        var data = new JsonObject();
        data.add("records", WorldServer.json(records));
        data.add("states", rows);
        data.add("levels", TooManyAgentsClientSettings.get().listenLevels());
        String text = data.toString();
        if (current.equals(ownerSession) && text.equals(sentOwner)) return;
        ownerSession = current;
        sentOwner = text;
        Link.publish("owner", data);
    }

    /** Client thread: what other players see of this owner's agents, when it changed. */
    void publishTags(JsonObject tags) {
        String current = session;
        if (current == null) return;
        String text = current + "\n" + tags;
        if (text.equals(sentTags)) return;
        sentTags = text;
        Link.publish("tags", tags);
    }

    // Link's thread.
    private void event(String op, JsonObject data) {
        switch (op) {
            case "hello", "world" -> welcome(data);
            case "bodies" -> {
                var next = new HashMap<String, JsonObject>();
                for (var entry : data.entrySet()) next.put(entry.getKey(), entry.getValue().getAsJsonObject());
                bodies = Map.copyOf(next);
            }
            case "body.observed" -> observed.accept(JsonState.text(data, "agentId"), WorldServer.body(data.get("body")));
            case "body.lost" -> lost.accept(WorldServer.body(data.get("body")), JsonState.flag(data, "died"));
            case "rod.landed" -> {
                // Only a cast this client sent comes back: the host names it by the nonce sent with it.
                String spawn = toomanyagents.stations.SummoningRod.landed(JsonState.text(data, "nonce"));
                if (spawn != null) toomanyagents.stations.SummoningOrb.summon.accept(spawn, WorldServer.blockPos(data.get("pos")));
            }
            case "tags" -> tags.accept(data);
            case "told" -> {
                UUID from;
                try { from = UUID.fromString(JsonState.text(data, "from")); } catch (IllegalArgumentException invalid) { return; }
                told.accept(JsonState.text(data, "agentId"), from, JsonState.text(data, "name"), JsonState.text(data, "text"));
            }
            case "screens" -> GuestScreens.pushed(data);
            case "news" -> news.accept(JsonState.array(data, "news"));
            case "stream" -> {
                var stream = streams.get(JsonState.text(data, "request"));
                if (stream != null) stream.offer(JsonState.obj(data, "snapshot"));
            }
            default -> {}
        }
    }

    // Why this client's agents can't join, when the host runs another version; null otherwise.
    private volatile String refusal;

    String refusal() { return refusal; }

    private void welcome(JsonObject data) {
        // One still on its way when this client left.
        if (!Link.connected()) return;
        // Agents join only a host running this same version: another's requests and fields differ.
        String version = JsonState.text(data, "version"), host = JsonState.text(JsonState.obj(data, "world"), "host");
        if (!version.equals(Link.version())) {
            String where = host.isBlank() ? "This server" : host + "'s world";
            refusal = where + " runs " + (version.isBlank() ? "an older Too Many Agents" : "Too Many Agents " + version) + " - you have "
                + Link.version() + ". Use the same version to bring your agents.";
            return;
        }
        refusal = null;
        // A host that can't prove which world it is isn't joined: this player's records stay apart from it.
        String secret = JsonState.text(data, "hostSecret");
        if (!secret.matches("[0-9a-f]{64}")) return;
        String next = WorldServer.string(data, "worldSession");
        if (!Objects.equals(next, session)) bodies = Map.of();
        world = JsonState.obj(data, "world");
        paused = JsonState.flag(data, "paused");
        hostSecret = secret;
        session = next;
    }

    public String hostSecret() { return hostSecret; }

    // Requests

    private <T> CompletableFuture<T> request(String op, JsonObject args, long timeout, Function<JsonElement, T> decode) {
        var result = new CompletableFuture<T>();
        Link.request(op, args, timeout).whenComplete((value, failure) -> {
            if (failure != null) {
                result.completeExceptionally(failure(failure));
                return;
            }
            try { result.complete(decode.apply(value)); }
            catch (RuntimeException invalid) { result.completeExceptionally(invalid); }
        });
        return result;
    }

    private CompletableFuture<JsonObject> object(String op, JsonObject args) { return request(op, args, REQUEST_MILLIS, JsonElement::getAsJsonObject); }

    private CompletableFuture<Void> done(String op, JsonObject args) { return request(op, args, REQUEST_MILLIS, value -> null); }

    /** The host's failure as GameAccess would have raised it. */
    private static RuntimeException failure(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        if (failure instanceof java.util.concurrent.TimeoutException) return new IllegalStateException(toomanyagents.ui.Players.hostsWorld(true) + " didn't answer in time; the outcome is unknown.");
        if (!(failure instanceof Link.Failure link)) return failure instanceof RuntimeException runtime ? runtime : new IllegalStateException(failure);
        return switch (link.kind) {
            case "stale" -> new AgentService.StaleSessionException();
            case "spawn_rejected" -> new GameAccess.SpawnRejected();
            case "script_rejected" -> ScriptRequestRejection.of(link.code, link.getMessage());
            case "disconnected" -> new IllegalStateException("The connection to " + toomanyagents.ui.Players.hostsWorld() + " closed; the outcome is unknown.");
            case "not_sent" -> new IllegalStateException("Not connected to " + toomanyagents.ui.Players.hostsWorld() + "; nothing was done.");
            default -> new IllegalStateException(link.getMessage());
        };
    }

    private static Scope own(World.Scope scope) {
        if (scope == null || scope instanceof Scope) return (Scope) scope;
        throw new IllegalArgumentException("Not a scope of this world.");
    }

    private static JsonObject args(Object... pairs) { return JsonState.object(pairs); }

    // World

    public boolean isPaused() { return paused; }

    public World.Scope newToolScope(String expectedSession) {
        var scope = new Scope(expectedSession);
        if (expectedSession == null || !expectedSession.equals(session)) scope.closed = "world_session_changed";
        return scope;
    }

    public CompletableFuture<JsonObject> callInTurn(World.Scope scope, Body body, Operation operation, JsonObject args) {
        return callInTurn(scope, body, operation, args, Long.MAX_VALUE);
    }

    /** Deadlines are on each game's own clock, so the host is sent the time left. */
    private static long left(long expiresAt) {
        return expiresAt == Long.MAX_VALUE ? Long.MAX_VALUE : expiresAt - GameAccess.activeNanos();
    }

    public CompletableFuture<JsonObject> callInTurn(World.Scope scope, Body body, Operation operation, JsonObject args, long expiresAt) {
        return callInTurn(scope, body, operation, args, expiresAt, null);
    }

    public CompletableFuture<JsonObject> callInTurn(World.Scope turn, Body body, Operation operation, JsonObject args, long expiresAt, ScriptStream stream) {
        var scope = own(turn);
        var message = args("scope", scope.id, "session", scope.session, "body", WorldServer.json(body), "operation", operation.name(),
            "args", args == null ? new JsonObject() : args, "expiresAt", left(expiresAt));
        if (stream == null) return scope.track(() -> request("callInTurn", message, CALL_MILLIS, JsonElement::getAsJsonObject));
        String id = UUID.randomUUID().toString();
        message.addProperty("stream", true);
        message.addProperty("request", id);
        streams.put(id, stream);
        var future = scope.track(() -> request("callInTurn", message, CALL_MILLIS, JsonElement::getAsJsonObject));
        future.whenComplete((done, failure) -> streams.remove(id));
        // A reader that left or fell too far behind: the host stops the script, as it would its own.
        stream.completion.whenComplete((done, failure) -> {
            if (failure != null && !future.isDone()) Link.publish("stream.close", args("request", id));
        });
        return future;
    }

    public CompletableFuture<JsonObject> call(Body body, String expectedSession, Operation operation, JsonObject args) {
        return request("call", args("body", WorldServer.json(body), "session", expectedSession, "operation", operation.name(),
            "args", args == null ? new JsonObject() : args), CALL_MILLIS, JsonElement::getAsJsonObject);
    }

    /**
     * The host chooses the screen among this owner's own and leases it; this client, where its page is, carries the call
     * out and tells the host when it ends. Closing the scope fails the wait, and the lease still ends.
     */
    public CompletableFuture<JsonObject> screen(World.Scope turn, ScreenTools.Caller caller, String tool, JsonObject args, long expiresAt) {
        var scope = own(turn);
        var arguments = args == null ? new JsonObject() : args.deepCopy();
        java.util.function.BooleanSupplier live = () -> {
            synchronized (scope) { if (scope.closed != null) return false; }
            return Objects.equals(scope.session, session);
        };
        var message = args("agentId", caller.agentId(), "threadId", caller.threadId(), "name", caller.name(), "projectId", caller.projectId(),
            "body", caller.body() == null ? null : caller.body().toString(), "tool", tool, "args", arguments, "session", scope.session,
            "expiresAt", left(expiresAt));
        var result = scope.track(() -> {
            var resolved = request("screen.begin", message, REQUEST_MILLIS, JsonElement::getAsJsonObject).thenApply(begun -> {
                String handle = WorldServer.string(begun, "handle");
                return ScreenTools.remote(begun, caller, tool, arguments, live, () -> {
                    if (handle != null) Link.publish("screen.end", args("handle", handle));
                });
            });
            // Bounded overall, like the host's own calls. Once the result is in, the call's waits and lease end.
            var run = resolved.thenCompose(ScreenTools.Call::run).orTimeout(ScreenTools.CALL_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
            resolved.thenAccept(call -> run.whenComplete((done, failure) -> call.finish()));
            return run;
        });
        return ScreenTools.settle(result.whenComplete((done, failure) -> scope.close("tool_finished")));
    }

    public void releaseScreenLeases(String thread, String expectedSession) {
        Link.publish("releaseScreenLeases", args("thread", thread, "session", expectedSession));
    }

    public void requestActionStop(Body body, String expectedSession) { requestActionStop(body, expectedSession, null); }

    public void requestActionStop(Body body, String expectedSession, String scriptId) {
        if (body == null || expectedSession == null || !expectedSession.equals(session)) return;
        Link.publish("requestActionStop", args("body", WorldServer.json(body), "session", expectedSession, "scriptId", scriptId));
    }

    public JsonObject cached(Body body) {
        var row = bodies.get(body.entityUuid());
        return row != null && row.get("cached") instanceof JsonObject cached ? cached.deepCopy() : new JsonObject();
    }

    public int undoable(String agentId) {
        for (var row : bodies.values()) if (agentId.equals(JsonState.text(row, "agent"))) return row.get("undoable").getAsInt();
        return 0;
    }

    public boolean joined() { return true; }

    public JsonObject position(Body body) {
        var row = bodies.get(body.entityUuid());
        return row != null && row.get("position") instanceof JsonObject position ? position.deepCopy() : null;
    }

    public JsonObject settings(Body body) {
        var state = cached(body);
        state.remove("action");
        return state;
    }

    public JsonObject worldInfo() { return world.deepCopy(); }

    /** The world info as the host last sent it, only to read: it is replaced, never changed. */
    JsonObject worldVersion() { return world; }

    public String stationId(String agentId) { return GameAccess.stationId(world, agentId); }

    /** Null, rather than GameAccess's errors, for a world the host must first resolve or a newer format: the host sees those. */
    public String currentWorldId() {
        var current = world;
        if (session == null || JsonState.flag(current, "newerFormat") || JsonState.flag(current, "needsDecision")) return null;
        String id = JsonState.text(current, "id");
        return id.isBlank() ? null : id;
    }

    public boolean belongsToCurrentWorld(Body body) {
        String id = currentWorldId();
        return body != null && id != null && id.equals(body.world());
    }

    /** Kept for publishProjects, which sends them from the client thread once the host's world has answered. */
    public void stationProjects(String instanceId, JsonArray rows) {
        // Only what stations need: which projects they may name, and their colors.
        var kept = new JsonArray();
        for (var value : rows) {
            var row = value.getAsJsonObject();
            kept.add(JsonState.object("id", JsonState.text(row, "id"), "kind", JsonState.text(row, "kind"), "color", JsonState.text(row, "color")));
        }
        projects = JsonState.object("instanceId", instanceId, "rows", kept);
    }

    /** Client thread: the host resolves this owner's stations and project blocks through these, so send them when they change. */
    private void publishProjects() {
        String current = session;
        if (current == null) return;
        var data = projects;
        // Until BB connects there are no projects to say: the host keeps the ones it last had.
        if (JsonState.text(data, "instanceId").isBlank()) return;
        String text = current + "\n" + data;
        if (text.equals(sentProjects)) return;
        sentProjects = text;
        Link.publish("projects", data);
    }

    public CompletableFuture<JsonObject> worldMetadata(String expectedSession, long expiresAt) {
        return object("worldMetadata", args("session", expectedSession, "expiresAt", left(expiresAt)));
    }

    public CompletableFuture<Void> releaseStation(String agentId, String expectedSession) {
        return done("releaseStation", args("agentId", agentId, "session", expectedSession));
    }

    public CompletableFuture<Void> releaseArchivedStation(String agentId, String expectedSession) {
        // The host closes only its own screens' built-in pages; this owner's pages are kept here.
        String station = stationId(agentId);
        if (!station.isBlank()) GuestScreens.closeStationBuiltins(station);
        return done("releaseArchivedStation", args("agentId", agentId, "session", expectedSession));
    }

    public CompletableFuture<JsonObject> undo(String agentId, String expectedSession) {
        return object("undo", args("agentId", agentId, "session", expectedSession));
    }

    public CompletableFuture<Void> projectRemoved(String projectId, String expectedSession) {
        return done("projectRemoved", args("projectId", projectId, "session", expectedSession));
    }

    public CompletableFuture<JsonObject> blockUi(JsonObject request, String session) {
        return object("blockUi", args("request", request, "session", session));
    }

    public CompletableFuture<JsonObject> configureStation(String idOrName, JsonObject fields, String expectedSession, long expiresAt) {
        return object("configureStation", args("idOrName", idOrName, "fields", fields, "session", expectedSession, "expiresAt", left(expiresAt)));
    }

    public CompletableFuture<JsonObject> worldCommand(JsonObject request, String expectedSession) {
        return object("worldCommand", args("request", request, "session", expectedSession));
    }

    public CompletableFuture<Void> openInventory(Body ref, String expectedSession, String agentId, String name) {
        return done("openInventory", args("body", WorldServer.json(ref), "session", expectedSession, "agentId", agentId, "name", name));
    }

    public CompletableFuture<JsonObject> inventory(Body ref, String expectedSession) {
        return object("inventory", args("body", WorldServer.json(ref), "session", expectedSession));
    }

    public CompletableFuture<Body> updateSettings(Body initialRef, String expectedSession, JsonObject settings) {
        return request("updateSettings", args("body", WorldServer.json(initialRef), "session", expectedSession, "settings", settings), REQUEST_MILLIS, value -> {
            var row = value.getAsJsonObject();
            var updated = WorldServer.body(row.get("body"));
            // The caller reads the body's settings back at once; the host's next push would be too late for it.
            var next = new HashMap<>(bodies);
            var cached = next.containsKey(updated.entityUuid()) ? next.get(updated.entityUuid()).deepCopy() : new JsonObject();
            cached.add("cached", row.get("cached"));
            next.put(updated.entityUuid(), cached);
            bodies = Map.copyOf(next);
            return updated;
        });
    }

    public CompletableFuture<JsonArray> bodies() { return request("bodies", new JsonObject(), REQUEST_MILLIS, JsonElement::getAsJsonArray); }

    public CompletableFuture<Body> spawn(String name, String entityType, String agentId, BlockPos target, String expectedSession, long expiresAt,
                                         BiConsumer<Body, SpawnPoint> remember) {
        return spawned("spawn", args("name", name, "entityType", entityType, "agentId", agentId, "target", WorldServer.json(target),
            "session", expectedSession, "expiresAt", left(expiresAt)), null, remember);
    }

    public CompletableFuture<Body> spawnNear(String name, String entityType, String agentId, Body parent, BlockPos target,
                                             String expectedSession, World.Scope callerScope, long expiresAt, BiConsumer<Body, SpawnPoint> remember) {
        return spawned("spawnNear", args("name", name, "entityType", entityType, "agentId", agentId, "parent", WorldServer.json(parent),
            "target", WorldServer.json(target), "session", expectedSession, "expiresAt", left(expiresAt)), own(callerScope), remember);
    }

    public CompletableFuture<Body> spawnAtStation(String name, String entityType, String fallbackType, String agentId, String projectId,
                                                  String stationId, String expectedSession, World.Scope callerScope, long expiresAt, BiConsumer<Body, SpawnPoint> remember) {
        return spawned("spawnAtStation", args("name", name, "entityType", entityType, "fallbackType", fallbackType, "agentId", agentId,
            "projectId", projectId, "stationId", stationId, "session", expectedSession, "expiresAt", left(expiresAt)), own(callerScope), remember);
    }

    /** The body exists on the host before the owner records it here. Whenever it isn't recorded, the host is asked to remove it again. */
    private CompletableFuture<Body> spawned(String op, JsonObject args, Scope scope, BiConsumer<Body, SpawnPoint> remember) {
        String session = WorldServer.string(args, "session"), agentId = WorldServer.string(args, "agentId");
        var result = new CompletableFuture<Body>();
        Supplier<CompletableFuture<Body>> send = () -> {
            Link.request(op, args, SPAWN_MILLIS).whenComplete((value, failure) -> {
                if (failure != null) {
                    var cause = failure;
                    while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
                    if (!(cause instanceof Link.Failure answer) || answer.kind.equals("disconnected")) unanswered.put(agentId, 0);
                    result.completeExceptionally(failure(failure));
                    return;
                }
                Body body = null;
                try {
                    var row = value.getAsJsonObject();
                    body = WorldServer.body(row.get("body"));
                    // The turn that asked may have closed while the host was spawning.
                    if (result.isDone()) throw new IllegalStateException("turn_closed");
                    remember.accept(body, WorldServer.spawnPoint(row.get("spawnPoint")));
                    result.complete(body);
                } catch (RuntimeException unrecorded) {
                    if (body != null) unanswered.put(agentId, 0);
                    result.completeExceptionally(unrecorded);
                }
            });
            return result;
        };
        if (scope == null) return send.get();
        args.addProperty("scope", scope.id);
        return scope.track(send);
    }

    public CompletableFuture<Body> recoverBody(Body ref, String agentId, JsonObject settings, String expectedSession) {
        return request("recoverBody", args("body", WorldServer.json(ref), "agentId", agentId, "settings", settings, "session", expectedSession),
            REQUEST_MILLIS, WorldServer::body);
    }

    public CompletableFuture<Respawn> respawnBody(Body ref, String agentId, JsonObject settings, String expectedSession) {
        return request("respawnBody", args("body", WorldServer.json(ref), "agentId", agentId, "settings", settings, "session", expectedSession),
            REQUEST_MILLIS, WorldServer::respawn);
    }

    public CompletableFuture<String> saveBody(Body ref, String session) {
        return request("saveBody", args("body", WorldServer.json(ref), "session", session), REQUEST_MILLIS,
            value -> value == null || value.isJsonNull() ? null : value.getAsString());
    }

    public CompletableFuture<Void> suspendBody(Body ref, String saved, String session) {
        return done("suspendBody", args("body", WorldServer.json(ref), "saved", saved, "session", session));
    }

    public CompletableFuture<Body> restoreSavedBody(Body ref, String saved, String session) {
        return request("restoreSavedBody", args("body", WorldServer.json(ref), "saved", saved, "session", session), REQUEST_MILLIS, WorldServer::body);
    }

    public CompletableFuture<Void> removeAgent(Body ref, String expectedSession, String agentId, boolean knownRemoved) {
        return done("removeAgent", args("body", WorldServer.json(ref), "session", expectedSession, "agentId", agentId, "knownRemoved", knownRemoved));
    }

    public CompletableFuture<Void> announceCommunication(Body sender, Body recipient, String session, String summary) {
        return done("announceCommunication", args("sender", WorldServer.json(sender), "recipient", WorldServer.json(recipient),
            "session", session, "summary", summary));
    }

    public CompletableFuture<Boolean> tell(String body, String text, String session) {
        return request("tell", args("body", body, "text", text, "session", session), REQUEST_MILLIS, JsonElement::getAsBoolean);
    }

    public void forgetDimension(Body previous) {
        if (previous != null) Link.publish("forgetDimension", args("body", WorldServer.json(previous)));
    }
}
