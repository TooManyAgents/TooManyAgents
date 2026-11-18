package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Guardian;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** Guardians pick players, squid and axolotls out of everything alive; an agent is picked as a player is. */
@Mixin(targets = "net.minecraft.world.entity.monster.Guardian$GuardianAttackSelector")
abstract class HuntAgentsGuardianMixin {
    @Shadow @Final private Guardian guardian;

    @ModifyReturnValue(method = "test(Lnet/minecraft/world/entity/LivingEntity;)Z", at = @At("RETURN"))
    private boolean orAgent(boolean hunted, LivingEntity entity) {
        return hunted || entity != null && AgentRules.hunted(entity) && entity.distanceToSqr(guardian) > 9;
    }
}
