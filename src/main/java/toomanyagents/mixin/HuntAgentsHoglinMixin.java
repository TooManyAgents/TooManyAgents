package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.Optional;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.hoglin.Hoglin;
import net.minecraft.world.entity.monster.hoglin.HoglinAi;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** Hoglins hunt agents as they hunt players. */
@Mixin(HoglinAi.class)
abstract class HuntAgentsHoglinMixin {
    @WrapOperation(method = "findNearestValidAttackTarget", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/ai/Brain;getMemory(Lnet/minecraft/world/entity/ai/memory/MemoryModuleType;)Ljava/util/Optional;"))
    private static Optional<? extends LivingEntity> huntAgents(Brain<?> brain, MemoryModuleType<?> type,
            Operation<Optional<? extends LivingEntity>> original, @Local(argsOnly = true) Hoglin mob) {
        var memory = original.call(brain, type);
        return type == MemoryModuleType.NEAREST_VISIBLE_ATTACKABLE_PLAYER ? AgentRules.hunt(mob, memory, agent -> true) : memory;
    }
}
