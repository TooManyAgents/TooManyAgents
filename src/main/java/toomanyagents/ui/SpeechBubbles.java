package toomanyagents.ui;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.world.entity.EntityAttachment;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;

/** A speech bubble above each embodied agent's name badge, showing the speech the plugin publishes. */
public final class SpeechBubbles {
    private static final int WRAP = 160, PAD_X = 5, PAD_Y = 4, LINE = 10, FOLD = 5;
    // The bubble sits just above the agent's head, below its overhead card.
    // Same scale as the overhead card, so the text matches the card's name.
    private static final float UNIT = 0.025F * OverheadAgentCards.SCALE;
    private static final int BOTTOM = 12;
    // Ink and border on the same translucent black as the overhead cards.
    private static final int INK = 0xFFFFFFFF, BORDER = 0xFFFFFFFF;

    /** width: the widest line, with room for the dots after the last; end: where the last line's text ends. Measured once, when laid out. */
    private record Bubble(List<String> lines, boolean dots, boolean more, int border, int width, int end) {}

    private Map<UUID, Bubble> bubbles = Map.of();
    private Map<String, Bubble> layouts = Map.of();

    public SpeechBubbles() {
        NeoForge.EVENT_BUS.addListener(this::render);
    }

    /** Snapshot once per tick so rendering never touches agent state. */
    void update(Map<UUID, OverheadAgentCards.NameTag> agents) {
        if (!toomanyagents.TooManyAgentsClientSettings.get().speechBubbles()) agents = Map.of();
        var next = new HashMap<UUID, Bubble>();
        var nextLayouts = new HashMap<String, Bubble>();
        for (var entry : agents.entrySet()) {
            var tag = entry.getValue();
            String kind = tag.speechKind(), text = tag.speechText();
            if (kind.isBlank()) continue;
            String key = kind + "\n" + tag.speechMore() + "\n" + text;
            var bubble = layouts.containsKey(key) ? layouts.get(key) : layout(kind, text, tag.speechMore());
            nextLayouts.put(key, bubble);
            next.put(entry.getKey(), bubble);
        }
        bubbles = next;
        layouts = nextLayouts;
    }

    void forgetLayouts() { layouts = Map.of(); }

    private static Bubble layout(String kind, String text, boolean more) {
        var font = Minecraft.getInstance().font;
        boolean dots = kind.equals("working");
        int border = kind.equals("approval") || kind.equals("question") ? AgentQuickCard.GOLD : BORDER;
        var lines = text.isBlank() ? List.<String>of() : wrap(text, dots ? WRAP - dotsWidth() : WRAP);
        int width = 0, end = 0;
        for (int i = 0; i < lines.size(); i++) {
            end = font.width(lines.get(i));
            width = Math.max(width, end + (dots && i == lines.size() - 1 ? dotsWidth() : 0));
        }
        if (lines.isEmpty() && dots) width = Math.max(width, font.width("..."));
        return new Bubble(lines, dots, more, border, width, end);
    }

    private static List<String> wrap(String text, int width) {
        return Minecraft.getInstance().font.getSplitter().splitLines(text, width, Style.EMPTY).stream().map(FormattedText::getString).map(String::strip).toList();
    }

    private static int height(Bubble bubble) {
        return Math.max(1, bubble.lines().size()) * LINE - 1 + 2 * PAD_Y;
    }

    /** How far, in blocks, the overhead card rises to sit above this agent's bubble. */
    float lift(UUID entity) {
        var bubble = bubbles.get(entity);
        // The card's bottom edge starts about level with the bubble's bottom; clear the bubble plus a small gap.
        return bubble == null ? 0 : (height(bubble) + 2) * UNIT;
    }

    private static int dotsWidth() { return Minecraft.getInstance().font.width("..."); }

    private void render(RenderNameTagEvent event) {
        var client = Minecraft.getInstance();
        var entity = event.getEntity();
        var bubble = bubbles.get(entity.getUUID());
        if (bubble == null || event.canRender().isFalse() || !Minecraft.renderNames()) return;
        var dispatcher = client.getEntityRenderDispatcher();
        if (!ClientHooks.isNameplateInRenderDistance(entity, dispatcher.distanceToSqr(entity))) return;
        var anchor = entity.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, entity.getViewYRot(event.getPartialTick()));
        if (anchor == null) return;

        var pose = event.getPoseStack();
        pose.pushPose();
        // The same frame as the vanilla name badge, so the bubble sits just above it.
        pose.translate(anchor.x, anchor.y + 0.5, anchor.z);
        pose.mulPose(dispatcher.cameraOrientation());
        pose.scale(UNIT, -UNIT, UNIT);
        Matrix4f matrix = new Matrix4f(pose.last().pose());
        pose.popPose();
        // World-lit like the overhead cards and vanilla name tags, so the whites match.
        int light = event.getPackedLight();
        LateOverlays.draw(event.getMultiBufferSource(), buffers -> draw(bubble, matrix, buffers, light));
    }

    private static void draw(Bubble bubble, Matrix4f matrix, MultiBufferSource buffers, int light) {
        var font = Minecraft.getInstance().font;
        int width = bubble.width();
        int x0 = -width / 2 - PAD_X, x1 = x0 + width + 2 * PAD_X;
        int y1 = BOTTOM, y0 = y1 - height(bubble);

        var fill = buffers.getBuffer(RenderType.textBackground());
        int fold = bubble.more() ? FOLD : 0, border = bubble.border();
        quad(matrix, fill, x0, y0, x1, y1 - fold, AgentCard.background(), light);
        if (fold > 0) quad(matrix, fill, x0, y1 - fold, x1 - fold, y1, AgentCard.background(), light);
        // Border strips skip the corner pixels, which rounds the bubble.
        quad(matrix, fill, x0, y0 - 1, x1, y0, border, light);
        quad(matrix, fill, x0, y1, x1 - fold, y1 + 1, border, light);
        quad(matrix, fill, x0 - 1, y0, x0, y1, border, light);
        quad(matrix, fill, x1, y0, x1 + 1, y1 - fold, border, light);
        // A folded corner: the rest of the message is in chat.
        for (int row = 0; row <= fold && fold > 0; row++) quad(matrix, fill, x1 - fold, y1 - fold + row, x1 + 1 - row, y1 - fold + row + 1, border, light);
        // A stepped pixel tail pointing down at the name badge.
        quad(matrix, fill, -4, y1 + 1, 2, y1 + 3, border, light);
        quad(matrix, fill, -4, y1 + 3, 0, y1 + 5, border, light);
        quad(matrix, fill, -4, y1 + 5, -2, y1 + 7, border, light);

        int y = y0 + PAD_Y;
        for (var line : bubble.lines()) { text(font, line, x0 + PAD_X, y, INK, matrix, buffers, light); y += LINE; }
        if (bubble.dots()) {
            // "" -> . -> .. -> ... directly after the text; the bubble keeps the full width so it does not jitter.
            String dots = ".".repeat((int) (System.currentTimeMillis() / 400 % 4));
            if (bubble.lines().isEmpty()) text(font, dots, x0 + PAD_X, y, INK, matrix, buffers, light);
            else text(font, dots, x0 + PAD_X + bubble.end(), y - LINE, INK, matrix, buffers, light);
        }
    }

    private static void text(Font font, String text, int x, int y, int color, Matrix4f matrix, MultiBufferSource buffers, int light) {
        font.drawInBatch(text, x, y, color, false, matrix, buffers, Font.DisplayMode.NORMAL, 0, light);
    }

    /** A flat quad just behind the text plane (+z faces the camera here). */
    private static void quad(Matrix4f matrix, VertexConsumer out, float x0, float y0, float x1, float y1, int argb, int light) {
        out.addVertex(matrix, x0, y1, -0.01F).setColor(argb).setLight(light);
        out.addVertex(matrix, x1, y1, -0.01F).setColor(argb).setLight(light);
        out.addVertex(matrix, x1, y0, -0.01F).setColor(argb).setLight(light);
        out.addVertex(matrix, x0, y0, -0.01F).setColor(argb).setLight(light);
    }
}
