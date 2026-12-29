package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
//? if <26.4
//import net.neoforged.neoforge.client.event.EntityRenderersEvent;
//? if >=26.3 {
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;
//?} else {
/*import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.world.entity.player.Player;
*///?}
import org.joml.Quaternionf;
import toomanyagents.ProjectColor;
import toomanyagents.TooManyAgentsClientSettings;
import toomanyagents.stations.ProjectBlockEntity;
import toomanyagents.stations.StationBlockEntity;
import toomanyagents.stations.Stations;

/**
 * Names over stations and project blocks, like nametags in their project's color: above the block, or below it when
 * a block sits on top. They show while you look at the block, or always if you choose. Unlike a player's, they never
 * show through walls.
 */
public final class BlockLabels {
    private static final int LIGHT = 0xF000F0;

    public BlockLabels(IEventBus modBus, Function<String, String> projectName) {
        //? if >=26.4 {
        var renderers = net.neoforged.neoforge.client.registries.DependentDeferredRegister.createBlockEntityRenderers("too_many_agents");
        renderers.registerRenderer(Stations.STATION_ENTITY, context -> new Label<StationBlockEntity>(block ->
            new Text(block.station().name(), block.projectColor(), TooManyAgentsClientSettings.get().stationNames())));
        renderers.registerRenderer(Stations.PROJECT_ENTITY, context -> new Label<ProjectBlockEntity>(block ->
            new Text(projectName.apply(block.projectId()), block.color(), TooManyAgentsClientSettings.get().projectNames())));
        renderers.register(modBus);
        //?} else {
        /*modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> {
            event.registerBlockEntityRenderer(Stations.STATION_ENTITY.get(), context -> new Label<StationBlockEntity>(block ->
                new Text(block.station().name(), block.projectColor(), TooManyAgentsClientSettings.get().stationNames())));
            event.registerBlockEntityRenderer(Stations.PROJECT_ENTITY.get(), context -> new Label<ProjectBlockEntity>(block ->
                new Text(projectName.apply(block.projectId()), block.color(), TooManyAgentsClientSettings.get().projectNames())));
        });
        *///?}
    }

    /** A label's name, its project's color, and whether it shows even while you look elsewhere. */
    private record Text(String name, String color, boolean always) {}

    //? if >=26.3 {
    /** Where the label goes, or null for none, and what it says. */
    private static final class LabelState extends BlockEntityRenderState {
        @Nullable Vec3 at;
        String name = "";
        int rgb, light;
    }
    //?}

    /** Labels reach past their block, so they stay drawn while any of that reach is in view. */
    //? if >=26.3 {
    private record Label<T extends BlockEntity>(Function<T, Text> text) implements BlockEntityRenderer<T, LabelState> {
        @Override public LabelState createRenderState() { return new LabelState(); }

        @Override public void extractRenderState(T block, LabelState state, float partialTick, Vec3 camera,
                                                 ModelFeatureRenderer.@Nullable CrumblingOverlay breaking) {
            BlockEntityRenderer.super.extractRenderState(block, state, partialTick, camera, breaking);
            var shown = text.apply(block);
            state.name = shown.name();
            state.rgb = ProjectColor.nameRgb(shown.color());
            state.at = shows(block.getBlockPos(), shown) ? place(block.getBlockPos(), camera) : null;
            if (state.at != null) state.light = NametagShade.light(BlockPos.containing(state.at));
        }

        @Override public void submit(LabelState state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
            if (state.at == null) return;
            toomanyagents.ui.ContainedDraw.run(pose, "drawing a block label", () -> {
                var mc = Minecraft.getInstance();
                var font = mc.font;
                pose.pushPose();
                float scale = face(pose, state.at, eye(camera), state.blockPos, font.width(state.name), camera.orientation);
                float left = -font.width(state.name) / 2F, back = -0.003F / scale;
                int backdrop = (int) (mc.options.getBackgroundOpacity(0.25F) * 255) << 24;
                pose.pushPose();
                // A text background draws a hundredth of a unit behind; moved forward by that, the backdrop sits a few millimetres behind the text.
                pose.translate(0, 0, back + 0.01F);
                collector.submitTextBackground(pose, left - 1, -5, -left + 1, 4, backdrop, Font.DisplayMode.NORMAL, LIGHT);
                pose.popPose();
                NametagShade.draw(0xFF000000 | state.rgb, state.light, (shade, lit) -> collector.submitText(pose, left, -4,
                    FormattedCharSequence.forward(state.name, Style.EMPTY), false, Font.DisplayMode.NORMAL, lit, shade, 0, 0));
                pose.popPose();
            });
        }

        @Override public AABB getRenderBoundingBox(T block) { return new AABB(block.getBlockPos()).inflate(3); }
    }
    //?} else {
    /*private record Label<T extends BlockEntity>(Function<T, Text> text) implements BlockEntityRenderer<T> {
        @Override public void render(T block, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
            toomanyagents.ui.ContainedDraw.run(pose, "drawing a block label", () -> draw(pose, buffers, block.getBlockPos(), text.apply(block)));
        }
        @Override public AABB getRenderBoundingBox(T block) { return new AABB(block.getBlockPos()).inflate(3); }
    }

    private static void draw(PoseStack pose, MultiBufferSource buffers, BlockPos pos, Text text) {
        var mc = Minecraft.getInstance();
        if (!shows(pos, text)) return;
        var font = mc.font;
        String name = text.name();
        pose.pushPose();
        var at = place(pos, mc.gameRenderer.getMainCamera().getPosition());
        float scale = face(pose, at, eye(), pos, font.width(name),
            mc.getEntityRenderDispatcher().cameraOrientation());
        // The backdrop sits a few millimetres behind the text. Font's own sits so close that, at this scale, it
        // flickers through the text and dims it.
        var matrix = pose.last().pose();
        float left = -font.width(name) / 2F, back = -0.003F / scale;
        int backdrop = (int) (mc.options.getBackgroundOpacity(0.25F) * 255) << 24;
        var out = buffers.getBuffer(RenderType.textBackground());
        out.addVertex(matrix, left - 1, -5, back).setColor(backdrop).setLight(LIGHT);
        out.addVertex(matrix, left - 1, 4, back).setColor(backdrop).setLight(LIGHT);
        out.addVertex(matrix, -left + 1, 4, back).setColor(backdrop).setLight(LIGHT);
        out.addVertex(matrix, -left + 1, -5, back).setColor(backdrop).setLight(LIGHT);
        NametagShade.draw(0xFF000000 | ProjectColor.nameRgb(text.color()), NametagShade.light(BlockPos.containing(at)), (shade, lit) ->
            font.drawInBatch(name, left, -4, shade, false, matrix, buffers, Font.DisplayMode.NORMAL, 0, lit));
        pose.popPose();
    }
    *///?}

    /**
     * Where the eye really is. View bobbing sways it off the camera, and a label pulled toward the camera alone would
     * sway against its block.
     */
    //? if >=26.3 {
    private static Vec3 eye(CameraRenderState camera) {
        var mc = Minecraft.getInstance();
        var viewer = camera.entityRenderState;
        if (!mc.options.bobView().get() || !viewer.isPlayer) return camera.pos;
        var view = mc.gameRenderer.mainCamera();
        return bobbed(camera.pos, viewer.backwardsInterpolatedWalkDistance, viewer.bob, new Vec3(view.leftVector()), new Vec3(view.upVector()));
    }
    //?} else {
    /*private static Vec3 eye() {
        var mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.getMainCamera();
        if (!mc.options.bobView().get() || !(mc.getCameraEntity() instanceof Player player)) return camera.getPosition();
        float partialTick = camera.getPartialTickTime(), walked = -(player.walkDist + (player.walkDist - player.walkDistO) * partialTick);
        return bobbed(camera.getPosition(), walked, Mth.lerp(partialTick, player.oBob, player.bob), new Vec3(camera.getLeftVector()), new Vec3(camera.getUpVector()));
    }
    *///?}

    /** Whether a label shows this frame: it has a name, the HUD is up, and you look at its block or chose to see them all. */
    private static boolean shows(BlockPos pos, Text text) {
        var mc = Minecraft.getInstance();
        if (text.name().isBlank() || mc.gui.hud.isHidden() || mc.level == null) return false;
        boolean looking = mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos);
        return text.always() || looking;
    }

    /**
     * Turns the pose to face you from at, a block's label, with y down for the font. Facing you, a wide label would cut
     * into the wall behind its block, so it is drawn nearer and smaller in proportion: it looks the same but clears the
     * wall. Returns the scale it is drawn at.
     */
    private static float face(PoseStack pose, Vec3 at, Vec3 eye, BlockPos pos, int width, Quaternionf camera) {
        double distance = at.distanceTo(eye), pull = Math.min(width * 0.0125, distance / 2);
        if (distance > 1e-6) at = at.add(eye.subtract(at).scale(pull / distance));
        float scale = (float) (0.025 * (distance - pull) / Math.max(distance, 1e-6));
        at = at.subtract(Vec3.atLowerCornerOf(pos));
        pose.translate(at.x, at.y, at.z);
        Draw.turn(pose.last(), camera);
        // A nametag's size.
        pose.scale(scale, -scale, scale);
        return scale;
    }

    /** The eye seen from a camera at pos, moved as walking bobs the view: GameRenderer.bobView moves the view the other way. */
    private static Vec3 bobbed(Vec3 pos, float walked, float bob, Vec3 left, Vec3 up) {
        float phase = walked * (float) Math.PI;
        return pos.add(left.scale(Mth.sin(phase) * bob * 0.5)).add(up.scale(Math.abs(Mth.cos(phase) * bob)));
    }

    /** The label's centre: just above the block's shape, else just below it, else out of its side toward the camera. */
    private static Vec3 place(BlockPos pos, Vec3 camera) {
        var mc = Minecraft.getInstance();
        var shape = mc.level.getBlockState(pos).getShape(mc.level, pos);
        var box = (shape.isEmpty() ? new AABB(0, 0, 0, 1, 1, 1) : shape.bounds()).move(pos);
        var centre = box.getCenter();
        var above = new Vec3(centre.x, box.maxY + 0.3, centre.z);
        if (clear(above)) return above;
        var below = new Vec3(centre.x, box.minY - 0.3, centre.z);
        if (clear(below)) return below;
        var toward = camera.subtract(centre).multiply(1, 0, 1);
        return toward.lengthSqr() < 1e-6 ? centre : centre.add(toward.normalize().scale(0.8));
    }

    /** No block's collision reaches within a label's half height of this point. */
    private static boolean clear(Vec3 point) {
        var level = Minecraft.getInstance().level;
        var cell = BlockPos.containing(point);
        for (var at : new BlockPos[] {cell, cell.above(), cell.below()})
            for (var part : level.getBlockState(at).getCollisionShape(level, at).toAabbs())
                if (part.move(at).inflate(0, 0.125, 0).contains(point)) return false;
        return true;
    }
}
