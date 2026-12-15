package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.PathFinder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** An agent's walk weighs the hurt of a drop, or of a berry bush, against climbing down or going round. */
@Mixin(PathFinder.class)
abstract class AgentDropCostMixin {
    @ModifyReturnValue(method = "distance", at = @At("RETURN"))
    private float hurtingDrops(float distance, Node from, Node to) {
        return distance + AgentRules.stepCost(from, to);
    }
}
