package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.boss.enderdragon.phases.DragonHoldingPatternPhase;
import net.minecraft.world.entity.boss.enderdragon.phases.DragonLandingApproachPhase;
import net.minecraft.world.entity.boss.enderdragon.phases.DragonSittingScanningPhase;
import net.minecraft.world.entity.player.Player;
//? if <26.3
/*import net.minecraft.world.level.Level;*/
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** The dragon strafes, charges, breathes at and lands away from the nearest agent as from the nearest player. */
@Mixin({DragonHoldingPatternPhase.class, DragonLandingApproachPhase.class, DragonSittingScanningPhase.class})
abstract class AgentDragonTargetsMixin {
    //? if >=26.3 {
    @WrapOperation(method = {"findNewTarget", "doServerTick"}, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ServerLevel;getNearestPlayer(Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;Lnet/minecraft/world/entity/LivingEntity;DDD)Lnet/minecraft/world/entity/player/Player;"))
    private Player orAgent(ServerLevel level, TargetingConditions conditions, LivingEntity dragon, double x, double y, double z, Operation<Player> original) {
        var player = original.call(level, conditions, dragon, x, y, z);
        return AgentPresence.nearest(level, player, x, y, z, body -> conditions.test(level, dragon, body));
    }
    //?} else {
    /*@WrapOperation(method = {"findNewTarget", "doServerTick"}, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;getNearestPlayer(Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;Lnet/minecraft/world/entity/LivingEntity;DDD)Lnet/minecraft/world/entity/player/Player;"))
    private Player orAgent(Level level, TargetingConditions conditions, LivingEntity dragon, double x, double y, double z, Operation<Player> original) {
        var player = original.call(level, conditions, dragon, x, y, z);
        return level instanceof ServerLevel server ? AgentPresence.nearest(server, player, x, y, z, body -> conditions.test(dragon, body)) : player;
    }
    *///?}
}
