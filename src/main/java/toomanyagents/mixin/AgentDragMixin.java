package toomanyagents.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
//? if >=26.3 {
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.AgentRules;
//?}

/**
 * An agent's body, which has no AI, loses 2% of its motion each tick, as 1.21.1's aiStep slows every mob without AI.
 * Its pace (Gait) counts on it. 26.3 slows only mobs the server doesn't move, so a body there would go faster.
 */
@Mixin(LivingEntity.class)
abstract class AgentDragMixin {
    //? if >=26.3 {
    @Inject(method = "aiStep", at = @At("HEAD"))
    private void drag(CallbackInfo info) {
        if ((Object) this instanceof Mob mob && mob.isNoAi() && AgentRules.isAgent(mob)) mob.setDeltaMovement(mob.getDeltaMovement().scale(0.98));
    }
    //?}
}
