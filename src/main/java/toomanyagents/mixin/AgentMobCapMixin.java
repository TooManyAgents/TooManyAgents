package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** The mob cap grows with the chunks near agents' bodies, as with the chunks near players. */
@Mixin(ServerChunkCache.class)
abstract class AgentMobCapMixin {
    @WrapOperation(method = /*? if >=26.3 {*/ "tickChunks(Lnet/minecraft/util/profiling/ProfilerFiller;)V" /*?} else {*/ /*"tickChunks"*//*?}*/, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/DistanceManager;getNaturalSpawnChunkCount()I"))
    private int andAgents(DistanceManager players, Operation<Integer> original) {
        return original.call(players) + AgentPresence.spawnChunks(((ServerChunkCache) (Object) this).level, /*? if >=26.3 {*/ chunk -> players.hasPlayersNearby(chunk).toBoolean(true) /*?} else {*/ /*players::hasPlayersNearby*//*?}*/);
    }
}
