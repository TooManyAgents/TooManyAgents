package toomanyagents.screens;

import com.mojang.blaze3d.platform.InputConstants;
import toomanyagents.ui.SurveyMode;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import toomanyagents.Compat;
//? if >=26.3 {
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
//?} else {
/*import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
*///?}

/**
 * Placing a screen takes two right-clicks. The first uses the item on a block face like a painting, so a usable block
 * takes the click unless you sneak, and sets one corner; a preview then follows your aim along
 * that plane, up to 16x16, red where it can't go, with the blocked cells marked. The second places it,
 * or gives up when something is in the way. Switching items or Esc cancels.
 * Render thread only, apart from the placement itself, which runs on the server: the integrated one, or the host's.
 */
final class ScreenPlacement {
    private static final int VALID = 0xE8E8E8, INVALID = 0xE0705A;
    /** A placement that hasn't started on the server by then is dropped. */
    private static final long EXPIRY_NANOS = 2_000_000_000L;
    //? if <26.3 {
    /*private static final RenderType LINES = RenderType.create("too_many_agents_screen_preview_lines", DefaultVertexFormat.POSITION_COLOR_NORMAL,
        VertexFormat.Mode.LINES, 256, false, false, RenderType.CompositeState.builder().setShaderState(RenderStateShard.RENDERTYPE_LINES_SHADER)
            .setLineState(new RenderStateShard.LineStateShard(OptionalDouble.empty()))
            .setLayeringState(RenderStateShard.VIEW_OFFSET_Z_LAYERING).setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
            .setWriteMaskState(RenderStateShard.COLOR_WRITE).setCullState(RenderStateShard.NO_CULL).createCompositeState(false));
    *///?}

    /** The first corner: the cell in front of the clicked surface, which faces out of it. */
    private record Corner(ClientLevel level, BlockPos cell, Direction facing, Direction up, int slot) {}
    private static Corner corner;
    /** The far corner, in cells right and up from the first. */
    private static int farRight, farUp;
    private static final List<BlockPos> invalid = new ArrayList<>();
    /** Holding the use key repeats it; only a fresh press places. */
    private static boolean released;

    private ScreenPlacement() {}

    /** A first corner is set, so the next use places, wherever it points. */
    static boolean placing() { return corner != null; }

    static void register() {
        toomanyagents.Contained.listen(InputEvent.InteractionKeyMappingTriggered.class, ScreenPlacement::use);
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, event -> tick());
        //? if >=26.3 {
        toomanyagents.Contained.listen(SubmitCustomGeometryEvent.class, event ->
            render(new SurveyMode.Overlay(event.getPoseStack(), event.getSubmitNodeCollector()), event.getLevelRenderState().cameraRenderState.pos));
        //?} else
        //toomanyagents.Contained.listen(RenderLevelStageEvent.class, ScreenPlacement::render);
    }

    private static void use(InputEvent.InteractionKeyMappingTriggered event) {
        var mc = Minecraft.getInstance();
        if (!event.isUseItem() || event.getHand() != InteractionHand.MAIN_HAND || mc.player == null || mc.level == null) return;
        if (corner == null || !(mc.player.getMainHandItem().is(Screens.ITEM.get()))) return;
        event.setCanceled(true);
        event.setSwingHand(false);
        if (!released) return;
        // A blocked placement can't go ahead, so clicking again gives it up, as Esc does.
        if (!invalid.isEmpty()) {
            cancel();
            return;
        }
        event.setSwingHand(true);
        confirm();
    }

    /** The item was used on a block face, as a painting would be: that sets the first corner. */
    static void start(BlockPos clicked, Direction facing) {
        var mc = Minecraft.getInstance();
        var up = Direction.UP;
        if (facing.getAxis() == Direction.Axis.Y)
            up = facing == Direction.UP ? mc.player.getDirection() : mc.player.getDirection().getOpposite();
        corner = new Corner(mc.level, clicked.relative(facing), facing, up, Compat.selectedSlot(mc.player.getInventory()));
        farRight = farUp = 0;
        released = false;
        check();
    }

    private static void tick() {
        if (corner == null) return;
        var mc = Minecraft.getInstance();
        // The server cools the item down when it refuses a first corner.
        if (mc.player == null || mc.level != corner.level || mc.gui.screen() != null || Compat.selectedSlot(mc.player.getInventory()) != corner.slot
            || !(mc.player.getMainHandItem().is(Screens.ITEM.get())) || mc.player.getCooldowns().isOnCooldown(Screens.ITEM.get()/*? if >=26.3 {*/.getDefaultInstance()/*?}*/)) {
            cancel();
            return;
        }
        if (!mc.options.keyUse.isDown()) released = true;
        check();
    }

    /** Esc cancels placing. Called from the keyboard handler before Minecraft sees a key. */
    static boolean keyPress(int key, int action) {
        if (corner == null || key != InputConstants.KEY_ESCAPE || Minecraft.getInstance().gui.screen() != null) return false;
        if (action == InputConstants.PRESS) cancel();
        return true;
    }

    static void cancel() {
        corner = null;
        invalid.clear();
    }

    private static Vec3 rightVector() { return Vec3.atLowerCornerOf(ScreenEntity.right(corner.facing, corner.up).getUnitVec3i()); }

    /** Follows the aim along the surface's plane, and checks each cell with the same rule a placed screen uses. */
    private static void check() {
        var mc = Minecraft.getInstance();
        float partial = mc./*? if >=26.3 {*/getDeltaTracker/*?} else {*//*getTimer*//*?}*/().getGameTimeDeltaPartialTick(true);
        Vec3 eye = mc.player.getEyePosition(partial), look = mc.player.getViewVector(partial);
        Vec3 normal = Vec3.atLowerCornerOf(corner.facing.getUnitVec3i()), origin = Vec3.atCenterOf(corner.cell);
        double toward = look.dot(normal);
        if (toward < -1e-4) {
            double distance = origin.relative(corner.facing, -0.5).subtract(eye).dot(normal) / toward;
            if (distance > 0) {
                Vec3 offset = eye.add(look.scale(distance)).subtract(origin);
                int limit = ScreenEntity.MAX_SIZE - 1;
                farRight = Math.clamp(Math.round(offset.dot(rightVector())), -limit, limit);
                farUp = Math.clamp(Math.round(offset.dot(Vec3.atLowerCornerOf(corner.up.getUnitVec3i()))), -limit, limit);
            }
        }
        invalid.clear();
        for (var cell : cells())
            if (!new ScreenEntity(mc.level, cell, corner.facing, corner.up, 1, 1, Screen.BLANK).survives()) invalid.add(cell);
    }

    private static BlockPos bottomLeft() {
        return corner.cell.relative(ScreenEntity.right(corner.facing, corner.up), Math.min(0, farRight)).relative(corner.up, Math.min(0, farUp));
    }
    private static int width() { return Math.abs(farRight) + 1; }
    private static int height() { return Math.abs(farUp) + 1; }

    private static List<BlockPos> cells() {
        var cells = new ArrayList<BlockPos>();
        var right = ScreenEntity.right(corner.facing, corner.up);
        for (int r = 0; r < width(); r++)
            for (int y = 0; y < height(); y++) cells.add(bottomLeft().relative(right, r).relative(corner.up, y));
        return cells;
    }

    /** Places the screen on the server, which checks everything again: the integrated one, or the host's for a guest. */
    private static void confirm() {
        var mc = Minecraft.getInstance();
        UUID player = mc.player.getUUID();
        ResourceKey<Level> dimension = corner.level.dimension();
        BlockPos pos = bottomLeft();
        Direction facing = corner.facing, up = corner.up;
        int width = width(), height = height(), slot = corner.slot;
        cancel();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            var data = new JsonObject();
            data.addProperty("dimension", dimension.identifier().toString());
            var xyz = new JsonArray();
            xyz.add(pos.getX());
            xyz.add(pos.getY());
            xyz.add(pos.getZ());
            data.add("pos", xyz);
            data.addProperty("facing", facing.getName());
            data.addProperty("up", up.getName());
            data.addProperty("width", width);
            data.addProperty("height", height);
            data.addProperty("slot", slot);
            toomanyagents.GuestLink.publish("screen.place", data);
            return;
        }
        long deadline = System.nanoTime() + EXPIRY_NANOS;
        server.execute(() -> {
            if (System.nanoTime() > deadline || !server.isRunning()) return;
            ScreenServer.place(server, player, dimension, pos, facing, up, width, height, slot);
        });
    }

    //? if <26.3 {
    /*private static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var pose = new PoseStack();
        pose.mulPose(event.getModelViewMatrix());
        render(new SurveyMode.Overlay(pose, Minecraft.getInstance().renderBuffers().bufferSource()), event.getCamera().getPosition());
    }
    *///?}

    private static void render(SurveyMode.Overlay overlay, Vec3 camera) {
        if (corner == null) return;
        var pose = overlay.pose();
        pose.pushPose();
        pose.translate(-camera.x, -camera.y, -camera.z);
        var slab = ScreenEntity.bounds(bottomLeft(), corner.facing, corner.up, width(), height()).inflate(0.004);
        int color = invalid.isEmpty() ? VALID : INVALID;
        var blocked = List.copyOf(invalid);
        Vec3 right = rightVector(), up = Vec3.atLowerCornerOf(corner.up.getUnitVec3i()), out = Vec3.atLowerCornerOf(corner.facing.getUnitVec3i());
        overlay.draw(SurveyMode.FACES, (p, faces) -> {
            SurveyMode.faces(p, faces, slab, color);
            // Blocked cells show stronger on the surface, edge to edge.
            for (var cell : blocked) quad(faces, p.pose(), Vec3.atCenterOf(cell).add(out.scale(-0.5 + 0.01)), right, up, INVALID, 0.35F);
        });
        //? if >=26.3 {
        var lines = SurveyMode.LINES;
        //?} else
        //var lines = LINES;
        overlay.draw(lines, (p, vertices) -> SurveyMode.lineBox(p, vertices, slab, (color >> 16 & 255) / 255F, (color >> 8 & 255) / 255F, (color & 255) / 255F, 0.9F));
        pose.popPose();
    }

    private static void quad(VertexConsumer out, Matrix4f m, Vec3 center, Vec3 right, Vec3 up, int rgb, float alpha) {
        int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255, a = (int) (alpha * 255);
        Vec3 across = right.scale(0.5), rise = up.scale(0.5);
        Vec3[] corners = {center.subtract(across).subtract(rise), center.add(across).subtract(rise), center.add(across).add(rise), center.subtract(across).add(rise)};
        for (var c : corners) out.addVertex(m, (float) c.x, (float) c.y, (float) c.z).setColor(r, g, b, a);
    }

    /** Status for development checks. */
    static JsonObject state() {
        var result = new JsonObject();
        result.addProperty("active", corner != null);
        if (corner == null) return result;
        result.addProperty("corner", corner.cell.toShortString());
        result.addProperty("facing", corner.facing.getName());
        result.addProperty("up", corner.up.getName());
        result.addProperty("pos", bottomLeft().toShortString());
        result.addProperty("size", width() + "x" + height());
        result.addProperty("released", released);
        var cells = new JsonArray();
        invalid.forEach(cell -> cells.add(cell.toShortString()));
        result.add("invalid", cells);
        return result;
    }
}
