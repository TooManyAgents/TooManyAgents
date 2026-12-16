package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** An agent's walk takes the drops its body can afford, whatever its species would take, counting what it lands on. */
@Mixin(WalkNodeEvaluator.class)
abstract class AgentDropsMixin extends NodeEvaluator {
    // Any drop is looked down to its landing, which then decides.
    @WrapOperation(method = "tryFindFirstGroundNodeBelow", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/Mob;getMaxFallDistance()I"))
    private int agentDrop(Mob mob, Operation<Integer> original) {
        return AgentRules.plansWalk(mob) ? Integer.MAX_VALUE : original.call(mob);
    }

    @ModifyReturnValue(method = "tryFindFirstGroundNodeBelow", at = @At("RETURN"))
    private Node agentLanding(Node landing, int x, int y, int z) {
        if (!AgentRules.plansWalk(mob) || landing.costMalus < 0) return landing;
        var below = landing.asBlockPos().below();
        return AgentRules.takesDrop(y - landing.y, currentContext.getBlockState(below), landing.type == PathType.WATER) ? landing : null;
    }
}
