package toomanyagents.screens;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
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

    /** The players recorded as placing screens, as the world's owner is decided. */
    public static java.util.List<UUID> placers(MinecraftServer server) { return ScreenIndex.placers(server); }

    /** Hangs a screen the player placed, as theirs, after checking everything again. Whether it was placed. */
    public static boolean place(MinecraftServer server, UUID playerId, ResourceKey<Level> dimension, BlockPos pos,
                                Direction facing, Direction up, int width, int height, int slot) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null || player.level().dimension() != dimension || player.getInventory().selected != slot) return false;
        if (facing.getAxis() == up.getAxis() || width < 1 || height < 1 || width > ScreenEntity.MAX_SIZE || height > ScreenEntity.MAX_SIZE) return false;
        if (LocalState.world(server) == null) {
            player.displayClientMessage(Component.literal(Stations.isHost(server, playerId)
                ? "Choose whether this world was moved or copied before placing screens."
                : Stations.hostName(server) + " has to choose how to open this world first."), false);
            return false;
        }
        var stack = player.getMainHandItem();
        if (!stack.is(Screens.ITEM.get()) || !player.mayUseItemAt(pos, facing, stack)) return false;
        var level = player.serverLevel();
        // As for a block: not inside spawn protection.
        if (!level.mayInteract(player, pos)) {
            player.displayClientMessage(Component.literal("You can't place a screen here."), true);
            return false;
        }
        // A guest places only near where they are, where they can see; they may step back to see a large preview whole.
        // The host and operators place anywhere, as in singleplayer.
        if (!Stations.operates(server, playerId)) {
            var bounds = ScreenEntity.bounds(pos, facing, up, width, height);
            var eye = player.getEyePosition();
            if (bounds.distanceToSqr(eye) > ScreenEntity.MAX_SIZE * ScreenEntity.MAX_SIZE) {
                player.displayClientMessage(Component.literal("Too far away - a screen goes within " + ScreenEntity.MAX_SIZE + " blocks of you."), true);
                return false;
            }
            var nearest = new net.minecraft.world.phys.Vec3(Math.clamp(eye.x, bounds.minX, bounds.maxX), Math.clamp(eye.y, bounds.minY, bounds.maxY),
                Math.clamp(eye.z, bounds.minZ, bounds.maxZ));
            var hit = level.clip(new net.minecraft.world.level.ClipContext(eye, nearest, net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE, player));
            if (hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK && hit.getLocation().distanceToSqr(nearest) >= 0.25) {
                player.displayClientMessage(Component.literal("You can't see that spot - a screen goes where you can see it."), true);
                return false;
            }
        }
        // Every player's screens are walked for the world's info, so a guest hangs only so many.
        if (!Stations.operates(server, playerId) && ScreenIndex.get(server).entries().stream()
            .filter(entry -> Stations.owns(server, playerId, entry.owner())).count() >= Stations.MAX_PLACED) {
            player.displayClientMessage(Component.literal("You have " + Stations.MAX_PLACED + " screens in this world already. Break one of yours first."), true);
            return false;
        }
        var screen = new ScreenEntity(level, pos, facing, up, width, height, Screen.BLANK);
        if (!screen.survives()) return false;
        // Like a body, the world's owner's is unmarked, so it stays theirs wherever the world goes.
        screen.setOwner(Stations.recorded(server, playerId));
        screen.playPlacementSound();
        level.gameEvent(player, GameEvent.ENTITY_PLACE, screen.position());
        level.addFreshEntity(screen);
        if (!player.hasInfiniteMaterials()) stack.shrink(1);
        return true;
    }

    /** Breaks a screen the player finished mining, if they can still reach it and may break it: its owner, the host or an operator. */
    public static void mine(MinecraftServer server, UUID playerId, UUID screenId) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null || !player.isAlive() || player.isSpectator()) return;
        if (!(player.serverLevel().getEntity(screenId) instanceof ScreenEntity screen) || screen.isRemoved()) return;
        double reach = player.entityInteractionRange() + 1;
        if (screen.getBoundingBox().distanceToSqr(player.getEyePosition()) > reach * reach) return;
        String refusal = Stations.breakRefusal(server, playerId, screen.owner(), "screen", "");
        if (refusal != null) {
            player.displayClientMessage(Component.literal(refusal), true);
            return;
        }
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
        if (entry == null || !Stations.owns(server, player, entry.owner())) return;
        index.release(server, id);
        index.releaseUse(server, id);
    }

    /** The player's own screens, for their client, which keeps their pages: where each is, and its station and its agent. */
    public static JsonObject rows(MinecraftServer server, UUID player) {
        var linked = ScreenTools.linkedStations(server);
        var screens = new JsonArray();
        for (var entry : ScreenIndex.get(server).entries()) {
            if (!Stations.owns(server, player, entry.owner())) continue;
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
        if (!Stations.owns(server, viewer, screen.owner())) return "";
        var entry = ScreenIndex.get(server).entry(screen.getUUID().toString());
        return entry == null ? "" : entry.screen().url();
    }
}
