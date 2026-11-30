package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
//? if >=26.3 {
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?}
import java.util.List;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** Chunks near an agent's body spawn mobs and random tick, as chunks near a player do, with its own local mob cap. */
@Mixin(ChunkMap.class)
abstract class AgentSpawnChunksMixin {
    @Shadow @Final ServerLevel level;

    //? if >=26.3 {
    @Shadow public abstract ChunkHolder getVisibleChunkIfPresent(long key);

    // Spawning goes through the private check too, which the public one skips when no player is within eight chunks.
    @ModifyReturnValue(method = {"anyPlayerCloseEnoughForSpawning", "anyPlayerCloseEnoughForSpawningInternal"}, at = @At("RETURN"))
    //?} else
    /*@ModifyReturnValue(method = "anyPlayerCloseEnoughForSpawning", at = @At("RETURN"))*/
    private boolean orAgent(boolean player, ChunkPos chunk) {
        return player || AgentPresence.near(level, chunk);
    }

    //? if >=26.3 {
    // Only chunks near players are candidates to spawn in; those near bodies join them.
    @Inject(method = "collectSpawningChunks", at = @At("TAIL"))
    private void andAgentChunks(List<LevelChunk> output, CallbackInfo callback) {
        var near = AgentPresence.nearChunks(level);
        if (near.isEmpty()) return;
        var listed = new LongOpenHashSet();
        for (var chunk : output) listed.add(chunk.getPos().pack());
        for (long key : near) {
            if (listed.contains(key)) continue;
            var holder = getVisibleChunkIfPresent(key);
            var chunk = holder == null ? null : holder.getTickingChunk();
            if (chunk != null) output.add(chunk);
        }
    }
    //?}

    @ModifyReturnValue(method = "getPlayersCloseForSpawning", at = @At("RETURN"))
    private List<ServerPlayer> andAgents(List<ServerPlayer> players, ChunkPos chunk) {
        return AgentPresence.with(players, level, chunk);
    }
}
