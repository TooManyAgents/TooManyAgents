package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.sensing.TemptingSensor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/**
 * As AgentTemptsMixin, for the animals that think with a brain: goats, axolotls, camels, frogs, sniffers and armadillos.
 *
 * Lithium rewrites doTick on 26.3, still reading the level's players. Mixin only lets a later mixin into a method another
 * mod rewrote, so this one goes after the default priority of 1000.
 */
@Mixin(value = TemptingSensor.class, priority = 1100)
abstract class AgentTemptsBrainMixin {
    @WrapOperation(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/PathfinderMob;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;players()Ljava/util/List;"))
    private List<ServerPlayer> andAgents(ServerLevel level, Operation<List<ServerPlayer>> original, @Local(argsOnly = true) PathfinderMob mob) {
        // Not its own rider, as vanilla leaves out a player riding it.
        return AgentPresence.with(original.call(level), level, agent -> !mob.hasPassenger(agent.body));
    }
}
