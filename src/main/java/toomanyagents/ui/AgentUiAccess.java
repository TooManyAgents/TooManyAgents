package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;

/** Client UI access to serialized agent state; implementations own all game-thread scheduling. */
public interface AgentUiAccess {
    /**
     * An agent's task line. While BB holds a turn it can't start, such as at a concurrency limit, it names
     * what the turn waits for: the cause alone ("concurrency-limit" of "concurrency-limit: 10 of 10 running ...").
     */
    static String task(JsonObject view) {
        String held = view.has("heldBy") && view.get("heldBy").isJsonPrimitive() ? view.get("heldBy").getAsString() : "";
        if (!held.isBlank()) return "Waiting - " + held.split(": ", 2)[0];
        return view.has("taskTitle") && view.get("taskTitle").isJsonPrimitive() ? view.get("taskTitle").getAsString() : "";
    }

    CompletableFuture<JsonObject> catalog();
    CompletableFuture<JsonObject> catalog(String providerId);
    /** A provider's catalog once BB has looked up the reasoning levels of models it lists as unknown, which can take seconds. */
    CompletableFuture<JsonObject> discoveredCatalog(String providerId);
    /** A thread's catalog by its environment, else a draft's by the machine it will run on: only providers installed there are available. */
    CompletableFuture<JsonObject> catalog(String providerId, String environmentId, String hostId);
    /** Provider usage limits on a machine, this computer when blank. */
    /** One provider's limits on a machine, or every provider's when providerId is blank. */
    CompletableFuture<JsonObject> usage(String hostId, String providerId);
    /** How many turns you asked your agents for finished, counting no further than {@code enough}. */
    CompletableFuture<Integer> finishedTurns(int enough);
    /** BB's machines, each with its installed {@code providers}. */
    CompletableFuture<JsonObject> machines();
    /** Whether BB has an update, {@code bb}, ids of provider CLIs with an update, {@code providers}, and BB's updates page, {@code url}. */
    CompletableFuture<JsonObject> updates();
    CompletableFuture<JsonObject> backendConfig();
    /** BB's own setting, shared with the BB app: a message to a working agent steers it, or queues behind its turn. */
    CompletableFuture<?> setSteerOnEnter(boolean steer);
    /** The folder world agents share on this computer; null until a world loads. */
    java.nio.file.Path worldWorkspace();
    CompletableFuture<JsonObject> projectExecutionOptions(String projectId);
    JsonObject projects();
    /** What your agents take from every other player in this world: a Listen id; null until this world's records are loaded. */
    String otherPlayers();
    void setOtherPlayers(String level);
    CompletableFuture<JsonObject> projectCreationOptions(String projectId);
    /** BB's composer suggestions: {@code composer.commands} or {@code composer.mentions}. A draft has no agent id. */
    CompletableFuture<JsonObject> composer(String agentId, String op, JsonObject arguments);
    CompletableFuture<JsonObject> projectCommand(JsonObject request);
    /** What conversations say with every word of a query, by thread id: {@code said}, blank where only the title has them. */
    CompletableFuture<JsonObject> searchAgents(String query);
    /** Sessions a new agent can continue, the newest first: {@code sessions}, {@code more} and the providers that {@code failed}. Fresh looks for new ones. */
    CompletableFuture<JsonObject> searchSessions(String query, int limit, boolean fresh);
    /** The settings of a new agent that continues a session. */
    CompletableFuture<JsonObject> openSession(JsonObject session);
    CompletableFuture<JsonObject> blockAction(JsonObject request);
    /** A local terminal's starting folder, {@code cwd}. */
    CompletableFuture<JsonObject> terminalFolder(String terminalId);
    CompletableFuture<String> spawn(JsonObject settings);
    /** How a new agent's body of this mob would look standing at a spot, as saved data; "" when unknown. */
    CompletableFuture<String> look(String mob, String agentId, BlockPos at);
    /** Every agent, as of this client tick. Every caller shares the rows: read them, never change them. */
    JsonArray list();
    /** This world's embodied agents, as of this client tick, shared like {@link #list()}. */
    JsonArray worldAgents();
    CompletableFuture<JsonObject> inventory(String agentId);
    CompletableFuture<Void> openInventory(String agentId);
    void markRead(String agentId, long replyVersion);
    CompletableFuture<Void> markUnread(String agentId);
    CompletableFuture<Void> updateSettings(String agentId, JsonObject settings);
    /** {@code text}, and optionally {@code model}, {@code reasoningLevel}, {@code serviceTier}, {@code permissionMode}, {@code delivery}, {@code images}. */
    CompletableFuture<Void> send(String agentId, JsonObject message);
    CompletableFuture<Void> steerQueued(String agentId, String messageId);
    /** Sends the failed turn again, as BB's Resend or Continue. */
    CompletableFuture<Void> retry(String agentId, String turnRequestId);
    CompletableFuture<Void> cancelQueued(String agentId, String messageId);
    /** Keeps a queued message, and those behind it, from sending while it is edited. Replies with {@code leaseMs}. */
    CompletableFuture<JsonObject> holdQueued(String agentId, String messageId);
    CompletableFuture<Void> releaseQueued(String agentId, String messageId);
    /** Replaces a queued message's input, unless it changed since {@code expectedUpdatedAt}. Saving releases its hold. */
    CompletableFuture<JsonObject> updateQueued(String agentId, String messageId, long expectedUpdatedAt, JsonArray input);
    JsonObject snapshot(String agentId);
    CompletableFuture<JsonObject> transcript(String agentId, JsonObject query);
    CompletableFuture<JsonObject> chatAsset(String agentId, String kind, String source, int pixels);
    /** Renders a Mermaid diagram without a conversation. */
    CompletableFuture<JsonObject> diagram(String source, int pixels);
    /** Where a file link in the agent's chat is: {path, machine, line}, with machine blank for this computer. */
    CompletableFuture<JsonObject> locateChatLink(String agentId, String target);
    CompletableFuture<JsonObject> timelineTurnSummaryDetails(String agentId, JsonObject query);
    CompletableFuture<Void> checkBody(String agentId);
    CompletableFuture<Void> interrupt(String agentId);
    /** Sets a started agent's own options, such as Antigravity's Mode, by option id; it takes them at its next turn. */
    CompletableFuture<Void> agentOptions(String agentId, JsonObject sessionOptions);
    /** Remembers options picked for a provider's new agents, as a draft picks them. */
    CompletableFuture<Void> rememberAgentOptions(String providerId, JsonObject sessionOptions);
    /** Puts back the blocks a world agent changed in its latest turn: {undone, left}. */
    CompletableFuture<JsonObject> undo(String agentId);
    CompletableFuture<Void> remove(String agentId, boolean archiveThread);
    CompletableFuture<Void> archiveConversation(String agentId, boolean archived);
    CompletableFuture<Void> respond(String agentId, String requestId, JsonObject resolution);
    /** Answers a plugin's form, such as a Codex question. */
    CompletableFuture<Void> submitForm(String agentId, String requestId, JsonObject value);
    CompletableFuture<Void> cancelForm(String agentId, String requestId);
    /** Forks the agent's conversation into a BB side chat at {@code sourceSeqEnd}, or at its latest turn for -1. Replies with {@code threadId}. */
    CompletableFuture<JsonObject> createSideChat(String agentId, String anchorText, long sourceSeqEnd);
    /** Runs an agent operation on one of its side chats instead of its own conversation. */
    CompletableFuture<JsonElement> sideChat(String agentId, String sideChatId, String op, JsonObject arguments);
}
