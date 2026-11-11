package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityAttachment;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.TriState;
import org.joml.Matrix4f;
import toomanyagents.ProjectColor;

/** Replaces the vanilla badge for embodied agents with a compact card, raised above any speech bubble. */
public final class OverheadAgentCards {
    static final float SCALE = 2F / 3F;
    private static final int TITLE_Y = 11, MAX_WIDTH = 110;
    private static final float TITLE_SCALE = 0.65F;
    private static final int BARS = 4;
    /**
     * interaction: the id of the approval or question the speech asks, otherwise empty. scripted: its idle script is running.
     * other: whose it is when it's another player's agent, otherwise null.
     */
    public record NameTag(String name, String providerId, String projectColor, String title, String speechKind, String speechText,
                          boolean speechMore, String interaction, boolean scripted, Other other) {
        public NameTag(String name, String providerId, String projectColor, String title, String speechKind, String speechText,
                       boolean speechMore, String interaction, boolean scripted) {
            this(name, providerId, projectColor, title, speechKind, speechText, speechMore, interaction, scripted, null);
        }

        /**
         * Another player's agent from the host's public tag row. Its owner's name captions the card. Hosts that don't send
         * away or takesMessages yet read as present and taking messages, so the world decides; hearsYou only words a refusal.
         */
        public static NameTag other(JsonObject row) {
            var other = new Other(AgentModels.text(row, "owner"), AgentModels.text(row, "ownerName"), AgentModels.flag(row, "away"),
                !row.has("takesMessages") || AgentModels.flag(row, "takesMessages"), row.has("hearsYou") ? AgentModels.flag(row, "hearsYou") : null);
            String whose = (other.ownerName().isBlank() ? "Another player" : other.ownerName()) + "'s agent";
            return new NameTag(AgentModels.text(row, "name"), AgentModels.text(row, "provider"), AgentModels.text(row, "color"),
                other.away() ? whose + " - away" : whose, AgentModels.text(row, "speechKind"), AgentModels.text(row, "speechText"),
                false, "", AgentModels.flag(row, "scripted"), other);
        }

        /** As another player sees it: the rest of its message is in its owner's chat, not theirs, so its bubble has no folded corner. */
        public NameTag unfolded() {
            return speechMore ? new NameTag(name, providerId, projectColor, title, speechKind, speechText, false, interaction, scripted, other) : this;
        }
    }

    /** Whose another player's agent is, whether they're away (its body frozen), and whether it takes your messages and hears you (null: unknown). */
    public record Other(String owner, String ownerName, boolean away, boolean takesMessages, Boolean hearsYou) {
        /** For another player's tag built without its row. */
        public static final Other UNKNOWN = new Other("", "", false, true, null);
        /** Whose another player's agent's tag says it is. */
        public static Other of(NameTag tag) { return tag.other() == null ? UNKNOWN : tag.other(); }
        /** "beta", or "its player" when the host didn't say. */
        public String who() { return who(false); }
        /** who(), or "Its player" when it starts a sentence. */
        public String who(boolean startsSentence) { return !ownerName.isBlank() ? ownerName : startsSentence ? "Its player" : "its player"; }
    }
    private final Supplier<Map<UUID, NameTag>> nameTags;
    private final SpeechBubbles speech;
    private Map<UUID, NameTag> agents = Map.of();
    private Map<UUID, Card> cards = Map.of();
    private Map<NameTag, Card> layouts = Map.of();
    // Set by voice input: the agent hearing you and its body, and your voice's latest levels, oldest first; null levels while it transcribes.
    private static UUID listening;
    private static String listeningAgent;
    private static float[] voice;

    /** Shows your voice on this body's card, in place of its provider icon, and on the agent's face; null for no one. */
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
    /** Shows this body's card talking until then; null for no one. */
    public static void speaking(UUID body, long until) {
        speaking = body;
        speakingUntil = until;
    }

    public OverheadAgentCards(Supplier<Map<UUID, NameTag>> nameTags, SpeechBubbles speech) {
        this.nameTags = nameTags;
        this.speech = speech;
        NeoForge.EVENT_BUS.addListener(this::tick);
        // Speech observes the original event first; suppress vanilla only after it has drawn.
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, this::render);
    }

    private String font = "";

    private void tick(ClientTickEvent.Post event) {
        agents = Minecraft.getInstance().level == null ? Map.of() : nameTags.get();
        // A ghost waiting to be spawned shows the card it will have.
        var ghost = SpawnGhost.card();
        if (ghost != null) {
            agents = new HashMap<>(agents);
            agents.put(ghost.getKey(), ghost.getValue());
        }
        // Text measures differently after a language, font or resource pack change.
        var mc = Minecraft.getInstance();
        String measured = mc.getLanguageManager().getSelected() + mc.options.forceUnicodeFont().get() + mc.font.width("Agents 0123");
        if (!measured.equals(font)) {
            font = measured;
            layouts = Map.of();
            speech.forgetLayouts();
        }
        speech.update(agents);
        // As speech does with its bubbles: a card is laid out again only when its tag changes.
        var nextCards = new HashMap<UUID, Card>();
        var nextLayouts = new HashMap<NameTag, Card>();
        for (var entry : agents.entrySet()) {
            var tag = entry.getValue();
            var card = layouts.containsKey(tag) ? layouts.get(tag) : Card.of(tag, false);
            nextLayouts.put(tag, card);
            nextCards.put(entry.getKey(), card);
        }
        cards = nextCards;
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
        pose.translate(anchor.x, anchor.y + 0.5, anchor.z);
        pose.mulPose(dispatcher.cameraOrientation());
        pose.translate(0, speech.lift(entity.getUUID()), 0);
        pose.scale(0.025F * SCALE, -0.025F * SCALE, 0.025F * SCALE);
        var matrix = new Matrix4f(pose.last().pose());
        pose.popPose();
        int light = event.getPackedLight();
        boolean seeThrough = !entity.isDiscrete();
        boolean hearing = entity.getUUID().equals(listening);
        boolean talking = !hearing && entity.getUUID().equals(speaking) && System.currentTimeMillis() < speakingUntil;
        float[] levels = hearing ? voice : talking ? chatter() : null;
        // A voice takes the provider icon's place, so it is laid out afresh; it is only ever one card.
        var card = hearing || talking ? Card.of(agent, true) : cards.get(entity.getUUID());
        LateOverlays.draw(event.getMultiBufferSource(), buffers -> draw(card, hearing || talking, levels, matrix, buffers, light, seeThrough));
    }

    /** A voice-like flicker for an agent reading aloud, since the narrator reports no levels of its own. */
    private static float[] chatter() {
        float[] levels = new float[4];
        double time = System.currentTimeMillis() / 70.0;
        for (int i = 0; i < levels.length; i++)
            levels[i] = (float) Math.clamp(0.4 + 0.3 * Math.sin(time + i * 1.9) + 0.3 * Math.sin(time * 2.3 + i * 0.7), 0, 1);
        return levels;
    }

    private static void draw(Card card, boolean hearing, float[] levels, Matrix4f matrix, MultiBufferSource buffers, int light, boolean seeThrough) {
        int left = card.left(), top = card.top();
        quad(matrix, background(buffers, seeThrough), left - 3, top - 3, left + card.width() + 3, card.titled() ? top + TITLE_Y + 9 : 11,
            -0.01F, AgentCard.background(), light);
        text(card.name(), card.nameX(), top, 0xFFFFFFFF, 1, matrix, buffers, light, seeThrough);
        if (hearing) waveform(levels, matrix, background(buffers, seeThrough), card.iconX() + 1, top + 3, light);
        else if (card.provider() != null) icon(matrix, buffers, card.provider(), card.iconX(), top - 1, light);
        if (card.scripted()) {
            var out = background(buffers, seeThrough);
            int markX = card.iconX() + card.icon(), rgb = 0xFF000000 | card.color();
            AgentAvatars.scriptMark(System.currentTimeMillis(), (px, py) -> quad(matrix, out, markX + px, top + py, markX + px + 1, top + py + 1, 0, rgb, light));
        }
        if (card.titled())
            text(card.title(), card.titleX(), top + TITLE_Y, 0xFF000000 | card.color(), TITLE_SCALE, matrix, buffers, light, seeThrough);
    }

    private static VertexConsumer background(MultiBufferSource buffers, boolean seeThrough) {
        return buffers.getBuffer(seeThrough ? RenderType.textBackgroundSeeThrough() : RenderType.textBackground());
    }

    /**
     * A card's text measured and shortened once rather than every frame. Its top row is the agent's name and provider icon,
     * centered together, then the idle script's mark while it runs; while it hears you or talks, a voice takes the icon's place.
     */
    record Card(String name, float nameX, ResourceLocation provider, int icon, int iconX, boolean scripted, int color,
                boolean titled, String title, float titleX, int left, int top, int width) {
        private static final int ICON = 13, SCRIPT = 11;

        static Card of(NameTag agent, boolean hearing) {
            var font = Minecraft.getInstance().font;
            String name = agent.name().replace('\n', ' '), title = agent.title().replace('\n', ' ');
            var provider = ProviderIcon.textureFor(agent.providerId());
            int icon = provider == null && !hearing ? 0 : ICON, script = agent.scripted() ? SCRIPT : 0;
            int width = Math.min(MAX_WIDTH, Math.max(font.width(name) + icon + script, (int)Math.ceil(font.width(title) * TITLE_SCALE)));
            // The card's bottom edge stays where the vanilla badge sits.
            boolean titled = !title.isBlank();
            int top = titled ? -TITLE_Y : 0, left = -width / 2;
            String shown = AgentCard.ellipsis(name, width - icon - script);
            float nameX = left + (width - font.width(shown) - icon - script) / 2F;
            String shownTitle = titled ? AgentCard.ellipsis(title, (int)(width / TITLE_SCALE)) : "";
            return new Card(shown, nameX, provider, icon, (int)(nameX + font.width(shown) + 4), agent.scripted(), ProjectColor.rgb(agent.projectColor()),
                titled, shownTitle, -font.width(shownTitle) * TITLE_SCALE / 2, left, top, width);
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
