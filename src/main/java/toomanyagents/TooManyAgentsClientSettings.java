package toomanyagents;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import net.neoforged.fml.loading.FMLPaths;

/** Display preferences belong to this installation, separately from worlds and BB conversations. */
public final class TooManyAgentsClientSettings {
    public static final int MAX_PANEL_SCALE_STEP = 4;
    private static TooManyAgentsClientSettings instance;
    private final Path path = FMLPaths.CONFIGDIR.get().resolve("too-many-agents-client.json");
    private boolean notificationSound;
    private volatile boolean showAgentCommunication = true;
    private volatile int agentWorkingDistance = 48;
    private boolean sidebarCollapsed, detailsCollapsed;
    // In the sidebar's and the chat's own units, so both follow their scales.
    private int sidebarWidth = 170, detailsWidth = 168;
    // How many steps below the game's GUI scale the panels draw; faces draw one step larger.
    private int panelScaleStep = 1;
    private boolean agentFaces = true, inventoryAgents = true;
    private boolean sortByStatus;
    private String spawnProject = "";
    private JsonObject behaviors = new JsonObject();
    // Project ID to when you last messaged, answered or spawned an agent there, in epoch milliseconds.
    private JsonObject projectsUsed = new JsonObject();
    private String worldBehavior = "stand", worldMode = "survival";
    private String error = "";

    public static TooManyAgentsClientSettings get() {
        if (instance == null) instance = new TooManyAgentsClientSettings();
        return instance;
    }

    private TooManyAgentsClientSettings() {
        if (!Files.exists(path)) return;
        try (var reader = Files.newBufferedReader(path)) {
            var json = JsonParser.parseReader(reader).getAsJsonObject();
            if (json.has("notificationSound")) notificationSound = json.get("notificationSound").getAsBoolean();
            if (json.has("showAgentCommunication")) showAgentCommunication = json.get("showAgentCommunication").getAsBoolean();
            if (json.has("sidebarCollapsed")) sidebarCollapsed = json.get("sidebarCollapsed").getAsBoolean();
            if (json.has("detailsCollapsed")) detailsCollapsed = json.get("detailsCollapsed").getAsBoolean();
            if (json.has("sidebarWidth")) sidebarWidth = json.get("sidebarWidth").getAsInt();
            if (json.has("detailsWidth")) detailsWidth = json.get("detailsWidth").getAsInt();
            if (json.has("panelScaleStep")) panelScaleStep = Math.clamp(json.get("panelScaleStep").getAsInt(), 0, MAX_PANEL_SCALE_STEP);
            if (json.has("agentFaces")) agentFaces = json.get("agentFaces").getAsBoolean();
            if (json.has("inventoryAgents")) inventoryAgents = json.get("inventoryAgents").getAsBoolean();
            if (json.has("sortByStatus")) sortByStatus = json.get("sortByStatus").getAsBoolean();
            if (json.has("spawnProject")) spawnProject = json.get("spawnProject").getAsString();
            if (json.get("behaviors") instanceof JsonObject saved) behaviors = saved;
            if (json.get("projectsUsed") instanceof JsonObject saved) projectsUsed = saved;
            if (json.has("worldBehavior")) worldBehavior = json.get("worldBehavior").getAsString();
            if (json.has("worldMode")) worldMode = json.get("worldMode").getAsString();
            if (json.has("agentWorkingDistance")) agentWorkingDistance = Math.clamp(json.get("agentWorkingDistance").getAsInt(), 16, 96);
        } catch (Exception failure) {
            error = "Could not read display settings. Changes will replace the unreadable file.";
        }
    }

    public boolean notificationSound() { return notificationSound; }
    public int agentWorkingDistance() { return agentWorkingDistance; }
    public void setAgentWorkingDistance(int blocks) { agentWorkingDistance = Math.clamp(blocks, 16, 96); save(); }
    public boolean showAgentCommunication() { return showAgentCommunication; }
    public void setShowAgentCommunication(boolean enabled) { showAgentCommunication = enabled; save(); }
    public boolean sidebarCollapsed() { return sidebarCollapsed; }
    public void setSidebarCollapsed(boolean collapsed) { sidebarCollapsed = collapsed; save(); }
    public boolean detailsCollapsed() { return detailsCollapsed; }
    public void setDetailsCollapsed(boolean collapsed) { detailsCollapsed = collapsed; save(); }
    public int sidebarWidth() { return sidebarWidth; }
    public void setSidebarWidth(int width) { sidebarWidth = width; save(); }
    public int detailsWidth() { return detailsWidth; }
    public void setDetailsWidth(int width) { detailsWidth = width; save(); }
    public int panelScaleStep() { return panelScaleStep; }
    public void setPanelScaleStep(int steps) { panelScaleStep = Math.clamp(steps, 0, MAX_PANEL_SCALE_STEP); save(); }
    public boolean agentFaces() { return agentFaces; }
    public void setAgentFaces(boolean shown) { agentFaces = shown; save(); }
    public boolean inventoryAgents() { return inventoryAgents; }
    public void setInventoryAgents(boolean shown) { inventoryAgents = shown; save(); }
    /** The sidebar and the face strip sort by status instead of project. */
    public boolean sortByStatus() { return sortByStatus; }
    public void setSortByStatus(boolean status) { sortByStatus = status; save(); }
    /** The project of the last agent spawned with the quick key + right-click, where the next one starts. */
    public String spawnProject() { return spawnProject; }
    public void setSpawnProject(String projectId) { spawnProject = projectId; save(); }
    /** When you last did something in a project, or 0; projects sort by it. */
    public synchronized long projectUsed(String projectId) {
        return projectsUsed.get(projectId) instanceof com.google.gson.JsonPrimitive time && time.isNumber() ? time.getAsLong() : 0;
    }
    public synchronized void useProject(String projectId) {
        if (projectId.isBlank()) return;
        projectsUsed.addProperty(projectId, System.currentTimeMillis());
        save();
    }
    /** What new agents do in each state, per state; a missing state means standing still. */
    public JsonObject behaviors() { return behaviors.deepCopy(); }
    public void setBehaviors(JsonObject value) { behaviors = value.deepCopy(); save(); }
    /** What new world agents do, and their game mode. */
    public String worldBehavior() { return worldBehavior; }
    public void setWorldBehavior(String value) { worldBehavior = value; save(); }
    public String worldMode() { return worldMode; }
    public void setWorldMode(String value) { worldMode = value; save(); }
    /** Spawn defaults for a new agent; the plugin keeps only the kind that fits its project. */
    public void addSpawnDefaults(JsonObject request) {
        if (!request.has("behaviors") && !behaviors.isEmpty()) request.add("behaviors", behaviors.deepCopy());
        if (!request.has("behavior")) request.addProperty("behavior", worldBehavior);
        if (!request.has("mode")) request.addProperty("mode", worldMode);
    }
    public String error() { return error; }
    public void setNotificationSound(boolean enabled) { notificationSound = enabled; save(); }

    public JsonObject snapshot() {
        var result = new JsonObject();
        result.addProperty("notificationSound", notificationSound);
        result.addProperty("agentWorkingDistance", agentWorkingDistance);
        result.addProperty("showAgentCommunication", showAgentCommunication);
        result.addProperty("sidebarCollapsed", sidebarCollapsed);
        result.addProperty("detailsCollapsed", detailsCollapsed);
        result.addProperty("sidebarWidth", sidebarWidth);
        result.addProperty("detailsWidth", detailsWidth);
        result.addProperty("panelScaleStep", panelScaleStep);
        result.addProperty("agentFaces", agentFaces);
        result.addProperty("inventoryAgents", inventoryAgents);
        result.addProperty("sortByStatus", sortByStatus);
        result.addProperty("spawnProject", spawnProject);
        result.add("behaviors", behaviors.deepCopy());
        result.addProperty("worldBehavior", worldBehavior);
        result.addProperty("worldMode", worldMode);
        result.addProperty("error", error);
        return result;
    }

    private void save() {
        try {
            Files.createDirectories(path.getParent());
            var json = new JsonObject();
            json.addProperty("notificationSound", notificationSound);
            json.addProperty("agentWorkingDistance", agentWorkingDistance);
            json.addProperty("showAgentCommunication", showAgentCommunication);
            json.addProperty("sidebarCollapsed", sidebarCollapsed);
            json.addProperty("detailsCollapsed", detailsCollapsed);
            json.addProperty("sidebarWidth", sidebarWidth);
            json.addProperty("detailsWidth", detailsWidth);
            json.addProperty("panelScaleStep", panelScaleStep);
            json.addProperty("agentFaces", agentFaces);
            json.addProperty("inventoryAgents", inventoryAgents);
            json.addProperty("sortByStatus", sortByStatus);
            json.addProperty("spawnProject", spawnProject);
            json.add("behaviors", behaviors);
            json.add("projectsUsed", projectsUsed);
            json.addProperty("worldBehavior", worldBehavior);
            json.addProperty("worldMode", worldMode);
            var temporary = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(temporary, new GsonBuilder().setPrettyPrinting().create().toJson(json) + "\n");
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
            error = "";
        } catch (IOException failure) {
            error = "Changed for now, but could not save settings: " + failure.getMessage();
        }
    }
}
