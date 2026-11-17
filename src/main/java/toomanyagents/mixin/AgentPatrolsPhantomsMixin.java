package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.PatrolSpawner;
import net.minecraft.world.level.levelgen.PhantomSpawner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/**
 * Patrols and phantoms come for an agent that can be hurt as for a player: a patrol for one of them at random, phantoms
 * for one that hasn't slept in three days, which its stand-in's stats tell.
 */
@Mixin({PatrolSpawner.class, PhantomSpawner.class})
abstract class AgentPatrolsPhantomsMixin {
    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;players()Ljava/util/List;"))
    private List<ServerPlayer> andAgents(ServerLevel level, Operation<List<ServerPlayer>> original) {
        return AgentPresence.with(original.call(level), level, AgentPresence.StandIn::mortal);
    }
}
