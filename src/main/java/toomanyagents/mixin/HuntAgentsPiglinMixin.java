package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.Optional;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinAi;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** Piglins hunt agents as they hunt players: when angered universally, or when the agent wears no gold. */
@Mixin(PiglinAi.class)
abstract class HuntAgentsPiglinMixin {
    @WrapOperation(method = "findNearestValidAttackTarget", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/ai/Brain;getMemory(Lnet/minecraft/world/entity/ai/memory/MemoryModuleType;)Ljava/util/Optional;"))
    private static Optional<? extends LivingEntity> huntAgents(Brain<?> brain, MemoryModuleType<?> type,
            Operation<Optional<? extends LivingEntity>> original, @Local(argsOnly = true) Piglin mob) {
        var memory = original.call(brain, type);
        if (type == MemoryModuleType.NEAREST_VISIBLE_ATTACKABLE_PLAYER) return AgentRules.hunt(mob, memory, agent -> true);
        if (type == MemoryModuleType.NEAREST_TARGETABLE_PLAYER_NOT_WEARING_GOLD)
            return AgentRules.hunt(mob, memory, agent -> !PiglinAi./*? if >=26.3 {*/ isWearingSafeArmor /*?} else {*/ /*isWearingGold*//*?}*/(agent));
        return memory;
    }
}
