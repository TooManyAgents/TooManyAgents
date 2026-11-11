package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;

import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

import toomanyagents.GameAccess.Body;
import toomanyagents.GameAccess.Operation;
import toomanyagents.GameAccess.Respawn;
import toomanyagents.GameAccess.SpawnPoint;
import toomanyagents.screens.ScreenTools;

/** The world as an owner's agent service reaches it, acting for that owner. GameAccess.as gives the in-process one. */
interface World {
    interface Scope { int pendingCount(); void close(String reason); }

    boolean isPaused();
    Scope newToolScope(String expectedSession);
    default CompletableFuture<JsonObject> callInTurn(Scope scope, Body body, Operation operation, JsonObject args) {
        return callInTurn(scope, body, operation, args, Long.MAX_VALUE);
    }
    default CompletableFuture<JsonObject> callInTurn(Scope scope, Body body, Operation operation, JsonObject args, long expiresAt) {
        return callInTurn(scope, body, operation, args, expiresAt, null);
    }
    CompletableFuture<JsonObject> callInTurn(Scope scope, Body body, Operation operation, JsonObject args, long expiresAt, ScriptStream stream);
    CompletableFuture<JsonObject> call(Body body, String expectedSession, Operation operation, JsonObject args);
    CompletableFuture<JsonObject> screen(Scope scope, ScreenTools.Caller caller, String tool, JsonObject args, long expiresAt);
    void releaseScreenLeases(String thread, String expectedSession);
    default void requestActionStop(Body body, String expectedSession) { requestActionStop(body, expectedSession, null); }
    void requestActionStop(Body body, String expectedSession, String scriptId);
    JsonObject cached(Body body);
    /** How many of the agent's turns can be undone. */
    int undoable(String agentId);
    /** Whether this is another player's world, joined: its records are kept apart from those of the player's own worlds. */
    default boolean joined() { return false; }
    /** A joined world's proof of its host, which keys this player's records for it; blank for the player's own worlds. */
    default String hostSecret() { return ""; }
    JsonObject position(Body body);
    JsonObject settings(Body body);
    JsonObject worldInfo();
    String stationId(String agentId);
    String currentWorldId();
    boolean belongsToCurrentWorld(Body body);
    void stationProjects(String instanceId, JsonArray rows);
    CompletableFuture<JsonObject> worldMetadata(String expectedSession, long expiresAt);
    CompletableFuture<Void> releaseStation(String agentId, String expectedSession);
    CompletableFuture<Void> releaseArchivedStation(String agentId, String expectedSession);
    CompletableFuture<JsonObject> undo(String agentId, String expectedSession);
    CompletableFuture<Void> projectRemoved(String projectId, String expectedSession);
    CompletableFuture<JsonObject> blockUi(JsonObject request, String session);
    CompletableFuture<JsonObject> configureStation(String idOrName, JsonObject fields, String expectedSession, long expiresAt);
    CompletableFuture<JsonObject> worldCommand(JsonObject request, String expectedSession);
    CompletableFuture<Void> openInventory(Body ref, String expectedSession, String agentId, String name);
    CompletableFuture<JsonObject> inventory(Body ref, String expectedSession);
    CompletableFuture<Body> updateSettings(Body initialRef, String expectedSession, JsonObject settings);
    CompletableFuture<JsonArray> bodies();
    CompletableFuture<Body> spawn(String name, String entityType, String agentId, BlockPos target, String expectedSession, long expiresAt,
                                  BiConsumer<Body, SpawnPoint> remember);
    CompletableFuture<Body> spawnNear(String name, String entityType, String agentId, Body parent, BlockPos target,
                                      String expectedSession, Scope callerScope, long expiresAt, BiConsumer<Body, SpawnPoint> remember);
    CompletableFuture<Body> spawnAtStation(String name, String entityType, String fallbackType, String agentId, String projectId,
                                           String stationId, String expectedSession, Scope callerScope, long expiresAt, BiConsumer<Body, SpawnPoint> remember);
    /** The body the agent has now: its lost one again, or a fresh one the host chose when it no longer records the old. */
    CompletableFuture<Body> recoverBody(Body ref, String agentId, JsonObject settings, String expectedSession);
    CompletableFuture<Respawn> respawnBody(Body ref, String agentId, JsonObject settings, String expectedSession);
    /** Drops what the body carries and keeps the rest of it in the world's data, until unarchiveBody. */
    CompletableFuture<Void> archiveBody(Body ref, String session);
    /**
     * As recoverBody, for an archived agent: its archived body back as it was. saved is the body as an older version kept
     * it on this computer, blank for none; only the world this game runs takes it, since nothing vouches for it elsewhere.
     */
    CompletableFuture<Body> unarchiveBody(Body ref, String agentId, JsonObject settings, String saved, String session);
    CompletableFuture<Void> removeAgent(Body ref, String expectedSession, String agentId, boolean knownRemoved);
    CompletableFuture<Void> announceCommunication(Body sender, Body recipient, String session, String summary);
    CompletableFuture<Boolean> tell(String body, String text, String expectedSession);
    void forgetDimension(Body previous);
}
