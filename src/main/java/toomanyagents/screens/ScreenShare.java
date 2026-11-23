package toomanyagents.screens;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import org.cef.browser.ScreenBrowser;
import org.lwjgl.system.MemoryUtil;
import toomanyagents.Jpeg;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * Sharing the player's own screen with the players near it: an experiment the player turns on in the settings, then a
 * share key on each screen that goes from private to sharing a link to sharing live, private until pressed and
 * forgotten when they leave the world. A link sends only the page's address, each time it changes, and each viewer's
 * own game loads it (ScreenLink). Sharing live needs a host that relays it. While a screen is shared live and someone
 * watches, the page's changes go to the host as pictures, only when the host asks and within a budget of bytes a
 * second, the player's Sharing quality or the host's level if that is lower, so a weak connection keeps up. Small
 * changes, such as typing, go sharp. Anything bigger goes rough, a small JPEG, while it moves, and is sent again sharp
 * a band at a time once the page stands still. While someone listens and
 * the screen's sound is on, the page records its sound for them (audio.js) and it goes the same way. Nothing of the
 * page leaves this client otherwise. Client thread, except encoding.
 */
final class ScreenShare {
    /** Ten pictures a second at most, give or take a tick's jitter. */
    private static final long INTERVAL_NANOS = 90_000_000L;
    /** A picture's changed areas; more than this many are joined into one. */
    private static final int MAX_TILES = 8;
    /** A picture's changes go sharp, as deflated pixels, while they fit in this many bytes between them. */
    private static final int SHARP_BYTES = 16 << 10;
    /** A change of more pixels than this rarely fits, so it is only deflated quickly to find out. */
    private static final int QUICK_PIXELS = 1 << 16;
    /** The rest go rough: JPEG, shrunk up to MAX_SHRINK times until the picture's rough areas have about the level's roughPixels. */
    private static final int MAX_SHRINK = 8, ROUGH_QUALITY = 40;
    /** How long a rough area must stand still before it is sent again sharp, and how many pixels of them a picture takes. */
    private static final long SETTLE_NANOS = 500_000_000L;
    private static final int SETTLED_PIXELS = 300_000;
    /** A settled area is deflated pixels under this many bits a pixel, as text is; a busier one, such as a photo, is a fine JPEG. */
    private static final int SETTLED_BITS = 2, FINE_QUALITY = 85;
    static final int LOSSLESS = 0, JPEG = 1;

    private static final ExecutorService encoder = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "too_many_agents-screen-share");
        thread.setDaemon(true);
        return thread;
    });

    /** An area whose last picture was rough, and when it last changed: 0 if it hasn't since a viewer came. */
    private record Rough(Rectangle area, long at) {
        boolean still(long now) { return now - at > SETTLE_NANOS; }
    }

    /** A shared view's copy of its page, what changed since its last picture, and what the host asked for. */
    static final class State {
        private ByteBuffer frame;
        private int width, height;
        private ScreenBrowser browser;
        /** The copy has every pixel of the page as it is now. */
        private boolean complete;
        private final List<Rectangle> changed = new ArrayList<>();
        private final List<Rough> rough = new ArrayList<>();
        private boolean announced, wanted, whole, encoding;
        /** The last picture was of changes, not of areas that stood still. */
        private boolean changedLast;
        /** When the next picture may be taken, and when one last went or was asked of Chromium. */
        private long dueAt, sentAt, repaintedAt;
        final ScreenStream.Meter sent = new ScreenStream.Meter(), copied = new ScreenStream.Meter(), cycle = new ScreenStream.Meter();
        int sharpTiles, roughTiles, fineTiles;
        /** The recording the host asked for, a new number each time it starts again; 0 while no one listens. */
        int recording;
        /** Which of the page's recorded streams each track carries, and when it last had a chunk. */
        private final String[] tracks = new String[ScreenStream.MAX_TRACKS];
        private final long[] heardAt = new long[ScreenStream.MAX_TRACKS];
        final ScreenStream.Meter sound = new ScreenStream.Meter();

        /** A stream's track. One that starts takes a free track, or the one quiet longest; one that doesn't needs one. */
        private int track(String stream, boolean start) {
            long now = System.nanoTime();
            int pick = -1;
            for (int i = 0; i < tracks.length; i++) {
                if (stream.equals(tracks[i])) { pick = i; break; }
                if (start && (pick < 0 || tracks[i] == null || tracks[pick] != null && heardAt[i] < heardAt[pick])) pick = i;
            }
            if (pick < 0 || !start && !stream.equals(tracks[pick])) return -1;
            tracks[pick] = stream;
            heardAt[pick] = now;
            return pick;
        }
    }

    private ScreenShare() {}

    /** How a screen is shared: not at all, by its page's address, or as a live picture and sound. */
    enum Mode { PRIVATE, LINK, LIVE }

    /** Said when the share key skips live sharing, and when the host stops a live share. */
    static final String RELAY_OFF = "The host has live screen sharing turned off";

    /**
     * Whether screens are shared and watched here at all: the player turned the experiment on, and the world is one
     * others can be in. Otherwise no screen is shared, watched or heard, and the share key does nothing.
     */
    static boolean available() {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        if (connection == null || !TooManyAgentsClientSettings.get().shareScreens()) return false;
        var server = mc.getSingleplayerServer();
        return server == null || server.isPublished() || connection.getOnlinePlayers().size() > 1;
    }

    /** How the player shares each of their screens, until they leave the world. */
    private static final Map<UUID, Mode> modes = new HashMap<>();
    private static Object session;
    /** The level the host relays live screens at, as it last said, and the connection it said it on. */
    private static ScreenStream.Level relayLevel = ScreenStream.Level.NORMAL;
    private static Object relaySession;

    private static Map<UUID, Mode> modes() {
        var current = Minecraft.getInstance().getConnection();
        if (current != session) {
            session = current;
            modes.clear();
        }
        return modes;
    }

    static Mode mode(ScreenView view) { return available() ? modes().getOrDefault(view.entry.entity(), Mode.PRIVATE) : Mode.PRIVATE; }

    /** Whether the host relays live screens. One that hasn't said is taken to. */
    static boolean relayed() { return relaySession != Minecraft.getInstance().getConnection() || relayLevel != ScreenStream.Level.OFF; }

    /** The level the player's live screens send at: their Sharing quality, or the host's level if that is lower. */
    static ScreenStream.Level level() {
        var own = ScreenStream.Level.of(TooManyAgentsClientSettings.get().shareQuality());
        boolean told = relaySession == Minecraft.getInstance().getConnection();
        return told && relayLevel.ordinal() < own.ordinal() ? relayLevel : own;
    }

    /**
     * The mode the share key's next press goes to, skipping those that can't be: a link of a page that has none, and
     * live through a host that doesn't relay it.
     */
    private static Mode next(ScreenView view) {
        var mode = mode(view);
        do mode = Mode.values()[(mode.ordinal() + 1) % Mode.values().length];
        while (mode == Mode.LINK && !ScreenLink.linkable(view.url) || mode == Mode.LIVE && !relayed());
        return mode;
    }

    static void cycle(ScreenView view) {
        if (!available()) return;
        modes().put(view.entry.entity(), next(view));
        if (!relayed()) tell(RELAY_OFF);
    }

    /** What the share key says while pointed at: how the screen is shared, and what a click does. */
    static String hint(ScreenView view) {
        Mode mode = mode(view), next = next(view);
        // Only a private screen can have nowhere to go.
        if (next == mode) return RELAY_OFF;
        String does = next == Mode.LINK ? "share link" : next == Mode.LIVE ? "share live" : "turn off sharing";
        return mode == Mode.PRIVATE ? "Click to " + does : "Sharing " + (mode == Mode.LINK ? "link" : "live") + ", click to " + does;
    }

    /** The host says the level it relays live screens at. Once it stops, the player's live screens go private. */
    static void relay(ScreenStream.Message message) {
        var levels = ScreenStream.Level.values();
        int level = message.data().length == 1 ? message.data()[0] : -1;
        relaySession = Minecraft.getInstance().getConnection();
        relayLevel = level >= 0 && level < levels.length ? levels[level] : ScreenStream.Level.OFF;
        if (relayLevel != ScreenStream.Level.OFF) return;
        boolean dropped = false;
        for (var entry : modes().entrySet())
            if (entry.getValue() == Mode.LIVE) { entry.setValue(Mode.PRIVATE); dropped = true; }
        if (dropped) tell(RELAY_OFF);
    }

    private static void tell(String line) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.literal(line), true);
    }

    /** Whether someone is watching, so the page should keep drawing at full rate. */
    static boolean watched(ScreenView view) {
        var state = view.share;
        return state != null && (state.wanted || System.nanoTime() - state.sentAt < 1_000_000_000L);
    }

    /** Keeps a watched page's copy up to date with what Chromium painted. Render thread. */
    static void paint(ScreenView view, ScreenBrowser source, Rectangle[] dirty, ByteBuffer frame, int width, int height) {
        var state = view.share;
        if (state == null) return;
        // With no one watching nothing is copied; the page is painted whole again for the next viewer.
        if (!watched(view)) {
            state.complete = false;
            return;
        }
        long start = System.nanoTime();
        if (state.frame == null || state.width != width || state.height != height) {
            if (state.frame != null) MemoryUtil.memFree(state.frame);
            state.frame = MemoryUtil.memAlloc(width * height * 4);
            state.width = width;
            state.height = height;
            state.complete = false;
            state.changed.clear();
            state.rough.clear();
            // Viewers' copies are the old size, so the next picture is whole.
            state.whole = true;
        }
        if (source != state.browser) {
            state.browser = source;
            state.complete = false;
        }
        long from = MemoryUtil.memAddress(frame), to = MemoryUtil.memAddress(state.frame), bytes = 0;
        for (var rect : dirty) {
            var r = rect.intersection(new Rectangle(0, 0, width, height));
            if (r.isEmpty()) continue;
            if (r.width == width && r.height == height) state.complete = true;
            for (int row = r.y; row < r.y + r.height; row++) {
                long offset = ((long) row * width + r.x) * 4;
                MemoryUtil.memCopy(from + offset, to + offset, r.width * 4L);
            }
            bytes += (long) r.width * r.height * 4;
            change(state.changed, r);
        }
        state.copied.add(bytes, System.nanoTime() - start);
    }

    /** Adds a changed area, joining it with those it nearly touches, and joining them all once there are too many. */
    private static void change(List<Rectangle> changed, Rectangle rect) {
        var joined = new Rectangle(rect);
        for (boolean merged = true; merged; ) {
            merged = false;
            var near = new Rectangle(joined.x - 8, joined.y - 8, joined.width + 16, joined.height + 16);
            for (var iterator = changed.iterator(); iterator.hasNext(); ) {
                var other = iterator.next();
                if (!other.intersects(near)) continue;
                joined = joined.union(other);
                iterator.remove();
                merged = true;
            }
        }
        changed.add(joined);
        if (changed.size() <= MAX_TILES) return;
        var all = changed.getFirst();
        for (var other : changed) all = all.union(other);
        changed.clear();
        changed.add(all);
    }

    /**
     * Announces the share as it changes: a link's address each time the page goes somewhere else, and none while it is
     * somewhere others can't load. Live, it sends the next picture once the host has asked and it is due.
     */
    static void tick(ScreenView view) {
        // What a screen shares is forgotten once sharing is off, so turning it on again shares nothing by itself.
        if (!available()) modes().remove(view.entry.entity());
        var mode = view.owned ? mode(view) : Mode.PRIVATE;
        // An address is shared once its page has loaded, so those a page only passes through, as signing in does,
        // stay here.
        String link = mode != Mode.LINK ? "" : view.loading ? view.sharedLink : ScreenLink.linkable(view.url) ? view.url : "";
        if (!link.equals(view.sharedLink)) {
            send(view, ScreenStream.Op.LINK, link.getBytes(StandardCharsets.UTF_8));
            view.sharedLink = link;
        }
        // Between browsers, as the page moves between the web and built-in pages, viewers keep the last picture.
        boolean on = mode == Mode.LIVE && relayed() && !view.url.isBlank() && view.picker == null && !view.crashed;
        var state = view.share;
        if (on && state == null) state = view.share = new State();
        if (state == null) return;
        if (on != state.announced) {
            send(view, ScreenStream.Op.SHARE, new byte[] {(byte) (on ? 1 : 0)});
            state.announced = on;
            state.wanted = state.whole = false;
        }
        if (!on) {
            release(view);
            return;
        }
        // A page that isn't drawn live skips paints, so its copy falls behind until it is painted whole again.
        if (!view.live()) state.complete = false;
        long now = System.nanoTime();
        if (!state.wanted || state.encoding || now < state.dueAt) return;
        if (!state.complete) {
            if (now - state.repaintedAt > 1_000_000_000L && view.browser != null) {
                state.repaintedAt = now;
                view.browser.repaint();
            }
            return;
        }
        boolean still = state.rough.stream().anyMatch(rough -> rough.still(now));
        // With both changes and still areas to send they take turns, so a page that never rests still sharpens.
        if (state.whole || !state.changed.isEmpty() && !(still && state.changedLast)) picture(view, state, false);
        else if (still) picture(view, state, true);
    }

    /**
     * Takes about SETTLED_PIXELS of the rough areas that stand still, each from its top, so a page sharpens a band at
     * a time, and the rest of a page sharpens while a video in it plays on.
     */
    private static List<Rectangle> settled(State state, long now) {
        var tiles = new ArrayList<Rectangle>();
        int pixels = 0;
        for (int i = 0; i < state.rough.size() && pixels < SETTLED_PIXELS && tiles.size() < MAX_TILES; ) {
            var rough = state.rough.get(i);
            if (!rough.still(now)) { i++; continue; }
            var area = rough.area;
            int rows = Math.max(16, (SETTLED_PIXELS - pixels) / area.width);
            if (rows < area.height) {
                state.rough.set(i, new Rough(new Rectangle(area.x, area.y + rows, area.width, area.height - rows), rough.at));
                area = new Rectangle(area.x, area.y, area.width, rows);
            } else state.rough.remove(i);
            tiles.add(area);
            pixels += area.width * area.height;
        }
        return tiles;
    }

    /** Takes an area out of the rough ones, leaving what of each lies around it. */
    private static void cut(List<Rough> rough, Rectangle hole) {
        var around = new ArrayList<Rough>();
        for (var iterator = rough.iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            Rectangle area = entry.area, cut = area.intersection(hole);
            if (cut.isEmpty()) continue;
            iterator.remove();
            int below = area.y + area.height - cut.y - cut.height, right = area.x + area.width - cut.x - cut.width;
            if (cut.y > area.y) around.add(new Rough(new Rectangle(area.x, area.y, area.width, cut.y - area.y), entry.at));
            if (below > 0) around.add(new Rough(new Rectangle(area.x, cut.y + cut.height, area.width, below), entry.at));
            if (cut.x > area.x) around.add(new Rough(new Rectangle(area.x, cut.y, cut.x - area.x, cut.height), entry.at));
            if (right > 0) around.add(new Rough(new Rectangle(cut.x + cut.width, cut.y, right, cut.height), entry.at));
        }
        rough.addAll(around);
    }

    /**
     * Copies the changed areas, or in a settled picture some of the rough ones, then encodes and sends them off this
     * thread. The page keeps painting meanwhile.
     */
    private static void picture(ScreenView view, State state, boolean settled) {
        long start = System.nanoTime();
        boolean whole = state.whole && !settled;
        List<Rectangle> tiles;
        if (settled) tiles = settled(state, start);
        else {
            tiles = whole ? List.of(new Rectangle(0, 0, state.width, state.height)) : List.copyOf(state.changed);
            state.changed.clear();
            if (whole) state.rough.clear();
        }
        state.wanted = state.whole = false;
        state.encoding = true;
        state.changedLast = !settled;
        var pixels = new ArrayList<ByteBuffer>();
        long base = MemoryUtil.memAddress(state.frame), bytes = 0;
        for (int i = 0; i < tiles.size(); i++) {
            var tile = tiles.get(i);
            var copy = MemoryUtil.memAlloc(tile.width * tile.height * 4);
            for (int row = 0; row < tile.height; row++)
                MemoryUtil.memCopy(base + ((long) (tile.y + row) * state.width + tile.x) * 4, MemoryUtil.memAddress(copy) + (long) row * tile.width * 4, tile.width * 4L);
            pixels.add(copy);
            bytes += copy.capacity();
        }
        state.copied.add(bytes, System.nanoTime() - start);
        int width = state.width, height = state.height;
        var level = level();
        CompletableFuture.supplyAsync(() -> encode(whole, width, height, tiles, pixels, settled, level.roughPixels), encoder).whenComplete((encoded, failure) ->
            Minecraft.getInstance().execute(() -> {
                state.encoding = false;
                if (view.share != state || !state.announced) return;
                if (failure != null || encoded == null) {
                    if (failure != null) LogUtils.getLogger().warn("Couldn't encode a shared screen's picture", failure);
                    // The host still waits for a picture: the next is whole, unless only a settled one failed.
                    state.wanted = true;
                    state.whole |= !settled;
                    return;
                }
                long now = System.nanoTime();
                for (var tile : encoded.tiles) {
                    cut(state.rough, tile.area);
                    // A whole picture is for a new viewer and says nothing about the page moving.
                    if (tile.kind == Kind.ROUGH) state.rough.add(new Rough(tile.area, whole ? 0 : now));
                    if (tile.kind == Kind.SHARP) state.sharpTiles++; else if (tile.kind == Kind.ROUGH) state.roughTiles++; else state.fineTiles++;
                }
                // Scattered changes can leave many pieces: past a few dozen they become one area again.
                if (state.rough.size() > 48) {
                    var all = new Rectangle(state.rough.getFirst().area);
                    for (var rough : state.rough) all.add(rough.area);
                    state.rough.clear();
                    state.rough.add(new Rough(all, now));
                }
                send(view, ScreenStream.Op.PICTURE, encoded.data);
                state.sentAt = now;
                state.dueAt = start + Math.max(INTERVAL_NANOS, encoded.data.length * 1_000_000_000L / level.rate);
                state.sent.add(encoded.data.length, encoded.nanos);
            }));
    }

    private enum Kind { SHARP, ROUGH, FINE }
    private record Packed(Rectangle area, Kind kind, int shrink, byte[] bytes) {}
    private record Encoded(byte[] data, long nanos, List<Packed> tiles) {}

    /** The encoder thread's own buffers, kept between pictures. */
    private static byte[] deflated = new byte[SHARP_BYTES];
    private static int[] shrunk = new int[1 << 16];

    /**
     * A picture: a flags byte (1 for a whole one), the page's width and height, a tile count, then each tile's x, y,
     * width and height, its codec, how many times smaller its image is than the tile, the length of its bytes and the
     * bytes. A LOSSLESS tile is deflated RGBA; a JPEG's image is the tile's size divided by its shrink, rounded up.
     * Sizes are unsigned shorts and the length an int. Changes go sharp within SHARP_BYTES and rough beyond, which a
     * moving picture passes almost at once; a settled picture's tiles go sharp or fine. Null if it won't fit a
     * message. Frees the pixels.
     */
    private static Encoded encode(boolean whole, int width, int height, List<Rectangle> tiles, List<ByteBuffer> pixels, boolean settled, int roughPixels) {
        long start = System.nanoTime();
        try {
            var packed = new Packed[tiles.size()];
            int sharp = SHARP_BYTES;
            long pixelsRough = 0;
            for (int i = 0; i < packed.length; i++) {
                var tile = tiles.get(i);
                rgba(pixels.get(i));
                int area = tile.width * tile.height;
                byte[] bytes = deflate(pixels.get(i), settled ? area / 8 * SETTLED_BITS : sharp, settled || area <= QUICK_PIXELS ? 6 : 1);
                if (bytes != null) {
                    packed[i] = new Packed(tile, Kind.SHARP, 1, bytes);
                    if (!settled) sharp -= bytes.length;
                } else if (settled) {
                    packed[i] = new Packed(tile, Kind.FINE, 1, Jpeg.encode(shrink(pixels.get(i), tile.width, tile.height, 1), tile.width, tile.height, FINE_QUALITY));
                } else pixelsRough += (long) tile.width * tile.height;
            }
            int shrink = (int) Math.clamp(Math.ceil(Math.sqrt((double) pixelsRough / roughPixels)), 1, MAX_SHRINK);
            int size = 6;
            for (int i = 0; i < packed.length; i++) {
                var tile = tiles.get(i);
                if (packed[i] == null) {
                    int w = (tile.width + shrink - 1) / shrink, h = (tile.height + shrink - 1) / shrink;
                    packed[i] = new Packed(tile, Kind.ROUGH, shrink, Jpeg.encode(shrink(pixels.get(i), tile.width, tile.height, shrink), w, h, ROUGH_QUALITY));
                }
                size += 14 + packed[i].bytes.length;
            }
            if (size > ScreenStream.MAX_DATA) return null;
            var data = ByteBuffer.allocate(size);
            data.put((byte) (whole ? 1 : 0)).putShort((short) width).putShort((short) height).put((byte) packed.length);
            for (var tile : packed) {
                data.putShort((short) tile.area.x).putShort((short) tile.area.y).putShort((short) tile.area.width).putShort((short) tile.area.height);
                data.put((byte) (tile.kind == Kind.SHARP ? LOSSLESS : JPEG)).put((byte) tile.shrink).putInt(tile.bytes.length).put(tile.bytes);
            }
            return new Encoded(data.array(), System.nanoTime() - start, List.of(packed));
        } finally {
            pixels.forEach(MemoryUtil::memFree);
        }
    }

    /** Chromium's BGRA as RGBA, in place. */
    private static void rgba(ByteBuffer bgra) {
        long at = MemoryUtil.memAddress(bgra), end = at + bgra.capacity();
        for (; at < end; at += 4) {
            int pixel = MemoryUtil.memGetInt(at);
            MemoryUtil.memPutInt(at, pixel & 0xFF00FF00 | (pixel & 0xFF) << 16 | pixel >> 16 & 0xFF);
        }
    }

    /** The pixels deflated at a level from 1, quickest, to 9, or null once that passes budget bytes, which is where JPEG does better. */
    private static byte[] deflate(ByteBuffer rgba, int budget, int level) {
        var deflater = new Deflater(level);
        try {
            deflater.setInput(rgba.duplicate());
            deflater.finish();
            int length = 0;
            while (!deflater.finished()) {
                if (length == deflated.length) deflated = Arrays.copyOf(deflated, length * 2);
                length += deflater.deflate(deflated, length, deflated.length - length);
                if (length > budget) return null;
            }
            return Arrays.copyOf(deflated, length);
        } finally {
            deflater.end();
        }
    }

    /** RGBA pixels as the RGB the JPEG encoder takes, each the mean of a square of them by pixels a side. */
    private static int[] shrink(ByteBuffer rgba, int width, int height, int by) {
        int w = (width + by - 1) / by, h = (height + by - 1) / by;
        if (shrunk.length < w * h) shrunk = new int[w * h];
        long base = MemoryUtil.memAddress(rgba);
        for (int y = 0; y < h; y++) {
            int top = y * by, bottom = Math.min(height, top + by);
            for (int x = 0; x < w; x++) {
                int left = x * by, right = Math.min(width, left + by);
                int red = 0, green = 0, blue = 0;
                for (int row = top; row < bottom; row++) {
                    long at = base + ((long) row * width + left) * 4;
                    for (int column = left; column < right; column++, at += 4) {
                        int pixel = MemoryUtil.memGetInt(at);
                        red += pixel & 0xFF;
                        green += pixel >> 8 & 0xFF;
                        blue += pixel >> 16 & 0xFF;
                    }
                }
                int count = (bottom - top) * (right - left);
                shrunk[y * w + x] = red / count << 16 | green / count << 8 | blue / count;
            }
        }
        return shrunk;
    }

    /** The host asks for the next picture, or says no one watches. */
    static void receive(ScreenStream.Message message) {
        var view = ScreenViews.existing(message.screen());
        var state = view == null ? null : view.share;
        if (state == null || !state.announced) {
            // Shared from a view this client no longer has.
            if (message.op() == ScreenStream.Op.WANT) send(message.screen(), ScreenStream.Op.SHARE, new byte[] {0});
            return;
        }
        if (message.op() == ScreenStream.Op.IDLE) {
            state.wanted = state.whole = false;
            return;
        }
        if (message.op() == ScreenStream.Op.RECORD) {
            state.recording = message.on() ? state.recording + 1 : 0;
            return;
        }
        if (!state.wanted && state.sentAt != 0) state.cycle.add(0, System.nanoTime() - state.sentAt);
        state.wanted = true;
        state.whole |= message.on();
    }

    /**
     * A chunk of the page's sound as audio.js recorded it, "recording,context,start,base64". Each audio context in
     * each frame is a stream of its own, WebM that can only be joined where it starts, and goes to listeners as one of
     * a few tracks. It goes on as a track number, 1 if it starts its stream, then the bytes, and only if it belongs to
     * the recording the host asked for and the screen's sound is on. Any thread.
     */
    static void sound(ScreenView view, ScreenBrowser browser, String frame, String chunk) {
        Minecraft.getInstance().execute(() -> {
            var state = view.share;
            if (view.browser != browser || state == null || !state.announced || state.recording == 0 || ScreenAudio.muted(view)) return;
            var parts = chunk.split(",", 4);
            if (parts.length != 4 || !parts[0].equals(Integer.toString(state.recording))) return;
            byte[] bytes;
            try { bytes = java.util.Base64.getDecoder().decode(parts[3]); }
            catch (IllegalArgumentException bad) { return; }
            boolean start = parts[2].equals("1");
            int track = state.track(frame + "/" + parts[1], start);
            if (track < 0 || bytes.length == 0 || bytes.length + 2 > ScreenStream.MAX_SOUND) return;
            var data = new byte[bytes.length + 2];
            data[0] = (byte) track;
            data[1] = (byte) (start ? 1 : 0);
            System.arraycopy(bytes, 0, data, 2, bytes.length);
            send(view, ScreenStream.Op.SOUND, data);
            state.sound.add(data.length, 0);
        });
    }

    /** The view is closing: its share ends with it. */
    static void closed(ScreenView view) {
        var state = view.share;
        if (state != null && state.announced) send(view, ScreenStream.Op.SHARE, new byte[] {0});
        if (!view.sharedLink.isEmpty()) send(view, ScreenStream.Op.LINK, new byte[0]);
        view.sharedLink = "";
        release(view);
    }

    private static void release(ScreenView view) {
        var state = view.share;
        if (state == null) return;
        if (state.frame != null) MemoryUtil.memFree(state.frame);
        state.frame = null;
        view.share = null;
    }

    private static void send(ScreenView view, ScreenStream.Op op, byte[] data) {
        send(view.entry.entity(), op, data);
    }

    private static void send(UUID screen, ScreenStream.Op op, byte[] data) {
        if (Minecraft.getInstance().getConnection() != null) PacketDistributor.sendToServer(new ScreenStream.Message(screen, op, data));
    }

    static JsonObject json(ScreenView view) {
        var json = new JsonObject();
        json.addProperty("mode", mode(view).name().toLowerCase(java.util.Locale.ROOT));
        json.addProperty("link", view.sharedLink);
        json.addProperty("relay", relaySession == Minecraft.getInstance().getConnection() ? relayLevel.name().toLowerCase(java.util.Locale.ROOT) : "unknown");
        json.addProperty("level", level().name().toLowerCase(java.util.Locale.ROOT));
        json.addProperty("linkable", ScreenLink.linkable(view.url));
        var state = view.share;
        if (state == null) return json;
        json.addProperty("announced", state.announced);
        json.addProperty("frame", state.width + "x" + state.height);
        json.addProperty("wanted", state.wanted);
        json.addProperty("complete", state.complete);
        json.addProperty("changed", state.changed.size());
        json.addProperty("rough", state.rough.size());
        json.add("sent", state.sent.json());
        json.add("copied", state.copied.json());
        json.add("cycle", state.cycle.json());
        json.addProperty("sharpTiles", state.sharpTiles);
        json.addProperty("roughTiles", state.roughTiles);
        json.addProperty("fineTiles", state.fineTiles);
        return json;
    }

    static JsonObject soundJson(ScreenView view) {
        var json = new JsonObject();
        var state = view.share;
        json.addProperty("recording", state == null ? 0 : state.recording);
        if (state == null) return json;
        json.addProperty("tracks", java.util.Arrays.stream(state.tracks).filter(java.util.Objects::nonNull).count());
        json.add("sent", ScreenHearing.chunks(state.sound));
        return json;
    }
}
