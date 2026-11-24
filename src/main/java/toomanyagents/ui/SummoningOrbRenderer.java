package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import toomanyagents.stations.SummoningOrb;

/** A glowing orb in the project's color with a white spark turning at its heart. */
final class SummoningOrbRenderer extends EntityRenderer<SummoningOrb> {
    private static final ResourceLocation HALO = ResourceLocation.fromNamespaceAndPath("too_many_agents", "textures/entity/summoning_orb/halo.png");
    private static final ResourceLocation SPARK = ResourceLocation.fromNamespaceAndPath("too_many_agents", "textures/entity/summoning_orb/spark.png");

    SummoningOrbRenderer(EntityRendererProvider.Context context) { super(context); }

    @Override protected int getBlockLightLevel(SummoningOrb orb, BlockPos pos) { return 15; }

    @Override public void render(SummoningOrb orb, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a summoning orb", () -> draw(orb, yaw, partialTick, pose, buffers, light));
    }

    private void draw(SummoningOrb orb, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        // Skip the frames where it still sits in the caster's face.
        if (orb.tickCount < 2) return;
        float age = orb.tickCount + partialTick;
        pose.pushPose();
        pose.translate(0, orb.getBbHeight() / 2, 0);
        pose.mulPose(entityRenderDispatcher.cameraOrientation());
        float pulse = 1 + 0.08F * Mth.sin(age * 0.9F);
        // The color blends over the sky; the spark adds light, so it glows by day and in the dark.
        quad(pose, buffers.getBuffer(RenderType.entityTranslucent(HALO)), 0.9F * pulse, 0xFF000000 | orb.rgb(), age * 4);
        quad(pose, buffers.getBuffer(RenderType.eyes(SPARK)), 0.5F, 0xFFFFFFFF, -age * 9);
        pose.popPose();
        super.render(orb, yaw, partialTick, pose, buffers, light);
    }

    private static void quad(PoseStack pose, VertexConsumer buffer, float size, int argb, float spin) {
        pose.pushPose();
        pose.mulPose(Axis.ZP.rotationDegrees(spin));
        pose.scale(size, size, size);
        var last = pose.last();
        float[][] corners = {{-0.5F, -0.5F, 0, 1}, {0.5F, -0.5F, 1, 1}, {0.5F, 0.5F, 1, 0}, {-0.5F, 0.5F, 0, 0}};
        for (var c : corners)
            buffer.addVertex(last, c[0], c[1], 0).setColor(argb).setUv(c[2], c[3]).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(0xF000F0).setNormal(last, 0, 1, 0);
        pose.popPose();
    }

    @Override public ResourceLocation getTextureLocation(SummoningOrb orb) { return HALO; }
}
