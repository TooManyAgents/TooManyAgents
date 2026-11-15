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

    static ScriptRequestRejection bodyDead() {
        return new ScriptRequestRejection("character_dead", "character_dead: your character died. You'll be told where, and where you respawned.");
    }

    static ScriptRequestRejection leaseUnavailable() {
        return new ScriptRequestRejection("script_no_longer_controls_character", "script_no_longer_controls_character");
    }
}
