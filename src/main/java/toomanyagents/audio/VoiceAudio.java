package toomanyagents.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.TargetDataLine;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.ALUtil;
import org.lwjgl.openal.EXTDisconnect;
import org.lwjgl.openal.EXTSourceRadius;
import org.lwjgl.openal.EXTThreadLocalContext;
import org.lwjgl.openal.EnumerateAllExt;
import org.lwjgl.openal.SOFTHRTF;
import org.lwjgl.openal.SOFTLoopback;
import org.lwjgl.openal.SOFTOutputLimiter;
import org.lwjgl.system.MemoryUtil;

/**
 * Live voices in the world: the player's microphone going out, and each speaker's voice played from where they stand.
 * It knows nothing of who is talking. Whoever does, such as a call with an agent, opens a {@link Speaker} and takes
 * the microphone.
 *
 * One thread owns the microphone, the echo canceller and an OpenAL device of its own, apart from the game's sounds, as
 * proximity voice mods do: the game reloading its sound engine never touches a voice. The thread runs only while
 * someone asked for it. Everything is PCM, 16-bit mono at 48 kHz, worked in 10 ms frames. What can keep a thread
 * waiting, opening and closing the microphone and looking up the system's devices, other threads do for it.
 */
public final class VoiceAudio {
    public static final int RATE = 48_000;
    /** A frame's samples and bytes. */
    static final int FRAME = RATE / 100, FRAME_BYTES = FRAME * 2;
    private static final long TICK = 10_000_000;
    // How many frames of a voice wait before it starts, to ride out uneven arrival, and how long its last frames wait
    // for more before they play anyway.
    private static final int PREBUFFER = 4;
    // The same for a player's voice, which comes over a network, and the most of it kept waiting: more than that means it
    // fell behind, and it skips to what is being said now.
    private static final int LIVE_PREBUFFER = 8, LIVE_MOST = 40;
    private static final long TAIL_MS = 60;
    // A source stays this many frames ahead of the device, and is fed for this long after its voice's last frame.
    private static final int LEAD = 3;
    // A source this many frames further behind than it starts has fallen behind, as after a stall, and is given no more
    // until it has caught up. Well over a device's period, which can be several frames, so playing steadily never drops one.
    private static final int BEHIND = 8;
    private static final long FEED_MS = 400;
    private static final byte[] SILENCE = new byte[FRAME_BYTES];
    /** The loudness of silence, for the microphone's meter. */
    private static final float QUIET = -100;
    // A voice louder than this, about -44 dB, can be heard.
    private static final float AUDIBLE = 0.35F;
    // Stands for OpenAL Soft's loopback device, which renders to memory, where a device's name goes.
    private static final String LOOPBACK = "\u0000loopback";
    private static final AudioFormat FORMAT = new AudioFormat(RATE, 16, 1, true, false);
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    // Opens and closes microphones, which can take a while.
    private static final ExecutorService MICROPHONES = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("Too Many Agents microphone").factory());
    private static final VoiceAudio INSTANCE = new VoiceAudio();

    /** Takes the player's voice, echo removed, 20 ms at a time, while they speak or hold the key to. Called on the audio thread, so it must not wait. */
    public interface Microphone { void heard(byte[] pcm); }

    /** Where the player's head is and how it is turned, the device and volume voices play on, as the game has them. */
    public record Ears(float x, float y, float z, float lookX, float lookY, float lookZ, float upX, float upY, float upZ,
                       float volume, String device, boolean directional) {}

    private final List<Speaker> speakers = new CopyOnWriteArrayList<>();
    private volatile Microphone microphone, recorder;
    private volatile Ears ears = new Ears(0, 0, 0, 0, 0, -1, 0, 1, 0, 1, "", false);
    // Whether anyone asked for voices, the thread doing the work now, and the latest one: it finishes closing before a
    // new one opens anything.
    private volatile boolean voices, listening;
    private volatile Thread worker;
    private Thread latest;
    // The thread failed. What failed once would again, so it stays off.
    private volatile boolean broken;
    private volatile float micLevel, micDecibels = QUIET;
    private volatile boolean speaking;
    private volatile String micProblem = "";
    private volatile boolean cancelling, playing;
    private volatile long soundedAt;
    // A WAV to play in as the microphone, or REAL to go back to the microphone itself.
    private static final Path REAL = Path.of("");
    private volatile Path testClip;
    private volatile boolean testSilent;
    private final java.util.concurrent.ConcurrentLinkedQueue<Speaker> gone = new java.util.concurrent.ConcurrentLinkedQueue<>();

    private VoiceAudio() {}

    public static VoiceAudio get() { return INSTANCE; }

    /** Opens the speakers, or closes them and the microphone. Closed, nothing here runs. */
    public synchronized void run(boolean on) {
        voices = on;
        start();
    }

    private synchronized void start() {
        if (!voices && recorder == null || broken || worker != null) return;
        var before = latest;
        worker = latest = Thread.ofPlatform().daemon().name("Too Many Agents voices").unstarted(() -> work(before));
        worker.start();
    }

    public boolean running() { return voices; }

    /** Opens the microphone while voices run, or closes it. */
    public void listen(boolean on) { listening = on; }

    /**
     * Gives everything the microphone hears, echo removed, to someone, 10 ms at a time, and opens it for as long as that
     * takes, whoever else hears it; null ends it. Called on the audio thread, so it must not wait.
     */
    public void record(Microphone to) {
        recorder = to;
        start();
    }

    /** A new voice, silent until it is given something to play. */
    public Speaker speaker() { return add(new Speaker(PREBUFFER, Integer.MAX_VALUE)); }

    /** A new voice that is being spoken now, far away: it waits out uneven arrival, and never falls far behind. */
    public Speaker liveSpeaker() { return add(new Speaker(LIVE_PREBUFFER, LIVE_MOST)); }

    private Speaker add(Speaker speaker) {
        speakers.add(speaker);
        return speaker;
    }

    /** Who hears the player. Set once, before any voice runs. */
    public void microphone(Microphone to) { microphone = to; }

    public void ears(Ears now) { ears = now; }

    /** The player's loudness right now, 0 to 1, whether or not anyone hears it. */
    public float micLevel() { return micLevel; }

    /** How loud the microphone itself is, in decibels, before anything is taken out of its sound. */
    public float micDecibels() { return micDecibels; }

    /** Whether the microphone's sound is being passed on: the player speaks, or holds the key to. */
    public boolean speaking() { return speaking; }

    /** Why the microphone gives nothing, as the player reads it, or empty. */
    public String micProblem() { return MicrophoneAccess.problem().isEmpty() ? micProblem : MicrophoneAccess.BLOCKED; }

    /** Why echo can't be cancelled though its library is downloaded, as the player reads it, or empty. */
    public String echoProblem() { return EchoCanceller.broken() ? EchoLibrary.CANT_RUN : ""; }

    /** Whether echo is being cancelled. Without it, an open microphone hears the speakers. */
    public boolean cancelling() { return cancelling; }

    /** Whether voices have a device to play on. */
    public boolean playing() { return playing; }

    /** Whether any voice was audible within the last few hundred milliseconds. */
    public boolean sounding() { return System.currentTimeMillis() - soundedAt < 350; }

    /** Development: the microphone is this WAV, played once from now, then silence; null for the real one. */
    public void testClip(Path wav) { testClip = wav == null ? REAL : wav; }

    /**
     * Development: voices play at full volume into an OpenAL device that renders to memory instead of speakers, so a test
     * makes no sound. The real microphone is never opened.
     */
    public void testSilent(boolean silent) { testSilent = silent; }

    /** One voice in the world. Any thread gives it audio and says where it is; the audio thread plays it. */
    public final class Speaker {
        private final ArrayDeque<byte[]> arrived = new ArrayDeque<>();
        // How far into the first arrived piece playback is, the bytes waiting, and when the last ones came.
        private int offset, waiting;
        private long arrivedAt;
        private volatile boolean flush, closed;
        private volatile float x, y, z, gain = 1, level;
        private volatile boolean centred;
        // The audio thread's: its OpenAL source, whether it is past its prebuffer, and until when the source is kept fed.
        private int source;
        private boolean started;
        private long feedUntil;
        // How many frames wait before it starts, and the most that wait.
        private final int prebuffer, most;
        private volatile Microphone tap;

        private Speaker(int prebuffer, int most) { this.prebuffer = prebuffer; this.most = most; }

        /** Also gives what plays to someone, 10 ms at a time as it plays. Called on the audio thread, so it must not wait. */
        public void tap(Microphone to) { tap = to; }

        /** More of the voice, any length. */
        public void play(byte[] pcm) {
            if (closed || broken || pcm.length == 0) return;
            synchronized (arrived) {
                arrived.add(pcm);
                waiting += pcm.length;
                arrivedAt = System.currentTimeMillis();
                if (waiting / FRAME_BYTES > most) while (waiting / FRAME_BYTES > prebuffer) {
                    waiting -= arrived.remove().length - offset;
                    offset = 0;
                }
            }
        }

        /** Drops what hasn't played yet: the voice was cut off. */
        public void flush() {
            synchronized (arrived) { arrived.clear(); offset = waiting = 0; }
            flush = true;
        }

        public void at(double x, double y, double z) { this.x = (float) x; this.y = (float) y; this.z = (float) z; centred = false; }

        /** Heard from no direction. */
        public void centre() { x = y = z = 0; centred = true; }

        /** What its sound is multiplied by here: its distance and the player's volume for it. */
        public void gain(float gain) { this.gain = gain; }

        /** Its loudness right now, 0 to 1. */
        public float level() { return level; }

        public void close() {
            closed = true;
            if (speakers.remove(this)) gone.add(this);
        }

        /** The next frame, or false when there isn't one to play yet. */
        private boolean next(byte[] frame) {
            synchronized (arrived) {
                if (!started) {
                    boolean tail = waiting > 0 && System.currentTimeMillis() - arrivedAt > TAIL_MS;
                    if (waiting < prebuffer * FRAME_BYTES && !tail) return false;
                    started = true;
                }
                if (waiting == 0) { started = false; return false; }
                int filled = 0;
                while (filled < frame.length && !arrived.isEmpty()) {
                    byte[] piece = arrived.peek();
                    int count = Math.min(frame.length - filled, piece.length - offset);
                    System.arraycopy(piece, offset, frame, filled, count);
                    filled += count;
                    offset += count;
                    if (offset == piece.length) { arrived.remove(); offset = 0; }
                }
                waiting -= filled;
                // The voice's last frame, part silence.
                Arrays.fill(frame, filled, frame.length, (byte) 0);
                return true;
            }
        }
    }

    // The audio thread from here on.

    // Where voices are mixed: the speakers or, in a test, memory. The device named, the system's default when it opened,
    // and whether the default plays in place of one named that didn't open, which has been seen gone since.
    private long device, context;
    private String opened, speakersDefault;
    private boolean standsIn, namedGone;
    private boolean directional, rendering;
    private final ByteBuffer rendered = MemoryUtil.memAlloc(FRAME_BYTES * 2);
    private final float[] orientation = new float[6];
    private long checkedAt;
    private final ArrayDeque<Integer> spare = new ArrayDeque<>();
    private final ByteBuffer queued = MemoryUtil.memAlloc(FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    // The system's default device and every device there is, as the device thread last found them.
    private volatile String defaultNow;
    private volatile List<String> devicesNow = List.of();
    // The microphone in use, and one the microphone thread opened for this thread to take.
    private TargetDataLine line;
    private final AtomicReference<TargetDataLine> lineOpened = new AtomicReference<>();
    private volatile boolean micOpening;
    private long micTriedAt, micHeardAt;
    // The microphone was asked for since it was last closed.
    private boolean micWanted;
    // The one the player had chosen as it was last opened.
    private String micChosen = "";
    private EchoCanceller canceller;
    private ClipReader clip;
    private final byte[] voice = new byte[FRAME_BYTES], played = new byte[FRAME_BYTES], heard = new byte[FRAME_BYTES], sent = new byte[FRAME_BYTES * 2];
    private final int[] mix = new int[FRAME];
    private int sentFilled;
    private float sentDecibels = QUIET;
    // What it tells voices by is large, so it waits for the first open microphone.
    private VoiceGate gate;

    private void work(Thread before) {
        Thread devices = null;
        boolean failed = false;
        try {
            if (before != null) before.join();
            devices = Thread.ofPlatform().daemon().name("Too Many Agents audio devices").start(this::watchDevices);
            long next = System.nanoTime();
            while (needed()) {
                long now = System.nanoTime();
                // Behind by more than a moment, such as after the computer slept: start again from now.
                if (now - next > 50 * TICK) next = now;
                while (next <= now) { tick(); next += TICK; }
                LockSupport.parkNanos(next - System.nanoTime());
            }
        } catch (InterruptedException stopped) {
            // Nothing was opened yet.
        } catch (RuntimeException | LinkageError failure) {
            LOG.error("Voices stopped", failure);
            failed = true;
        } finally {
            if (devices != null) devices.interrupt();
            // Each close runs whatever the one before did, and the thread is let go whatever they do.
            try {
                quietly(this::hangUp);
                quietly(this::closeSpeakers);
                if (failed) { broken = true; micProblem = "Sound stopped, restart the game"; }
            } finally {
                synchronized (this) { if (worker == Thread.currentThread()) worker = null; }
            }
        }
    }

    private static void quietly(Runnable close) {
        try { close.run(); }
        catch (RuntimeException | LinkageError failure) { LOG.warn("Could not close a voice device", failure); }
    }

    /** Whether voices are still wanted. If not, this thread is done. */
    private synchronized boolean needed() {
        if (voices || recorder != null) return true;
        worker = null;
        return false;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        // A recording alone needs no speakers.
        if (voices) speak(now);
        else closeSpeakers();
        listen(now);
    }

    /** Plays the voices, and keeps what plays for taking out of the microphone. */
    private void speak(long now) {
        var ears = this.ears;
        boolean silent = testSilent;
        if (opened == null) lookUpDevices();
        // A test hears voices at full volume, in memory.
        open(silent ? LOOPBACK : ears.device(), ears.directional(), now);
        play(ears, silent ? 1 : ears.volume(), now);
        if (canceller != null) canceller.played(played);
        // Its download may finish mid-call.
        else if (!EchoCanceller.broken() && EchoLibrary.state() == EchoLibrary.State.READY) canceller = EchoCanceller.open();
        cancelling = canceller != null;
    }

    /** Closes everything but the speakers, as the thread ends. */
    private void hangUp() {
        cancelling = false;
        closeMicrophone();
        micTriedAt = 0;
        micProblem = "";
        clip = null;
        if (canceller != null) canceller.close();
        canceller = null;
    }

    /**
     * Opens the device voices play on, when it changed or went away. One that won't open is tried again every couple of
     * seconds, not every frame.
     */
    private void open(String named, boolean directional, long now) {
        boolean check = now - checkedAt > 2000;
        if (check) checkedAt = now;
        if (!named.equals(opened) || directional != this.directional || check && (device == 0 || stale())) openSpeakers(named, directional);
    }

    /** Plays each voice's next frame from where it stands, and keeps for the echo canceller what the speakers are given. */
    private void play(Ears ears, float volume, long now) {
        Arrays.fill(mix, 0);
        boolean playing = this.playing = device != 0;
        for (var closed = gone.poll(); closed != null; closed = gone.poll())
            if (playing && closed.source != 0) { AL10.alSourceStop(closed.source); unqueue(closed.source); AL10.alDeleteSources(closed.source); }
        if (playing) {
            AL10.alListener3f(AL10.AL_POSITION, ears.x(), ears.y(), ears.z());
            orientation[0] = ears.lookX(); orientation[1] = ears.lookY(); orientation[2] = ears.lookZ();
            orientation[3] = ears.upX(); orientation[4] = ears.upY(); orientation[5] = ears.upZ();
            AL10.alListenerfv(AL10.AL_ORIENTATION, orientation);
            AL10.alListenerf(AL10.AL_GAIN, volume);
        }
        for (var speaker : speakers) {
            if (playing && speaker.source == 0) speaker.source = source();
            if (speaker.flush) {
                speaker.flush = false;
                speaker.started = false;
                speaker.feedUntil = 0;
                if (playing) AL10.alSourceStop(speaker.source);
            }
            boolean speaking = speaker.next(voice);
            float gain = speaker.gain;
            if (speaking) speaker.feedUntil = now + FEED_MS;
            // A frame its source had no room for isn't played, so the echo canceller isn't told of it either.
            if (playing && !feed(speaker, speaking, gain, now)) speaking = false;
            speaker.level = speaking ? level(voice, FRAME_BYTES) : 0;
            if (!speaking) continue;
            var tap = speaker.tap;
            if (tap != null) tap.heard(voice.clone());
            for (int i = 0; i < FRAME; i++) mix[i] += Math.round(sample(voice, i) * gain * volume);
            if (speaker.level > AUDIBLE && gain * volume > 0.02F) soundedAt = now;
        }
        // A device that renders to memory plays only as it is asked to, and what it rendered is what each ear would get.
        // Voices given straight to the speakers are as loud as they were made here.
        boolean memory = playing && rendering;
        if (memory) SOFTLoopback.alcRenderSamplesSOFT(device, rendered.clear(), FRAME);
        for (int i = 0; i < FRAME; i++) {
            int sample = memory ? (rendered.getShort(4 * i) + rendered.getShort(4 * i + 2)) / 2 : Math.clamp(mix[i], Short.MIN_VALUE, Short.MAX_VALUE);
            played[2 * i] = (byte) sample;
            played[2 * i + 1] = (byte) (sample >> 8);
        }
    }

    /**
     * Gives a voice's source this tick's frame. While a voice talks its source gets a frame every tick, silence when the
     * voice has none ready, so it stays a steady few frames ahead of the device: a gap in what arrives neither runs it
     * dry nor moves the voice against what the echo canceller was told. A source that stopped anyway starts over.
     * False when the frame was dropped: after a stall the ticks missed run back to back, and a source given each of
     * their frames would stay behind by as long.
     */
    private boolean feed(Speaker speaker, boolean speaking, float gain, long now) {
        int source = speaker.source;
        boolean running = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING;
        unqueue(source);
        if (!speaking && now >= speaker.feedUntil) return true;
        if (running && AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED) > LEAD + BEHIND) return false;
        AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, speaker.centred ? AL10.AL_TRUE : AL10.AL_FALSE);
        AL10.alSource3f(source, AL10.AL_POSITION, speaker.x, speaker.y, speaker.z);
        AL10.alSourcef(source, AL10.AL_GAIN, gain);
        if (!running) {
            // Back to its start, so the frames ahead of the device count as still to play.
            AL10.alSourceRewind(source);
            for (int i = 0; i < LEAD; i++) queue(source, SILENCE);
        }
        queue(source, speaking ? voice : SILENCE);
        if (!running) AL10.alSourcePlay(source);
        return true;
    }

    private int source() {
        int source = AL10.alGenSources();
        AL10.alSourcei(source, AL10.AL_LOOPING, AL10.AL_FALSE);
        // Voices play louder than they arrive, and OpenAL stops at 100% unless told.
        AL10.alSourcef(source, AL10.AL_MAX_GAIN, 4);
        // A voice has some width, so one right beside you still reaches the far ear a little.
        if (AL10.alIsExtensionPresent("AL_EXT_SOURCE_RADIUS")) AL10.alSourcef(source, EXTSourceRadius.AL_SOURCE_RADIUS, 3F);
        return source;
    }

    private void queue(int source, byte[] frame) {
        Integer buffer = spare.poll();
        if (buffer == null) buffer = AL10.alGenBuffers();
        queued.clear();
        queued.put(frame).flip();
        AL10.alBufferData(buffer, AL10.AL_FORMAT_MONO16, queued, RATE);
        AL10.alSourceQueueBuffers(source, buffer);
    }

    private void unqueue(int source) {
        for (int done = AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED); done > 0; done--) spare.add(AL10.alSourceUnqueueBuffers(source));
    }

    /**
     * Whether a device should be opened again: it went away, it plays the system's default and that changed, or it
     * stands in for the one named, which was gone and is back. A device that is there but wouldn't open isn't tried again.
     */
    private boolean stale() {
        if (!connected(device)) return true;
        if ((opened.isEmpty() || standsIn) && !Objects.equals(speakersDefault, defaultNow)) return true;
        if (!standsIn) return false;
        boolean there = devicesNow.contains(opened);
        namedGone |= !there;
        return namedGone && there;
    }

    private static boolean connected(long device) {
        return !ALC10.alcIsExtensionPresent(device, "ALC_EXT_disconnect") || ALC10.alcGetInteger(device, EXTDisconnect.ALC_CONNECTED) != 0;
    }

    /** The device thread: looks up the system's devices every couple of seconds, as looking can take a while. */
    private void watchDevices() {
        try {
            while (true) {
                Thread.sleep(2000);
                lookUpDevices();
            }
        } catch (InterruptedException stopped) {
            // The audio thread is done.
        }
    }

    private void lookUpDevices() {
        if (!ALC10.alcIsExtensionPresent(0, "ALC_ENUMERATE_ALL_EXT")) return;
        // Listing the devices first has OpenAL Soft look again for the default.
        var all = ALUtil.getStringList(0, EnumerateAllExt.ALC_ALL_DEVICES_SPECIFIER);
        devicesNow = all == null ? List.of() : all;
        defaultNow = ALC10.alcGetString(0, EnumerateAllExt.ALC_DEFAULT_ALL_DEVICES_SPECIFIER);
    }

    /** Opens the device named, or the default in its place, with a context only this thread uses. */
    private void openSpeakers(String named, boolean directional) {
        closeSpeakers();
        opened = named;
        speakersDefault = defaultNow;
        this.directional = directional;
        boolean loopback = named.equals(LOOPBACK);
        long device = loopback ? SOFTLoopback.alcLoopbackOpenDeviceSOFT((ByteBuffer) null) : named.isEmpty() ? 0 : ALC10.alcOpenDevice(named);
        standsIn = device == 0 && !named.isEmpty() && !loopback;
        namedGone = false;
        // A test never falls back to real speakers.
        if (device == 0 && !loopback) device = ALC10.alcOpenDevice((ByteBuffer) null);
        if (device == 0) { LOG.warn("No audio device for voices"); return; }
        var capabilities = ALC.createCapabilities(device);
        if (!capabilities.ALC_EXT_thread_local_context) {
            LOG.warn("This OpenAL can't keep voices apart from the game's sounds, so voices are silent");
            ALC10.alcCloseDevice(device);
            return;
        }
        int hrtf = directional ? 1 : 0;
        int[] attributes = loopback
            ? new int[] {SOFTLoopback.ALC_FORMAT_CHANNELS_SOFT, SOFTLoopback.ALC_STEREO_SOFT, SOFTLoopback.ALC_FORMAT_TYPE_SOFT, SOFTLoopback.ALC_SHORT_SOFT, ALC10.ALC_FREQUENCY, RATE, SOFTHRTF.ALC_HRTF_SOFT, hrtf, 0}
            : capabilities.ALC_SOFT_HRTF ? new int[] {SOFTHRTF.ALC_HRTF_SOFT, hrtf, SOFTOutputLimiter.ALC_OUTPUT_LIMITER_SOFT, 1, 0} : new int[] {SOFTOutputLimiter.ALC_OUTPUT_LIMITER_SOFT, 1, 0};
        long context = ALC10.alcCreateContext(device, attributes);
        if (context == 0 || !EXTThreadLocalContext.alcSetThreadContext(context)) {
            LOG.warn("Could not start audio for voices");
            if (context != 0) ALC10.alcDestroyContext(context);
            ALC10.alcCloseDevice(device);
            return;
        }
        // With this thread's context set, these capabilities are this thread's alone.
        AL.createCapabilities(capabilities);
        // Each speaker's loudness over distance is worked out here, so the echo canceller knows it too.
        AL10.alDistanceModel(AL10.AL_NONE);
        this.device = device;
        this.context = context;
        rendering = loopback;
    }

    private void closeSpeakers() {
        opened = null;
        playing = false;
        // Their sources go with the device.
        gone.clear();
        if (device == 0) return;
        for (var speaker : speakers) speaker.source = 0;
        spare.clear();
        EXTThreadLocalContext.alcSetThreadContext(0);
        AL.setCurrentThread(null);
        ALC10.alcDestroyContext(context);
        ALC10.alcCloseDevice(device);
        device = context = 0;
    }

    /** Cleans what the microphone heard since the last tick, and passes it on 20 ms at a time. */
    private void listen(long now) {
        var wav = testClip;
        if (wav != null) {
            testClip = null;
            clip = null;
            if (wav != REAL) {
                try { clip = new ClipReader(wav); closeMicrophone(); micProblem = ""; }
                catch (Exception failure) { LOG.warn("Could not read the test clip {}", wav, failure); }
            }
        }
        if (!listening && recorder == null) {
            if (micWanted) closeMicrophone();
            micWanted = false;
            micTriedAt = 0;
            micProblem = "";
            return;
        }
        micWanted = true;
        if (clip != null) {
            if (!clip.next(heard)) Arrays.fill(heard, (byte) 0);
            heard();
            return;
        }
        // A silent test never hears the room, whatever became of its clip.
        if (testSilent) {
            if (line != null) closeMicrophone();
            Arrays.fill(heard, (byte) 0);
            heard();
            return;
        }
        String chosen = toomanyagents.TooManyAgentsClientSettings.get().microphone();
        if (!chosen.equals(micChosen)) {
            micChosen = chosen;
            closeMicrophone();
            micTriedAt = 0;
        }
        if (line == null) {
            line = lineOpened.getAndSet(null);
            if (line == null) {
                if (!micOpening && now - micTriedAt >= 3000) {
                    micTriedAt = now;
                    micOpening = true;
                    MICROPHONES.execute(this::openMicrophone);
                }
                return;
            }
            micHeardAt = now;
            micProblem = "";
        }
        int frames = line.available() / FRAME_BYTES;
        // Far behind, such as after a stall: skip to what is being said now.
        for (; frames > 20; frames--) line.read(heard, 0, FRAME_BYTES);
        for (int i = Math.min(frames, 8); i > 0; i--) {
            line.read(heard, 0, FRAME_BYTES);
            heard();
        }
        // A microphone that was unplugged gives nothing for good: look for the one in use now.
        if (frames > 0) micHeardAt = now;
        else if (now - micHeardAt > 2000) closeMicrophone();
    }

    /** The microphone thread: opens the microphone in use now for the audio thread to take. */
    private void openMicrophone() {
        try {
            var opening = Microphones.line(FORMAT);
            opening.open(FORMAT, FRAME_BYTES * 20);
            opening.start();
            lineOpened.set(opening);
        } catch (Exception | LinkageError failure) {
            if (voices && listening || recorder != null) micProblem = "No microphone";
        } finally {
            micOpening = false;
        }
    }

    /** Has the microphone thread close the microphone, and one it opened that wasn't taken yet. */
    private void closeMicrophone() {
        var closing = line;
        line = null;
        micLevel = 0;
        micDecibels = sentDecibels = QUIET;
        speaking = false;
        sentFilled = 0;
        if (gate != null) gate.reset();
        MICROPHONES.execute(() -> {
            close(closing);
            close(lineOpened.getAndSet(null));
        });
    }

    private static void close(TargetDataLine line) {
        if (line == null) return;
        try { line.stop(); line.close(); }
        catch (RuntimeException failure) { LOG.warn("Could not close the microphone", failure); }
    }

    private void heard() {
        micDecibels = decibels(heard, FRAME_BYTES);
        sentDecibels = Math.max(sentDecibels, micDecibels);
        if (canceller != null) canceller.heard(heard);
        micLevel = level(heard, FRAME_BYTES);
        var recorder = this.recorder;
        if (recorder != null) recorder.heard(heard.clone());
        send(heard);
    }

    private void send(byte[] frame) {
        System.arraycopy(frame, 0, sent, sentFilled, FRAME_BYTES);
        sentFilled += FRAME_BYTES;
        if (sentFilled < sent.length) return;
        sentFilled = 0;
        var settings = toomanyagents.TooManyAgentsClientSettings.get();
        // Holding the key says that you speak.
        if (gate == null) gate = new VoiceGate();
        if (settings.pushToTalk()) microphone.heard(sent.clone());
        else gate.hear(sent.clone(), sentDecibels, settings.quietestVoice(), microphone);
        speaking = settings.pushToTalk() || gate.open();
        sentDecibels = QUIET;
    }

    /** Sample i of 16-bit little-endian PCM. */
    public static int sample(byte[] pcm, int i) { return (short) (pcm[2 * i] & 0xFF | pcm[2 * i + 1] << 8); }

    /**
     * The loudness of the first bytes of 16-bit PCM, 0 to 1, as audio meters show it: -60 dB, a quiet room, is 0 and
     * -15 dB, talking up close, is 1.
     */
    public static float level(byte[] pcm, int length) { return Math.clamp((decibels(pcm, length) + 60) / 45, 0, 1); }

    private static float decibels(byte[] pcm, int length) {
        int samples = length / 2;
        long energy = 0;
        for (int i = 0; i < samples; i++) {
            int sample = sample(pcm, i);
            energy += (long) sample * sample;
        }
        return (float) (10 * Math.log10(Math.max(energy / (double) Math.max(1, samples) / (32768.0 * 32768.0), 1e-10)));
    }

    /** 16-bit PCM as a WAV file. */
    public static byte[] wav(byte[] pcm, int rate, int channels) {
        var wav = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + pcm.length).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
            .putShort((short) 1).putShort((short) channels).putInt(rate).putInt(rate * 2 * channels).putShort((short) (2 * channels)).putShort((short) 16)
            .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(pcm.length).put(pcm);
        return wav.array();
    }

    /** A WAV played in as the microphone, at the pace it would be spoken. */
    private static final class ClipReader {
        private final byte[] pcm;
        private int at;

        ClipReader(Path wav) throws Exception {
            try (var source = AudioSystem.getAudioInputStream(wav.toFile()); var converted = AudioSystem.getAudioInputStream(FORMAT, source)) {
                pcm = converted.readAllBytes();
            }
        }

        boolean next(byte[] frame) {
            if (at + frame.length > pcm.length) return false;
            System.arraycopy(pcm, at, frame, 0, frame.length);
            at += frame.length;
            return true;
        }
    }
}
