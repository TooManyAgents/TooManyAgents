package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
//? if <26.3
/*import net.minecraft.world.entity.EquipmentSlot;*/
import net.minecraft.world.entity.Mob;
//? if <26.3 {
/*import net.minecraft.world.item.ItemStack;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
//? if <26.3 {
/*import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentHands;
*///?}
import toomanyagents.AgentRules;

/**
 * An agent body never takes items as its mob type would: not from the ground, as a fox, allay, villager or zombie does.
 * Its hands collect what it picks up, and wear the armour a dispenser puts on it (AgentWearsDispensedMixin), which it
 * takes as a player does: whenever that slot is empty.
 */
@Mixin(Mob.class)
abstract class MobLootMixin {
    @WrapOperation(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Mob;canPickUpLoot()Z"))
    private boolean noLooting(Mob mob, Operation<Boolean> original) {
        return original.call(mob) && !AgentRules.isAgent(mob);
    }

    //? if <26.3 {
    /*@Inject(method = "canTakeItem", at = @At("HEAD"), cancellable = true)
    private void dressedByHands(ItemStack armour, CallbackInfoReturnable<Boolean> callback) {
        var mob = (Mob) (Object) this;
        if (!AgentRules.isAgent(mob)) return;
        var hands = AgentHands.of(mob);
        var slot = mob.getEquipmentSlotForItem(armour);
        // Not what its species wears on its body, as a wolf its armour: hands have no such slot.
        callback.setReturnValue(hands != null && slot != EquipmentSlot.BODY && hands.getItemBySlot(slot).isEmpty());
    }
    *///?}
}
