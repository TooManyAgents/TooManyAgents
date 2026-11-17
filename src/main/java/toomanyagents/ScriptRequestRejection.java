package toomanyagents;

/** Explicit rejection provenance for script HTTP replies, never inferred from an exception message. */
final class ScriptRequestRejection extends IllegalStateException {
    final String code;

    private ScriptRequestRejection(String code, String message) {
        super(message);
        this.code = code;
    }

    static ScriptRequestRejection beforeStart(String message) {
        return new ScriptRequestRejection("action_rejected_before_start", message);
    }

    /** A rejection the host's world reported, as it was made there. */
    static ScriptRequestRejection of(String code, String message) {
        return new ScriptRequestRejection(code, message);
    }

    static ScriptRequestRejection bodyUnavailable() {
        return new ScriptRequestRejection("character_missing_or_unloaded", "character_missing_or_unloaded");
    }

    /** told: what its agent is told of the death, such as "You died: Tess tried to swim in lava at 3, 64, -7", or null if unknown. */
    static ScriptRequestRejection bodyDead(String told) {
        return new ScriptRequestRejection("character_dead", "character_dead: " + (told == null ? "your character died" : told)
            + ". You respawn at once, and will be told where.");
    }

    static ScriptRequestRejection leaseUnavailable() {
        return new ScriptRequestRejection("script_no_longer_controls_character", "script_no_longer_controls_character");
    }
}
