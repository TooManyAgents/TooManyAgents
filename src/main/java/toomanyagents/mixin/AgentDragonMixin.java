package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.player.Player;
//? if <26.3
/*import net.minecraft.world.level.Level;*/
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;
import toomanyagents.AgentRules;

/** The dragon takes an agent's hits, as it takes only a player's, and turns on the nearest agent as on a player when a crystal breaks. */
@Mixin(EnderDragon.class)
abstract class AgentDragonMixin {
    //? if >=26.3 {
    @ModifyExpressionValue(method = "hurt(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/boss/enderdragon/EnderDragonPart;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
    //?} else
    /*@ModifyExpressionValue(method = "hurt(Lnet/minecraft/world/entity/boss/EnderDragonPart;Lnet/minecraft/world/damagesource/DamageSource;F)Z",*/
        at = @At(value = "CONSTANT", args = "classValue=net/minecraft/world/entity/player/Player"))
    private boolean orAgent(boolean player, @Local(argsOnly = true) DamageSource source) {
        return player || source.getEntity() instanceof LivingEntity attacker && AgentRules.isAgent(attacker);
    }

    //? if >=26.3 {
    @WrapOperation(method = "onCrystalDestroyed", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ServerLevel;getNearestPlayer(Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;DDD)Lnet/minecraft/world/entity/player/Player;"))
    private Player orAgent(ServerLevel level, TargetingConditions conditions, double x, double y, double z, Operation<Player> original) {
        var player = original.call(level, conditions, x, y, z);
        return AgentPresence.nearest(level, player, x, y, z, body -> conditions.test(level, null, body));
    }
    //?} else {
    /*@WrapOperation(method = "onCrystalDestroyed", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;getNearestPlayer(Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;DDD)Lnet/minecraft/world/entity/player/Player;"))
    private Player orAgent(Level level, TargetingConditions conditions, double x, double y, double z, Operation<Player> original) {
        var player = original.call(level, conditions, x, y, z);
        return level instanceof ServerLevel server ? AgentPresence.nearest(server, player, x, y, z, body -> conditions.test(null, body)) : player;
    }
    *///?}
}
