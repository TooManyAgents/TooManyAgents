package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentHands;
import toomanyagents.AgentPresence;

/** An agent's hands and stand-in are in no client's player list, so their game mode is told to no one. */
@Mixin(ServerPlayerGameMode.class)
abstract class HandsGameModeMixin {
    @Shadow @Final protected ServerPlayer player;

    @WrapWithCondition(method = "changeGameModeForPlayer", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/players/PlayerList;broadcastAll(Lnet/minecraft/network/protocol/Packet;)V"))
    private boolean toPlayersOnly(PlayerList players, Packet<?> packet) {
        return !(player instanceof AgentHands || player instanceof AgentPresence.StandIn);
    }
}
