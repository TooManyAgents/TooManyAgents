package toomanyagents;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import net.neoforged.fml.loading.FMLPaths;

/** Display preferences belong to this installation, separately from worlds and BB conversations. */
public final class TooManyAgentsClientSettings {
    public static final int MAX_PANEL_SCALE_STEP = 4;
    private static TooManyAgentsClientSettings instance;
    // A fresh installation's settings, never read or saved: what each setting resets to.
    private static final TooManyAgentsClientSettings DEFAULTS = new TooManyAgentsClientSettings(null);
    private final Path path;
    private volatile boolean showAgentCommunication = true;
    private boolean sidebarCollapsed, detailsCollapsed;
    // In the sidebar's and the chat's own units, so both follow their scales.
    private int sidebarWidth = 170, detailsWidth = 168;
    // How many steps below the game's GUI scale the panels draw; faces draw one step larger.
    private int panelScaleStep = 1;
    private boolean agentFaces = true, modernChatFont;
    // What shows beside your inventory: "off", "icons" for the agents' faces, or "full" for the sidebar and chat.
    private String inventoryAgents = "icons";
    private boolean sortByStatus;
    // Whether a thread's child threads start folded under it when its first one appears.
    private boolean collapseNewChildThreads = true;
    // Which kinds of block and screen always show their names; the rest show them only while you look at them.
    private boolean stationNames, projectNames, screenNames;
    // Experimental: sharing your screens' pages and sound with nearby players, and seeing theirs. A hosting client's
    // server reads it, so it is volatile.
    private volatile boolean shareScreens;
    // Whether another player's screen shared as a link loads its page here.
    private boolean loadSharedPages = true;
    // How much a live screen of yours sends: "low", "normal" or "high". A hosting client's server reads it too.
    private volatile String shareQuality = "normal";
    // Screens' own volume in percent, under Minecraft's master volume.
    private int screenVolume = 100;
    // How finely pages are painted: "low", "medium" or "high".
    private String screenDetail = "medium";
    // The pen's color for drawing on screens, as #rrggbb; one no longer offered means the first.
    private String penColor = "";
    // Whether the agent hearing your voice glows.
    private boolean listenerGlow = true;
    // How agents' replies, questions and approvals reach you. Read aloud is "off", "spoken" (answers to your voice, and nearby questions) or "nearby".
    private boolean speechBubbles = true, repliesInChat = true, headsInChat = true;
    private String readAloud = "off";
    private JsonObject behaviors = new JsonObject();
    // Mobs a new agent is given one of when nothing else chooses one. A missing list keeps its starting choice.
    private boolean mobsByProvider;
    // Whether spawns may choose only from those mobs.
    private boolean onlySelectedMobs = true;
    // Whether world agents may send scripting API bug reports to the developers.
    private boolean sendBugReports = true;
    // Whether a Survival or Adventure agent whose turn ended is woken to carry on. The plugin reads it.
    private boolean keepAgentsGoing = true;
    // The working distance and undo, as they were kept here for every world before each world had them as gamerules.
    // Null when never set. Kept as written, so each world its own player opens takes them once (giveOldWorldRules).
    private Integer oldWorkingDistance;
    private Boolean oldUndo;
    // The ids of the worlds that took them.
    private JsonArray worldsGivenOldRules = new JsonArray();
    private JsonArray defaultMobs;
    private JsonArray defaultNames;
    private JsonObject providerMobs = new JsonObject();
    // Project ID to when you last messaged, answered or spawned an agent there, in epoch milliseconds.
    private JsonObject projectsUsed = new JsonObject();
    private String worldBehavior = "stand", worldMode = "world";
    private String error = "";

    public static TooManyAgentsClientSettings get() {
        if (instance == null) instance = new TooManyAgentsClientSettings(FMLPaths.CONFIGDIR.get().resolve("too-many-agents-client.json"));
        return instance;
    }

    /** Every setting as a fresh installation has it. Only read it. */
    public static TooManyAgentsClientSettings defaults() { return DEFAULTS; }

    private TooManyAgentsClientSettings(Path path) {
        this.path = path;
        if (path == null || !Files.exists(path)) return;
        try (var reader = Files.newBufferedReader(path)) {
            var json = JsonParser.parseReader(reader).getAsJsonObject();
            // Older settings called mobs "bodies".
            for (var name : new String[][]{{"bodiesByProvider", "mobsByProvider"}, {"onlySelectedBodies", "onlySelectedMobs"}, {"defaultBodies", "defaultMobs"}, {"providerBodies", "providerMobs"}})
                if (json.has(name[0]) && !json.has(name[1])) json.add(name[1], json.remove(name[0]));
            if (json.has("showAgentCommunication")) showAgentCommunication = json.get("showAgentCommunication").getAsBoolean();
            if (json.has("sidebarCollapsed")) sidebarCollapsed = json.get("sidebarCollapsed").getAsBoolean();
            if (json.has("detailsCollapsed")) detailsCollapsed = json.get("detailsCollapsed").getAsBoolean();
            if (json.has("sidebarWidth")) sidebarWidth = json.get("sidebarWidth").getAsInt();
            if (json.has("detailsWidth")) detailsWidth = json.get("detailsWidth").getAsInt();
            if (json.has("panelScaleStep")) panelScaleStep = Math.clamp(json.get("panelScaleStep").getAsInt(), 0, MAX_PANEL_SCALE_STEP);
            if (json.has("agentFaces")) agentFaces = json.get("agentFaces").getAsBoolean();
            // Once on or off: on is the default now, the faces; off stays off.
            if (json.has("inventoryAgents")) inventoryAgents = switch (json.get("inventoryAgents").getAsString()) { case "off", "false" -> "off"; case "full" -> "full"; default -> "icons"; };
            if (json.has("modernChatFont")) modernChatFont = json.get("modernChatFont").getAsBoolean();
            if (json.has("sortByStatus")) sortByStatus = json.get("sortByStatus").getAsBoolean();
            if (json.has("collapseNewChildThreads")) collapseNewChildThreads = json.get("collapseNewChildThreads").getAsBoolean();
            if (json.has("stationNames")) stationNames = json.get("stationNames").getAsBoolean();
            if (json.has("projectNames")) projectNames = json.get("projectNames").getAsBoolean();
            if (json.has("screenNames")) screenNames = json.get("screenNames").getAsBoolean();
            if (json.has("shareScreens")) shareScreens = json.get("shareScreens").getAsBoolean();
            if (json.has("loadSharedPages")) loadSharedPages = json.get("loadSharedPages").getAsBoolean();
            if (json.has("shareQuality")) shareQuality = json.get("shareQuality").getAsString();
            if (json.has("screenVolume")) screenVolume = Math.clamp(json.get("screenVolume").getAsInt(), 0, 100);
            if (json.has("screenDetail")) screenDetail = json.get("screenDetail").getAsString();
            if (json.has("penColor")) penColor = json.get("penColor").getAsString();
            if (json.has("listenerGlow")) listenerGlow = json.get("listenerGlow").getAsBoolean();
            if (json.has("speechBubbles")) speechBubbles = json.get("speechBubbles").getAsBoolean();
            if (json.has("repliesInChat")) repliesInChat = json.get("repliesInChat").getAsBoolean();
            if (json.has("headsInChat")) headsInChat = json.get("headsInChat").getAsBoolean();
            if (json.has("readAloud")) readAloud = json.get("readAloud").getAsString();
            if (json.get("behaviors") instanceof JsonObject saved) behaviors = saved;
            if (json.get("projectsUsed") instanceof JsonObject saved) projectsUsed = saved;
            if (json.has("mobsByProvider")) mobsByProvider = json.get("mobsByProvider").getAsBoolean();
            if (json.has("onlySelectedMobs")) onlySelectedMobs = json.get("onlySelectedMobs").getAsBoolean();
            if (json.has("sendBugReports")) sendBugReports = json.get("sendBugReports").getAsBoolean();
            if (json.has("keepAgentsGoing")) keepAgentsGoing = json.get("keepAgentsGoing").getAsBoolean();
            if (json.get("defaultMobs") instanceof JsonArray saved) defaultMobs = saved;
            if (json.get("defaultNames") instanceof JsonArray saved) defaultNames = saved;
            if (json.get("providerMobs") instanceof JsonObject saved) providerMobs = saved;
            if (json.has("worldBehavior")) worldBehavior = json.get("worldBehavior").getAsString();
            if (json.has("worldMode")) worldMode = json.get("worldMode").getAsString();
            if (json.has("agentWorkingDistance")) oldWorkingDistance = Math.clamp(json.get("agentWorkingDistance").getAsInt(), 16, 96);
            if (json.has("undoAgentEdits")) oldUndo = json.get("undoAgentEdits").getAsBoolean();
            if (json.get("worldsGivenOldRules") instanceof JsonArray saved) worldsGivenOldRules = saved;
        } catch (Exception failure) {
            error = "Could not read display settings. Changes will replace the unreadable file.";
        }
    }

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
    public String inventoryAgents() { return inventoryAgents; }
    public void setInventoryAgents(String shown) { inventoryAgents = shown; save(); }
    /** The chat sets its text in Inter and its code in JetBrains Mono. */
    public boolean modernChatFont() { return modernChatFont; }
    public void setModernChatFont(boolean modern) { modernChatFont = modern; save(); }
    /** The sidebar and the face strip sort by status instead of project. */
    public boolean sortByStatus() { return sortByStatus; }
    public void setSortByStatus(boolean status) { sortByStatus = status; save(); }
    public boolean collapseNewChildThreads() { return collapseNewChildThreads; }
    public void setCollapseNewChildThreads(boolean collapse) { collapseNewChildThreads = collapse; save(); }
    public boolean stationNames() { return stationNames; }
    public void setStationNames(boolean always) { stationNames = always; save(); }
    public boolean projectNames() { return projectNames; }
    public void setProjectNames(boolean always) { projectNames = always; save(); }
    public boolean screenNames() { return screenNames; }
    public void setScreenNames(boolean always) { screenNames = always; save(); }
    public boolean shareScreens() { return shareScreens; }
    public void setShareScreens(boolean share) { shareScreens = share; save(); }
    public boolean loadSharedPages() { return loadSharedPages; }
    public void setLoadSharedPages(boolean load) { loadSharedPages = load; save(); }
    public String shareQuality() { return shareQuality; }
    public void setShareQuality(String quality) { shareQuality = quality; save(); }
    public int screenVolume() { return screenVolume; }
    public void setScreenVolume(int percent) { screenVolume = Math.clamp(percent, 0, 100); save(); }
    public String screenDetail() { return screenDetail; }
    public void setScreenDetail(String detail) { screenDetail = detail; save(); }
    public String penColor() { return penColor; }
    public void setPenColor(String color) { penColor = color; save(); }
    public boolean listenerGlow() { return listenerGlow; }
    public void setListenerGlow(boolean glow) { listenerGlow = glow; save(); }
    public boolean speechBubbles() { return speechBubbles; }
    public void setSpeechBubbles(boolean shown) { speechBubbles = shown; save(); }
    public boolean repliesInChat() { return repliesInChat; }
    public void setRepliesInChat(boolean shown) { repliesInChat = shown; save(); }
    public boolean headsInChat() { return headsInChat; }
    public void setHeadsInChat(boolean shown) { headsInChat = shown; save(); }
    public String readAloud() { return readAloud; }
    public void setReadAloud(String mode) { readAloud = mode; save(); }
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
    public boolean mobsByProvider() { return mobsByProvider; }
    public void setMobsByProvider(boolean byProvider) { mobsByProvider = byProvider; save(); }
    public boolean onlySelectedMobs() { return onlySelectedMobs; }
    public void setOnlySelectedMobs(boolean only) { onlySelectedMobs = only; save(); }
    public boolean sendBugReports() { return sendBugReports; }
    public void setSendBugReports(boolean send) { sendBugReports = send; save(); }
    public boolean keepAgentsGoing() { return keepAgentsGoing; }
    public void setKeepAgentsGoing(boolean keep) { keepAgentsGoing = keep; save(); }
    public synchronized List<String> defaultMobs() { return defaultMobs == null ? StarterAgents.MOBS : strings(defaultMobs); }
    public synchronized void setDefaultMobs(List<String> mobs) { defaultMobs = array(mobs); save(); }
    public synchronized List<String> defaultNames() { return defaultNames == null ? StarterAgents.NAMES : strings(defaultNames); }
    /** Blank and overlong names are dropped; none left means the built-in names. */
    public synchronized void setDefaultNames(List<String> names) {
        var kept = names.stream().map(String::strip).filter(name -> !name.isEmpty() && name.length() <= 80).distinct().toList();
        defaultNames = kept.isEmpty() ? null : array(kept);
        save();
    }
    /** A name for a new agent that nothing else named. */
    public String newName(java.util.Set<String> taken) { return StarterAgents.name(defaultNames(), taken); }
    public synchronized List<String> providerMobs(String providerId) {
        return providerMobs.get(providerId) instanceof JsonArray saved ? strings(saved) : StarterAgents.mobs(providerId);
    }
    public synchronized void setProviderMobs(String providerId, List<String> mobs) { providerMobs.add(providerId, array(mobs)); save(); }
    /** A mob for a new agent that nothing else chose one for. */
    public String fallbackMob(String providerId) {
        return StarterAgents.mob(mobsByProvider && !providerId.isBlank() ? providerMobs(providerId) : defaultMobs());
    }
    /** Every mob the default lists hold; by provider, the union of these providers' lists. */
    public synchronized java.util.Set<String> selectedMobs(java.util.Collection<String> providerIds) {
        if (!mobsByProvider) return new java.util.HashSet<>(defaultMobs());
        var result = new java.util.HashSet<String>();
        for (var id : providerIds) result.addAll(providerMobs(id));
        return result;
    }
    private static List<String> strings(JsonArray values) { var result = new ArrayList<String>(); values.forEach(v -> result.add(v.getAsString())); return result; }
    private static JsonArray array(List<String> values) { var result = new JsonArray(); values.forEach(result::add); return result; }
    /** What new world agents do, and their game mode. */
    public String worldBehavior() { return worldBehavior; }
    public void setWorldBehavior(String value) { worldBehavior = value; save(); }
    /** "world" means the game mode the world itself starts players in. */
    public String worldMode() { return worldMode; }
    /** The mode new world agents get: the chosen default, lowered to what the player's own game mode allows. */
    public String newWorldMode() {
        String mode = worldMode.equals("world") ? JsonState.text(TooManyAgentsClient.worldInfo(), "defaultMode") : worldMode;
        var chosen = mode.isEmpty() ? BodySettings.Mode.SURVIVAL : BodySettings.mode(mode);
        var cap = TooManyAgentsClient.modeCap();
        return chosen.atMost(cap).id;
    }
    public void setWorldMode(String value) { worldMode = value; save(); }
    /** Spawn defaults for a new agent; the plugin keeps only the kind that fits its project. */
    public void addSpawnDefaults(JsonObject request) {
        if (!request.has("behaviors") && !behaviors.isEmpty()) request.add("behaviors", behaviors.deepCopy());
        if (!request.has("behavior")) request.addProperty("behavior", worldBehavior);
        if (!request.has("mode")) request.addProperty("mode", newWorldMode());
    }
    public String error() { return error; }

    public JsonObject snapshot() {
        var result = new JsonObject();
        result.addProperty("showAgentCommunication", showAgentCommunication);
        result.addProperty("sidebarCollapsed", sidebarCollapsed);
        result.addProperty("detailsCollapsed", detailsCollapsed);
        result.addProperty("sidebarWidth", sidebarWidth);
        result.addProperty("detailsWidth", detailsWidth);
        result.addProperty("panelScaleStep", panelScaleStep);
        result.addProperty("agentFaces", agentFaces);
        result.addProperty("inventoryAgents", inventoryAgents);
        result.addProperty("modernChatFont", modernChatFont);
        result.addProperty("sortByStatus", sortByStatus);
        result.addProperty("collapseNewChildThreads", collapseNewChildThreads);
        result.addProperty("stationNames", stationNames);
        result.addProperty("projectNames", projectNames);
        result.addProperty("screenNames", screenNames);
        result.addProperty("shareScreens", shareScreens);
        result.addProperty("loadSharedPages", loadSharedPages);
        result.addProperty("shareQuality", shareQuality);
        result.addProperty("screenVolume", screenVolume);
        result.addProperty("screenDetail", screenDetail);
        result.addProperty("penColor", penColor);
        result.addProperty("listenerGlow", listenerGlow);
        result.addProperty("speechBubbles", speechBubbles);
        result.addProperty("repliesInChat", repliesInChat);
        result.addProperty("headsInChat", headsInChat);
        result.addProperty("readAloud", readAloud);
        result.add("behaviors", behaviors.deepCopy());
        result.addProperty("mobsByProvider", mobsByProvider);
        result.addProperty("onlySelectedMobs", onlySelectedMobs);
        result.addProperty("sendBugReports", sendBugReports);
        result.addProperty("keepAgentsGoing", keepAgentsGoing);
        if (defaultMobs != null) result.add("defaultMobs", defaultMobs.deepCopy());
        if (defaultNames != null) result.add("defaultNames", defaultNames.deepCopy());
        result.add("providerMobs", providerMobs.deepCopy());
        result.addProperty("worldBehavior", worldBehavior);
        result.addProperty("worldMode", worldMode);
        result.addProperty("error", error);
        return result;
    }

    /**
     * Server thread, as a world starts: a world its own player opens takes the working distance and undo they set before
     * these were the world's gamerules, once, for each rule still at its default.
     */
    public synchronized void giveOldWorldRules(net.minecraft.server.MinecraftServer server) {
        int distance = oldWorkingDistance == null ? AgentRules.DEFAULT_WORKING_DISTANCE : oldWorkingDistance;
        boolean undo = oldUndo == null ? AgentRules.DEFAULT_UNDO : oldUndo;
        if (distance == AgentRules.DEFAULT_WORKING_DISTANCE && undo == AgentRules.DEFAULT_UNDO) return;
        var host = toomanyagents.stations.Stations.host(server);
        if (host == null || !host.equals(WorldState.owner(server))) return;
        var world = WorldState.resolvedId(server);
        if (world == null || worldsGivenOldRules.contains(new com.google.gson.JsonPrimitive(world))) return;
        var rules = server.getGameRules();
        if (rules.getInt(AgentRules.WORKING_DISTANCE) == AgentRules.DEFAULT_WORKING_DISTANCE) rules.getRule(AgentRules.WORKING_DISTANCE).set(distance, server);
        if (rules.getBoolean(AgentRules.UNDO) == AgentRules.DEFAULT_UNDO) rules.getRule(AgentRules.UNDO).set(undo, server);
        worldsGivenOldRules.add(world);
        save();
    }

    private synchronized void save() {
        if (path == null) return;
        try {
            Files.createDirectories(path.getParent());
            var json = new JsonObject();
            json.addProperty("showAgentCommunication", showAgentCommunication);
            json.addProperty("sidebarCollapsed", sidebarCollapsed);
            json.addProperty("detailsCollapsed", detailsCollapsed);
            json.addProperty("sidebarWidth", sidebarWidth);
            json.addProperty("detailsWidth", detailsWidth);
            json.addProperty("panelScaleStep", panelScaleStep);
            json.addProperty("agentFaces", agentFaces);
            json.addProperty("inventoryAgents", inventoryAgents);
            json.addProperty("modernChatFont", modernChatFont);
            json.addProperty("sortByStatus", sortByStatus);
            json.addProperty("collapseNewChildThreads", collapseNewChildThreads);
            json.addProperty("stationNames", stationNames);
            json.addProperty("projectNames", projectNames);
            json.addProperty("screenNames", screenNames);
            json.addProperty("shareScreens", shareScreens);
            json.addProperty("loadSharedPages", loadSharedPages);
            json.addProperty("shareQuality", shareQuality);
            json.addProperty("screenVolume", screenVolume);
            json.addProperty("screenDetail", screenDetail);
            json.addProperty("penColor", penColor);
            json.addProperty("listenerGlow", listenerGlow);
            json.addProperty("speechBubbles", speechBubbles);
            json.addProperty("repliesInChat", repliesInChat);
            json.addProperty("headsInChat", headsInChat);
            json.addProperty("readAloud", readAloud);
            json.add("behaviors", behaviors);
            json.add("projectsUsed", projectsUsed);
            json.addProperty("mobsByProvider", mobsByProvider);
            json.addProperty("onlySelectedMobs", onlySelectedMobs);
            json.addProperty("sendBugReports", sendBugReports);
            json.addProperty("keepAgentsGoing", keepAgentsGoing);
            if (defaultMobs != null) json.add("defaultMobs", defaultMobs);
            if (defaultNames != null) json.add("defaultNames", defaultNames);
            json.add("providerMobs", providerMobs);
            json.addProperty("worldBehavior", worldBehavior);
            json.addProperty("worldMode", worldMode);
            if (oldWorkingDistance != null) json.addProperty("agentWorkingDistance", oldWorkingDistance);
            if (oldUndo != null) json.addProperty("undoAgentEdits", oldUndo);
            if (!worldsGivenOldRules.isEmpty()) json.add("worldsGivenOldRules", worldsGivenOldRules);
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
