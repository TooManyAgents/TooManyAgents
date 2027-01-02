package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
//? if <26.3
//import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterHudLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.VanillaHudLayers;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import toomanyagents.audio.EchoLibrary;
import toomanyagents.audio.VoiceAudio;
import toomanyagents.ui.AgentChatLines;
import toomanyagents.ui.AgentInteractions;
import toomanyagents.ui.AgentKey;
import toomanyagents.ui.AgentNameTags;
import toomanyagents.ui.Errors;
import toomanyagents.ui.HudHint;
import toomanyagents.ui.SpawnGhost;
import toomanyagents.ui.Tips;
import toomanyagents.ui.UiSound;
import toomanyagents.ui.VoiceSlots;

/**
 * Talking out loud, with an agent and with the players near you. Holding the agent key and the microphone's key on an
 * agent, or on the ghost of a new one, which spawns, starts talking with it, and holding them again anywhere stops. The
 * agent then has a live voice, which you hear from where its body stands and can talk over. The voice is the agent's
 * mouth: what you say goes to the agent as you say it, and the voice speaks what the agent writes back, nothing of its
 * own. You talk with one agent at a time.
 *
 * You have one microphone, and what it hears goes into the world: to the agent you talk with and to every player near
 * enough ({@link Nearby}). It is open until its key mutes it, or only while you hold the key, as the player set. It
 * starts muted in every world, and talking with an agent opens it. A long silence ends that. While the agent is out of
 * earshot it waits, and goes on once you're near again. {@link VoiceSlots} shows it all.
 *
 * The voice itself is {@link Mouthpiece}'s, a BB plugin, over a {@link Call}; the sound is {@link VoiceAudio}'s.
 */
public final class Calls {
    /** Why an agent out of earshot can't be talked with, which is nothing wrong. */
    public static final String TOO_FAR = "Too far to hear";

    // A request gets an empty reply once the agent stopped working on it this long ago, or never started in NO_START_MS.
    private static final long NO_REPLY_MS = 3_000, NO_START_MS = 45_000;
    // An agent that died is back in its body within a moment. Gone this long, it isn't coming.
    private static final long BACK_MS = 10_000;
    // Held this long with the agent key, the key starts talking or stops. Push to talk hears you a little past letting go,
    // for the end of your last word.
    private static final long HOLD_MS = 650, LET_GO_MS = 300;
    // The hint to talk with an agent shows this near it, once you've looked at it for a moment. Those for a conversation show as it starts.
    private static final double HINT_NEAR = 6;
    private static final long HINT_AFTER_MS = 600, HINT_FOR_MS = 15_000;
    // The microphone stays open this long after it was last used, so unmuting catches your first word.
    private static final long LINGER_MS = 30_000;
    // Words about what just happened show this long, and someone still counts as talking this long after a sound.
    private static final long NOTE_MS = 2_500, TALKING_MS = 500;
    // How long you keep the floor once a voice starts over you.
    private static final long KEEPS_FLOOR_MS = 1500;
    // Mouthpiece gives the agent your words within a few seconds. Words it hasn't given after this long, it won't: they leave chat.
    private static final long UNSENT_MS = 6_000;
    // What you say is transcribed within this long.
    private static final long UNDERSTOOD_MS = 1_500;
    // How many messages of an agent's conversation Mouthpiece is given as it starts.
    private static final int HISTORY = 8;
    // Bars of sound on a nametag.
    static final int BARS = 4;
    // What stops the agent's work, as Mouthpiece takes it.
    private static final java.util.regex.Pattern STOP = java.util.regex.Pattern.compile("(please )?(stop|cancel)( (it|that|this|now|the agent|working))?( please)?");
    // BB's conversation statuses in which a turn runs or is about to.
    private static final Set<String> WORKING = Set.of("active", "pending", "starting", "stopping");

    private final KeyMapping key = new KeyMapping("Mute or speak", KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYBOARD, InputConstants.KEY_V, toomanyagents.ui.Keys.CATEGORY);
    private final Supplier<AgentService> service;
    private final AgentMentions mentions;
    private final VoiceAudio audio = VoiceAudio.get();
    private final Nearby nearby = new Nearby(audio);
    private Dictation dictation;
    // The game's one of these, for the agent chat.
    private static Calls instance;

    /** One conversation, from the key press on. */
    private static final class Line {
        final String agent;
        volatile UUID body;
        // The draft of the ghost you started talking with, until it has spawned as the agent.
        JsonObject ghost;
        // Null until Mouthpiece has said calls can be made, and while it starts again with another voice. The voice you had
        // chosen for the agent when it started, empty for none.
        Call call;
        String chosen = "";
        // The agent is out of earshot: neither of you hears the other until you're near again.
        boolean far;
        // Since when its body has been gone, or 0.
        long goneAt;
        // When its voice went live.
        long liveAt;
        // The agent has something to answer or work on, since when, and whether and when it was last seen working on it.
        boolean awaiting, worked, working;
        long askedAt, workedAt;
        // Whether its turn last failed, the note of its work last passed on, and the request it last asked you.
        boolean failed;
        String note = "", asked = "";
        // The last of what you said, on its way to the agent.
        CompletableFuture<?> given = CompletableFuture.completedFuture(null);
        // What Mouthpiece has for the agent to know with your words, until a message has brought it.
        String untold = "";
        // Your microphone is open to the voice now, or would be but waits for the voice to finish.
        boolean micOn, waiting;
        // You were muted before the call, and are again after it.
        final boolean wasMuted;
        // Without echo cancellation you and the voice take turns: when it began to sound, and when you were last heard speaking with none sounding.
        long soundingSince, spokeAt;
        // When its voice last heard you speaking.
        long voicedAt;
        // The voice's volume, down to 0 while you dictate.
        float hush = 1;
        // What you are saying that the agent hasn't been given, as chat shows it while it fills in, and when it last changed.
        // It comes after the microphone has shut, so it outlasts it.
        String heard = "";
        long heardAt;
        // The voice's loudness over the last ticks, oldest first, and when it last made a sound.
        final float[] theirs = new float[BARS];
        long soundedAt;

        Line(String agent, UUID body, boolean failed, boolean wasMuted) {
            this.agent = agent;
            this.body = body;
            this.failed = failed;
            this.wasMuted = wasMuted;
        }

        boolean live() { return call != null && call.phase() == Call.Phase.LIVE; }
    }

    // The conversation you're in.
    private Line current;
    // Your microphone. Open microphone: muted by the key. Push to talk: the key is down, and it hears you until talkedUntil.
    private boolean muted = true, talking;
    private long talkedUntil, micUsedAt;
    // How loud you were these last ticks, oldest first.
    private final float[] yours = new float[10];
    // The player was told in chat that their microphone is blocked.
    private boolean toldBlocked;
    // Who hears it now, for the audio thread.
    private volatile Call toAgent;
    private volatile UUID toWorld;
    // Your agents' voices are for the other players too, as you set in the settings, for the audio thread.
    private volatile boolean sharing;
    // The microphone's mode as last tick.
    private boolean pushed = pushToTalk();
    // The key as last tick, and whether a menu has it down or had it pressed since then.
    private boolean keyDown, menuKey, menuClicked;
    // Whether you hold the mouse on your microphone to speak.
    private boolean chatHold;
    // Whether the key is held with the agent key, since when, and the agent that would start talking with, or null to stop.
    private boolean holding;
    private long heldAt;
    private Dictation.Listener ringing;
    // The hints showing now, and the body the one to talk is for, looked at since then.
    private Map<Tips.Tip, String> hints = Map.of();
    private UUID lookedAt;
    private long lookedSince;
    // Words about what just happened, whether they say why you aren't heard, and until when they show.
    private String note = "";
    private long noteUntil;
    // Until when the hints say how to start talking, after a press that found no agent.
    private long guideUntil;

    Calls(IEventBus modBus, Supplier<AgentService> service, AgentMentions mentions) {
        this.mentions = mentions;
        this.service = service;
        instance = this;
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key));
        modBus.addListener((RegisterHudLayersEvent event) -> event.registerAbove(VanillaHudLayers.HOTBAR,
            Identifier.fromNamespaceAndPath("too_many_agents", "call"), /*? if >=26.4 {*/graphics/*?} else {*//*(graphics, tick)*//*?}*/ -> toomanyagents.ui.ContainedDraw.run(graphics, "drawing voices", () -> {
                hints.values().forEach(text -> HudHint.add(HudHint.INTERACTION, text));
                if (hints.isEmpty() && System.currentTimeMillis() < guideUntil) HudHint.add(HudHint.INTERACTION, "Hold " + talkKeys() + " on an agent to talk with it");
                VoiceSlots.hud(graphics);
            })));
        VoiceSlots.register();
        audio.microphone(this::heard);
        Contained.listen(ScreenEvent.KeyPressed.Post.class, event -> {
            if (matches(event./*? if >=26.3 {*/getKey/*?} else {*//*getKeyCode*//*?}*/()) && !typing(event.getScreen())) menuKey = menuClicked = true;
        });
        // Whoever else takes the release, the key is up.
        Contained.listen(net.neoforged.bus.api.EventPriority.NORMAL, true, ScreenEvent.KeyReleased.Pre.class, event -> {
            if (matches(event./*? if >=26.3 {*/getKey/*?} else {*//*getKeyCode*//*?}*/())) menuKey = false;
        });
        Contained.listen(net.neoforged.bus.api.EventPriority.NORMAL, true, ScreenEvent.MouseButtonReleased.Pre.class, event -> letGo());
        Contained.listen(ClientPlayerNetworkEvent.LoggingOut.class, event -> end(null, null));
        Contained.listen(ClientTickEvent.Post.class, event -> tick());
        Contained.listen(RenderFrameEvent.Post.class, event -> ears());
    }

    void dictation(Dictation dictation) { this.dictation = dictation; }

    /** Whether you're talking with this agent, its voice is live and it is in earshot, so its voice says what it has to say. */
    boolean talkingWith(String agent) { return current != null && current.agent.equals(agent) && current.live() && !current.far; }

    /** Whether you hear what this agent's voice says: you're talking with it, and voices play loud enough to hear. */
    boolean aloud(String agent) { return talkingWith(agent) && audio.playing() && volume() > 0 && TooManyAgentsClientSettings.get().callVolume() > 0; }

    /** The agent you're talking with replied. Its voice tells you. */
    void replied(String text) {
        current.awaiting = false;
        current.call.agent("reply", text);
    }

    /**
     * What the agent waits on you for, said once, as soon as you can hear it. An approval is given with its buttons in chat,
     * never by voice: words heard wrong must not allow a command. What it is for isn't said either, as other players may hear.
     */
    private static void asks(Line line, JsonObject agent) {
        var waiting = AgentInteractions.pending(agent);
        if (waiting == null || JsonState.text(waiting, "id").equals(line.asked)) return;
        line.asked = JsonState.text(waiting, "id");
        line.call.agent("asks", AgentInteractions.kind(waiting).equals("approval") ? "I need your OK. Press the button in chat, I can't take a yes out loud."
            : AgentInteractions.answeredAloud(waiting) ? AgentInteractions.saidAloud(waiting) : "I have some questions for you in chat.");
    }

    /** Whether you're dictating now, which has the microphone. */
    private boolean dictating() { return dictation != null && dictation.held(); }

    /** Your voice, 20 ms at a time, to whoever hears it now. The audio thread's. */
    private void heard(byte[] pcm) {
        var agent = toAgent;
        var you = toWorld;
        if (agent != null) agent.audio(pcm);
        if (you != null) nearby.speak(you, pcm);
    }

    private boolean matches(int code) { return key.getKey().equals(InputConstants.Type.KEYBOARD.getOrCreate(code)); }

    /** Whether the key could be meant for this menu's own text. It works only in the menus of the game and of its blocks. */
    private static boolean typing(net.minecraft.client.gui.screens.Screen screen) {
        return !(screen instanceof AbstractContainerScreen<?> || screen instanceof PauseScreen)
            //? if >=26.3 {
            || screen.isInputCaptured();
            //?} else
            //|| screen.children().stream().anyMatch(each -> each instanceof EditBox box && box.canConsumeInput());
    }

    /** The key, as it stands this tick: it mutes, or with push to talk listens while it is down. Held with the agent key, it starts or stops talking. */
    private void key(Minecraft client, AgentService agents, long now) {
        boolean clicked = menuClicked;
        menuClicked = false;
        // A held key repeats its press, so only a press from up is one.
        while (key.consumeClick()) clicked = true;
        boolean playing = client.gui.screen() == null, active = client.isWindowActive();
        if (playing || !active) { menuKey = false; letGo(); }
        boolean down = active && (playing ? key.isDown() : menuKey);
        boolean pressed = active && !keyDown && (down || clicked);
        if (pressed) {
            if (!AgentKey.down()) speak(playing);
            else if (playing) hold(client, agents, now);
        }
        if (holding) {
            var looked = ringing == null ? null : Dictation.target(client, agents);
            boolean still = ringing == null ? current != null : looked != null && ringing.body().equals(looked.body());
            if (!down || !playing || !AgentKey.down() || !still) { holding = false; ringing = null; }
            else if (now - heldAt >= HOLD_MS) {
                holding = false;
                if (ringing == null) { hangUp(); Tips.learn(Tips.Tip.STOP_TALKING); }
                else { if (ringing.agent() == null) wake(ringing); else start(agents, ringing.agent(), ringing.body()); Tips.learn(Tips.Tip.TALK); }
                ringing = null;
            }
        }
        // Let go, which can be within the tick it was pressed in.
        if (talking && !chatHold && !down) { talking = false; talkedUntil = now + LET_GO_MS; }
        keyDown = down;
    }

    /** The key with the agent key: held, it starts talking with the agent you look at, or stops. */
    private void hold(Minecraft client, AgentService agents, long now) {
        // It may have been installed since, for the next press.
        if (Mouthpiece.last() == null || Mouthpiece.last().missing()) { Mouthpiece.status(); return; }
        if (current == null) {
            var looked = agents == null ? null : Dictation.target(client, agents);
            if (looked == null) { guide(); return; }
            if (!Nearby.reaches(Nearby.distance(client.level.getEntities().get(looked.body()), client.player))) { note(TOO_FAR); return; }
            ringing = looked;
        }
        noteUntil = guideUntil = 0;
        holding = true;
        heldAt = now;
    }

    /** The key alone, which is your microphone, where there is anyone to hear it. */
    private void speak(boolean playing) {
        if (current == null && !nearby.available()) {
            if (playing && Mouthpiece.available()) guide();
        } else if (pushToTalk()) {
            talking = true;
            EchoLibrary.download();
            Tips.learn(Tips.Tip.SPEAK);
        } else {
            mute();
            Tips.learn(Tips.Tip.MUTE);
        }
    }

    /** The keys that start and stop talking, as the player has them. */
    public static String talkKeys() { return AgentKey.word() + "+" + micKey(); }

    /** Whether you're holding the keys to talk or stop. */
    public static boolean holdingKeys() { return instance != null && instance.holding; }

    private static String micKey() { return instance.key.getTranslatedKeyMessage().getString(); }

    private void mute() {
        muted = !muted;
        if (!muted) EchoLibrary.download();
        UiSound.click(muted ? 1.2F : 1.6F);
    }

    /** The mouse on your microphone, for where the key types: it mutes, or with push to talk listens until let go. */
    private void micButton() {
        if (pushToTalk()) {
            chatHold = talking = true;
            EchoLibrary.download();
        } else if (current != null || nearby.available()) mute();
    }

    private void letGo() {
        if (!chatHold) return;
        chatHold = talking = false;
        talkedUntil = System.currentTimeMillis() + LET_GO_MS;
    }

    private static boolean pushToTalk() { return TooManyAgentsClientSettings.get().pushToTalk(); }

    /** Says how to talk with an agent, unless the player has unbound the agent key. */
    private void guide() { if (!AgentKey.keyName().isEmpty()) guideUntil = System.currentTimeMillis() + NOTE_MS; }
    private void note(String words) { note = words; noteUntil = System.currentTimeMillis() + NOTE_MS; }

    /** You went to dictate to the agent you're talking with, which needs no dictation. */
    void talkInstead(String agent) {
        note(pushToTalk() ? "Hold " + micKey() + " to speak" : muted ? "Tap " + micKey() + " to unmute" : name(service.get().snapshot(agent)) + " already hears you");
    }

    private void tick() {
        var client = Minecraft.getInstance();
        var agents = service.get();
        boolean world = client.level != null && client.player != null;
        if (!world || agents == null) { holding = false; ringing = null; end(null, null); }
        if (!world) {
            while (key.consumeClick()) {}
            keyDown = menuKey = talking = false;
            hints = Map.of();
            muted = true;
            noteUntil = 0;
            toWorld = null;
            nearby.clear();
            audio.listen(testing());
            audio.run(testing());
            VoiceSlots.show(null, null);
            AgentNameTags.voices(Map.of(), null, false);
            return;
        }
        long now = System.currentTimeMillis();
        // Another mode never opens your microphone by itself: you unmute it again.
        if (pushed != pushToTalk()) {
            pushed = !pushed;
            muted = true;
            talking = chatHold = false;
            talkedUntil = 0;
        }
        sharing = !Listen.NONE.id.equals(agents.otherPlayers());
        nearby.tick(client);
        Mouthpiece.tick(now);
        key(client, agents, now);
        if (current != null) follow(client, agents, current, now);
        listen(client, now);
        show(client, agents, now);
        var next = hints(client, agents, now);
        // A hint has been seen once it goes.
        for (var tip : hints.keySet()) if (!next.containsKey(tip)) Tips.seen(tip);
        hints = next;
    }

    /** The call, each tick: whether it goes on, where its voice comes from and what the agent has told it. */
    private void follow(Minecraft client, AgentService agents, Line line, long now) {
        if (line.ghost != null) return;
        var agent = agents.snapshot(line.agent);
        String state = JsonState.text(agent, "bodyState");
        line.goneAt = state.equals("present") ? 0 : line.goneAt == 0 ? now : line.goneAt;
        // Archived, or its body put away or lost for good: nobody is left to talk with.
        if (!JsonState.text(agent, "conversation").equals("active") || line.goneAt != 0 && (!state.equals("lost") || now - line.goneAt > BACK_MS)) {
            end(name(agent) + " is gone", null);
            return;
        }
        var body = body(agent);
        if (body != null) line.body = body.getUUID();
        if (line.liveAt == 0 && line.live()) line.liveAt = now;
        double distance = Nearby.distance(body, client.player);
        line.far = !Nearby.reaches(distance);
        // A voice holds for a whole call, so one chosen for the agent while you talk starts the call again with it,
        // once you and the voice have finished what you are saying.
        if (line.micOn && audio.speaking()) line.voicedAt = now;
        if (line.live() && line.call.done(now) && !saying(line, now) && !TooManyAgentsClientSettings.get().agentVoice(line.agent).equals(line.chosen)) {
            giveUnsent(line);
            var before = line.call;
            line.call = null;
            before.end();
            line.micOn = false;
            toAgent = null;
            connect(line);
        }
        // What the agent hears you say is your line of chat, filling in last in chat as it is heard, so a word it got
        // wrong shows before it acts on it. Once the agent is given it, it is said in chat like anything you type.
        String heard = line.call == null ? "" : line.call.heard();
        if (!heard.equals(line.heard)) { line.heard = heard; line.heardAt = now; }
        // While you dictate, that line is the dictation's.
        if (dictation == null || !dictation.busy()) {
            String mention = heard.isBlank() || now - line.heardAt > UNSENT_MS ? null : mentions.mention(line.agent);
            AgentChatLines.filling(mention == null ? null
                : AgentChatLines.yours(List.of(ProjectColor.tint(mention, JsonState.text(agent, "projectColor"))), Component.literal(heard)));
        }
        if (line.call == null) return;
        Nearby.place(line.call.speaker, body);
        // A dictation hushes it, so the microphone doesn't hear the voice among your words.
        line.hush = Math.clamp(line.hush + (dictating() ? -0.5F : 0.25F), 0, 1);
        line.call.speaker.gain(Nearby.loudness(distance) * line.hush);
        shift(line.theirs, line.call.speaker.level());
        if (line.theirs[BARS - 1] >= Nearby.SPEAKING) line.soundedAt = now;
        report(line, agent, now);
        if (aloud(line.agent)) asks(line, agent);
    }

    /** Which hints about the keys show now: to talk with the agent you look at, or once you do, to be heard and to stop. */
    private Map<Tips.Tip, String> hints(Minecraft client, AgentService agents, long now) {
        var hints = new java.util.EnumMap<Tips.Tip, String>(Tips.Tip.class);
        if (client.gui.screen() != null || key.isUnbound() || AgentKey.keyName().isEmpty()) return hints;
        var line = current;
        if (line == null) {
            var looked = holding || Tips.known(Tips.Tip.TALK) || !Mouthpiece.available() ? null : Dictation.target(client, agents);
            var body = looked == null ? null : client.level.getEntities().get(looked.body());
            var at = body == null || body.distanceTo(client.player) > HINT_NEAR ? null : looked.body();
            if (!java.util.Objects.equals(at, lookedAt)) { lookedAt = at; lookedSince = now; }
            if (at != null && now - lookedSince > HINT_AFTER_MS) hints.put(Tips.Tip.TALK, "Hold " + talkKeys() + " to talk with " + name(looked.shown(agents)));
        } else if (line.live() && now - line.liveAt < HINT_FOR_MS) {
            hints.put(Tips.Tip.STOP_TALKING, "Hold " + talkKeys() + " to stop talking");
            if (pushToTalk()) hints.put(Tips.Tip.SPEAK, "Hold " + micKey() + " to speak");
            else hints.put(Tips.Tip.MUTE, "Tap " + micKey() + " to mute");
            hints.keySet().removeIf(Tips::known);
        }
        return hints;
    }

    /** Shows it: the slots beside the hotbar, the agent chat's row, and who is talking on the nametags. */
    private void show(Minecraft client, AgentService agents, long now) {
        var line = current;
        boolean push = pushToTalk(), listening = push ? talking : !muted, world = toWorld != null, live = line != null && line.live(), far = line != null && line.far;
        var mic = !push && muted && ringing == null ? VoiceSlots.Mic.MUTED : world || live && line.micOn ? VoiceSlots.Mic.OPEN : VoiceSlots.Mic.SHUT;
        // What nobody hears, such as typing, doesn't show.
        shift(yours, audio.speaking() ? audio.micLevel() : 0);
        var others = new ArrayList<VoiceSlots.Someone>();
        String words = "", name = "";
        boolean wrong = false, sounding = live && now - line.soundedAt < TALKING_MS, thinking = false;
        if (line != null || ringing != null) {
            var agent = line == null ? ringing.shown(agents) : shown(agents, line);
            name = name(agent);
            // The face starts dark, so there is always some of it to clear.
            float hold = holding ? Math.clamp((now - heldAt) / (float) HOLD_MS, 0.01F, 1) : 0;
            var waiting = line == null ? null : AgentInteractions.pending(agent);
            boolean approval = waiting != null && AgentInteractions.kind(waiting).equals("approval"), ending = line != null && holding;
            thinking = line != null && (!live || line.awaiting && !sounding && waiting == null);
            String problem = live && listening ? audio.micProblem() : "";
            wrong = !ending && line != null && !problem.isEmpty();
            words = line == null ? "Talk with " + name : ending ? "Stopping" : !live ? "Connecting to " + name : !problem.isEmpty() ? problem
                : far ? TOO_FAR : approval ? "Needs your OK" : line.waiting && sounding ? "Wait for " + name : "";
            others.add(line == null ? VoiceSlots.Someone.calling(agent, hold)
                : VoiceSlots.Someone.talking(agent, sounding ? line.theirs[BARS - 1] : 0, live && !far && (sounding || thinking), thinking, far, hold, "Stop talking", this::hangUp));
        }
        for (var talker : nearby.talking()) {
            // One you silenced shows only in menus, where a click brings them back.
            if (talker.silenced() && client.gui.screen() == null) continue;
            others.add(VoiceSlots.Someone.player(talker.player(), talker.silenced() ? 0 : talker.loud(), talker.silenced(),
                (talker.silenced() ? "Hear " : "Silence ") + talker.name(), () -> nearby.silence(talker.player())));
        }
        if (words.isEmpty() && line == null && world && !audio.micProblem().isEmpty()) { words = audio.micProblem(); wrong = true; }
        if (words.isEmpty() && now < noteUntil) words = note;
        // Your microphone shows for as long as anyone is there to hear it, and always while it is open to them.
        boolean slots = !others.isEmpty() || nearby.near() || world || nearby.available() && listening;
        String click = push ? "Hold to speak" : listening ? "Mute" : "Unmute";
        var dictated = dictation == null ? null : dictation.row();
        // Once you've let go, your own microphone shows again, beside who is about to get your words.
        if (dictated != null && slots && !dictating()) {
            others.addAll(dictated.others());
            if (words.isEmpty()) { words = dictated.words(); wrong = dictated.wrong(); }
            dictated = null;
        }
        VoiceSlots.show(dictated != null ? dictated : slots || !words.isEmpty() ? new VoiceSlots.Row(slots ? mic : null, yours[yours.length - 1], others, words, wrong, click, this::micButton) : null,
            line != null ? new VoiceSlots.Call(line.agent, shown(agents, line), name, live, line.call == null ? "" : line.call.heard(), mic, yours,
                sounding ? line.theirs[BARS - 1] : 0, words, wrong, click, this::micButton, this::hangUp)
            // With only players to hear you, the agent chat shows your microphone while you use it and a little after.
            : nearby.near() && now - micUsedAt < LINGER_MS ? new VoiceSlots.Call("", new JsonObject(), "", true, "", mic, yours, 0,
                world ? "Players near you can hear you" : "Players near you can't hear you", false, click, this::micButton, null) : null);
        var levels = new HashMap<UUID, float[]>();
        nearby.levels(levels);
        if (sounding && line.body != null) levels.put(line.body, line.theirs);
        AgentNameTags.voices(levels, line == null ? null : line.body, thinking);
    }

    /** Levels with the latest added at the end and the oldest dropped. */
    static void shift(float[] levels, float latest) {
        System.arraycopy(levels, 1, levels, 0, levels.length - 1);
        levels[levels.length - 1] = latest;
    }

    /**
     * Tells the voice what the agent is doing with a request: the messages it writes on the way, and a turn that fails or ends
     * with nothing to say. While you can't hear it, only when the work starts and ends: the rest is for you to read.
     */
    private void report(Line line, JsonObject agent, long now) {
        boolean aloud = aloud(line.agent);
        var speech = JsonState.obj(agent, "speech");
        String note = JsonState.text(speech, "kind").equals("working") ? JsonState.text(speech, "text") : "";
        // Each note once, until the agent's working words go blank.
        if (note.isBlank()) line.note = "";
        else if (!note.equals(line.note)) { line.note = note; if (aloud) line.call.agent("note", note); }
        boolean failed = JsonState.text(agent, "status").equals("error");
        if (failed && !line.failed) { line.awaiting = false; line.call.agent(aloud ? "failed" : "reply", aloud ? JsonState.text(agent, "error") : ""); }
        line.failed = failed;
        boolean working = WORKING.contains(JsonState.text(agent, "status"));
        // Work you didn't ask for out loud, such as for a message you typed.
        if (working && !line.working && !line.awaiting) { line.awaiting = true; line.call.agent("step", ""); }
        line.working = working;
        if (working) line.workedAt = now;
        if (!line.awaiting) return;
        // Its reply, when it has one, comes through replied() as the turn ends. A turn can take a while to start, in a new conversation above all.
        if (working) line.worked = true;
        else if (line.worked ? now - line.workedAt > NO_REPLY_MS : now - line.askedAt > NO_START_MS) { line.awaiting = false; line.call.agent("reply", ""); }
    }

    /** Gives your microphone, while it is open, to the players near you and to the agent on the call while it is in earshot. */
    private void listen(Minecraft client, long now) {
        var line = current;
        boolean players = nearby.available();
        // With nobody left to hear it, an open microphone is muted again.
        if (line == null && !players) { muted = true; talking = false; }
        // What you dictate is for nobody else.
        boolean open = !dictating() && (pushToTalk() ? talking || now < talkedUntil : !muted);
        boolean agent = open && line != null && line.live() && !line.far, turn = agent && yourTurn(line, now);
        // What talking with an agent opened, the players hear too only once the agent does.
        boolean connecting = line != null && line.liveAt == 0 && line.wasMuted && !pushToTalk();
        toWorld = open && nearby.near() && !connecting ? client.player.getUUID() : null;
        if (line != null) {
            line.waiting = agent && !turn;
            line.micOn = turn;
            toAgent = turn ? line.call : null;
        }
        // The slots say it is blocked; what to do about it is said once in chat.
        if ((agent || toWorld != null) && !toldBlocked) {
            String blocked = toomanyagents.audio.MicrophoneAccess.problem();
            if (!blocked.isEmpty()) { AgentMentions.error(blocked); toldBlocked = true; }
        }
        // With push to talk it is ready for the whole conversation, as opening it takes longer than your first word.
        if (open && (line != null || nearby.near()) || line != null && pushToTalk()) micUsedAt = now;
        boolean listening = (line != null || players) && now - micUsedAt < LINGER_MS;
        audio.listen(listening || testing());
        audio.run(line != null || listening || testing() || nearby.audible() || devRun);
    }

    /** Whether the player tests the microphone in the settings. */
    private static boolean testing() { return Minecraft.getInstance().gui.screen() instanceof toomanyagents.ui.TooManyAgentsSettingsScreen settings && settings.testingMicrophone(); }

    /** Whether the agent can hear you now. Without echo cancellation the microphone hears its voice too, so you take turns. */
    private boolean yourTurn(Line line, long now) {
        if (pushToTalk() || audio.cancelling()) return true;
        if (!audio.sounding()) {
            line.soundingSince = 0;
            if (audio.speaking()) line.spokeAt = now;
            return true;
        }
        if (line.soundingSince == 0) line.soundingSince = now;
        // A voice that murmurs while you talk, or starts over your last words, doesn't cut you off.
        return line.soundingSince - line.spokeAt < 400 && now - line.soundingSince < KEEPS_FLOOR_MS;
    }

    private void start(AgentService agents, String agent, UUID body) {
        // A turn that failed before you started talking is old news.
        var line = new Line(agent, body, JsonState.text(agents.snapshot(agent), "status").equals("error"), muted);
        open(line);
        connect(line);
    }

    /** Starts talking with the waiting ghost, which spawns with nothing to do yet, once Mouthpiece has said calls can be made. */
    private void wake(Dictation.Listener ghost) {
        var draft = SpawnGhost.waiting();
        var line = new Line(JsonState.text(draft, "newAgentId"), ghost.body(), false, muted);
        line.ghost = draft;
        open(line);
        var game = Minecraft.getInstance();
        Mouthpiece.status().thenComposeAsync(talk -> {
            if (current != line) return CompletableFuture.completedFuture("");
            if (!talk.available()) throw new IllegalStateException(talk.problem());
            var spawned = SpawnGhost.wake(ghost.placement());
            if (spawned == null) end(name(draft) + " is gone", null);
            return spawned == null ? CompletableFuture.completedFuture("") : spawned;
        }, game).whenCompleteAsync((id, failure) -> {
            if (current != line) return;
            if (failure != null) { end(null, Errors.sentence(failure)); return; }
            line.ghost = null;
            connect(line);
        }, game);
    }

    /** The agent as its face and name are shown, which until it has spawned are its ghost's. */
    private static JsonObject shown(AgentService agents, Line line) { return line.ghost != null ? line.ghost : agents.snapshot(line.agent); }

    private void open(Line line) {
        current = line;
        muted = false;
        noteUntil = guideUntil = 0;
        UiSound.click(1.6F);
        EchoLibrary.download();
    }

    /** Starts the conversation's call, once Mouthpiece has said calls can be made. */
    private void connect(Line line) {
        var agents = service.get();
        String agent = line.agent;
        // The end of its conversation, so its voice carries on from where things stand. The voice still starts without it.
        var query = new JsonObject();
        query.addProperty("segmentLimit", "40");
        var history = agents.transcript(agent, query).handle((transcript, failure) -> failure == null ? history(transcript) : new JsonArray());
        Mouthpiece.status().thenCombine(history, (talk, turns) -> Map.entry(talk, turns)).whenComplete((got, failure) -> Minecraft.getInstance().execute(() -> {
            var latest = this.service.get();
            // Ended, or out of the world, before Mouthpiece answered.
            if (current != line || latest == null) return;
            var talk = failure == null ? got.getKey() : null;
            if (failure != null) end(null, Errors.sentence(failure));
            else if (!talk.available()) end(null, talk.problem());
            else {
                java.net.URI address;
                try { address = BbSetup.get().connection().address(); }
                catch (IllegalStateException notConnected) { end(null, notConnected.getMessage()); return; }
                var snapshot = latest.snapshot(agent);
                line.chosen = TooManyAgentsClientSettings.get().agentVoice(agent);
                line.call = new Call(address, name(snapshot), about(snapshot, line.body), got.getValue(), WORKING.contains(JsonState.text(snapshot, "status")), Mouthpiece.voice(agent, talk), this);
                // The players around the agent hear it too, where you share what your agents say.
                line.call.speaker.tap(pcm -> { if (sharing && line.body != null) nearby.speakAs(line.body, pcm); });
            }
        }));
    }

    /** The latest messages of an agent's conversation, oldest first, as Mouthpiece takes them. */
    private static JsonArray history(JsonObject transcript) {
        var rows = JsonState.array(transcript, "rows");
        var turns = new java.util.ArrayDeque<JsonObject>();
        for (int i = rows.size() - 1; i >= 0 && turns.size() < HISTORY; i--) {
            var row = rows.get(i).getAsJsonObject();
            String role = JsonState.text(row, "role"), text = JsonState.text(row, "text");
            if (JsonState.text(row, "kind").equals("conversation") && !text.isBlank() && (role.equals("user") || role.equals("assistant")))
                turns.addFirst(JsonState.object("role", role.equals("user") ? "user" : "agent", "text", text));
        }
        var history = new JsonArray();
        turns.forEach(history::add);
        return history;
    }

    /** Starts talking with this agent from its chat, if you aren't talking with one. */
    public static void talk(String agent) {
        var agents = instance.service.get();
        if (agents == null || instance.current != null || !problem(agent).isEmpty()) return;
        // Heard from anywhere, it can be out of sight.
        var body = body(agents.snapshot(agent));
        instance.start(agents, agent, body == null ? null : body.getUUID());
    }

    /** Why you can't talk with this agent now, or empty, also while Mouthpiece hasn't answered yet. */
    public static String problem(String agent) {
        var talk = Mouthpiece.last();
        if (talk != null && !talk.available()) return talk.problem();
        return near(instance.service.get(), agent) ? "" : TOO_FAR;
    }

    /** Whether the agent is within earshot. */
    private static boolean near(AgentService agents, String agent) {
        return agents != null && Nearby.reaches(Nearby.distance(body(agents.snapshot(agent)), Minecraft.getInstance().player));
    }

    /** Whether there is anyone to talk with out loud: agents, through Mouthpiece, or players near you. */
    public static boolean used() { return Mouthpiece.last() == null || !Mouthpiece.last().missing() || TooManyAgentsClientSettings.get().playerVoices(); }

    /** The agent's body, or null where there is none in sight. */
    private static Entity body(JsonObject agent) {
        var client = Minecraft.getInstance();
        if (client.level == null) return null;
        try { return client.level.getEntities().get(UUID.fromString(JsonState.text(JsonState.obj(agent, "body"), "entityUuid"))); }
        catch (IllegalArgumentException noBody) { return null; }
    }

    private static String name(JsonObject agent) {
        String name = JsonState.text(agent, "name");
        return name.isBlank() ? "The agent" : name;
    }

    /** Who the agent is and where the player meets it, said to the agent, for the voice that speaks as it. */
    private static String about(JsonObject agent, UUID body) {
        var client = Minecraft.getInstance();
        var entity = body == null ? null : client.level.getEntities().get(body);
        String who = client.player.getName().getString(), mob = entity == null ? "" : entity.getType().getDescription().getString().toLowerCase(java.util.Locale.ROOT);
        String as = mob.isEmpty() ? "" : " as a " + mob, project = JsonState.text(agent, "projectName"), title = JsonState.text(agent, "taskTitle");
        return (JsonState.flag(agent, "minecraftAccess")
                ? "You are an AI agent playing in " + who + "'s Minecraft world" + as + ", with a body of your own: you see the world, move, build, mine and fight."
                : "You are an AI coding agent" + (project.isBlank() ? "" : " working on the project " + project) + ", and you have a body in " + who + "'s Minecraft world" + as + ".")
            + " " + who + " is the player, standing near you in the game and talking to you out loud."
            // Called its task, the voice would set about it by itself: greet, or tell the joke once more.
            + (title.isBlank() ? "" : " Your conversation with them is titled \"" + title + "\".");
    }

    /**
     * Ends the conversation as the player chose: what they said that the agent hasn't been
     * given yet goes to it first, as everything else they said did.
     */
    private void hangUp() {
        var line = current;
        if (line == null) return;
        giveUnsent(line);
        end("Stopped talking", null);
    }

    /** Whether you are saying something that Mouthpiece hasn't given the agent yet. Its first words take a moment to be understood. */
    private static boolean saying(Line line, long now) {
        return now - line.voicedAt < UNDERSTOOD_MS || !line.call.heard().isBlank() && now - line.heardAt < UNSENT_MS;
    }

    /** Gives the agent what you said that Mouthpiece hasn't given it yet. */
    private void giveUnsent(Line line) {
        // As the call has it now, since Mouthpiece may have given it to the agent since the last tick.
        String heard = line.live() ? line.call.heard() : "";
        if (heard.isBlank() || System.currentTimeMillis() - line.heardAt > UNSENT_MS) return;
        if (!STOP.matcher(heard.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}]+", " ").strip()).matches()) request(line.call, heard, "");
        // With no work under way it was the voice they meant.
        else if (line.awaiting || line.working) stop(line.call);
    }

    /** Ends the conversation: words say so beside the hotbar, and an error, which can be long, says in chat what went wrong. */
    private void end(String words, String error) {
        var line = current;
        if (line == null) return;
        current = null;
        if (line.call != null) line.call.end();
        toAgent = null;
        muted |= line.wasMuted;
        talking = chatHold = false;
        talkedUntil = 0;
        if (dictation == null || !dictation.busy()) AgentChatLines.filling(null);
        UiSound.click(1.2F);
        if (words != null) note(words);
        if (error != null) AgentMentions.error(error);
    }

    /** The voice hears you now. */
    void live(Call call) { if (current != null && current.call == call) UiSound.click(2F); }

    /**
     * Gives the agent what you said as your message, or as your answer to the question it waits on, once it has what you said
     * before: your first words can start its conversation, which takes a while and takes no others meanwhile. note is for the
     * agent alone.
     */
    void request(Call call, String text, String note) {
        var agents = service.get();
        var line = current;
        if (agents == null || line == null || line.call != call) return;
        mentions.said(line.agent, text);
        line.awaiting = true;
        line.worked = false;
        line.askedAt = System.currentTimeMillis();
        var game = Minecraft.getInstance();
        line.given = line.given.handle((before, failure) -> null).thenComposeAsync(before -> give(agents, line, text, note), game).whenCompleteAsync((given, failure) -> {
            if (failure == null) return;
            line.awaiting = false;
            // Its voice says so, unless these were your last words as the conversation ended.
            if (current == line && line.call == call) call.agent("failed", Errors.sentence(failure));
            else AgentMentions.error("What you said last didn't reach " + name(agents.snapshot(line.agent)) + ". " + Errors.sentence(failure));
        }, game);
    }

    private CompletableFuture<?> give(AgentService agents, Line line, String text, String note) {
        if (line.untold.isEmpty()) line.untold = note;
        var waiting = AgentInteractions.pending(agents.snapshot(line.agent));
        var answer = waiting == null ? null : AgentInteractions.answerSpoken(agents, line.agent, waiting, text);
        if (answer != null) return answer;
        return agents.sendMention(line.agent, text, line.untold).thenRunAsync(() -> {
            line.untold = "";
            // It got your words, but they were no answer, and it is still held up.
            if (waiting != null && line.call != null) line.call.agent("asks", AgentInteractions.kind(waiting).equals("approval") ? "I still need you to press the button in chat." : "I still need your answer in chat.");
        }, Minecraft.getInstance());
    }

    /** You asked for the agent's work to stop, once it has what you said before: that can still be starting its work. */
    void stop(Call call) {
        var agents = service.get();
        var line = current;
        if (agents == null || line == null || line.call != call) return;
        line.awaiting = false;
        var game = Minecraft.getInstance();
        line.given = line.given.handle((before, failure) -> null).thenComposeAsync(before -> agents.interrupt(line.agent), game).whenCompleteAsync((done, failure) -> {
            line.awaiting = false;
            if (current == line && line.call == call) call.agent(failure == null ? "stopped" : "failed", failure == null ? "" : "It could not be stopped: " + Errors.sentence(failure));
            else if (failure != null) AgentMentions.error(name(agents.snapshot(line.agent)) + " could not be stopped. " + Errors.sentence(failure));
        }, game);
    }

    /** The call ended: error says why, as the player reads it, unless someone ended it or it was quiet for long. */
    void ended(Call call, String error, boolean quiet) {
        if (current != null && current.call == call) end(quiet ? "Quiet for a while, stopped talking" : error == null ? "Stopped talking" : null, error);
    }

    /** The game's volume for voices. */
    private static float volume() {
        var options = Minecraft.getInstance().options;
        return options.getSoundSourceVolume(SoundSource.MASTER) * options.getSoundSourceVolume(SoundSource.VOICE);
    }

    /** Where your head is, for hearing the voice from where it stands, at the game's volume for voices. */
    private void ears() {
        var client = Minecraft.getInstance();
        if (client.player == null || !audio.running()) return;
        var eye = client.player.getEyePosition(1);
        var look = client.player.getViewVector(1);
        var up = client.player.getUpVector(1);
        audio.ears(new VoiceAudio.Ears((float) eye.x, (float) eye.y, (float) eye.z, (float) look.x, (float) look.y, (float) look.z,
            (float) up.x, (float) up.y, (float) up.z, volume(), client.options.soundDevice().get(), client.options.directionalAudio().get()));
    }

    // Development, for tools/game.

    /** Starts talking with this agent, or ends talking with it. */
    void devToggle(String agent) {
        var agents = service.get();
        if (agents == null) throw new IllegalStateException("No world is open.");
        var line = current;
        hangUp();
        if (line != null && line.agent.equals(agent)) return;
        UUID body = agents.bodies().entrySet().stream().filter(entry -> entry.getValue().equals(agent)).map(Map.Entry::getKey).findFirst()
            .orElseThrow(() -> new IllegalStateException("That agent has no body in this world."));
        start(agents, agent, body);
    }

    private VoiceAudio.Speaker devSpeaker;
    private boolean devRun;

    /** The sound without a conversation. */
    void devAudio(JsonObject request) throws Exception {
        if (request.has("silent")) audio.testSilent(request.get("silent").getAsBoolean());
        if (request.has("access")) { toomanyagents.audio.MicrophoneAccess.pretend(request.get("access").getAsInt()); toldBlocked = false; }
        if (request.has("mic")) TooManyAgentsClientSettings.get().setPushToTalk(request.get("mic").getAsString().equals("push"));
        if (request.has("master")) Minecraft.getInstance().options.getSoundSourceOptionInstance(SoundSource.MASTER).set(request.get("master").getAsDouble());
        if (request.has("run")) devRun = request.get("run").getAsBoolean();
        if (request.has("download")) EchoLibrary.download();
        if (request.has("play")) {
            var player = Minecraft.getInstance().player;
            var eye = player.getEyePosition(1);
            var ahead = eye.add(player.getViewVector(1).scale(request.has("distance") ? request.get("distance").getAsDouble() : 3));
            var look = player.getViewVector(1);
            var up = player.getUpVector(1);
            audio.ears(new VoiceAudio.Ears((float) eye.x, (float) eye.y, (float) eye.z, (float) look.x, (float) look.y, (float) look.z,
                (float) up.x, (float) up.y, (float) up.z, request.has("volume") ? request.get("volume").getAsFloat() : 0, "", false));
            if (devSpeaker != null) devSpeaker.close();
            devSpeaker = audio.speaker();
            devSpeaker.at(ahead.x, ahead.y, ahead.z);
            try (var source = javax.sound.sampled.AudioSystem.getAudioInputStream(new java.io.File(request.get("play").getAsString()));
                 var pcm = javax.sound.sampled.AudioSystem.getAudioInputStream(new javax.sound.sampled.AudioFormat(VoiceAudio.RATE, 16, 1, true, false), source)) {
                devSpeaker.play(pcm.readAllBytes());
            }
        }
    }

    /** The conversation as it stands, as a list of none or one, and the microphone. */
    JsonObject devState() {
        var calls = new JsonArray();
        var line = current;
        if (line != null) {
            var call = JsonState.object("agent", line.agent, "phase", line.call == null ? "asking" : line.call.phase().name().toLowerCase(java.util.Locale.ROOT),
                "near", !line.far, "awaiting", line.awaiting, "hearsYou", line.micOn);
            if (line.call != null) {
                call.addProperty("voice", line.call.voice());
                call.addProperty("heard", line.call.heard());
                call.addProperty("said", line.call.said());
                call.addProperty("saying", line.call.saying());
                call.addProperty("level", line.call.speaker.level());
            }
            calls.add(call);
        }
        return JsonState.object("calls", calls, "micLevel", audio.micLevel(), "micDecibels", audio.micDecibels(), "speaking", audio.speaking(), "micProblem", audio.micProblem(), "cancelling", audio.cancelling(),
            "sounding", audio.sounding(), "muted", muted, "talking", talking, "ringing", ringing != null, "players", nearby.available(), "near", nearby.near(),
            "toPlayers", toWorld != null, "hearing", String.join(", ", nearby.talking().stream().map(Nearby.Talker::name).toList()),
            "dictating", dictation != null && dictation.busy(), "running", audio.running(),
            "echo", EchoLibrary.state().name().toLowerCase(java.util.Locale.ROOT));
    }
}
