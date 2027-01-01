package toomanyagents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.concurrent.CompletionStage;
import net.minecraft.client.Minecraft;
import toomanyagents.audio.VoiceAudio;

/**
 * One voice call's connection to Mouthpiece, the BB plugin that runs the voice. The game streams the microphone in and plays
 * the voice that comes back; everything else about the voice (its model, its provider, what it is told to do) is
 * Mouthpiece's. They speak Mouthpiece's call protocol, version 1 (PROTOCOL.md in bb-plugin-mouthpiece): JSON text messages, and audio as
 * 16-bit mono PCM at 48 kHz in binary ones. The agent is reached by the game, not by Mouthpiece: Mouthpiece asks for each message
 * to it with {@code request}, and hears what it did from {@link #agent}.
 *
 * Messages it doesn't know are ignored, so Mouthpiece can grow without the mod. What it tells {@link Calls} arrives on the
 * game thread.
 */
final class Call implements WebSocket.Listener {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    // Microphone audio waiting to go out. More than this is a stalled connection, and old speech isn't worth sending late.
    private static final int MOST_AUDIO_WAITING = 10;

    enum Phase { CONNECTING, LIVE, ENDED }

    final VoiceAudio.Speaker speaker = VoiceAudio.get().speaker();
    private final Calls calls;
    // Messages waiting to go out: JSON text, or audio. Guarded by itself, as are the socket and the phase's changes.
    private final ArrayDeque<Object> outbox = new ArrayDeque<>();
    private final StringBuilder text = new StringBuilder();
    private final ByteArrayOutputStream audio = new ByteArrayOutputStream();
    private WebSocket socket;
    // A message is on its way, and the connection was closed once the call ended and its outbox was sent.
    private boolean sending, closed;
    private volatile Phase phase = Phase.CONNECTING;
    // The game thread's from here: what the call last said of itself.
    private String heard = "", said = "", voice = "";
    private boolean saying;
    // When the agent last gave the voice something to say, or the voice last finished saying something.
    private long busyAt;

    /**
     * Starts a call with the agent of this name. about is a sentence or two on who the agent is, history the latest of its
     * conversation as {role: "user" or "agent", text}, oldest first, working whether it is in the middle of a turn, and
     * voice the voice to ask for, or empty.
     */
    Call(URI address, String name, String about, com.google.gson.JsonArray history, boolean working, String voice, Calls calls) {
        this.calls = calls;
        var who = JsonState.object("kind", "client", "name", name, "about", about, "working", working);
        who.add("history", history);
        var start = JsonState.object("type", "start", "protocol", Mouthpiece.PROTOCOL, "agent", who);
        if (!voice.isBlank()) start.addProperty("voice", voice);
        send(start.toString());
        var url = URI.create("ws://" + address.getAuthority() + "/api/v1/plugins/" + Mouthpiece.PLUGIN + "/http/call");
        Mouthpiece.HTTP.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5)).buildAsync(url, this).whenComplete((opened, failure) -> {
            if (failure != null) { finish("BB didn't answer. Try again."); return; }
            synchronized (outbox) {
                socket = opened;
                if (phase != Phase.ENDED) pump();
                else { closed = true; opened.abort(); }
            }
        });
    }

    Phase phase() { return phase; }
    /** What the player said that the agent hasn't been given yet. */
    String heard() { return heard; }
    /** The voice's line, as far as it has said it, and whether it is still saying it. */
    String said() { return said; }
    boolean saying() { return saying; }
    /** Whether the voice has said all it was given: it begins on its next line within this long, or never. */
    boolean done(long now) { return !saying && now - busyAt > 3_500; }
    /** The voice the call got, or empty when Mouthpiece didn't say. */
    String voice() { return voice; }

    /** The player's voice, 20 ms of it. Any thread. */
    void audio(byte[] pcm) { if (phase == Phase.LIVE) send(pcm); }

    /** What the agent did: a step, note, reply, asks, failed or stopped, as the protocol names them. */
    void agent(String event, String text) {
        if (!text.isBlank()) busyAt = System.currentTimeMillis();
        if (phase != Phase.ENDED) send(JsonState.object("type", "agent", "event", event, "text", text).toString());
    }

    /** Hangs up. What the player said last is the game's to give the agent, so Mouthpiece needn't. */
    void end() {
        if (phase == Phase.ENDED) return;
        send("{\"type\":\"end\",\"drop\":true}");
        finish(null);
    }

    private void finish(String error) { finish(error, false); }

    private void finish(String error, boolean quiet) {
        synchronized (outbox) {
            if (phase == Phase.ENDED) return;
            phase = Phase.ENDED;
            // What is already going out, such as the goodbye, still goes; then the connection closes.
            outbox.removeIf(message -> message instanceof byte[]);
            pump();
        }
        speaker.flush();
        speaker.close();
        Minecraft.getInstance().execute(() -> calls.ended(this, error, quiet));
    }

    private void send(Object message) {
        synchronized (outbox) {
            if (closed) return;
            if (message instanceof byte[]) {
                int waiting = 0;
                for (var each : outbox) if (each instanceof byte[]) waiting++;
                if (waiting >= MOST_AUDIO_WAITING) outbox.removeIf(each -> each instanceof byte[]);
            }
            outbox.add(message);
            pump();
        }
    }

    // A WebSocket takes one message at a time. Once the call has ended and its last messages are sent, it closes.
    private void pump() {
        if (sending || socket == null || closed) return;
        var message = outbox.poll();
        if (message == null) {
            if (phase == Phase.ENDED) { closed = true; socket.sendClose(WebSocket.NORMAL_CLOSURE, "").whenComplete((done, failure) -> socket.abort()); }
            return;
        }
        sending = true;
        var sent = message instanceof String json ? socket.sendText(json, true) : socket.sendBinary(ByteBuffer.wrap((byte[]) message), true);
        sent.whenComplete((done, failure) -> {
            synchronized (outbox) {
                sending = false;
                if (failure == null) pump();
                // A connection that failed to send is done with, whether or not the call had already ended.
                else { closed = true; outbox.clear(); socket.abort(); }
            }
            if (failure != null) finish("The connection to BB dropped. Start talking again.");
        });
    }

    @Override public CompletionStage<?> onText(WebSocket from, CharSequence data, boolean last) {
        text.append(data);
        if (last) {
            String message = text.toString();
            text.setLength(0);
            try { received(JsonParser.parseString(message).getAsJsonObject()); }
            catch (RuntimeException malformed) { LOG.warn("Mouthpiece sent a message the call couldn't read"); }
        }
        from.request(1);
        return null;
    }

    @Override public CompletionStage<?> onBinary(WebSocket from, ByteBuffer data, boolean last) {
        byte[] piece = new byte[data.remaining()];
        data.get(piece);
        if (last && audio.size() == 0) speaker.play(piece);
        else {
            audio.writeBytes(piece);
            if (last) { speaker.play(audio.toByteArray()); audio.reset(); }
        }
        from.request(1);
        return null;
    }

    @Override public CompletionStage<?> onClose(WebSocket from, int status, String reason) {
        finish("The connection to BB dropped. Start talking again.");
        return null;
    }

    @Override public void onError(WebSocket from, Throwable failure) {
        LOG.warn("A call's connection failed", failure);
        finish("The connection to BB dropped. Start talking again.");
    }

    private void received(JsonObject message) {
        var client = Minecraft.getInstance();
        switch (JsonState.text(message, "type")) {
            // Now, not a tick from now: the player is talking over it.
            case "flush" -> speaker.flush();
            case "phase" -> {
                String next = JsonState.text(message, "phase"), error = JsonState.text(message, "error");
                if (next.equals("ended")) finish(error.isBlank() ? null : error, JsonState.text(message, "reason").equals("quiet"));
                else if (next.equals("live")) client.execute(() -> {
                    // Under the outbox's lock, so a call the socket thread ends meanwhile stays ended.
                    synchronized (outbox) {
                        if (phase != Phase.CONNECTING) return;
                        phase = Phase.LIVE;
                    }
                    voice = JsonState.text(message, "voice");
                    calls.live(this);
                });
            }
            case "heard" -> client.execute(() -> heard = JsonState.text(message, "text"));
            case "voice" -> client.execute(() -> {
                said = JsonState.text(message, "text");
                saying = !JsonState.flag(message, "done");
                if (!saying) busyAt = System.currentTimeMillis();
            });
            // Also from a call Mouthpiece has just ended: your last words come right before it says so.
            case "request" -> client.execute(() -> calls.request(this, JsonState.text(message, "text"), JsonState.text(message, "note")));
            case "stop" -> client.execute(() -> calls.stop(this));
            default -> {}
        }
    }
}
