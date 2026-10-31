package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;

/**
 * Finds one agent. Its face leaves the strip, keeping its slot, and points the way: at the screen's edge while the agent
 * is out of view, just above its head when in view. Start it from the agent's quick card; the same key stops it.
 * It lasts until stopped or replaced, through screens, which hide it like the rest of the HUD.
 */
public final class AgentLocator {
    private static final int MARGIN = 6;
    // The overhead card's top sits about this far above its anchor, in blocks.
    private static final float CARD_TOP = 0.75F;

    private final Supplier<? extends AgentUiAccess> access;
    private final AgentAvatars avatars;
    private final SpeechBubbles speech;
    private final BooleanSupplier surveying;
    final KeyMapping key = new KeyMapping("Locate agent", KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, "Too Many Agents");

    private String target;
    private JsonObject agent = new JsonObject();
    // Where the target was in the last frame, in clip space, or null when unknown or in another dimension.
    private Vector4f clip;
    // Where its face was last drawn, for diagnostics.
    private float faceX = -1, faceY = -1;
    private boolean inView;

    public AgentLocator(IEventBus modBus, Supplier<? extends AgentUiAccess> access, AgentAvatars avatars, SpeechBubbles speech, BooleanSupplier surveying) {
        this.access = access;
        this.avatars = avatars;
        this.speech = speech;
        this.surveying = surveying;
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key));
        modBus.addListener((RegisterGuiLayersEvent event) -> event.registerAbove(ResourceLocation.fromNamespaceAndPath("too_many_agents", "agent_avatars"),
            ResourceLocation.fromNamespaceAndPath("too_many_agents", "agent_locator"), (graphics, tick) -> render(graphics)));
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::renderLevel);
    }

    String target() { return target; }

    /** Locates this agent, or stops if it already is the one. */
    void toggle(String id) {
        if (id.equals(target)) stop();
        else { target = id; agent = access.get().snapshot(id); avatars.locating(id); }
    }

    void stop() {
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
        // Stopping takes the key, so an unbound key would leave no way out.
        if (Minecraft.getInstance().level == null || current == null || key.isUnbound()) { stop(); return; }
        agent = current.snapshot(target);
        if (!locatable(agent)) stop();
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

    /** Just above the agent's overhead card while its body is tracked here, else where the server last saw it. */
    private Vec3 point(float partial, Vec3 camera) {
        var client = Minecraft.getInstance();
        String uuid = AgentModels.text(AgentModels.object(agent, "body"), "entityUuid");
        try {
            var entity = client.level.getEntities().get(UUID.fromString(uuid));
            if (entity != null) {
                var anchor = entity.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, entity.getViewYRot(partial));
                double top = (anchor == null ? entity.getBbHeight() : anchor.y) + CARD_TOP + speech.lift(entity.getUUID());
                return entity.getPosition(partial).add(0, top, 0);
            }
        } catch (IllegalArgumentException ignored) {}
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
        String rest = elsewhere() + ", press " + key.getTranslatedKeyMessage().getString() + " to stop";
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

    JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("target", target);
        result.addProperty("known", clip != null);
        result.addProperty("inView", clip != null && inView);
        if (faceX >= 0) { result.addProperty("faceX", faceX); result.addProperty("faceY", faceY); }
        return result;
    }
}
