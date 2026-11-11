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

/**
 * The world as guests reach it: each guest's RemoteWorld calls arrive here and run as that player. On a dedicated server
 * every player is a guest; a world hosted from a client also has its host player, whose agents reach it directly.
 */
final class WorldServer implements Link.Server {
    private static final Logger LOG = LogUtils.getLogger();
    private static final List<String> BODY_KEYS = List.of("body", "parent", "sender", "recipient");
    private final GameAccess game;
    private final Supplier<MinecraftServer> server;
    private final Supplier<String> session;
    private final Map<UUID, Guest> guests = new ConcurrentHashMap<>();
    // The host player's own agents, when a client hosts the world: what others may see of them, and where every player's go.
    private volatile Supplier<JsonObject> hostTags;
    private volatile java.util.function.Consumer<JsonObject> hostClient;
    // Server thread only: what the host's own client was last given, and what that was made from.
    private String sentTags, hostMadeTags;
    // Server thread only: every owner's tags merged, as last pushed, and how many times they changed.
    private String mergedTags;
    private long mergedVersion;
    // This world's key: signs the stored bodies guests keep, and proves to each guest that this is the host it joined before.
    // Read on the server thread before any guest can ask, and again whenever another world opens.
    private volatile byte[] key = new byte[0];
    private volatile MinecraftServer keyServer;
    private static final int MAX_IN_FLIGHT = 256, MAX_SCOPES = 256, MAX_TAGS = 512, MAX_SCREEN_CALLS = 64;
    // What one guest may publish: its agents, their records, and the players it lists.
    private static final int MAX_AGENTS = 256, MAX_RECORDS = 4096, MAX_PLAYERS = 256;
    // Requests and events a guest may send: a burst, then this many a second. Work that takes the server thread long costs more.
    private static final double BURST = 600, RATE = 200;
    // Archiving costs little enough that a guest's every body can be archived at once, each a save, a suspend and its
    // station's release, within the burst; so can they all be restored or removed.
    private static final int HEAVY = 50, CAMERA = 20, ARCHIVE = 4;
    // Script operations that search, scan or build much on the server thread.
    private static final Set<String> HEAVY_SCRIPT = Set.of("findPath", "begin", "schematic", "diff", "schematicFile");
    // Requests that make a body, finding it a place. Discarding a spawn that never arrived is light: it only looks among
    // the bodies, and is retried until it's done.
    private static final Set<String> HEAVY_REQUESTS = Set.of("spawn", "spawnNear", "spawnAtStation", "recoverBody", "respawnBody");
    private static final Set<String> ARCHIVE_REQUESTS = Set.of("saveBody", "suspendBody", "restoreSavedBody", "removeAgent");
    // The public fields of an agent's tag, with the longest text each may have; 0 for true or false.
    private static final Map<String, Integer> TAG_FIELDS = Map.of("name", 80, "provider", 64, "color", 32, "speechKind", 32,
        "speechText", 2048, "speechMore", 0, "scripted", 0);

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
        final java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger();
        // Server thread only: what the last pushes held. The world reports every body every tick.
        String sentWorld, sentBodies, sentTags, sentScreens;
        // Server thread only: what their last world and tags were made from; neither is made again until that changes.
        Hello madeWorld;
        String madeTags;
        // Their proof of this world (see hello), with the key it was made with. Any thread.
        volatile Secret secret;
        // Set when their client said, in hello, that it runs another version of the mod. Any thread.
        volatile String otherVersion;
        final Map<String, Body> observed = new HashMap<>();
        // What other players may see of this guest's agents, as it last sent them.
        volatile JsonObject tags = new JsonObject();
        volatile GameAccess.Owner owner;
        // Set once the guest leaves. Under this guest's lock, nothing of theirs opens after.
        boolean gone;
        // Whether what happened while they were away was sent, once their client said what its agents are.
        volatile boolean toldNews;
        private double tokens = BURST;
        private long refilled = System.nanoTime();

        Guest(World world) { this.world = world; }

        /** Whether the guest may send another request or event now, which costs this many of its tokens. */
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
        NeoForge.EVENT_BUS.addListener(this::loggedIn);
        NeoForge.EVENT_BUS.addListener(this::loggedOut);
        // A cast summons through its caster's own client: the host's in process, a guest's over the link.
        // A guest's cast carries only its nonce here: its choices stay on its client, which takes back only its own casts.
        toomanyagents.stations.SummoningOrb.landed = (caster, spawn, pos) -> {
            game.landed(caster, pos);
            if (isHost(caster)) toomanyagents.stations.SummoningOrb.summon.accept(spawn, pos);
            else Link.send(caster, "rod.landed", JsonState.object("nonce", spawn, "pos", json(pos)));
        };
    }

    /** The hosting client's: tags, what other players may see of its agents; client, takes every player's, as each guest gets them. */
    void host(Supplier<JsonObject> tags, java.util.function.Consumer<JsonObject> client) {
        hostTags = tags;
        hostClient = client;
    }

    // Server thread: the last tags of guests who left, whose bodies wait frozen, so others see whose they are and that
    // they're away. A few dozen players at most, newest last.
    private record Departed(String name, JsonObject tags) {}
    private final Map<UUID, Departed> departed = new java.util.LinkedHashMap<>();

    private void loggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        var current = server.get();
        if (!(event.getEntity() instanceof ServerPlayer player) || current == null || session.get() == null
            || player.getServer() != current || isHost(player)) return;
        var uuid = player.getUUID();
        departed.remove(uuid);
        var guest = new Guest(game.as(uuid));
        guest.owner = new GameAccess.Owner(() -> guest.records, () -> guest.states,
            (agentId, body) -> { if (!body.equals(guest.observed.put(agentId, body))) send(uuid, "body.observed", JsonState.object("agentId", agentId, "body", json(body))); },
            (body, died) -> send(uuid, "body.lost", JsonState.object("body", json(body), "died", died)));
        // Who said what: the guest checks it takes their messages, and writes who said it itself.
        guest.owner.told = (agentId, from, name, text) -> send(uuid, "told", JsonState.object("agentId", agentId, "from", from.toString(), "name", name, "text", text));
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
        departed.put(uuid, new Departed(event.getEntity().getGameProfile().getName(), guest.tags));
        while (departed.size() > 64) departed.remove(departed.keySet().iterator().next());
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

    private static boolean isHost(ServerPlayer player) { return toomanyagents.stations.Stations.isHost(player.server, player.getUUID()); }

    /** What a guest's world message is made of, besides who they are. The world info is replaced whenever it changes. */
    private record Hello(Object world, boolean paused, String session, int unowned, MinecraftServer keyServer) {}
    private record Secret(byte[] key, String hex) {}

    private JsonObject hello(UUID player, Guest guest, boolean paused) {
        var data = new JsonObject();
        data.addProperty("worldSession", session.get());
        data.add("world", guest.world.worldInfo());
        data.addProperty("paused", paused);
        data.addProperty("version", Link.version());
        // Only this world's key makes it, and it differs for each player, so no other host can claim to be this one.
        if (keyServer == server.get() && key.length != 0) {
            var secret = guest.secret;
            if (secret == null || secret.key() != key) guest.secret = secret = new Secret(key, java.util.HexFormat.of().formatHex(mac("joined\n" + player)));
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
            departed.clear();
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
        var owners = new java.util.LinkedHashSet<UUID>();
        for (var entry : tags.entrySet()) owners.add(UUID.fromString(JsonState.text(entry.getValue().getAsJsonObject(), "owner")));
        var host = toomanyagents.stations.Stations.host(current);
        var client = hostClient;
        if (host != null && client != null) {
            var levels = levels(owners, host);
            String made = session.get() + " " + mergedVersion + " " + levels;
            if (!made.equals(hostMadeTags)) {
                hostMadeTags = made;
                var forHost = heard(tags, levels);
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
                var forGuest = heard(tags, levels);
                String tagsText = forGuest.toString();
                if (!tagsText.equals(guest.sentTags)) {
                    guest.sentTags = tagsText;
                    Link.send(player, "tags", forGuest);
                }
            }
            var hello = new Hello(game.worldVersion(), paused, session.get(), guest.owner.unowned, keyServer);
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
            var screens = toomanyagents.screens.ScreenServer.rows(current, uuid);
            text = screens.toString();
            if (!text.equals(guest.sentScreens)) {
                guest.sentScreens = text;
                Link.send(player, "screens", screens);
            }
        });
    }

    // Network thread from here on, unless noted.

    @Override
    public void event(ServerPlayer from, String op, JsonObject data) {
        var uuid = from.getUUID();
        var guest = guests.get(uuid);
        var current = server.get();
        if (guest == null || current == null || guest.otherVersion != null) return;
        if (!guest.take(1)) {
            if (Link.mayLog(uuid)) LOG.warn("Ignored world events from {}: too many at once", from.getName().getString());
            return;
        }
        try {
            switch (op) {
                case "owner" -> {
                    // Checked whole before any of it is used, and bounded: the host's tick walks these every tick.
                    var records = bodyRecords(data.get("records"));
                    var rows = JsonState.obj(data, "states");
                    var listed = JsonState.obj(data, "levels");
                    if (rows.size() > MAX_AGENTS || listed.size() > MAX_PLAYERS) throw new IllegalArgumentException("too many agents or players");
                    var states = new HashMap<String, AgentState>();
                    for (var entry : rows.entrySet()) states.put(agentId(entry.getKey()), agentState(entry.getValue().getAsJsonObject()));
                    var levels = GameAccess.Owner.levels(listed);
                    guest.records = records;
                    guest.states = Map.copyOf(states);
                    guest.owner.listens = levels;
                    if (!guest.toldNews) {
                        guest.toldNews = true;
                        serverEvent(current, uuid, () -> tellNews(current, uuid));
                    }
                }
                case "tags" -> {
                    // Only the known fields of rows keyed by body, each bounded: every player's client reads these.
                    var rows = new JsonObject();
                    for (var entry : data.entrySet()) {
                        if (rows.size() >= MAX_TAGS || !(entry.getValue() instanceof JsonObject row)) continue;
                        UUID.fromString(entry.getKey());
                        var flat = new JsonObject();
                        for (var field : row.entrySet()) {
                            Integer limit = TAG_FIELDS.get(field.getKey());
                            if (limit == null || !(field.getValue() instanceof JsonPrimitive value)) continue;
                            if (limit == 0 && value.isBoolean()) flat.add(field.getKey(), value);
                            else if (limit > 0 && value.isString())
                                flat.addProperty(field.getKey(), clip(value.getAsString(), limit, field.getKey().equals("speechText")));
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
                    if (scope != null) scope.close(string(data, "reason"));
                }
                case "requestActionStop" -> onServer(current, uuid, guest.world, data, world ->
                    world.requestActionStop(body(data.get("body")), string(data, "session"), string(data, "scriptId")));
                case "forgetDimension" -> onServer(current, uuid, guest.world, data, world -> world.forgetDimension(body(data.get("body"))));
                case "releaseScreenLeases" -> {
                    // Only the guest's own threads, each by name: none named means all of them, never everyone's.
                    String thread = JsonState.text(data, "thread");
                    // A guest can publish any thread id, so it must also be no one else's.
                    var others = game.othersThreads(uuid);
                    for (var state : guest.states.values()) {
                        String own = state.threadId();
                        if (!own.isBlank() && (thread.isBlank() || thread.equals(own)) && !others.contains(own))
                            guest.world.releaseScreenLeases(own, string(data, "session"));
                    }
                }
                case "screen.end" -> endScreenCall(guest, JsonState.text(data, "handle"));
                case "screen.release" -> {
                    String screen = JsonState.text(data, "screen");
                    serverEvent(current, uuid, () -> toomanyagents.screens.ScreenServer.release(current, uuid, screen));
                }
                case "screen.mine" -> {
                    var screen = UUID.fromString(JsonState.text(data, "screen"));
                    serverEvent(current, uuid, () -> toomanyagents.screens.ScreenServer.mine(current, uuid, screen));
                }
                case "screen.place" -> {
                    var dimension = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                        net.minecraft.resources.ResourceLocation.parse(JsonState.text(data, "dimension")));
                    var pos = blockPos(data.get("pos"));
                    var facing = net.minecraft.core.Direction.byName(JsonState.text(data, "facing"));
                    var up = net.minecraft.core.Direction.byName(JsonState.text(data, "up"));
                    int width = data.get("width").getAsInt(), height = data.get("height").getAsInt(), slot = data.get("slot").getAsInt();
                    if (pos == null || facing == null || up == null) throw new IllegalArgumentException("invalid_screen_place");
                    serverEvent(current, uuid, () -> toomanyagents.screens.ScreenServer.place(current, uuid, dimension, pos, facing, up, width, height, slot));
                }
                case "castRod" -> {
                    var hand = net.minecraft.world.InteractionHand.valueOf(JsonState.text(data, "hand"));
                    // The cast's choices stay on the guest's client; only its nonce comes back to it where the orb lands.
                    String nonce = UUID.fromString(JsonState.text(data, "nonce")).toString();
                    current.execute(() -> {
                        var caster = current.getPlayerList().getPlayer(uuid);
                        if (caster != null) toomanyagents.stations.SummoningRod.cast(caster, hand, nonce);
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

    private void onServer(MinecraftServer current, UUID player, World world, JsonObject data, java.util.function.Consumer<World> work) {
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

    @Override
    public CompletableFuture<JsonElement> request(ServerPlayer from, String op, JsonObject args) {
        var uuid = from.getUUID();
        var current = server.get();
        if (current == null || session.get() == null) return failed("This world is closing.");
        if (isHost(from)) return failed("The host reaches its world directly.");
        var guest = guests.get(uuid);
        if (guest == null) return failed("Not joined to this world yet.");
        if (!guest.take(cost(op, args))) return failed("Too many requests from you at once. Wait a moment and try again.");
        if (op.equals("hello")) {
            // Another version's requests and fields differ: its player is told once, and nothing else of theirs is taken.
            String version = JsonState.text(args, "version");
            if (!version.equals(Link.version()) && guest.otherVersion == null) {
                guest.otherVersion = "This world runs Too Many Agents " + Link.version() + " - you have "
                    + (version.isBlank() ? "an older version" : version) + ". Use the same version to bring your agents.";
                current.execute(() -> from.sendSystemMessage(net.minecraft.network.chat.Component.literal(guest.otherVersion)));
            }
            return CompletableFuture.completedFuture(hello(uuid, guest, game.isPaused()));
        }
        if (guest.otherVersion != null) return failed(guest.otherVersion);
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
        var world = guest.world;
        // Found or made here, in arrival order, so a later scope.close always finds it; never once the guest has left.
        String scopeId = string(args, "scope");
        World.Scope scope = null;
        if (scopeId != null) synchronized (guest) {
            if (guest.gone) return failed("owner_disconnected");
            if (guest.scopes.size() >= MAX_SCOPES && !guest.scopes.containsKey(scopeId)) return failed("Too many turns at once.");
            scope = guest.scopes.computeIfAbsent(scopeId, id -> world.newToolScope(string(args, "session")));
        }
        var bodies = bodies(args);
        // A station is freed only for its own placer, which the host checks itself, so this works before the guest's records arrive.
        String agentId = Set.of("discardSpawn", "releaseStation", "releaseArchivedStation").contains(op) ? null : string(args, "agentId");
        boolean making = op.startsWith("spawn") || op.equals("removeAgent");
        var owned = bodies.isEmpty() && agentId == null ? CompletableFuture.<Void>completedFuture(null) : current.submit(() -> {
            requireOwned(current, uuid, bodies);
            if (agentId != null) game.requireAgent(current, uuid, agentId, making);
        });
        var turn = scope;
        return owned.thenCompose(ready -> call(from, guest, world, turn, op, args));
    }

    private CompletableFuture<JsonElement> call(ServerPlayer from, Guest guest, World world, World.Scope scope, String op, JsonObject a) {
        String session = string(a, "session");
        // The guest sends the time left; its clock isn't ours.
        long left = a.has("expiresAt") ? a.get("expiresAt").getAsLong() : Long.MAX_VALUE;
        long expiresAt = left == Long.MAX_VALUE ? Long.MAX_VALUE : GameAccess.activeNanos() + left;
        return switch (op) {
            case "callInTurn" -> callInTurn(from, guest, world, scope, a, expiresAt);
            // Through the world's queue as a turn of its own, in the guest's share of it.
            case "call" -> {
                var turn = world.newToolScope(session);
                yield world.callInTurn(turn, body(a.get("body")), operation(a), JsonState.obj(a, "args"), expiresAt)
                    .whenComplete((result, failure) -> turn.close("tool_finished")).thenApply(result -> result);
            }
            case "screen.begin" -> screenBegin(from, guest, a, expiresAt);
            case "screen.rename" -> {
                var current = from.server;
                var player = from.getUUID();
                String screen = string(a, "screen"), name = string(a, "name");
                if (screen == null || name == null) yield failed("Name the screen and its new name.");
                yield current.submit(() -> (JsonElement) toomanyagents.screens.ScreenServer.rename(current, player, screen, name));
            }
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
            case "recoverBody" -> world.recoverBody(body(a.get("body")), string(a, "agentId"), JsonState.obj(a, "settings"), session).thenApply(WorldServer::json);
            case "respawnBody" -> world.respawnBody(body(a.get("body")), string(a, "agentId"), JsonState.obj(a, "settings"), session).thenApply(WorldServer::json);
            case "saveBody" -> world.saveBody(body(a.get("body")), session)
                .thenApply(saved -> saved == null ? JsonNull.INSTANCE : new JsonPrimitive(sign(from.getUUID(), body(a.get("body")), saved)));
            case "suspendBody" -> done(world.suspendBody(body(a.get("body")), saved(from.getUUID(), a), session));
            case "restoreSavedBody" -> world.restoreSavedBody(body(a.get("body")), saved(from.getUUID(), a), session).thenApply(WorldServer::json);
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

    /**
     * Resolves and leases a guest's screen call among its own screens; its client carries it out and says when it ends.
     * The agent was checked as the guest's own already; its thread must be that agent's, as the guest published it.
     */
    private CompletableFuture<JsonElement> screenBegin(ServerPlayer from, Guest guest, JsonObject a, long expiresAt) {
        var current = from.server;
        var uuid = from.getUUID();
        String agentId = string(a, "agentId"), threadId = string(a, "threadId"), tool = string(a, "tool"), session = string(a, "session");
        var state = agentId == null ? null : guest.states.get(agentId);
        if (state == null || threadId == null || threadId.isBlank() || !threadId.equals(state.threadId()))
            return failed("conversation_unavailable");
        if (tool == null) return failed("Name the screen tool.");
        if (guest.screenCalls.size() >= MAX_SCREEN_CALLS) return failed("Too many screen calls at once.");
        UUID body = string(a, "body") == null ? null : UUID.fromString(string(a, "body"));
        // Who sits at the guest's stations, for naming them in its agent's errors, from what the guest published.
        var threads = new HashMap<String, String>();
        guest.states.forEach((id, agent) -> { if (!agent.threadId().isBlank()) threads.put(id, agent.threadId()); });
        var args = JsonState.obj(a, "args");
        return current.submit(() -> {
            if (!java.util.Objects.equals(session, this.session.get())) throw new IllegalStateException("world_session_changed");
            if (GameAccess.expired(expiresAt)) throw new IllegalStateException("expired_before_execution");
            // A guest can publish any thread id, so it must also be no one else's.
            if (game.othersThread(uuid, threadId)) throw new IllegalStateException("conversation_unavailable");
            if (body != null) requireOwned(current, uuid, List.of(new Body(body.toString(), "", "")));
            // Its agent's body's name labels the screen for everyone while it holds the lease: the name over that body, not one the guest makes up.
            String name = "an agent";
            if (body != null) for (var level : current.getAllLevels()) if (level.getEntity(body) instanceof net.minecraft.world.entity.Mob mob) name = mob.getName().getString();
            var caller = new toomanyagents.screens.ScreenTools.Caller(agentId, threadId, clip(name, 64), clip(string(a, "projectId"), 128),
                body, Map.copyOf(threads));
            var begun = toomanyagents.screens.ScreenServer.begin(current, uuid, caller, tool, args);
            var reply = begun.reply();
            if (begun.end() == null) return (JsonElement) reply;
            String handle = UUID.randomUUID().toString();
            guest.screenCalls.put(handle, begun.end());
            // A guest that never says the call ended can't keep the screen past the longest call.
            java.util.concurrent.CompletableFuture.delayedExecutor(toomanyagents.screens.ScreenTools.CALL_SECONDS + 10, java.util.concurrent.TimeUnit.SECONDS)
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

    /** Server thread: tells a returning guest, and their agents, what happened to their stations and agents while they were away. */
    private void tellNews(MinecraftServer current, UUID player) {
        var news = toomanyagents.stations.StationIndex.get(current).takeNews(player);
        if (!news.isEmpty()) send(player, "news", JsonState.object("news", news));
    }

    /** Text a guest sent, without control characters or formatting codes, and at most length long. */
    private static String clip(String text, int length) { return clip(text, length, false); }

    /** Multiline text keeps its line breaks. */
    private static String clip(String text, int length, boolean multiline) {
        if (text == null) return "";
        text = text.codePoints().filter(c -> !toomanyagents.stations.Station.unprintable(c) || multiline && c == '\n')
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        return text.length() <= length ? text : text.substring(0, length);
    }

    /** A script stream's frames go to the guest as they come, all before the reply. */
    private CompletableFuture<JsonElement> callInTurn(ServerPlayer from, Guest guest, World world, World.Scope scope, JsonObject a, long expiresAt) {
        var body = body(a.get("body"));
        var operation = operation(a);
        var args = JsonState.obj(a, "args");
        if (!JsonState.flag(a, "stream")) return world.callInTurn(scope, body, operation, args, expiresAt).thenApply(result -> result);
        String request = string(a, "request");
        var stream = new ScriptStream();
        synchronized (guest) {
            if (guest.gone) return failed("owner_disconnected");
            guest.streams.put(request, stream);
        }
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

    /** A stored body leaves for its owner's computer signed, and only comes back as this world saved it, for that player, body and dimension. */
    private String sign(UUID player, Body body, String saved) {
        return java.util.HexFormat.of().formatHex(mac(player + "\n" + body.entityUuid() + "\n" + body.dimension() + "\n" + saved)) + ":" + saved;
    }

    /** This world's signature of text. Before the world's key loads it throws, so nothing is signed with another world's or none. */
    private byte[] mac(String text) {
        if (keyServer != server.get() || key.length == 0) throw new IllegalStateException("This world's key hasn't loaded yet.");
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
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

    /**
     * Server thread: every owner's public tags by body, with their owner, and the last of players who left, marked away.
     * None while no guest is or was here: the host's are no one else's.
     */
    private JsonObject tags(MinecraftServer current) {
        var tags = new JsonObject();
        var host = toomanyagents.stations.Stations.host(current);
        var hosted = hostTags;
        if (!guests.isEmpty() || !departed.isEmpty()) {
            if (host != null && hosted != null) addTags(current, tags, host, toomanyagents.stations.Stations.hostName(current), hosted.get(), false);
            guests.forEach((uuid, guest) -> {
                var player = current.getPlayerList().getPlayer(uuid);
                if (player != null) addTags(current, tags, uuid, player.getGameProfile().getName(), guest.tags, false);
            });
            departed.forEach((uuid, gone) -> addTags(current, tags, uuid, gone.name(), gone.tags(), true));
        }
        // A world no one ever joined holds only its own player's bodies.
        if (WorldState.shared(current)) addWaiting(current, tags);
        return tags;
    }

    /**
     * Bodies of players who aren't here and left no tags behind, as after the world was closed and opened again:
     * they still say whose they are and that their player is away.
     */
    private void addWaiting(MinecraftServer current, JsonObject tags) {
        AgentLocations.get(current).entries.forEach((id, location) -> {
            if (tags.has(id.toString())) return;
            // The world's owner's carry no owner, and are theirs too when someone else hosts.
            UUID owner = location.owner().isBlank() ? WorldState.owner(current) : null;
            if (owner == null) try { owner = UUID.fromString(location.owner()); } catch (IllegalArgumentException invalid) { return; }
            if (current.getPlayerList().getPlayer(owner) != null) return;
            for (var level : current.getAllLevels()) {
                if (!(level.getEntity(id) instanceof net.minecraft.world.entity.Mob mob) || !owner.equals(game.ownerId(mob))) continue;
                var name = current.getProfileCache() == null ? java.util.Optional.<com.mojang.authlib.GameProfile>empty() : current.getProfileCache().get(owner);
                var tag = JsonState.object("name", mob.getName().getString(), "owner", owner.toString(),
                    "ownerName", name.map(com.mojang.authlib.GameProfile::getName).orElse(""));
                tag.addProperty("away", true);
                tags.add(id.toString(), tag);
            }
        });
    }

    /** Server thread: how each owner listens to a player: with the merged tags, all that player's tags are made from. */
    private Map<UUID, String> levels(java.util.Collection<UUID> owners, UUID player) {
        var levels = new java.util.LinkedHashMap<UUID, String>();
        for (var owner : owners) levels.put(owner, game.listens(owner, player));
        return levels;
    }

    /**
     * The tags as one player gets them, given how each owner listens to them. Each says whether its owner takes this
     * player's messages and hears them; an agent whose owner doesn't hear them, or is away, says nothing to them.
     */
    private static JsonObject heard(JsonObject tags, Map<UUID, String> levels) {
        var result = new JsonObject();
        for (var entry : tags.entrySet()) {
            var tag = entry.getValue().getAsJsonObject().deepCopy();
            String level = levels.get(UUID.fromString(JsonState.text(tag, "owner")));
            boolean away = JsonState.flag(tag, "away");
            if (level.equals("none") || away) {
                tag.addProperty("speechKind", "");
                tag.addProperty("speechText", "");
                tag.addProperty("speechMore", false);
            }
            tag.addProperty("takesMessages", !away && level.equals("direct"));
            tag.addProperty("hearsYou", !level.equals("none"));
            result.add(entry.getKey(), tag);
        }
        return result;
    }

    /** Only for bodies this world made for that owner, and that aren't now someone else's. */
    private void addTags(MinecraftServer current, JsonObject tags, UUID owner, String ownerName, JsonObject rows, boolean away) {
        var locations = AgentLocations.get(current);
        next: for (var entry : rows.entrySet()) {
            UUID id;
            try { id = UUID.fromString(entry.getKey()); } catch (IllegalArgumentException invalid) { continue; }
            if (!(entry.getValue() instanceof JsonObject row)) continue;
            var location = locations.entries.get(id);
            if (location == null || !location.ownedBy(current, owner)) continue;
            for (var level : current.getAllLevels()) {
                var entity = level.getEntity(id);
                if (entity != null && !owner.equals(game.ownerId(entity))) continue next;
            }
            var tag = row.deepCopy();
            tag.addProperty("owner", owner.toString());
            tag.addProperty("ownerName", ownerName);
            tag.addProperty("away", away);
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
        // The host words this and the agent reads it: one short line.
        return new Respawn(body(row.get("body")), clip(string(row, "notice"), 300));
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

    /** A guest's records, as agent ids. Throws when malformed or too many, so they are used whole or not at all. */
    static BodyRecords bodyRecords(JsonElement value) {
        if (!(value instanceof JsonObject row)) return null;
        var retainedRows = JsonState.array(row, "retained");
        var knownRows = JsonState.array(row, "known");
        if (retainedRows.size() > MAX_RECORDS || knownRows.size() > MAX_RECORDS) throw new IllegalArgumentException("too many agent records");
        var retained = new HashSet<String>();
        for (var id : retainedRows) retained.add(agentId(id.getAsString()));
        var known = new HashSet<String>();
        for (var id : knownRows) known.add(agentId(id.getAsString()));
        return new BodyRecords(Set.copyOf(retained), Set.copyOf(known));
    }

    /** Agents are named by UUID. */
    private static String agentId(String id) { return UUID.fromString(id).toString(); }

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

    /** A guest's agent state, bounded, with only the behaviors and settings the world knows. */
    static AgentState agentState(JsonObject row) {
        String behavior = JsonState.text(row, "behavior"), follows = JsonState.text(row, "follows");
        return new AgentState(bounded(row, "projectId", 200), bounded(row, "activity", 64), JsonState.flag(row, "minecraftAccess"),
            row.get("finishedAt").getAsLong(), body(row.get("body")), bounded(row, "threadId", 200), JsonState.flag(row, "active"),
            BodySettings.mode(JsonState.text(row, "mode")), BodySettings.WORLD_BEHAVIORS.contains(behavior) ? behavior : "stand",
            follows.matches("[A-Za-z0-9_]{0,16}") ? follows : "", toomanyagents.stations.Station.knownBehaviors(row.get("behaviors")));
    }

    private static String bounded(JsonObject row, String key, int length) {
        String text = JsonState.text(row, key);
        if (text.length() > length) throw new IllegalArgumentException(key + " too long");
        return text;
    }
}
