package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

import toomanyagents.GameAccess.AgentState;
import toomanyagents.GameAccess.Body;
import toomanyagents.GameAccess.BodyRecords;
import toomanyagents.GameAccess.Operation;
import toomanyagents.GameAccess.Respawn;
import toomanyagents.GameAccess.SpawnPoint;

/** The host's world as guests reach it: each guest's RemoteWorld calls arrive here and run as that player. */
final class WorldServer implements Link.Server {
    private static final Logger LOG = LogUtils.getLogger();
    private static final List<String> BODY_KEYS = List.of("body", "parent", "sender", "recipient");
    private final GameAccess game;
    private final Supplier<MinecraftServer> server;
    private final Supplier<String> session;
    private final Map<UUID, Guest> guests = new ConcurrentHashMap<>();
    private final Supplier<JsonObject> hostTags;
    private final java.util.function.Consumer<JsonObject> hostClient;
    // Server thread only: what the host's own client was last given.
    private String sentTags;
    // Signs the stored bodies guests keep. Read on the server thread before any guest can ask.
    private volatile byte[] key = new byte[0];
    private static final int MAX_IN_FLIGHT = 256, MAX_SCOPES = 256, MAX_TAGS = 512;

    /** A joined player: what their own agent service last published, and what they opened here. */
    private static final class Guest {
        volatile BodyRecords records;
        volatile Map<String, AgentState> states = Map.of();
        final Map<String, World.Scope> scopes = new ConcurrentHashMap<>();
        final Map<String, ScriptStream> streams = new ConcurrentHashMap<>();
        final java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger();
        // Server thread only: what the last pushes held. The world reports every body every tick.
        String sentWorld, sentBodies, sentTags;
        final Map<String, Body> observed = new HashMap<>();
        // What other players may see of this guest's agents, as it last sent them.
        volatile JsonObject tags = new JsonObject();
        volatile GameAccess.Owner owner;
    }

    /** hostTags: what other players may see of the host's agents. hostClient: takes every player's, as each guest gets them. */
    WorldServer(GameAccess game, Supplier<MinecraftServer> server, Supplier<String> session, Supplier<JsonObject> hostTags, java.util.function.Consumer<JsonObject> hostClient) {
        this.game = game;
        this.server = server;
        this.session = session;
        this.hostTags = hostTags;
        this.hostClient = hostClient;
        NeoForge.EVENT_BUS.addListener(this::loggedIn);
        NeoForge.EVENT_BUS.addListener(this::loggedOut);
        // A cast summons through its caster's own client: the host's in process, a guest's over the link.
        toomanyagents.stations.SummoningOrb.landed = (caster, spawn, pos) -> {
            if (isHost(caster)) toomanyagents.stations.SummoningOrb.summon.accept(spawn, pos);
            else Link.send(caster, "rod.landed", JsonState.object("spawn", spawn, "pos", json(pos)));
        };
    }

    private void loggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        var current = server.get();
        if (!(event.getEntity() instanceof ServerPlayer player) || current == null || session.get() == null
            || player.getServer() != current || isHost(player)) return;
        var uuid = player.getUUID();
        var guest = new Guest();
        guest.owner = new GameAccess.Owner(() -> guest.records, () -> guest.states,
            (agentId, body) -> { if (!body.equals(guest.observed.put(agentId, body))) send(uuid, "body.observed", JsonState.object("agentId", agentId, "body", json(body))); },
            (body, died) -> send(uuid, "body.lost", JsonState.object("body", json(body), "died", died)));
        guest.owner.told = (agentId, message) -> send(uuid, "told", JsonState.object("agentId", agentId, "message", message));
        guests.put(uuid, guest);
        game.guest(uuid, guest.owner);
        // The guest also asks, in case its channel isn't open yet.
        Link.send(player, "hello", hello(uuid));
    }

    private void loggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        var uuid = event.getEntity().getUUID();
        var guest = guests.remove(uuid);
        if (guest == null) return;
        game.guestLeft(uuid);
        guest.scopes.values().forEach(scope -> scope.close("owner_disconnected"));
        guest.scopes.clear();
        guest.streams.values().forEach(stream -> stream.fail(new IllegalStateException("owner_disconnected")));
    }

    private static boolean isHost(ServerPlayer player) { return toomanyagents.stations.Stations.isHost(player.server, player.getUUID()); }

    private JsonObject hello(UUID player) {
        var data = new JsonObject();
        data.addProperty("worldSession", session.get());
        var world = game.as(player).worldInfo();
        // A screen's page is its owner's alone.
        for (var link : JsonState.array(world, "screenLinks")) if (link instanceof JsonObject row) row.remove("url");
        data.add("world", world);
        data.addProperty("paused", game.isPaused());
        return data;
    }

    /** Server thread. */
    private void send(UUID player, String op, JsonObject data) {
        var current = server.get();
        var to = current == null ? null : current.getPlayerList().getPlayer(player);
        if (to != null) Link.send(to, op, data);
    }

    /** Server thread, every tick: each guest's world and bodies, and everyone's agent tags, when they changed. */
    void tick(MinecraftServer current) {
        if (current != server.get() || session.get() == null || current.getTickCount() % 5 != 0) return;
        if (key.length == 0) key = AgentLocations.get(current).key();
        // What guests publish is checked where it arrives, but nothing of theirs may stop the host's tick.
        try { push(current); }
        catch (RuntimeException failure) { LOG.warn("Could not publish the world to its players", failure); }
    }

    private void push(MinecraftServer current) {
        var tags = tags(current);
        var host = current.getSingleplayerProfile();
        var forHost = host == null ? tags : heard(tags, host.getId());
        if (!(session.get() + "\n" + forHost).equals(sentTags)) {
            sentTags = session.get() + "\n" + forHost;
            hostClient.accept(forHost);
        }
        guests.forEach((uuid, guest) -> {
            var player = current.getPlayerList().getPlayer(uuid);
            if (player == null) return;
            var forGuest = heard(tags, uuid);
            String tagsText = forGuest.toString();
            if (!tagsText.equals(guest.sentTags)) {
                guest.sentTags = tagsText;
                Link.send(player, "tags", forGuest);
            }
            var world = hello(uuid);
            String text = world.toString();
            if (!text.equals(guest.sentWorld)) {
                guest.sentWorld = text;
                Link.send(player, "world", world);
            }
            var bodies = new JsonObject();
            for (var entry : guest.states.entrySet()) {
                var state = entry.getValue();
                if (state.body() == null || game.othersBody(uuid, state.body())) continue;
                var row = new JsonObject();
                row.add("cached", game.cached(state.body()));
                row.add("position", game.position(state.body()));
                row.addProperty("agent", entry.getKey());
                row.addProperty("undoable", game.undoable(entry.getKey()));
                bodies.add(state.body().entityUuid(), row);
            }
            text = bodies.toString();
            if (!text.equals(guest.sentBodies)) {
                guest.sentBodies = text;
                Link.send(player, "bodies", bodies);
            }
        });
    }

    // Network thread from here on, unless noted.

    @Override
    public void event(ServerPlayer from, String op, JsonObject data) {
        var uuid = from.getUUID();
        var guest = guests.get(uuid);
        var current = server.get();
        if (guest == null || current == null) return;
        try {
            switch (op) {
                case "owner" -> {
                    guest.records = bodyRecords(data.get("records"));
                    var states = new HashMap<String, AgentState>();
                    for (var entry : JsonState.obj(data, "states").entrySet()) states.put(entry.getKey(), agentState(entry.getValue().getAsJsonObject()));
                    guest.states = Map.copyOf(states);
                    var levels = new HashMap<UUID, String>();
                    for (var entry : JsonState.obj(data, "levels").entrySet()) {
                        String level = entry.getValue().getAsString();
                        if (level.equals("talk") || level.equals("direct")) levels.put(UUID.fromString(entry.getKey()), level);
                    }
                    guest.owner.listens = Map.copyOf(levels);
                }
                case "tags" -> {
                    // Only flat rows keyed by body: every player's client reads these.
                    var rows = new JsonObject();
                    for (var entry : data.entrySet()) {
                        if (rows.size() >= MAX_TAGS || !(entry.getValue() instanceof JsonObject row)) continue;
                        UUID.fromString(entry.getKey());
                        var flat = new JsonObject();
                        for (var field : row.entrySet()) {
                            if (!(field.getValue() instanceof JsonPrimitive value)) continue;
                            flat.add(field.getKey(), value.isString() && value.getAsString().length() > 2048 ? new JsonPrimitive(value.getAsString().substring(0, 2048)) : value);
                        }
                        rows.add(entry.getKey(), flat);
                    }
                    guest.tags = rows;
                }
                case "projects" -> game.as(uuid).stationProjects(JsonState.text(data, "instanceId"), JsonState.array(data, "rows"));
                case "stream.close" -> {
                    var stream = guest.streams.get(JsonState.text(data, "request"));
                    if (stream != null) stream.fail(new IllegalStateException("script_state_connection_closed"));
                }
                case "scope.close" -> {
                    var scope = guest.scopes.remove(JsonState.text(data, "scope"));
                    if (scope != null) scope.close(string(data, "reason"));
                }
                case "requestActionStop" -> onServer(current, uuid, data, world ->
                    world.requestActionStop(body(data.get("body")), string(data, "session"), string(data, "scriptId")));
                case "forgetDimension" -> onServer(current, uuid, data, world -> world.forgetDimension(body(data.get("body"))));
                case "releaseScreenLeases" -> {
                    // Without a thread it would end everyone's leases, the host's too.
                    String thread = JsonState.text(data, "thread");
                    boolean mine = guest.states.values().stream().anyMatch(state -> thread.equals(state.threadId()));
                    // A guest can publish any thread id, so it must also be no one else's.
                    if (mine && !game.othersThread(uuid, thread)) game.as(uuid).releaseScreenLeases(thread, string(data, "session"));
                }
                case "castRod" -> {
                    var hand = net.minecraft.world.InteractionHand.valueOf(JsonState.text(data, "hand"));
                    // Opaque to the host: it only comes back to this player where the orb lands.
                    String spawn = com.google.gson.JsonParser.parseString(JsonState.text(data, "spawn")).getAsJsonObject().toString();
                    current.execute(() -> {
                        var caster = current.getPlayerList().getPlayer(uuid);
                        if (caster != null) toomanyagents.stations.SummoningRod.cast(caster, hand, spawn);
                    });
                }
                case "pickRodProvider" -> {
                    int slot = data.get("slot").getAsInt();
                    String provider = JsonState.text(data, "provider");
                    current.execute(() -> {
                        var owner = current.getPlayerList().getPlayer(uuid);
                        if (owner != null && slot >= 0 && slot < owner.getInventory().getContainerSize())
                            toomanyagents.stations.SummoningRod.pickProvider(owner.getInventory().getItem(slot), provider);
                    });
                }
                default -> LOG.debug("Ignored world event {} from {}", op, from.getName().getString());
            }
        } catch (RuntimeException failure) {
            LOG.warn("Ignored a malformed {} event from {}", op, from.getName().getString(), failure);
        }
    }

    private void onServer(MinecraftServer current, UUID player, JsonObject data, java.util.function.Consumer<World> work) {
        var bodies = bodies(data);
        current.execute(() -> {
            try {
                requireOwned(current, player, bodies);
                work.accept(game.as(player));
            } catch (RuntimeException failure) {
                LOG.warn("Ignored a world event from {}: {}", player, failure.getMessage());
            }
        });
    }

    @Override
    public CompletableFuture<JsonElement> request(ServerPlayer from, String op, JsonObject args) {
        var uuid = from.getUUID();
        var current = server.get();
        if (current == null || session.get() == null) return failed("This world is closing.");
        if (isHost(from)) return failed("The host reaches its world directly.");
        var guest = guests.get(uuid);
        if (guest == null) return failed("Not joined to this world yet.");
        if (op.equals("hello")) return CompletableFuture.completedFuture(hello(uuid));
        if (guest.inFlight.incrementAndGet() > MAX_IN_FLIGHT) {
            guest.inFlight.decrementAndGet();
            return failed("Too many requests at once.");
        }
        CompletableFuture<JsonElement> result;
        try { result = answer(from, guest, current, op, args); }
        catch (RuntimeException failure) { result = CompletableFuture.failedFuture(failure); }
        return result.whenComplete((done, failure) -> guest.inFlight.decrementAndGet());
    }

    private CompletableFuture<JsonElement> answer(ServerPlayer from, Guest guest, MinecraftServer current, String op, JsonObject args) {
        var uuid = from.getUUID();
        var world = game.as(uuid);
        // Found or made here, in arrival order, so a later scope.close always finds it.
        String scopeId = string(args, "scope");
        if (scopeId != null && guest.scopes.size() >= MAX_SCOPES && !guest.scopes.containsKey(scopeId)) return failed("Too many turns at once.");
        var scope = scopeId == null ? null : guest.scopes.computeIfAbsent(scopeId, id -> world.newToolScope(string(args, "session")));
        var bodies = bodies(args);
        String agentId = op.equals("discardSpawn") ? null : string(args, "agentId");
        boolean making = op.startsWith("spawn") || op.equals("removeAgent");
        var owned = bodies.isEmpty() && agentId == null ? CompletableFuture.<Void>completedFuture(null) : current.submit(() -> {
            requireOwned(current, uuid, bodies);
            if (agentId != null) game.requireAgent(current, uuid, agentId, making);
        });
        return owned.thenCompose(ready -> call(from, guest, world, scope, op, args));
    }

    private CompletableFuture<JsonElement> call(ServerPlayer from, Guest guest, World world, World.Scope scope, String op, JsonObject a) {
        String session = string(a, "session");
        // The guest sends the time left; its clock isn't ours.
        long left = a.has("expiresAt") ? a.get("expiresAt").getAsLong() : Long.MAX_VALUE;
        long expiresAt = left == Long.MAX_VALUE ? Long.MAX_VALUE : GameAccess.activeNanos() + left;
        return switch (op) {
            case "callInTurn" -> callInTurn(from, guest, world, scope, a, expiresAt);
            case "call" -> world.call(body(a.get("body")), session, operation(a), JsonState.obj(a, "args")).thenApply(result -> result);
            case "screen" -> failed("Screens are not available to guests yet.");
            case "worldMetadata" -> world.worldMetadata(session, expiresAt).thenApply(result -> result);
            case "releaseStation" -> done(world.releaseStation(string(a, "agentId"), session));
            case "releaseArchivedStation" -> done(world.releaseArchivedStation(string(a, "agentId"), session));
            case "undo" -> world.undo(string(a, "agentId"), session).thenApply(result -> result);
            case "projectRemoved" -> done(world.projectRemoved(string(a, "projectId"), session));
            case "blockUi" -> world.blockUi(JsonState.obj(a, "request"), session).thenApply(result -> result);
            case "configureStation" -> world.configureStation(string(a, "idOrName"), JsonState.obj(a, "fields"), session, expiresAt).thenApply(result -> result);
            case "worldCommand" -> world.worldCommand(JsonState.obj(a, "request"), session).thenApply(result -> result);
            case "openInventory" -> done(world.openInventory(body(a.get("body")), session, string(a, "agentId"), string(a, "name")));
            case "inventory" -> world.inventory(body(a.get("body")), session).thenApply(result -> result);
            // With the body as it now is, which the guest's next push would only bring later.
            case "updateSettings" -> world.updateSettings(body(a.get("body")), session, JsonState.obj(a, "settings")).thenApply(updated -> {
                var result = new JsonObject();
                result.add("body", json(updated));
                result.add("cached", game.cached(updated));
                return result;
            });
            case "bodies" -> world.bodies().thenApply(result -> result);
            case "spawn" -> spawned(remember -> world.spawn(string(a, "name"), string(a, "entityType"), string(a, "agentId"),
                blockPos(a.get("target")), session, expiresAt, remember));
            case "spawnNear" -> spawned(remember -> world.spawnNear(string(a, "name"), string(a, "entityType"), string(a, "agentId"),
                body(a.get("parent")), blockPos(a.get("target")), session, scope, expiresAt, remember));
            case "spawnAtStation" -> spawned(remember -> world.spawnAtStation(string(a, "name"), string(a, "entityType"), string(a, "fallbackType"),
                string(a, "agentId"), string(a, "projectId"), string(a, "stationId"), session, scope, expiresAt, remember));
            case "recoverBody" -> done(world.recoverBody(body(a.get("body")), string(a, "agentId"), JsonState.obj(a, "settings"), session));
            case "respawnBody" -> world.respawnBody(body(a.get("body")), string(a, "agentId"), JsonState.obj(a, "settings"), session).thenApply(WorldServer::json);
            case "saveBody" -> world.saveBody(body(a.get("body")), session)
                .thenApply(saved -> saved == null ? JsonNull.INSTANCE : new JsonPrimitive(sign(from.getUUID(), body(a.get("body")), saved)));
            case "suspendBody" -> done(world.suspendBody(body(a.get("body")), saved(from.getUUID(), a), session));
            case "restoreSavedBody" -> done(world.restoreSavedBody(body(a.get("body")), saved(from.getUUID(), a), session));
            case "removeAgent" -> done(world.removeAgent(body(a.get("body")), session, string(a, "agentId"), JsonState.flag(a, "knownRemoved")));
            case "announceCommunication" -> done(world.announceCommunication(body(a.get("sender")), body(a.get("recipient")), session, string(a, "summary")));
            case "discardSpawn" -> {
                String agentId = string(a, "agentId");
                var player = from.getUUID();
                yield from.server.submit(() -> { game.discardSpawn(from.server, player, agentId); return (JsonElement) JsonNull.INSTANCE; });
            }
            case "tell" -> world.tell(string(a, "body"), string(a, "text"), session).thenApply(JsonPrimitive::new);
            default -> failed("Unknown world request: " + op);
        };
    }

    /** A script stream's frames go to the guest as they come, all before the reply. */
    private CompletableFuture<JsonElement> callInTurn(ServerPlayer from, Guest guest, World world, World.Scope scope, JsonObject a, long expiresAt) {
        var body = body(a.get("body"));
        var operation = operation(a);
        var args = JsonState.obj(a, "args");
        if (!JsonState.flag(a, "stream")) return world.callInTurn(scope, body, operation, args, expiresAt).thenApply(result -> result);
        String request = string(a, "request");
        var stream = new ScriptStream();
        guest.streams.put(request, stream);
        var drained = new CompletableFuture<Void>();
        var forwarder = new Thread(() -> {
            try {
                stream.forward(snapshot -> {
                    // A link that can't keep up leaves frames in the stream, which merges them.
                    var channel = from.connection.getConnection().channel();
                    while (!channel.isWritable() && stream.open()) {
                        try { Thread.sleep(20); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); return; }
                    }
                    var data = new JsonObject();
                    data.addProperty("request", request);
                    data.add("snapshot", snapshot);
                    // Encoded and handed over before the next frame is taken, so a backlog stays in the stream.
                    Link.send(from, "stream", data).join();
                });
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException failure) {
                LOG.warn("Script stream to {} ended", from.getName().getString(), failure);
            } finally {
                guest.streams.remove(request, stream);
                drained.complete(null);
            }
        }, "too_many_agents-guest-stream");
        forwarder.setDaemon(true);
        forwarder.start();
        CompletableFuture<JsonObject> call;
        try { call = world.callInTurn(scope, body, operation, args, expiresAt, stream); }
        catch (RuntimeException failure) { call = CompletableFuture.failedFuture(failure); }
        var reply = new CompletableFuture<JsonElement>();
        call.whenComplete((result, failure) -> {
            if (failure == null) stream.finish();
            else stream.fail(failure);
            drained.whenComplete((ignored, none) -> {
                if (failure == null) reply.complete(result);
                else reply.completeExceptionally(failure);
            });
        });
        return reply;
    }

    /** A stored body leaves for its owner's computer signed, and only comes back as this world saved it, for that player and body. */
    private String sign(UUID player, Body body, String saved) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            var signature = mac.doFinal((player + "\n" + body.entityUuid() + "\n" + saved).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(signature) + ":" + saved;
        } catch (java.security.GeneralSecurityException failure) { throw new IllegalStateException(failure); }
    }

    private String saved(UUID player, JsonObject args) {
        String signed = string(args, "saved");
        int at = signed == null ? -1 : signed.indexOf(':');
        var body = body(args.get("body"));
        if (at < 0 || body == null || !java.security.MessageDigest.isEqual(sign(player, body, signed.substring(at + 1)).getBytes(java.nio.charset.StandardCharsets.UTF_8),
            signed.getBytes(java.nio.charset.StandardCharsets.UTF_8))) throw new IllegalStateException("invalid_saved_body");
        return signed.substring(at + 1);
    }

    private static CompletableFuture<JsonElement> spawned(Function<BiConsumer<Body, SpawnPoint>, CompletableFuture<Body>> spawn) {
        var point = new AtomicReference<SpawnPoint>();
        return spawn.apply((body, at) -> point.set(at)).thenApply(body -> {
            var result = new JsonObject();
            result.add("body", json(body));
            result.add("spawnPoint", json(point.get()));
            return result;
        });
    }

    /** Server thread. A loaded body must be the sender's. One that isn't loaded carries no owner to read, so no other owner's agent may have it. */
    private void requireOwned(MinecraftServer current, UUID player, List<Body> bodies) {
        for (var body : bodies) {
            var id = UUID.fromString(body.entityUuid());
            boolean loaded = false;
            for (var level : current.getAllLevels()) {
                var entity = level.getEntity(id);
                if (entity == null) continue;
                loaded = true;
                if (!player.equals(game.ownerId(entity))) throw new IllegalStateException("That agent belongs to another player.");
            }
            if (!loaded && game.othersBody(player, body)) throw new IllegalStateException("That agent belongs to another player.");
        }
    }

    /** Server thread: every owner's public tags by body, with their owner. None while no guest is here: the host's are no one else's. */
    private JsonObject tags(MinecraftServer current) {
        var tags = new JsonObject();
        var host = current.getSingleplayerProfile();
        if (guests.isEmpty() || host == null) return tags;
        addTags(current, tags, host.getId(), host.getName(), hostTags.get());
        guests.forEach((uuid, guest) -> {
            var player = current.getPlayerList().getPlayer(uuid);
            if (player != null) addTags(current, tags, uuid, player.getGameProfile().getName(), guest.tags);
        });
        return tags;
    }

    /** Server thread: the tags as one player gets them, without the speech of agents whose owner doesn't let them hear it. */
    private JsonObject heard(JsonObject tags, UUID player) {
        var result = new JsonObject();
        for (var entry : tags.entrySet()) {
            var tag = entry.getValue().getAsJsonObject();
            if (game.listens(UUID.fromString(JsonState.text(tag, "owner")), player).equals("none")) {
                tag = tag.deepCopy();
                tag.addProperty("speechKind", "");
                tag.addProperty("speechText", "");
                tag.addProperty("speechMore", false);
            }
            result.add(entry.getKey(), tag);
        }
        return result;
    }

    /** Skips a body that is loaded and someone else's. */
    private void addTags(MinecraftServer current, JsonObject tags, UUID owner, String ownerName, JsonObject rows) {
        next: for (var entry : rows.entrySet()) {
            UUID id;
            try { id = UUID.fromString(entry.getKey()); } catch (IllegalArgumentException invalid) { continue; }
            if (!(entry.getValue() instanceof JsonObject row)) continue;
            for (var level : current.getAllLevels()) {
                var entity = level.getEntity(id);
                if (entity != null && !owner.equals(game.ownerId(entity))) continue next;
            }
            var tag = row.deepCopy();
            tag.addProperty("owner", owner.toString());
            tag.addProperty("ownerName", ownerName);
            tags.add(entry.getKey(), tag);
        }
    }

    private static List<Body> bodies(JsonObject args) {
        var bodies = new ArrayList<Body>();
        for (var key : BODY_KEYS) if (body(args.get(key)) instanceof Body body) bodies.add(body);
        return bodies;
    }

    private static CompletableFuture<JsonElement> done(CompletableFuture<Void> work) { return work.thenApply(ignored -> JsonNull.INSTANCE); }

    private static CompletableFuture<JsonElement> failed(String message) { return CompletableFuture.failedFuture(new IllegalStateException(message)); }

    private static Operation operation(JsonObject args) { return Operation.valueOf(JsonState.text(args, "operation")); }

    /** A string field, or null when missing or null. */
    static String string(JsonObject object, String key) {
        var value = object.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    // The wire shapes, shared with RemoteWorld.

    static JsonElement json(Body body) {
        if (body == null) return JsonNull.INSTANCE;
        return JsonState.object("entityUuid", body.entityUuid(), "world", body.world(), "dimension", body.dimension());
    }

    static Body body(JsonElement value) {
        if (!(value instanceof JsonObject row)) return null;
        var body = new Body(string(row, "entityUuid"), string(row, "world"), string(row, "dimension"));
        // The server thread parses these; a malformed one must stop here.
        if (body.world() == null || body.dimension() == null) throw new IllegalArgumentException("invalid_body");
        UUID.fromString(body.entityUuid());
        return body;
    }

    static JsonElement json(SpawnPoint point) {
        if (point == null) return JsonNull.INSTANCE;
        return JsonState.object("dimension", point.dimension(), "x", point.x(), "y", point.y(), "z", point.z(), "yaw", point.yaw());
    }

    static SpawnPoint spawnPoint(JsonElement value) {
        if (!(value instanceof JsonObject row)) return null;
        return new SpawnPoint(string(row, "dimension"), row.get("x").getAsDouble(), row.get("y").getAsDouble(), row.get("z").getAsDouble(), row.get("yaw").getAsFloat());
    }

    static JsonElement json(BlockPos pos) {
        if (pos == null) return JsonNull.INSTANCE;
        var xyz = new JsonArray();
        xyz.add(pos.getX());
        xyz.add(pos.getY());
        xyz.add(pos.getZ());
        return xyz;
    }

    static BlockPos blockPos(JsonElement value) {
        if (!(value instanceof JsonArray xyz)) return null;
        return new BlockPos(xyz.get(0).getAsInt(), xyz.get(1).getAsInt(), xyz.get(2).getAsInt());
    }

    static JsonElement json(Respawn respawn) {
        if (respawn == null) return JsonNull.INSTANCE;
        var row = new JsonObject();
        row.add("body", json(respawn.body()));
        row.addProperty("notice", respawn.notice());
        return row;
    }

    static Respawn respawn(JsonElement value) {
        if (!(value instanceof JsonObject row)) return null;
        return new Respawn(body(row.get("body")), string(row, "notice"));
    }

    static JsonElement json(BodyRecords records) {
        if (records == null) return JsonNull.INSTANCE;
        var row = new JsonObject();
        var retained = new JsonArray();
        records.retained().forEach(retained::add);
        var known = new JsonArray();
        records.known().forEach(known::add);
        row.add("retained", retained);
        row.add("known", known);
        return row;
    }

    static BodyRecords bodyRecords(JsonElement value) {
        if (!(value instanceof JsonObject row)) return null;
        var retained = new HashSet<String>();
        for (var id : JsonState.array(row, "retained")) retained.add(id.getAsString());
        var known = new HashSet<String>();
        for (var id : JsonState.array(row, "known")) known.add(id.getAsString());
        return new BodyRecords(Set.copyOf(retained), Set.copyOf(known));
    }

    static JsonObject json(AgentState state) {
        var row = new JsonObject();
        row.addProperty("projectId", state.projectId());
        row.addProperty("activity", state.activity());
        row.addProperty("minecraftAccess", state.minecraftAccess());
        row.addProperty("finishedAt", state.finishedAt());
        row.add("body", json(state.body()));
        row.addProperty("threadId", state.threadId());
        row.addProperty("active", state.active());
        row.addProperty("mode", state.mode().id);
        row.addProperty("behavior", state.behavior());
        row.addProperty("follows", state.follows());
        row.add("behaviors", state.behaviors() == null ? new JsonObject() : state.behaviors());
        return row;
    }

    static AgentState agentState(JsonObject row) {
        return new AgentState(JsonState.text(row, "projectId"), JsonState.text(row, "activity"), JsonState.flag(row, "minecraftAccess"),
            row.get("finishedAt").getAsLong(), body(row.get("body")), JsonState.text(row, "threadId"), JsonState.flag(row, "active"),
            BodySettings.mode(JsonState.text(row, "mode")), JsonState.text(row, "behavior"), JsonState.text(row, "follows"), JsonState.obj(row, "behaviors"));
    }
}
