package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.LivingEntity;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/**
 * An agent's body freezes in powder snow as a player does. It moves after its own tick, so by the time the tick asks
 * whether it's in powder snow the answer has been reset; what its last move found is kept as wasInPowderSnow.
 */
@Mixin(LivingEntity.class)
abstract class AgentFreezesMixin {
    @WrapOperation(method = "aiStep", at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/LivingEntity;isInPowderSnow:Z", opcode = Opcodes.GETFIELD))
    private boolean inPowderSnow(LivingEntity entity, Operation<Boolean> original) {
        return original.call(entity) || entity.wasInPowderSnow && AgentRules.isAgent(entity);
    }
}
