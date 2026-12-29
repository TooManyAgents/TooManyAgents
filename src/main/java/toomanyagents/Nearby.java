package toomanyagents;

import com.mojang.logging.LogUtils;
import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusDecoder;
import io.github.jaredmdobson.concentus.OpusEncoder;
import io.github.jaredmdobson.concentus.OpusException;
import io.github.jaredmdobson.concentus.OpusSignal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.ModList;
//? if >=26.3
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
//? if <26.3
//import net.neoforged.neoforge.network.PacketDistributor;
import toomanyagents.audio.VoiceAudio;

/**
 * The other players of the world, by voice: yours, sent to those near you, and theirs and their agents', played from
 * where they stand. Voices go through the world's host (see {@link VoiceRelay}), compressed with Opus on a thread of their own.
 */
final class Nearby {
    /** Another player you hear now or heard a moment ago. */
    record Talker(UUID player, String name, float loud, boolean silenced) {}

    private static final int FRAME = VoiceAudio.RATE / 50, FRAME_BYTES = FRAME * 2, BITRATE = 32_000;
    // An agent's voice is sent from this loud until it has been quieter for this long, with the few frames before it started.
    // Yours comes only while you speak.
    static final float SPEAKING = 0.22F;
    private static final int TRAILING = 25, LEADING = 4;
    // Someone counts as talking this long after they were last heard, and a voice is let go once it has been quiet this long.
    private static final long TALKING_MS = 700, GONE_MS = 60_000;
    // Voices are compressed, sent and taken apart here, off the audio and network threads.
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("Too Many Agents nearby voices").factory());

    private final VoiceAudio audio;
    private final Map<UUID, Heard> heard = new ConcurrentHashMap<>();
    private final Set<UUID> silenced = new HashSet<>();
    private final Outgoing mine = new Outgoing(), agents = new Outgoing();
    private volatile boolean available;
    private boolean near, audible;
    // How many blocks away a voice has faded to nothing in this world, or infinite. The client thread's.
    private static double silent = AgentRules.VOICE_DISTANCE.fallback();

    /** Someone's voice as it arrives. */
    private static final class Heard {
        final VoiceAudio.Speaker speaker;
        // The worker's.
        OpusDecoder decoder;
        volatile long arrivedAt = System.currentTimeMillis();
        // The client thread's: when they were last loud enough to count as talking, and since when they have been.
        long loudAt, since;
        final float[] levels = new float[Calls.BARS];

        Heard(VoiceAudio.Speaker speaker) { this.speaker = speaker; }
        boolean talking(long now) { return now - loudAt < TALKING_MS; }
    }

    /** A voice as it is sent. The worker's. */
    private static final class Outgoing {
        private OpusEncoder encoder;
        private final byte[] packet = new byte[VoiceRelay.MOST_BYTES];
        private final ArrayDeque<byte[]> before = new ArrayDeque<>();
        private int trailing;
        // The first half of an agent's frame, which comes 10 ms at a time, and whose voice it is.
        private byte[] half;
        private UUID whose;

        /** Sends 20 ms of a voice, unless it is silent. */
        void sendSound(UUID who, byte[] pcm) {
            if (VoiceAudio.level(pcm, pcm.length) >= SPEAKING) trailing = TRAILING;
            else if (trailing > 0) trailing--;
            before.add(pcm);
            if (trailing == 0) {
                while (before.size() > LEADING) before.remove();
                return;
            }
            while (!before.isEmpty()) send(who, before.remove());
        }

        /** Sends 20 ms of a voice. */
        void send(UUID who, byte[] pcm) {
            try {
                if (encoder == null) {
                    encoder = new OpusEncoder(VoiceAudio.RATE, 1, OpusApplication.OPUS_APPLICATION_VOIP);
                    encoder.setBitrate(BITRATE);
                    encoder.setSignalType(OpusSignal.OPUS_SIGNAL_VOICE);
                    encoder.setComplexity(5);
                }
                toHost(new VoiceRelay.Frame(who, Arrays.copyOf(packet, encoder.encode(pcm, 0, FRAME, packet, 0, packet.length))));
            } catch (OpusException failure) { Contained.report("sending a voice", failure); }
        }

        void sendHalf(UUID who, byte[] pcm) {
            // Another agent's starts afresh.
            if (!who.equals(whose)) { whose = who; half = null; before.clear(); trailing = 0; }
            if (half == null) { half = pcm; return; }
            var whole = Arrays.copyOf(half, FRAME_BYTES);
            System.arraycopy(pcm, 0, whole, half.length, pcm.length);
            half = null;
            sendSound(who, whole);
        }
    }

    Nearby(VoiceAudio audio) {
        this.audio = audio;
        VoiceRelay.fromHost = frame -> { if (available) WORKER.execute(() -> arrived(frame)); };
    }

    private static void toHost(VoiceRelay.Frame frame) {
        // The connection can close at any time.
        try { /*? if >=26.3 {*/ClientPacketDistributor/*?} else {*//*PacketDistributor*//*?}*/.sendToServer(frame); }
        catch (RuntimeException closed) { LogUtils.getLogger().debug("A voice wasn't sent", closed); }
    }

    /** Another mod has the players' voices. */
    static boolean replaced() { return ModList.get().isLoaded("voicechat"); }

    /** Whether there are other players here to talk with. */
    boolean available() { return available; }

    /** Whether any of them is near enough to hear you. */
    boolean near() { return near; }

    /** Whether anyone heard lately, a player or an agent, is near enough for you to hear. */
    boolean audible() { return audible; }

    /** 20 ms of your voice, for the players around you. Any thread. */
    void speak(UUID you, byte[] pcm) { WORKER.execute(() -> mine.send(you, pcm)); }

    /** 10 ms of your agent's voice, for the players around it. Any thread. */
    void speakAs(UUID body, byte[] pcm) { if (available) WORKER.execute(() -> agents.sendHalf(body, pcm)); }

    private void arrived(VoiceRelay.Frame frame) {
        var from = heard.computeIfAbsent(frame.who(), who -> new Heard(audio.liveSpeaker()));
        from.arrivedAt = System.currentTimeMillis();
        try {
            if (from.decoder == null) from.decoder = new OpusDecoder(VoiceAudio.RATE, 1);
            var pcm = new byte[FRAME_BYTES];
            int samples = from.decoder.decode(frame.opus(), 0, frame.opus().length, pcm, 0, FRAME, false);
            from.speaker.play(samples == FRAME ? pcm : Arrays.copyOf(pcm, samples * 2));
        // The decoder also asserts what a malformed frame can break.
        } catch (OpusException | RuntimeException | AssertionError malformed) { LogUtils.getLogger().debug("A voice couldn't be read", malformed); }
    }

    /** Each client tick in a world: who is here, and where their voices come from. */
    void tick(Minecraft client) {
        var you = client.player;
        var rules = JsonState.obj(TooManyAgentsClient.worldInfo(), "rules");
        String rule = AgentRules.VOICE_DISTANCE.name();
        silent = AgentRules.voiceReach(rules.has(rule) ? rules.get(rule).getAsInt() : AgentRules.VOICE_DISTANCE.fallback());
        // Anyone in the world counts, since going through a portal leaves you alone with nobody for a moment.
        var connection = client.getConnection();
        available = connection != null && connection.getOnlinePlayers().size() > 1 && TooManyAgentsClientSettings.get().playerVoices()
            && connection.hasChannel(VoiceRelay.Frame.TYPE);
        near = available && (everywhere() || client.level.players().stream().anyMatch(player -> player != you && reaches(player.distanceTo(you))));
        if (!available) { clear(); return; }
        long now = System.currentTimeMillis();
        audible = false;
        for (var entry : heard.entrySet()) {
            var voice = entry.getValue();
            if (now - voice.arrivedAt > GONE_MS) { heard.remove(entry.getKey(), voice); voice.speaker.close(); continue; }
            Entity from = client.level.getEntities().get(entry.getKey());
            place(voice.speaker, from);
            double distance = distance(from, you);
            boolean reaches = reaches(distance);
            audible |= reaches;
            voice.speaker.gain(!reaches || silenced.contains(entry.getKey()) ? 0 : loudness(distance));
            float level = reaches ? voice.speaker.level() : 0;
            Calls.shift(voice.levels, level);
            if (level < SPEAKING) continue;
            if (!voice.talking(now)) voice.since = now;
            voice.loudAt = now;
        }
    }

    /** Whether voices are heard wherever they come from, at full volume. */
    static boolean everywhere() { return Double.isInfinite(silent); }

    /** Whether voices carry this far, for a player or an agent, either way. */
    static boolean reaches(double distance) { return distance < silent; }

    /** How far away this is, or as far as can be when it isn't in sight. */
    static double distance(Entity from, Player you) { return from == null ? Double.MAX_VALUE : from.distanceTo(you); }

    /** Puts a voice at the mouth of whoever speaks, or right by your ears where the player wants no 3D audio. */
    static void place(VoiceAudio.Speaker speaker, Entity from) {
        // From anywhere, it can be someone whose place isn't known.
        if (!TooManyAgentsClientSettings.get().voices3d() || everywhere() && from == null) speaker.centre();
        else if (from != null) { var mouth = from.getEyePosition(); speaker.at(mouth.x, mouth.y, mouth.z); }
    }

    // Voices arrive about as loud as Minecraft's music and mobs, which would drown them out.
    private static final float OVER_THE_GAME = 2;

    /** How loud a voice is this many blocks away: full for the first sixth of its reach, then fading, or full all the way without 3D audio. By the player's own volume for voices. */
    static float loudness(double distance) {
        double fades = !reaches(distance) ? 0 : everywhere() || !TooManyAgentsClientSettings.get().voices3d() ? 1 : Math.clamp((silent - distance) / (silent * 5 / 6), 0, 1);
        return (float) (fades * OVER_THE_GAME * TooManyAgentsClientSettings.get().callVolume() / 100.0);
    }

    /** The players talking near you, the first to start first, and for a while those you silenced, so that you can hear them again. */
    List<Talker> talking() {
        long now = System.currentTimeMillis();
        var talking = new ArrayList<Map.Entry<UUID, Heard>>();
        for (var entry : heard.entrySet()) if (entry.getValue().talking(now) || silenced.contains(entry.getKey())) talking.add(entry);
        talking.sort(Comparator.comparingLong(entry -> entry.getValue().since));
        var players = Minecraft.getInstance().getConnection();
        var talkers = new ArrayList<Talker>();
        for (var entry : talking) if (players != null && players.getPlayerInfo(entry.getKey()) instanceof net.minecraft.client.multiplayer.PlayerInfo player)
            talkers.add(new Talker(entry.getKey(), player.getProfile()./*? if >=1.21.9 {*/name/*?} else {*//*getName*//*?}*/(), entry.getValue().levels[Calls.BARS - 1], silenced.contains(entry.getKey())));
        return talkers;
    }

    /** The latest levels, oldest first, of every player and agent whose voice reaches you now. */
    void levels(Map<UUID, float[]> into) {
        long now = System.currentTimeMillis();
        heard.forEach((who, voice) -> { if (voice.talking(now) && !silenced.contains(who)) into.put(who, voice.levels); });
    }

    /** You stop hearing this player, or hear them again. */
    void silence(UUID player) { if (!silenced.remove(player)) silenced.add(player); }

    /** Lets every voice go. */
    void clear() {
        available = near = audible = false;
        // One by one, since another can arrive meanwhile.
        for (var who : heard.keySet()) if (heard.remove(who) instanceof Heard voice) voice.speaker.close();
    }
}
