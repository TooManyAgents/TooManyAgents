package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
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

    @ModifyReturnValue(method = "anyPlayerCloseEnoughForSpawning", at = @At("RETURN"))
    private boolean orAgent(boolean player, ChunkPos chunk) {
        return player || AgentPresence.near(level, chunk);
    }

    @ModifyReturnValue(method = "getPlayersCloseForSpawning", at = @At("RETURN"))
    private List<ServerPlayer> andAgents(List<ServerPlayer> players, ChunkPos chunk) {
        return AgentPresence.with(players, level, chunk);
    }
}
