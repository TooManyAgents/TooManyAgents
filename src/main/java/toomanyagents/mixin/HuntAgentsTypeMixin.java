package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** Mobs that pick targets by type, like breezes, see an agent as the player it stands in for. */
@Mixin(TargetingConditions.class)
abstract class HuntAgentsTypeMixin {
    @WrapOperation(method = "test", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/LivingEntity;canAttackType(Lnet/minecraft/world/entity/EntityType;)Z"))
    private boolean asPlayer(LivingEntity attacker, EntityType<?> type, Operation<Boolean> original,
                             @Local(argsOnly = true, ordinal = 1) LivingEntity target) {
        return original.call(attacker, AgentRules.isAgent(target) ? EntityType.PLAYER : type);
    }
}
