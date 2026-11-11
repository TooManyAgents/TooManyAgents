package toomanyagents;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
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

/**
 * JSON requests and events between a guest's client and the world it joined, hosted by a player or a dedicated server,
 * split into parts. This is the channel and the host's end; the guest's is GuestLink, on its client.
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
        static final Type<Part> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("too_many_agents", "link"));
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

    interface Server {
        CompletableFuture<JsonElement> request(ServerPlayer from, String op, JsonObject args);

        void event(ServerPlayer from, String op, JsonObject data);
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
    private static volatile Server server;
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
                .playBidirectional(Part.TYPE, Part.CODEC, Link::receive));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            serverPartials.remove(event.getEntity().getUUID());
            queues.remove(event.getEntity().getUUID());
            logged.remove(event.getEntity().getUUID());
        });
    }

    static void serve(Server handler) {
        server = handler;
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
        String kind = string(message, "k");
        Server handler = server;
        if ("evt".equals(kind)) {
            if (handler != null) handler.event(from, string(message, "op"), object(message, "data"));
            return;
        }
        if (!"req".equals(kind)) return;
        long id = message.get("id").getAsLong();
        if (handler == null) {
            reply(from, id, null, new Failure("unavailable", "no handler on this server"));
            return;
        }
        CompletableFuture<JsonElement> result;
        try {
            result = handler.request(from, string(message, "op"), object(message, "args"));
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
                message.addProperty("kind", switch (name) {
                    case "StaleSessionException" -> "stale";
                    case "SpawnRejected" -> "spawn_rejected";
                    default -> "error";
                });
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
        var reader = new com.google.gson.stream.JsonReader(new java.io.StringReader(text)) {
            int depth;

            @Override public void beginArray() throws java.io.IOException { nest(); super.beginArray(); }
            @Override public void beginObject() throws java.io.IOException { nest(); super.beginObject(); }
            @Override public void endArray() throws java.io.IOException { super.endArray(); depth--; }
            @Override public void endObject() throws java.io.IOException { super.endObject(); depth--; }

            private void nest() {
                if (++depth > MAX_DEPTH) throw new IllegalArgumentException("message nested deeper than " + MAX_DEPTH);
            }
        };
        var message = JsonParser.parseReader(reader);
        try {
            if (!message.isJsonNull() && reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT)
                throw new IllegalArgumentException("malformed message: more after it");
        } catch (java.io.IOException malformed) {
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

    static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    static JsonObject object(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }
}
