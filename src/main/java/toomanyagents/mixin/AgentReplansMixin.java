package toomanyagents.mixin;

import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.AgentRules;

/**
 * When a block on an agent's way changes, its walk drops the path and plans again by its own rules and length
 * (AgentActions), not vanilla's, which are a mob's and stop at its follow range. A body off the ground, as on a ladder,
 * keeps its way until it is back on the ground, since a walk plans from there. A door, gate or hatch its own walk opens
 * or shuts changes nothing: the way was planned through it (Doorways), and wandering, which never plans again, would stop.
 */
@Mixin(PathNavigation.class)
abstract class AgentReplansMixin {
    @Shadow @Final protected Mob mob;
    @Shadow protected boolean hasDelayedRecomputation;
    @Shadow public abstract void stop();

    @Inject(method = "recomputePath", at = @At("HEAD"), cancellable = true)
    private void ownRules(CallbackInfo ci) {
        if (!((Object) this instanceof GroundPathNavigation) || !AgentRules.isAgent(mob)) return;
        ci.cancel();
        if (AgentRules.usesDoorway(mob)) return;
        hasDelayedRecomputation = !mob.onGround() && !mob.isInLiquid();
        if (!hasDelayedRecomputation) stop();
    }
}
