package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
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
    private final Supplier<? extends AgentUiAccess> access;

    public BlockLabels(IEventBus modBus, Supplier<? extends AgentUiAccess> access) {
        this.access = access;
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> {
            event.registerBlockEntityRenderer(Stations.STATION_ENTITY.get(), context -> new Label<StationBlockEntity>((block, pose, buffers) ->
                draw(pose, buffers, block.getBlockPos(), block.station().name(), block.projectColor(), TooManyAgentsClientSettings.get().stationNames())));
            event.registerBlockEntityRenderer(Stations.PROJECT_ENTITY.get(), context -> new Label<ProjectBlockEntity>((block, pose, buffers) ->
                draw(pose, buffers, block.getBlockPos(), projectName(block.projectId()), block.color(), TooManyAgentsClientSettings.get().projectNames())));
        });
    }

    private interface Drawer<T> { void draw(T block, PoseStack pose, MultiBufferSource buffers); }

    /** Labels reach past their block, so they stay drawn while any of that reach is in view. */
    private record Label<T extends BlockEntity>(Drawer<T> drawer) implements BlockEntityRenderer<T> {
        @Override public void render(T block, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, int overlay) { drawer.draw(block, pose, buffers); }
        @Override public AABB getRenderBoundingBox(T block) { return new AABB(block.getBlockPos()).inflate(3); }
    }

    /** BB's name for a project, or blank when it has none or BB isn't connected. */
    private String projectName(String projectId) {
        var current = access.get();
        if (projectId.isBlank() || current == null) return "";
        for (var item : AgentModels.array(current.projects(), "projects"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(projectId)) return AgentModels.text(item.getAsJsonObject(), "name");
        return "";
    }

    private static void draw(PoseStack pose, MultiBufferSource buffers, BlockPos pos, String name, String color, boolean always) {
        var mc = Minecraft.getInstance();
        if (name.isBlank() || mc.options.hideGui || mc.level == null) return;
        boolean looking = mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos);
        if (!always && !looking) return;
        var font = mc.font;
        // Facing you, a wide label would cut into the wall behind its block. Drawn nearer and smaller in proportion,
        // it looks the same but clears the wall.
        var at = place(pos);
        var eye = eye();
        double distance = at.distanceTo(eye), pull = Math.min(font.width(name) * 0.0125, distance / 2);
        if (distance > 1e-6) at = at.add(eye.subtract(at).scale(pull / distance));
        float scale = (float) (0.025 * (distance - pull) / Math.max(distance, 1e-6));
        pose.pushPose();
        at = at.subtract(Vec3.atLowerCornerOf(pos));
        pose.translate(at.x, at.y, at.z);
        pose.mulPose(mc.getEntityRenderDispatcher().cameraOrientation());
        // A nametag's size, with y down for the font.
        pose.scale(scale, -scale, scale);
        // The backdrop sits a few millimetres behind the text. Font's own sits so close that, at this scale, it
        // flickers through the text and dims it.
        var matrix = pose.last().pose();
        float left = -font.width(name) / 2F, back = -0.003F / scale;
        int backdrop = (int) (mc.options.getBackgroundOpacity(0.25F) * 255) << 24;
        var out = buffers.getBuffer(RenderType.textBackground());
        out.addVertex(matrix, left - 1, -5, back).setColor(backdrop).setLight(LightTexture.FULL_BRIGHT);
        out.addVertex(matrix, left - 1, 4, back).setColor(backdrop).setLight(LightTexture.FULL_BRIGHT);
        out.addVertex(matrix, -left + 1, 4, back).setColor(backdrop).setLight(LightTexture.FULL_BRIGHT);
        out.addVertex(matrix, -left + 1, -5, back).setColor(backdrop).setLight(LightTexture.FULL_BRIGHT);
        font.drawInBatch(name, left, -4, 0xFF000000 | ProjectColor.rgb(color), false, matrix, buffers,
            Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
        pose.popPose();
    }

    /**
     * Where the eye really is. View bobbing sways it off the camera, and a label pulled toward the camera alone would
     * sway against its block.
     */
    private static Vec3 eye() {
        var mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.getMainCamera();
        if (!mc.options.bobView().get() || !(mc.getCameraEntity() instanceof Player player)) return camera.getPosition();
        // GameRenderer.bobView moves the view by this; the eye moves the opposite way.
        float partialTick = camera.getPartialTickTime(), walked = -(player.walkDist + (player.walkDist - player.walkDistO) * partialTick);
        float bob = Mth.lerp(partialTick, player.oBob, player.bob), phase = walked * (float) Math.PI;
        return camera.getPosition().add(new Vec3(camera.getLeftVector()).scale(Mth.sin(phase) * bob * 0.5))
            .add(new Vec3(camera.getUpVector()).scale(Math.abs(Mth.cos(phase) * bob)));
    }

    /** The label's centre: just above the block's shape, else just below it, else out of its side toward you. */
    private static Vec3 place(BlockPos pos) {
        var mc = Minecraft.getInstance();
        var shape = mc.level.getBlockState(pos).getShape(mc.level, pos);
        var box = (shape.isEmpty() ? new AABB(0, 0, 0, 1, 1, 1) : shape.bounds()).move(pos);
        var centre = box.getCenter();
        var above = new Vec3(centre.x, box.maxY + 0.3, centre.z);
        if (clear(above)) return above;
        var below = new Vec3(centre.x, box.minY - 0.3, centre.z);
        if (clear(below)) return below;
        var toward = mc.gameRenderer.getMainCamera().getPosition().subtract(centre).multiply(1, 0, 1);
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
