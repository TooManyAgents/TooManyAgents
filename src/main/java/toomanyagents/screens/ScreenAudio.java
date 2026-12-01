package toomanyagents.screens;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.cef.browser.ScreenBrowser;
import org.cef.callback.CefQueryCallback;
import toomanyagents.LocalState;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * A screen's sound, heard from where the player is. Chromium plays each page itself; audio.js puts everything a frame
 * plays through one gain and one pan, and this sets them: quieter with distance, to the side the screen is on, at the
 * player's Screen volume under Minecraft's master volume. A screen is muted until its player turns its sound on. Another
 * player's shared screen sounds the same way, from a hidden page that plays what they send (ScreenHearing). Client
 * thread only, except where noted.
 */
final class ScreenAudio {
    /** Full volume within this many blocks of the page; beyond, half for each doubling, fading out at the live distance. */
    private static final double NEAR = 4;
    /** How far a sound beside the player goes to that side. At 1 the other ear would hear nothing. */
    private static final double WIDTH = 0.8;
    /** Closer to the page than this, its sound is around the player rather than to one side. */
    private static final double AROUND = 1.5;

    static final String SCRIPT = Chromium.script("audio.js");

    /** The most queries one browser's frames can have waiting. A page has a few frames; a page can also ask. */
    private static final int MAX_WAITING = 64;

    /**
     * A browser's sound: the gain and pan its frames were last sent, the recording they were told to make for
     * listeners, and the queries of the frames that have them.
     */
    static final class Sound {
        final Map<Long, CefQueryCallback> frames = new HashMap<>();
        double gain, pan;
        int recording;
        private String sent;
    }
    private static final Map<ScreenBrowser, Sound> sounds = new WeakHashMap<>();

    private ScreenAudio() {}

    /**
     * A frame has something to play and asks for a gain and pan other than the ones it heard. The answer comes now, or
     * when they change, and only the frame's own script hears it. A query is answered once, so the frame asks again
     * after each. Any thread.
     */
    static void listen(ScreenBrowser browser, long query, String heard, CefQueryCallback frame) {
        Minecraft.getInstance().execute(() -> {
            var sound = sounds.computeIfAbsent(browser, key -> new Sound());
            if (sound.sent != null && !sound.sent.equals(heard)) frame.success(sound.sent);
            else if (sound.frames.size() < MAX_WAITING) sound.frames.put(query, frame);
            else frame.failure(1, "Too many frames are waiting for sound.");
        });
    }

    /** A frame that navigated or closed. Any thread. */
    static void cancelled(ScreenBrowser browser, long query) {
        Minecraft.getInstance().execute(() -> {
            var sound = sounds.get(browser);
            if (sound != null) sound.frames.remove(query);
        });
    }

    static Sound sound(ScreenBrowser browser) { return browser == null ? null : sounds.get(browser); }

    /** The screens whose sound the player turned on in this world, by id, kept with the player's records of it. */
    private static final Set<String> unmuted = new HashSet<>();
    private static String world;
    private static Path file;

    private static Set<String> unmuted() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        String current = server != null ? LocalState.openWorldId(server) : GuestScreens.world();
        if (Objects.equals(current, world)) return unmuted;
        world = current;
        unmuted.clear();
        // A host can name its world anything; only a real id has a folder here.
        try { file = current == null ? null : LocalState.world(current).resolve("screen-sound.json"); }
        catch (IllegalArgumentException invalid) { file = null; }
        if (file != null && LocalState.read(file).get("unmuted") instanceof JsonArray ids)
            for (var id : ids) if (id.isJsonPrimitive()) unmuted.add(id.getAsString());
        return unmuted;
    }

    /**
     * Whether the screen is silent: the player's choice for their own and for a page shared with them as a link, which
     * plays here; its owner's for one shared live.
     */
    static boolean muted(ScreenView view) {
        return view.owned || ScreenLink.linked(view) ? !unmuted().contains(view.entry.screen().id()) : !ScreenHearing.heard(view);
    }

    static void toggle(ScreenView view) {
        String id = view.entry.screen().id();
        if (!unmuted().remove(id)) unmuted.add(id);
        if (file == null) return;
        var ids = new JsonArray();
        unmuted.forEach(ids::add);
        var data = new JsonObject();
        data.add("unmuted", ids);
        LocalState.writeLater(file, data);
    }

    /**
     * Answers the view's waiting frames with their gain and pan, and what to record, when any has changed. A muted
     * screen records nothing, so it is silent for those it is shared with too.
     */
    static void tick(ScreenView view) {
        tick(view, view.browser, view.share == null || muted(view) ? 0 : view.share.recording);
    }

    /** The same for a browser playing the view's sound. Recording is ScreenShare's number, 0 for none. */
    static void tick(ScreenView view, ScreenBrowser browser, int recording) {
        var sound = sound(browser);
        if (sound == null) return;
        var mc = Minecraft.getInstance();
        //? if >=26.3 {
        var camera = mc.gameRenderer.mainCamera();
        Vec3 eye = camera.position(), left = new Vec3(camera.leftVector());
        //?} else {
        /*var camera = mc.gameRenderer.getMainCamera();
        Vec3 eye = camera.getPosition(), left = new Vec3(camera.getLeftVector());
        *///?}
        Vec3 toPage = view.nearest(eye).subtract(eye);
        double distance = toPage.length();
        // A screen an agent holds awake can be in another dimension, and needn't have been drawn yet.
        boolean here = view.entry.dimension().equals(mc.level.dimension().identifier().toString());
        double gain = !here || muted(view) ? 0 : Math.min(1, NEAR / distance) * Math.max(0, 1 - Math.pow(distance / ScreenViews.LIVE_DISTANCE, 2))
            * mc.options.getSoundSourceVolume(SoundSource.MASTER) * TooManyAgentsClientSettings.get().screenVolume() / 100.0;
        double pan = distance < 1e-6 ? 0 : -toPage.dot(left) / distance * WIDTH * Math.min(1, distance / AROUND);
        // Rounded to steps too small to hear, so a player standing still sends nothing, nor does a silent screen.
        gain = Math.round(gain * 10000) / 10000.0;
        pan = gain == 0 ? 0 : Math.round(pan * 100) / 100.0;
        if (sound.sent != null && gain == sound.gain && pan == sound.pan && recording == sound.recording) return;
        sound.gain = gain;
        sound.pan = pan;
        sound.recording = recording;
        sound.sent = String.format(Locale.ROOT, "%.4f,%.2f,%d", gain, pan, recording);
        for (var frame : sound.frames.values()) frame.success(sound.sent);
        sound.frames.clear();
    }
}
