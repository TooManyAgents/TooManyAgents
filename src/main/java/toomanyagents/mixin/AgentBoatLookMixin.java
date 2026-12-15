package toomanyagents.mixin;

import org.spongepowered.asm.mixin.Mixin;
//? if >=26.3 {
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentRules;
//?} else
/*import net.minecraft.world.entity.vehicle.Boat;*/

/**
 * An agent's body looks around in a boat as a player does, and as every rider does on 1.21.1: its view turns with its
 * head up to 105 degrees off the bow, instead of a creature's body being held to the bow.
 */
@Mixin(/*? if >=26.3 {*/ AbstractBoat.class /*?} else {*/ /*Boat.class*//*?}*/)
abstract class AgentBoatLookMixin {
    //? if >=26.3 {
    @Shadow private float calculatePassengerBodyYRot(Entity passenger) { throw new AssertionError(); }

    @Inject(method = "clampRotation", at = @At("HEAD"), cancellable = true)
    private void asPlayer(Entity passenger, CallbackInfoReturnable<Float> result) {
        if (!(passenger instanceof LivingEntity body) || !AgentRules.isAgent(body)) return;
        float bow = calculatePassengerBodyYRot(passenger);
        body.setYBodyRot(bow);
        float delta = Mth.wrapDegrees(body.getYRot() - bow), turn = Math.clamp(delta, -105F, 105F) - delta;
        body.setYRot(body.getYRot() + turn);
        body.setYHeadRot(body.getYRot());
        result.setReturnValue(turn);
    }
    //?}
}
