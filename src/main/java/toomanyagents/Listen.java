package toomanyagents;

import java.util.ArrayList;

/** What a player's agents take from the other players in a world, as that player set it. Saved and sent as its id. */
public enum Listen {
    NONE("none", "Not heard", "your agents and they don't hear each other"),
    TALK("talk", "Heard", "your agents hear their chat, and they see your agents speak"),
    DIRECT("direct", "Answered", "your agents also answer their @mentions, each a turn on your BB");

    /** Where a world's records start. */
    public static final Listen DEFAULT = TALK;

    public final String id, label, means;
    Listen(String id, String label, String means) { this.id = id; this.label = label; this.means = means; }

    /** The level with this id; anything else is NONE. */
    public static Listen of(String id) {
        for (var level : values()) if (level.id.equals(id)) return level;
        return NONE;
    }

    /** Every level and what it does, for a setting's description. */
    public static String summary() {
        var parts = new ArrayList<String>();
        for (var level : values()) parts.add(level.label + " - " + level.means + ".");
        return String.join(" ", parts);
    }
}
