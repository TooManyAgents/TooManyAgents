package toomanyagents;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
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
    private int panelScaleStep = 2;
    private boolean agentFaces, modernChatFont;
    // What shows beside your inventory: "off", "icons" for the agents' faces, or "full" for the sidebar and chat.
    private String inventoryAgents = "icons";
    private boolean sortByStatus;
    // Whether a thread's child threads start folded under it when its first one appears.
    private boolean collapseNewChildThreads = false;
    // Which kinds of block, screen and agent always show their names; the rest show them only while you look at them.
    private boolean stationNames, projectNames, screenNames, agentNames = true;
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
    // Whether screens' sign-ins and site data last "always" or only until the game quits, "session". Read as the browser starts.
    private String keepSignIns = "always";
    // Where screens save downloads; empty for the system's Downloads folder.
    private String downloadsFolder = "";
    // The pen's color for drawing on screens, as #rrggbb; one no longer offered means the first.
    private String penColor = "";
    // How agents' replies, questions and approvals reach you.
    private boolean speechBubbles = true, coloredNames, repliesInChat = true, headsInChat = true;
    // Talking out loud. The microphone is open until its key mutes it, or hears you only while you hold that key.
    private volatile boolean pushToTalk;
    // The chosen microphone's name, or empty for the system's default.
    private volatile String microphone = "";
    /** For the quietest voice: any. The least and the most it can be set to, in decibels. */
    public static final int ANY_VOICE = -60, LOUD_VOICE = -20;
    // An open microphone passes on voices from this loud.
    private volatile int quietestVoice = ANY_VOICE;
    // Voices' own volume in percent, under Minecraft's voice volume.
    private int callVolume = 100;
    // Whether you talk with the players near you, and whether voices come from where they are and fade with distance.
    private boolean playerVoices = true, voices3d = true;
    // Agent id to the voice you chose for it.
    private JsonObject agentVoices = new JsonObject();
    // Whether you answered the request to support the mod, so it isn't made again.
    private boolean supportAnswered;
    // Project agents stand while working, follow you when they want you, and wander when idle.
    private JsonObject behaviors = JsonState.object("idle", JsonState.object("type", "wander"), "wants_you", JsonState.object("type", "follow"));
    // Mobs a new agent is given one of when nothing else chooses one. A missing list keeps its starting choice.
    private boolean mobsByProvider;
    // Whether a new world agent starts in Keep going mode, woken to carry on when its turn ends.
    private boolean keepGoing;
    // Whether your agents' characters flee, fight back and swim up by themselves. The server thread reads it, so it is volatile.
    private volatile boolean reflexes = true;
    // Whether you spawn each kind of agent. At least one stays on.
    private boolean spawnWorldAgents = true, spawnProjectAgents = true;
    private JsonArray defaultMobs;
    private JsonArray defaultNames;
    private JsonObject providerMobs = new JsonObject();
    // Project ID to when you last messaged, answered or spawned an agent there, in epoch milliseconds.
    private JsonObject projectsUsed = new JsonObject();
    // The summoning bow's slots per provider, a model and effort each.
    private JsonObject bowSlots = new JsonObject();
    private String worldBehavior = "wander", worldMode = "world";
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
            if (json.has("showAgentCommunication")) showAgentCommunication = json.get("showAgentCommunication").getAsBoolean();
            if (json.has("sidebarCollapsed")) sidebarCollapsed = json.get("sidebarCollapsed").getAsBoolean();
            if (json.has("detailsCollapsed")) detailsCollapsed = json.get("detailsCollapsed").getAsBoolean();
            if (json.has("sidebarWidth")) sidebarWidth = json.get("sidebarWidth").getAsInt();
            if (json.has("detailsWidth")) detailsWidth = json.get("detailsWidth").getAsInt();
            if (json.has("panelScaleStep")) panelScaleStep = Math.clamp(json.get("panelScaleStep").getAsInt(), 0, MAX_PANEL_SCALE_STEP);
            if (json.has("agentFaces")) agentFaces = json.get("agentFaces").getAsBoolean();
            if (json.has("inventoryAgents")) inventoryAgents = switch (json.get("inventoryAgents").getAsString()) { case "off" -> "off"; case "full" -> "full"; default -> "icons"; };
            if (json.has("modernChatFont")) modernChatFont = json.get("modernChatFont").getAsBoolean();
            if (json.has("sortByStatus")) sortByStatus = json.get("sortByStatus").getAsBoolean();
            if (json.has("collapseNewChildThreads")) collapseNewChildThreads = json.get("collapseNewChildThreads").getAsBoolean();
            if (json.has("stationNames")) stationNames = json.get("stationNames").getAsBoolean();
            if (json.has("projectNames")) projectNames = json.get("projectNames").getAsBoolean();
            if (json.has("screenNames")) screenNames = json.get("screenNames").getAsBoolean();
            if (json.has("agentNames")) agentNames = json.get("agentNames").getAsBoolean();
            if (json.has("shareScreens")) shareScreens = json.get("shareScreens").getAsBoolean();
            if (json.has("loadSharedPages")) loadSharedPages = json.get("loadSharedPages").getAsBoolean();
            if (json.has("shareQuality")) shareQuality = json.get("shareQuality").getAsString();
            if (json.has("screenVolume")) screenVolume = Math.clamp(json.get("screenVolume").getAsInt(), 0, 100);
            if (json.has("screenDetail")) screenDetail = json.get("screenDetail").getAsString();
            if (json.has("keepSignIns")) keepSignIns = json.get("keepSignIns").getAsString();
            if (json.has("downloadsFolder")) downloadsFolder = json.get("downloadsFolder").getAsString();
            if (json.has("penColor")) penColor = json.get("penColor").getAsString();
            if (json.has("speechBubbles")) speechBubbles = json.get("speechBubbles").getAsBoolean();
            if (json.has("coloredNames")) coloredNames = json.get("coloredNames").getAsBoolean();
            if (json.has("repliesInChat")) repliesInChat = json.get("repliesInChat").getAsBoolean();
            if (json.has("headsInChat")) headsInChat = json.get("headsInChat").getAsBoolean();
            if (json.has("microphone")) microphone = json.get("microphone").getAsString();
            if (json.has("pushToTalk")) pushToTalk = json.get("pushToTalk").getAsBoolean();
            if (json.has("quietestVoice")) quietestVoice = Math.clamp(json.get("quietestVoice").getAsInt(), ANY_VOICE, LOUD_VOICE);
            if (json.has("voices3d")) voices3d = json.get("voices3d").getAsBoolean();
            if (json.has("playerVoices")) playerVoices = json.get("playerVoices").getAsBoolean();
            if (json.has("callVolume")) callVolume = Math.clamp(json.get("callVolume").getAsInt(), 0, 200);
            if (json.get("agentVoices") instanceof JsonObject saved) agentVoices = saved;
            if (json.has("supportAnswered")) supportAnswered = json.get("supportAnswered").getAsBoolean();
            if (json.get("behaviors") instanceof JsonObject saved) {
                // Only states whose behavior names its type.
                saved.entrySet().removeIf(state -> !(state.getValue() instanceof JsonObject b && b.get("type") instanceof JsonPrimitive type && type.isString()));
                behaviors = saved;
            }
            if (json.get("projectsUsed") instanceof JsonObject saved) projectsUsed = saved;
            if (json.get("bowSlots") instanceof JsonObject saved) bowSlots = saved;
            if (json.has("mobsByProvider")) mobsByProvider = json.get("mobsByProvider").getAsBoolean();
            if (json.has("keepGoing")) keepGoing = json.get("keepGoing").getAsBoolean();
            if (json.has("reflexes")) reflexes = json.get("reflexes").getAsBoolean();
            if (json.has("spawnWorldAgents")) spawnWorldAgents = json.get("spawnWorldAgents").getAsBoolean();
            if (json.has("spawnProjectAgents")) spawnProjectAgents = json.get("spawnProjectAgents").getAsBoolean();
            if (!spawnWorldAgents && !spawnProjectAgents) spawnWorldAgents = spawnProjectAgents = true;
            if (json.get("defaultMobs") instanceof JsonArray saved) defaultMobs = saved;
            if (json.get("defaultNames") instanceof JsonArray saved) defaultNames = names(strings(saved));
            if (json.get("providerMobs") instanceof JsonObject saved) providerMobs = saved;
            if (json.has("worldBehavior")) worldBehavior = json.get("worldBehavior").getAsString();
            if (json.has("worldMode")) worldMode = json.get("worldMode").getAsString();
            if (!worldMode.equals("world") && !isMode(worldMode)) worldMode = "world";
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
    public boolean agentNames() { return agentNames; }
    public void setAgentNames(boolean always) { agentNames = always; save(); }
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
    public String keepSignIns() { return keepSignIns; }
    public void setKeepSignIns(String keep) { keepSignIns = keep; save(); }
    /** The folder screens save downloads in. */
    public java.nio.file.Path downloadsFolder() {
        return downloadsFolder.isBlank() ? systemDownloads() : java.nio.file.Path.of(downloadsFolder);
    }
    public void setDownloadsFolder(String folder) { downloadsFolder = folder; save(); }
    public boolean downloadsFolderIsDefault() { return downloadsFolder.isBlank(); }

    private static final java.util.regex.Pattern XDG_DOWNLOADS = java.util.regex.Pattern.compile("XDG_DOWNLOAD_DIR=\"(.+)\"");

    /** The system's Downloads folder. Linux names it in the user's language, recorded in user-dirs.dirs. */
    private static java.nio.file.Path systemDownloads() {
        var home = java.nio.file.Path.of(System.getProperty("user.home"));
        if (System.getProperty("os.name", "").startsWith("Linux")) {
            String config = System.getenv("XDG_CONFIG_HOME");
            var dirs = (config == null || config.isBlank() ? home.resolve(".config") : java.nio.file.Path.of(config)).resolve("user-dirs.dirs");
            try {
                for (String line : java.nio.file.Files.readAllLines(dirs)) {
                    var named = XDG_DOWNLOADS.matcher(line.strip());
                    if (named.matches()) return java.nio.file.Path.of(named.group(1).replace("$HOME", home.toString()));
                }
            } catch (java.io.IOException | java.nio.file.InvalidPathException ignored) {}
        }
        return home.resolve("Downloads");
    }
    public String penColor() { return penColor; }
    public void setPenColor(String color) { penColor = color; save(); }
    public boolean speechBubbles() { return speechBubbles; }
    public void setSpeechBubbles(boolean shown) { speechBubbles = shown; save(); }
    public boolean coloredNames() { return coloredNames; }
    public void setColoredNames(boolean colored) { coloredNames = colored; save(); }
    public boolean repliesInChat() { return repliesInChat; }
    public void setRepliesInChat(boolean shown) { repliesInChat = shown; save(); }
    public boolean headsInChat() { return headsInChat; }
    public void setHeadsInChat(boolean shown) { headsInChat = shown; save(); }
    public boolean pushToTalk() { return pushToTalk; }
    /** How loud a voice must be for an open microphone to pass it on, in decibels, or ANY_VOICE. */
    public int quietestVoice() { return quietestVoice; }
    public void setQuietestVoice(int decibels) { quietestVoice = Math.clamp(decibels, ANY_VOICE, LOUD_VOICE); save(); }
    /** The chosen microphone's name, or empty for the system's default. */
    public String microphone() { return microphone; }
    public void setMicrophone(String name) { microphone = name; save(); }
    public void setPushToTalk(boolean on) { pushToTalk = on; save(); }
    public int callVolume() { return callVolume; }
    /** Whether you talk with players. Off while another mod does that, whatever you chose. */
    public boolean playerVoices() { return playerVoices && !Nearby.replaced(); }
    public void setPlayerVoices(boolean on) { playerVoices = on; save(); }
    public boolean voices3d() { return voices3d; }
    public void setVoices3d(boolean on) { voices3d = on; save(); }
    public void setCallVolume(int percent) { callVolume = Math.clamp(percent, 0, 200); save(); }
    /** The voice you chose for this agent, or empty for one in the game's language. */
    public synchronized String agentVoice(String agentId) { return agentVoices.get(agentId) instanceof JsonPrimitive voice && voice.isString() ? voice.getAsString() : ""; }
    public synchronized void setAgentVoice(String agentId, String voice) {
        if (voice.isBlank()) agentVoices.remove(agentId); else agentVoices.addProperty(agentId, voice);
        save();
    }
    public boolean supportAnswered() { return supportAnswered; }
    public void answerSupport() { supportAnswered = true; save(); }
    /** When you last did something in a project, or 0; projects sort by it. */
    public synchronized long projectUsed(String projectId) {
        return projectsUsed.get(projectId) instanceof com.google.gson.JsonPrimitive time && time.isNumber() ? time.getAsLong() : 0;
    }
    public synchronized void useProject(String projectId) {
        if (projectId.isBlank()) return;
        projectsUsed.addProperty(projectId, System.currentTimeMillis());
        save();
    }
    /** A provider's bow slots as you set them, {model, effort} each. Empty until you change them. */
    public synchronized JsonArray bowSlots(String providerId) {
        return bowSlots.get(providerId) instanceof JsonArray saved ? saved.deepCopy() : new JsonArray();
    }
    public synchronized void setBowSlots(String providerId, JsonArray slots) { bowSlots.add(providerId, slots.deepCopy()); save(); }

    /** What new agents do in each state, per state; a missing state means standing still. */
    public JsonObject behaviors() { return behaviors.deepCopy(); }
    public void setBehaviors(JsonObject value) { behaviors = value.deepCopy(); save(); }
    public boolean mobsByProvider() { return mobsByProvider; }
    public void setMobsByProvider(boolean byProvider) { mobsByProvider = byProvider; save(); }
    public boolean keepGoing() { return keepGoing; }
    public void setKeepGoing(boolean on) { keepGoing = on; save(); }
    public boolean reflexes() { return reflexes; }
    public void setReflexes(boolean on) { reflexes = on; save(); }
    /** Whether you spawn world agents, or else project agents. */
    public boolean spawns(boolean world) { return world ? spawnWorldAgents : spawnProjectAgents; }
    public void setSpawns(boolean world, boolean on) {
        if (!on && !spawns(!world)) return;
        if (world) spawnWorldAgents = on; else spawnProjectAgents = on;
        save();
    }
    public synchronized List<String> defaultMobs() { return defaultMobs == null ? StarterAgents.DEFAULT_MOBS : strings(defaultMobs); }
    public synchronized void setDefaultMobs(List<String> mobs) { defaultMobs = array(mobs); save(); }
    public synchronized List<String> defaultNames() { return defaultNames == null ? StarterAgents.NAMES : strings(defaultNames); }
    /** Blank and overlong names are dropped; none left means the built-in names. */
    public synchronized void setDefaultNames(List<String> names) { defaultNames = names(names); save(); }
    private static JsonArray names(List<String> names) {
        var kept = names.stream().map(String::strip).filter(name -> !name.isEmpty() && name.length() <= 80).distinct().toList();
        return kept.isEmpty() ? null : array(kept);
    }
    /** A name for a new agent that nothing else named. */
    public String newName(java.util.Set<String> taken) { return StarterAgents.name(defaultNames(), taken); }
    public synchronized List<String> providerMobs(String providerId) {
        return providerMobs.get(providerId) instanceof JsonArray saved ? strings(saved) : StarterAgents.mobs(providerId);
    }
    public synchronized void setProviderMobs(String providerId, List<String> mobs) { providerMobs.add(providerId, array(mobs)); save(); }
    /** The player's choice of mobs for new agents of this provider; none means any. */
    public List<String> mobs(String providerId) { return mobsByProvider && !providerId.isBlank() ? providerMobs(providerId) : defaultMobs(); }
    public void setMobs(String providerId, List<String> mobs) {
        if (mobsByProvider && !providerId.isBlank()) setProviderMobs(providerId, mobs); else setDefaultMobs(mobs);
    }
    /** A mob for a new agent that nothing else chose one for, not one of a mod that is gone. */
    public String fallbackMob(String providerId) {
        return StarterAgents.mob(mobs(providerId).stream().filter(mob -> Identifier.tryParse(mob) instanceof Identifier id && BuiltInRegistries.ENTITY_TYPE.containsKey(id)).toList());
    }
    /** Every mob the player chose for new agents; by provider, the union of these providers' lists. None means any. */
    public synchronized java.util.Set<String> selectedMobs(java.util.Collection<String> providerIds) {
        if (!mobsByProvider) return new java.util.HashSet<>(defaultMobs());
        var result = new java.util.HashSet<String>();
        for (var id : providerIds) {
            if (providerMobs(id).isEmpty()) return java.util.Set.of();
            result.addAll(providerMobs(id));
        }
        return result;
    }
    // A hand-edited list may hold anything; only its strings count.
    private static List<String> strings(JsonArray values) {
        var result = new ArrayList<String>();
        for (var v : values) if (v instanceof JsonPrimitive p && p.isString()) result.add(p.getAsString());
        return result;
    }
    private static JsonArray array(List<String> values) { var result = new JsonArray(); values.forEach(result::add); return result; }
    /** What new world agents do, and their game mode. */
    public String worldBehavior() { return worldBehavior; }
    public void setWorldBehavior(String value) { worldBehavior = value; save(); }
    /** "world" means the game mode the world itself starts players in. */
    public String worldMode() { return worldMode; }
    /** The mode new world agents get: the chosen default, lowered to what the player's own game mode allows. */
    public String newWorldMode() {
        String mode = worldMode.equals("world") ? JsonState.text(TooManyAgentsClient.worldInfo(), "defaultMode") : worldMode;
        var chosen = isMode(mode) ? BodySettings.mode(mode) : BodySettings.Mode.SURVIVAL;
        var cap = TooManyAgentsClient.modeCap();
        return chosen.atMost(cap).id;
    }
    public void setWorldMode(String value) { worldMode = value; save(); }
    private static boolean isMode(String id) { return java.util.Arrays.stream(BodySettings.Mode.values()).anyMatch(mode -> mode.id.equals(id)); }
    /** Spawn defaults for a new agent; the plugin keeps only the kind that fits its project. */
    public void addSpawnDefaults(JsonObject request) {
        if (!request.has("behaviors") && !behaviors.isEmpty()) request.add("behaviors", behaviors.deepCopy());
        if (!request.has("behavior")) request.addProperty("behavior", worldBehavior);
        if (!request.has("mode")) request.addProperty("mode", newWorldMode());
        if (!request.has("keepGoing")) request.addProperty("keepGoing", keepGoing);
    }
    public String error() { return error; }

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
            json.addProperty("agentNames", agentNames);
            json.addProperty("shareScreens", shareScreens);
            json.addProperty("loadSharedPages", loadSharedPages);
            json.addProperty("shareQuality", shareQuality);
            json.addProperty("screenVolume", screenVolume);
            json.addProperty("screenDetail", screenDetail);
            json.addProperty("keepSignIns", keepSignIns);
            json.addProperty("downloadsFolder", downloadsFolder);
            json.addProperty("penColor", penColor);
            json.addProperty("speechBubbles", speechBubbles);
            json.addProperty("coloredNames", coloredNames);
            json.addProperty("repliesInChat", repliesInChat);
            json.addProperty("headsInChat", headsInChat);
            json.addProperty("pushToTalk", pushToTalk);
            json.addProperty("microphone", microphone);
            json.addProperty("quietestVoice", quietestVoice);
            json.addProperty("voices3d", voices3d);
            json.addProperty("callVolume", callVolume);
            json.addProperty("playerVoices", playerVoices);
            json.add("agentVoices", agentVoices);
            json.addProperty("supportAnswered", supportAnswered);
            json.add("behaviors", behaviors);
            json.add("projectsUsed", projectsUsed);
            json.add("bowSlots", bowSlots);
            json.addProperty("mobsByProvider", mobsByProvider);
            json.addProperty("keepGoing", keepGoing);
            json.addProperty("reflexes", reflexes);
            json.addProperty("spawnWorldAgents", spawnWorldAgents);
            json.addProperty("spawnProjectAgents", spawnProjectAgents);
            if (defaultMobs != null) json.add("defaultMobs", defaultMobs);
            if (defaultNames != null) json.add("defaultNames", defaultNames);
            json.add("providerMobs", providerMobs);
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
