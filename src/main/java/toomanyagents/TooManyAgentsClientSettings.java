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
    private static TooManyAgentsClientSettings instance;
    private final Path path = FMLPaths.CONFIGDIR.get().resolve("too-many-agents-client.json");
    private boolean notificationSound;
    private volatile boolean showAgentCommunication = true;
    private volatile int agentWorkingDistance = 48;
    private boolean sidebarCollapsed;
    private boolean agentFaces = true;
    private boolean sortByStatus;
    private String spawnProject = "";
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
            if (json.has("agentFaces")) agentFaces = json.get("agentFaces").getAsBoolean();
            if (json.has("sortByStatus")) sortByStatus = json.get("sortByStatus").getAsBoolean();
            if (json.has("spawnProject")) spawnProject = json.get("spawnProject").getAsString();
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
    public boolean agentFaces() { return agentFaces; }
    public void setAgentFaces(boolean shown) { agentFaces = shown; save(); }
    /** The sidebar and the face strip sort by status instead of project. */
    public boolean sortByStatus() { return sortByStatus; }
    public void setSortByStatus(boolean status) { sortByStatus = status; save(); }
    /** The project of the last agent spawned with the quick key + right-click, where the next one starts. */
    public String spawnProject() { return spawnProject; }
    public void setSpawnProject(String projectId) { spawnProject = projectId; save(); }
    public String error() { return error; }
    public void setNotificationSound(boolean enabled) { notificationSound = enabled; save(); }

    public JsonObject snapshot() {
        var result = new JsonObject();
        result.addProperty("notificationSound", notificationSound);
        result.addProperty("agentWorkingDistance", agentWorkingDistance);
        result.addProperty("showAgentCommunication", showAgentCommunication);
        result.addProperty("sidebarCollapsed", sidebarCollapsed);
        result.addProperty("agentFaces", agentFaces);
        result.addProperty("sortByStatus", sortByStatus);
        result.addProperty("spawnProject", spawnProject);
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
            json.addProperty("agentFaces", agentFaces);
            json.addProperty("sortByStatus", sortByStatus);
            json.addProperty("spawnProject", spawnProject);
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
