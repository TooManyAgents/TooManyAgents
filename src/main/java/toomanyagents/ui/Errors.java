package toomanyagents.ui;

import java.util.Map;
import java.util.regex.Pattern;

/** Failures as a player reads them: a sentence, never a bare code. */
public final class Errors {
    private Errors() {}

    // The codes a player may meet, as sentences.
    private static final Map<String, String> SENTENCES = Map.ofEntries(
        Map.entry("invalid_chat_message", "That message has a character chat doesn't allow."),
        Map.entry("world_session_changed", "The world changed while that was on its way. Try again."),
        Map.entry("local_player_unavailable", "You aren't in the world right now. Try again in a moment."),
        Map.entry("expired_before_execution", "The world was too busy to get to it in time. Try again."),
        Map.entry("script_no_longer_controls_body", "The agent's script no longer moves its body, so this stopped."),
        Map.entry("outcome_unknown_do_not_retry", "The world didn't answer in time, so this may or may not have happened. Check before trying again."),
        Map.entry("callback_outcome_unknown_do_not_retry", "The world didn't answer in time, so this may or may not have happened. Check before trying again."),
        Map.entry("own_agent", "That's your own agent."),
        Map.entry("not_your_agent", "That agent belongs to another player."),
        Map.entry("owner_disconnected", "You left the world, so this stopped."),
        Map.entry("world_closed", "The world closed, so this stopped."),
        Map.entry("world_tool_queue_full", "The world has too much agent work queued. Try again in a moment."),
        Map.entry("conversation_unavailable", "That agent's conversation isn't available right now."),
        Map.entry("agent_body_removal_pending", "That agent's body is being removed."),
        Map.entry("body_world_mismatch", "That agent's body is in another world."),
        Map.entry("spawn_rejected", "The world didn't let the body appear there. Try another spot."),
        Map.entry("body_exists_elsewhere", "That agent's body is still somewhere in the world."),
        Map.entry("no_clear_spawn_space_near_player", "There's no clear space for a body near you."),
        Map.entry("no_clear_spawn_space_near_target", "There's no clear space for a body there."),
        Map.entry("no_clear_spawn_space_near_agent", "There's no clear space for a body near that agent."),
        Map.entry("no_clear_spawn_space_in_station_area", "There's no clear space for a body in the station's area."));
    private static final Pattern CODE = Pattern.compile("([a-z][a-z0-9]*(?:_[a-z0-9]+)+)(?::\\s*(.*))?", Pattern.DOTALL);

    /** A failure as a player reads it, by its innermost cause. */
    public static String sentence(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return sentence(error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
    }

    /**
     * A message as a player reads it. One that is a code, "some_code" or "some_code: detail", becomes a sentence: a known
     * one in its own words, any other as its words with its detail.
     */
    public static String sentence(String message) {
        if (message == null || message.isBlank()) return "Something went wrong.";
        var code = CODE.matcher(message.strip());
        if (!code.matches()) return message;
        String known = SENTENCES.get(code.group(1));
        if (known != null) return known;
        String words = code.group(1).replace('_', ' ');
        String detail = code.group(2) == null ? "" : code.group(2).strip();
        String text = Character.toUpperCase(words.charAt(0)) + words.substring(1) + (detail.isEmpty() ? "" : ": " + detail);
        return text.endsWith(".") ? text : text + ".";
    }
}
