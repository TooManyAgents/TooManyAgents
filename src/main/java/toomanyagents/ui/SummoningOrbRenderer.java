package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.Sheets;
//? if >=26.3 {
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.sprite.SpriteId;
//?} else {
/*import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.Material;
import net.minecraft.world.inventory.InventoryMenu;
*///?}
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import org.joml.Quaternionf;
import toomanyagents.stations.SummoningBow;
import toomanyagents.stations.SummoningOrb;

/** A summoning bow's charged arrow in flight, shaped like vanilla's arrow and burning with the bow's fire. */
//? if >=26.3 {
final class SummoningOrbRenderer extends EntityRenderer<SummoningOrb, SummoningOrbRenderer.State> {
//?} else
//final class SummoningOrbRenderer extends EntityRenderer<SummoningOrb> {
    private static final Identifier ARROW = Identifier.fromNamespaceAndPath("too_many_agents", "textures/entity/summoning_arrow.png");
    private static final int LIGHT = 0xF000F0;
    //? if >=26.3 {
    private static final SpriteId[] SOUL_FIRE = {fire("soul_fire_0"), fire("soul_fire_1")}, FIRE = {fire("fire_0"), fire("fire_1")};
    //?} else {
    /*private static final Material[] SOUL_FIRE = {fire("soul_fire_0"), fire("soul_fire_1")}, FIRE = {fire("fire_0"), fire("fire_1")};
    *///?}
    /** Each flame's place along the arrow from its middle, forward positive, and its size, in blocks. */
    private static final float[][] FLAMES = {{-0.55F, 0.22F}, {-0.32F, 0.32F}, {-0.08F, 0.26F}};

    SummoningOrbRenderer(EntityRendererProvider.Context context) { super(context); }

    //? if >=26.3 {
    private static SpriteId fire(String name) { return Sheets.BLOCKS_MAPPER.defaultNamespaceApply(name); }

    private static TextureAtlasSprite sprite(SpriteId fire) { return Minecraft.getInstance().getAtlasManager().get(fire); }

    /** Which way the arrow points this frame, and its dye and fire. */
    static final class State extends EntityRenderState {
        boolean early, soul;
        float yRot, xRot;
        int rgb;
    }

    @Override public State createRenderState() { return new State(); }

    @Override public void extractRenderState(SummoningOrb orb, State state, float partialTick) {
        super.extractRenderState(orb, state, partialTick);
        state.early = orb.tickCount < 2;
        state.yRot = Mth.lerp(partialTick, orb.yRotO, orb.getYRot());
        state.xRot = Mth.lerp(partialTick, orb.xRotO, orb.getXRot());
        state.soul = orb.soul();
        state.rgb = orb.rgb();
    }

    @Override public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a summoning arrow", () -> {
            // Skip the first frame, while it still sits in the caster's face.
            if (state.early) return;
            int[] tones = SummoningBow.litArrow(state.rgb);
            pose.pushPose();
            aim(pose, state.yRot, state.xRot);
            collector.submitCustomGeometry(pose, RenderTypes.entityCutoutCull(ARROW), (at, buffer) -> arrow(at, buffer, tones));
            pose.popPose();
            var facing = Mth.rotationAroundAxis(Mth.Y_AXIS, camera.orientation, new Quaternionf());
            for (int i = 0; i < FLAMES.length; i++) {
                int flame = i;
                var sprite = sprite((state.soul ? SOUL_FIRE : FIRE)[i % 2]);
                pose.pushPose();
                rise(pose, i, state.yRot, state.xRot, facing);
                collector.submitCustomGeometry(pose, RenderTypes.entityCutoutCull(TextureAtlas.LOCATION_BLOCKS), (at, buffer) -> flame(at, buffer, flame, sprite));
                pose.popPose();
            }
            super.submit(state, pose, collector, camera);
        });
    }
    //?} else {
    /*private static Material fire(String name) { return new Material(InventoryMenu.BLOCK_ATLAS, Identifier.withDefaultNamespace("block/" + name)); }

    private static TextureAtlasSprite sprite(Material fire) { return fire.sprite(); }

    @Override public void render(SummoningOrb orb, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a summoning arrow", () -> draw(orb, yaw, partialTick, pose, buffers, light));
    }

    private void draw(SummoningOrb orb, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        // Skip the first frame, while it still sits in the caster's face.
        if (orb.tickCount < 2) return;
        float yRot = Mth.lerp(partialTick, orb.yRotO, orb.getYRot()), xRot = Mth.lerp(partialTick, orb.xRotO, orb.getXRot());
        pose.pushPose();
        aim(pose, yRot, xRot);
        arrow(pose.last(), buffers.getBuffer(RenderType.entityCutout(ARROW)), SummoningBow.litArrow(orb.rgb()));
        pose.popPose();
        var facing = Mth.rotationAroundAxis(Mth.Y_AXIS, entityRenderDispatcher.cameraOrientation(), new Quaternionf());
        var buffer = buffers.getBuffer(Sheets.cutoutBlockSheet());
        for (int i = 0; i < FLAMES.length; i++) {
            pose.pushPose();
            rise(pose, i, yRot, xRot, facing);
            flame(pose.last(), buffer, i, sprite((orb.soul() ? SOUL_FIRE : FIRE)[i % 2]));
            pose.popPose();
        }
        super.render(orb, yaw, partialTick, pose, buffers, light);
    }

    @Override public Identifier getTextureLocation(SummoningOrb orb) { return ARROW; }
    *///?}

    /** Turns the pose along the arrow's flight, at vanilla's arrow size. yRot and xRot are in degrees. */
    private static void aim(PoseStack pose, float yRot, float xRot) {
        turn(pose.last(), Axis.YP.rotationDegrees(yRot - 90));
        turn(pose.last(), Axis.ZP.rotationDegrees(xRot));
        turn(pose.last(), Axis.XP.rotationDegrees(45));
        pose.scale(0.05625F, 0.05625F, 0.05625F);
        pose.translate(-4, 0, 0);
    }

    /** Moves the pose to a flame's place along the shaft, turned to face you like a burning entity's fire. */
    private static void rise(PoseStack pose, int flame, float yRot, float xRot, Quaternionf facing) {
        float y = yRot * Mth.DEG_TO_RAD, x = xRot * Mth.DEG_TO_RAD, along = FLAMES[flame][0];
        float dx = Mth.sin(y) * Mth.cos(x), dy = Mth.sin(x), dz = Mth.cos(y) * Mth.cos(x);
        pose.translate(dx * along, dy * along, dz * along);
        turn(pose.last(), facing);
    }

    /** Fire burning up off the shaft, tallest in the middle; every other flame is mirrored. */
    private static void flame(PoseStack.Pose last, VertexConsumer buffer, int flame, TextureAtlasSprite sprite) {
        float size = FLAMES[flame][1];
        float u0 = flame % 2 == 0 ? sprite.getU0() : sprite.getU1(), u1 = flame % 2 == 0 ? sprite.getU1() : sprite.getU0();
        float w = size / 2, bottom = -0.04F;
        float[][] corners = {{-w, bottom, u0, sprite.getV1()}, {w, bottom, u1, sprite.getV1()}, {w, bottom + size, u1, sprite.getV0()}, {-w, bottom + size, u0, sprite.getV0()}};
        for (var c : corners)
            buffer.addVertex(last, c[0], c[1], 0).setColor(-1).setUv(c[2], c[3]).setOverlay(OverlayTexture.NO_OVERLAY).setLight(LIGHT).setNormal(last, 0, 1, 0);
    }

    /** Vanilla's arrow geometry, drawn once per tone: each tone is a white mask 5 rows below the last, tinted from the dye. */
    private static void arrow(PoseStack.Pose last, VertexConsumer buffer, int[] tones) {
        float u0 = 16 / 32F, u1 = 21 / 32F;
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
                turn(last, Axis.XP.rotationDegrees(90));
                vertex(last, buffer, -8, -2, 0, 0, v, 0, argb);
                vertex(last, buffer, 8, -2, 0, 0.5F, v, 0, argb);
                vertex(last, buffer, 8, 2, 0, 0.5F, side, 0, argb);
                vertex(last, buffer, -8, 2, 0, 0, side, 0, argb);
            }
        }
    }

    private static void turn(PoseStack.Pose pose, Quaternionf by) {
        pose.pose().rotate(by);
        pose.normal().rotate(by);
    }

    private static void vertex(PoseStack.Pose pose, VertexConsumer buffer, float x, float y, float z, float u, float v, int normalX, int argb) {
        buffer.addVertex(pose, x, y, z).setColor(argb).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(LIGHT)
            .setNormal(pose, normalX, normalX == 0 ? 1 : 0, 0);
    }
}
