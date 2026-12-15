package toomanyagents.ui;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;

/** Failures as a player reads them: a sentence, never a bare code. */
public final class Errors {
    private Errors() {}

    private static final Logger LOG = LogUtils.getLogger();
    /** The sentence for a failure that has none of its own. */
    private static final String UNKNOWN = "Something went wrong.";
    public static final String NOT_CONNECTED = "Minecraft isn't connected to BB yet.";
    public static final String BB_RESTARTED = "BB restarted, so that may not have happened.";
    private static final String OUTCOME_UNKNOWN = "The world didn't answer, so that may not have happened.";
    // The codes a player may meet, as sentences.
    private static final Map<String, String> SENTENCES = Map.ofEntries(
        Map.entry("invalid_chat_message", "That message has a character chat doesn't allow."),
        Map.entry("world_session_changed", "The world reloaded. Try again."),
        Map.entry("local_player_unavailable", "You aren't in the world yet."),
        Map.entry("expired_before_execution", "The world was too busy. Try again."),
        Map.entry("script_no_longer_controls_character", "The agent's script no longer moves it."),
        Map.entry("outcome_unknown_do_not_retry", OUTCOME_UNKNOWN),
        Map.entry("callback_outcome_unknown_do_not_retry", OUTCOME_UNKNOWN),
        Map.entry("interrupted_outcome_unknown", OUTCOME_UNKNOWN),
        Map.entry("own_agent", "That's your own agent."),
        Map.entry("not_your_agent", "That agent is another player's."),
        Map.entry("owner_disconnected", "You left the world."),
        Map.entry("world_closed", "The world closed."),
        Map.entry("world_tool_queue_full", "The world is busy. Try again in a moment."),
        Map.entry("conversation_unavailable", "That agent's chat isn't available."),
        Map.entry("agent_removal_pending", "That agent is being removed."),
        Map.entry("agent_character_unavailable", "That agent isn't in this world."),
        Map.entry("character_world_mismatch", "That agent is in another world."),
        Map.entry("character_missing_or_unloaded", "That agent isn't loaded."),
        // Its agent is told how it died; its player only that it is coming back.
        Map.entry("character_dead", "That agent is dead and will respawn in a moment."),
        Map.entry("character_dimension_unavailable", "That agent's dimension isn't loaded."),
        Map.entry("character_exists_elsewhere", "That agent is still in the world."),
        Map.entry("spawn_rejected", "The world didn't let the agent appear there."),
        Map.entry("character_recovery_spawn_rejected", "The world didn't let the agent appear there."),
        Map.entry("no_clear_spawn_space_near_player", "There's no room for an agent near you."),
        Map.entry("no_clear_spawn_space_near_target", "There's no room for an agent there."),
        Map.entry("no_clear_spawn_space_near_agent", "There's no room near that agent."),
        Map.entry("no_clear_spawn_space_in_station_area", "There's no room in the station's area."),
        Map.entry("interrupt_action_before_changing_settings", "Stop the agent first."),
        Map.entry("unknown_entity_type", "That mob doesn't exist."),
        Map.entry("invalid_mob", "An agent can't be that mob."),
        Map.entry("new_mob_does_not_fit", "That mob doesn't fit where the agent stands."),
        Map.entry("replacement_spawn_rejected", "The world didn't let the new mob appear."));
    private static final Pattern CODE = Pattern.compile("([a-z][a-z0-9]*(?:_[a-z0-9]+)+)(?::\\s*(.*))?", Pattern.DOTALL);
    // A Java exception's own text, "java.io.IOException: ..." or "SomeException".
    private static final Pattern EXCEPTION = Pattern.compile("(?:[a-z][\\w$]*\\.)*[A-Z][\\w$]*(?:Exception|Error)\\b.*", Pattern.DOTALL);

    /** A failure whose message is already a sentence for the player. */
    public static final class Told extends IOException {
        public Told(String sentence) { super(sentence); }
    }

    public static Throwable cause(Throwable failure) {
        while (failure.getCause() != null) failure = failure.getCause();
        return failure;
    }

    /** A failure as a player reads it, by its innermost cause. One without words of its own is logged. */
    public static String sentence(Throwable failure) {
        String sentence = quiet(failure);
        if (sentence.equals(UNKNOWN)) LOG.warn("A failure without a sentence", failure);
        return sentence;
    }

    /**
     * A failed action as the player reads it: "Could not {action}: {reason}.", or "Could not {action}." when there is
     * no reason to give. The failure is logged.
     */
    public static String couldNot(String action, Throwable failure) {
        LOG.warn("Could not {}", action, failure);
        String reason = reasonOr(failure, "");
        if (reason.isEmpty()) return "Could not " + action + ".";
        return "Could not " + action + ": " + reason + (reason.matches(".*[.!?]$") ? "" : ".");
    }

    /** The failure's sentence, or otherwise when it has none of its own. Not logged. */
    public static String reasonOr(Throwable failure, String otherwise) {
        String reason = quiet(failure);
        return reason.equals(UNKNOWN) ? otherwise : reason;
    }

    /** The message's sentence, or otherwise when it has none of its own. */
    public static String reasonOr(String message, String otherwise) {
        String reason = sentence(message);
        return reason.equals(UNKNOWN) ? otherwise : reason;
    }

    private static String quiet(Throwable failure) {
        var cause = cause(failure);
        if (cause instanceof Told) return cause.getMessage();
        // These carry a bare path.
        if (cause instanceof NoSuchFileException) return "That file is missing.";
        // Only ConfinedFiles' own reason is said: Java's are not written for a player.
        if (cause instanceof AccessDeniedException denied)
            return toomanyagents.screens.ConfinedFiles.IN_USE.equals(denied.getReason()) ? "That file is in use by another program." : "That file is protected.";
        if (cause instanceof FileSystemException) return UNKNOWN;
        String message = cause.getMessage();
        if (message == null || message.isBlank() || EXCEPTION.matcher(message.strip()).matches()) return UNKNOWN;
        return sentence(message);
    }

    /**
     * A message as a player reads it. One that is a code, "some_code" or "some_code: detail", becomes a sentence: a known
     * one in its own words, any other as its words with its detail, logged as missing one.
     */
    public static String sentence(String message) {
        if (message == null || message.isBlank()) return UNKNOWN;
        String text = message.strip();
        if (EXCEPTION.matcher(text).matches()) { LOG.warn("A failure without a sentence: {}", text); return UNKNOWN; }
        var code = CODE.matcher(text);
        if (!code.matches()) return text;
        String known = SENTENCES.get(code.group(1));
        if (known != null) return known;
        LOG.warn("No sentence for the code {}", text);
        String words = code.group(1).replace('_', ' ');
        String detail = code.group(2) == null ? "" : code.group(2).strip();
        String shown = Character.toUpperCase(words.charAt(0)) + words.substring(1) + (detail.isEmpty() ? "" : ": " + detail);
        return shown.endsWith(".") ? shown : shown + ".";
    }
}
