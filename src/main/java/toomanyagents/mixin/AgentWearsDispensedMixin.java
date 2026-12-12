package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
//? if >=26.3 {
import com.llamalad7.mixinextras.sugar.Local;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.dispenser.EquipDispenseBehavior;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import toomanyagents.AgentRules;
//?} else
//import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentHands;

/** A dispenser dresses an agent as it does a player: the armour, head, pumpkin or elytra goes on its hands, which dress the body. */
//? if >=26.3 {
@Mixin(EquipDispenseBehavior.class)
//?} else
//@Mixin(ArmorItem.class)
abstract class AgentWearsDispensedMixin {
    //? if >=26.3 {
    // Whether the body takes it, as a player does: whenever that slot of its hands is empty. A saddle goes on the body as on any mob.
    @WrapOperation(method = /*? if >=26.4 {*/ "execute" /*?} else {*/ /*"dispenseEquipment"*//*?}*/, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ServerLevel;getEntitiesOfClass(Ljava/lang/Class;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
    private /*? if <26.4 {*//*static*//*?}*/ List<LivingEntity> handsTake(ServerLevel level, Class<LivingEntity> type, AABB bounds,
                                                Predicate<? super LivingEntity> wears, Operation<List<LivingEntity>> original,
                                                @Local(argsOnly = true) ItemStack armour) {
        Predicate<LivingEntity> takes = entity -> {
            if (!(entity instanceof Mob mob) || !AgentRules.isAgent(mob)) return wears.test(entity);
            var slot = mob.getEquipmentSlotForItem(armour);
            if (slot.getType() == EquipmentSlot.Type.SADDLE) return wears.test(entity);
            var hands = AgentHands.of(mob);
            // Not what its species wears on its body, as a wolf its armour: hands have no such slot.
            return mob.isAlive() && !mob.isSpectator() && hands != null && slot != EquipmentSlot.BODY && hands.getItemBySlot(slot).isEmpty();
        };
        return original.call(level, type, bounds, takes);
    }
    //?}

    @WrapOperation(method = /*? if >=26.4 {*/ "execute" /*?} else if >=26.3 {*/ /*"dispenseEquipment"*//*?} else {*/ /*"dispenseArmor"*//*?}*/, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/LivingEntity;setItemSlot(Lnet/minecraft/world/entity/EquipmentSlot;Lnet/minecraft/world/item/ItemStack;)V"))
    private /*? if <26.4 {*//*static*//*?}*/ void ontoHands(LivingEntity wearer, EquipmentSlot slot, ItemStack armour, Operation<Void> original) {
        var hands = AgentHands.of(wearer);
        if (hands != null /*? if >=26.3 {*/ && slot.getType() != EquipmentSlot.Type.SADDLE /*?}*/) hands.dispensed(slot, armour);
        else original.call(wearer, slot, armour);
    }
}
