package toomanyagents;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import toomanyagents.GameAccess.AgentState;
import toomanyagents.GameAccess.Body;
import toomanyagents.GameAccess.BodyRecords;
import toomanyagents.GameAccess.Operation;
import toomanyagents.GameAccess.SpawnPoint;
import toomanyagents.screens.ScreenServer;
import toomanyagents.screens.ScreenTools;
import toomanyagents.stations.Station;
import toomanyagents.stations.Stations;
import toomanyagents.stations.SummoningOrb;
import toomanyagents.stations.SummoningBow;

/**
 * The world as guests reach it: each guest's RemoteWorld calls arrive here and run as that player. On a dedicated server
 * every player is a guest; a world hosted from a client also has its host player, whose agents reach it directly.
 */
final class WorldServer {
    private static final Logger LOG = LogUtils.getLogger();
    private static final List<String> BODY_KEYS = List.of("body", "parent");
    private final GameAccess game;
    private final Supplier<MinecraftServer> server;
    private final Supplier<String> session;
    private final Map<UUID, Guest> guests = new ConcurrentHashMap<>();
    // The host player's own agents, when a client hosts the world: what others may see of them, and where every player's go.
    private volatile Supplier<JsonObject> hostTags;
    private volatile Consumer<JsonObject> hostClient;
    // Server thread only: what the host's own client was last given, and what that was made from.
    private String sentTags, hostMadeTags;
    // Server thread only: every owner's tags merged, as last pushed, and how many times they changed.
    private String mergedTags;
    private long mergedVersion;
    // This world's key: proves to each guest that this is the host it joined before.
    // Read on the server thread before any guest can ask, and again whenever another world opens.
    private volatile byte[] key = new byte[0];
    private volatile MinecraftServer keyServer;
    // What a guest publishes (its records, agent states and tags) is bounded only by Link's message cap, as the host's own
    // are by nothing: none of it can be cut short without losing an agent's body or work.
    private static final int MAX_IN_FLIGHT = 256, MAX_SCOPES = 256, MAX_SCREEN_CALLS = 64;
    // Requests a guest may send: a burst, then this many a second. Work that takes the server thread long costs more.
    private static final double BURST = 600, RATE = 200;
    // Archiving costs little enough that a guest's every body can be archived at once, each with its station's release,
    // within the burst; so can they all be restored or removed.
    private static final int HEAVY = 50, CAMERA = 20, ARCHIVE = 4;
    // Script operations that search, scan or build much on the server thread.
    private static final Set<String> HEAVY_SCRIPT = Set.of("findPath", "begin", "recipes", "schematic", "diff", "schematicFile");
    // Requests that make a body, finding it a place. Discarding a spawn that never arrived is light: it only looks among
    // the bodies, and is retried until it's done.
    private static final Set<String> HEAVY_REQUESTS = Set.of("spawn", "spawnNear", "spawnAtStation", "recoverBody", "respawnBody");
    private static final Set<String> ARCHIVE_REQUESTS = Set.of("archiveBody", "unarchiveBody", "removeAgent");
    // The public fields of an agent's tag, with the longest text each may have; 0 for true or false.
    private static final Map<String, Integer> TAG_FIELDS = Map.of("name", 80, "provider", 64, "color", 32, "speechKind", 32,
        "speechText", 2048, "scripted", 0);

    /** A joined player: what their own agent service last published, and what they opened here. */
    private static final class Guest {
        /** The world as this guest reaches it: each call acts as them. */
        final World world;
        volatile BodyRecords records;
        volatile Map<String, AgentState> states = Map.of();
        final Map<String, World.Scope> scopes = new ConcurrentHashMap<>();
        final Map<String, ScriptStream> streams = new ConcurrentHashMap<>();
        /** Screen calls under way on its client, by handle: each ends its part in the screen's lease, once. */
        final Map<String, Runnable> screenCalls = new ConcurrentHashMap<>();
        final AtomicInteger inFlight = new AtomicInteger();
        // Server thread only: what the last pushes held. The world reports every body every tick.
        String sentWorld, sentBodies, sentTags, sentScreens;
        // Server thread only: what their last world and tags were made from; neither is made again until that changes.
        Hello madeWorld;
        String madeTags;
        // Their proof of this world (see hello), with the key it was made with. Any thread.
        volatile Secret secret;
        final Map<String, Body> observed = new HashMap<>();
        // What other players may see of this guest's agents, as it last sent them.
        volatile JsonObject tags = new JsonObject();
        volatile GameAccess.Owner owner;
        // Set once the guest leaves. Under this guest's lock, nothing of theirs opens after.
        boolean gone;
        private double tokens = BURST;
        private long refilled = System.nanoTime();

        Guest(World world) { this.world = world; }

        /** Whether the guest may send another request now, which costs this many of its tokens. */
        synchronized boolean take(int cost) {
            long now = System.nanoTime();
            tokens = Math.min(BURST, tokens + (now - refilled) / 1e9 * RATE);
            refilled = now;
            if (tokens < cost) return false;
            tokens -= cost;
            return true;
        }
    }

    WorldServer(GameAccess game, Supplier<MinecraftServer> server, Supplier<String> session) {
        this.game = game;
        this.server = server;
        this.session = session;
        Contained.listen(PlayerEvent.PlayerLoggedInEvent.class, this::loggedIn);
        Contained.listen(PlayerEvent.PlayerLoggedOutEvent.class, this::loggedOut);
        // A cast summons through its caster's own client: the host's in process, a guest's over the link.
        // A guest's cast carries only its nonce here: its choices stay on its client, which takes back only its own casts.
        SummoningOrb.landed = (caster, spawn, pos, station) -> {
            if (isHost(caster)) SummoningOrb.summon.accept(spawn, pos, station);
            else Link.send(caster, "bow.landed", JsonState.object("nonce", spawn, "pos", Link.json(pos), "station", Link.json(station)));
        };
    }

    /** The server stopped: its key goes with it. */
    void stopped() {
        key = new byte[0];
        keyServer = null;
    }

    /** The hosting client's: tags, what other players may see of its agents; client, takes every player's, as each guest gets them. */
    void host(Supplier<JsonObject> tags, Consumer<JsonObject> client) {
        hostTags = tags;
        hostClient = client;
    }

    private void loggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        var current = server.get();
        if (!(event.getEntity() instanceof ServerPlayer player) || current == null || session.get() == null
            || player.level().getServer() != current || isHost(player)) return;
        var uuid = player.getUUID();
        var guest = new Guest(game.as(uuid));
        guest.owner = new GameAccess.Owner(() -> guest.records, () -> guest.states,
            (agentId, body) -> { if (!body.equals(guest.observed.put(agentId, body))) send(uuid, "body.observed", JsonState.object("agentId", agentId, "body", Link.json(body))); },
            (body, died) -> send(uuid, "body.lost", JsonState.object("body", Link.json(body), "died", died)),
            // Who said what: the guest checks it takes their messages, and writes who said it itself.
            (agentId, from, text, wake) -> send(uuid, "told", from == null ? JsonState.object("agentId", agentId, "text", text, "wake", wake)
                : JsonState.object("agentId", agentId, "from", from.player().toString(), "name", from.name(), "agent", from.agent(), "reply", from.reply(), "text", text)));
        guests.put(uuid, guest);
        game.guest(uuid, guest.owner);
        // The guest also asks, in case its channel isn't open yet.
        Link.send(player, "hello", hello(uuid, guest, game.isPaused()));
    }

    private void loggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        var uuid = event.getEntity().getUUID();
        var guest = guests.remove(uuid);
        if (guest == null) return;
        game.guestLeft(uuid);
        List<World.Scope> scopes;
        List<ScriptStream> streams;
        synchronized (guest) {
            guest.gone = true;
            scopes = List.copyOf(guest.scopes.values());
            streams = List.copyOf(guest.streams.values());
            guest.scopes.clear();
        }
        scopes.forEach(scope -> scope.close("owner_disconnected"));
        streams.forEach(stream -> stream.fail(new IllegalStateException("owner_disconnected")));
        for (var handle : List.copyOf(guest.screenCalls.keySet())) endScreenCall(guest, handle);
    }

    /** A guest's screen call ended, or it will never say so. Its part in the lease ends once. */
    private static void endScreenCall(Guest guest, String handle) {
        var end = handle == null ? null : guest.screenCalls.remove(handle);
        if (end != null) end.run();
    }

    private static boolean isHost(ServerPlayer player) { return Stations.isHost(player.level().getServer(), player.getUUID()); }

    /** What a guest's world message is made of, besides who they are. The world info is replaced whenever it changes. */
    private record Hello(Object world, boolean paused, String session, int unowned, MinecraftServer keyServer) {}
    private record Secret(byte[] key, String hex) {}

    private JsonObject hello(UUID player, Guest guest, boolean paused) {
        var data = new JsonObject();
        data.addProperty("worldSession", session.get());
        data.add("world", guest.world.worldInfo());
        data.addProperty("paused", paused);
        // Only this world's key makes it, and it differs for each player, so no other host can claim to be this one.
        if (keyServer == server.get() && key.length != 0) {
            var secret = guest.secret;
            if (secret == null || secret.key() != key) guest.secret = secret = new Secret(key, HexFormat.of().formatHex(mac("joined\n" + player)));
            data.addProperty("hostSecret", secret.hex());
        }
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
        if (current != server.get() || session.get() == null) return;
        if (keyServer != current) {
            key = AgentLocations.get(current).key();
            keyServer = current;
        }
        if (current.getTickCount() % 5 != 0) return;
        // What guests publish is checked where it arrives, but nothing of theirs may stop the host's tick.
        try { push(current); }
        catch (RuntimeException failure) { LOG.warn("Could not publish the world to its players", failure); }
    }

    private void push(MinecraftServer current) {
        var tags = tags(current);
        // Each player's tags are made from these and from how each owner here listens to them: made again only when either changes.
        String merged = tags.toString();
        if (!merged.equals(mergedTags)) {
            mergedTags = merged;
            mergedVersion++;
        }
        var owners = new LinkedHashSet<UUID>();
        for (var entry : tags.entrySet()) owners.add(UUID.fromString(JsonState.text(entry.getValue().getAsJsonObject(), "owner")));
        var host = Stations.host(current);
        var client = hostClient;
        if (host != null && client != null) {
            var levels = levels(owners, host);
            String made = session.get() + " " + mergedVersion + " " + levels;
            if (!made.equals(hostMadeTags)) {
                hostMadeTags = made;
                var forHost = heard(others(tags, host), levels);
                if (!(session.get() + "\n" + forHost).equals(sentTags)) {
                    sentTags = session.get() + "\n" + forHost;
                    client.accept(forHost);
                }
            }
        }
        boolean paused = game.isPaused();
        guests.forEach((uuid, guest) -> {
            var player = current.getPlayerList().getPlayer(uuid);
            if (player == null) return;
            var levels = levels(owners, uuid);
            String made = mergedVersion + " " + levels;
            if (!made.equals(guest.madeTags)) {
                guest.madeTags = made;
                var forGuest = heard(others(tags, uuid), levels);
                String tagsText = forGuest.toString();
                if (!tagsText.equals(guest.sentTags)) {
                    guest.sentTags = tagsText;
                    Link.send(player, "tags", forGuest);
                }
            }
            var hello = new Hello(game.publishedInfo(), paused, session.get(), guest.owner.unowned, keyServer);
            if (!hello.equals(guest.madeWorld)) {
                guest.madeWorld = hello;
                var world = hello(uuid, guest, paused);
                String text = world.toString();
                if (!text.equals(guest.sentWorld)) {
                    guest.sentWorld = text;
                    Link.send(player, "world", world);
                }
            }
            String text;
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
            var screens = ScreenServer.rows(current, uuid);
            text = screens.toString();
            if (!text.equals(guest.sentScreens)) {
                guest.sentScreens = text;
                Link.send(player, "screens", screens);
            }
        });
    }

    // The guest's inbound link queue from here on, unless noted (Link).

    void event(ServerPlayer from, String op, JsonObject data) {
        var uuid = from.getUUID();
        var guest = guests.get(uuid);
        var current = server.get();
        // Not rate limited: most events are sent once, and dropping one (a stop, a turn's or stream's close, a publish) loses it for good.
        // What a closed connection still had queued is dropped, never applied to the guest's next login.
        if (guest == null || from.hasDisconnected() || current == null) return;
        try {
            switch (op) {
                case "owner" -> {
                    // Checked whole before any of it is used.
                    var records = Link.bodyRecords(data.get("records"));
                    var states = new HashMap<String, AgentState>();
                    for (var entry : JsonState.obj(data, "states").entrySet()) states.put(Link.agentId(entry.getKey()), Link.agentState(entry.getValue().getAsJsonObject()));
                    guest.records = records;
                    guest.states = Map.copyOf(states);
                    guest.owner.others = Listen.of(JsonState.text(data, "others"));
                }
                case "tags" -> {
                    // Only the known fields of rows keyed by body, each bounded: every player's client reads these.
                    var rows = new JsonObject();
                    for (var entry : data.entrySet()) {
                        if (!(entry.getValue() instanceof JsonObject row)) continue;
                        UUID.fromString(entry.getKey());
                        var flat = new JsonObject();
                        for (var field : row.entrySet()) {
                            Integer limit = TAG_FIELDS.get(field.getKey());
                            if (limit == null || !(field.getValue() instanceof JsonPrimitive value)) continue;
                            if (limit == 0 && value.isBoolean()) flat.add(field.getKey(), value);
                            else if (limit > 0 && value.isString())
                                flat.addProperty(field.getKey(), Station.printable(value.getAsString(), limit, field.getKey().equals("speechText")));
                        }
                        rows.add(entry.getKey(), flat);
                    }
                    guest.tags = rows;
                }
                case "projects" -> guest.world.stationProjects(JsonState.text(data, "instanceId"), JsonState.array(data, "rows"));
                case "stream.close" -> {
                    var stream = guest.streams.get(JsonState.text(data, "request"));
                    if (stream != null) stream.fail(new IllegalStateException("script_state_connection_closed"));
                }
                case "scope.close" -> {
                    var scope = guest.scopes.remove(JsonState.text(data, "scope"));
                    if (scope != null) scope.close(JsonState.string(data, "reason"));
                }
                case "requestActionStop" -> onServer(current, uuid, guest.world, data, world ->
                    world.requestActionStop(Link.body(data.get("body")), JsonState.string(data, "session"), JsonState.string(data, "scriptId")));
                case "forgetDimension" -> onServer(current, uuid, guest.world, data, world -> world.forgetDimension(Link.body(data.get("body"))));
                case "releaseScreenLeases" -> {
                    // Only the guest's own threads, each by name: none named means all of them, never everyone's.
                    String thread = JsonState.text(data, "thread");
                    // A guest can publish any thread id, so it must also be no one else's.
                    var others = game.othersThreads(uuid);
                    for (var state : guest.states.values()) {
                        String own = state.threadId();
                        if (!own.isBlank() && (thread.isBlank() || thread.equals(own)) && !others.contains(own))
                            guest.world.releaseScreenLeases(own, JsonState.string(data, "session"));
                    }
                }
                case "screen.end" -> endScreenCall(guest, JsonState.text(data, "handle"));
                case "screen.release" -> {
                    String screen = JsonState.text(data, "screen");
                    serverEvent(current, uuid, () -> ScreenServer.release(current, uuid, screen));
                }
                case "screen.mine" -> {
                    var screen = UUID.fromString(JsonState.text(data, "screen"));
                    serverEvent(current, uuid, () -> ScreenServer.mine(current, uuid, screen));
                }
                case "screen.place" -> {
                    var dimension = ResourceKey.create(Registries.DIMENSION,
                        Identifier.parse(JsonState.text(data, "dimension")));
                    var pos = Link.blockPos(data.get("pos"));
                    var facing = Direction.byName(JsonState.text(data, "facing"));
                    var up = Direction.byName(JsonState.text(data, "up"));
                    int width = data.get("width").getAsInt(), height = data.get("height").getAsInt(), slot = data.get("slot").getAsInt();
                    if (pos == null || facing == null || up == null) throw new IllegalArgumentException("invalid_screen_place");
                    serverEvent(current, uuid, () -> ScreenServer.place(current, uuid, dimension, pos, facing, up, width, height, slot));
                }
                case "castBow" -> {
                    var hand = InteractionHand.valueOf(JsonState.text(data, "hand"));
                    // The cast's choices stay on the guest's client; only its nonce comes back to it where the orb lands.
                    String nonce = UUID.fromString(JsonState.text(data, "nonce")).toString();
                    int ticks = data.get("ticks").getAsInt();
                    current.execute(() -> {
                        var caster = current.getPlayerList().getPlayer(uuid);
                        if (caster != null) SummoningBow.cast(caster, hand, nonce, ticks);
                    });
                }
                case "pickBowProvider" -> {
                    int slot = data.get("slot").getAsInt();
                    String provider = JsonState.text(data, "provider");
                    current.execute(() -> {
                        var owner = current.getPlayerList().getPlayer(uuid);
                        if (owner != null && slot >= 0 && slot < owner.getInventory().getContainerSize())
                            SummoningBow.pickProvider(owner.getInventory().getItem(slot), provider);
                    });
                }
                default -> LOG.debug("Ignored world event {} from {}", op, from.getName().getString());
            }
        } catch (RuntimeException failure) {
            if (Link.mayLog(uuid)) LOG.warn("Ignored a malformed {} event from {}: {}", op, from.getName().getString(), failure.toString());
        }
    }

    /** Runs a guest's event on the server thread, where nothing of it may throw into the tick. */
    private static void serverEvent(MinecraftServer current, UUID player, Runnable work) {
        current.execute(() -> {
            try { work.run(); }
            catch (RuntimeException failure) { if (Link.mayLog(player)) LOG.warn("Ignored a world event from {}: {}", player, failure.getMessage()); }
        });
    }

    private void onServer(MinecraftServer current, UUID player, World world, JsonObject data, Consumer<World> work) {
        var bodies = bodies(data);
        current.execute(() -> {
            try {
                requireOwned(current, player, bodies);
                work.accept(world);
            } catch (RuntimeException failure) {
                if (Link.mayLog(player)) LOG.warn("Ignored a world event from {}: {}", player, failure.getMessage());
            }
        });
    }

    CompletableFuture<JsonElement> request(ServerPlayer from, String op, JsonObject args) {
        var uuid = from.getUUID();
        var current = server.get();
        if (current == null || session.get() == null) return failed("This world is closing.");
        if (isHost(from)) return failed("The host reaches its world directly.");
        var guest = guests.get(uuid);
        if (guest == null || from.hasDisconnected()) return failed("You haven't joined this world yet.");
        if (!guest.take(cost(op, args))) return failed("Too many requests. Try again in a moment.");
        if (op.equals("hello")) return CompletableFuture.completedFuture(hello(uuid, guest, game.isPaused()));
        if (guest.inFlight.incrementAndGet() > MAX_IN_FLIGHT) {
            guest.inFlight.decrementAndGet();
            return failed("Too many requests. Try again in a moment.");
        }
        CompletableFuture<JsonElement> result;
        try { result = answer(from, guest, current, op, args); }
        catch (RuntimeException failure) { result = CompletableFuture.failedFuture(failure); }
        return result.whenComplete((done, failure) -> guest.inFlight.decrementAndGet());
    }

    private CompletableFuture<JsonElement> answer(ServerPlayer from, Guest guest, MinecraftServer current, String op, JsonObject args) {
        var uuid = from.getUUID();
        var world = guest.world;
        // Found or made here, in arrival order, so a later scope.close or stream.close always finds it; never once the guest has left.
        String scopeId = JsonState.string(args, "scope");
        World.Scope scope = null;
        String request = JsonState.string(args, "request");
        var stream = op.equals("callInTurn") && JsonState.flag(args, "stream") ? new ScriptStream() : null;
        if (scopeId != null || stream != null) synchronized (guest) {
            if (guest.gone) return failed("owner_disconnected");
            if (scopeId != null) {
                if (guest.scopes.size() >= MAX_SCOPES && !guest.scopes.containsKey(scopeId)) return failed("Too many turns at once.");
                scope = guest.scopes.computeIfAbsent(scopeId, id -> world.newToolScope(JsonState.string(args, "session")));
            }
            if (stream != null) guest.streams.put(request, stream);
        }
        var bodies = bodies(args);
        // A station is freed only for its own placer, which the host checks itself, so this works before the guest's records arrive.
        String agentId = Set.of("discardSpawn", "releaseStation", "releaseArchivedStation").contains(op) ? null : JsonState.string(args, "agentId");
        boolean unrecorded = op.startsWith("spawn") || op.equals("removeAgent");
        var owned = bodies.isEmpty() && agentId == null ? CompletableFuture.<Void>completedFuture(null) : current.submit(() -> {
            requireOwned(current, uuid, bodies);
            if (agentId != null) game.requireAgent(current, uuid, agentId, unrecorded);
        });
        var turn = scope;
        var result = owned.thenCompose(ready -> call(from, guest, world, turn, stream, op, args));
        return stream == null ? result : result.whenComplete((done, failure) -> guest.streams.remove(request, stream));
    }

    private CompletableFuture<JsonElement> call(ServerPlayer from, Guest guest, World world, World.Scope scope, ScriptStream stream, String op, JsonObject a) {
        String session = JsonState.string(a, "session");
        // The guest sends the time left; its clock isn't ours.
        long left = a.has("expiresAt") ? a.get("expiresAt").getAsLong() : Long.MAX_VALUE;
        long expiresAt = left == Long.MAX_VALUE ? Long.MAX_VALUE : GameAccess.activeNanos() + left;
        return switch (op) {
            case "callInTurn" -> callInTurn(from, world, scope, stream, a, expiresAt);
            // Through the world's queue as a turn of its own, in the guest's share of it.
            case "call" -> {
                var turn = world.newToolScope(session);
                yield world.callInTurn(turn, Link.body(a.get("body")), operation(a), JsonState.obj(a, "args"), expiresAt)
                    .whenComplete((result, failure) -> turn.close("tool_finished")).thenApply(result -> result);
            }
            case "screen.begin" -> screenBegin(from, guest, a, expiresAt);
            case "screen.rename" -> {
                var current = from.level().getServer();
                var player = from.getUUID();
                String screen = JsonState.string(a, "screen"), name = JsonState.string(a, "name");
                if (screen == null || name == null) yield failed("Name the screen and its new name.");
                yield current.submit(() -> (JsonElement) ScreenServer.rename(current, player, screen, name));
            }
            case "worldMetadata" -> world.worldMetadata(session, expiresAt).thenApply(result -> result);
            case "releaseStation" -> done(world.releaseStation(JsonState.string(a, "agentId"), session));
            case "releaseArchivedStation" -> done(world.releaseArchivedStation(JsonState.string(a, "agentId"), session));
            case "undo" -> world.undo(JsonState.string(a, "agentId"), session).thenApply(result -> result);
            case "projectRemoved" -> done(world.projectRemoved(JsonState.string(a, "projectId"), session));
            case "blockUi" -> world.blockUi(JsonState.obj(a, "request"), session).thenApply(result -> result);
            case "configureStation" -> world.configureStation(JsonState.string(a, "idOrName"), JsonState.obj(a, "fields"), session, expiresAt).thenApply(result -> result);
            case "worldCommand" -> world.worldCommand(JsonState.obj(a, "request"), session).thenApply(result -> result);
            case "openInventory" -> done(world.openInventory(Link.body(a.get("body")), session, JsonState.string(a, "agentId"), JsonState.string(a, "name")));
            case "inventory" -> world.inventory(Link.body(a.get("body")), session).thenApply(result -> result);
            // With the body as it now is, which the guest's next push would only bring later.
            case "updateSettings" -> world.updateSettings(Link.body(a.get("body")), session, JsonState.obj(a, "settings")).thenApply(updated -> {
                var result = new JsonObject();
                result.add("body", Link.json(updated));
                result.add("cached", game.cached(updated));
                return result;
            });
            case "mobs" -> world.mobs().thenApply(result -> result);
            case "look" -> world.look(JsonState.string(a, "entityType"), JsonState.string(a, "newAgentId"), Link.blockPos(a.get("at"))).thenApply(JsonPrimitive::new);
            case "spawn" -> spawned(remember -> world.spawn(JsonState.string(a, "name"), JsonState.string(a, "entityType"), JsonState.string(a, "agentId"),
                Link.blockPos(a.get("target")), session, expiresAt, remember));
            case "spawnNear" -> spawned(remember -> world.spawnNear(JsonState.string(a, "name"), JsonState.string(a, "entityType"), JsonState.string(a, "agentId"),
                Link.body(a.get("parent")), Link.blockPos(a.get("target")), session, scope, expiresAt, remember));
            case "spawnAtStation" -> spawned(remember -> world.spawnAtStation(JsonState.string(a, "name"), JsonState.string(a, "entityType"), JsonState.string(a, "fallbackType"),
                JsonState.string(a, "agentId"), JsonState.string(a, "projectId"), JsonState.string(a, "stationId"), session, scope, expiresAt, remember));
            case "recoverBody" -> world.recoverBody(Link.body(a.get("body")), JsonState.string(a, "agentId"), JsonState.obj(a, "settings"), session).thenApply(Link::json);
            case "respawnBody" -> world.respawnBody(Link.body(a.get("body")), JsonState.string(a, "agentId"), JsonState.obj(a, "settings"), session).thenApply(Link::json);
            case "archiveBody" -> done(world.archiveBody(Link.body(a.get("body")), session));
            case "unarchiveBody" -> world.unarchiveBody(Link.body(a.get("body")), JsonState.string(a, "agentId"), JsonState.obj(a, "settings"), session).thenApply(Link::json);
            case "removeAgent" -> done(world.removeAgent(Link.body(a.get("body")), session, JsonState.string(a, "agentId"), JsonState.flag(a, "knownRemoved")));
            case "discardSpawn" -> {
                String agentId = JsonState.string(a, "agentId");
                var player = from.getUUID();
                yield from.level().getServer().submit(() -> { game.discardSpawn(from.level().getServer(), player, agentId); return (JsonElement) JsonNull.INSTANCE; });
            }
            case "tell" -> world.tell(JsonState.string(a, "body"), JsonState.string(a, "text"), session).thenApply(JsonPrimitive::new);
            case "say" -> done(world.say(JsonState.string(a, "body"), JsonState.string(a, "text"), a.get("askedAgo").getAsLong(), session));
            default -> failed("Unknown world request: " + op);
        };
    }

    /**
     * Resolves and leases a guest's screen call among its own screens; its client carries it out and says when it ends.
     * The agent was checked as the guest's own already; its thread must be that agent's, as the guest published it.
     */
    private CompletableFuture<JsonElement> screenBegin(ServerPlayer from, Guest guest, JsonObject a, long expiresAt) {
        var current = from.level().getServer();
        var uuid = from.getUUID();
        String agentId = JsonState.string(a, "agentId"), threadId = JsonState.string(a, "threadId"), tool = JsonState.string(a, "tool"), session = JsonState.string(a, "session");
        var state = agentId == null ? null : guest.states.get(agentId);
        if (state == null || threadId == null || threadId.isBlank() || !threadId.equals(state.threadId()))
            return failed("conversation_unavailable");
        if (tool == null) return failed("Name the screen tool.");
        if (guest.screenCalls.size() >= MAX_SCREEN_CALLS) return failed("Too many screen calls at once.");
        UUID body = JsonState.string(a, "body") == null ? null : UUID.fromString(JsonState.string(a, "body"));
        // Who sits at the guest's stations, for naming them in its agent's errors, from what the guest published.
        var threads = new HashMap<String, String>();
        guest.states.forEach((id, agent) -> { if (!agent.threadId().isBlank()) threads.put(id, agent.threadId()); });
        var args = JsonState.obj(a, "args");
        return current.submit(() -> {
            if (!Objects.equals(session, this.session.get())) throw new IllegalStateException("world_session_changed");
            if (GameAccess.expired(expiresAt)) throw new IllegalStateException("expired_before_execution");
            // A guest can publish any thread id, so it must also be no one else's.
            if (game.othersThread(uuid, threadId)) throw new IllegalStateException("conversation_unavailable");
            if (body != null) requireOwned(current, uuid, List.of(new Body(body.toString(), "", "")));
            // Its agent's body's name labels the screen for everyone while it holds the lease: the name over that body, not one the guest makes up.
            String name = "an agent";
            if (body != null) for (var level : current.getAllLevels()) if (level.getEntity(body) instanceof Mob mob) name = mob.getName().getString();
            var caller = new ScreenTools.Caller(agentId, threadId, Station.printable(name, 64, false), Station.printable(JsonState.string(a, "projectId"), 128, false),
                body, Map.copyOf(threads));
            var begun = ScreenServer.begin(current, uuid, caller, tool, args);
            var reply = begun.reply();
            if (begun.end() == null) return (JsonElement) reply;
            String handle = UUID.randomUUID().toString();
            guest.screenCalls.put(handle, begun.end());
            // A guest that never says the call ended can't keep the screen past the longest call.
            CompletableFuture.delayedExecutor(ScreenTools.CALL_SECONDS + 10, TimeUnit.SECONDS)
                .execute(() -> endScreenCall(guest, handle));
            reply.addProperty("handle", handle);
            return reply;
        });
    }

    /** What a request costs a guest's rate limit: heavy work on the server thread costs more. */
    private static int cost(String op, JsonObject args) {
        if (HEAVY_REQUESTS.contains(op)) return HEAVY;
        if (ARCHIVE_REQUESTS.contains(op)) return ARCHIVE;
        if (!op.equals("callInTurn") && !op.equals("call")) return 1;
        String operation = JsonState.text(JsonState.obj(args, "args"), "operation");
        if (HEAVY_SCRIPT.contains(operation)) return HEAVY;
        return operation.equals("camera") ? CAMERA : 1;
    }

    /** A script stream's frames go to the guest as they come, all before the reply. */
    private CompletableFuture<JsonElement> callInTurn(ServerPlayer from, World world, World.Scope scope, ScriptStream stream, JsonObject a, long expiresAt) {
        var body = Link.body(a.get("body"));
        var operation = operation(a);
        var args = JsonState.obj(a, "args");
        if (stream == null) return world.callInTurn(scope, body, operation, args, expiresAt).thenApply(result -> result);
        String request = JsonState.string(a, "request");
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
                if (Link.mayLog(from.getUUID())) LOG.warn("Script stream to {} ended", from.getName().getString(), failure);
            } finally {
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

    /** This world's signature of text. Before the world's key loads it throws, so nothing is signed with another world's or none. */
    private byte[] mac(String text) {
        if (keyServer != server.get() || key.length == 0) throw new IllegalStateException("This world's key hasn't loaded yet.");
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) { throw new IllegalStateException(failure); }
    }

    private static CompletableFuture<JsonElement> spawned(Function<BiConsumer<Body, SpawnPoint>, CompletableFuture<Body>> spawn) {
        var point = new AtomicReference<SpawnPoint>();
        return spawn.apply((body, at) -> point.set(at)).thenApply(body -> {
            var result = new JsonObject();
            result.add("body", Link.json(body));
            result.add("spawnPoint", Link.json(point.get()));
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
                if (!player.equals(game.ownerId(entity))) throw new IllegalStateException("not_your_agent");
            }
            if (!loaded && game.othersBody(player, body)) throw new IllegalStateException("not_your_agent");
        }
    }

    /**
     * Server thread: every owner's public tags by body, with their owner. None while no guest is here: the host's are no
     * one else's.
     */
    private JsonObject tags(MinecraftServer current) {
        var tags = new JsonObject();
        if (guests.isEmpty()) return tags;
        var host = Stations.host(current);
        var hosted = hostTags;
        if (host != null && hosted != null) addTags(current, tags, host, Stations.hostName(current), hosted.get());
        guests.forEach((uuid, guest) -> {
            var player = current.getPlayerList().getPlayer(uuid);
            if (player != null) addTags(current, tags, uuid, player.getScoreboardName(), guest.tags);
        });
        return tags;
    }

    /** The tags of agents that aren't player's own: what that player's client shows as other players' agents. */
    private static JsonObject others(JsonObject tags, UUID player) {
        var result = new JsonObject();
        tags.entrySet().forEach(entry -> {
            if (!player.toString().equals(JsonState.text(entry.getValue().getAsJsonObject(), "owner"))) result.add(entry.getKey(), entry.getValue());
        });
        return result;
    }

    /** Server thread: how each owner listens to a player: with the merged tags, all that player's tags are made from. */
    private Map<UUID, Listen> levels(Collection<UUID> owners, UUID player) {
        var levels = new LinkedHashMap<UUID, Listen>();
        for (var owner : owners) levels.put(owner, game.listens(owner, player));
        return levels;
    }

    /**
     * The tags as one player gets them, given how each owner listens to them. Each says whether its owner takes this
     * player's messages and hears them; an agent whose owner doesn't hear them says nothing to them.
     */
    private static JsonObject heard(JsonObject tags, Map<UUID, Listen> levels) {
        var result = new JsonObject();
        for (var entry : tags.entrySet()) {
            var tag = entry.getValue().getAsJsonObject().deepCopy();
            var level = levels.get(UUID.fromString(JsonState.text(tag, "owner")));
            if (level == Listen.NONE) {
                tag.addProperty("speechKind", "");
                tag.addProperty("speechText", "");
            }
            tag.addProperty("takesMessages", level == Listen.DIRECT);
            tag.addProperty("hearsYou", level != Listen.NONE);
            result.add(entry.getKey(), tag);
        }
        return result;
    }

    /** Only for bodies this world made for that owner, and that aren't now someone else's. */
    private void addTags(MinecraftServer current, JsonObject tags, UUID owner, String ownerName, JsonObject rows) {
        var locations = AgentLocations.get(current);
        next: for (var entry : rows.entrySet()) {
            UUID id;
            try { id = UUID.fromString(entry.getKey()); } catch (IllegalArgumentException invalid) { continue; }
            if (!(entry.getValue() instanceof JsonObject row)) continue;
            var location = locations.entries.get(id);
            if (location == null || !location.ownedBy(owner)) continue;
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
        for (var key : BODY_KEYS) if (Link.body(args.get(key)) instanceof Body body) bodies.add(body);
        return bodies;
    }

    private static CompletableFuture<JsonElement> done(CompletableFuture<Void> work) { return work.thenApply(ignored -> JsonNull.INSTANCE); }

    private static CompletableFuture<JsonElement> failed(String message) { return CompletableFuture.failedFuture(new IllegalStateException(message)); }

    private static Operation operation(JsonObject args) { return Operation.valueOf(JsonState.text(args, "operation")); }
}
