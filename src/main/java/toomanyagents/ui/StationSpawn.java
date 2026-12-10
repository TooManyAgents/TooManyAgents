package toomanyagents.ui;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import toomanyagents.TooManyAgentsClientSettings;
import toomanyagents.stations.StationBlockEntity;

/**
 * Spawning at a station: its screen's Spawn agent here, the agent key's right-click on it, and a summoning bow's cast
 * that hits it. Each places a ghost on the station with its saved settings.
 */
final class StationSpawn {
    private static final String[] SETTINGS = {"machine", "providerId", "model", "reasoningLevel", "serviceTier", "permissionMode", "mob"};
    /** What a bow's cast brings to a station: its provider, the slot it was charged to and that provider's tier. */
    private static final String[] BOW = {"providerId", "model", "reasoningLevel", "serviceTier"};
    /** A station's choices that belong to its own provider. */
    private static final String[] PROVIDERS = {"model", "reasoningLevel", "serviceTier", "permissionMode", "sessionOptions"};

    private StationSpawn() {}

    /** Places a ghost on the station of this published row, which waits there for its first message. */
    static void place(JsonObject row) { SpawnGhost.place(settings(row), pos(row).above()); }

    /**
     * Places a ghost on the station at pos that a bow's cast hit, with the bow's provider and charged slot. The host has
     * already given a station without a project the bow's. False when the station isn't this client's to spawn at.
     */
    static boolean cast(JsonObject spawn, BlockPos pos) {
        var row = yours(pos);
        if (row == null) return false;
        var settings = settings(row);
        // The host has just given the station the bow's project; its row may not say so yet.
        if (AgentModels.text(settings, "projectId").isBlank()) settings.addProperty("projectId", AgentModels.text(spawn, "projectId"));
        String provider = AgentModels.text(spawn, "providerId");
        // Another provider's tier, permissions and options don't carry over.
        if (!provider.isBlank() && !provider.equals(AgentModels.text(settings, "providerId")))
            for (String key : PROVIDERS) settings.remove(key);
        for (String key : BOW) if (!AgentModels.text(spawn, key).isBlank()) settings.addProperty(key, AgentModels.text(spawn, key));
        SpawnGhost.place(settings, pos.above());
        return true;
    }

    /** Your empty station with a project under the crosshair, within reach: the agent key's right-click spawns there. Null for none. */
    static JsonObject aimed() {
        var player = Minecraft.getInstance().player;
        if (player == null || !TooManyAgentsClientSettings.get().spawns(false)) return null;
        var block = SpawnGhost.picked(player.blockInteractionRange());
        var row = block == null ? null : yours(block);
        return row == null || AgentModels.text(row, "projectId").isBlank() ? null : row;
    }

    /** The published row of your empty station at pos; null for no station, another player's, or one with an agent. */
    private static JsonObject yours(BlockPos pos) {
        var access = InventoryAgents.access();
        var level = Minecraft.getInstance().level;
        if (access == null || level == null || !(level.getBlockEntity(pos) instanceof StationBlockEntity block) || block.station().id().isBlank()) return null;
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "stations")) {
            var row = item.getAsJsonObject();
            if (AgentModels.text(row, "id").equals(block.station().id()))
                return AgentModels.flag(row, "mine") && AgentModels.text(row, "agentId").isBlank() ? row.deepCopy() : null;
        }
        return null;
    }

    /** A new agent's draft at this station, with its saved defaults. */
    static JsonObject settings(JsonObject row) {
        var settings = new JsonObject();
        settings.addProperty("stationId", AgentModels.text(row, "id"));
        settings.addProperty("projectId", AgentModels.text(row, "projectId"));
        for (String key : SETTINGS) if (!AgentModels.text(row, key).isBlank()) settings.addProperty(key, AgentModels.text(row, key));
        settings.addProperty("worktree", AgentModels.flag(row, "worktree"));
        settings.add("behaviors", AgentModels.object(row, "behaviors").deepCopy());
        if (!AgentModels.object(row, "sessionOptions").isEmpty()) settings.add("sessionOptions", AgentModels.object(row, "sessionOptions").deepCopy());
        return settings;
    }

    static BlockPos pos(JsonObject row) {
        var p = row.getAsJsonArray("pos");
        return new BlockPos(p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt());
    }
}
