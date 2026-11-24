package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.TriState;
import org.joml.Matrix4f;
import toomanyagents.ProjectColor;

/**
 * Replaces the vanilla badge for embodied agents. The nametag is always there, at the game's own nametag size: the
 * name in its project's color, then one small slot. It holds a red archive box while a hit would archive the agent,
 * else your voice while it hears you, else the agent's mark, else its provider's icon. A second plate above the name shows what
 * it says for as long as chat shows a line, or while it reads it aloud. After that the crosshair on the agent brings
 * back the last thing it said in this visit to the world; "Working..." when it has started on something new and
 * said nothing yet; or its task when it has said nothing at all.
 */
public final class AgentNameTags {
    private static final float UNIT = 0.025F;
    // What the slot holds is drawn smaller than the name, as is the line above it.
    private static final float SMALL = 2F / 3F, MARK_SCALE = 0.8F, LINE_SCALE = 0.65F;
    // In nametag pixels, padded as the game's own nametag: a plate's side padding, the name plate's height, the slot
    // after the name and the gap before it, and where the tag's bottom edge sits.
    private static final int PAD = 1, NAME_HEIGHT = 10, SLOT = 6, GAP = 2, BOTTOM = 9, MAX_NAME = 110;
    // In the line's own pixels: where it wraps, and a line's height.
    private static final int WRAP = 160, LINE = 10;
    private static final int WHITE = 0xFFFFFFFF, ARCHIVE_RED = 0xFFFF6858;
    // What the plate says of an agent that works and has said nothing yet; drawn with its dots rolling.
    private static final List<String> WORKING = List.of("Working...");
    // New speech shows by itself within this many blocks, about as far as it can be read; the crosshair brings it back from this near.
    private static final double LEGIBLE = 20, AIM = 6;
    // The name plate's top is about this far above the tag's anchor, in blocks.
    private static final float NAME_TOP = 0.6F;
    private static final int BARS = 4;
    /**
     * speechAt: when a reply or request is from, or 0 when that isn't known. interaction: the id of the approval or
     * question the speech asks, otherwise empty. scripted: a script of its is running between turns. other: whose it is when it's
     * another player's agent, otherwise null.
     */
    public record NameTag(String name, String providerId, String projectColor, String title, String speechKind, String speechText,
                          boolean speechMore, long speechAt, String interaction, boolean scripted, Other other) {
        public NameTag(String name, String providerId, String projectColor, String title, String speechKind, String speechText,
                       boolean speechMore, long speechAt, String interaction, boolean scripted) {
            this(name, providerId, projectColor, title, speechKind, speechText, speechMore, speechAt, interaction, scripted, null);
        }

        /** This tag with other words above its name. */
        NameTag saying(String text) {
            return new NameTag(name, providerId, projectColor, title, speechKind, text, speechMore, speechAt, interaction, scripted, other);
        }

        /** Another player's agent from the host's public tag row. Its owner's name captions the tag. */
        public static NameTag other(JsonObject row) {
            var other = new Other(AgentModels.text(row, "ownerName"),
                AgentModels.flag(row, "takesMessages"), AgentModels.flag(row, "hearsYou"));
            String whose = (other.ownerName().isBlank() ? "Another player" : other.ownerName()) + "'s agent";
            return new NameTag(AgentModels.text(row, "name"), AgentModels.text(row, "provider"), AgentModels.text(row, "color"),
                whose, AgentModels.text(row, "speechKind"), AgentModels.text(row, "speechText"),
                false, 0, "", AgentModels.flag(row, "scripted"), other);
        }
    }

    /** Whose another player's agent is, and whether it takes your messages and hears you (null: unknown). */
    public record Other(String ownerName, boolean takesMessages, Boolean hearsYou) {
        /** For another player's tag built without its row. */
        public static final Other UNKNOWN = new Other("", true, null);
        /** Whose another player's agent's tag says it is. */
        public static Other of(NameTag tag) { return tag.other() == null ? UNKNOWN : tag.other(); }
        /** "beta", or "another player" when the host didn't say. */
        public String who() { return who(false); }
        /** who(), capitalized when it starts a sentence. */
        public String who(boolean startsSentence) { return !ownerName.isBlank() ? ownerName : startsSentence ? "Another player" : "another player"; }
    }
    private final Supplier<Map<UUID, NameTag>> nameTags;
    private Map<UUID, NameTag> agents = Map.of();
    private Map<UUID, Layout> byBody = Map.of();
    private Map<NameTag, Layout> layouts = Map.of();
    // How far each tag's line plate rose above its name in the last frame, in blocks.
    private final Map<UUID, Float> lifts = new HashMap<>();
    // What each agent last said, and when it began to. Kept after it stops saying it, for the crosshair to bring back.
    private final Map<UUID, Said> said = new HashMap<>();
    private record Said(String kind, String text, boolean request, long since) {}
    // When you came into this world, and the bodies seen in it so far: what an agent was already saying then isn't news.
    private long entered = System.currentTimeMillis();
    private java.util.Set<UUID> known = java.util.Set.of();
    // The body the crosshair is on.
    private UUID aimed;
    // Set by voice input: the agent hearing you and its body, and your voice's latest levels, oldest first; null levels while it transcribes.
    private static UUID listening;
    private static String listeningAgent;
    private static float[] voice;

    /** Shows your voice on this body's tag, in its slot, and on the agent's face; null for no one. */
    public static void listening(UUID body, String agent, float[] levels) {
        listening = body;
        listeningAgent = agent;
        voice = levels;
    }
    /** The agent hearing you, or null. */
    static String listeningAgent() { return listeningAgent; }
    /** Your voice's latest levels, oldest first; null while it transcribes. */
    static float[] voice() { return voice; }
    /** The body hearing you, or null. */
    public static UUID listener() { return listening; }
    // The body reading aloud, until about when it finishes.
    private static UUID speaking;
    private static long speakingUntil;
    /** Shows this body's tag talking until then; null for no one. */
    public static void speaking(UUID body, long until) {
        speaking = body;
        speakingUntil = until;
    }

    public AgentNameTags(Supplier<Map<UUID, NameTag>> nameTags) {
        this.nameTags = nameTags;
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, this::tick);
        // Others observe the original event first; suppress vanilla only after they have.
        toomanyagents.Contained.listen(EventPriority.LOWEST, false, RenderNameTagEvent.class, this::render);
    }

    /** How high above this body's feet its tag reaches, in blocks: the name and any line above it. */
    double top(Entity entity, float partial) {
        var anchor = entity.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, entity.getViewYRot(partial));
        return (anchor == null ? entity.getBbHeight() : anchor.y) + NAME_TOP + lifts.getOrDefault(entity.getUUID(), 0F);
    }

    private String measured = "";

    private void tick(ClientTickEvent.Post event) {
        long time = System.currentTimeMillis();
        if (Minecraft.getInstance().level == null) entered = time;
        agents = Minecraft.getInstance().level == null ? Map.of() : nameTags.get();
        // A ghost waiting to be spawned shows the tag it will have.
        var ghost = SpawnGhost.tag();
        if (ghost != null) {
            agents = new HashMap<>(agents);
            agents.put(ghost.getKey(), ghost.getValue());
        }
        lifts.keySet().retainAll(agents.keySet());
        said.keySet().retainAll(agents.keySet());
        var saying = new HashMap<UUID, NameTag>();
        agents.forEach((id, tag) -> {
            var last = said.get(id);
            if (tag.speechText().isBlank()) {
                // A new turn with nothing said yet, or a request since answered, leaves nothing to repeat.
                if (tag.speechKind().equals("working") || last != null && last.request()) said.remove(id);
                else if (last != null) saying.put(id, tag.saying(last.text()));
            } else if (last == null || !last.kind().equals(tag.speechKind()) || !last.text().equals(tag.speechText())) {
                // News is from after you came in; when its time isn't known, it is what a body you had already seen starts to say.
                boolean news = tag.speechAt() == 0 ? known.contains(id) : tag.speechAt() >= entered;
                said.put(id, new Said(tag.speechKind(), tag.speechText(), !tag.interaction().isEmpty(), news ? time : 0));
            }
        });
        known = java.util.Set.copyOf(agents.keySet());
        if (!saying.isEmpty()) {
            agents = new HashMap<>(agents);
            agents.putAll(saying);
        }
        aimed = aimed();
        // Text measures differently after a language, font or resource pack change, and the plate above the name can be turned off.
        var mc = Minecraft.getInstance();
        String now = mc.getLanguageManager().getSelected() + mc.options.forceUnicodeFont().get() + mc.font.width("Agents 0123")
            + toomanyagents.TooManyAgentsClientSettings.get().speechBubbles();
        if (!now.equals(measured)) {
            measured = now;
            layouts = Map.of();
        }
        // A tag is laid out again only when it changes.
        var nextByBody = new HashMap<UUID, Layout>();
        var nextLayouts = new HashMap<NameTag, Layout>();
        for (var entry : agents.entrySet()) {
            var tag = entry.getValue();
            var layout = layouts.containsKey(tag) ? layouts.get(tag) : Layout.of(tag, false);
            nextLayouts.put(tag, layout);
            nextByBody.put(entry.getKey(), layout);
        }
        byBody = nextByBody;
        layouts = nextLayouts;
    }

    private void render(RenderNameTagEvent event) {
        var client = Minecraft.getInstance();
        var entity = event.getEntity();
        var agent = agents.get(entity.getUUID());
        if (agent == null) return;
        boolean hidden = event.canRender().isFalse();
        event.setCanRender(TriState.FALSE);
        if (hidden || !Minecraft.renderNames() || entity == client.getCameraEntity()
                || entity.isVehicle() || entity.isInvisibleTo(client.player)) return;
        var dispatcher = client.getEntityRenderDispatcher();
        if (!ClientHooks.isNameplateInRenderDistance(entity, dispatcher.distanceToSqr(entity))) return;
        var anchor = entity.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, entity.getViewYRot(event.getPartialTick()));
        if (anchor == null) return;
        var pose = event.getPoseStack();
        pose.pushPose();
        // The same frame as the vanilla name badge.
        pose.translate(anchor.x, anchor.y + 0.5, anchor.z);
        pose.mulPose(dispatcher.cameraOrientation());
        pose.scale(UNIT, -UNIT, UNIT);
        var matrix = new Matrix4f(pose.last().pose());
        pose.popPose();
        int light = event.getPackedLight();
        boolean seeThrough = !entity.isDiscrete();
        boolean hearing = entity.getUUID().equals(listening);
        boolean talking = !hearing && entity.getUUID().equals(speaking) && System.currentTimeMillis() < speakingUntil;
        float[] levels = hearing ? voice : talking ? chatter() : null;
        // A voice or the archive box needs the slot even on a tag with nothing else to put there, so it is laid out afresh; it is only ever one tag.
        boolean archive = RodCasting.archivable(entity);
        var layout = hearing || talking || archive ? Layout.of(agent, true) : byBody.get(entity.getUUID());
        // A tag with no kind of speech only repeats what the agent said before.
        var last = said.get(entity.getUUID());
        boolean fresh = !agent.speechKind().isEmpty() && dispatcher.distanceToSqr(entity) <= LEGIBLE * LEGIBLE
            && (talking || last != null && System.currentTimeMillis() - last.since() < AgentChatLines.SHOWN_MS);
        boolean line = !layout.lines().isEmpty() && (fresh || entity.getUUID().equals(aimed));
        lifts.put(entity.getUUID(), line ? (layout.lineHeight() + 1) * UNIT : 0F);
        LateOverlays.draw(event.getMultiBufferSource(), buffers -> draw(layout, line, archive, hearing || talking, levels, matrix, buffers, light, seeThrough));
    }

    /** The nearest agent with the crosshair on its body or its tag within AIM blocks, and no block in the way. */
    private UUID aimed() {
        var mc = Minecraft.getInstance();
        var viewer = mc.getCameraEntity();
        if (viewer == null || mc.level == null) return null;
        Vec3 eye = viewer.getEyePosition(), end = eye.add(viewer.getViewVector(1).scale(AIM));
        UUID nearest = null;
        Vec3 at = end;
        for (var entity : mc.level.getEntities(viewer, new AABB(eye, end).inflate(3), each -> agents.containsKey(each.getUUID()))) {
            // The body and up through its tag, so looking up to read the tag doesn't lose it.
            var body = entity.getBoundingBox();
            var box = new AABB(body.minX, body.minY, body.minZ, body.maxX, entity.getY() + top(entity, 1), body.maxZ).inflate(0.25);
            var hit = box.contains(eye) ? java.util.Optional.of(eye) : box.clip(eye, at);
            if (hit.isEmpty()) continue;
            nearest = entity.getUUID();
            at = hit.get();
        }
        if (nearest == null) return null;
        boolean clear = mc.level.clip(new ClipContext(eye, at, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, viewer)).getType() == HitResult.Type.MISS;
        return clear ? nearest : null;
    }

    /** A voice-like flicker for an agent reading aloud, since the narrator reports no levels of its own. */
    private static float[] chatter() {
        float[] levels = new float[4];
        double time = System.currentTimeMillis() / 70.0;
        for (int i = 0; i < levels.length; i++)
            levels[i] = (float) Math.clamp(0.4 + 0.3 * Math.sin(time + i * 1.9) + 0.3 * Math.sin(time * 2.3 + i * 0.7), 0, 1);
        return levels;
    }

    private static void draw(Layout layout, boolean line, boolean archive, boolean sounding, float[] levels, Matrix4f matrix, MultiBufferSource buffers, int light, boolean seeThrough) {
        // Asked for at each use, since text drawn straight to the game's buffers, as in a GUI, ends the plate's batch.
        Supplier<VertexConsumer> plate = () -> background(buffers, seeThrough);
        float top = BOTTOM - NAME_HEIGHT, x = -layout.width() / 2F;
        if (line) {
            float lineTop = top - 1 - layout.lineHeight(), left = -layout.lineWidth() / 2;
            quad(matrix, plate.get(), left - PAD, lineTop, -left + PAD, top - 1, -0.01F, Draw.background(), light);
            float y = lineTop + 1;
            for (var each : layout.lines()) {
                String shown = layout.lines() == WORKING ? "Working" + ".".repeat(1 + (int) (System.currentTimeMillis() / 400 % 3)) : each;
                text(shown, left, y, WHITE, LINE_SCALE, matrix, buffers, light, seeThrough);
                y += LINE * LINE_SCALE;
            }
        }
        quad(matrix, plate.get(), x - PAD, top, -x + PAD, BOTTOM, -0.01F, Draw.background(), light);
        text(layout.name(), x, top + 1, 0xFF000000 | layout.color(), 1, matrix, buffers, light, seeThrough);
        x += layout.nameWidth() + GAP;
        // The slot, level with the name's letters: that a hit would archive it, else a voice, else the mark, else the provider's icon.
        var small = new Matrix4f(matrix).translate(x, top + 1.5F, 0).scale(SMALL, SMALL, 1);
        if (archive) {
            // The sidebar's archive box, seven rows of its nine, in its red.
            var icon = new Matrix4f(small).translate(0, 1, 0);
            var rows = InventoryAgentSidebar.ARCHIVE;
            for (int row = 0; row < rows.length; row++) for (int col = 0; col < rows[row].length(); col++)
                if (rows[row].charAt(col) == '#') quad(icon, plate.get(), col, row, col + 1, row + 1, 0, ARCHIVE_RED, light);
        } else if (sounding) waveform(levels, small, plate.get(), 1, 4, light);
        else if (layout.mark() == Mark.ASKS) text("?", x, top + 1, WHITE, 1, matrix, buffers, light, seeThrough);
        else if (layout.mark() == Mark.NONE) { if (layout.provider() != null) icon(small, buffers, layout.provider(), 0, 0, light); }
        else {
            // Seven pixels square, as beside a face in the strip.
            var mark = new Matrix4f(matrix).translate(x, top + 1 + (7 - 7 * MARK_SCALE) / 2, 0).scale(MARK_SCALE, MARK_SCALE, 1);
            int rgb = layout.color();
            long now = System.currentTimeMillis();
            switch (layout.mark()) {
                case WORKING -> AgentAvatars.workingMark(now, (px, py, alpha) -> quad(mark, plate.get(), px, py, px + 1, py + 1, 0, alpha << 24 | rgb, light));
                case UNREAD -> {
                    // The strip's dot, four pixels square with its corners cut, in the middle of the square.
                    quad(mark, plate.get(), 2.5F, 1.5F, 4.5F, 5.5F, 0, WHITE, light);
                    quad(mark, plate.get(), 1.5F, 2.5F, 5.5F, 4.5F, 0, WHITE, light);
                }
                case SCRIPTED -> AgentAvatars.scriptMark(now, (px, py, alpha) -> quad(mark, plate.get(), px, py, px + 1, py + 1, 0, alpha << 24 | rgb, light));
                default -> {}
            }
        }
    }

    private static VertexConsumer background(MultiBufferSource buffers, boolean seeThrough) {
        return buffers.getBuffer(seeThrough ? RenderType.textBackgroundSeeThrough() : RenderType.textBackground());
    }

    /**
     * A tag's text measured and shortened once rather than every frame. The name plate holds the name and, when there
     * is something for it, the slot. lines: what the plate above the name says: its speech, or that it works, or else
     * its task. Widths and lineHeight are in nametag pixels.
     */
    record Layout(String name, int nameWidth, ResourceLocation provider, Mark mark, int color, int width,
                  List<String> lines, float lineWidth, float lineHeight) {
        static Layout of(NameTag agent, boolean reserveSlot) {
            var font = Minecraft.getInstance().font;
            var provider = ProviderIcon.textureFor(agent.providerId());
            String name = Draw.ellipsis(agent.name().replace('\n', ' '), MAX_NAME);
            int nameWidth = font.width(name);
            String said = agent.speechText();
            String title = agent.title().replace('\n', ' ');
            // The plate above the name can be turned off whole.
            List<String> lines = !toomanyagents.TooManyAgentsClientSettings.get().speechBubbles() ? List.of() : !said.isBlank()
                ? font.getSplitter().splitLines(said, WRAP, Style.EMPTY).stream().map(FormattedText::getString).map(String::strip).toList()
                : agent.speechKind().equals("working") ? WORKING
                : title.isBlank() ? List.of() : List.of(Draw.ellipsis(title, WRAP));
            int widest = 0;
            for (var line : lines) widest = Math.max(widest, font.width(line));
            var mark = Mark.of(agent);
            boolean slot = reserveSlot || mark != Mark.NONE || provider != null;
            return new Layout(name, nameWidth, provider, mark, ProjectColor.nameRgb(agent.projectColor()), nameWidth + (slot ? GAP + SLOT : 0),
                lines, widest * LINE_SCALE, lines.isEmpty() ? 0 : ((lines.size() - 1) * LINE + 8) * LINE_SCALE + 2);
        }
    }

    /**
     * What a tag's slot shows, as the strip does beside a face: "?" when it wants you, a circling square while
     * it works, a dot for a reply you haven't read, and a breathing square while a script of its runs. Another player's
     * agent wants and owes you nothing, so it only works or runs its script.
     */
    enum Mark {
        NONE, ASKS, WORKING, UNREAD, SCRIPTED;

        static Mark of(NameTag agent) {
            String kind = agent.speechKind();
            boolean yours = agent.other() == null;
            if (yours && (kind.equals("approval") || kind.equals("question"))) return ASKS;
            if (kind.equals("working")) return WORKING;
            if (yours && kind.equals("reply")) return UNREAD;
            return agent.scripted() ? SCRIPTED : NONE;
        }
    }

    /** The crosshair's waveform in miniature; while transcribing, a light running along the flat line. */
    private static void waveform(float[] voice, Matrix4f matrix, VertexConsumer out, int x, int middle, int light) {
        int running = (int)(System.currentTimeMillis() / 80 % BARS);
        for (int i = 0; i < BARS; i++) {
            int height = voice == null ? 1 : 1 + Math.round(voice[voice.length - BARS + i] * 6);
            int color = voice != null || i == running ? 0xFFFFFFFF : 0x66FFFFFF;
            quad(matrix, out, x + i * 2, middle - height / 2F, x + i * 2 + 1, middle - height / 2F + height, 0, color, light);
        }
    }

    private static void text(String text, float x, float y, int color, float scale, Matrix4f matrix, MultiBufferSource buffers, int light, boolean seeThrough) {
        var font = Minecraft.getInstance().font;
        var textMatrix = new Matrix4f(matrix).translate(x, y, 0).scale(scale, scale, 1);
        if (seeThrough) font.drawInBatch(text, 0, 0, (color & 0xFFFFFF) | 0x20000000, false, textMatrix, buffers, Font.DisplayMode.SEE_THROUGH, 0, light);
        font.drawInBatch(text, 0, 0, color, false, textMatrix, buffers, Font.DisplayMode.NORMAL, 0, light);
    }

    private static void icon(Matrix4f matrix, MultiBufferSource buffers, ResourceLocation texture, int x, int y, int light) {
        var out = buffers.getBuffer(RenderType.text(texture));
        out.addVertex(matrix, x, y + 9, 0).setColor(-1).setUv(0, 1).setLight(light);
        out.addVertex(matrix, x + 9, y + 9, 0).setColor(-1).setUv(1, 1).setLight(light);
        out.addVertex(matrix, x + 9, y, 0).setColor(-1).setUv(1, 0).setLight(light);
        out.addVertex(matrix, x, y, 0).setColor(-1).setUv(0, 0).setLight(light);
    }

    private static void quad(Matrix4f matrix, VertexConsumer out, float x0, float y0, float x1, float y1, float z, int color, int light) {
        out.addVertex(matrix, x0, y1, z).setColor(color).setLight(light);
        out.addVertex(matrix, x1, y1, z).setColor(color).setLight(light);
        out.addVertex(matrix, x1, y0, z).setColor(color).setLight(light);
        out.addVertex(matrix, x0, y0, z).setColor(color).setLight(light);
    }
}
