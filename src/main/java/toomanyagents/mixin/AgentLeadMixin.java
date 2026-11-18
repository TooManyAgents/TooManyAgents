package toomanyagents.mixin;

import net.minecraft.network.protocol.game.ClientboundSetEntityLinkPacket;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.AgentHands;

/** A lead an agent holds is drawn to its body: its hands hold it, and they aren't an entity any game client knows. */
@Mixin(ClientboundSetEntityLinkPacket.class)
abstract class AgentLeadMixin {
    @Shadow @Final @Mutable private int destId;

    @Inject(method = "<init>(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;)V", at = @At("TAIL"))
    private void drawnToBody(Entity leashed, Entity holder, CallbackInfo callback) {
        if (holder instanceof AgentHands hands) destId = hands.body().getId();
    }
}
