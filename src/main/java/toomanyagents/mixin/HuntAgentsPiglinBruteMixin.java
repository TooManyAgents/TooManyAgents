package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.Optional;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.piglin.PiglinBruteAi;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** Piglin brutes hunt agents within the same range as players. */
@Mixin(PiglinBruteAi.class)
abstract class HuntAgentsPiglinBruteMixin {
    @WrapOperation(method = /*? if >=26.3 {*/ "findNearestValidAttackTarget" /*?} else {*/ /*"getTargetIfWithinRange"*//*?}*/, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/ai/Brain;getMemory(Lnet/minecraft/world/entity/ai/memory/MemoryModuleType;)Ljava/util/Optional;"))
    private static Optional<? extends LivingEntity> huntAgents(Brain<?> brain, MemoryModuleType<?> type,
            Operation<Optional<? extends LivingEntity>> original, @Local(argsOnly = true) AbstractPiglin mob) {
        var memory = original.call(brain, type);
        return type == MemoryModuleType.NEAREST_VISIBLE_ATTACKABLE_PLAYER ? AgentRules.hunt(mob, memory, agent -> true) : memory;
    }
}
