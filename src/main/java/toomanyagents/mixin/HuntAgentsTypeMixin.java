package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
//? if >=26.3 {
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.monster.breeze.Breeze;
//?} else {
/*import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
*///?}
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** Mobs that pick targets by type, like breezes, see an agent as the player it stands in for. */
//? if >=26.3 {
@Mixin({Breeze.class, IronGolem.class})
//?} else
/*@Mixin(TargetingConditions.class)*/
abstract class HuntAgentsTypeMixin {
    //? if >=26.3 {
    @WrapOperation(method = "canAttack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;is(Ljava/lang/Object;)Z"))
    private boolean asPlayer(LivingEntity target, Object type, Operation<Boolean> original) {
        return AgentRules.isAgent(target) ? type == EntityTypes.PLAYER : original.call(target, type);
    }
    //?} else {
    /*@WrapOperation(method = "test", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/LivingEntity;canAttackType(Lnet/minecraft/world/entity/EntityType;)Z"))
    private boolean asPlayer(LivingEntity attacker, EntityType<?> type, Operation<Boolean> original,
                             @Local(argsOnly = true, ordinal = 1) LivingEntity target) {
        return original.call(attacker, AgentRules.isAgent(target) ? EntityType.PLAYER : type);
    }
    *///?}
}
