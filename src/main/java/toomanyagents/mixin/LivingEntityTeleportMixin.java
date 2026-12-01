package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
//? if >=26.3 {
import java.util.function.Predicate;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
//?}
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import toomanyagents.ScriptForcedMoveEvent;

@Mixin(LivingEntity.class)
abstract class LivingEntityTeleportMixin {
    //? if >=26.3 {
    // Every other overload ends in this one.
    @WrapMethod(method = "randomTeleport(DDDZLjava/util/function/Predicate;Lnet/minecraft/world/item/ItemStack;)Z")
    private boolean observeAcceptedRandomTeleport(double x, double y, double z, boolean particles, Predicate<BlockState> invalid,
                                                  ItemStack consumed, Operation<Boolean> original) {
        return ScriptForcedMoveEvent.observe((LivingEntity) (Object) this, () -> original.call(x, y, z, particles, invalid, consumed));
    }
    //?} else {
    /*@WrapMethod(method = "randomTeleport(DDDZ)Z")
    private boolean observeAcceptedRandomTeleport(double x, double y, double z, boolean particles, Operation<Boolean> original) {
        return ScriptForcedMoveEvent.observe((LivingEntity) (Object) this, () -> original.call(x, y, z, particles));
    }
    *///?}
}
