package toomanyagents.screens;

import com.google.gson.JsonObject;
import io.netty.handler.codec.DecoderException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Shared screens: an owner's client sends pictures of its page to the world's host, which relays them to the players
 * watching the screen, never back to the owner. Viewers pace the stream: the host asks the owner for the next picture
 * only once every viewer has shown the last, so a slow connection gets fewer pictures rather than a queue of them. The
 * host keeps who watches and what each is owed, never the page. Sound goes the same way to the players listening, as
 * the owner's page records it: the host passes it on as it comes and keeps none. A screen shared as a link instead sends
 * only its page's address, once each time it changes, and each viewer's own game loads the page (ScreenLink). Live
 * sharing passes only through a host that relays it, within the host's level; a link always does. This is the wire
 * and the host's end, on the server thread; the owner's end is ScreenShare and a viewer's ScreenPicture, ScreenHearing
 * and ScreenLink, on their clients.
 */
public final class ScreenStream {
    /** What a message says. */
    enum Op {
        /** Owner to host: the screen is shared now, or no longer (data[0] 1 or 0). */
        SHARE,
        /** Viewer to host: it draws the screen near enough to see it, or no longer (data[0] 1 or 0). Watching asks for a whole picture. */
        WATCH,
        /** Owner to host to viewers: the page's next picture (ScreenShare.encode). data[0] bit 0 marks a whole one. */
        PICTURE,
        /** Viewer to host: it has shown the last picture. */
        TOOK,
        /** Host to owner: send the next picture, a whole one if data[0] is 1. */
        WANT,
        /** Host to owner: no one watches any more. */
        IDLE,
        /** Host to viewer: the screen is no longer shared. */
        END,
        /** Viewer to host: it wants the screen's sound, or no longer (data[0] 1 or 0). */
        LISTEN,
        /** Host to owner: record the page's sound afresh, for a listener who just came (data[0] 1), or stop (0). */
        RECORD,
        /** Owner to host to listeners: a chunk of the page's sound (ScreenShare.sound has its layout). */
        SOUND,
        /** Owner to host to viewers: the page's address, in UTF-8, while the screen is shared as a link; empty for none. */
        LINK,
        /** Host to client, of no screen: the level it relays live screens at (data[0], a Level's ordinal). On joining, and when it changes. */
        RELAY
    }

    private static final Op[] OPS = Op.values();
    /** The most a message carries; a picture that would be bigger isn't sent (ScreenShare). */
    static final int MAX_DATA = 1 << 19;
    /** The most one chunk of sound carries, the most a screen sends a second, and the most streams it has at once. */
    static final int MAX_SOUND = 32 << 10, SOUND_PER_SECOND = 64 << 10, MAX_TRACKS = 8;
    /** How near a viewer must be, in blocks. Clients draw pages live within 32. */
    static final double REACH = 48;
    /** The longest address a screen shares as a link. */
    static final int MAX_LINK = 4096;
    /** The screen a message about no screen names. */
    static final UUID NONE = new UUID(0, 0);
    /** The most screens one player may watch at once. */
    private static final int MAX_WATCHED = 16;
    /** A viewer that hasn't shown its picture by then is passed over, and gets a whole one next. */
    private static final long TIMEOUT_NANOS = 3_000_000_000L;
    /** How far ahead of its level's budget a stream may run for a moment, before the host holds its next picture back. */
    private static final long SLACK_NANOS = 1_000_000_000L;

    /**
     * How much a live screen may send: off, or the bytes of pictures a second, and about how many pixels its rough
     * pictures keep (ScreenShare). A player's Sharing quality, and a host's most for every live screen.
     */
    public enum Level {
        OFF(0, 0), LOW(80 << 10, 100_000), NORMAL(160 << 10, 150_000), HIGH(480 << 10, 300_000);
        final int rate, roughPixels;
        Level(int rate, int roughPixels) {
            this.rate = rate;
            this.roughPixels = roughPixels;
        }

        /** A sharing quality by its lowercase id, as settings keep it; Normal for anything else. */
        public static Level of(String id) {
            for (var level : values()) if (level != OFF && level.name().equalsIgnoreCase(id)) return level;
            return NORMAL;
        }
    }

    record Message(UUID screen, Op op, byte[] data) implements CustomPacketPayload {
        static final Type<Message> TYPE = new Type<>(Identifier.fromNamespaceAndPath("too_many_agents", "screen_stream"));
        static final StreamCodec<RegistryFriendlyByteBuf, Message> CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, Message::screen,
            ByteBufCodecs.VAR_INT.map(ScreenStream::op, Op::ordinal), Message::op,
            ByteBufCodecs.byteArray(MAX_DATA), Message::data,
            Message::new);

        Message(UUID screen, Op op, boolean on) { this(screen, op, new byte[] {(byte) (on ? 1 : 0)}); }

        boolean on() { return data.length > 0 && (data[0] & 1) != 0; }

        @Override public Type<Message> type() { return TYPE; }
    }

    private static Op op(int index) {
        if (index < 0 || index >= OPS.length) throw new DecoderException("Unknown screen stream message " + index);
        return OPS[index];
    }

    /** Takes what the host sends, on a client (ScreenViews). */
    static volatile Consumer<Message> toClient = message -> {};

    /**
     * The level this host relays live screens at: its operator's setting on a dedicated server; on a hosting client, its
     * own player's Sharing quality, or off while their Screen sharing is. Read on the server thread.
     */
    public static volatile Supplier<Level> relays = () -> Level.NORMAL;
    /** The level the host last told its players. */
    private static Level relaying = Level.NORMAL;

    /**
     * A screen that is shared or watched: who shares it, and its address while that is as a link; who watches it and
     * what each viewer is owed; who listens.
     */
    private static final class Stream {
        UUID owner;
        String link;
        final Map<UUID, Viewer> viewers = new HashMap<>();
        boolean asked, askedWhole;
        /** When the pictures relayed so far would have finished at the level's rate; the next is asked for no sooner. */
        long budgetAt;
        final Set<UUID> listeners = new HashSet<>();
        /** The sound passed on in the current second, which starts at soundSecond. */
        long soundSecond;
        int soundBytes;
    }

    /**
     * sentAt is when its last picture went, until it says it took it; fresh means it needs a whole one first. link is
     * the address it was last told, "" for none.
     */
    private static final class Viewer {
        boolean watching, fresh = true, shown;
        long sentAt;
        String link = "";
    }

    private static final Map<UUID, Stream> streams = new HashMap<>();

    private ScreenStream() {}

    public static void register(IEventBus modBus, String version) {
        modBus.addListener((RegisterPayloadHandlersEvent event) -> event.registrar(version).optional()
            //? if >=26.3 {
            .playBidirectional(Message.TYPE, Message.CODEC, ScreenStream::receive, ScreenStream::receive));
            //?} else
            //.playBidirectional(Message.TYPE, Message.CODEC, ScreenStream::receive));
        toomanyagents.Contained.listen(ServerTickEvent.Post.class, event -> tick(event.getServer()));
        toomanyagents.Contained.listen(PlayerEvent.PlayerLoggedInEvent.class, event -> {
            if (!(event.getEntity() instanceof ServerPlayer player)) return;
            relay(player.level().getServer());
            tellRelay(player);
        });
        toomanyagents.Contained.listen(ServerStoppedEvent.class, event -> {
            streams.clear();
            relaying = Level.NORMAL;
        });
    }

    private static void receive(Message message, IPayloadContext context) {
        if (context.flow() == PacketFlow.CLIENTBOUND) toClient.accept(message);
        else if (context.player() instanceof ServerPlayer player) onServer(player, message);
    }

    private static void onServer(ServerPlayer player, Message message) {
        UUID id = player.getUUID();
        var stream = streams.get(message.screen());
        switch (message.op()) {
            case SHARE -> {
                var screen = screen(player.level().getServer(), message.screen());
                if (screen == null || !id.equals(screen.owner())) return;
                if (message.on()) {
                    // An owner who hadn't heard that this host doesn't relay live screens hears it again.
                    if (relaying == Level.OFF) { tellRelay(player); return; }
                    if (stream == null) streams.put(message.screen(), stream = new Stream());
                    else if (stream.link != null) end(player.level().getServer(), message.screen(), stream);
                    stream.owner = id;
                    stream.asked = false;
                } else if (stream != null && id.equals(stream.owner) && stream.link == null) end(player.level().getServer(), message.screen(), stream);
            }
            case LINK -> {
                var screen = screen(player.level().getServer(), message.screen());
                if (screen == null || !id.equals(screen.owner())) return;
                String link = link(message.data());
                if (link.isEmpty()) {
                    if (stream != null && id.equals(stream.owner) && stream.link != null) end(player.level().getServer(), message.screen(), stream);
                    return;
                }
                if (stream == null) streams.put(message.screen(), stream = new Stream());
                else if (stream.owner != null && stream.link == null) end(player.level().getServer(), message.screen(), stream);
                stream.owner = id;
                stream.link = link;
                for (var entry : stream.viewers.entrySet()) tellLink(player.level().getServer(), message.screen(), entry.getKey(), entry.getValue(), link);
            }
            case WATCH -> {
                var viewer = stream == null ? null : stream.viewers.get(id);
                if (!message.on()) {
                    if (viewer != null) { viewer.watching = false; viewer.sentAt = 0; }
                    return;
                }
                var screen = screen(player.level().getServer(), message.screen());
                if (screen == null || id.equals(screen.owner()) || !near(player, screen, REACH)) return;
                // Only the screens it watches now count, not those it looked at earlier and is still told about.
                if ((viewer == null || !viewer.watching) && streams.values().stream().filter(other -> {
                    var watched = other.viewers.get(id);
                    return watched != null && watched.watching;
                }).count() >= MAX_WATCHED) return;
                if (viewer == null) {
                    if (stream == null) streams.put(message.screen(), stream = new Stream());
                    stream.viewers.put(id, viewer = new Viewer());
                }
                viewer.watching = viewer.fresh = true;
                viewer.sentAt = 0;
                // A viewer coming back may have forgotten the address, so it hears it again.
                if (stream.link != null) {
                    viewer.link = "";
                    tellLink(player.level().getServer(), message.screen(), id, viewer, stream.link);
                }
            }
            case PICTURE -> {
                // Only a picture the host asked its owner for: nothing queues here.
                if (stream == null || !id.equals(stream.owner) || !stream.asked || relaying == Level.OFF) return;
                stream.asked = false;
                boolean whole = message.on();
                long now = System.nanoTime();
                // Counted here, so an owner that ignores the level still gets no more than it.
                stream.budgetAt = Math.max(stream.budgetAt, now - SLACK_NANOS) + message.data().length * 1_000_000_000L / relaying.rate;
                for (var entry : stream.viewers.entrySet()) {
                    var viewer = entry.getValue();
                    var to = player.level().getServer().getPlayerList().getPlayer(entry.getKey());
                    if (!viewer.watching || viewer.fresh && !whole || to == null) continue;
                    PacketDistributor.sendToPlayer(to, message);
                    viewer.fresh = false;
                    viewer.shown = true;
                    viewer.sentAt = now;
                }
            }
            case TOOK -> {
                var viewer = stream == null ? null : stream.viewers.get(id);
                if (viewer != null) viewer.sentAt = 0;
            }
            case LISTEN -> {
                if (!message.on()) {
                    if (stream != null && stream.listeners.remove(id)) quiet(player.level().getServer(), message.screen(), stream);
                    return;
                }
                var screen = screen(player.level().getServer(), message.screen());
                if (stream == null || stream.owner == null || stream.link != null || screen == null || id.equals(stream.owner) || !near(player, screen, REACH)) return;
                if (stream.listeners.contains(id) || streams.values().stream().filter(other -> other.listeners.contains(id)).count() >= MAX_WATCHED) return;
                stream.listeners.add(id);
                // A recording can only be joined from its start, so a new listener starts it again for everyone.
                var owner = player.level().getServer().getPlayerList().getPlayer(stream.owner);
                if (owner != null) PacketDistributor.sendToPlayer(owner, new Message(message.screen(), Op.RECORD, true));
            }
            case SOUND -> {
                if (stream == null || !id.equals(stream.owner) || stream.listeners.isEmpty() || message.data().length < 3 || message.data().length > MAX_SOUND) return;
                // An owner sending more than any recording needs only loses what goes over.
                long second = System.nanoTime() / 1_000_000_000L;
                if (second != stream.soundSecond) {
                    stream.soundSecond = second;
                    stream.soundBytes = 0;
                }
                if ((stream.soundBytes += message.data().length) > SOUND_PER_SECOND) return;
                for (var listener : stream.listeners) {
                    var to = player.level().getServer().getPlayerList().getPlayer(listener);
                    if (to != null) PacketDistributor.sendToPlayer(to, message);
                }
            }
            default -> {}
        }
    }

    /**
     * Each tick, asks owners for the next picture once their viewers have shown the last, and tells them when no one
     * watches. Once a second, drops viewers and listeners who left and shares whose owner or screen is gone.
     */
    private static void tick(MinecraftServer server) {
        if (server.getTickCount() % 20 == 0) relay(server);
        if (streams.isEmpty()) return;
        long now = System.nanoTime();
        boolean check = server.getTickCount() % 20 == 0;
        for (var iterator = streams.entrySet().iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            var stream = entry.getValue();
            if (check) {
                var screen = screen(server, entry.getKey());
                stream.viewers.entrySet().removeIf(viewer -> {
                    var player = server.getPlayerList().getPlayer(viewer.getKey());
                    // A little past REACH, so a viewer keeps hearing about a picture it may still show.
                    return player == null || screen == null || !near(player, screen, REACH + 4);
                });
                if (stream.listeners.removeIf(listener -> {
                    var player = server.getPlayerList().getPlayer(listener);
                    return player == null || screen == null || !near(player, screen, REACH + 4);
                })) quiet(server, entry.getKey(), stream);
                if (stream.owner != null && (screen == null || !stream.owner.equals(screen.owner()) || server.getPlayerList().getPlayer(stream.owner) == null))
                    end(server, entry.getKey(), stream);
            }
            if (stream.owner == null) {
                if (stream.viewers.isEmpty()) iterator.remove();
                continue;
            }
            if (stream.link != null) continue;
            boolean watched = false, waiting = false, fresh = false;
            for (var viewer : stream.viewers.values()) {
                if (!viewer.watching) continue;
                if (viewer.sentAt != 0 && now - viewer.sentAt > TIMEOUT_NANOS) {
                    viewer.sentAt = 0;
                    viewer.fresh = true;
                }
                watched = true;
                waiting |= viewer.sentAt != 0;
                fresh |= viewer.fresh;
            }
            var owner = server.getPlayerList().getPlayer(stream.owner);
            if (owner == null) continue;
            if (!watched) {
                if (stream.asked) PacketDistributor.sendToPlayer(owner, new Message(entry.getKey(), Op.IDLE, false));
                stream.asked = false;
            } else if (!waiting && (!stream.asked || fresh && !stream.askedWhole) && now >= stream.budgetAt) {
                PacketDistributor.sendToPlayer(owner, new Message(entry.getKey(), Op.WANT, fresh));
                stream.asked = true;
                stream.askedWhole = fresh;
            }
        }
    }

    /** Tells a shared screen's owner to stop recording once no one listens. */
    private static void quiet(MinecraftServer server, UUID screen, Stream stream) {
        var owner = stream.owner == null || !stream.listeners.isEmpty() ? null : server.getPlayerList().getPlayer(stream.owner);
        if (owner != null) PacketDistributor.sendToPlayer(owner, new Message(screen, Op.RECORD, false));
    }

    /**
     * Stops a share: its viewers drop the picture, and need a whole one if it is shared again, or drop the page shared
     * as a link. Its listeners stop hearing it, and ask again once they see it shared.
     */
    private static void end(MinecraftServer server, UUID screen, Stream stream) {
        stream.owner = null;
        stream.link = null;
        stream.asked = false;
        stream.listeners.clear();
        for (var entry : stream.viewers.entrySet()) {
            var viewer = entry.getValue();
            var to = server.getPlayerList().getPlayer(entry.getKey());
            if (viewer.shown && to != null) PacketDistributor.sendToPlayer(to, new Message(screen, Op.END, false));
            viewer.shown = false;
            viewer.fresh = true;
            viewer.sentAt = 0;
            tellLink(server, screen, entry.getKey(), viewer, "");
        }
    }

    /** Tells a viewer the address a screen is shared by, or that it is no longer, unless it already knows. */
    private static void tellLink(MinecraftServer server, UUID screen, UUID id, Viewer viewer, String link) {
        var to = server.getPlayerList().getPlayer(id);
        if (to == null || link.equals(viewer.link)) return;
        viewer.link = link;
        PacketDistributor.sendToPlayer(to, new Message(screen, Op.LINK, link.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * An address as a screen may be shared by: http or https, with no spaces or control characters, and not too long.
     * Blank for anything else.
     */
    static String link(byte[] data) {
        if (data.length > MAX_LINK) return "";
        String url = new String(data, StandardCharsets.UTF_8);
        boolean web = url.regionMatches(true, 0, "http://", 0, 7) || url.regionMatches(true, 0, "https://", 0, 8);
        return web && url.chars().noneMatch(c -> c <= ' ' || c == 0x7F || c == 0xFFFD) ? url : "";
    }

    /** Follows the relay level: ends live shares once it turns off, and tells every player when it changes. */
    private static void relay(MinecraftServer server) {
        var now = relays.get();
        if (now == relaying) return;
        relaying = now;
        if (now == Level.OFF) for (var entry : streams.entrySet())
            if (entry.getValue().owner != null && entry.getValue().link == null) end(server, entry.getKey(), entry.getValue());
        for (var player : server.getPlayerList().getPlayers()) tellRelay(player);
    }

    private static void tellRelay(ServerPlayer player) {
        if (player.connection.hasChannel(Message.TYPE)) PacketDistributor.sendToPlayer(player, new Message(NONE, Op.RELAY, new byte[] {(byte) relaying.ordinal()}));
    }

    private static ScreenEntity screen(MinecraftServer server, UUID id) {
        for (var level : server.getAllLevels()) if (level.getEntity(id) instanceof ScreenEntity screen && !screen.isRemoved()) return screen;
        return null;
    }

    private static boolean near(ServerPlayer player, ScreenEntity screen, double distance) {
        return player.level() == screen.level() && screen.getBoundingBox().distanceToSqr(player.getEyePosition()) <= distance * distance;
    }

    /** Frames, bytes and time spent over the last few seconds, for diagnostics. Its owner's thread only. */
    static final class Meter {
        private static final long WINDOW_NANOS = 3_000_000_000L;
        private final ArrayDeque<long[]> samples = new ArrayDeque<>();
        long frames, bytes, lastSize, lastNanos;

        void add(long size, long nanos) {
            long now = System.nanoTime();
            lastSize = size;
            lastNanos = nanos;
            samples.add(new long[] {now, size, nanos});
            frames++;
            bytes += size;
            trim(now);
        }

        private void trim(long now) {
            while (!samples.isEmpty() && now - samples.peekFirst()[0] > WINDOW_NANOS) samples.removeFirst();
        }

        JsonObject json() {
            trim(System.nanoTime());
            double seconds = WINDOW_NANOS / 1e9;
            long size = 0, nanos = 0, most = 0;
            for (var sample : samples) {
                size += sample[1];
                nanos += sample[2];
                most = Math.max(most, sample[2]);
            }
            var json = new JsonObject();
            json.addProperty("fps", Math.round(samples.size() / seconds * 10) / 10.0);
            json.addProperty("bytesPerSecond", Math.round(size / seconds));
            json.addProperty("meanMs", samples.isEmpty() ? 0 : Math.round(nanos / 1e4 / samples.size()) / 100.0);
            json.addProperty("maxMs", Math.round(most / 1e4) / 100.0);
            json.addProperty("lastBytes", lastSize);
            json.addProperty("lastMs", Math.round(lastNanos / 1e4) / 100.0);
            json.addProperty("frames", frames);
            json.addProperty("bytes", bytes);
            return json;
        }
    }
}
