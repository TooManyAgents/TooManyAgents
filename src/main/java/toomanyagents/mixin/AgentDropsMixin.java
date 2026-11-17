package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** An agent's walk takes the drops its body can afford, whatever its species would take. */
@Mixin(WalkNodeEvaluator.class)
abstract class AgentDropsMixin {
    @WrapOperation(method = "tryFindFirstGroundNodeBelow", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/Mob;getMaxFallDistance()I"))
    private int agentDrop(Mob mob, Operation<Integer> original) {
        int drop = AgentRules.walkDrop(mob);
        return drop >= 0 ? drop : original.call(mob);
    }
}
