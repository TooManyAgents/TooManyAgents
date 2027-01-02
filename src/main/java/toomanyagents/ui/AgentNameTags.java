package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
//? if >=26.3 {
import java.util.WeakHashMap;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
//?} else {
/*import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.neoforged.neoforge.client.ClientHooks;
*///?}
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.minecraft.util.TriState;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import toomanyagents.ProjectColor;

/**
 * Replaces the vanilla badge for embodied agents. The nametag is there always, or only while you look at the agent if you choose, at the game's own nametag size: the
 * name, white or in its project's color if you choose, then one small slot. It holds a red archive box while a hit would archive the agent,
 * else your voice while it hears you or its own while it talks, dots while it thinks as you talk with it, else the agent's mark, else its provider's icon. A second plate above the name shows what
 * it says for as long as chat shows a line. After that the crosshair on the agent brings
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
    private static final float NEAREST = 2;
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
    // The same tags laid out with room for the slot, for those hearing you, talking or archivable, as they are drawn.
    private final Map<NameTag, Layout> slotted = new HashMap<>();
    // How far each tag's line plate rose above its name in the last frame, in blocks.
    private final Map<UUID, Float> lifts = new HashMap<>();
    // What each agent last said, and when it began to. Kept after it stops saying it, for the crosshair to bring back.
    private final Map<UUID, Said> said = new HashMap<>();
    private record Said(String kind, String text, boolean request, long since) {}
    // When you came into this world, and the bodies seen in it so far: what an agent was already saying then isn't news.
    private long entered = System.currentTimeMillis();
    private java.util.Set<UUID> known = java.util.Set.of();
    // The body the crosshair is on.
    private static UUID aimed;
    /** The body the crosshair is on, or whose tag it is on, up close; null for none. */
    public static UUID aimed() { return aimed; }
    // Everyone whose voice sounds now, agents' bodies and players, with their latest levels, oldest first, and the body of the agent you're talking with, which may be thinking.
    private static Map<UUID, float[]> sounding = Map.of();
    private static UUID talkingWith;
    private static boolean thinking;
    /** Shows these bodies' and players' voices on their tags, and on the one you're talking with, null for none, that you are, or dots while it thinks. */
    public static void voices(Map<UUID, float[]> sounding, UUID talkingWith, boolean thinking) {
        AgentNameTags.sounding = sounding;
        AgentNameTags.talkingWith = talkingWith;
        AgentNameTags.thinking = thinking;
    }
    // Set by voice input: the agents hearing you and their bodies, and your voice's latest levels, oldest first; null levels while it transcribes.
    private static java.util.Set<UUID> listening = java.util.Set.of();
    private static java.util.Set<String> listeningAgents = java.util.Set.of();
    private static float[] voice;

    /** Shows your voice on these bodies' tags, in their slot, and on the agents' faces; empty for no one. */
    public static void listening(java.util.Set<UUID> bodies, java.util.Set<String> agents, float[] levels) {
        listening = bodies;
        listeningAgents = agents;
        voice = levels;
    }
    /** Whether this agent hears you. */
    static boolean hears(String agent) { return listeningAgents.contains(agent); }
    /** Your voice's latest levels, oldest first; null while it transcribes. */
    static float[] voice() { return voice; }
    /** Whether this body hears you. */
    public static boolean hears(UUID body) { return listening.contains(body); }

    public AgentNameTags(Supplier<Map<UUID, NameTag>> nameTags) {
        this.nameTags = nameTags;
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, this::tick);
        // Others observe the original event first; suppress vanilla only after they have.
        //? if >=26.3 {
        toomanyagents.Contained.listen(EventPriority.LOWEST, false, RenderNameTagEvent.CanRender.class, this::extract);
        toomanyagents.Contained.listen(EventPriority.LOWEST, false, RenderNameTagEvent.DoRender.class, this::render);
        //?} else
        //toomanyagents.Contained.listen(EventPriority.LOWEST, false, RenderNameTagEvent.class, this::render);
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
                // It shows from when it was said, so an old reply on a body back from the archive or a new mob isn't news again.
                long since = !news ? 0 : tag.speechAt() == 0 ? time : Math.min(time, tag.speechAt());
                said.put(id, new Said(tag.speechKind(), tag.speechText(), !tag.interaction().isEmpty(), since));
            }
        });
        known = java.util.Set.copyOf(agents.keySet());
        if (!saying.isEmpty()) {
            agents = new HashMap<>(agents);
            agents.putAll(saying);
        }
        aimed = findAimed();
        // Text measures differently after a language, font or resource pack change, and settings turn the plate above the name and the name's color on and off.
        var mc = Minecraft.getInstance();
        var settings = toomanyagents.TooManyAgentsClientSettings.get();
        String now = mc.getLanguageManager().getSelected() + mc.options.forceUnicodeFont().get() + mc.font.width("Agents 0123")
            + settings.speechBubbles() + settings.coloredNames();
        if (!now.equals(measured)) {
            measured = now;
            layouts = Map.of();
            slotted.clear();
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
        slotted.keySet().retainAll(layouts.keySet());
    }

    /**
     * What a body's tag shows this frame and where it hangs from: all but the drawing. anchor is where the vanilla badge
     * would hang. seeThrough: the tag shows dimly through walls, as a nametag does unless its body sneaks.
     */
    private record Shown(Vec3 anchor, Layout layout, boolean line, boolean archive, boolean sounding, float[] levels, boolean with, boolean thinking, boolean seeThrough) {}

    /** The tag an agent's body shows this frame, or null when it shows none: hidden by someone else, out of range or out of view. */
    private Shown shown(Entity entity, NameTag agent, float partialTick, boolean hidden) {
        var client = Minecraft.getInstance();
        if (hidden || client.gui.hud.isHidden() || entity == client.getCameraEntity()
                || entity.isVehicle() || entity.isInvisibleTo(client.player)) return null;
        var dispatcher = client.getEntityRenderDispatcher();
        if (!inRange(entity, dispatcher.distanceToSqr(entity))) return null;
        var anchor = entity.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, entity.getViewYRot(partialTick));
        if (anchor == null) return null;
        boolean seeThrough = !entity.isDiscrete();
        boolean hearing = listening.contains(entity.getUUID());
        boolean with = entity.getUUID().equals(talkingWith), thinks = !hearing && with && thinking;
        var said = hearing || thinks ? null : sounding.get(entity.getUUID());
        boolean talking = said != null;
        float[] levels = hearing ? voice : said;
        // A voice or the archive box needs the slot even on a tag with nothing else to put there, so it has a layout with room for it.
        boolean archive = BowCasting.archivable(entity) && !toomanyagents.Calls.holdingKeys();
        var layout = hearing || talking || with || archive ? slotted.computeIfAbsent(agent, tag -> Layout.of(tag, true)) : byBody.get(entity.getUUID());
        // A tag with no kind of speech only repeats what the agent said before.
        var last = this.said.get(entity.getUUID());
        boolean fresh = !agent.speechKind().isEmpty() && dispatcher.distanceToSqr(entity) <= LEGIBLE * LEGIBLE
            && (talking || last != null && System.currentTimeMillis() - last.since() < AgentChatLines.SHOWN_MS);
        boolean looking = entity.getUUID().equals(aimed);
        // Set to show only on hover, the whole tag and what it says show only while you look at the agent.
        if (!looking && !toomanyagents.TooManyAgentsClientSettings.get().agentNames()) {
            lifts.remove(entity.getUUID());
            return null;
        }
        boolean line = !layout.lines().isEmpty() && (fresh || looking);
        lifts.put(entity.getUUID(), line ? (layout.lineHeight() + 1) * UNIT : 0F);
        return new Shown(anchor, layout, line, archive, hearing || talking, levels, with, thinks, seeThrough);
    }

    /** Whether the body is near enough for its nametag to show, by its own nametag distance. */
    private static boolean inRange(Entity entity, double distanceSq) {
        //? if >=26.3 {
        double range = entity instanceof LivingEntity living ? living.getAttributeValue(Attributes.NAME_TAG_DISTANCE) : 64;
        return distanceSq <= range * range;
        //?} else
        //return ClientHooks.isNameplateInRenderDistance(entity, distanceSq);
    }

    /** The tag's frame: the same as the vanilla name badge's, facing the camera. */
    private static Matrix4f frame(PoseStack pose, Vec3 anchor, Quaternionf camera) {
        pose.pushPose();
        pose.translate(anchor.x, anchor.y + 0.5, anchor.z);
        // Nearer than NEAREST blocks a tag stops growing, so a body in your face doesn't fill the screen with it.
        float unit = UNIT * Math.min(1, pose.last().pose().getTranslation(new org.joml.Vector3f()).length() / NEAREST);
        Draw.turn(pose.last(), camera);
        pose.scale(unit, -unit, unit);
        var matrix = new Matrix4f(pose.last().pose());
        pose.popPose();
        return matrix;
    }

    //? if >=26.3 {
    // Each body's tag from when its render state was extracted, until it is submitted.
    private final Map<EntityRenderState, Shown> pending = new WeakHashMap<>();
    // The same for the voices on players' own tags.
    private final Map<EntityRenderState, Talker> talkers = new WeakHashMap<>();

    /** Takes the vanilla badge off every agent's body, and keeps the tag to draw in its place for render. */
    private void extract(RenderNameTagEvent.CanRender event) {
        var entity = event.getEntity();
        var agent = agents.get(entity.getUUID());
        if (agent == null) {
            var levels = entity instanceof Player ? sounding.get(entity.getUUID()) : null;
            var anchor = levels == null ? null : entity.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, entity.getViewYRot(event.getPartialTick()));
            if (anchor == null) talkers.remove(event.getEntityRenderState());
            else talkers.put(event.getEntityRenderState(), new Talker(anchor, levels, !entity.isDiscrete()));
            return;
        }
        var shown = shown(entity, agent, event.getPartialTick(), event.canRender().isFalse());
        // Ours draws in the badge's place, so the badge is kept only to be replaced.
        event.setCanRender(shown == null ? TriState.FALSE : TriState.TRUE);
        if (shown == null) pending.remove(event.getEntityRenderState());
        else pending.put(event.getEntityRenderState(), shown);
    }

    private void render(RenderNameTagEvent.DoRender event) {
        var talker = talkers.remove(event.getEntityRenderState());
        if (talker != null) talker.draw(frame(event.getPoseStack(), talker.anchor(), event.getCameraRenderState().orientation), Minecraft.getInstance().font.width(event.getContent()),
            new Out(event.getSubmitNodeCollector().order(1), event.getEntityRenderState().lightCoords, talker.seeThrough()));
        var shown = pending.remove(event.getEntityRenderState());
        if (shown == null) return;
        event.setCanceled(true);
        var matrix = frame(event.getPoseStack(), shown.anchor(), event.getCameraRenderState().orientation);
        // After everything else in the level, so the tag's backdrop never hides what is drawn after it.
        draw(shown, matrix, new Out(event.getSubmitNodeCollector().order(1), event.getEntityRenderState().lightCoords, shown.seeThrough()));
    }
    //?} else {
    /*// Whether the game shows this player's own tag, which it decides only after this event.
    private static boolean badged(RenderNameTagEvent event) {
        var client = Minecraft.getInstance();
        var player = event.getEntity();
        return !event.canRender().isFalse() && !client.gui.hud.isHidden() && player != client.getCameraEntity() && !player.isVehicle()
            && !player.isInvisibleTo(client.player) && teamShows(player, client.player) && inRange(player, client.getEntityRenderDispatcher().distanceToSqr(player));
    }

    // Whether this player's team lets you see its nametags.
    private static boolean teamShows(Entity player, Player you) {
        var team = player.getTeam();
        return team == null || switch (team.getNameTagVisibility()) {
            case ALWAYS -> true;
            case NEVER -> false;
            case HIDE_FOR_OTHER_TEAMS -> you.getTeam() == null || team.isAlliedTo(you.getTeam());
            case HIDE_FOR_OWN_TEAM -> you.getTeam() == null || !team.isAlliedTo(you.getTeam());
        };
    }

    private void render(RenderNameTagEvent event) {
        var entity = event.getEntity();
        var agent = agents.get(entity.getUUID());
        if (agent == null) {
            var levels = entity instanceof Player ? sounding.get(entity.getUUID()) : null;
            var anchor = levels == null || !badged(event) ? null : entity.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, entity.getViewYRot(event.getPartialTick()));
            if (anchor == null) return;
            var talker = new Talker(anchor, levels, !entity.isDiscrete());
            var at = frame(event.getPoseStack(), anchor, Minecraft.getInstance().getEntityRenderDispatcher().cameraOrientation());
            int width = Minecraft.getInstance().font.width(event.getContent()), lit = event.getPackedLight();
            LateOverlays.draw(event.getMultiBufferSource(), buffers -> talker.draw(at, width, new Out(buffers, lit, talker.seeThrough())));
            return;
        }
        boolean hidden = event.canRender().isFalse();
        event.setCanRender(TriState.FALSE);
        var shown = shown(entity, agent, event.getPartialTick(), hidden);
        if (shown == null) return;
        var matrix = frame(event.getPoseStack(), shown.anchor(), Minecraft.getInstance().getEntityRenderDispatcher().cameraOrientation());
        int light = event.getPackedLight();
        LateOverlays.draw(event.getMultiBufferSource(), buffers -> draw(shown, matrix, new Out(buffers, light, shown.seeThrough())));
    }
    *///?}

    /** A player's voice, drawn on a plate of its own right of the game's badge. */
    private record Talker(Vec3 anchor, float[] levels, boolean seeThrough) {
        void draw(Matrix4f matrix, int nameWidth, Out out) {
            float left = nameWidth / 2F + 1;
            out.quad(matrix, left, BOTTOM - NAME_HEIGHT, left + 9, BOTTOM, -0.01F, Draw.background());
            waveform(levels, new Matrix4f(matrix).translate(left, 0, 0), out, 1, 4);
        }
    }

    /** The nearest agent with the crosshair on its body or its tag within AIM blocks, and no block in the way. */
    private UUID findAimed() {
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

    private static void draw(Shown shown, Matrix4f matrix, Out out) {
        var layout = shown.layout();
        float top = BOTTOM - NAME_HEIGHT, x = -layout.width() / 2F;
        if (shown.line()) {
            float lineTop = top - 1 - layout.lineHeight(), left = -layout.lineWidth() / 2;
            out.quad(matrix, left - PAD, lineTop, -left + PAD, top - 1, -0.01F, Draw.background());
            float y = lineTop + 1;
            for (var each : layout.lines()) {
                String said = layout.lines() == WORKING ? "Working" + ".".repeat(1 + (int) (System.currentTimeMillis() / 400 % 3)) : each;
                out.text(said, left, y, WHITE, LINE_SCALE, matrix);
                y += LINE * LINE_SCALE;
            }
        }
        out.quad(matrix, x - PAD, top, -x + PAD, BOTTOM, -0.01F, Draw.background());
        out.text(layout.name(), x, top + 1, 0xFF000000 | layout.color(), 1, matrix);
        x += layout.nameWidth() + GAP;
        // The slot, level with the name's letters: that a hit would archive it, else a voice, else the dots of the agent you're talking with while it thinks, else that it wants you, else that you're talking with it, else the mark, else the provider's icon.
        var small = new Matrix4f(matrix).translate(x, top + 1.5F, 0).scale(SMALL, SMALL, 1);
        if (shown.archive()) {
            // The sidebar's archive box, seven rows of its nine, in its red.
            var icon = new Matrix4f(small).translate(0, 1, 0);
            var rows = InventoryAgentSidebar.ARCHIVE;
            for (int row = 0; row < rows.length; row++) for (int col = 0; col < rows[row].length(); col++)
                if (rows[row].charAt(col) == '#') out.mark(icon, col, row, col + 1, row + 1, ARCHIVE_RED);
        } else if (shown.sounding()) waveform(shown.levels(), small, out, 1, 4);
        else if (shown.thinking()) {
            long now = System.currentTimeMillis();
            for (int i = 0; i < 3; i++) {
                int y = now / 160 % 4 == i ? 1 : 3;
                out.mark(small, i * 3, y, i * 3 + 2, y + 2, WHITE);
            }
        }
        else if (layout.mark() == Mark.ASKS) out.text("?", x, top + 1, WHITE, 1, matrix);
        else if (shown.with()) {
            var rows = VoiceSlots.TALK;
            for (int row = 0; row < rows.length; row++) for (int col = 0; col < rows[row].length(); col++)
                if (rows[row].charAt(col) == '#') out.mark(small, col, row, col + 1, row + 1, WHITE);
        }
        else if (layout.mark() == Mark.NONE) { if (layout.provider() != null) out.icon(small, layout.provider()); }
        else {
            // Seven pixels square.
            var mark = new Matrix4f(matrix).translate(x, top + 1 + (7 - 7 * MARK_SCALE) / 2, 0).scale(MARK_SCALE, MARK_SCALE, 1);
            int rgb = layout.color();
            long now = System.currentTimeMillis();
            switch (layout.mark()) {
                case WORKING -> AgentAvatars.workingMark(now, (x0, y0, x1, y1, alpha) -> out.mark(mark, x0, y0, x1, y1, alpha << 24 | rgb));
                case UNREAD -> {
                    // A dot, four pixels square with its corners cut, in the middle of the square.
                    out.mark(mark, 2.5F, 1.5F, 4.5F, 5.5F, WHITE);
                    out.mark(mark, 1.5F, 2.5F, 5.5F, 4.5F, WHITE);
                }
                case SCRIPTED -> AgentAvatars.scriptMark(now, (x0, y0, x1, y1, alpha) -> out.mark(mark, x0, y0, x1, y1, alpha << 24 | rgb));
                default -> {}
            }
        }
    }

    /**
     * A tag's text measured and shortened once rather than every frame. The name plate holds the name and, when there
     * is something for it, the slot. lines: what the plate above the name says: its speech, or that it works, or else
     * its task. Widths and lineHeight are in nametag pixels.
     */
    record Layout(String name, int nameWidth, Identifier provider, Mark mark, int color, int width,
                  List<String> lines, float lineWidth, float lineHeight) {
        static Layout of(NameTag agent, boolean reserveSlot) {
            var font = Minecraft.getInstance().font;
            var provider = ProviderIcon.textureFor(agent.providerId());
            String name = Draw.ellipsis(agent.name().replace('\n', ' '), MAX_NAME);
            int nameWidth = font.width(name);
            String said = ChatFont.shown(agent.speechText());
            String title = agent.title().replace('\n', ' ');
            // The plate above the name can be turned off whole.
            List<String> lines = !toomanyagents.TooManyAgentsClientSettings.get().speechBubbles() ? List.of() : !said.isBlank()
                ? font.getSplitter().splitLines(said, WRAP, Style.EMPTY).stream().map(line -> line.getString(/*? if >=26.4 {*/Integer.MAX_VALUE/*?}*/)).map(String::strip).toList()
                : agent.speechKind().equals("working") ? WORKING
                : title.isBlank() ? List.of() : List.of(Draw.ellipsis(title, WRAP));
            int widest = 0;
            for (var line : lines) widest = Math.max(widest, font.width(line));
            var mark = Mark.of(agent);
            boolean slot = reserveSlot || mark != Mark.NONE || provider != null;
            int color = toomanyagents.TooManyAgentsClientSettings.get().coloredNames() ? ProjectColor.nameRgb(agent.projectColor()) : 0xFFFFFF;
            return new Layout(name, nameWidth, provider, mark, color, nameWidth + (slot ? GAP + SLOT : 0),
                lines, widest * LINE_SCALE, lines.isEmpty() ? 0 : ((lines.size() - 1) * LINE + 8) * LINE_SCALE + 2);
        }
    }

    /**
     * What a tag's slot shows: "?" when it wants you, a circling square while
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
    private static void waveform(float[] voice, Matrix4f matrix, Out out, int x, int middle) {
        int running = (int)(System.currentTimeMillis() / 80 % BARS);
        for (int i = 0; i < BARS; i++) {
            int height = voice == null ? 1 : 1 + Math.round(voice[voice.length - BARS + i] * 6);
            int color = voice != null || i == running ? 0xFFFFFFFF : 0x66FFFFFF;
            out.mark(matrix, x + i * 2, middle - height / 2F, x + i * 2 + 1, middle - height / 2F + height, color);
        }
    }

    /** Where a tag's plates, text, marks and icon go, shaded by light as the game's nametags, and showing dimly through walls when seeThrough. */
    //? if >=26.3 {
    private record Out(OrderedSubmitNodeCollector collector, int light, boolean seeThrough) {
        private static final PoseStack AT = new PoseStack();

        /** A plate z units in front of the tag, its frame's corners x0, y0 to x1, y1. */
        void quad(Matrix4f matrix, float x0, float y0, float x1, float y1, float z, int color) {
            var pose = at(matrix);
            // A text background sits a hundredth of a unit behind where it is placed.
            pose.translate(0, 0, z + 0.01F);
            fill(pose, x0, y0, x1, y1, seeThrough ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.NORMAL, color, light);
        }

        /** A pixel or bar of a mark, level with the text. */
        void mark(Matrix4f matrix, float x0, float y0, float x1, float y1, int color) {
            var pose = at(matrix);
            pose.translate(0, 0, 0.01F);
            if (seeThrough) fill(pose, x0, y0, x1, y1, Font.DisplayMode.SEE_THROUGH, NametagShade.throughWalls(color), light);
            NametagShade.draw(color, light, (shade, lit) -> fill(pose, x0, y0, x1, y1, Font.DisplayMode.NORMAL, shade, lit));
        }

        private void fill(PoseStack pose, float x0, float y0, float x1, float y1, Font.DisplayMode mode, int color, int light) {
            SurveyMode.Overlay.layered(collector, pose, mode, light, new TextFeatureRenderer.Content.StandaloneBackground(x0, y0, x1, y1, color));
        }

        void text(String text, float x, float y, int color, float scale, Matrix4f matrix) {
            var pose = at(new Matrix4f(matrix).translate(x, y, 0).scale(scale, scale, 1));
            var line = FormattedCharSequence.forward(text, Style.EMPTY);
            if (seeThrough) SurveyMode.Overlay.layered(collector, pose, Font.DisplayMode.SEE_THROUGH, light,
                new TextFeatureRenderer.Content.Text(0, 0, line, false, NametagShade.throughWalls(color), 0, 0));
            NametagShade.draw(color, light, (shade, lit) ->
                SurveyMode.Overlay.layered(collector, pose, Font.DisplayMode.NORMAL, lit, new TextFeatureRenderer.Content.Text(0, 0, line, false, shade, 0, 0)));
        }

        /** A provider's 9px icon with its top left at the frame's origin. */
        void icon(Matrix4f matrix, Identifier texture) {
            collector.submitCustomGeometry(at(matrix), RenderTypes.text(texture), (pose, buffer) ->
                NametagShade.draw(-1, light, (shade, lit) -> iconQuad(pose.pose(), buffer, shade, lit)));
        }

        // Submitting copies the pose, so one stack serves every submission.
        private static PoseStack at(Matrix4f matrix) {
            AT.last().pose().set(matrix);
            return AT;
        }
    }
    //?} else {
    /*private record Out(MultiBufferSource buffers, int light, boolean seeThrough) {
        // A plate at depth z in the tag, its frame's corners x0, y0 to x1, y1.
        void quad(Matrix4f matrix, float x0, float y0, float x1, float y1, float z, int color) {
            fill(matrix, x0, y0, x1, y1, z, seeThrough, color, light);
        }

        // A pixel or bar of a mark, level with the text.
        void mark(Matrix4f matrix, float x0, float y0, float x1, float y1, int color) {
            if (seeThrough) fill(matrix, x0, y0, x1, y1, 0, true, NametagShade.throughWalls(color), light);
            NametagShade.draw(color, light, (shade, lit) -> fill(matrix, x0, y0, x1, y1, 0, false, shade, lit));
        }

        private void fill(Matrix4f matrix, float x0, float y0, float x1, float y1, float z, boolean seeThrough, int color, int light) {
            // Asked for at each use, since text drawn straight to the game's buffers, as in a GUI, ends the plate's batch.
            var out = buffers.getBuffer(seeThrough ? RenderType.textBackgroundSeeThrough() : RenderType.textBackground());
            out.addVertex(matrix, x0, y1, z).setColor(color).setLight(light);
            out.addVertex(matrix, x1, y1, z).setColor(color).setLight(light);
            out.addVertex(matrix, x1, y0, z).setColor(color).setLight(light);
            out.addVertex(matrix, x0, y0, z).setColor(color).setLight(light);
        }

        void text(String text, float x, float y, int color, float scale, Matrix4f matrix) {
            var font = Minecraft.getInstance().font;
            var textMatrix = new Matrix4f(matrix).translate(x, y, 0).scale(scale, scale, 1);
            if (seeThrough) font.drawInBatch(text, 0, 0, NametagShade.throughWalls(color), false, textMatrix, buffers, Font.DisplayMode.SEE_THROUGH, 0, light);
            NametagShade.draw(color, light, (shade, lit) -> font.drawInBatch(text, 0, 0, shade, false, textMatrix, buffers, Font.DisplayMode.NORMAL, 0, lit));
        }

        void icon(Matrix4f matrix, Identifier texture) {
            NametagShade.draw(-1, light, (shade, lit) -> iconQuad(matrix, buffers.getBuffer(RenderType.text(texture)), shade, lit));
        }
    }
    *///?}

    private static void iconQuad(Matrix4f matrix, VertexConsumer out, int color, int light) {
        out.addVertex(matrix, 0, 9, 0).setColor(color).setUv(0, 1).setLight(light);
        out.addVertex(matrix, 9, 9, 0).setColor(color).setUv(1, 1).setLight(light);
        out.addVertex(matrix, 9, 0, 0).setColor(color).setUv(1, 0).setLight(light);
        out.addVertex(matrix, 0, 0, 0).setColor(color).setUv(0, 0).setLight(light);
    }
}
