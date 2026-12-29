package toomanyagents;

import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;

/**
 * What Mouthpiece, the BB plugin that agents speak through, says of itself: whether you can talk with agents, and the voices
 * they can have. {@link Call} is a conversation through it, and {@link MouthpiecePlugin} installs it.
 */
public final class Mouthpiece {
    static final String PLUGIN = "mouthpiece";
    /** The version of its call protocol that the mod speaks. */
    static final int PROTOCOL = 1;
    static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    // It is asked again after this long, also until it first answers, as BB may still be starting.
    private static final long STATUS_MS = 4_000;

    /** A voice a call can ask for. Its description and accent are Mouthpiece's words for showing; language is its code, such as "en" or "fil", or empty. The player starred it there or not, and more is one of too many to show unasked. */
    public record Voice(String id, String name, String description, String accent, String language, boolean starred, boolean more) {
        /** How it reads in a list: its name and where its accent is from. */
        public String label() { return accent.isBlank() ? name : name + " (" + accent.replace(" (", ", ").replace(")", "") + ")"; }
    }

    /**
     * Whether you can talk with agents now, and if not why, as a sentence for the player, where the voice comes from as Mouthpiece names it, such as
     * "GPT-Live through Codex", and all its voices.
     */
    public record Status(boolean available, String problem, String provider, List<Voice> voices) {
        /** Mouthpiece isn't installed in BB, or is there but turned off or not running. */
        static final Status MISSING = new Status(false, "Talking with agents needs Mouthpiece, a BB plugin. Get it in Mod settings.", "", List.of()),
            OFF = new Status(false, "Mouthpiece plugin isn't running in BB. Its settings there say why.", "", List.of());
        public boolean missing() { return this == MISSING; }
    }

    // What it last said. The game thread's.
    private static Status status;
    private static long statusAt, askedAt;
    private static CompletableFuture<Status> asking;

    private Mouthpiece() {}

    /** What it last said, or null before it first answered. */
    static Status last() { return status; }

    /** Each tick in a world: asks until it first answers. */
    static void tick(long now) {
        if (status == null && now - askedAt > STATUS_MS) { askedAt = now; status(); }
    }

    /** Whether talking with agents works, as Mouthpiece last said. Until it does only the mod's settings show it, with what is missing. */
    public static boolean available() { return status != null && status.available(); }

    /** Whether calls can be made and with which voices, asked of Mouthpiece at most every few seconds, since what the player sets there holds from their next call. Game thread. */
    public static CompletableFuture<Status> status() {
        long now = System.currentTimeMillis();
        if (status != null && status.available() && now - statusAt < STATUS_MS) return CompletableFuture.completedFuture(status);
        if (asking != null && !asking.isDone()) return asking;
        // Kept before whoever asked is told.
        return asking = fetch().whenCompleteAsync((answer, failure) -> {
            if (failure == null) { status = answer; statusAt = System.currentTimeMillis(); }
        }, Minecraft.getInstance());
    }

    /** Asks Mouthpiece whether calls can be made. Fails with a sentence for the player when BB isn't there to ask. */
    private static CompletableFuture<Status> fetch() {
        URI address;
        try { address = BbSetup.get().connection().address(); }
        catch (IllegalStateException notConnected) { return CompletableFuture.failedFuture(notConnected); }
        var request = HttpRequest.newBuilder(address.resolve("/api/v1/plugins/" + PLUGIN + "/http/status")).timeout(Duration.ofSeconds(20)).GET().build();
        return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString()).handle((reply, failure) -> {
            if (failure != null) throw new IllegalStateException("BB isn't answering. Try again in a moment.");
            if (reply.statusCode() == 404) return Status.MISSING;
            if (reply.statusCode() == 503) return Status.OFF;
            if (reply.statusCode() != 200) throw new IllegalStateException("BB had a problem with Mouthpiece plugin (HTTP " + reply.statusCode() + "). Try again in a moment.");
            try {
                var json = JsonParser.parseString(reply.body()).getAsJsonObject();
                var voices = new ArrayList<Voice>();
                for (var each : JsonState.array(json, "voices")) {
                    var row = each.getAsJsonObject();
                    if (!JsonState.text(row, "id").isEmpty())
                        voices.add(new Voice(JsonState.text(row, "id"), JsonState.text(row, "name"), JsonState.text(row, "description"), JsonState.text(row, "accent"), JsonState.text(row, "language"),
                            JsonState.flag(row, "starred"), JsonState.flag(row, "more")));
                }
                long protocol = JsonState.time(json, "protocol");
                boolean available = JsonState.flag(json, "available") && protocol == PROTOCOL;
                String problem = protocol > PROTOCOL ? "Mouthpiece plugin is newer than this Too Many Agents. Update the mod to talk with agents."
                    : protocol < PROTOCOL ? "Mouthpiece plugin is too old for this Too Many Agents. Update it in BB." : JsonState.text(json, "problem");
                return new Status(available, available || !problem.isBlank() ? problem : "Talking with agents isn't available right now. Try again in a moment.", JsonState.text(JsonState.obj(json, "provider"), "name"), List.copyOf(voices));
            } catch (RuntimeException malformed) {
                LOG.warn("Mouthpiece answered HTTP {} with an unreadable status", reply.statusCode());
                throw new IllegalStateException("Mouthpiece's plugin answer was unreadable. Update Mouthpiece plugin in BB.");
            }
        });
    }

    /**
     * The voices to offer for an agent: those the player starred in Mouthpiece, the usual ones, and those of no language, such
     * as a seasonal one. The chosen one is always among them. None before Mouthpiece was ever asked.
     */
    public static List<Voice> voices(String chosen) {
        if (status == null) return List.of();
        var offered = new java.util.LinkedHashSet<>(starred(status));
        offered.addAll(usual(status));
        for (var voice : status.voices()) if (voice.id().equals(chosen) || voice.language().isBlank() && !voice.more()) offered.add(voice);
        return List.copyOf(offered);
    }

    /** The voice this agent speaks with, by name, or empty before Mouthpiece listed its voices. */
    public static String voiceName(String agent) {
        if (status == null) return "";
        String id = voice(agent, status);
        return status.voices().stream().filter(voice -> voice.id().equals(id)).map(Voice::name).findFirst().orElse("");
    }

    /**
     * The voice an agent speaks with: the one you chose for it, else one of those you starred in Mouthpiece, or
     * of the usual ones if you starred none, the same one each time. Empty for Mouthpiece's own choice.
     */
    static String voice(String agent, Status status) {
        var settings = TooManyAgentsClientSettings.get();
        String chosen = settings.agentVoice(agent);
        if (status.voices().stream().anyMatch(voice -> voice.id().equals(chosen))) return chosen;
        var starred = starred(status);
        // Whichever voice comes out highest for this agent, so that it keeps its voice when others come or go.
        return (starred.isEmpty() ? usual(status) : starred).stream().map(Voice::id)
            .max(java.util.Comparator.comparing(id -> UUID.nameUUIDFromBytes((id + agent).getBytes(java.nio.charset.StandardCharsets.UTF_8)))).orElse("");
    }

    private static List<Voice> starred(Status status) { return status.voices().stream().filter(Voice::starred).toList(); }

    /**
     * The voices for someone who starred none: those in the game's language, or in English if there are none, without the ones
     * Mouthpiece shows only when asked for more. A source that doesn't say what language its voices are for gives them all.
     */
    private static List<Voice> usual(Status status) {
        var voices = status.voices().stream().filter(voice -> !voice.more()).toList();
        for (String language : List.of(language(), "en")) {
            var spoken = voices.stream().filter(voice -> voice.language().equals(language)).toList();
            if (!spoken.isEmpty()) return spoken;
        }
        return voices;
    }

    /** The game's language without its country, such as "en" or "fil". Codes with no country, such as "esan", are dialects: their first two letters are the language. */
    static String language() {
        String selected = Minecraft.getInstance().getLanguageManager().getSelected();
        return selected.contains("_") ? selected.split("_")[0] : selected.substring(0, Math.min(2, selected.length()));
    }
}
