package toomanyagents;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterHudLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.VanillaHudLayers;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.ui.AgentNameTags;
import toomanyagents.ui.SpawnGhost;
import toomanyagents.ui.UiSound;

/**
 * Talking to agents. Hold the key and let go to send, or tap it to start and tap again to send.
 * You speak to the agent you're looking at as you start, else the nearest one in earshot; with nobody in earshot the microphone stays shut.
 * While you hold the key, every other agent you look at hears you too.
 * BB's chosen voice service turns the speech into text, which goes where a typed mention would. Any screen cancels.
 * A small waveform under the crosshair shows the microphone is open, and the same waveform shows on the nametag of whoever hears it.
 */
final class Voice {
    private static final AudioFormat FORMAT = new AudioFormat(16000, 16, 1, true, false);
    private static final double EARSHOT = 16, CONE = Math.cos(Math.toRadians(10));
    private static final long TAP_MS = 300, BLOCKED_MS = 800;
    // Shorter than this is a stray double tap, not speech.
    private static final int MIN_BYTES = 16000 * 2 * 3 / 10;
    private static final int BARS = 11;
    // Five minutes, the longest recording BB's own voice service accepts.
    private static final int MAX_BYTES = 16000 * 2 * 300;
    // Opening and closing the microphone can stall, so it happens here, one recording at a time, never on the game thread.
    private static final ExecutorService AUDIO = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("Too Many Agents voice").factory());
    /** Development: the next recording is this WAV instead of the microphone. */
    static volatile Path testClip;

    private enum Key { UP, HELD, LATCHED, RELEASING }

    private final KeyMapping key = new KeyMapping("Talk to agent", KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYBOARD, InputConstants.KEY_Z, toomanyagents.ui.Keys.CATEGORY);
    private final Supplier<AgentService> service;
    private final AgentMentions mentions;
    private final AgentReplies replies;

    private Key state = Key.UP;
    private long pressedAt, blockedUntil;
    private Recording recording;
    // Who hears this recording, and whose recording is being transcribed: agents and their bodies. The ghost waiting to be
    // spawned listens alone: a null agent and the placement that names it.
    private record Listener(String agent, UUID body, long placement) {}
    private List<Listener> targets = List.of(), transcribing = List.of();
    private CompletableFuture<?> delivered = CompletableFuture.completedFuture(null);
    // Recent voice levels, oldest at head, for the waveform.
    private final float[] levels = new float[BARS];
    private int head;
    // The nametags were last told nobody hears you.
    private boolean heardNone;

    Voice(IEventBus modBus, Supplier<AgentService> service, AgentMentions mentions, AgentReplies replies) {
        this.service = service;
        this.mentions = mentions;
        this.replies = replies;
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key));
        modBus.addListener((RegisterHudLayersEvent event) -> event.registerAbove(VanillaHudLayers.CROSSHAIR,
            Identifier.fromNamespaceAndPath("too_many_agents", "voice"), /*? if >=26.4 {*/graphics/*?} else {*//*(graphics, tick)*//*?}*/ -> toomanyagents.ui.ContainedDraw.run(graphics, "drawing the voice mark", () -> render(graphics))));
        Contained.listen(ClientTickEvent.Post.class, this::tick);
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        var agents = service.get();
        boolean down = key.isDown();
        // A press let go between two ticks still counts, as a tap.
        boolean pressed = down;
        while (key.consumeClick()) pressed = true;
        boolean playing = client.level != null && client.player != null && client.gui.screen() == null && client.isWindowActive() && agents != null;
        long now = System.currentTimeMillis();
        if (!playing) {
            if (recording != null) { recording.stop(); recording = null; }
            state = down ? Key.RELEASING : Key.UP;
            blockedUntil = 0;
        } else {
            // Talking cuts off whoever is reading aloud.
            if (state == Key.UP && pressed) { pressedAt = now; targets = List.of(); state = Key.HELD; replies.hush(); }
            if (state == Key.HELD) {
                // Whoever you turned to as you started, and anyone you look at while you hold the key.
                // Until someone is in earshot the microphone stays shut, and opens if they come into range.
                var heard = target(client, agents, recording == null);
                if (recording != null) join(heard);
                else if (heard != null) { targets = new ArrayList<>(List.of(heard)); listen(); }
                if (!down) {
                    // The red line under the crosshair is easy to miss, so say why nothing listened.
                    if (recording == null) {
                        blockedUntil = now + BLOCKED_MS;
                        state = Key.UP;
                        Compat.tell(client.player, net.minecraft.network.chat.Component.literal("No agent is near enough to hear you."), true);
                    }
                    // A quick tap keeps listening until the next press; a longer hold sends when let go.
                    else if (now - pressedAt < TAP_MS) state = Key.LATCHED;
                    else { send(agents); state = Key.UP; }
                }
            }
            else if (state == Key.LATCHED && pressed) { send(agents); state = down ? Key.RELEASING : Key.UP; }
            else if (state == Key.RELEASING && !down) state = Key.UP;
        }
        if (recording != null && recording.size() >= MAX_BYTES) { send(agents); state = down ? Key.RELEASING : Key.UP; }
        levels[head] = recording != null ? recording.level : 0;
        head = (head + 1) % BARS;
        var hearing = recording != null ? targets : transcribing;
        // Nobody hearing you, as last tick, leaves the nametags as they are.
        boolean none = recording == null && hearing.isEmpty();
        if (none && heardNone) return;
        heardNone = none;
        AgentNameTags.listening(hearing.stream().map(Listener::body).collect(java.util.stream.Collectors.toSet()),
            hearing.stream().map(Listener::agent).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet()), recording == null ? null : recent());
    }

    /** Another agent hears you too; the ghost waiting to be spawned only ever hears you alone. */
    private void join(Listener listener) {
        if (listener == null || listener.agent == null || targets.getFirst().agent == null) return;
        if (targets.stream().anyMatch(t -> listener.agent.equals(t.agent))) return;
        targets.add(listener);
        UiSound.click(1.8F);
    }

    /** The levels oldest first. */
    private float[] recent() {
        float[] recent = new float[BARS];
        for (int i = 0; i < BARS; i++) recent[i] = levels[(head + i) % BARS];
        return recent;
    }

    private void listen() {
        recording = Recording.start();
        blockedUntil = 0;
        UiSound.click(1.6F);
    }

    private void render(GuiGraphicsExtractor graphics) {
        var client = Minecraft.getInstance();
        long now = System.currentTimeMillis();
        boolean blocked = state == Key.HELD && recording == null || now < blockedUntil;
        boolean waiting = recording == null && !transcribing.isEmpty();
        if (client.gui.hud.isHidden() || client.gui.screen() != null || recording == null && !blocked && !waiting) return;
        int x = (graphics.guiWidth() - BARS * 2 + 1) / 2, middle = graphics.guiHeight() / 2 + 13;
        // Transcribing: a light running along the flat line, like a working agent's border.
        int running = (int) (now / 80 % BARS);
        for (int i = 0; i < BARS; i++) {
            int height = recording != null ? 1 + Math.round(levels[(head + i) % BARS] * 6) : 1;
            int color = blocked ? 0x99E05555 : waiting ? (i == running ? 0xFFFFFFFF : 0x66FFFFFF) : 0xFFFFFFFF;
            graphics.fill(x + i * 2, middle - height / 2, x + i * 2 + 1, middle - height / 2 + height, color);
        }
    }

    private void send(AgentService agents) {
        var clip = recording.stop();
        recording = null;
        UiSound.click(1.2F);
        var to = targets;
        transcribing = to;
        // Encoded off the game thread, since minutes of speech are megabytes.
        var heard = clip.thenCompose(pcm -> {
            // Too short to be speech: a tap of the key, which says nothing.
            if (pcm.length < MIN_BYTES) return CompletableFuture.completedFuture((String) null);
            var names = String.join(", ", agents.worldAgents().asList().stream().map(a -> a.getAsJsonObject().get("name").getAsString()).toList());
            return agents.transcribe(wav(pcm), names);
        });
        // Delivered in the order spoken, however long each takes to transcribe.
        delivered = delivered.thenCompose(unused -> heard).handle((text, failure) -> {
            Minecraft.getInstance().execute(() -> {
                if (transcribing == to) transcribing = List.of();
                if (failure != null) AgentMentions.error(toomanyagents.ui.Errors.sentence(failure));
                else if (text == null) return;
                else if (text.isBlank()) AgentMentions.error("Could not make out any words.");
                else if (to.getFirst().agent == null) spawn(agents, to.getFirst().placement, text.trim());
                else {
                    to.forEach(listener -> replies.spokeTo(listener.agent));
                    mentions.say(to.stream().map(Listener::agent).toList(), text.trim());
                }
            });
            return null;
        });
    }

    /** Your first words to the waiting ghost spawn it, as sending them from its composer would. */
    private void spawn(AgentService agents, long ghost, String text) {
        var draft = SpawnGhost.claimForVoice(ghost);
        // Punched, walked away from, replaced or sent from its composer while you were being transcribed.
        if (draft == null) return;
        var request = draft.deepCopy();
        request.addProperty("initialTask", text);
        AgentMentions.echo("@" + JsonState.text(draft, "name"), SpawnGhost.color(draft), text);
        agents.spawn(request).whenComplete((id, failure) -> Minecraft.getInstance().execute(() -> {
            if (failure != null) {
                SpawnGhost.failed(ghost);
                AgentMentions.error("Could not create agent: " + toomanyagents.ui.Errors.sentence(failure));
            } else {
                SpawnGhost.became(ghost, id);
                replies.spokeTo(id);
            }
        }));
    }

    /** The agent you're looking at within earshot, or if none and orNearest, the nearest; the ghost of an agent waiting to be spawned counts as one. */
    private static Listener target(Minecraft client, AgentService agents, boolean orNearest) {
        var player = client.player;
        var eye = player.getEyePosition();
        var look = player.getViewVector(1);
        var bodies = agents.bodies();
        Listener looked = null, nearest = null;
        double bestAngle = CONE, bestDistance = EARSHOT * EARSHOT;
        var ghost = SpawnGhost.standing();
        for (var entity : client.level.getEntities(player, player.getBoundingBox().inflate(EARSHOT))) {
            // Every agent in bodies() is available: it lists only this world session's agents.
            String id = entity == ghost ? null : bodies.get(entity.getUUID());
            if (entity != ghost && id == null) continue;
            double distance = entity.distanceToSqr(player);
            if (distance > EARSHOT * EARSHOT) continue;
            double angle = entity.getBoundingBox().getCenter().subtract(eye).normalize().dot(look);
            var listener = new Listener(id, entity.getUUID(), SpawnGhost.placement());
            if (angle > bestAngle && player.hasLineOfSight(entity)) { bestAngle = angle; looked = listener; }
            if (distance < bestDistance) { bestDistance = distance; nearest = listener; }
        }
        return looked != null || !orNearest ? looked : nearest;
    }

    private static byte[] wav(byte[] pcm) {
        var header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes()).putInt(36 + pcm.length).put("WAVEfmt ".getBytes()).putInt(16)
            .putShort((short) 1).putShort((short) 1).putInt(16000).putInt(16000 * 2).putShort((short) 2).putShort((short) 16)
            .put("data".getBytes()).putInt(pcm.length);
        var out = new ByteArrayOutputStream(44 + pcm.length);
        out.writeBytes(header.array());
        out.writeBytes(pcm);
        return out.toByteArray();
    }

    /** The microphone, 16 kHz mono, captured on the audio thread until stopped. */
    private static final class Recording {
        // 50 ms of audio.
        private static final int CHUNK = 1600;
        private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> done = new CompletableFuture<>();
        private volatile boolean stopped;
        volatile float level;

        static Recording start() {
            var recording = new Recording();
            AUDIO.execute(recording::capture);
            return recording;
        }

        /** Everything captured, once the microphone has closed. */
        CompletableFuture<byte[]> stop() {
            stopped = true;
            return done;
        }

        int size() { synchronized (pcm) { return pcm.size(); } }

        private void capture() {
            try {
                // A press already let go while earlier recordings closed never opens the microphone.
                if (!stopped && testClip != null) clip();
                else if (!stopped) listen();
            } catch (Exception failure) {
                Minecraft.getInstance().execute(() -> AgentMentions.error("No microphone is available."));
            } finally {
                synchronized (pcm) { done.complete(pcm.toByteArray()); }
            }
        }

        private void listen() throws Exception {
            var line = AudioSystem.getTargetDataLine(FORMAT);
            line.open(FORMAT);
            try {
                line.start();
                byte[] buffer = new byte[CHUNK];
                while (!stopped) {
                    // Only what has arrived, whole frames: a read waits for more, forever once a device is unplugged.
                    int count = Math.min(buffer.length, line.available() / 2 * 2);
                    if (count == 0) Thread.sleep(10);
                    else heard(buffer, line.read(buffer, 0, count));
                }
            } finally {
                line.stop();
                line.close();
            }
        }

        /** Plays a test clip in as if it were being spoken now, then waits like a quiet microphone. */
        private void clip() throws Exception {
            try (var source = AudioSystem.getAudioInputStream(testClip.toFile()); var clip = AudioSystem.getAudioInputStream(FORMAT, source)) {
                testClip = null;
                byte[] buffer = new byte[CHUNK];
                int count;
                while (!stopped && (count = clip.readNBytes(buffer, 0, buffer.length)) > 0) {
                    heard(buffer, count);
                    Thread.sleep(CHUNK * 1000L / (16000 * 2));
                }
            }
            level = 0;
            while (!stopped) Thread.sleep(20);
        }

        private void heard(byte[] buffer, int count) {
            synchronized (pcm) { pcm.write(buffer, 0, count); }
            double sum = 0;
            for (int i = 0; i + 1 < count; i += 2) { double sample = (short) (buffer[i] & 0xFF | buffer[i + 1] << 8) / 32768.0; sum += sample * sample; }
            // Loudness in decibels, as audio meters show it: -60 dB (a quiet room) is empty, -15 dB (talking up close) is full.
            double decibels = 10 * Math.log10(Math.max(sum / Math.max(1, count / 2), 1e-10));
            level = (float) Math.clamp((decibels + 60) / 45, 0, 1);
        }
    }
}
