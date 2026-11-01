package toomanyagents.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.common.NeoForge;
import org.spongepowered.asm.mixin.Mixin;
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

    // The light engine reports from its own thread; observe on the server thread, as clients are told.
    @Inject(method = "onLightUpdate", at = @At("HEAD"))
    private void observeLight(LightLayer layer, SectionPos section, CallbackInfo callback) {
        if (!ScriptChunkChangeEvent.watched) return;
        var level = ((ServerChunkCache) (Object) this).level;
        level.getServer().execute(() -> NeoForge.EVENT_BUS.post(new ScriptChunkChangeEvent(level, null, section)));
    }

    @Inject(method = {"broadcast", "broadcastAndSend"}, at = @At("RETURN"))
    private void observeAnimation(Entity source, Packet<?> packet, CallbackInfo callback) {
        if (!(packet instanceof ClientboundAnimatePacket animation)) return;
        var entity = animation.getId() == source.getId() ? source : source.level().getEntity(animation.getId());
        if (entity != null) NeoForge.EVENT_BUS.post(new ScriptEntitySignalEvent(entity, animation.getAction(), true));
    }
}
