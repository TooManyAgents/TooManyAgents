package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.TemptGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
//? if <26.3
/*import net.minecraft.world.level.Level;*/
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** An animal follows the food an agent holds as it does a player's, whichever is nearer. */
@Mixin(TemptGoal.class)
abstract class AgentTemptsMixin {
    //? if >=26.3 {
    @WrapOperation(method = "canUse", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ServerLevel;getNearestPlayer(Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/entity/player/Player;"))
    private Player orAgent(ServerLevel level, TargetingConditions conditions, LivingEntity mob, Operation<Player> original) {
        var player = original.call(level, conditions, mob);
        return AgentPresence.nearest(level, player, mob.getX(), mob.getY(), mob.getZ(), body -> conditions.test(level, mob, body));
    }
    //?} else {
    /*@WrapOperation(method = "canUse", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;getNearestPlayer(Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/entity/player/Player;"))
    private Player orAgent(Level level, TargetingConditions conditions, LivingEntity mob, Operation<Player> original) {
        var player = original.call(level, conditions, mob);
        if (!(level instanceof ServerLevel server)) return player;
        return AgentPresence.nearest(server, player, mob.getX(), mob.getY(), mob.getZ(), body -> conditions.test(mob, body));
    }
    *///?}
}
