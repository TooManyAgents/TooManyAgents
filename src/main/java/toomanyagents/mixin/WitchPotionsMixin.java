package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.monster.Witch;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/**
 * A witch body never drinks potions of its own making. Its type's other item habits are its AI's, which no body runs;
 * this one is in its every-tick step.
 */
@Mixin(Witch.class)
abstract class WitchPotionsMixin {
    @WrapOperation(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/monster/Witch;isAlive()Z"))
    private boolean noPotions(Witch witch, Operation<Boolean> original) {
        return original.call(witch) && !AgentRules.isAgent(witch);
    }
}
