package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;

/**
 * Finds one agent. Its face leaves the strip, keeping its slot, and points the way: at the screen's edge while the agent
 * is out of view, just above its head when in view. The agent's row in the sidebar starts and stops it; Esc in the game
 * stops it too, as does reaching the agent. Until then it lasts through screens, which hide it like the rest of the HUD.
 */
public final class AgentLocator {
    private static final int MARGIN = 6;
    // Within this many blocks you have reached the agent; an agent already that close still shows for a moment.
    private static final double REACHED = 4;
    private static final long SHOWN_MS = 3000;
    private static AgentLocator instance;

    private final Supplier<? extends AgentUiAccess> access;
    private final AgentAvatars avatars;
    private final AgentNameTags tags;
    private final BooleanSupplier surveying;

    private String target;
    private long startedMs;
    private JsonObject agent = new JsonObject();
    // Where the target was in the last frame, in clip space, or null when unknown or in another dimension.
    private Vector4f clip;
    // Where its face was last drawn, for diagnostics.
    private float faceX = -1, faceY = -1;
    private boolean inView;

    public AgentLocator(IEventBus modBus, Supplier<? extends AgentUiAccess> access, AgentAvatars avatars, AgentNameTags tags, BooleanSupplier surveying) {
        this.access = access;
        this.avatars = avatars;
        this.tags = tags;
        this.surveying = surveying;
        instance = this;
        modBus.addListener((RegisterGuiLayersEvent event) -> event.registerAbove(ResourceLocation.fromNamespaceAndPath("too_many_agents", "agent_avatars"),
            ResourceLocation.fromNamespaceAndPath("too_many_agents", "agent_locator"), (graphics, tick) -> render(graphics)));
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::renderLevel);
    }

    /** The agent being located, or null. */
    static String target() { return instance == null ? null : instance.target; }

    /** Locates this agent, or stops if it already is the one. */
    static void toggle(String id) {
        var self = instance;
        if (self == null) return;
        if (id.equals(self.target)) self.stop();
        else { self.target = id; self.startedMs = System.currentTimeMillis(); self.agent = self.access.get().snapshot(id); self.avatars.locating(id); }
    }

    /** Esc in the game stops locating instead of pausing. Returns whether the key was taken. */
    public static boolean keyPress(int key, int action) {
        var self = instance;
        if (self == null || self.target == null || Minecraft.getInstance().screen != null || key != GLFW.GLFW_KEY_ESCAPE) return false;
        if (action == GLFW.GLFW_PRESS) self.stop();
        return true;
    }

    private void stop() {
        target = null;
        clip = null;
        avatars.locating(null);
    }

    /** An agent with a body in this world, not archived. */
    static boolean locatable(JsonObject agent) {
        return !AgentModels.object(agent, "body").isEmpty() && !AgentModels.text(agent, "bodyState").equals("removed")
            && flag(agent, "currentWorld") && !AgentModels.text(agent, "conversation").equals("archived");
    }

    private void tick(ClientTickEvent.Post event) {
        var current = access.get();
        if (target == null) return;
        var client = Minecraft.getInstance();
        if (client.level == null || current == null) { stop(); return; }
        agent = current.snapshot(target);
        var body = body();
        if (!locatable(agent) || body != null && System.currentTimeMillis() - startedMs >= SHOWN_MS
            && body.distanceToSqr(client.player) <= REACHED * REACHED) stop();
    }

    /** The agent's body while this client tracks it. */
    private net.minecraft.world.entity.Entity body() {
        try { return Minecraft.getInstance().level.getEntities().get(UUID.fromString(AgentModels.text(AgentModels.object(agent, "body"), "entityUuid"))); }
        catch (IllegalArgumentException unknown) { return null; }
    }

    // --- where it is

    private void renderLevel(RenderLevelStageEvent event) {
        if (target == null || event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var point = point(event.getPartialTick().getGameTimeDeltaPartialTick(true), event.getCamera().getPosition());
        if (point == null) { clip = null; return; }
        var camera = event.getCamera().getPosition();
        var at = new Vector4f((float) (point.x - camera.x), (float) (point.y - camera.y), (float) (point.z - camera.z), 1);
        new Matrix4f(event.getProjectionMatrix()).mul(event.getModelViewMatrix()).transform(at);
        clip = at;
    }

    /** Just above the agent's nametag while its body is tracked here, else where the server last saw it. */
    private Vec3 point(float partial, Vec3 camera) {
        var client = Minecraft.getInstance();
        var entity = body();
        if (entity != null) {
            return entity.getPosition(partial).add(0, tags.top(entity, partial), 0);
        }
        var position = AgentModels.object(agent, "position");
        if (position.isEmpty() || !AgentModels.text(position, "dimension").equals(client.level.dimension().location().toString())) return null;
        // An unloaded body has no height; level with the player keeps it pointing sideways.
        double y = position.has("y") ? position.get("y").getAsDouble() : camera.y;
        return new Vec3(position.get("x").getAsDouble(), y, position.get("z").getAsDouble());
    }

    // --- drawing

    private void render(GuiGraphics graphics) {
        var client = Minecraft.getInstance();
        faceX = faceY = -1;
        if (target == null || access.get() == null || client.options.hideGui || client.player == null || !AgentAvatars.visibleOver(client.screen)) return;
        if (clip != null) face(graphics);
        hint(graphics);
    }

    private void face(GuiGraphics graphics) {
        float width = graphics.guiWidth(), height = graphics.guiHeight();
        float half = AgentAvatars.CELL * InventoryAgents.faceScale() / 2;
        float left = MARGIN + half, right = width - MARGIN - half, top = MARGIN + half, bottom = height - MARGIN - half;
        float x, y;
        if (clip.w > 0 && Math.abs(clip.x / clip.w) <= 1 && Math.abs(clip.y / clip.w) <= 1) {
            // In view: the face's bottom edge rests on the point above the head.
            inView = true;
            x = (clip.x / clip.w + 1) / 2 * width;
            y = (1 - clip.y / clip.w) / 2 * height - half;
        } else if (clip.w > 0) {
            // Ahead but out of view: at the edge, along the way to turn.
            inView = false;
            float dx = clip.x / clip.w, dy = -clip.y / clip.w;
            float reach = Math.min(Math.abs(dx) < 1e-4 ? Float.MAX_VALUE : (right - left) / 2 / Math.abs(dx),
                Math.abs(dy) < 1e-4 ? Float.MAX_VALUE : (bottom - top) / 2 / Math.abs(dy));
            x = width / 2 + dx * reach;
            y = height / 2 + dy * reach;
        } else {
            // Behind: on the side to turn toward, at its height.
            inView = false;
            x = clip.x < 0 ? left : right;
            y = (1 + clip.y / clip.w) / 2 * height;
        }
        x = Math.clamp(x, left, right);
        y = Math.clamp(y, top, bottom);
        avatars.drawFace(graphics, agent, x, y);
        faceX = x;
        faceY = y;
    }

    /** Like Show station areas' hint, above it when both are on. */
    private void hint(GuiGraphics graphics) {
        var font = Minecraft.getInstance().font;
        String name = AgentModels.text(agent, "name"), lead = "Locating ";
        String rest = elsewhere() + "  Esc - Stop";
        int width = font.width(lead + name + rest), x = (graphics.guiWidth() - width) / 2;
        int y = graphics.guiHeight() - 78 - (surveying.getAsBoolean() ? 20 : 0);
        graphics.fill(x - 6, y - 4, x + width + 6, y + 12, 0xD0101010);
        graphics.fill(x - 6, y + 12, x + width + 6, y + 13, 0xFFFFFFFF);
        graphics.drawString(font, lead, x, y, 0xD8D8D8, false);
        graphics.drawString(font, name, x + font.width(lead), y, 0xFFFFFF, false);
        graphics.drawString(font, rest, x + font.width(lead + name), y, 0xD8D8D8, false);
    }

    /** " in the Nether" while the agent is in another dimension. */
    private String elsewhere() {
        var level = Minecraft.getInstance().level;
        String dimension = AgentModels.text(AgentModels.object(agent, "position"), "dimension");
        if (dimension.isBlank() || level == null || dimension.equals(level.dimension().location().toString())) return "";
        return " in " + switch (dimension) {
            case "minecraft:overworld" -> "the Overworld";
            case "minecraft:the_nether" -> "the Nether";
            case "minecraft:the_end" -> "the End";
            default -> ResourceLocation.parse(dimension).getPath().replace('_', ' ');
        };
    }

    private static boolean flag(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsBoolean();
    }

    public static JsonObject diagnostics() {
        var result = new JsonObject();
        var self = instance;
        if (self == null) return result;
        result.addProperty("target", self.target);
        result.addProperty("known", self.clip != null);
        result.addProperty("inView", self.clip != null && self.inView);
        if (self.faceX >= 0) { result.addProperty("faceX", self.faceX); result.addProperty("faceY", self.faceY); }
        return result;
    }
}
