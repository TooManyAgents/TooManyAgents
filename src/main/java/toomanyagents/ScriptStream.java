package toomanyagents;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * Bounded state delivery. Producing a frame never waits on HTTP, and the reader's thread
 * encodes it: with many scripts, encoding every frame on the game tick stalls the server.
 */
final class ScriptStream {
    private static final Gson JSON = new Gson();
    private static final int FRAME_BYTES = 8 * 1024 * 1024;
    private static final byte[] END = encode(JsonState.object("type", "end"), 4096);
    private static final byte[] OVERFLOW = encode(JsonState.object("type", "error", "message", "script_state_consumer_too_slow"), 4096);
    // About half a second of ticks; beyond that, new ticks are merged into the last queued frame.
    private static final int BEHIND_FRAMES = 10;
    // A reader this far behind, in ticks or in events and block changes waiting for it, isn't coming back.
    private static final int BEHIND_TICKS = 200, BEHIND_ITEMS = 50_000;
    private static final String[] EVENTS = {"messages", "entityEvents", "sounds", "particles", "blockEvents"};
    private final Object lock = new Object();
    // Each snapshot belongs to the tick thread while queued and to the reader once taken.
    private final ArrayDeque<JsonObject> frames = new ArrayDeque<>();
    // Ticks merged into the last queued frame.
    private int tailTicks;
    private byte[] terminal;
    private boolean writerStarted;
    final CompletableFuture<JsonObject> completion = new CompletableFuture<>();

    boolean open() { synchronized (lock) { return terminal == null; } }

    void offer(JsonObject snapshot) {
        // A reader that falls behind gets ticks merged into its last queued frame, rather than losing the script.
        JsonObject older = null;
        int ticks = 1;
        synchronized (lock) {
            if (terminal != null) return;
            if (frames.size() >= BEHIND_FRAMES) {
                older = frames.pollLast();
                ticks = tailTicks + 1;
            }
        }
        if (older != null) {
            try { snapshot = merge(older, snapshot); }
            catch (RuntimeException failure) { fail(failure); return; }
            if (ticks > BEHIND_TICKS || backlog(snapshot) > BEHIND_ITEMS) {
                close(OVERFLOW, new IllegalStateException("script_state_consumer_too_slow"));
                return;
            }
        }
        synchronized (lock) {
            if (terminal != null) return;
            frames.addLast(snapshot);
            tailTicks = ticks;
            lock.notifyAll();
        }
    }

    // What merging accumulates: events and block changes. Columns replace each other, so they don't grow.
    private static int backlog(JsonObject snapshot) {
        int items = 0;
        for (var key : EVENTS) if (snapshot.get(key) instanceof JsonArray events) items += events.size();
        if (snapshot.get("columnView") instanceof JsonObject view)
            for (var key : new String[]{"blocks", "blockEntities", "light"}) if (view.get(key) instanceof JsonArray rows) items += rows.size();
        return items;
    }

    /** One frame for two ticks: the later state wins, and events and block changes accumulate in order. */
    private static JsonObject merge(JsonObject older, JsonObject newer) {
        for (var key : EVENTS) {
            if (!(older.get(key) instanceof JsonArray events)) continue;
            if (newer.get(key) instanceof JsonArray later) events.addAll(later);
            newer.add(key, events);
        }
        if (!(older.get("columnView") instanceof JsonObject view) || !(newer.get("columnView") instanceof JsonObject later)
            || !view.get("dimension").equals(later.get("dimension"))) return newer;
        var columns = view.getAsJsonObject("columns");
        var resent = later.getAsJsonObject("columns").keySet();
        for (var key : later.getAsJsonArray("removed")) columns.remove(key.getAsString());
        for (var entry : later.getAsJsonObject("columns").entrySet()) columns.add(entry.getKey(), entry.getValue());
        var removed = view.getAsJsonArray("removed");
        removed.addAll(later.getAsJsonArray("removed"));
        // A chunk sent again in full already holds the earlier changes.
        var blocks = new JsonArray();
        var earlier = view.getAsJsonArray("blocks");
        for (int i = 0; i < earlier.size(); i += 4)
            if (!resent.contains(chunk(earlier.get(i).getAsInt() >> 4, earlier.get(i + 2).getAsInt() >> 4)))
                for (int j = 0; j < 4; j++) blocks.add(earlier.get(i + j));
        blocks.addAll(later.getAsJsonArray("blocks"));
        var entities = new JsonArray();
        for (var entry : view.getAsJsonArray("blockEntities")) {
            var row = entry.getAsJsonObject();
            if (!resent.contains(chunk(row.get("x").getAsInt() >> 4, row.get("z").getAsInt() >> 4))) entities.add(row);
        }
        entities.addAll(later.getAsJsonArray("blockEntities"));
        var light = new JsonArray();
        for (var entry : view.getAsJsonArray("light")) {
            var row = entry.getAsJsonObject();
            if (!resent.contains(chunk(row.get("x").getAsInt(), row.get("z").getAsInt()))) light.add(row);
        }
        light.addAll(later.getAsJsonArray("light"));
        later.add("columns", columns);
        later.add("removed", removed);
        later.add("blocks", blocks);
        later.add("blockEntities", entities);
        later.add("light", light);
        return newer;
    }

    private static String chunk(int x, int z) { return x + "," + z; }

    void finish() { close(END, null); }

    void fail(Throwable failure) {
        Objects.requireNonNull(failure);
        if (!open()) return;
        close(ending(failure), failure);
    }

    private static byte[] ending(Throwable failure) {
        var cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
        String message = cause.getMessage();
        if (message != null && message.length() > 512) message = message.substring(0, 512) + "…";
        var frame = JsonState.object("type", "error", "message", message);
        // A rejection's code, when its message says more than the code.
        if (cause instanceof ScriptRequestRejection rejection) frame.addProperty("code", rejection.code);
        return encode(frame, 4096);
    }

    private void close(byte[] ending, Throwable failure) {
        synchronized (lock) {
            if (terminal != null) return;
            terminal = ending;
            lock.notifyAll();
        }
        // Completion callbacks may run inline and reenter stream/controller cleanup.
        if (failure == null) completion.complete(new JsonObject());
        else completion.completeExceptionally(failure);
    }

    void write(OutputStream output) throws IOException {
        synchronized (lock) {
            if (writerStarted) throw new IOException("Script stream already has a reader");
            writerStarted = true;
        }
        try {
            while (true) {
                JsonObject snapshot;
                byte[] ending;
                synchronized (lock) {
                    if (frames.isEmpty() && terminal == null) lock.wait(1000);
                    snapshot = frames.pollFirst();
                    ending = terminal;
                }
                if (snapshot != null) {
                    byte[] frame;
                    try {
                        var envelope = new JsonObject();
                        envelope.addProperty("type", "state");
                        envelope.add("snapshot", snapshot);
                        frame = encode(envelope, FRAME_BYTES);
                    } catch (RuntimeException | StackOverflowError failure) {
                        // Later frames assume this one arrived, so the stream ends here with its error, even after a clean end.
                        synchronized (lock) { frames.clear(); terminal = ending(failure); }
                        completion.completeExceptionally(failure);
                        continue;
                    }
                    output.write(frame);
                    output.flush();
                } else if (ending != null) {
                    output.write(ending);
                    output.flush();
                    return;
                } else {
                    // Keep the HTTP connection alive while the game is paused.
                    output.write('\n');
                    output.flush();
                }
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IOException("Script stream interrupted", failure);
        } finally {
            fail(new IllegalStateException("script_state_connection_closed"));
            synchronized (lock) { frames.clear(); }
        }
    }

    /** Hands each queued frame, in order, to out on the calling thread until the stream ends. */
    void forward(Consumer<JsonObject> out) throws InterruptedException {
        synchronized (lock) {
            if (writerStarted) throw new IllegalStateException("Script stream already has a reader");
            writerStarted = true;
        }
        try {
            while (true) {
                JsonObject snapshot;
                boolean ended;
                synchronized (lock) {
                    if (frames.isEmpty() && terminal == null) lock.wait(1000);
                    snapshot = frames.pollFirst();
                    ended = terminal != null;
                }
                if (snapshot != null) out.accept(snapshot);
                else if (ended) return;
            }
        } finally {
            fail(new IllegalStateException("script_state_connection_closed"));
            synchronized (lock) { frames.clear(); }
        }
    }

    private static byte[] encode(JsonObject value, int limit) {
        var bytes = new CappedBytes(limit);
        try (var writer = new OutputStreamWriter(bytes, StandardCharsets.UTF_8) {
            @Override public void write(String text, int offset, int length) throws IOException {
                Objects.checkFromIndexSize(offset, length, text.length());
                // StreamEncoder otherwise copies the entire requested string into a char array.
                while (length > 0) {
                    int count = Math.min(length, 4096);
                    super.write(text, offset, count);
                    offset += count;
                    length -= count;
                }
            }
        }) {
            JSON.toJson(value, writer);
            writer.flush();
            bytes.write('\n');
        } catch (IOException failure) {
            throw new IllegalStateException("script_state_encoding_failed", failure);
        }
        return Arrays.copyOf(bytes.data, bytes.size);
    }

    /** Bounds encoder storage as well as accepted length; no full JSON string is built. */
    private static final class CappedBytes extends OutputStream {
        private final int limit;
        private byte[] data;
        private int size;

        CappedBytes(int limit) { this.limit = limit; data = new byte[Math.min(8192, limit)]; }

        private void reserve(int count) {
            if (count > limit - size) throw new IllegalStateException("script_state_frame_too_large");
            int needed = size + count;
            if (needed > data.length) data = Arrays.copyOf(data, Math.min(limit, Math.max(needed, data.length * 2)));
        }

        @Override public void write(int value) {
            reserve(1);
            data[size++] = (byte) value;
        }

        @Override public void write(byte[] source, int offset, int count) {
            Objects.checkFromIndexSize(offset, count, source.length);
            reserve(count);
            System.arraycopy(source, offset, data, size, count);
            size += count;
        }
    }
}
