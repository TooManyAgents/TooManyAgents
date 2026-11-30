package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Enderman;
//? if >=26.3 {
import net.minecraft.world.entity.EntityReference;
//?} else
/*import net.minecraft.world.phys.Vec3;*/
import net.neoforged.neoforge.common.CommonHooks;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** An agent's body that looks an enderman in the eye angers it, as a player does, unless it wears a carved pumpkin. */
@Mixin(targets = "net.minecraft.world.entity.monster.Enderman$EndermanLookForPlayerGoal")
abstract class AgentEndermanStareMixin {
    @Shadow @Final private Enderman enderman;

    @ModifyReturnValue(method = "canUse", at = @At("RETURN"))
    private boolean orAgent(boolean player) {
        if (player || !(enderman.level() instanceof ServerLevel level) || enderman.getTarget() != null) return player;
        double range = enderman.getAttributeValue(Attributes.FOLLOW_RANGE);
        for (var standIn : AgentPresence.standIns(level)) {
            var body = standIn.body;
            if (!standIn.mortal() || !body.isAlive() || body.distanceToSqr(enderman) > range * range) continue;
            //? if >=26.3 {
            if (body.getItemBySlot(EquipmentSlot.HEAD).isGazeDisguise(standIn, enderman) || CommonHooks.shouldSuppressEnderManAnger(enderman, standIn)) continue;
            // Vanilla's test: the eyes within a narrowing cone of the body's view, and nothing in between.
            if (!enderman.isLookingAtMe(body, 0.025, true, false, enderman.getEyeY())) continue;
            //?} else {
            /*if (CommonHooks.shouldSuppressEnderManAnger(enderman, standIn, body.getItemBySlot(EquipmentSlot.HEAD))) continue;
            // Vanilla's test: the eyes within a narrowing cone of the body's view, and nothing in between.
            var toward = new Vec3(enderman.getX() - body.getX(), enderman.getEyeY() - body.getEyeY(), enderman.getZ() - body.getZ());
            double distance = toward.length();
            if (body.getViewVector(1).normalize().dot(toward.normalize()) <= 1 - 0.025 / distance || !body.hasLineOfSight(enderman)) continue;
            *///?}
            enderman.setBeingStaredAt();
            enderman.setTarget(body);
            enderman.setPersistentAngerTarget(/*? if >=26.3 {*/ EntityReference.of(body) /*?} else {*/ /*body.getUUID()*//*?}*/);
            enderman.startPersistentAngerTimer();
            return false;
        }
        return false;
    }
}
