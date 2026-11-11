package toomanyagents.ui;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import toomanyagents.TooManyAgentsClient;

/** The other players in this world as this client names them: who hosts it, and whose a thing is. */
public final class Players {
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

    /** Whose a published station row is: null when the host says it's this player's (mine), otherwise its owner's name. */
    public static String owner(JsonObject row) {
        if (AgentModels.flag(row, "mine")) return null;
        String name = AgentModels.text(row, "ownerName");
        if (!name.isBlank()) return name;
        return ownerless(row) ? "no one" : "another player";
    }

    /** Whether a published station row is no one's. */
    public static boolean ownerless(JsonObject row) { return AgentModels.text(row, "owner").isBlank(); }
}
