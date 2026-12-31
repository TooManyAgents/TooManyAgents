package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Model picker state for the screens that choose a model, and helpers for reading BB's JSON. */
final class AgentModels {
    private final List<JsonObject> models = new ArrayList<>();
    String model = "";
    String effort = "";
    String serviceTier = "default";

    static List<String> permissionModes(JsonObject provider) {
        var result = new ArrayList<String>();
        for (var value : array(object(provider, "capabilities"), "permissionModes")) result.add(value.getAsString());
        return result;
    }

    /** The most access these modes allow without going past the one wanted, or blank, as the plugin fits a spawn's mode. */
    static String atMost(String wanted, List<String> modes) {
        var order = List.of("accept-edits", "auto", "full");
        for (int i = order.indexOf(wanted); i >= 0; i--) if (modes.contains(order.get(i))) return order.get(i);
        return "";
    }

    static String permissionLabel(String mode) {
        return switch (mode) {
            case "accept-edits" -> "Ask for extra access";
            case "auto" -> "Approve for me";
            case "full" -> "Full access";
            default -> mode;
        };
    }

    /** What a mode lets the agent do, as BB's app says it. */
    static String permissionDescription(String mode) {
        return switch (mode) {
            case "accept-edits" -> "Edits inside the workspace apply on their own. Anything beyond it asks you first.";
            case "auto" -> "Requests are reviewed for you in the same workspace sandbox. Risky ones can still come to you.";
            case "full" -> "No sandbox and no approvals. The agent can run anything on your computer.";
            default -> "";
        };
    }

    static JsonObject execution(JsonObject snapshot) { return object(snapshot, "executionOptions"); }

    static boolean worldProject(JsonObject projects, String projectId) {
        return projectId.equals("world") || !projectId.isBlank()
            && projectId.equals(text(object(projects, "world"), "worldProjectId"));
    }

    /**
     * A new agent's project when nothing chose one: this world, unless you've turned world agents off, when it's the
     * project you last did something in.
     */
    static String defaultProject(JsonObject projects) {
        var settings = toomanyagents.TooManyAgentsClientSettings.get();
        String chosen = "";
        long latest = -1;
        for (var item : array(projects, "projects")) {
            var row = item.getAsJsonObject();
            boolean world = text(row, "kind").equals("world");
            if (world && settings.spawns(true)) return text(row, "id");
            if (world || !settings.spawns(false)) continue;
            long used = settings.projectUsed(text(row, "id"));
            if (used > latest) { chosen = text(row, "id"); latest = used; }
        }
        return chosen;
    }

    /** The projects a new agent can go in: this world, then the ones you last did something in, and "No project" at the end. */
    static List<JsonObject> projectChoices(JsonObject projects) {
        var settings = toomanyagents.TooManyAgentsClientSettings.get();
        var result = new ArrayList<JsonObject>();
        for (var item : array(projects, "projects")) if (settings.spawns(text(item.getAsJsonObject(), "kind").equals("world"))) result.add(item.getAsJsonObject());
        result.sort(Comparator.comparingInt((JsonObject project) -> switch (text(project, "kind")) { case "world" -> 0; case "personal" -> 2; default -> 1; })
            .thenComparing(project -> settings.projectUsed(text(project, "id")), Comparator.reverseOrder())
            .thenComparing(project -> text(project, "name"), String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /** BB's "No project": not a real project, so it has no settings and runs in a personal workspace on any machine. */
    static boolean personalProject(JsonObject projects, String projectId) {
        for (var item : array(projects, "projects"))
            if (text(item.getAsJsonObject(), "id").equals(projectId)) return text(item.getAsJsonObject(), "kind").equals("personal");
        return false;
    }

    void load(JsonObject catalog) {
        models.clear();
        for (var item : array(catalog, "models")) models.add(item.getAsJsonObject());
        for (var item : array(catalog, "selectedOnlyModels")) {
            var selected=item.getAsJsonObject();
            if(text(selected,"model").equals(model) && models.stream().noneMatch(choice->text(choice,"model").equals(model)))models.add(selected);
        }
        if (models.stream().noneMatch(item -> text(item, "model").equals(model)) && !models.isEmpty()) model = defaultModel(catalog);
        normalize();
    }

    /** The catalog's default model, else its first, else blank. */
    static String defaultModel(JsonObject catalog) {
        var all = array(catalog, "models");
        for (var item : all) if (flag(item.getAsJsonObject(), "isDefault")) return text(item.getAsJsonObject(), "model");
        return all.isEmpty() ? "" : text(all.get(0).getAsJsonObject(), "model");
    }

    List<JsonObject> choices() { return List.copyOf(models); }

    boolean available() { return !models.isEmpty(); }

    /** An agent's saved body settings with its identity and execution filled in from the snapshot. */
    static JsonObject settings(JsonObject snapshot) {
        var result = toomanyagents.BodySettings.copy(object(snapshot, "settings"));
        result.add("provider", provider(snapshot).deepCopy());
        for (String key : new String[]{"name", "projectId", "mode"})
            if (!result.has(key) && snapshot.has(key)) result.add(key, snapshot.get(key).deepCopy());
        var execution = execution(snapshot);
        for (String key : new String[]{"model", "reasoningLevel", "serviceTier", "permissionMode"})
            if (execution.has(key)) result.add(key, execution.get(key).deepCopy());
        if (snapshot.has("providerId")) result.add("providerId", snapshot.get("providerId").deepCopy());
        if (!result.has("mob")) result.addProperty("mob", text(snapshot, "mob"));
        return result;
    }

    /** Fast is the first tier that isn't standard; pressing it again goes back to standard. */
    void toggleFast() {
        String fast = text(fastTier(), "id");
        serviceTier = serviceTier.equals("default") && !fast.isBlank() ? fast : "default";
    }

    /** What Fast does, in the provider's words when it gives some. */
    String fastTip() {
        String description = text(fastTier(), "description");
        return description.isBlank() ? "Uses the provider's faster service tier." : description;
    }

    private JsonObject fastTier() {
        return serviceTiers().stream().filter(tier -> !text(tier, "id").equals("default")).findFirst().orElseGet(JsonObject::new);
    }

    boolean hasSpeedChoices() { return serviceTiers().size() > 1; }

    void normalize() {
        normalizeEffort();
        if (serviceTiers().stream().noneMatch(item -> text(item, "id").equals(serviceTier))) serviceTier = "default";
    }

    private List<JsonObject> serviceTiers() {
        var result = new ArrayList<JsonObject>();
        for (var item : array(selected(), "supportedServiceTiers")) if (item.isJsonObject()) result.add(item.getAsJsonObject());
        // BB catalogs list optional tiers; standard execution is always available.
        if (result.stream().noneMatch(item -> text(item, "id").equals("default"))) {
            var standard = new JsonObject();
            standard.addProperty("id", "default");
            result.addFirst(standard);
        }
        return result;
    }

    String modelLabel() {
        var selected = selected();
        var name = text(selected, "displayName");
        return name.isBlank() ? model : name;
    }

    private JsonObject selected() {
        return models.stream().filter(item -> text(item, "model").equals(model)).findFirst().orElseGet(JsonObject::new);
    }

    /** The agent's own options, such as Antigravity's Mode, that the chosen model offers. */
    JsonArray sessionOptions() { return array(selected(), "sessionOptions"); }

    /** An On or Off option the model keeps as it is, and why its other side can't be chosen. */
    static boolean fixed(JsonObject option) { return text(option, "type").equals("boolean") && option.has("fixed") && option.get("fixed").getAsBoolean(); }
    static final String FIXED = "This model doesn't let you change it.";

    List<String> efforts() {
        var result = new ArrayList<String>();
        for (var item : array(selected(), "supportedReasoningEfforts")) result.add(text(item.getAsJsonObject(), "reasoningEffort"));
        return result;
    }

    private void normalizeEffort() {
        if (!efforts().contains(effort)) effort = defaultEffort();
    }

    /** The chosen model's own reasoning, else its first, else blank. */
    String defaultEffort() {
        var choices = efforts();
        String preferred = text(selected(), "defaultReasoningEffort");
        return choices.contains(preferred) ? preferred : choices.isEmpty() ? "" : choices.getFirst();
    }

    static String text(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }

    /** The task line in full: a held turn's whole reason, as "Waiting - concurrency-limit: 10 of 10 running ...". */
    static String fullTask(JsonObject agent) {
        String held = text(agent, "heldBy");
        return held.isBlank() ? text(agent, "taskTitle") : "Waiting - " + held;
    }

    /** Held turns are pending but not working: nothing runs until BB lets them start. */
    static boolean held(JsonObject agent) { return !text(agent, "heldBy").isBlank(); }

    static JsonArray interactions(JsonObject snapshot) { return array(snapshot,"interactions"); }
    static JsonArray queuedMessages(JsonObject snapshot) { return array(snapshot,"queuedMessages"); }
    static JsonObject failedTurn(JsonObject snapshot) { return object(object(snapshot,"thread"),"failedTurn"); }

    static JsonObject provider(JsonObject object) {
        return object.has("provider") && object.get("provider").isJsonObject() ? object.getAsJsonObject("provider") : new JsonObject();
    }

    static JsonObject object(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonObject() ? object.getAsJsonObject(key) : new JsonObject();
    }

    /** BB lists projects only while connected, and then always includes the world's own. */
    static boolean bbConnected(AgentUiAccess access) { return !array(access.projects(), "projects").isEmpty(); }

    static JsonArray array(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonArray() ? object.getAsJsonArray(key) : new JsonArray();
    }

    /** Whether the agent has wanted you since you last read it. */
    static boolean unread(JsonObject agent) {
        return agent.has("latestAttentionAt") && !agent.get("latestAttentionAt").isJsonNull() && agent.get("latestAttentionAt").getAsLong()
            > (agent.has("lastReadAt") && !agent.get("lastReadAt").isJsonNull() ? agent.get("lastReadAt").getAsLong() : 0);
    }

    static boolean flag(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsBoolean();
    }

    static long number(JsonObject object, String key) {
        var value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsLong() : 0;
    }

    static String lastSeen(JsonObject machine) {
        if (!machine.has("lastSeenAt") || !machine.get("lastSeenAt").isJsonPrimitive()) return "disconnected";
        return "last seen " + ago(machine.get("lastSeenAt").getAsLong());
    }

    static String ago(long time) {
        long minutes = Math.max(0, (System.currentTimeMillis() - time) / 60_000);
        return (minutes < 60 ? minutes + "m" : minutes < 1440 ? minutes / 60 + "h" : minutes < 10080 ? minutes / 1440 + "d" : minutes / 10080 + "w") + " ago";
    }
}
