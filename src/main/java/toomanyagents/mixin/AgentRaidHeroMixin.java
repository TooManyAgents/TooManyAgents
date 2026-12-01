package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
//? if >=26.3 {
import net.minecraft.world.entity.EntityTypes;
//?} else
//import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.entity.raid.Raider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentHands;
import toomanyagents.AgentRules;

/** An agent that kills a raider is one of the village's heroes, as a player is: its body gets Hero of the Village if the raid is won. */
@Mixin(Raider.class)
abstract class AgentRaidHeroMixin {
    //? if >=26.3 {
    @WrapOperation(method = "die", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;is(Ljava/lang/Object;)Z"))
    private boolean asPlayer(Entity killer, Object type, Operation<Boolean> original) {
        return killer instanceof LivingEntity living && AgentRules.isAgent(living) ? type == EntityTypes.PLAYER : original.call(killer, type);
    }
    //?} else {
    /*@WrapOperation(method = "die", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getType()Lnet/minecraft/world/entity/EntityType;"))
    private EntityType<?> asPlayer(Entity killer, Operation<EntityType<?>> original) {
        return killer instanceof LivingEntity living && AgentRules.isAgent(living) ? EntityTypes.PLAYER : original.call(killer);
    }
    *///?}

    // An arrow the agent shot was its hands'.
    @WrapOperation(method = "die", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/raid/Raid;addHeroOfTheVillage(Lnet/minecraft/world/entity/Entity;)V"))
    private void body(Raid raid, Entity hero, Operation<Void> original) {
        original.call(raid, hero instanceof AgentHands hands ? hands.body() : hero);
    }
}
