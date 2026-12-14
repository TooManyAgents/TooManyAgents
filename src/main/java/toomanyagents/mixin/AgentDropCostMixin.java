package toomanyagents.mixin;

import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.PathFinder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentRules;

/** An agent's walk weighs the hurt of a drop, or of a berry bush, against climbing down or going round. */
@Mixin(PathFinder.class)
abstract class AgentDropCostMixin {
    @Inject(method = "distance", at = @At("RETURN"), cancellable = true)
    private void hurtingDrops(Node from, Node to, CallbackInfoReturnable<Float> result) {
        float cost = AgentRules.stepCost(from, to);
        if (cost > 0) result.setReturnValue(result.getReturnValueF() + cost);
    }
}
