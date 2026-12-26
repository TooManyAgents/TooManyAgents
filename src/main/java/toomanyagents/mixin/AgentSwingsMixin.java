package toomanyagents.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
//? if <26.3 {
/*import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Monster;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}

/** An agent's swing plays on every body. 1.21.1 plays it only for monsters and players; later versions need nothing here. */
@Mixin(LivingEntity.class)
abstract class AgentSwingsMixin {
    //? if <26.3 {
    /*@Shadow public boolean swinging;
    @Shadow protected abstract void updateSwingTime();

    @Inject(method = "aiStep", at = @At("HEAD"))
    private void swing(CallbackInfo callback) {
        // Clients aren't told which bodies are agents', but every agent's is without AI.
        if (swinging && (Object) this instanceof Mob mob && mob.isNoAi() && !(mob instanceof Monster)) updateSwingTime();
    }
    *///?}
}
