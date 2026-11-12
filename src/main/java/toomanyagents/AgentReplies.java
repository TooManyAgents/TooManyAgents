package toomanyagents;

import com.mojang.text2speech.Narrator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.ui.AgentInteractions;
import toomanyagents.ui.OverheadAgentCards;

/**
 * Replies, questions and approvals from your agents in this world as they arrive: a line in chat, and read aloud when you'd want to hear it.
 * Other players' agents answer you only in their speech bubbles.
 * An agent you talked to by voice answers aloud; agents within earshot read out their questions and approvals.
 * Only one agent reads at a time, and talking cuts it off.
 */
final class AgentReplies {
    private static final double EARSHOT = 16;
    // About how fast system voices read, so a card shows talking for about as long as its agent does.
    private static final int CHARS_PER_SECOND = 14;

    private final Supplier<AgentService> service;
    // What each of your agents last addressed to you, its body here or not, and when you joined: anything that wanted you before then isn't news.
    private final Map<String, String> said = new HashMap<>();
    private long joined = System.currentTimeMillis();
    // Agents whose next reply answers a mention in chat, and when it was made.
    private static final java.util.Map<String, Long> mentioned = new java.util.concurrent.ConcurrentHashMap<>();
    // Agents whose next reply answers your voice.
    private final Set<String> spokenTo = new HashSet<>();
    // Minecraft's narrator speaks only when its accessibility option is on, so agents get a voice of their own.
    private Narrator narrator;

    AgentReplies(Supplier<AgentService> service) {
        this.service = service;
        NeoForge.EVENT_BUS.addListener(this::tick);
    }

    /** One of your agents messaged another: "Hazel → Ivy: summary" in your chat. Only this client sees it. Any thread. */
    static void messaged(String from, String to, String summary) {
        var client = Minecraft.getInstance();
        client.execute(() -> {
            if (client.player != null) client.gui.getChat().addMessage(Component.literal(from)
                .append(Component.literal(" → ").withStyle(style -> style.withColor(0xAAAAAA)))
                .append(Component.literal(to))
                .append(Component.literal(": " + summary).withStyle(style -> style.withColor(0xDDDDDD))));
        });
    }

    /** A grey line in this player's chat about their agents. Any thread. */
    static void line(String text) {
        var client = Minecraft.getInstance();
        client.execute(() -> { if (client.player != null) client.gui.getChat().addMessage(Component.literal(text).withStyle(ChatFormatting.GRAY)); });
    }

    /** The agent's next reply answers a mention in chat, so it is said in chat, for everyone. Any thread. */
    static void mentioned(String agentId) { mentioned.put(agentId, System.currentTimeMillis()); }

    /** The agent's next reply answers your voice, so it is read aloud. */
    void spokeTo(String agentId) { spokenTo.add(agentId); }

    /** Stops whoever is reading aloud. */
    void hush() {
        if (narrator != null) narrator.clear();
        OverheadAgentCards.speaking(null, 0);
    }

    private void tick(ClientTickEvent.Post event) {
        var agents = service.get();
        if (Minecraft.getInstance().level == null || agents == null) {
            said.clear();
            spokenTo.clear();
            mentioned.clear();
            joined = System.currentTimeMillis();
            return;
        }
        var tags = agents.nameTags();
        var bodies = agents.bodies();
        for (var entry : tags.entrySet()) {
            String id = bodies.get(entry.getKey());
            if (id == null) continue;
            var tag = entry.getValue();
            String kind = tag.speechKind();
            boolean addressed = kind.equals("reply") || kind.equals("question") || kind.equals("approval");
            // A request is announced once, whichever of its questions you're on.
            String now = addressed ? kind + "\n" + (tag.interaction().isEmpty() ? tag.speechText() : tag.interaction()) : "";
            String before = said.put(id, now);
            if (addressed && !now.equals(before) && wantedSince(agents.snapshot(id)) >= joined) announce(entry.getKey(), id, tag);
        }
    }

    /** When the agent last wanted you: its attention, or a request it's waiting on, which BB doesn't count as attention. */
    private static long wantedSince(com.google.gson.JsonObject agent) {
        var waiting = AgentInteractions.pending(agent);
        return Math.max(time(agent, "latestAttentionAt"), waiting == null ? 0 : time(waiting, "createdAt"));
    }

    private static long time(com.google.gson.JsonObject object, String key) {
        return object.get(key) instanceof com.google.gson.JsonPrimitive time && time.isNumber() ? time.getAsLong() : 0;
    }

    private void announce(UUID body, String agentId, OverheadAgentCards.NameTag tag) {
        var settings = TooManyAgentsClientSettings.get();
        String kind = tag.speechKind(), text = tag.speechText();
        var client = Minecraft.getInstance();
        Long asked = kind.equals("reply") ? mentioned.remove(agentId) : null;
        var agents = service.get();
        // Asked in chat, answered in chat: the world says it to everyone who hears this agent, you included.
        if (asked != null && agents != null) agents.say(body.toString(), text, System.currentTimeMillis() - asked).exceptionally(failure -> null);
        else if (settings.repliesInChat()) {
            // Gold, like the bubbles, when the agent is waiting on you.
            var line = Component.literal(text).withStyle(style -> kind.equals("reply") ? style : style.withColor(ChatFormatting.GOLD));
            // The rest of the message is a click away in the agent's chat.
            if (tag.speechMore()) line.append(Component.literal(" [more]").withStyle(style -> style.withColor(ChatFormatting.GRAY)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/agents open " + agentId))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Open " + tag.name() + "'s chat")))));
            // Only you see it, so it reads as a whisper: "Hazel whispers to you: ...", grey and italic as vanilla's.
            client.gui.getChat().addMessage(Component.translatable("commands.message.display.incoming", ProjectColor.tint(tag.name(), tag.projectColor()), line)
                .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
        }
        boolean answer = kind.equals("reply") && spokenTo.remove(agentId);
        String mode = settings.readAloud();
        if (mode.equals("off")) return;
        // Gold says it in chat; aloud, the agent says it.
        if (kind.equals("approval")) text = "I need your approval. " + text;
        if (answer || nearby(body) && (mode.equals("nearby") || !kind.equals("reply"))) read(body, text);
    }

    private static boolean nearby(UUID body) {
        var client = Minecraft.getInstance();
        for (var entity : client.level.entitiesForRendering())
            if (entity.getUUID().equals(body)) return entity.distanceToSqr(client.player) <= EARSHOT * EARSHOT;
        return false;
    }

    private void read(UUID body, String text) {
        if (narrator == null) narrator = Narrator.getNarrator();
        if (!narrator.active()) return;
        narrator.clear();
        narrator.say(text, true);
        OverheadAgentCards.speaking(body, System.currentTimeMillis() + 1000L * text.length() / CHARS_PER_SECOND + 500);
    }
}
