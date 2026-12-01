package toomanyagents.mixin;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
//? if >=26.3
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import toomanyagents.ScriptVehicleControls;

/** Supply native ridden input at the mount's ordinary travel call. */
@Mixin(LivingEntity.class)
abstract class VehicleLivingMixin {
    //? if >=26.3 {
    @ModifyExpressionValue(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;isEffectiveAi()Z", ordinal = 1))
    private boolean orOwned(boolean effective) {
        return effective || ScriptVehicleControls.owned((LivingEntity) (Object) this);
    }
    //?}

    @Redirect(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;travel(Lnet/minecraft/world/phys/Vec3;)V"))
    private void ownedRiderInput(LivingEntity mount, Vec3 input) {
        if (!ScriptVehicleControls.travel(mount, input)) mount.travel(input);
    }
}
