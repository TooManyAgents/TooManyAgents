package toomanyagents.screens;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gameevent.GameEvent;
import toomanyagents.LocalState;
import toomanyagents.stations.Stations;

/**
 * What players do to screens, checked on the server thread: placing, breaking and renaming them, for the host's own
 * client and guests alike, and a guest's tool calls. Nothing here relies on the player's client, or reaches client code.
 */
public final class ScreenServer {
    private ScreenServer() {}

    /** Hangs a screen the player placed, as theirs, after checking everything again. */
    public static void place(MinecraftServer server, UUID playerId, ResourceKey<Level> dimension, BlockPos pos,
                                Direction facing, Direction up, int width, int height, int slot) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null || player.level().dimension() != dimension || toomanyagents.Compat.selectedSlot(player.getInventory()) != slot) return;
        if (facing.getAxis() == up.getAxis() || width < 1 || height < 1 || width > ScreenEntity.MAX_SIZE || height > ScreenEntity.MAX_SIZE) return;
        if (LocalState.world(server) == null) {
            toomanyagents.Compat.tell(player, Component.literal(Stations.isHost(server, playerId)
                ? "Choose whether this world was moved or copied first."
                : Stations.hostName(server) + " hasn't opened this world yet."), true);
            return;
        }
        var stack = player.getMainHandItem();
        if (!stack.is(Screens.ITEM.get()) || !player.mayUseItemAt(pos, facing, stack)) return;
        var level = (ServerLevel) player.level();
        // As vanilla does for a painting: not inside a dedicated server's spawn protection, unless an operator.
        if (!level.mayInteract(player, pos)) {
            toomanyagents.Compat.tell(player, Component.literal("You can't place a screen here."), true);
            return;
        }
        if (refused(player)) return;
        var screen = new ScreenEntity(level, pos, facing, up, width, height, Screen.BLANK);
        if (!screen.survives()) return;
        screen.setOwner(playerId);
        screen.playPlacementSound();
        level.gameEvent(player, GameEvent.ENTITY_PLACE, screen.position());
        level.addFreshEntity(screen);
        if (!player.hasInfiniteMaterials()) stack.shrink(1);
    }

    /**
     * Whether the player already has as many screens as the world allows, which they are told. A first corner is refused
     * too: the item cools down, which ends the placement on their client.
     */
    static boolean refused(ServerPlayer player) {
        var server = player.level().getServer();
        int most = toomanyagents.AgentRules.limit(server, toomanyagents.AgentRules.SCREENS);
        if (ScreenIndex.get(server).entries().stream().filter(entry -> Stations.owns(player.getUUID(), entry.owner())).count() < most) return false;
        toomanyagents.Compat.tell(player, Component.literal(Stations.limitReached(most, most == 1 ? "screen" : "screens", "agentScreensPerPlayer")), true);
        //? if >=26.3 {
        player.getCooldowns().addCooldown(Screens.ITEM.get().getDefaultInstance(), 10);
        //?} else
        /*player.getCooldowns().addCooldown(Screens.ITEM.get(), 10);*/
        return true;
    }

    /** Breaks a screen the player finished mining, if they can still reach it. Anyone may, as any block. */
    public static void mine(MinecraftServer server, UUID playerId, UUID screenId) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null || !player.isAlive() || player.isSpectator()) return;
        if (!(((ServerLevel) player.level()).getEntity(screenId) instanceof ScreenEntity screen) || screen.isRemoved()) return;
        double reach = player.entityInteractionRange() + 1;
        if (screen.getBoundingBox().distanceToSqr(player.getEyePosition()) > reach * reach) return;
        screen.mined(player);
    }

    /** A guest's call: what its client needs to carry it out, and how its part in the lease ends, or null when it holds none. */
    public record Begun(JsonObject reply, Runnable end) {}

    /** Resolves and leases a guest's call among its own screens. A screen error goes back in the reply, for its agent to read. */
    public static Begun begin(MinecraftServer server, UUID player, ScreenTools.Caller caller, String tool, JsonObject args) {
        var reply = new JsonObject();
        try {
            var resolved = ScreenTools.resolve(server, player, caller, tool, args);
            if (resolved.listing() != null) {
                reply.add("listing", resolved.listing().json());
                return new Begun(reply, null);
            }
            reply.add("entry", resolved.entry().json());
            return new Begun(reply, resolved.end());
        } catch (ScreenTools.ScreenError error) {
            reply.add("error", ScreenTools.describe(error));
            return new Begun(reply, null);
        }
    }

    /** Renames the player's own screen. Returns {} or the screen error. */
    public static JsonObject rename(MinecraftServer server, UUID player, String id, String name) {
        var reply = new JsonObject();
        try {
            var index = ScreenIndex.get(server);
            var entry = index.entry(id);
            if (entry == null) throw new ScreenTools.ScreenError("not_found", "The screen was removed.");
            String refusal = Stations.refusal(server, player, entry.owner(), "screen", "");
            if (refusal != null) throw new ScreenTools.ScreenError("no_access", refusal);
            index.edit(server, id, "", record -> new Screen(record.id(), name, record.url(), record.openedBy()));
        } catch (ScreenTools.ScreenError error) {
            reply.add("error", ScreenTools.describe(error));
        }
        return reply;
    }

    /** The player's own screen went idle on their client: its lease and use end. */
    public static void release(MinecraftServer server, UUID player, String id) {
        var index = ScreenIndex.get(server);
        var entry = index.entry(id);
        if (entry == null || !Stations.owns(player, entry.owner())) return;
        index.idle(server, id);
    }

    /** The player's own screens, for their client, which keeps their pages: where each is, and its station and its agent. */
    public static JsonObject rows(MinecraftServer server, UUID player) {
        var linked = ScreenTools.linkedStations(server);
        var screens = new JsonArray();
        for (var entry : ScreenIndex.get(server).entries()) {
            if (!Stations.owns(player, entry.owner())) continue;
            var row = entry.json();
            var station = linked.get(entry.screen().id());
            row.addProperty("station", station == null ? "" : station.station().id());
            row.addProperty("agent", station == null ? "" : station.station().agentId());
            row.addProperty("awake", ScreenIndex.awake(server, entry.entity()));
            screens.add(row);
        }
        var result = new JsonObject();
        String world = LocalState.openWorldId(server);
        result.addProperty("world", world == null ? "" : world);
        result.add("screens", screens);
        return result;
    }

    /** What a camera shows of a screen's page for an agent of viewer's: only their own screen's address. */
    public static String page(MinecraftServer server, ScreenEntity screen, UUID viewer) {
        if (!Stations.owns(viewer, screen.owner())) return "";
        var entry = ScreenIndex.get(server).entry(screen.getUUID().toString());
        return entry == null ? "" : entry.screen().url();
    }
}
