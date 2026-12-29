package toomanyagents;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.ui.AgentChatLines;
import toomanyagents.ui.AgentInteractions;
import toomanyagents.ui.AgentNameTags;

/**
 * Replies, questions, approvals and errors from your agents in this world as they arrive: a line in chat that only you see, or
 * the agent's own voice while you talk with it. Other players' agents answer you only under their names.
 */
final class AgentReplies {
    private final Supplier<AgentService> service;
    // What each of your agents last addressed to you, its body here or not, and when you joined: anything that wanted you before then isn't news.
    private final Map<String, String> said = new HashMap<>();
    // Your agents that have stopped with an error.
    private final Set<String> stopped = new HashSet<>();
    private long joined = System.currentTimeMillis();
    // Agents whose next reply answers a mention in chat, and when it was made.
    private static final java.util.Map<String, Long> mentioned = new java.util.concurrent.ConcurrentHashMap<>();
    private final Calls calls;

    AgentReplies(Supplier<AgentService> service, Calls calls) {
        this.service = service;
        this.calls = calls;
        Contained.listen(ClientTickEvent.Post.class, this::tick);
    }

    /** A grey line in this player's chat about their agents. Any thread. */
    static void line(String text) {
        var client = Minecraft.getInstance();
        client.execute(() -> { if (client.player != null) client.gui.hud.getChat().addClientSystemMessage(Component.literal(text).withStyle(ChatFormatting.GRAY)); });
    }

    /** The agent's next reply answers a mention in chat, so it is said in chat, for everyone. Any thread. */
    static void mentioned(String agentId) { mentioned.put(agentId, System.currentTimeMillis()); }

    private void tick(ClientTickEvent.Post event) {
        var agents = service.get();
        if (Minecraft.getInstance().level == null || agents == null) {
            said.clear();
            stopped.clear();
            mentioned.clear();
            AgentChatLines.clear();
            joined = System.currentTimeMillis();
            return;
        }
        var tags = agents.nameTags();
        var bodies = agents.bodies();
        boolean inChat = TooManyAgentsClientSettings.get().repliesInChat();
        for (var entry : tags.entrySet()) {
            String id = bodies.get(entry.getKey());
            if (id == null) continue;
            var tag = entry.getValue();
            var agent = agents.snapshot(id);
            String kind = tag.speechKind();
            boolean addressed = kind.equals("reply") || kind.equals("question") || kind.equals("approval");
            // A request is announced once, whichever of its questions you're on.
            String reply = agent.get("speech") instanceof com.google.gson.JsonObject speech ? JsonState.text(speech, "id") : "";
            String now = addressed ? kind + "\n" + (!tag.interaction().isEmpty() ? tag.interaction() : reply.isEmpty() ? tag.speechText() : reply) : "";
            // Working in between forgets nothing: a reply shown again after a turn that added nothing isn't announced twice.
            String before = addressed ? said.put(id, now) : now;
            if (addressed && !now.equals(before) && wantedSince(agent) >= joined) announce(agents, entry.getKey(), id, tag);
            boolean error = JsonState.text(agent, "status").equals("error");
            if (!error) stopped.remove(id);
            else if (stopped.add(id) && inChat && wantedSince(agent) >= joined)
                AgentChatLines.stopped(new AgentChatLines.Who(id, tag.name(), tag.projectColor(), JsonState.text(agent, "mob"), JsonState.text(agent, "variant")), JsonState.text(agent, "error"));
        }
        AgentChatLines.tick(agents);
    }

    /** When the agent last wanted you: its attention, or a request it's waiting on, which BB doesn't count as attention. */
    private static long wantedSince(com.google.gson.JsonObject agent) {
        var waiting = AgentInteractions.pending(agent);
        return Math.max(JsonState.time(agent, "latestAttentionAt"), waiting == null ? 0 : JsonState.time(waiting, "createdAt"));
    }

    private void announce(AgentService agents, UUID body, String agentId, AgentNameTags.NameTag tag) {
        var settings = TooManyAgentsClientSettings.get();
        String kind = tag.speechKind(), text = tag.speechText();
        Long asked = kind.equals("reply") ? mentioned.remove(agentId) : null;
        boolean talking = calls.aloud(agentId);
        var agent = agents.snapshot(agentId);
        // Asked in chat, answered in chat: the world says it to everyone who hears this agent, you included, even while you talk with it.
        if (asked != null) agents.say(body.toString(), text, System.currentTimeMillis() - asked).exceptionally(failure -> null);
        // Talking with it out loud you hear it instead, if you can hear voices, so your chat is left alone whatever the setting. What needs its buttons still shows.
        else if (settings.repliesInChat() && !(talking && tag.interaction().isEmpty()))
            AgentChatLines.said(agents, new AgentChatLines.Who(agentId, tag.name(), tag.projectColor(), JsonState.text(agent, "mob"), JsonState.text(agent, "variant")), text, tag.speechMore(), tag.interaction());
        // Then the agent's own voice tells you its reply, whole. What it asks, Calls has it say.
        if (talking && kind.equals("reply")) {
            var speech = JsonState.obj(agent, "speech");
            // Heard is read.
            agents.markRead(agentId, 0);
            calls.replied(JsonState.text(speech, "text").isBlank() ? text : JsonState.text(speech, "text"));
        }
    }
}
