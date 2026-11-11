package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;

/** Shared model picker state for the two native screens. */
public final class AgentModels {
    private final List<JsonObject> models = new ArrayList<>();
    String model = "";
    String effort = "";
    String serviceTier = "default";

    static List<String> permissionModes(JsonObject provider) {
        var result = new ArrayList<String>();
        for (var value : array(object(provider, "capabilities"), "permissionModes")) result.add(value.getAsString());
        return result;
    }

    static String permissionLabel(String mode) {
        return switch (mode) {
            case "accept-edits" -> "Ask for extra access";
            case "auto" -> "Approve for me";
            case "full" -> "Full access";
            default -> mode;
        };
    }

    static JsonObject execution(JsonObject snapshot) { return object(snapshot, "executionOptions"); }

    static boolean worldProject(JsonObject projects, String projectId) {
        return projectId.equals("world") || !projectId.isBlank()
            && projectId.equals(text(object(projects, "world"), "worldProjectId"));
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
        if (models.stream().noneMatch(item -> text(item, "model").equals(model)) && !models.isEmpty()) {
            model = text(models.stream().filter(item -> item.has("isDefault") && item.get("isDefault").getAsBoolean()).findFirst().orElse(models.getFirst()), "model");
        }
        normalize();
    }

    List<JsonObject> choices() { return List.copyOf(models); }

    boolean available() { return !models.isEmpty(); }

    void nextModel() {
        if (models.isEmpty()) return;
        int index = 0;
        for (int i = 0; i < models.size(); i++) if (text(models.get(i), "model").equals(model)) index = i;
        model = text(models.get((index + 1) % models.size()), "model");
        effort = "";
        normalize();
    }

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
        if (!result.has("body")) {
            String body = text(snapshot, "bodyType");
            if (body.isBlank() && snapshot.has("body") && snapshot.get("body").isJsonObject()) body = text(snapshot.getAsJsonObject("body"), "type");
            result.addProperty("body", body);
        }
        return result;
    }

    void nextEffort() {
        var choices = efforts();
        if (!choices.isEmpty()) effort = choices.get((choices.indexOf(effort) + 1) % choices.size());
    }

    void nextServiceTier() {
        var choices = serviceTiers();
        int index = -1;
        for (int i = 0; i < choices.size(); i++) if (text(choices.get(i), "id").equals(serviceTier)) index = i;
        if (!choices.isEmpty()) serviceTier = text(choices.get((index + 1) % choices.size()), "id");
    }

    /** Fast is the first tier that isn't standard; pressing it again goes back to standard. */
    void toggleFast() {
        String fast = serviceTiers().stream().map(tier -> text(tier, "id")).filter(id -> !id.equals("default")).findFirst().orElse("default");
        serviceTier = serviceTier.equals("default") ? fast : "default";
    }

    boolean hasSpeedChoices() { return serviceTiers().size() > 1; }

    String speedLabel() {
        String name = text(selectedTier(), "label");
        return name.isBlank() ? speedLabel(serviceTier) : name;
    }

    static String speedLabel(String tier) {
        return tier.equals("priority") || tier.equals("fast") ? "Fast" : tier.isBlank() || tier.equals("default") ? "Standard" : tier;
    }

    String speedTooltip() {
        String description = text(selectedTier(), "description");
        return "Next new turn speed: " + speedLabel() + (description.isBlank() ? "" : " - " + description)
            + ". Queued messages keep this choice; steering keeps the current turn's speed."
            + (hasSpeedChoices() ? " Click to change." : " No other speed is available for this model.");
    }

    void normalize() {
        normalizeEffort();
        if (serviceTiers().stream().noneMatch(item -> text(item, "id").equals(serviceTier))) serviceTier = "default";
    }

    private JsonObject selectedTier() {
        return serviceTiers().stream().filter(item -> text(item, "id").equals(serviceTier)).findFirst().orElseGet(JsonObject::new);
    }

    List<JsonObject> serviceTiers() {
        var result = new ArrayList<JsonObject>();
        for (var item : array(selected(), "supportedServiceTiers")) if (item.isJsonObject()) result.add(item.getAsJsonObject());
        // BB catalogs list optional tiers; standard execution is always available.
        if (result.stream().noneMatch(item -> text(item, "id").equals("default"))) {
            var standard = new JsonObject();
            standard.addProperty("id", "default");
            standard.addProperty("label", "Standard");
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

    List<String> efforts() {
        var result = new ArrayList<String>();
        for (var item : array(selected(), "supportedReasoningEfforts")) result.add(text(item.getAsJsonObject(), "reasoningEffort"));
        return result;
    }

    private void normalizeEffort() {
        var choices = efforts();
        if (choices.contains(effort)) return;
        String preferred = text(selected(), "defaultReasoningEffort");
        effort = choices.contains(preferred) ? preferred : choices.isEmpty() ? "" : choices.getFirst();
    }

    static String text(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }

    static String task(JsonObject agent) { return AgentUiAccess.task(agent); }

    /** The task line in full: a held turn's whole reason, as "Waiting - concurrency-limit: 10 of 10 running ...". */
    static String fullTask(JsonObject agent) {
        String held = text(agent, "heldBy");
        return held.isBlank() ? text(agent, "taskTitle") : "Waiting - " + held;
    }

    /** Held turns are pending but not working: nothing runs until BB lets them start. */
    static boolean held(JsonObject agent) { return !text(agent, "heldBy").isBlank(); }

    static JsonArray interactions(JsonObject snapshot) { return array(snapshot,"interactions"); }
    static JsonArray queuedMessages(JsonObject snapshot) { return array(snapshot,"queuedMessages"); }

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

    static boolean flag(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsBoolean();
    }

    static String lastSeen(JsonObject machine) {
        if (!machine.has("lastSeenAt") || !machine.get("lastSeenAt").isJsonPrimitive()) return "disconnected";
        long minutes = Math.max(0, (System.currentTimeMillis() - machine.get("lastSeenAt").getAsLong()) / 60_000);
        String ago = minutes < 60 ? minutes + "m" : minutes < 1440 ? minutes / 60 + "h" : minutes < 10080 ? minutes / 1440 + "d" : minutes / 10080 + "w";
        return "last seen " + ago + " ago";
    }

    /** A failure as a player reads it: a sentence, never a bare code. */
    public static String error(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return sentence(error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
    }

    // The codes a player may meet, as sentences.
    private static final java.util.Map<String, String> SENTENCES = java.util.Map.ofEntries(
        java.util.Map.entry("invalid_chat_message", "That message has a character chat doesn't allow."),
        java.util.Map.entry("world_session_changed", "The world changed while that was on its way. Try again."),
        java.util.Map.entry("local_player_unavailable", "You aren't in the world right now. Try again in a moment."),
        java.util.Map.entry("expired_before_execution", "The world was too busy to get to it in time. Try again."),
        java.util.Map.entry("script_no_longer_controls_body", "The agent's script no longer moves its body, so this stopped."),
        java.util.Map.entry("outcome_unknown_do_not_retry", "The world didn't answer in time, so this may or may not have happened. Check before trying again."),
        java.util.Map.entry("callback_outcome_unknown_do_not_retry", "The world didn't answer in time, so this may or may not have happened. Check before trying again."),
        java.util.Map.entry("own_agent", "That's your own agent."),
        java.util.Map.entry("owner_disconnected", "You left the world, so this stopped."),
        java.util.Map.entry("world_closed", "The world closed, so this stopped."),
        java.util.Map.entry("world_tool_queue_full", "The world has too much agent work queued. Try again in a moment."),
        java.util.Map.entry("conversation_unavailable", "That agent's conversation isn't available right now."),
        java.util.Map.entry("agent_body_removal_pending", "That agent's body is being removed."),
        java.util.Map.entry("body_world_mismatch", "That agent's body is in another world."),
        java.util.Map.entry("spawn_rejected", "The world didn't let the body appear there. Try another spot."),
        java.util.Map.entry("body_exists_elsewhere", "That agent's body is still somewhere in the world."),
        java.util.Map.entry("no_clear_spawn_space_near_player", "There's no clear space for a body near you."),
        java.util.Map.entry("no_clear_spawn_space_near_target", "There's no clear space for a body there."),
        java.util.Map.entry("no_clear_spawn_space_near_agent", "There's no clear space for a body near that agent."),
        java.util.Map.entry("no_clear_spawn_space_in_station_area", "There's no clear space for a body in the station's area."));

    /**
     * A message as a player reads it. One that is a code, "some_code" or "some_code: detail", becomes a sentence: a known
     * one in its own words, any other as its words with its detail.
     */
    public static String sentence(String message) {
        if (message == null || message.isBlank()) return "Something went wrong.";
        var code = java.util.regex.Pattern.compile("([a-z][a-z0-9]*(?:_[a-z0-9]+)+)(?::\\s*(.*))?", java.util.regex.Pattern.DOTALL).matcher(message.strip());
        if (!code.matches()) return message;
        String known = SENTENCES.get(code.group(1));
        // The world's detail on a spawn is written for an agent; it comes only in a world the player joined.
        if (known != null && code.group(1).startsWith("no_clear_spawn_space") && code.group(2) != null)
            return known + " In a world you joined, a body appears only in sight, never behind a wall.";
        if (known != null) return known;
        String words = code.group(1).replace('_', ' ');
        String detail = code.group(2) == null ? "" : code.group(2).strip();
        String text = Character.toUpperCase(words.charAt(0)) + words.substring(1) + (detail.isEmpty() ? "" : ": " + detail);
        return text.endsWith(".") ? text : text + ".";
    }
}
