package toomanyagents.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
//? if >=26.3 {
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.world.InteractionHand;
//?}
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.common.NeoForge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.ScriptChunkChangeEvent;
import toomanyagents.ScriptEntitySignalEvent;

@Mixin(ServerChunkCache.class)
abstract class ServerChunkCacheMixin {
    @Inject(method = "blockChanged", at = @At("HEAD"))
    private void observeBlock(BlockPos position, CallbackInfo callback) {
        if (!ScriptChunkChangeEvent.watched) return;
        NeoForge.EVENT_BUS.post(new ScriptChunkChangeEvent(((ServerChunkCache) (Object) this).level, position.immutable(), null));
    }

    // The light engine reports from its own thread; observed on the server thread's next tick, as clients are told.
    @Inject(method = "onLightUpdate", at = @At("HEAD"))
    private void observeLight(LightLayer layer, SectionPos section, CallbackInfo callback) {
        if (ScriptChunkChangeEvent.watched) ScriptChunkChangeEvent.lightChanged(((ServerChunkCache) (Object) this).level, section);
    }

    //? if >=26.3 {
    // Signalled by the codes scripts know: a swing is 0, or 3 with the off hand, a wake 2, and critical hits 4 and 5.
    @Inject(method = {"sendToTrackingPlayers", "sendToTrackingPlayersAndSelf"}, at = @At("RETURN"))
    private void observeAnimation(Entity source, Packet<?> packet, CallbackInfo callback) {
        if (!ScriptChunkChangeEvent.watched) return;
        if (packet instanceof ClientboundSwingAnimationPacket swing)
            signal(source, swing.entityId(), swing.hand() == InteractionHand.MAIN_HAND ? 0 : 3);
        else if (packet instanceof ClientboundAnimatePacket animation) signal(source, animation.getId(), switch (animation.getAction()) {
            case ClientboundAnimatePacket.WAKE_UP -> 2;
            case ClientboundAnimatePacket.CRITICAL_HIT -> 4;
            case ClientboundAnimatePacket.MAGIC_CRITICAL_HIT -> 5;
            default -> -1;
        });
    }
    //?} else {
    /*@Inject(method = {"broadcast", "broadcastAndSend"}, at = @At("RETURN"))
    private void observeAnimation(Entity source, Packet<?> packet, CallbackInfo callback) {
        if (ScriptChunkChangeEvent.watched && packet instanceof ClientboundAnimatePacket animation)
            signal(source, animation.getId(), animation.getAction());
    }
    *///?}

    @Unique
    private static void signal(Entity source, int id, int code) {
        var entity = id == source.getId() ? source : source.level().getEntity(id);
        if (entity != null) NeoForge.EVENT_BUS.post(new ScriptEntitySignalEvent(entity, code, true));
    }
}
