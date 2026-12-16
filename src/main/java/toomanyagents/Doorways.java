package toomanyagents;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * How a walking body gets through a doorway as a player does: it opens the wooden doors and fence gates on its path, or a
 * trapdoor it climbs through, and shuts them once through, and jumps up a step as high as a player, so a body as
 * tall as the opening still fits under the lintel. An open door's leaf doesn't block it (AgentDoorsMixin), so a body
 * up to a block wide fits beside it. Server thread only.
 */
final class Doorways {
    private Doorways() {}

    // A player's jump, tick by tick. A body's own falls short, held 2% lower each tick by its drag.
    static final double[] JUMP = {0.42, 0.333, 0.248, 0.165, 0.083};

    private static final class Walker { final Set<BlockPos> opened = new HashSet<>(); boolean grounded; int tick, hop = -1; }
    private static final Map<Mob, Walker> WALKERS = new WeakHashMap<>();
    // The body whose walk is using a door, gate or hatch right now, which keeps its path (AgentReplansMixin).
    static Mob using;

    /** One tick of a walk along the body's path, once its controls have steered. */
    static void walk(Mob mob) {
        var walker = WALKERS.computeIfAbsent(mob, body -> new Walker());
        var path = mob.getNavigation().getPath();
        var next = path == null || path.isDone() ? null : path.getNextNodePos();
        if (next != null) open(mob, walker, path);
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

    // Opens every door and gate in the body's way, or a hatch the path climbs up through or drops straight down through.
    private static void open(Mob mob, Walker walker, Path path) {
        var level = (ServerLevel) mob.level();
        var way = way(mob, path).deflate(1e-3);
        for (var cell : BlockPos.betweenClosed(BlockPos.containing(way.minX, way.minY, way.minZ), BlockPos.containing(way.maxX, way.maxY, way.maxZ))) {
            var block = level.getBlockState(cell).getBlock();
            if (block instanceof DoorBlock || block instanceof FenceGateBlock) open(mob, walker, level, cell.immutable());
        }
        var feet = mob.blockPosition();
        for (int i = path.getNextNodeIndex(); i < Math.min(path.getNodeCount(), path.getNextNodeIndex() + 3); i++) {
            var node = path.getNodePos(i);
            if (node.getX() != feet.getX() || node.getZ() != feet.getZ()) return;
            if (node.getY() == feet.getY()) continue;
            // Going down, the hatch may be what the body stands on.
            var cell = node.getY() < feet.getY() && level.getBlockState(feet).getBlock() instanceof TrapDoorBlock ? feet : node;
            if (!(level.getBlockState(cell).getBlock() instanceof TrapDoorBlock)) continue;
            // Only once as near as it shuts it again from, or a hatch high over a ladder flaps open and shut.
            if (near(mob, cell, HATCH)) open(mob, walker, level, cell);
            return;
        }
    }

    private static void open(Mob mob, Walker walker, ServerLevel level, BlockPos cell) {
        var state = level.getBlockState(cell);
        var hands = AgentHands.of(mob);
        if (hands == null || state.getValue(BlockStateProperties.OPEN) || !level.mayInteract(hands, cell)) return;
        if (use(mob, hands, level, cell)) walker.opened.add(cell.immutable());
    }

    /**
     * Shuts what the body's walk opened once it is past it, or once the walk is over and the body is clear of it, as a player
     * does. Every tick of an agent's body.
     */
    static void shut(Mob mob) {
        var walker = WALKERS.get(mob);
        var hands = AgentHands.of(mob);
        if (walker == null || walker.opened.isEmpty() || hands == null) return;
        var level = (ServerLevel) mob.level();
        // A walk over for half a second; a finished one can leave its path in place.
        boolean walking = walker.tick >= mob.tickCount - 10;
        var way = way(mob, mob.getNavigation().getPath());
        walker.opened.removeIf(cell -> {
            var state = level.getBlockState(cell);
            if (!opens(state) || !state.getValue(BlockStateProperties.OPEN)) return true;
            boolean clear = !way.intersects(new AABB(cell)) && !near(mob, cell, state.getBlock() instanceof TrapDoorBlock ? HATCH : 1.5)
                || !walking && state.setValue(BlockStateProperties.OPEN, false).getCollisionShape(level, cell)
                    .move(cell.getX(), cell.getY(), cell.getZ()).toAabbs().stream().noneMatch(mob.getBoundingBox()::intersects);
            if (clear) use(mob, hands, level, cell);
            return clear;
        });
    }

    // The body's box where it stands and at its next step. A body wider or taller than a block needs both leaves of a double
    // door, or both of two gates stacked, open for the step. A body thrown or teleported far from its path reaches only a
    // step's length towards it.
    private static AABB way(Mob mob, Path path) {
        var box = mob.getBoundingBox();
        if (path == null || path.isDone()) return box;
        var step = path.getNextEntityPos(mob).subtract(mob.position());
        return box.minmax(box.move(step.lengthSqr() > 2.25 ? step.normalize().scale(1.5) : step));
    }

    // A hatch opens from two and a half blocks below, and shuts once the body is as far past it.
    private static final double HATCH = 2.5;

    private static boolean near(Mob mob, BlockPos cell, double reach) {
        return mob.position().distanceToSqr(Vec3.atBottomCenterOf(cell)) <= reach * reach;
    }

    private static boolean opens(BlockState state) {
        return state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock || state.getBlock() instanceof TrapDoorBlock;
    }

    // Uses a door, gate or trapdoor as a player's hand does, which an iron one ignores; says whether it moved.
    private static boolean use(Mob mob, AgentHands hands, ServerLevel level, BlockPos cell) {
        var before = level.getBlockState(cell);
        using = mob;
        try { before.useWithoutItem(level, hands, new BlockHitResult(Vec3.atCenterOf(cell), Direction.UP, cell, false)); }
        finally { using = null; }
        if (level.getBlockState(cell) == before) return false;
        Compat.swing(mob, InteractionHand.MAIN_HAND);
        return true;
    }
}
