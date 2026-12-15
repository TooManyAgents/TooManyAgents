package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.PowderSnowBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentRules;

/**
 * An agent's walk climbs ladders, vines and scaffolding as a player does: straight up and down them, catching on them when it
 * drops into them, and standing on top of scaffolding. Stepping off at the top is the walk's ordinary step up. It also crosses
 * powder snow only in boots that hold it up.
 */
@Mixin(WalkNodeEvaluator.class)
abstract class AgentClimbsMixin extends NodeEvaluator {
    @Shadow protected abstract PathType getCachedPathType(int x, int y, int z);
    @Shadow protected abstract boolean isNeighborValid(Node node, Node from);
    @Shadow private Node getNodeAndUpdateCostToMax(int x, int y, int z, PathType type, float malus) { throw new AssertionError(); }

    @ModifyReturnValue(method = "getNeighbors", at = @At("RETURN"))
    private int climb(int count, Node[] neighbors, Node from) {
        if (!AgentRules.plansWalk(mob)) return count;
        // Up from a climbable cell, into the next one or onto scaffolding's top; not into the air above a ladder's top.
        if (climbable(from.x, from.y, from.z)) {
            var type = getCachedPathType(from.x, from.y + 1, from.z);
            if (type != PathType.OPEN || climbable(from.x, from.y + 1, from.z)) count = add(neighbors, count, from, from.y + 1, type);
        }
        // Down through a hatch however it is hinged, as up through one.
        if (climbable(from.x, from.y - 1, from.z) || hatch(new BlockPos(from.x, from.y - 1, from.z)))
            count = add(neighbors, count, from, from.y - 1, getCachedPathType(from.x, from.y - 1, from.z));
        return count;
    }

    private int add(Node[] neighbors, int count, Node from, int y, PathType type) {
        float malus = mob.getPathfindingMalus(type);
        if (malus < 0) return count;
        var node = getNodeAndUpdateCostToMax(from.x, y, from.z, type, malus);
        if (isNeighborValid(node, from)) neighbors[count++] = node;
        return count;
    }

    // Stepping into a ladder, vines or scaffolding catches on it, and so does dropping into one at least two blocks tall,
    // with no fall damage; one block at the bottom of a drop is too short to slow it, and so are two after a long fall,
    // which crosses them in a tick or two. Past the longest catch, the walk's ordinary drop rules decide.
    private static final int CATCH = 24;

    @Inject(method = "tryFindFirstGroundNodeBelow", at = @At("HEAD"), cancellable = true)
    private void catchOnClimbable(int x, int y, int z, CallbackInfoReturnable<Node> result) {
        if (!AgentRules.plansWalk(mob)) return;
        for (int i = y; i > Math.max(mob.level().getMinY(), y - CATCH); i--) {
            var type = getCachedPathType(x, i, z);
            if (climbable(x, i, z) && (i == y || climbable(x, i - 1, z))) {
                float malus = mob.getPathfindingMalus(type);
                if (malus >= 0) result.setReturnValue(getNodeAndUpdateCostToMax(x, i, z, type, malus));
                return;
            }
            if (type != PathType.OPEN) return;
        }
    }

    // Scaffolding is solid underfoot, unless the body sneaks down through it. Powder snow holds it up only in leather boots,
    // and then is a block to step up onto.
    @ModifyReturnValue(method = "getPathType(Lnet/minecraft/world/level/pathfinder/PathfindingContext;III)Lnet/minecraft/world/level/pathfinder/PathType;",
        at = @At("RETURN"))
    private PathType footing(PathType type, PathfindingContext context, int x, int y, int z) {
        if (!AgentRules.plansWalk(mob)) return type;
        if (type == PathType.OPEN && context.getBlockState(new BlockPos(x, y - 1, z)).is(Blocks.SCAFFOLDING))
            return WalkNodeEvaluator.checkNeighbourBlocks(context, x, y, z, PathType.WALKABLE);
        if (type == PathType.ON_TOP_OF_POWDER_SNOW || type == PathType.POWDER_SNOW) {
            boolean holds = PowderSnowBlock.canEntityWalkOnPowderSnow(mob);
            if (type == PathType.ON_TOP_OF_POWDER_SNOW && !holds) return PathType.POWDER_SNOW;
            if (type == PathType.POWDER_SNOW && holds) return PathType.BLOCKED;
        }
        return type;
    }

    // Climbing, the body holds itself up at the bottom of its cell, as it would standing.
    @ModifyReturnValue(method = "getFloorLevel(Lnet/minecraft/core/BlockPos;)D", at = @At("RETURN"))
    private double climbingFloor(double floor, BlockPos pos) {
        return AgentRules.plansWalk(mob) && (climbable(pos.getX(), pos.getY(), pos.getZ()) || currentContext.getBlockState(pos.below()).is(Blocks.SCAFFOLDING))
            ? pos.getY() : floor;
    }

    // A hatch hinged as the ladder under it is part of it, as vanilla has it: open, it climbs as a ladder.
    private boolean climbable(int x, int y, int z) {
        var pos = new BlockPos(x, y, z);
        var state = currentContext.getBlockState(pos);
        return state.is(BlockTags.CLIMBABLE)
            || hatch(pos) && currentContext.getBlockState(pos.below()).getValue(LadderBlock.FACING) == state.getValue(TrapDoorBlock.FACING);
    }

    // A trapdoor over a ladder, which the walk opens to climb through (Doorways) unless it is iron or warded.
    private boolean hatch(BlockPos pos) {
        var state = currentContext.getBlockState(pos);
        return state.getBlock() instanceof TrapDoorBlock && currentContext.getBlockState(pos.below()).is(Blocks.LADDER)
            && (state.getValue(TrapDoorBlock.OPEN) || !state.is(Blocks.IRON_TRAPDOOR) && !AgentRules.warded(mob, pos));
    }
}
