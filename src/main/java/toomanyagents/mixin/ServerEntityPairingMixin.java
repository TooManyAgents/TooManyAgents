package toomanyagents.mixin;

//? if >=26.3 {
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
//?} else {
/*import java.util.function.Consumer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
*///?}
import net.minecraft.network.protocol.game.VecDeltaCodec;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A player who starts seeing an entity is told where it was last sent, which after a teleport (an agent catching up with
 * its player, an end gateway, /tp) can be far behind: their client puts it where it has no chunks, it never ticks there
 * to catch up, and it stays invisible. Bring everyone up to date first, so the new player gets where it is now.
 */
@Mixin(ServerEntity.class)
abstract class ServerEntityPairingMixin {
    @Shadow @Final private Entity entity;
    //? if >=26.3 {
    @Shadow @Final private ServerEntity.Synchronizer synchronizer;
    //?} else
    /*@Shadow @Final private Consumer<Packet<?>> broadcast;*/
    @Shadow @Final private VecDeltaCodec positionCodec;

    @Inject(method = "addPairing", at = @At("HEAD"))
    private void sendCurrentPosition(ServerPlayer player, CallbackInfo callback) {
        var now = entity.trackingPosition();
        // Riders follow their vehicle; within a few blocks, ordinary position updates catch the client up.
        if (entity.isPassenger() || positionCodec.getBase().distanceToSqr(now) <= 8 * 8) return;
        // Players already seeing it get an absolute position, so they stay in step with the new base.
        //? if >=26.3 {
        synchronizer.sendToTrackingPlayers(ClientboundEntityPositionSyncPacket.of(entity));
        //?} else
        /*broadcast.accept(new ClientboundTeleportEntityPacket(entity));*/
        positionCodec.setBase(now);
    }
}
