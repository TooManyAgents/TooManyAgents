package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentHands;

/** An ender pearl lands the agent that threw it. Vanilla lands only a player who is connected, which an agent's hands never are. */
@Mixin(ThrownEnderpearl.class)
abstract class AgentPearlMixin {
    @WrapOperation(method = "onHit", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;isAcceptingMessages()Z"))
    private boolean orAgent(ServerGamePacketListenerImpl connection, Operation<Boolean> original) {
        return connection.player instanceof AgentHands || original.call(connection);
    }
}
