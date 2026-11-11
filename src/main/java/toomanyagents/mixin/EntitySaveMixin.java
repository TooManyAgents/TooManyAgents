package toomanyagents.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentHands;

/** A body's hands save into it just before Minecraft saves it: unloading, world saves, dimension changes, archiving. */
@Mixin(Entity.class)
abstract class EntitySaveMixin {
    @Inject(method = "saveWithoutId", at = @At("HEAD"))
    private void saveHands(CompoundTag tag, CallbackInfoReturnable<CompoundTag> callback) {
        AgentHands.saving((Entity) (Object) this);
    }
}
