package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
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

    @Inject(method = "tryFindFirstGroundNodeBelow", at = @At("RETURN"), cancellable = true)
    private void agentLanding(int x, int y, int z, CallbackInfoReturnable<Node> result) {
        var landing = result.getReturnValue();
        if (landing.costMalus < 0 || !AgentRules.plansWalk(mob)) return;
        var below = landing.asBlockPos().below();
        if (!AgentRules.takesDrop(y - landing.y, currentContext.getBlockState(below), landing.type == PathType.WATER)) result.setReturnValue(null);
    }
}
