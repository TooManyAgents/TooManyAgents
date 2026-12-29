package toomanyagents;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import toomanyagents.audio.Downsampler;
import toomanyagents.audio.MicrophoneAccess;
import toomanyagents.audio.VoiceAudio;
import toomanyagents.ui.AgentNameTags;
import toomanyagents.ui.SpawnGhost;
import toomanyagents.ui.UiSound;
import toomanyagents.ui.VoiceSlots;

/**
 * Dictating messages to agents: hold the key, speak, and let go to send.
 * Every agent you look at while you hold it hears all of it. The microphone stays shut until you look at one.
 * The microphone is {@link VoiceAudio}'s, as it is for talking.
 * BB's chosen voice service turns the speech into text, which goes where a typed mention would. Any screen cancels.
 * The slots beside the hotbar show the microphone and who hears it, as does a waveform on their nametags. Your line of chat
 * stands last in chat from the start, naming who hears, until your words are sent in its place.
 */
final class Dictation {
    private static final int RATE = 16_000;
    private static final double EARSHOT = 16, CONE = Math.cos(Math.toRadians(10));
    private static final long BLOCKED_MS = 2_000;
    // Shorter than this is a stray tap, not speech.
    private static final int MIN_BYTES = RATE * 2 * 3 / 10;
    // How many ticks of sound a waveform shows.
    private static final int BARS = 11;
    // Five minutes, the longest recording BB's own voice service accepts.
    private static final int MAX_BYTES = RATE * 2 * 300;

    private enum Key { UP, HELD, RELEASING }

    private final KeyMapping key = new KeyMapping("Talk to agent", KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYBOARD, InputConstants.KEY_Z, toomanyagents.ui.Keys.CATEGORY);
    private final Supplier<AgentService> service;
    private final AgentMentions mentions;
    private final Calls calls;
    private final VoiceAudio audio = VoiceAudio.get();

    private Key state = Key.UP;
    private long blockedUntil;
    private Recording recording;
    // Who hears this recording, and whose recording is being transcribed: agents and their bodies. The ghost waiting to be
    // spawned listens alone: a null agent and the placement that names it.
    record Listener(String agent, UUID body, long placement) {
        /** The agent, or the ghost's draft, as its face and name are shown; null once the ghost is gone. */
        JsonObject shown(AgentService agents) { return agent == null ? SpawnGhost.waiting() : agents.snapshot(agent); }
    }
    private List<Listener> targets = List.of(), transcribing = List.of();
    private CompletableFuture<?> delivered = CompletableFuture.completedFuture(null);
    // Recent voice levels, oldest at head, for the waveform.
    private final float[] levels = new float[BARS];
    private int head;
    // The nametags were last told nobody hears you.
    private boolean heardNone;
    // Your line of chat is this dictation's.
    private boolean pinned;

    Dictation(IEventBus modBus, Supplier<AgentService> service, AgentMentions mentions, Calls calls) {
        this.service = service;
        this.mentions = mentions;
        this.calls = calls;
        calls.dictation(this);
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key));
        Contained.listen(ClientTickEvent.Post.class, this::tick);
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        var agents = service.get();
        boolean down = key.isDown();
        // A press let go between two ticks still counts.
        boolean pressed = down;
        while (key.consumeClick()) pressed = true;
        boolean playing = client.level != null && client.player != null && client.gui.screen() == null && client.isWindowActive() && agents != null;
        long now = System.currentTimeMillis();
        if (!playing) {
            if (recording != null) stop();
            state = down ? Key.RELEASING : Key.UP;
            blockedUntil = 0;
        } else {
            if (state == Key.UP && pressed) { targets = List.of(); state = Key.HELD; }
            if (state == Key.HELD) {
                var heard = target(client, agents);
                if (recording != null) join(heard);
                // The agent you're talking with needs no dictation, but hears one that others hear too.
                else if (heard != null && calls.talkingWith(heard.agent())) {
                    calls.talkInstead(heard.agent());
                    state = Key.RELEASING;
                }
                else if (heard != null) { targets = new ArrayList<>(List.of(heard)); listen(); }
                if (state == Key.HELD && !down) {
                    if (recording == null) blockedUntil = now + BLOCKED_MS;
                    else send(agents);
                    state = Key.UP;
                }
            }
            else if (state == Key.RELEASING && !down) state = Key.UP;
        }
        if (recording != null && recording.size() >= MAX_BYTES) { send(agents); state = down ? Key.RELEASING : Key.UP; }
        levels[head] = recording != null ? audio.micLevel() : 0;
        head = (head + 1) % BARS;
        pin(agents);
        var hearing = recording != null ? targets : transcribing;
        // Nobody hearing you, as last tick, leaves the nametags as they are.
        boolean none = recording == null && hearing.isEmpty();
        if (none && heardNone) return;
        heardNone = none;
        AgentNameTags.listening(hearing.stream().map(Listener::body).collect(java.util.stream.Collectors.toSet()),
            hearing.stream().map(Listener::agent).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet()), recording == null ? null : recent());
    }

    /** Whether you're dictating now, or what you dictated is still being transcribed: your line of chat is the dictation's. */
    boolean busy() { return recording != null || !transcribing.isEmpty(); }

    /** Whether you hold the key: what you say is a dictation, for nobody else, also before you've looked at an agent. */
    boolean held() { return state == Key.HELD; }

    /** Another agent hears you too; the ghost waiting to be spawned only ever hears you alone. */
    private void join(Listener listener) {
        if (listener == null || listener.agent == null || targets.getFirst().agent == null) return;
        if (targets.stream().anyMatch(t -> listener.agent.equals(t.agent))) return;
        targets.add(listener);
        UiSound.click(1.8F);
    }

    /** The last levels, oldest first. */
    private float[] recent() {
        float[] recent = new float[BARS];
        for (int i = 0; i < BARS; i++) recent[i] = levels[(head + i) % BARS];
        return recent;
    }

    /**
     * Your line of chat while you dictate, last in chat as when talking with an agent: who hears, then a word where
     * yours will be. It goes as your words are sent, which stand in its place.
     */
    private void pin(AgentService agents) {
        var hearing = recording != null ? targets : transcribing;
        if (hearing.isEmpty() && !pinned) return;
        var to = new ArrayList<Component>();
        if (agents != null && Minecraft.getInstance().player != null) {
            var tags = agents.nameTags();
            for (var listener : hearing) {
                var ghost = listener.agent == null ? SpawnGhost.waiting() : null;
                String mention = ghost != null ? "@" + JsonState.text(ghost, "name") : listener.agent == null ? null : mentions.mention(listener.agent);
                var tag = tags.get(listener.body);
                if (mention != null && (ghost != null || tag != null)) to.add(ProjectColor.tint(mention, ghost != null ? SpawnGhost.color(ghost) : tag.projectColor()));
            }
        }
        if (to.isEmpty() && !pinned) return;
        pinned = !to.isEmpty();
        toomanyagents.ui.AgentChatLines.filling(!pinned ? null : toomanyagents.ui.AgentChatLines.yours(to,
            Component.literal(recording != null ? "listening" : "transcribing").withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)));
    }

    private void listen() {
        recording = new Recording();
        audio.record(recording);
        blockedUntil = 0;
        UiSound.click(1.6F);
    }

    /** Shuts the microphone, and gives what it heard. */
    private byte[] stop() {
        audio.record(null);
        var sound = recording.sound();
        recording = null;
        return sound;
    }

    /** The slots while you dictate and until your words are worked out: your microphone and who hears you. Null otherwise. */
    VoiceSlots.Row row() {
        boolean blocked = state == Key.HELD && recording == null || System.currentTimeMillis() < blockedUntil;
        if (recording == null && !blocked && transcribing.isEmpty()) return null;
        var agents = service.get();
        var others = new ArrayList<VoiceSlots.Someone>();
        for (var listener : recording != null ? targets : transcribing) {
            var agent = agents == null ? null : listener.shown(agents);
            if (agent != null) others.add(VoiceSlots.Someone.listener(agent, recording == null));
        }
        String problem = blocked ? "Look at an agent" : recording != null ? audio.micProblem() : "";
        return new VoiceSlots.Row(recording != null ? VoiceSlots.Mic.OPEN : VoiceSlots.Mic.SHUT, recording == null ? 0 : audio.micLevel(), others,
            problem, !problem.isEmpty(), "", null);
    }

    private void send(AgentService agents) {
        // A blocked microphone heard only silence, and one that didn't open nothing.
        String blocked = MicrophoneAccess.problem(), problem = blocked.isEmpty() ? audio.micProblem() : blocked;
        byte[] pcm = stop();
        UiSound.click(1.2F);
        var to = targets;
        transcribing = to;
        var names = String.join(", ", agents.worldAgents().asList().stream().map(a -> a.getAsJsonObject().get("name").getAsString()).toList());
        CompletableFuture<String> heard = !problem.isEmpty() ? CompletableFuture.failedFuture(new IllegalStateException(problem))
            // Too short to be speech: a tap of the key, which says nothing.
            : pcm.length < MIN_BYTES ? CompletableFuture.completedFuture(null)
            // Encoded off the game thread, since minutes of speech are megabytes.
            : CompletableFuture.supplyAsync(() -> VoiceAudio.wav(pcm, RATE, 1)).thenCompose(wav -> agents.transcribe(wav, names));
        // Delivered in the order spoken, however long each takes to transcribe.
        delivered = delivered.thenCompose(unused -> heard).handle((text, failure) -> {
            Minecraft.getInstance().execute(() -> {
                if (transcribing == to) transcribing = List.of();
                // Before your words are said in chat, where the line stood.
                pin(agents);
                if (failure != null) AgentMentions.error(toomanyagents.ui.Errors.sentence(failure));
                else if (text == null) return;
                else if (text.isBlank()) AgentMentions.error("Could not make out any words.");
                else if (to.getFirst().agent == null) spawn(agents, to.getFirst().placement, text.trim());
                else {
                    mentions.say(to.stream().map(Listener::agent).toList(), text.trim());
                }
            });
            return null;
        });
    }

    /** Your first words to the waiting ghost spawn it, as sending them from its composer would. */
    private static void spawn(AgentService agents, long ghost, String text) {
        var draft = SpawnGhost.waiting();
        var spawned = SpawnGhost.wake(ghost);
        // Punched, walked away from, replaced or spawned some other way while you were being transcribed.
        if (spawned == null) return;
        AgentMentions.echo("@" + JsonState.text(draft, "name"), SpawnGhost.color(draft), text);
        spawned.thenCompose(id -> agents.sendMention(id, text)).whenComplete((done, failure) -> Minecraft.getInstance().execute(() -> {
            if (failure != null) AgentMentions.error(JsonState.text(draft, "name") + " didn't get it: " + toomanyagents.ui.Errors.sentence(failure));
        }));
    }

    /** The agent you're looking at within earshot, or null; the ghost of an agent waiting to be spawned counts as one. */
    static Listener target(Minecraft client, AgentService agents) {
        var player = client.player;
        var eye = player.getEyePosition();
        var look = player.getViewVector(1);
        var bodies = agents.bodies();
        // Up close the crosshair can be on a body, on its feet say, while its middle is outside the cone.
        if (client.hitResult instanceof net.minecraft.world.phys.EntityHitResult hit) {
            var touched = listener(bodies, hit.getEntity().getUUID());
            if (touched != null) return touched;
        }
        // Looking at its nametag is looking at the agent.
        var tag = AgentNameTags.aimed();
        var named = tag == null ? null : listener(bodies, tag);
        if (named != null) return named;
        Listener looked = null;
        double bestAngle = CONE;
        for (var entity : client.level.getEntities(player, player.getBoundingBox().inflate(EARSHOT))) {
            var listener = listener(bodies, entity.getUUID());
            if (listener == null || entity.distanceToSqr(player) > EARSHOT * EARSHOT) continue;
            double angle = entity.getBoundingBox().getCenter().subtract(eye).normalize().dot(look);
            if (angle <= bestAngle || !player.hasLineOfSight(entity)) continue;
            bestAngle = angle;
            looked = listener;
        }
        return looked;
    }

    /** The agent whose body this is, or the waiting ghost; null for any other. Every agent in bodies is available: it lists only this world session's. */
    private static Listener listener(java.util.Map<UUID, String> bodies, UUID body) {
        String id = bodies.get(body);
        var ghost = SpawnGhost.standing();
        return id == null && (ghost == null || !ghost.getUUID().equals(body)) ? null : new Listener(id, body, SpawnGhost.placement());
    }

    /** What the microphone hears while you hold the key, as 16-bit mono PCM at 16 kHz. */
    private static final class Recording implements VoiceAudio.Microphone {
        private final Downsampler slower = new Downsampler();
        private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();

        @Override public synchronized void heard(byte[] sound) {
            for (float sample : slower.hear(sound)) {
                int value = Math.round(Math.clamp(sample, -1, 1) * 32767);
                pcm.write(value);
                pcm.write(value >> 8);
            }
        }

        synchronized int size() { return pcm.size(); }
        synchronized byte[] sound() { return pcm.toByteArray(); }
    }
}
