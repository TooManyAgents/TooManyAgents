package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.Material;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.inventory.InventoryMenu;
import org.joml.Quaternionf;
import toomanyagents.stations.SummoningBow;
import toomanyagents.stations.SummoningOrb;

/** The soul bow's charged arrow in flight, shaped like vanilla's arrow and burning with soul fire. */
final class SummoningOrbRenderer extends EntityRenderer<SummoningOrb> {
    private static final ResourceLocation ARROW = ResourceLocation.fromNamespaceAndPath("too_many_agents", "textures/entity/summoning_arrow.png");
    private static final int LIGHT = 0xF000F0;
    private static final Material SOUL_FIRE_0 = new Material(InventoryMenu.BLOCK_ATLAS, ResourceLocation.withDefaultNamespace("block/soul_fire_0"));
    private static final Material SOUL_FIRE_1 = new Material(InventoryMenu.BLOCK_ATLAS, ResourceLocation.withDefaultNamespace("block/soul_fire_1"));
    /** Each flame's place along the arrow from its middle, forward positive, and its size, in blocks. */
    private static final float[][] FLAMES = {{-0.55F, 0.22F}, {-0.32F, 0.32F}, {-0.08F, 0.26F}};

    SummoningOrbRenderer(EntityRendererProvider.Context context) { super(context); }

    @Override public void render(SummoningOrb orb, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a summoning arrow", () -> draw(orb, yaw, partialTick, pose, buffers, light));
    }

    private void draw(SummoningOrb orb, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        // Skip the first frame, while it still sits in the caster's face.
        if (orb.tickCount < 2) return;
        arrow(orb, partialTick, pose, buffers.getBuffer(RenderType.entityCutout(ARROW)));
        flames(orb, partialTick, pose, buffers.getBuffer(Sheets.cutoutBlockSheet()));
        super.render(orb, yaw, partialTick, pose, buffers, light);
    }

    /** Soul fire burning up off the shaft, tallest in the middle, each flame turned to face you like a burning entity's. */
    private void flames(SummoningOrb orb, float partialTick, PoseStack pose, VertexConsumer buffer) {
        float yRot = Mth.lerp(partialTick, orb.yRotO, orb.getYRot()) * Mth.DEG_TO_RAD, xRot = Mth.lerp(partialTick, orb.xRotO, orb.getXRot()) * Mth.DEG_TO_RAD;
        float dx = Mth.sin(yRot) * Mth.cos(xRot), dy = Mth.sin(xRot), dz = Mth.cos(yRot) * Mth.cos(xRot);
        var facing = Mth.rotationAroundAxis(Mth.Y_AXIS, entityRenderDispatcher.cameraOrientation(), new Quaternionf());
        for (int i = 0; i < FLAMES.length; i++) {
            float along = FLAMES[i][0], size = FLAMES[i][1];
            var sprite = (i % 2 == 0 ? SOUL_FIRE_0 : SOUL_FIRE_1).sprite();
            float u0 = i % 2 == 0 ? sprite.getU0() : sprite.getU1(), u1 = i % 2 == 0 ? sprite.getU1() : sprite.getU0();
            pose.pushPose();
            pose.translate(dx * along, dy * along, dz * along);
            pose.mulPose(facing);
            var last = pose.last();
            float w = size / 2, bottom = -0.04F;
            float[][] corners = {{-w, bottom, u0, sprite.getV1()}, {w, bottom, u1, sprite.getV1()}, {w, bottom + size, u1, sprite.getV0()}, {-w, bottom + size, u0, sprite.getV0()}};
            for (var c : corners)
                buffer.addVertex(last, c[0], c[1], 0).setColor(-1).setUv(c[2], c[3]).setOverlay(OverlayTexture.NO_OVERLAY).setLight(LIGHT).setNormal(last, 0, 1, 0);
            pose.popPose();
        }
    }

    /** Vanilla's arrow geometry, drawn once per tone: each tone is a white mask 5 rows below the last, tinted from the dye. */
    private static void arrow(SummoningOrb orb, float partialTick, PoseStack pose, VertexConsumer buffer) {
        pose.pushPose();
        pose.mulPose(Axis.YP.rotationDegrees(Mth.lerp(partialTick, orb.yRotO, orb.getYRot()) - 90));
        pose.mulPose(Axis.ZP.rotationDegrees(Mth.lerp(partialTick, orb.xRotO, orb.getXRot())));
        pose.mulPose(Axis.XP.rotationDegrees(45));
        pose.scale(0.05625F, 0.05625F, 0.05625F);
        pose.translate(-4, 0, 0);
        var last = pose.last();
        float u0 = 16 / 32F, u1 = 21 / 32F;
        int[] tones = SummoningBow.litArrow(orb.rgb());
        for (int t = 0; t < tones.length; t++) {
            int argb = 0xFF000000 | tones[t];
            float v = 5 * t / 32F, side = v + 5 / 32F;
            vertex(last, buffer, -7, -2, -2, u0, v, -1, argb);
            vertex(last, buffer, -7, -2, 2, u1, v, -1, argb);
            vertex(last, buffer, -7, 2, 2, u1, side, -1, argb);
            vertex(last, buffer, -7, 2, -2, u0, side, -1, argb);
            vertex(last, buffer, -7, 2, -2, u0, v, 1, argb);
            vertex(last, buffer, -7, 2, 2, u1, v, 1, argb);
            vertex(last, buffer, -7, -2, 2, u1, side, 1, argb);
            vertex(last, buffer, -7, -2, -2, u0, side, 1, argb);
            // Four turns of a quarter each, back where it started for the next tone.
            for (int j = 0; j < 4; j++) {
                pose.mulPose(Axis.XP.rotationDegrees(90));
                vertex(last, buffer, -8, -2, 0, 0, v, 0, argb);
                vertex(last, buffer, 8, -2, 0, 0.5F, v, 0, argb);
                vertex(last, buffer, 8, 2, 0, 0.5F, side, 0, argb);
                vertex(last, buffer, -8, 2, 0, 0, side, 0, argb);
            }
        }
        pose.popPose();
    }

    private static void vertex(PoseStack.Pose pose, VertexConsumer buffer, float x, float y, float z, float u, float v, int normalX, int argb) {
        buffer.addVertex(pose, x, y, z).setColor(argb).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(LIGHT)
            .setNormal(pose, normalX, normalX == 0 ? 1 : 0, 0);
    }

    @Override public ResourceLocation getTextureLocation(SummoningOrb orb) { return ARROW; }
}
