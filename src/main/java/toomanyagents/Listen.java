package toomanyagents;

/** What a player's agents take from the other players in a world, as that player set it. Saved and sent as its id. */
public enum Listen {
    NONE("none", "None"),
    TALK("talk", "Chat only"),
    DIRECT("direct", "Mentions");

    /** Where a world's records start. */
    public static final Listen DEFAULT = TALK;

    public final String id, label;
    Listen(String id, String label) { this.id = id; this.label = label; }

    /** The level with this id; anything else is NONE. */
    public static Listen of(String id) {
        for (var level : values()) if (level.id.equals(id)) return level;
        return NONE;
    }
}
