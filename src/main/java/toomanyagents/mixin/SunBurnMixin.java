package toomanyagents.mixin;

import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentRules;

/** Agent bodies take what a player would, so undead bodies don't burn in daylight. */
@Mixin(Mob.class)
abstract class SunBurnMixin {
    @Inject(method = "isSunBurnTick", at = @At("HEAD"), cancellable = true)
    private void noSunBurn(CallbackInfoReturnable<Boolean> callback) {
        if (AgentRules.isAgent((Mob) (Object) this)) callback.setReturnValue(false);
    }
}
