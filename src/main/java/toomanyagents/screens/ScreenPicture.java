package toomanyagents.screens;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Another player's shared screen as this client sees it: pictures of their page, which the host relays while this
 * player draws the screen near enough to see it, shown on the page and taking no input. The bytes come from another
 * player, so every size and bound is checked before anything is decoded, and a bad picture is dropped for a whole one.
 * Client thread, except decoding.
 */
final class ScreenPicture {
    /** The most areas one picture may change, and how much of the page they may cover between them. */
    private static final int MAX_TILES = 64, MAX_COVER = 2;
    /** How often the host is told again that this client watches a screen that shows nothing. */
    private static final long ASK_AGAIN_NANOS = 3_000_000_000L;
    /** The most times smaller than its tile a tile's image may be. */
    private static final int MAX_SHRINK = 8;

    private static final ExecutorService decoder = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "too_many_agents-screen-picture");
        thread.setDaemon(true);
        return thread;
    });

    /** Whether this client told the host it watches the screen, and whether a picture is shown, and its size. */
    static final class State {
        private boolean watching, shown, decoding;
        private int width, height;
        /** When the host was last told this client watches. */
        private long askedAt;
        /** From arriving to shown, and the part of that on the render thread. */
        final ScreenStream.Meter received = new ScreenStream.Meter(), uploaded = new ScreenStream.Meter();
        long dropped;
    }

    record Tile(int x, int y, int width, int height, ByteBuffer rgba) {}
    private record Picture(boolean whole, int width, int height, List<Tile> tiles) {
        void free() { tiles.forEach(tile -> MemoryUtil.memFree(tile.rgba)); }
    }

    private ScreenPicture() {}

    /**
     * Watches another player's screen while it is drawn near enough to see. One out of reach shows nothing of their
     * page, so a picture never outlasts what the host would still tell this client about.
     */
    static void tick(ScreenView view, boolean tracked, double distance, boolean drawn) {
        boolean near = tracked && distance <= ScreenStream.REACH;
        boolean watch = near && drawn && distance <= ScreenViews.LIVE_DISTANCE;
        var state = view.picture;
        if (watch && state == null) state = view.picture = new State();
        if (state == null) return;
        long now = System.nanoTime();
        // The host turns a watch down while this player watches too many others, as it may for a moment after they
        // turn round. So while nothing shows, it is told again now and then.
        boolean again = watch && !state.shown && !ScreenLink.linked(view) && now - state.askedAt > ASK_AGAIN_NANOS;
        if (watch != state.watching || again) {
            state.watching = watch;
            state.askedAt = now;
            send(view.entry.entity(), ScreenStream.Op.WATCH, watch);
        }
        if (!near) drop(view);
    }

    /** A picture or the end of a share, from the host. */
    static void receive(ScreenStream.Message message) {
        var view = ScreenViews.existing(message.screen());
        var state = view == null || view.owned ? null : view.picture;
        if (message.op() == ScreenStream.Op.END) {
            if (state == null) return;
            drop(view);
            // A picture still being decoded belongs to the share that ended: it comes back to a state that is no
            // longer the view's, and is dropped.
            view.picture = new State();
            view.picture.watching = state.watching;
            view.picture.askedAt = state.askedAt;
            return;
        }
        if (state == null || !state.watching) {
            send(message.screen(), ScreenStream.Op.WATCH, false);
            return;
        }
        // The host sends one at a time; another before this one is shown is out of step.
        if (state.decoding) {
            send(message.screen(), ScreenStream.Op.WATCH, true);
            return;
        }
        state.decoding = true;
        long start = System.nanoTime();
        // The owner paints at their own detail, at most the highest.
        int mostWide = (int) Math.ceil(view.pixelWidth * Chromium.HIGH_SCALE), mostHigh = (int) Math.ceil(view.pixelHeight * Chromium.HIGH_SCALE);
        var data = message.data();
        CompletableFuture.supplyAsync(() -> decode(data, mostWide, mostHigh), decoder).whenComplete((picture, failure) ->
            Minecraft.getInstance().execute(() -> {
                state.decoding = false;
                boolean current = view.picture == state && state.watching;
                // Only a whole picture starts one, or one of another size.
                if (failure != null || !current || !picture.whole() && !(state.shown && picture.width() == state.width && picture.height() == state.height)) {
                    if (picture != null) picture.free();
                    // A few a screen, so a bad sender can't flood the log.
                    if (failure != null && state.dropped < 5)
                        LogUtils.getLogger().warn("Dropped a shared screen's picture: {}", failure.getMessage());
                    state.dropped++;
                    // Watching again asks for a whole picture.
                    if (current) send(message.screen(), ScreenStream.Op.WATCH, true);
                    return;
                }
                long uploading = System.nanoTime();
                try { view.showPicture(picture.width(), picture.height(), picture.tiles()); }
                finally { picture.free(); }
                state.width = picture.width();
                state.height = picture.height();
                state.uploaded.add(data.length, System.nanoTime() - uploading);
                state.shown = true;
                state.received.add(data.length, System.nanoTime() - start);
                send(message.screen(), ScreenStream.Op.TOOK, false);
            }));
    }

    /**
     * Checks and decodes a picture of a page at most this size in pixels (ScreenShare.encode has its layout). Throws if
     * it is wrong.
     */
    private static Picture decode(byte[] data, int mostWidth, int mostHeight) {
        var in = ByteBuffer.wrap(data);
        var tiles = new ArrayList<Tile>();
        try {
            boolean whole = (in.get() & 1) != 0;
            int width = in.getShort() & 0xFFFF, height = in.getShort() & 0xFFFF;
            if (width == 0 || height == 0 || width > mostWidth || height > mostHeight) throw new IllegalArgumentException("the page's size is wrong");
            int count = in.get() & 0xFF;
            if (count > MAX_TILES) throw new IllegalArgumentException("too many tiles");
            long cover = 0;
            for (int i = 0; i < count; i++) {
                int x = in.getShort() & 0xFFFF, y = in.getShort() & 0xFFFF, w = in.getShort() & 0xFFFF, h = in.getShort() & 0xFFFF;
                int codec = in.get(), shrink = in.get(), length = in.getInt();
                if (w == 0 || h == 0 || x + w > width || y + h > height) throw new IllegalArgumentException("a tile is outside the page");
                if (shrink < 1 || shrink > MAX_SHRINK) throw new IllegalArgumentException("a tile is shrunk too far");
                cover += (long) w * h;
                if (cover > (long) MAX_COVER * width * height) throw new IllegalArgumentException("tiles cover too much");
                if (length < 0 || length > in.remaining()) throw new IllegalArgumentException("a tile is cut short");
                var bytes = in.slice(in.position(), length);
                in.position(in.position() + length);
                tiles.add(new Tile(x, y, w, h, switch (codec) {
                    case ScreenShare.LOSSLESS -> inflate(bytes, w * h * 4);
                    case ScreenShare.JPEG -> jpeg(bytes, w, h, shrink);
                    default -> throw new IllegalArgumentException("unknown codec");
                }));
            }
            if (in.hasRemaining()) throw new IllegalArgumentException("more after the last tile");
            return new Picture(whole, width, height, tiles);
        } catch (RuntimeException failure) {
            tiles.forEach(tile -> MemoryUtil.memFree(tile.rgba()));
            throw failure;
        }
    }

    /** Exactly size bytes inflated, or it is refused. */
    private static ByteBuffer inflate(ByteBuffer bytes, int size) {
        var inflater = new Inflater();
        var out = MemoryUtil.memAlloc(size);
        try {
            inflater.setInput(bytes);
            while (out.hasRemaining() && !inflater.finished() && !inflater.needsInput() && !inflater.needsDictionary()) inflater.inflate(out);
            if (out.hasRemaining() || !inflater.finished() || inflater.getRemaining() > 0) throw new IllegalArgumentException("a tile's pixels are the wrong size");
            return out.flip();
        } catch (DataFormatException | RuntimeException failure) {
            MemoryUtil.memFree(out);
            throw failure instanceof RuntimeException runtime ? runtime : new IllegalArgumentException("a tile's pixels are corrupt");
        } finally {
            inflater.end();
        }
    }

    /**
     * A tile from a JPEG shrink times smaller than it, rounded up, which is checked from its header before it is
     * decoded, then stretched back to the tile's size.
     */
    private static ByteBuffer jpeg(ByteBuffer bytes, int width, int height, int shrink) {
        int small = (width + shrink - 1) / shrink, low = (height + shrink - 1) / shrink;
        // Only a JPEG goes to the decoder, which knows other formats too.
        if (bytes.remaining() < 3 || bytes.get(0) != (byte) 0xFF || bytes.get(1) != (byte) 0xD8) throw new IllegalArgumentException("a tile's image isn't a JPEG");
        var encoded = MemoryUtil.memAlloc(bytes.remaining());
        try (var stack = MemoryStack.stackPush()) {
            encoded.put(bytes).flip();
            var w = stack.mallocInt(1);
            var h = stack.mallocInt(1);
            var channels = stack.mallocInt(1);
            if (!STBImage.stbi_info_from_memory(encoded, w, h, channels) || w.get(0) != small || h.get(0) != low)
                throw new IllegalArgumentException("a tile's image is the wrong size");
            var pixels = STBImage.stbi_load_from_memory(encoded, w, h, channels, 4);
            if (pixels == null) throw new IllegalArgumentException("a tile's image is corrupt");
            try {
                if (w.get(0) != small || h.get(0) != low) throw new IllegalArgumentException("a tile's image is the wrong size");
                var out = MemoryUtil.memAlloc(width * height * 4);
                if (shrink == 1) MemoryUtil.memCopy(pixels, out);
                else stretch(MemoryUtil.memAddress(pixels), small, low, MemoryUtil.memAddress(out), width, height, shrink);
                return out;
            } finally {
                STBImage.stbi_image_free(pixels);
            }
        } finally {
            MemoryUtil.memFree(encoded);
        }
    }

    /** Stretches RGBA pixels to shrink times their size, blending between neighbours so a rough picture is soft, not blocky. */
    private static void stretch(long from, int small, int low, long to, int width, int height, int shrink) {
        // Each output column's left source pixel and how far, in 256ths, it lies towards the next.
        int[] left = new int[width], across = new int[width];
        for (int x = 0; x < width; x++) {
            int at = Math.clamp(((2 * x + 1) * 256 / shrink - 256) / 2, 0, (small - 1) * 256);
            left[x] = at >> 8;
            across[x] = at & 255;
        }
        for (int y = 0; y < height; y++) {
            int at = Math.clamp(((2 * y + 1) * 256 / shrink - 256) / 2, 0, (low - 1) * 256), down = at & 255;
            long upper = from + (long) (at >> 8) * small * 4, lower = from + (long) Math.min(low - 1, (at >> 8) + 1) * small * 4;
            long out = to + (long) y * width * 4;
            for (int x = 0; x < width; x++, out += 4) {
                int near = left[x] * 4, far = Math.min(small - 1, left[x] + 1) * 4, mix = across[x];
                int a = MemoryUtil.memGetInt(upper + near), b = MemoryUtil.memGetInt(upper + far);
                int c = MemoryUtil.memGetInt(lower + near), d = MemoryUtil.memGetInt(lower + far);
                int pixel = 0xFF000000;
                for (int shift = 0; shift < 24; shift += 8) {
                    int top = (a >> shift & 255) * (256 - mix) + (b >> shift & 255) * mix;
                    int bottom = (c >> shift & 255) * (256 - mix) + (d >> shift & 255) * mix;
                    pixel |= (top * (256 - down) + bottom * down >> 16) << shift;
                }
                MemoryUtil.memPutInt(out, pixel);
            }
        }
    }

    /** Whether a picture of the screen is shown: it is shared live. */
    static boolean shown(ScreenView view) { return view.picture != null && view.picture.shown; }

    /** Back to a switched-off panel. */
    static void drop(ScreenView view) {
        var state = view.picture;
        if (state == null || !state.shown) return;
        state.shown = false;
        view.dropPicture();
    }

    /** The view is closing: it stops watching. */
    static void closed(ScreenView view) {
        var state = view.picture;
        if (state != null && state.watching) send(view.entry.entity(), ScreenStream.Op.WATCH, false);
        view.picture = null;
    }

    private static void send(UUID screen, ScreenStream.Op op, boolean on) {
        if (Minecraft.getInstance().getConnection() != null) PacketDistributor.sendToServer(new ScreenStream.Message(screen, op, on));
    }

    static JsonObject json(ScreenView view) {
        var json = new JsonObject();
        var state = view.picture;
        json.addProperty("watching", state != null && state.watching);
        json.addProperty("shown", state != null && state.shown);
        if (state == null) return json;
        json.addProperty("frame", state.width + "x" + state.height);
        json.add("received", state.received.json());
        json.add("uploaded", state.uploaded.json());
        json.addProperty("dropped", state.dropped);
        return json;
    }
}
