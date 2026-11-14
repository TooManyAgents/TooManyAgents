package toomanyagents.screens;

import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import org.cef.browser.ScreenBrowser;
import org.cef.callback.CefQueryCallback;

/**
 * Another player's shared screen as this client hears it. Its owner decides whether it sounds: while they have its
 * sound on, their page records it and the host relays it to the players near enough to hear. When sound comes, a
 * hidden page plays it (sound.js) and ScreenAudio sets its gain and pan from where this player stands; a screen that
 * sends none has no page here. The sound comes from another player, so it is only decoded there, in Chromium's
 * sandbox; here it is only passed on. Client thread, except where noted.
 */
final class ScreenHearing {
    /** Beside the blank page a built-in browser starts on, so both are one site and need one process. */
    static final String FILES = "tma://files/_app/", PAGE = FILES + "sound.html";
    /** The most chunks kept for a page that stopped asking for them, a few seconds' worth. */
    private static final int MAX_QUEUED = 256;
    /** A hidden page that has had no sound for this long closes: the screen was muted, or its page went quiet. */
    private static final long QUIET_NANOS = 5_000_000_000L;

    /**
     * The hidden page while sound comes, whether it has been let play, the chunks it hasn't had and its waiting
     * query, when sound last came and was last asked to start again, and how the page says it keeps up.
     */
    static final class State {
        private ScreenBrowser browser;
        private boolean playing;
        private final ArrayDeque<String> chunks = new ArrayDeque<>();
        private CefQueryCallback waiting;
        private long heardAt, askedAt;
        final ScreenStream.Meter received = new ScreenStream.Meter();
        private int behindMs, stalls, jumps;
    }

    private ScreenHearing() {}

    /** Whether the screen's sound is coming and playing here. */
    static boolean heard(ScreenView view) { return view.hearing != null && view.hearing.browser != null; }

    /**
     * Listens while the screen is shared live and near enough to hear. Sharing is known by its picture, so a screen not
     * yet seen isn't heard.
     */
    static void tick(ScreenView view, boolean tracked, double distance) {
        if (!tracked || distance > ScreenViews.LIVE_DISTANCE || !ScreenPicture.shown(view)) {
            closed(view);
            return;
        }
        var state = view.hearing;
        if (state == null) {
            // Sound is asked for once there is a browser to play it; asking starts the owner's recording afresh.
            if (Chromium.phase() != Chromium.Phase.READY) {
                Chromium.start();
                return;
            }
            state = view.hearing = new State();
            send(view.entry.entity(), true);
        }
        if (state.browser == null) {
            if (state.chunks.isEmpty()) return;
            state.browser = Chromium.hear();
            state.browser.createImmediately();
        } else if (System.nanoTime() - state.heardAt > QUIET_NANOS) {
            quiet(state);
            return;
        }
        ScreenAudio.tick(view, state.browser, 0);
    }

    /** A chunk of sound from the host: a track number, 1 if it starts its stream, then WebM bytes. */
    static void receive(ScreenStream.Message message) {
        var view = ScreenViews.existing(message.screen());
        var state = view == null || view.owned ? null : view.hearing;
        if (state == null) {
            send(message.screen(), false);
            return;
        }
        var data = message.data();
        if (data.length < 3 || (data[0] & 0xFF) >= ScreenStream.MAX_TRACKS) return;
        state.received.add(data.length, 0);
        long now = System.nanoTime();
        // A stream can only be joined where it starts. One that goes on after this page closed is asked to start
        // again, by listening afresh.
        if (state.browser == null && state.chunks.isEmpty() && (data[1] & 1) == 0) {
            if (now - state.askedAt < 1_000_000_000L) return;
            state.askedAt = now;
            send(message.screen(), false);
            send(message.screen(), true);
            return;
        }
        state.heardAt = now;
        // A page that stopped asking is replaced, and listens afresh.
        if (state.chunks.size() >= MAX_QUEUED) {
            closed(view);
            return;
        }
        state.chunks.add((data[0] & 0xFF) + "," + (data[1] & 1) + "," + Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(data, 2, data.length)));
        answer(state);
    }

    /**
     * The hidden page asks for what has come, saying how far behind the newest sound it plays and how often it has
     * stalled or jumped. Its first ask gives it the activation a page needs to play, as no one uses it. Any thread.
     */
    static void pull(ScreenBrowser browser, String report, CefQueryCallback query) {
        Minecraft.getInstance().execute(() -> {
            var view = ScreenViews.views().stream().filter(candidate -> candidate.hearing != null && candidate.hearing.browser == browser).findFirst().orElse(null);
            if (view == null) {
                query.failure(1, "No sound for this page.");
                return;
            }
            var state = view.hearing;
            var numbers = report.split(",");
            try {
                state.behindMs = Integer.parseInt(numbers[0]);
                state.stalls = Integer.parseInt(numbers[1]);
                state.jumps = Integer.parseInt(numbers[2]);
            } catch (RuntimeException ignored) {}
            if (!state.playing) {
                state.playing = true;
                browser.devTools("Runtime.evaluate", "{\"expression\":\"0\",\"userGesture\":true}");
            }
            if (state.waiting != null) state.waiting.failure(1, "Asked again.");
            state.waiting = query;
            answer(state);
        });
    }

    private static void answer(State state) {
        if (state.waiting == null || state.chunks.isEmpty()) return;
        state.waiting.success(String.join(" ", state.chunks));
        state.chunks.clear();
        state.waiting = null;
    }

    /** No sound comes any more: the hidden page closes until some does. */
    private static void quiet(State state) {
        if (state.waiting != null) state.waiting.failure(1, "Closed.");
        state.waiting = null;
        state.chunks.clear();
        Chromium.close(state.browser);
        state.browser = null;
        state.playing = false;
    }

    /** Stops hearing the screen, as it goes out of hearing or the view closes: no page, nothing kept, no more sent. */
    static void closed(ScreenView view) {
        var state = view.hearing;
        if (state == null) return;
        send(view.entry.entity(), false);
        if (state.browser != null) quiet(state);
        view.hearing = null;
    }

    private static void send(UUID screen, boolean on) {
        if (Minecraft.getInstance().getConnection() != null) PacketDistributor.sendToServer(new ScreenStream.Message(screen, ScreenStream.Op.LISTEN, on));
    }

    /** A meter's numbers as chunks rather than frames. */
    static JsonObject chunks(ScreenStream.Meter meter) {
        var json = meter.json();
        json.add("chunksPerSecond", json.remove("fps"));
        json.remove("meanMs");
        json.remove("maxMs");
        json.remove("lastMs");
        json.add("chunks", json.remove("frames"));
        return json;
    }

    static JsonObject json(ScreenView view) {
        var json = new JsonObject();
        var state = view.hearing;
        json.addProperty("listening", state != null);
        json.addProperty("page", state != null && state.browser != null);
        if (state == null) return json;
        json.add("received", chunks(state.received));
        json.addProperty("queued", state.chunks.size());
        json.addProperty("behindMs", state.behindMs);
        json.addProperty("stalls", state.stalls);
        json.addProperty("jumps", state.jumps);
        var sound = ScreenAudio.sound(state.browser);
        if (sound != null) {
            json.addProperty("gain", sound.gain);
            json.addProperty("pan", sound.pan);
        }
        return json;
    }
}
