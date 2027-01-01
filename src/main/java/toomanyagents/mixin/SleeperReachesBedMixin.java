package toomanyagents.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
//? if >=26.3 {
import net.minecraft.core.BlockPos;
import net.minecraft.network.syncher.EntityDataAccessor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?}

/**
 * A client puts a sleeper in its bed. Newer Minecraft versions then went on with the sleeper's last steps from there, which
 * showed it past the bed for seconds.
 */
@Mixin(LivingEntity.class)
abstract class SleeperReachesBedMixin {
    //? if >=26.3 {
    @Shadow @Final private static EntityDataAccessor<java.util.Optional<BlockPos>> SLEEPING_POS_ID;

    @Inject(method = "onSyncedDataUpdated", at = @At("TAIL"))
    private void stopAtBed(EntityDataAccessor<?> changed, CallbackInfo callback) {
        var sleeper = (LivingEntity) (Object) this;
        if (SLEEPING_POS_ID.equals(changed) && sleeper.isSleeping()) sleeper.getInterpolation().cancel();
    }
    //?}
}
