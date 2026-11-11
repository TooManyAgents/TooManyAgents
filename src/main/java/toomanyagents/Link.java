package toomanyagents;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** JSON requests and events between a guest's client and the world it joined, hosted by a player or a dedicated server, split into parts. */
public final class Link {
    private static final Logger LOG = LogUtils.getLogger();
    private static final int TO_SERVER_PART = 24_000;
    private static final int TO_CLIENT_PART = 500_000;
    // What a guest sends is small: requests, its agents' states, a stored body. What the host sends can be a script's world.
    private static final int MAX_TO_SERVER = 4 << 20, MAX_TO_CLIENT = 32 << 20;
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
    private static final class Partial {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int next;
    }

    private static final AtomicLong ids = new AtomicLong();
    private static final Map<UUID, Map<Long, Partial>> serverPartials = new ConcurrentHashMap<>();
    private static final Map<Long, Partial> clientPartials = new ConcurrentHashMap<>();
    private static final Map<Long, CompletableFuture<JsonElement>> pending = new ConcurrentHashMap<>();
    // Encodes what the host sends and runs what a guest receives, in order, off the server and network threads.
    private static final java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "too_many_agents-link");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile Server server;
    private static volatile BiConsumer<String, JsonObject> listener;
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
            logged.remove(event.getEntity().getUUID());
        });
    }

    /** The client half: leaving a world fails what still waits on it. */
    static void registerClient() {
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            clientPartials.clear();
            for (Long id : pending.keySet()) {
                CompletableFuture<JsonElement> future = pending.remove(id);
                if (future != null) future.completeExceptionally(new Failure("disconnected", "disconnected"));
            }
        });
    }

    // Server side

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
        return CompletableFuture.runAsync(() -> {
            try { split(bytes(message), TO_CLIENT_PART, part -> PacketDistributor.sendToPlayer(to, part)); }
            catch (RuntimeException e) { if (mayLog(to.getUUID())) LOG.warn("Link couldn't send to {}", to.getName().getString(), e); }
        }, worker);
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

    // Client side

    static boolean connected() {
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(Part.TYPE);
    }

    /** Fails with kind "not_sent" when nothing reached the host, so nothing ran there. */
    public static CompletableFuture<JsonElement> request(String op, JsonObject args, long timeoutMillis) {
        if (!connected()) return CompletableFuture.failedFuture(new Failure("not_sent", "not connected"));
        long id = ids.incrementAndGet();
        CompletableFuture<JsonElement> future = new CompletableFuture<>();
        pending.put(id, future);
        future.whenComplete((value, failure) -> pending.remove(id, future));
        // Timed out on this link's worker, like every other answer, never on the JDK's shared timer thread. By id, so the
        // waiting task doesn't keep an answered request's reply, which can be large, until the timeout.
        CompletableFuture.delayedExecutor(timeoutMillis, TimeUnit.MILLISECONDS, worker).execute(() -> {
            CompletableFuture<JsonElement> waiting = pending.remove(id);
            if (waiting != null) waiting.completeExceptionally(new java.util.concurrent.TimeoutException());
        });
        JsonObject message = new JsonObject();
        message.addProperty("k", "req");
        message.addProperty("id", id);
        message.addProperty("op", op);
        message.add("args", args);
        // The connection can close between the check above and here. The host drops a message missing its last part.
        try { toServer(message); }
        catch (Failure refused) { future.completeExceptionally(refused); }
        catch (RuntimeException e) { future.completeExceptionally(new Failure("not_sent", "the connection closed")); }
        return future;
    }

    public static void publish(String op, JsonObject data) {
        if (!connected()) return;
        JsonObject message = new JsonObject();
        message.addProperty("k", "evt");
        message.addProperty("op", op);
        message.add("data", data);
        // The connection can close between the check above and here.
        try { toServer(message); }
        catch (Failure refused) { LOG.warn("Link didn't publish {}: {}", op, refused.getMessage()); }
        catch (RuntimeException e) { LOG.debug("Link couldn't publish {}", op, e); }
    }

    static void listen(BiConsumer<String, JsonObject> events) {
        listener = events;
    }

    /** Throws a "not_sent" Failure for a message larger than the host takes, which it would drop unanswered. */
    private static void toServer(JsonObject message) {
        byte[] bytes = bytes(message);
        if (bytes.length > MAX_TO_SERVER) throw new Failure("not_sent", "the message is %.1f MiB, more than the %d MiB the host takes"
            .formatted(bytes.length / (double) (1 << 20), MAX_TO_SERVER >> 20));
        split(bytes, TO_SERVER_PART, PacketDistributor::sendToServer);
    }

    private static void onClient(JsonObject message) {
        String kind = string(message, "k");
        if ("evt".equals(kind)) {
            BiConsumer<String, JsonObject> events = listener;
            if (events != null) events.accept(string(message, "op"), object(message, "data"));
        } else if ("res".equals(kind)) {
            CompletableFuture<JsonElement> future = pending.remove(message.get("id").getAsLong());
            if (future == null) return;
            if (message.get("ok") instanceof com.google.gson.JsonPrimitive ok && ok.getAsBoolean()) {
                future.complete(message.get("result"));
            } else {
                future.completeExceptionally(new Failure(string(message, "kind"), string(message, "code"), string(message, "message")));
            }
        }
    }

    // Parts

    private static byte[] bytes(JsonObject message) {
        return message.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void split(byte[] bytes, int size, Consumer<Part> out) {
        long id = ids.incrementAndGet();
        int index = 0;
        for (int start = 0; ; start += size, index++) {
            int end = Math.min(bytes.length, start + size);
            out.accept(new Part(id, index, end == bytes.length, Arrays.copyOfRange(bytes, start, end)));
            if (end == bytes.length) return;
        }
    }

    private static void receive(Part part, IPayloadContext context) {
        try {
            if (context.flow() == PacketFlow.SERVERBOUND) {
                if (!(context.player() instanceof ServerPlayer player)) return;
                Map<Long, Partial> partials = serverPartials.computeIfAbsent(player.getUUID(), uuid -> new ConcurrentHashMap<>());
                JsonObject message = assemble(partials, part, MAX_TO_SERVER, player.getUUID());
                if (message != null) onServer(player, message);
            } else {
                JsonObject message = assemble(clientPartials, part, MAX_TO_CLIENT, "host");
                // A script's frames go straight to its stream, which merges them when its reader is behind; queued here they would pile up.
                if (message != null && "stream".equals(string(message, "op"))) onClient(message);
                else if (message != null) worker.execute(() -> {
                    try { onClient(message); }
                    catch (RuntimeException e) { if (mayLog("host")) LOG.warn("Link dropped a message", e); }
                });
            }
        } catch (RuntimeException e) {
            Object from = context.player() instanceof ServerPlayer player ? player.getUUID() : "host";
            if (mayLog(from)) LOG.warn("Link dropped a message", e);
        }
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

    /** Adds a part, returning the whole message once its last part arrives. */
    private static JsonObject assemble(Map<Long, Partial> partials, Part part, int max, Object peer) {
        Partial partial = partials.get(part.message());
        if (partial == null) {
            if (part.index() != 0) return null; // rest of a message already dropped
            if (partials.size() >= MAX_PARTIALS) {
                if (mayLog(peer)) LOG.warn("Link dropped message {}: too many partial messages", part.message());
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
        if (!part.last()) return null;
        partials.remove(part.message());
        return parse(partial.bytes.toString(StandardCharsets.UTF_8));
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    private static JsonObject object(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }
}
