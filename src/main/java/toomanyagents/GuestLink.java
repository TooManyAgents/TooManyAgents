package toomanyagents;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;
//? if >=26.3 {
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
//?} else
/*import net.neoforged.neoforge.network.PacketDistributor;*/
import org.slf4j.Logger;

/** A guest's end of Link, on its client: its requests and events to the world it joined, and what the host sends it. */
public final class GuestLink {
    private static final Logger LOG = LogUtils.getLogger();
    private static final AtomicLong ids = new AtomicLong();
    private static final Map<Long, Link.Partial> partials = new ConcurrentHashMap<>();
    private static final Map<Long, CompletableFuture<JsonElement>> pending = new ConcurrentHashMap<>();
    // Runs what the host sends, in order, off the network thread, and times out requests.
    private static final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "too_many_agents-guest-link");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile BiConsumer<String, JsonObject> listener;

    private GuestLink() {
    }

    /** Takes what the host sends; leaving a world fails what still waits on it. */
    static void register() {
        Link.fromHost = GuestLink::receive;
        Contained.listen(ClientPlayerNetworkEvent.LoggingOut.class, event -> {
            partials.clear();
            for (Long id : pending.keySet()) {
                CompletableFuture<JsonElement> future = pending.remove(id);
                if (future != null) future.completeExceptionally(new Link.Failure("disconnected", "disconnected"));
            }
        });
    }

    static boolean connected() {
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(Link.Part.TYPE);
    }

    /** Fails with kind "not_sent", or "too_large" for a message bigger than the host takes, when nothing reached the host. */
    public static CompletableFuture<JsonElement> request(String op, JsonObject args, long timeoutMillis) {
        if (!connected()) return CompletableFuture.failedFuture(new Link.Failure("not_sent", "not connected"));
        long id = ids.incrementAndGet();
        CompletableFuture<JsonElement> future = new CompletableFuture<>();
        pending.put(id, future);
        future.whenComplete((value, failure) -> pending.remove(id, future));
        // Timed out on this link's worker, like every other answer, never on the JDK's shared timer thread. By id, so the
        // waiting task doesn't keep an answered request's reply, which can be large, until the timeout.
        CompletableFuture.delayedExecutor(timeoutMillis, TimeUnit.MILLISECONDS, worker).execute(() -> {
            CompletableFuture<JsonElement> waiting = pending.remove(id);
            if (waiting != null) waiting.completeExceptionally(new TimeoutException());
        });
        JsonObject message = new JsonObject();
        message.addProperty("k", "req");
        message.addProperty("id", id);
        message.addProperty("op", op);
        message.add("args", args);
        // The connection can close between the check above and here. The host drops a message missing its last part.
        try { toServer(message); }
        catch (Link.Failure refused) { future.completeExceptionally(refused); }
        catch (RuntimeException e) { future.completeExceptionally(new Link.Failure("not_sent", "the connection closed")); }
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
        catch (Link.Failure refused) { LOG.warn("Link didn't publish {}: {}", op, refused.getMessage()); }
        catch (RuntimeException e) { LOG.debug("Link couldn't publish {}", op, e); }
    }

    static void listen(BiConsumer<String, JsonObject> events) {
        listener = events;
    }

    /** Throws a "too_large" Failure for a message larger than the host takes, which it would drop unanswered. */
    private static void toServer(JsonObject message) {
        byte[] bytes = Link.bytes(message);
        if (bytes.length > Link.MAX_TO_SERVER) throw new Link.Failure("too_large", "the message is %.1f MiB, more than the %d MiB the host takes"
            .formatted(bytes.length / (double) (1 << 20), Link.MAX_TO_SERVER >> 20));
        //? if >=26.3 {
        Link.split(bytes, Link.TO_SERVER_PART, part -> ClientPacketDistributor.sendToServer(part));
        //?} else
        /*Link.split(bytes, Link.TO_SERVER_PART, PacketDistributor::sendToServer);*/
    }

    private static void receive(Link.Part part) {
        try {
            var whole = Link.assemble(partials, part, Link.MAX_TO_CLIENT, "host");
            if (whole == null) return;
            partials.remove(part.message());
            JsonObject message = Link.parse(whole.text());
            // A script's frames go straight to its stream, which merges them when its reader is behind; queued here they would pile up.
            if ("stream".equals(JsonState.string(message, "op"))) onClient(message);
            else worker.execute(() -> {
                try { onClient(message); }
                catch (RuntimeException e) { if (Link.mayLog("host")) LOG.warn("Link dropped a message", e); }
            });
        } catch (RuntimeException e) {
            if (Link.mayLog("host")) LOG.warn("Link dropped a message", e);
        }
    }

    private static void onClient(JsonObject message) {
        String kind = JsonState.string(message, "k");
        if ("evt".equals(kind)) {
            BiConsumer<String, JsonObject> events = listener;
            if (events != null) events.accept(JsonState.string(message, "op"), JsonState.obj(message, "data"));
        } else if ("res".equals(kind)) {
            CompletableFuture<JsonElement> future = pending.remove(message.get("id").getAsLong());
            if (future == null) return;
            if (message.get("ok") instanceof JsonPrimitive ok && ok.getAsBoolean()) {
                future.complete(message.get("result"));
            } else {
                future.completeExceptionally(new Link.Failure(JsonState.string(message, "kind"), JsonState.string(message, "code"), JsonState.string(message, "message")));
            }
        }
    }
}
