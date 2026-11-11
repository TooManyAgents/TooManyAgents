package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import toomanyagents.TooManyAgentsClient;

/** The other players in this world as this client names them: who hosts it, whose a thing is, and what your agents take from them. */
public final class Players {
    /** What your agents take from the other players in a world, saved as none, talk or direct. */
    public enum Listen {
        NONE("none", "Not heard", "your agents and they don't hear each other"),
        TALK("talk", "Heard", "your agents hear their chat, and they see your agents speak"),
        DIRECT("direct", "Can message", "they can also @mention your agents, each message a turn on your BB");

        public final String id, label, means;
        Listen(String id, String label, String means) { this.id = id; this.label = label; this.means = means; }

        /** Every level and what it does, for a setting's description. */
        public static String summary() {
            var parts = new ArrayList<String>();
            for (var level : values()) parts.add(level.label + " - " + level.means + ".");
            return String.join(" ", parts);
        }
    }

    private Players() {}

    /** Whether this client joined another player's world rather than hosting its own. */
    public static boolean guest() {
        var client = Minecraft.getInstance();
        return client.level != null && !client.hasSingleplayerServer();
    }

    /** The name of the player whose world this is, or unknown when the world doesn't say. */
    public static String host(String unknown) {
        String name = TooManyAgentsClient.hostName();
        return name.isBlank() ? unknown : name;
    }

    /** "alpha's world", or "this server" on one no player hosts, or "the host's world" before the world says. */
    public static String hostsWorld() { return hostsWorld(false); }

    /** hostsWorld, to start a sentence when start: the host's name keeps its case. */
    public static String hostsWorld(boolean start) {
        String name = TooManyAgentsClient.hostName();
        if (!name.isBlank()) return name + "'s world";
        return TooManyAgentsClient.worldInfo().has("id") ? (start ? "This server" : "this server") : (start ? "The host's world" : "the host's world");
    }

    /** "Set by alpha", or "Set by the server" when no player hosts it: the caption for a setting only the host changes. */
    public static String setByHost() { return "Set by " + host("the server"); }

    /**
     * Whose a published station or ward row is: null when it's this player's, otherwise its owner's name. A row with no owner
     * is the world's owner's (Stations.owner). Compared with this player's in-world id, which an offline-mode server makes
     * differ from their account's.
     */
    public static String owner(JsonObject row) {
        String recorded = AgentModels.text(row, "owner");
        var owner = recorded.isBlank() ? TooManyAgentsClient.worldOwner() : java.util.UUID.fromString(recorded);
        var player = Minecraft.getInstance().player;
        if (player != null && player.getUUID().equals(owner)) return null;
        String name = AgentModels.text(row, "ownerName");
        if (!name.isBlank()) return name;
        return owner == null ? "no one" : "another player";
    }

    /** Whether a published station or ward row is no one's: it records no owner, and the world has none. */
    public static boolean ownerless(JsonObject row) {
        return AgentModels.text(row, "owner").isBlank() && TooManyAgentsClient.worldOwner() == null;
    }
}
