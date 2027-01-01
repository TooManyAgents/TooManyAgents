package toomanyagents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import net.minecraft.client.Minecraft;
import static toomanyagents.JsonState.*;

/**
 * Gets Mouthpiece, the BB plugin that agents speak through (see {@link Call}), from npm into the mod's BB when the player asks,
 * and updates it once a game. BB installs one release at a time and goes back to the one before if a new one doesn't start.
 */
public final class MouthpiecePlugin {
    /** The releases this mod works with. A later mod that needs a newer Mouthpiece raises this, and the update brings it. */
    private static final String PACKAGE = "bb-plugin-mouthpiece", RELEASES = "^0.1.2";
    // Long enough for a slow connection. BB goes on by itself after that, and Mouthpiece appears once it is there.
    private static final int SECONDS = 300;
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();

    public enum State { IDLE, INSTALLING, FAILED }
    private static volatile State state = State.IDLE;
    private static volatile String failure = "";
    private static boolean updated;

    private MouthpiecePlugin() {}

    /** Whether it is being installed, or the last try failed. */
    public static State state() { return state; }

    /** Why the last try failed, as the player reads it. */
    public static String failure() { return failure; }

    /** Installs Mouthpiece in the background, and what takes echo out of the microphone, so that it is there for the first talk. */
    public static synchronized void install() {
        if (state == State.INSTALLING) return;
        state = State.INSTALLING;
        toomanyagents.audio.EchoLibrary.download();
        background("Too Many Agents Mouthpiece installation", () -> {
            State result = State.FAILED;
            try {
                BbServer.cli(SECONDS, BbSetup.get().running(), "plugin", "install", "npm:" + PACKAGE + "@" + RELEASES, "--yes");
                result = State.IDLE;
            } catch (Exception failed) {
                LOG.warn("Could not install Mouthpiece", failed);
                String reason = toomanyagents.ui.Errors.reasonOr(failed, "Minecraft's log says what went wrong.");
                // How BB and npm say that they couldn't reach npm.
                failure = reason.matches("(?s).*(fetch failed|ECONN|ENOTFOUND|EAI_AGAIN|ETIMEDOUT).*") ? "npm can't be reached. Check your connection and try again." : reason;
            } finally {
                state = result;
                askAgain();
            }
        });
    }

    /** Updates Mouthpiece once a game, unless someone is talking. One the player installed another way may be BB's to refuse. */
    static synchronized void update() {
        if (updated) return;
        updated = true;
        background("Too Many Agents Mouthpiece update", () -> {
            try {
                // An update shows in an open BB, so it is only asked for when there is one.
                var results = array(ask("updates/check", object("id", Mouthpiece.PLUGIN)), "results");
                if (results.isEmpty()) return;
                var found = results.get(0).getAsJsonObject();
                // One past the releases Mouthpiece was installed for counts when this mod works with others.
                String range = text(obj(found, "rangeUpgrade"), "currentRange");
                if (!text(found, "outcome").equals("update-available") && (range.isEmpty() || range.equals(RELEASES))) return;
                // It would end every talk, in BB and in other games too. The next game updates it.
                if (time(ask(Mouthpiece.PLUGIN + "/http/status", null), "talking") > 0) return;
                LOG.info("Updating Mouthpiece: {}", ask(Mouthpiece.PLUGIN + "/update", object("range", RELEASES)));
                askAgain();
            } catch (Exception failed) { LOG.warn("Could not update Mouthpiece", failed); }
        });
    }

    /** BB's answer about its plugins, which holds an error when it refuses. */
    private static JsonObject ask(String path, JsonObject body) throws Exception {
        var request = HttpRequest.newBuilder(BbSetup.get().running().address().resolve("/api/v1/plugins/" + path)).timeout(Duration.ofSeconds(SECONDS));
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return JsonParser.parseString(Mouthpiece.HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString()).body()).getAsJsonObject();
    }

    /** The game learns at once what Mouthpiece can do now. While Minecraft is still starting it has yet to ask at all. */
    private static void askAgain() {
        var client = Minecraft.getInstance();
        if (client != null) client.execute(Mouthpiece::status);
    }

    private static void background(String name, Runnable work) { Thread.ofPlatform().daemon().name(name).start(work); }
}
