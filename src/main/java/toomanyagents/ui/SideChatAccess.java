package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;

/**
 * An agent as its side chat shows it: BB's hidden fork of the agent's conversation, with the agent's name and
 * provider. Conversation operations act on the fork; everything else is the agent's own.
 */
final class SideChatAccess implements AgentUiAccess {
    private final AgentUiAccess agent;
    private final String agentId, threadId;
    private JsonObject view = new JsonObject();
    private String error = "";
    private boolean loading;
    private long nextView;

    SideChatAccess(AgentUiAccess agent, String agentId, String threadId) {
        this.agent = agent;
        this.agentId = agentId;
        this.threadId = threadId;
    }

    private CompletableFuture<JsonElement> fork(String op, JsonObject arguments) { return agent.sideChat(agentId, threadId, op, arguments); }

    private CompletableFuture<JsonElement> fork(String op, String key, JsonElement value) {
        var arguments = new JsonObject();
        arguments.add(key, value);
        return fork(op, arguments);
    }

    private CompletableFuture<JsonElement> fork(String op, String key, String value) {
        var arguments = new JsonObject();
        arguments.addProperty(key, value);
        return fork(op, arguments);
    }

    private CompletableFuture<JsonElement> queued(String op, String messageId) { return fork(op, "messageId", messageId); }

    /** Sends a message from the side chat to the agent's own conversation, as BB's "Send to main chat" does. */
    CompletableFuture<Void> sendToMain(String text) { return fork("sidechat.toMain", "text", text).thenApply(done -> null); }

    // The fork's status, queue and requests, polled as the agent's own are while its chat is open.
    private void refresh() {
        long now = System.currentTimeMillis();
        if (loading || now < nextView) return;
        loading = true;
        nextView = now + 750;
        fork("sidechat.view", new JsonObject()).whenComplete((result, failure) -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
            loading = false;
            if (failure != null) { error = Errors.sentence(failure); nextView = System.currentTimeMillis() + 2000; return; }
            error = "";
            view = result.getAsJsonObject();
        }));
    }

    @Override public JsonObject snapshot(String id) {
        refresh();
        var state = agent.snapshot(id);
        // The fork works in no world, so it never has the player's view, a body's action or an inventory.
        for (String key : new String[]{"action", "speech", "environment", "stationId"}) state.remove(key);
        state.addProperty("minecraftAccess", false);
        state.addProperty("taskTitle", "Side chat");
        if (view.isEmpty() || AgentModels.text(state, "status").equals("disconnected")) {
            state.addProperty("threadId", view.isEmpty() ? "" : threadId);
            if (view.isEmpty() && !AgentModels.text(state, "status").equals("disconnected")) state.addProperty("status", "idle");
            state.add("interactions", new JsonArray());
            state.add("queuedMessages", new JsonArray());
            if (!error.isBlank()) state.addProperty("error", error);
            return state;
        }
        // Shared, not copied: the view is replaced whole, and no reader changes it.
        for (var entry : view.entrySet()) state.add(entry.getKey(), entry.getValue());
        return state;
    }

    @Override public CompletableFuture<Void> send(String id, JsonObject message) { return fork("agent.message", "message", message).thenApply(done -> null); }
    @Override public CompletableFuture<Void> steerQueued(String id, String messageId) { return queued("agent.queue.steer", messageId).thenApply(done -> null); }
    @Override public CompletableFuture<Void> retry(String id, String turnRequestId) { return fork("agent.retry", "turnRequestId", turnRequestId).thenApply(done -> null); }
    @Override public CompletableFuture<Void> cancelQueued(String id, String messageId) { return queued("agent.queue.cancel", messageId).thenApply(done -> null); }
    @Override public CompletableFuture<JsonObject> holdQueued(String id, String messageId) { return queued("agent.queue.hold", messageId).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<Void> releaseQueued(String id, String messageId) { return queued("agent.queue.release", messageId).thenApply(done -> null); }
    @Override public CompletableFuture<JsonObject> updateQueued(String id, String messageId, long expectedUpdatedAt, JsonArray input) {
        var arguments = new JsonObject();
        arguments.addProperty("messageId", messageId);
        arguments.addProperty("expectedUpdatedAt", expectedUpdatedAt);
        arguments.add("input", input);
        return fork("agent.queue.update", arguments).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> transcript(String id, JsonObject query) { return fork("timeline", "query", query).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> chatAsset(String id, String kind, String source, int pixels) {
        var arguments = new JsonObject();
        arguments.addProperty("kind", kind);
        arguments.addProperty("source", source);
        arguments.addProperty("pixels", pixels);
        return fork("chat.asset", arguments).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> locateChatLink(String id, String target) { return fork("chat.locate", "target", target).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> timelineTurnSummaryDetails(String id, JsonObject query) {
        return fork("timeline.summary", "query", query).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<Void> interrupt(String id) { return fork("agent.stop", new JsonObject()).thenApply(done -> null); }
    @Override public CompletableFuture<Void> respond(String id, String requestId, JsonObject resolution) {
        var arguments = new JsonObject();
        arguments.addProperty("interactionId", requestId);
        arguments.add("resolution", resolution);
        return fork("interaction.resolve", arguments).thenApply(done -> null);
    }
    @Override public CompletableFuture<Void> submitForm(String id, String requestId, JsonObject value) {
        var arguments = new JsonObject();
        arguments.addProperty("interactionId", requestId);
        arguments.add("value", value);
        return fork("interaction.respond", arguments).thenApply(done -> null);
    }
    @Override public CompletableFuture<Void> cancelForm(String id, String requestId) { return fork("interaction.cancel", "interactionId", requestId).thenApply(done -> null); }
    @Override public CompletableFuture<JsonObject> composer(String id, String op, JsonObject arguments) { return fork(op, arguments).thenApply(JsonElement::getAsJsonObject); }

    // A hidden fork has no unread state, body or archive of its own.
    @Override public void markRead(String id, long replyVersion) {}
    @Override public CompletableFuture<Void> markUnread(String id) { return CompletableFuture.completedFuture(null); }
    @Override public CompletableFuture<Void> checkBody(String id) { return CompletableFuture.completedFuture(null); }
    @Override public CompletableFuture<Void> updateSettings(String id, JsonObject settings) { return unsupported(); }
    @Override public CompletableFuture<JsonObject> undo(String id) { return unsupported(); }
    @Override public CompletableFuture<Void> remove(String id, boolean archiveThread) { return unsupported(); }
    @Override public CompletableFuture<Void> archiveConversation(String id, boolean archived) { return unsupported(); }
    @Override public CompletableFuture<JsonObject> createSideChat(String id, String anchorText, long sourceSeqEnd) { return unsupported(); }
    @Override public CompletableFuture<Void> agentOptions(String id, JsonObject sessionOptions) { return unsupported(); }
    @Override public CompletableFuture<Void> rememberAgentOptions(String providerId, JsonObject sessionOptions) { return unsupported(); }
    @Override public CompletableFuture<JsonElement> sideChat(String id, String sideChatId, String op, JsonObject arguments) { return unsupported(); }
    private static <T> CompletableFuture<T> unsupported() { return CompletableFuture.failedFuture(new UnsupportedOperationException("Not in a side chat")); }

    @Override public CompletableFuture<JsonObject> catalog() { return agent.catalog(); }
    @Override public CompletableFuture<JsonObject> catalog(String providerId) { return agent.catalog(providerId); }
    @Override public CompletableFuture<String> look(String mob, String agentId, BlockPos at) { return agent.look(mob, agentId, at); }
    @Override public CompletableFuture<JsonObject> discoveredCatalog(String providerId) { return agent.discoveredCatalog(providerId); }
    @Override public CompletableFuture<JsonObject> searchAgents(String query) { return agent.searchAgents(query); }
    @Override public CompletableFuture<JsonObject> searchSessions(String query, int limit, boolean fresh) { return agent.searchSessions(query, limit, fresh); }
    @Override public CompletableFuture<JsonObject> openSession(JsonObject session) { return agent.openSession(session); }
    @Override public CompletableFuture<JsonObject> catalog(String providerId, String environmentId, String hostId) { return agent.catalog(providerId, environmentId, hostId); }
    @Override public CompletableFuture<JsonObject> usage(String hostId, String providerId) { return agent.usage(hostId, providerId); }
    @Override public CompletableFuture<Integer> finishedTurns(int enough) { return agent.finishedTurns(enough); }
    @Override public CompletableFuture<JsonObject> machines() { return agent.machines(); }
    @Override public CompletableFuture<JsonObject> updates() { return agent.updates(); }
    @Override public CompletableFuture<JsonObject> backendConfig() { return agent.backendConfig(); }
    @Override public CompletableFuture<?> setSteerOnEnter(boolean steer) { return agent.setSteerOnEnter(steer); }
    @Override public java.nio.file.Path worldWorkspace() { return agent.worldWorkspace(); }
    @Override public CompletableFuture<JsonObject> projectExecutionOptions(String projectId) { return agent.projectExecutionOptions(projectId); }
    @Override public JsonObject projects() { return agent.projects(); }
    @Override public String otherPlayers() { return agent.otherPlayers(); }
    @Override public void setOtherPlayers(String level) { agent.setOtherPlayers(level); }
    @Override public CompletableFuture<JsonObject> projectCreationOptions(String projectId) { return agent.projectCreationOptions(projectId); }
    @Override public CompletableFuture<JsonObject> projectCommand(JsonObject request) { return agent.projectCommand(request); }
    @Override public CompletableFuture<JsonObject> blockAction(JsonObject request) { return agent.blockAction(request); }
    @Override public CompletableFuture<JsonObject> terminalFolder(String terminalId) { return agent.terminalFolder(terminalId); }
    @Override public CompletableFuture<String> spawn(JsonObject settings) { return agent.spawn(settings); }
    @Override public JsonArray list() { return agent.list(); }
    @Override public JsonArray worldAgents() { return agent.worldAgents(); }
    @Override public CompletableFuture<JsonObject> inventory(String id) { return agent.inventory(id); }
    @Override public CompletableFuture<Void> openInventory(String id) { return agent.openInventory(id); }
    @Override public CompletableFuture<JsonObject> diagram(String source, int pixels) { return agent.diagram(source, pixels); }
}
