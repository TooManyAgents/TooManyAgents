package toomanyagents.mixin;

//? if >=1.21.6 {
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?} else {
/*import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
*///?}
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import toomanyagents.AgentHands;

/** A body's hands save into it just before Minecraft saves it: unloading, world saves, dimension changes, archiving. */
@Mixin(Entity.class)
abstract class EntitySaveMixin {
    @Inject(method = "saveWithoutId", at = @At("HEAD"))
    //? if >=1.21.6 {
    private void saveHands(ValueOutput output, CallbackInfo callback) {
    //?} else
    /*private void saveHands(CompoundTag tag, CallbackInfoReturnable<CompoundTag> callback) {*/
        AgentHands.saving((Entity) (Object) this);
    }
}
