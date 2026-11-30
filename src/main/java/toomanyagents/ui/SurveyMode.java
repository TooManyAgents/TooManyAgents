package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.ProjectColor;
import toomanyagents.wards.Wards;

/** Shows every station's and ward's area as an outline, with its name. View only; nothing is ever edited here. */
public final class SurveyMode {
    // Prismarine for a ward that's on, grey for one that's off.
    private static final int WARD_ON = 0x7FD8C4, WARD_OFF = 0x8A8A8A;
    private static final float FILL = 0.16F;
    private static SurveyMode instance;
    // Lines and faces draw straight to the main target so they also show under Fabulous graphics.
    private static final RenderType LINES = lines("too_many_agents_survey_lines", RenderStateShard.LEQUAL_DEPTH_TEST);
    private static final RenderType GHOST_LINES = lines("too_many_agents_survey_ghost_lines", RenderStateShard.NO_DEPTH_TEST);
    /** Translucent faces, as area boxes fill. */
    public static final RenderType FACES = RenderType.create("too_many_agents_survey_faces", DefaultVertexFormat.POSITION_COLOR,
        VertexFormat.Mode.QUADS, 1536, false, true, RenderType.CompositeState.builder()
            .setShaderState(RenderStateShard.POSITION_COLOR_SHADER).setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
            .setLayeringState(RenderStateShard.VIEW_OFFSET_Z_LAYERING).setWriteMaskState(RenderStateShard.COLOR_WRITE)
            .setCullState(RenderStateShard.NO_CULL).createCompositeState(false));

    record Box(JsonObject row, int color, String dimension, BlockPos min, BlockPos max) {
        AABB area() { return new AABB(min.getX(), min.getY(), min.getZ(), max.getX() + 1, max.getY() + 1, max.getZ() + 1); }
    }

    private final Supplier<AgentUiAccess> access;
    private boolean on;
    private JsonObject data = new JsonObject();
    private List<Box> boxes = List.of();
    private List<Wards.Ward> wards = List.of();
    private Map<String, JsonObject> agents = Map.of();
    private int refreshTicks;

    public SurveyMode(Supplier<AgentUiAccess> access) {
        this.access = access;
        instance = this;
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, this::tick);
        toomanyagents.Contained.listen(RenderLevelStageEvent.class, this::renderLevel);
        toomanyagents.Contained.listen(RenderGuiEvent.Post.class, this::renderHud);
    }

    private static RenderType lines(String name, RenderStateShard.DepthTestStateShard depth) {
        return RenderType.create(name, DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES, 1536, false, false,
            RenderType.CompositeState.builder().setShaderState(RenderStateShard.RENDERTYPE_LINES_SHADER)
                .setLineState(new RenderStateShard.LineStateShard(OptionalDouble.empty()))
                .setLayeringState(RenderStateShard.VIEW_OFFSET_Z_LAYERING).setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                .setWriteMaskState(RenderStateShard.COLOR_WRITE).setCullState(RenderStateShard.NO_CULL).setDepthTestState(depth)
                .createCompositeState(false));
    }

    /** Shows areas from station, project or ward settings. */
    public static void start() {
        if (instance == null) return;
        instance.setOn(true);
        Minecraft.getInstance().gui.setScreen(null);
    }

    public boolean on() { return on; }

    public static boolean keyPress(int key, int action) {
        if (instance == null || !instance.on || Minecraft.getInstance().gui.screen() != null
                || key != InputConstants.KEY_ESCAPE) return false;
        if (action == InputConstants.PRESS) instance.setOn(false);
        return true;
    }

    public void setOn(boolean value) {
        on = value;
        if (on) refresh();
    }

    private void refresh() {
        var service = access.get();
        if (service == null) return;
        data = service.projects();
        var rows = new ArrayList<Box>();
        var world = data.has("world") ? data.getAsJsonObject("world") : new JsonObject();
        for (var item : AgentModels.array(world, "stations")) {
            var row = item.getAsJsonObject();
            rows.add(new Box(row, color(AgentModels.text(row, "color")), AgentModels.text(row, "dimension"), pos(row.getAsJsonArray("min")), pos(row.getAsJsonArray("max"))));
        }
        boxes = rows;
        wards = AgentModels.array(world, "wards").asList().stream().map(item -> Wards.Ward.of(item.getAsJsonObject())).toList();
        var named = new HashMap<String, JsonObject>();
        for (var item : service.worldAgents()) named.put(AgentModels.text(item.getAsJsonObject(), "id"), item.getAsJsonObject());
        agents = named;
        refreshTicks = 0;
    }

    private static BlockPos pos(JsonArray xyz) { return new BlockPos(xyz.get(0).getAsInt(), xyz.get(1).getAsInt(), xyz.get(2).getAsInt()); }

    // Each station row carries its color, even where its project is someone else's; grey without one.
    private static int color(String color) { return color.isBlank() ? 0x9A9A9A : ProjectColor.rgb(color); }

    private List<Box> visible() {
        var level = Minecraft.getInstance().level;
        if (!on || level == null) return List.of();
        String dimension = level.dimension().identifier().toString();
        return boxes.stream().filter(box -> box.dimension().equals(dimension)).toList();
    }

    /** Wards in this dimension, on or off. */
    private List<Wards.Ward> wards() {
        var client = Minecraft.getInstance();
        if (!on || client.level == null) return List.of();
        String dimension = client.level.dimension().identifier().toString();
        return wards.stream().filter(ward -> ward.dimension().equals(dimension)).toList();
    }

    private static AABB area(Wards.Ward ward) { return AABB.encapsulatingFullBlocks(ward.min(), ward.max()); }

    private static int color(Wards.Ward ward) { return ward.active() ? WARD_ON : WARD_OFF; }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        if (client.level == null && on) setOn(false);
        if (on && ++refreshTicks >= 10) refresh();
    }

    private void renderLevel(RenderLevelStageEvent event) {
        var client = Minecraft.getInstance();
        if (!on || event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || client.level == null) return;
        Vec3 camera = event.getCamera().getPosition();
        var pose = new PoseStack();
        pose.mulPose(event.getModelViewMatrix());
        var buffers = client.renderBuffers().bufferSource();
        var shown = visible();
        var wards = wards();

        // Every area's sides get a translucent fill in its own color, under the same outlines.
        var faces = buffers.getBuffer(FACES);
        for (var box : shown) faces(pose, faces, box.area().inflate(0.004).move(camera.reverse()), box.color());
        for (var ward : wards) faces(pose, faces, area(ward).inflate(0.004).move(camera.reverse()), color(ward));
        buffers.endBatch(FACES);

        var lines = buffers.getBuffer(LINES);
        for (var box : shown) outline(pose, lines, box.area().inflate(0.004).move(camera.reverse()), box.color(), 0.85F);
        for (var ward : wards) outline(pose, lines, area(ward).inflate(0.004).move(camera.reverse()), color(ward), 0.85F);
        linkedScreens(pose,lines,camera,shown);
        buffers.endBatch(LINES);

        // Faint copies through blocks keep areas readable behind walls and floors.
        var ghosts = buffers.getBuffer(GHOST_LINES);
        for (var box : shown) outline(pose, ghosts, box.area().inflate(0.004).move(camera.reverse()), box.color(), 0.18F);
        for (var ward : wards) outline(pose, ghosts, area(ward).inflate(0.004).move(camera.reverse()), color(ward), 0.18F);
        buffers.endBatch(GHOST_LINES);

        for (var ward : wards) {
            var area = area(ward);
            var at = new Vec3(area.getCenter().x, area.maxY + 0.3, area.getCenter().z);
            float alpha = (float) Math.clamp((48 - at.distanceTo(camera)) / 8, 0, 1);
            if (alpha > 0) label(pose, buffers, event, camera, at, Component.literal(ward.active() ? "Ward" : "Ward - off").withColor(color(ward)), alpha);
        }

        for (var box : shown) {
            var area = box.area();
            var at = new Vec3(area.getCenter().x, area.maxY + 0.3, area.getCenter().z);
            // Labels fade out with distance so rows of small desks stay readable.
            float alpha = (float) Math.clamp((28 - at.distanceTo(camera)) / 8, 0, 1);
            if (alpha > 0) label(pose, buffers, event, camera, at, title(box), alpha);
        }
        buffers.endBatch();
    }

    /** Uses the same published links as ScreenTools, never a second geometric linking rule. */
    private void linkedScreens(PoseStack pose,VertexConsumer lines,Vec3 camera,List<Box> shown) {
        var level=Minecraft.getInstance().level;
        if(level==null)return;
        var links=AgentModels.array(AgentModels.object(data,"world"),"screenLinks");
        for(var entity:level.entitiesForRendering()) {
            if(!(entity instanceof toomanyagents.screens.ScreenEntity screen))continue;
            for(var value:links) {
                var link=value.getAsJsonObject();if(!AgentModels.text(link,"screenId").equals(screen.record().id()))continue;
                for(var station:shown) {
                    if(!AgentModels.text(link,"stationId").equals(AgentModels.text(station.row(),"id")))continue;
                    int color=station.color();
                    outline(pose,lines,screen.getBoundingBox().inflate(.025).move(camera.reverse()),color,1);
                    var from=station.area().getCenter().subtract(camera);var to=screen.getBoundingBox().getCenter().subtract(camera);
                    var normal=to.subtract(from).normalize();var matrix=pose.last();
                    for(var point:List.of(from,to))lines.addVertex(matrix,(float)point.x,(float)point.y,(float)point.z)
                        .setColor((color>>16&255)/255F,(color>>8&255)/255F,(color&255)/255F,.75F)
                        .setNormal(matrix,(float)normal.x,(float)normal.y,(float)normal.z);
                }
            }
        }
    }

    private Component title(Box box) {
        MutableComponent text = Component.literal(AgentModels.text(box.row(), "name")).withColor(box.color());
        // Another player's station says whose; its occupant is theirs to know.
        String owner = Players.owner(box.row());
        if (owner != null) return text.append(Component.literal(" - " + owner + "'s").withColor(0x9A9A9A));
        var agent = agents.get(AgentModels.text(box.row(), "agentId"));
        if (agent != null) text.append(Component.literal(" - ").withColor(0x9A9A9A)).append(Component.literal(AgentModels.text(agent, "name")).withColor(0xDDDDDD));
        return text;
    }

    private static void outline(PoseStack pose, VertexConsumer lines, AABB box, int rgb, float alpha) {
        LevelRenderer.renderLineBox(pose, lines, box, (rgb >> 16 & 255) / 255F, (rgb >> 8 & 255) / 255F, (rgb & 255) / 255F, alpha);
    }

    /** Fills a box's six faces, as area boxes are drawn. */
    public static void faces(PoseStack pose, VertexConsumer out, AABB b, int rgb) {
        var m = pose.last().pose();
        int r = rgb >> 16 & 255, g = rgb >> 8 & 255, bl = rgb & 255, a = (int) (FILL * 255);
        float x0 = (float) b.minX, y0 = (float) b.minY, z0 = (float) b.minZ, x1 = (float) b.maxX, y1 = (float) b.maxY, z1 = (float) b.maxZ;
        float[][] quads = {
            {x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1}, {x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0},
            {x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0}, {x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1},
            {x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0}, {x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1}};
        for (var q : quads) for (int i = 0; i < 12; i += 3) out.addVertex(m, q[i], q[i + 1], q[i + 2]).setColor(r, g, bl, a);
    }

    /** A billboard label that keeps a readable size at distance and shows faintly through blocks. */
    private static void label(PoseStack pose, MultiBufferSource buffers, RenderLevelStageEvent event, Vec3 camera, Vec3 at, Component text, float alpha) {
        var font = Minecraft.getInstance().font;
        double distance = at.distanceTo(camera);
        float scale = 0.018F * (float) Math.max(1, distance / 10);
        pose.pushPose();
        pose.translate(at.x - camera.x, at.y - camera.y, at.z - camera.z);
        pose.mulPose(event.getCamera().rotation());
        pose.scale(scale, -scale, scale);
        float x = -font.width(text) / 2F;
        int faint = (int) (0x50 * alpha) << 24 | 0xFFFFFF, solid = Math.max(4, (int) (255 * alpha)) << 24 | 0xFFFFFF;
        font.drawInBatch(text, x, 0, faint, false, pose.last().pose(), buffers, Font.DisplayMode.SEE_THROUGH, (int) (0x55 * alpha) << 24, LightTexture.FULL_BRIGHT);
        font.drawInBatch(text, x, 0, solid, false, pose.last().pose(), buffers, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
        pose.popPose();
    }

    private void renderHud(RenderGuiEvent.Post event) {
        var client = Minecraft.getInstance();
        if (client.gui.screen() != null || client.options.hideGui || !on) return;
        HudHint.add(HudHint.AREAS, "Showing areas, press Esc to hide");
    }

    /** Survey state for local UI diagnostics. */
    public JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("on", on);
        result.addProperty("visibleBoxes", visible().size());
        var wardsShown = new JsonArray();
        for (var ward : wards()) wardsShown.add(ward.pos().toShortString());
        result.add("visibleWards", wardsShown);
        result.add("screenLinks", AgentModels.array(AgentModels.object(data,"world"),"screenLinks").deepCopy());
        return result;
    }
}
