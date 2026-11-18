package toomanyagents.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.AgentHands;

/** A body spinning from a Riptide launch hits what it touches, as a spinning player does: only a player's touch does anything in vanilla. */
@Mixin(LivingEntity.class)
abstract class AgentSpinAttackMixin {
    @Inject(method = "doAutoAttackOnTouch", at = @At("HEAD"))
    private void agentSpinHits(LivingEntity target, CallbackInfo callback) {
        var hands = AgentHands.of((Entity) (Object) this);
        if (hands != null) hands.spinHit(target);
    }
}
