package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import java.util.EnumSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/**
 * An agent's walk crosses what a player crosses where vanilla's mobs keep off: rails, fence gates it opens as it opens
 * doors (Doorways), and berry bushes, which hold it as honey does and cost enough that it goes round when it can
 * (AgentRules.stepCost). A closed trapdoor in the top of its block is a step up onto it, unless it is a hatch over a
 * ladder, which the walk opens and climbs through (AgentClimbsMixin) unless it is iron. It goes round a door, gate or
 * hatch an active ward keeps shut.
 */
@Mixin(WalkNodeEvaluator.class)
abstract class AgentCrossesMixin extends NodeEvaluator {
    @ModifyReturnValue(method = "getPathType(Lnet/minecraft/world/level/pathfinder/PathfindingContext;III)Lnet/minecraft/world/level/pathfinder/PathType;",
        at = @At("RETURN"))
    private PathType crossing(PathType type, PathfindingContext context, int x, int y, int z) {
        // Vanilla keeps off a gate as a fence, off a closed door unless it opens doors, and off a bush and the air over it as
        // damaging; most cells it doesn't.
        if (type.getMalus() >= 0) return type;
        var pos = new BlockPos(x, y, z);
        // A door a ward keeps shut is as an iron one to an agent's walks, wandering and following alike.
        if (type == PathType.DOOR_WOOD_CLOSED && AgentRules.isAgent(mob) && AgentRules.warded(mob, pos)) return PathType.DOOR_IRON_CLOSED;
        if (!AgentRules.plansWalk(mob)) return type;
        var state = context.getBlockState(pos);
        boolean gate = state.getBlock() instanceof FenceGateBlock && !state.getValue(FenceGateBlock.OPEN);
        if (gate && !AgentRules.warded(mob, pos)) return PathType.DOOR_WOOD_CLOSED;
        if (state.is(Blocks.SWEET_BERRY_BUSH)) return PathType.STICKY;
        if (state.isAir() && context.getBlockState(pos.below()).is(Blocks.SWEET_BERRY_BUSH)) return PathType.OPEN;
        return type;
    }

    @ModifyReturnValue(method = "getPathTypeWithinMobBB", at = @At("RETURN"))
    private Set<PathType> footing(Set<PathType> types, PathfindingContext context, int x, int y, int z) {
        if (!AgentRules.plansWalk(mob)) return types;
        // Vanilla's mobs keep off rails unless already on one.
        if (types.remove(PathType.UNPASSABLE_RAIL)) types.add(PathType.RAIL);
        // A closed trapdoor underfoot in the top of its block is a step; overhead, it blocks a body that reaches its underside.
        for (int dy = 0; dy < Mth.ceil(mob.getBbHeight()); dy++) {
            var cell = new BlockPos(x, y + dy, z);
            var state = context.getBlockState(cell);
            if (!(state.getBlock() instanceof TrapDoorBlock) || state.getValue(TrapDoorBlock.OPEN)) continue;
            boolean top = state.getValue(TrapDoorBlock.HALF) == Half.TOP;
            boolean hatch = context.getBlockState(cell.below()).is(Blocks.LADDER);
            if (dy == 0 ? (hatch ? state.is(Blocks.IRON_TRAPDOOR) || AgentRules.warded(mob, cell) : top) : !hatch && mob.getBbHeight() > dy + (top ? 0.8125 : 0))
                return EnumSet.of(PathType.BLOCKED);
        }
        return types;
    }
}
