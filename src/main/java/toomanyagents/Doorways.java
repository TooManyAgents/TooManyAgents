package toomanyagents;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.phys.Vec3;

/**
 * How a walking body gets through a doorway as a player does: it opens a wooden door on its path and shuts it once
 * through, and jumps up a step as high as a player, so a body as tall as the opening still fits under the lintel. An open
 * door's leaf doesn't block it (AgentDoorsMixin), so a body up to a block wide fits beside it. Server thread only.
 */
final class Doorways {
    private Doorways() {}

    // A player's jump, tick by tick. A body's own falls short, held 2% lower each tick by its drag.
    static final double[] JUMP = {0.42, 0.333, 0.248, 0.165, 0.083};

    private static final class Walker { BlockPos opened; boolean grounded; int tick, hop = -1; }
    private static final Map<Mob, Walker> WALKERS = new WeakHashMap<>();

    /** One tick of a walk along the body's path, once its controls have steered. */
    static void walk(Mob mob) {
        var walker = WALKERS.computeIfAbsent(mob, body -> new Walker());
        var path = mob.getNavigation().getPath();
        var next = path == null || path.isDone() ? null : path.getNextNodePos();
        useDoors(mob, walker, next);
        // A body that left the ground last tick, jumping up to the next cell of its path, rises the rest of the way as a
        // player does. Its drag takes 2% before it moves (AgentDragMixin, or 1.21.1's for every mob without AI).
        boolean steady = walker.tick == mob.tickCount - 1;
        boolean jumped = steady && walker.grounded && !mob.onGround() && mob.getDeltaMovement().y > 0 && !mob.isInWater() && !mob.isInLava();
        walker.grounded = mob.onGround();
        walker.tick = mob.tickCount;
        if (!steady) walker.hop = -1;
        if (jumped && next != null && next.getY() > mob.getBlockY()) walker.hop = 1;
        if (walker.hop < 0) return;
        if (walker.hop >= JUMP.length || mob.onGround()) { walker.hop = -1; return; }
        // A stronger jump keeps its own rise.
        var motion = mob.getDeltaMovement();
        mob.setDeltaMovement(motion.x, Math.max(motion.y, JUMP[walker.hop++] / 0.98), motion.z);
    }

    private static void useDoors(Mob mob, Walker walker, BlockPos next) {
        var level = (ServerLevel) mob.level();
        if (walker.opened != null && mob.position().distanceToSqr(Vec3.atBottomCenterOf(walker.opened)) > 2.25 && !walker.opened.equals(next)) {
            var state = level.getBlockState(walker.opened);
            if (state.getBlock() instanceof DoorBlock door && door.isOpen(state)) door.setOpen(mob, level, state, walker.opened, false);
            walker.opened = null;
        }
        if (next == null) return;
        for (var cell : List.of(next, mob.blockPosition())) {
            var state = level.getBlockState(cell);
            if (!(state.getBlock() instanceof DoorBlock door) || mob.position().distanceToSqr(Vec3.atBottomCenterOf(cell)) > 2.25) continue;
            var hands = AgentHands.of(mob);
            if (door.isOpen(state) || !DoorBlock.isWoodenDoor(state) || hands == null || !level.mayInteract(hands, cell)
                || toomanyagents.wards.Wards.locked(level, cell)) return;
            Compat.swing(mob, InteractionHand.MAIN_HAND);
            door.setOpen(mob, level, state, cell, true);
            if (walker.opened == null) walker.opened = cell.immutable();
            return;
        }
    }
}
