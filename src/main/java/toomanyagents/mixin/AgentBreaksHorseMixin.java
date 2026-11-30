package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.goal.RunAroundLikeCrazyGoal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentHands;

/** An untamed horse takes to an agent riding it, or bucks it off, as it does a player: the agent's hands are that player. */
@Mixin(RunAroundLikeCrazyGoal.class)
abstract class AgentBreaksHorseMixin {
    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/animal/equine/AbstractHorse;getFirstPassenger()Lnet/minecraft/world/entity/Entity;"))
    private Entity agentRider(AbstractHorse horse, Operation<Entity> original) {
        var rider = original.call(horse);
        var hands = AgentHands.of(rider);
        return hands != null ? hands : rider;
    }
}
