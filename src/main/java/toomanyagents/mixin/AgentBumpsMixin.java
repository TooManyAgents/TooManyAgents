package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
//? if >=26.3 {
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.OldMinecartBehavior;
//?} else {
/*import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.boat.Boat;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** A boat or minecart doesn't take an agent's body aboard by bumping into it, as it never does a player. */
//? if >=26.3 {
@Mixin({AbstractBoat.class, OldMinecartBehavior.class, NewMinecartBehavior.class})
//?} else
/*@Mixin({Boat.class, AbstractMinecart.class})*/
abstract class AgentBumpsMixin {
    @WrapOperation(method = /*? if >=26.3 {*/ {"tick", "pushAndPickupEntities", "pickupEntities"} /*?} else {*/ /*"tick"*//*?}*/, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;startRiding(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean notAgents(Entity passenger, Entity vehicle, Operation<Boolean> original) {
        return !(passenger instanceof LivingEntity living && AgentRules.isAgent(living)) && original.call(passenger, vehicle);
    }
}
