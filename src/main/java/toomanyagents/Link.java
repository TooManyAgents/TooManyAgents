package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.HandlerThread;
import org.slf4j.Logger;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import toomanyagents.GameAccess.AgentState;
import toomanyagents.GameAccess.Body;
import toomanyagents.GameAccess.BodyRecords;
import toomanyagents.GameAccess.Respawn;
import toomanyagents.GameAccess.SpawnPoint;
import toomanyagents.stations.Station;

/**
 * JSON requests and events between a guest's client and the world it joined, hosted by a player or a dedicated server,
 * split into parts. This is the channel, the host's end and the shapes both ends send; the guest's end is GuestLink, on its client.
 */
public final class Link {
    private static final Logger LOG = LogUtils.getLogger();
    static final int TO_SERVER_PART = 24_000;
    private static final int TO_CLIENT_PART = 500_000;
    // What a guest sends is small: requests, its agents' states, a stored body. What the host sends can be a script's world.
    static final int MAX_TO_SERVER = 4 << 20, MAX_TO_CLIENT = 32 << 20;
    private static final int MAX_PARTIALS = 16;
    // Gson reads any depth, but copying or printing a value recurses: one deeply nested message would overflow the stack.
    private static final int MAX_DEPTH = 64;

    record Part(long message, int index, boolean last, byte[] data) implements CustomPacketPayload {
        static final Type<Part> TYPE = new Type<>(Identifier.fromNamespaceAndPath("too_many_agents", "link"));
        static final StreamCodec<RegistryFriendlyByteBuf, Part> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_LONG, Part::message,
                ByteBufCodecs.VAR_INT, Part::index,
                ByteBufCodecs.BOOL, Part::last,
                ByteBufCodecs.byteArray(TO_CLIENT_PART), Part::data,
                Part::new);

        @Override
        public Type<Part> type() {
            return TYPE;
        }
    }

    static final class Failure extends IllegalStateException {
        final String kind;
        /** ScriptRequestRejection's code when kind is "script_rejected", otherwise null. */
        final String code;

        Failure(String kind, String message) {
            this(kind, null, message);
        }

        Failure(String kind, String code, String message) {
            super(message);
            this.kind = kind;
            this.code = code;
        }
    }

    /** A message being reassembled from its parts. */
    static final class Partial {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int next;

        String text() { return bytes.toString(StandardCharsets.UTF_8); }
    }

    /**
     * A guest's two queues on the host, each run in order on a thread of its own while it has work: what it sent, parsed
     * and handled off the network threads, and what goes to it, encoded off the server thread. One guest's large
     * message, either way, delays only its own.
     */
    private record Queues(Executor in, Executor out) {}

    private static final AtomicLong ids = new AtomicLong();
    private static final Map<UUID, Map<Long, Partial>> serverPartials = new ConcurrentHashMap<>();
    private static final Map<UUID, Queues> queues = new ConcurrentHashMap<>();
    /** Takes each part the host sends, on a guest's client (GuestLink). */
    static volatile Consumer<Part> fromHost = part -> {};
    // Problems logged per peer this minute: when it started, and how many.
    private static final Map<Object, long[]> logged = new ConcurrentHashMap<>();

    private Link() {
    }

    /** NeoForge refuses a connection whose sides run different versions of the mod, and connects one side without it, no agents. */
    static void register(IEventBus modBus, String version) {
        modBus.addListener((RegisterPayloadHandlersEvent event) -> event.registrar(version)
                .optional()
                .executesOn(HandlerThread.NETWORK)
                //? if >=26.3 {
                .playBidirectional(Part.TYPE, Part.CODEC, Link::receive, Link::receive));
                //?} else
                //.playBidirectional(Part.TYPE, Part.CODEC, Link::receive));
        Contained.listen(PlayerEvent.PlayerLoggedOutEvent.class, event -> {
            serverPartials.remove(event.getEntity().getUUID());
            queues.remove(event.getEntity().getUUID());
            logged.remove(event.getEntity().getUUID());
        });
    }

    /** Completes once the message has been handed to the connection. */
    static CompletableFuture<Void> send(ServerPlayer to, String op, JsonObject data) {
        if (!to.connection.hasChannel(Part.TYPE)) return CompletableFuture.completedFuture(null);
        JsonObject message = new JsonObject();
        message.addProperty("k", "evt");
        message.addProperty("op", op);
        message.add("data", data);
        return toClient(to, message);
    }

    private static CompletableFuture<Void> toClient(ServerPlayer to, JsonObject message) {
        if (to.hasDisconnected()) return CompletableFuture.completedFuture(null);
        return CompletableFuture.runAsync(() -> {
            try { split(bytes(message), TO_CLIENT_PART, part -> PacketDistributor.sendToPlayer(to, part)); }
            catch (RuntimeException e) { if (mayLog(to.getUUID())) LOG.warn("Link couldn't send to {}", to.getName().getString(), e); }
        }, queues(to.getUUID()).out());
    }

    private static Queues queues(UUID player) {
        return queues.computeIfAbsent(player, id -> new Queues(queue("too_many_agents-link-in"), queue("too_many_agents-link-out")));
    }

    private static Executor queue(String name) {
        return new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private static void onServer(ServerPlayer from, JsonObject message) {
        String kind = JsonState.string(message, "k");
        if ("evt".equals(kind)) {
            TooManyAgents.worldServer.event(from, JsonState.string(message, "op"), JsonState.obj(message, "data"));
            return;
        }
        if (!"req".equals(kind)) return;
        long id = message.get("id").getAsLong();
        CompletableFuture<JsonElement> result;
        try {
            result = TooManyAgents.worldServer.request(from, JsonState.string(message, "op"), JsonState.obj(message, "args"));
        } catch (RuntimeException e) {
            result = CompletableFuture.failedFuture(e);
        }
        result.whenComplete((value, error) -> reply(from, id, value, error));
    }

    private static void reply(ServerPlayer to, long id, JsonElement value, Throwable error) {
        JsonObject message = new JsonObject();
        message.addProperty("k", "res");
        message.addProperty("id", id);
        message.addProperty("ok", error == null);
        if (error == null) {
            message.add("result", value == null ? JsonNull.INSTANCE : value);
        } else {
            while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null) {
                error = error.getCause();
            }
            String name = error.getClass().getSimpleName();
            if (error instanceof Failure failure) {
                message.addProperty("kind", failure.kind);
                if (failure.code != null) message.addProperty("code", failure.code);
            } else if (error instanceof ScriptRequestRejection rejection) {
                message.addProperty("kind", "script_rejected");
                message.addProperty("code", rejection.code);
            } else {
                message.addProperty("kind", error instanceof GameAccess.SpawnRejected ? "spawn_rejected" : "error");
                if (!(error instanceof IllegalStateException || error instanceof IllegalArgumentException)) LOG.debug("Link request {} failed", id, error);
            }
            message.addProperty("message", error.getMessage() == null ? name : error.getMessage());
        }
        toClient(to, message);
    }

    // Parts

    static byte[] bytes(JsonObject message) {
        return message.toString().getBytes(StandardCharsets.UTF_8);
    }

    static void split(byte[] bytes, int size, Consumer<Part> out) {
        long id = ids.incrementAndGet();
        int index = 0;
        for (int start = 0; ; start += size, index++) {
            int end = Math.min(bytes.length, start + size);
            out.accept(new Part(id, index, end == bytes.length, Arrays.copyOfRange(bytes, start, end)));
            if (end == bytes.length) return;
        }
    }

    private static void receive(Part part, IPayloadContext context) {
        if (context.flow() == PacketFlow.CLIENTBOUND) {
            fromHost.accept(part);
            return;
        }
        if (!(context.player() instanceof ServerPlayer player)) return;
        var uuid = player.getUUID();
        Map<Long, Partial> partials = serverPartials.computeIfAbsent(uuid, id -> new ConcurrentHashMap<>());
        Partial whole = assemble(partials, part, MAX_TO_SERVER, uuid);
        // Still counted against MAX_PARTIALS until handled, so a guest can't queue more than that.
        if (whole != null) queues(uuid).in().execute(() -> {
            try { onServer(player, parse(whole.text())); }
            catch (RuntimeException e) { if (mayLog(uuid)) LOG.warn("Link dropped a message", e); }
            finally { partials.remove(part.message()); }
        });
    }

    /** Whether to log another problem caused by this peer: a few a minute, so a hostile one can't flood the log. */
    static boolean mayLog(Object peer) {
        long now = System.nanoTime();
        var window = logged.compute(peer, (key, last) -> last == null || now - last[0] > TimeUnit.MINUTES.toNanos(1)
            ? new long[]{now, 1} : new long[]{last[0], last[1] + 1});
        return window[1] <= 5;
    }

    /** A message whose arrays and objects nest at most MAX_DEPTH deep: Gson builds it in one pass, refused as it goes too deep. */
    static JsonObject parse(String text) {
        var reader = new JsonReader(new StringReader(text)) {
            int depth;

            @Override public void beginArray() throws IOException { nest(); super.beginArray(); }
            @Override public void beginObject() throws IOException { nest(); super.beginObject(); }
            @Override public void endArray() throws IOException { super.endArray(); depth--; }
            @Override public void endObject() throws IOException { super.endObject(); depth--; }

            private void nest() {
                if (++depth > MAX_DEPTH) throw new IllegalArgumentException("message nested deeper than " + MAX_DEPTH);
            }
        };
        var message = JsonParser.parseReader(reader);
        try {
            if (!message.isJsonNull() && reader.peek() != JsonToken.END_DOCUMENT)
                throw new IllegalArgumentException("malformed message: more after it");
        } catch (IOException malformed) {
            throw new IllegalArgumentException("malformed message", malformed);
        }
        return message.getAsJsonObject();
    }

    /** Adds a part, returning the whole message once its last part arrives. The caller takes it out of partials. */
    static Partial assemble(Map<Long, Partial> partials, Part part, int max, Object peer) {
        Partial partial = partials.get(part.message());
        if (partial == null) {
            if (part.index() != 0) return null; // rest of a message already dropped
            if (partials.size() >= MAX_PARTIALS) {
                if (mayLog(peer)) LOG.warn("Link dropped message {}: too many messages waiting", part.message());
                return null;
            }
            partial = new Partial();
            partials.put(part.message(), partial);
        }
        if (part.index() != partial.next) {
            partials.remove(part.message());
            if (mayLog(peer)) LOG.warn("Link dropped message {}: part {} arrived out of order", part.message(), part.index());
            return null;
        }
        if (partial.bytes.size() + part.data().length > max) {
            partials.remove(part.message());
            if (mayLog(peer)) LOG.warn("Link dropped message {}: larger than {} bytes", part.message(), max);
            return null;
        }
        partial.bytes.writeBytes(part.data());
        partial.next++;
        return part.last() ? partial : null;
    }

    // The wire shapes, shared by WorldServer and RemoteWorld.

    static JsonElement json(Body body) {
        if (body == null) return JsonNull.INSTANCE;
        return JsonState.object("entityUuid", body.entityUuid(), "world", body.world(), "dimension", body.dimension());
    }

    static Body body(JsonElement value) {
        if (!(value instanceof JsonObject row)) return null;
        var body = new Body(JsonState.string(row, "entityUuid"), JsonState.string(row, "world"), JsonState.string(row, "dimension"));
        // The server thread parses these; a malformed one must stop here.
        if (body.world() == null || body.dimension() == null || Identifier.tryParse(body.dimension()) == null) throw new IllegalArgumentException("invalid_body");
        UUID.fromString(body.entityUuid());
        return body;
    }

    static JsonElement json(SpawnPoint point) {
        if (point == null) return JsonNull.INSTANCE;
        return JsonState.object("dimension", point.dimension(), "x", point.x(), "y", point.y(), "z", point.z(), "yaw", point.yaw());
    }

    /** Only where a body first stood, so a malformed one is left out rather than failing what carries it. */
    static SpawnPoint spawnPoint(JsonElement value) {
        if (!(value instanceof JsonObject row)) return null;
        try {
            var point = new SpawnPoint(JsonState.string(row, "dimension"), row.get("x").getAsDouble(), row.get("y").getAsDouble(), row.get("z").getAsDouble(), row.get("yaw").getAsFloat());
            return point.finite() ? point : null;
        } catch (RuntimeException malformed) { return null; }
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
        return new Respawn(body(row.get("body")), Station.printable(JsonState.string(row, "notice"), 300, false));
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

    /** A guest's records, as agent ids. Throws when malformed, so they are used whole or not at all. */
    static BodyRecords bodyRecords(JsonElement value) {
        if (!(value instanceof JsonObject row)) return null;
        var retainedRows = JsonState.array(row, "retained");
        var knownRows = JsonState.array(row, "known");
        var retained = new HashSet<String>();
        for (var id : retainedRows) retained.add(agentId(id.getAsString()));
        var known = new HashSet<String>();
        for (var id : knownRows) known.add(agentId(id.getAsString()));
        return new BodyRecords(Set.copyOf(retained), Set.copyOf(known));
    }

    /** Agents are named by UUID. */
    static String agentId(String id) { return UUID.fromString(id).toString(); }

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
        row.addProperty("reflex", state.reflex());
        row.addProperty("swim", state.swim());
        row.add("behaviors", state.behaviors() == null ? new JsonObject() : state.behaviors());
        return row;
    }

    /** A guest's agent state, bounded, with only the behaviors and settings the world knows. Only the host's agents can be modders. */
    static AgentState agentState(JsonObject row) {
        String behavior = JsonState.text(row, "behavior");
        return new AgentState(bounded(row, "projectId", 200), bounded(row, "activity", 64), JsonState.flag(row, "minecraftAccess"),
            row.get("finishedAt").getAsLong(), body(row.get("body")), bounded(row, "threadId", 200), JsonState.flag(row, "active"),
            BodySettings.mode(JsonState.text(row, "mode")), false, BodySettings.WORLD_BEHAVIORS.contains(behavior) ? behavior : "stand",
            BodySettings.REFLEXES.contains(JsonState.text(row, "reflex")) || JsonState.text(row, "reflex").equals(BodySettings.REFLEXES_OFF) ? JsonState.text(row, "reflex") : "flee",
            JsonState.text(row, "swim").equals("off") ? "off" : "on",
            Station.knownBehaviors(row.get("behaviors")));
    }

    private static String bounded(JsonObject row, String key, int length) {
        String text = JsonState.text(row, key);
        if (text.length() > length) throw new IllegalArgumentException(key + " too long");
        return text;
    }
}
