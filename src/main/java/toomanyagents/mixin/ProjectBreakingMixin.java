package toomanyagents.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.SortedSet;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.stations.ProjectBlock;
import toomanyagents.stations.Stations;

/** Draw project cracks after translucency: along empty wells, over the surface of filled ones. */
@Mixin(LevelRenderer.class)
abstract class ProjectBreakingMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private ClientLevel level;
    @Shadow @Final private RenderBuffers renderBuffers;
    @Shadow @Final private Long2ObjectMap<SortedSet<BlockDestructionProgress>> destructionProgress;

    @Redirect(method = "renderLevel", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/client/renderer/block/BlockRenderDispatcher;renderBreakingTexture(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/neoforged/neoforge/client/model/data/ModelData;)V"))
    private void deferProjectCracks(BlockRenderDispatcher renderer, BlockState state, BlockPos pos, BlockAndTintGetter world,
            PoseStack pose, VertexConsumer vertices, ModelData data) {
        if (!state.is(Stations.PROJECT.get())) renderer.renderBreakingTexture(state, pos, world, pose, vertices, data);
    }

    @Inject(method = "renderLevel", at = @At("TAIL"))
    private void projectCracks(DeltaTracker delta, boolean outline, Camera camera, GameRenderer gameRenderer,
            LightTexture light, Matrix4f view, Matrix4f projection, CallbackInfo info) {
        if (destructionProgress.isEmpty()) return;
        var eye = camera.getPosition();
        var pose = new PoseStack();
        pose.mulPose(view);
        var buffers = renderBuffers.crumblingBufferSource();
        boolean rendered = false;
        for (var entry : destructionProgress.long2ObjectEntrySet()) {
            if (entry.getValue().isEmpty()) continue;
            var pos = BlockPos.of(entry.getLongKey());
            if (pos.distToCenterSqr(eye) > 1024) continue;
            var state = level.getBlockState(pos);
            if (!state.is(Stations.PROJECT.get())) continue;
            int stage = entry.getValue().last().getProgress();
            pose.pushPose();
            pose.translate(pos.getX() - eye.x, pos.getY() - eye.y, pos.getZ() - eye.z);
            var vertices = new SheetedDecalTextureGenerator(buffers.getBuffer(ModelBakery.DESTROY_TYPES.get(stage)), pose.last(), 1.0F);
            // Filled wells crack once over the fog; empty wells keep their carved surface.
            var surface = state.getValue(ProjectBlock.LINKED) ? Blocks.STONE.defaultBlockState() : state;
            minecraft.getBlockRenderer().renderBreakingTexture(surface, pos, level, pose, vertices, ModelData.EMPTY);
            pose.popPose();
            rendered = true;
        }
        if (rendered) buffers.endBatch();
    }
}
