package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentHands;

/** A dispenser dresses an agent as it does a player: the armour, head, pumpkin or elytra goes on its hands, which dress the body. */
@Mixin(ArmorItem.class)
abstract class AgentWearsDispensedMixin {
    @WrapOperation(method = "dispenseArmor", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/LivingEntity;setItemSlot(Lnet/minecraft/world/entity/EquipmentSlot;Lnet/minecraft/world/item/ItemStack;)V"))
    private static void ontoHands(LivingEntity wearer, EquipmentSlot slot, ItemStack armour, Operation<Void> original) {
        var hands = AgentHands.of(wearer);
        if (hands != null) hands.dispensed(slot, armour);
        else original.call(wearer, slot, armour);
    }
}
