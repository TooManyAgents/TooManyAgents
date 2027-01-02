package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * The one order of this world's agents, shared by the sidebar and the face strip.
 * By project: this world's first, the rest by name, no project last. By status: wants you, working, idle.
 * Either way a child thread follows its parent, and agents otherwise keep the order they were created in.
 * A collapsed parent hides its child threads, except those blocked on you.
 */
final class AgentOrder {
    private AgentOrder() {}

    /** A group's key is its project id, or "status:" and the activity. */
    record Group(String key, String title, boolean project, List<Member> members) {}
    /** parent: whether it has child threads, shown or not. folded: how many are hidden under it. */
    record Member(JsonObject agent, int depth, boolean parent, int folded) {}

    private static final List<String> ACTIVITIES = List.of("wants_you", "working", "idle");
    private static final Map<String, String> TITLES = Map.of("wants_you", "Wants you", "working", "Working", "idle", "Idle");
    // Whether each parent is collapsed, until the game quits. A parent takes the setting when its first child thread appears.
    private static final Map<String, Boolean> collapsed = new HashMap<>();

    static boolean collapsed(String id) { return collapsed.getOrDefault(id, false); }
    static void toggle(String id) { collapsed.put(id, !collapsed(id)); }

    static List<Group> groups(List<JsonObject> agents, Map<String, JsonObject> projects, boolean byStatus) {
        var byId = new LinkedHashMap<String, JsonObject>();
        var byThread = new HashMap<String, String>();
        for (var agent : agents) {
            byId.put(text(agent, "id"), agent);
            if (!text(agent, "threadId").isBlank()) byThread.put(text(agent, "threadId"), text(agent, "id"));
        }
        // Families: each top-level agent with its child threads beneath it.
        var children = new LinkedHashMap<String, List<JsonObject>>();
        var roots = new ArrayList<JsonObject>();
        for (var agent : agents) {
            String parent = byThread.getOrDefault(text(agent, "parentThreadId"), "");
            if (parent.isBlank() || parent.equals(text(agent, "id"))) roots.add(agent);
            else children.computeIfAbsent(parent, key -> new ArrayList<>()).add(agent);
        }
        var families = new ArrayList<List<Member>>();
        var added = new HashSet<String>();
        for (var root : roots) families.add(family(root, children, added));
        // Keep every agent reachable even if a snapshot has a broken or circular parent link.
        for (var agent : agents) if (!added.contains(text(agent, "id"))) families.add(family(agent, children, added));

        var groups = new LinkedHashMap<String, List<List<Member>>>();
        if (byStatus) {
            for (String activity : ACTIVITIES) groups.put("status:" + activity, new ArrayList<>());
            for (var family : families) groups.get("status:" + activity(family)).add(family);
            // Within "wants you", the agent that most needs you first.
            groups.get("status:wants_you").sort(Comparator.comparing(family -> family.stream().map(Member::agent)
                .filter(agent -> text(agent, "activity").equals("wants_you")).min(NEEDS_YOU).orElseThrow(), NEEDS_YOU));
        } else {
            for (var family : families) {
                String project = text(family.getFirst().agent(), "projectId");
                groups.computeIfAbsent(project.isBlank() ? "proj_personal" : project, key -> new ArrayList<>()).add(family);
            }
            // This world's project shows even before it has agents, while you spawn them.
            if (TooManyAgentsClientSettings.get().spawns(true)) for (var project : projects.values())
                if (text(project, "kind").equals("world")) groups.computeIfAbsent(text(project, "id"), key -> new ArrayList<>());
        }

        var result = new ArrayList<Group>();
        for (var entry : groups.entrySet()) {
            if (byStatus && entry.getValue().isEmpty()) continue;
            var members = entry.getValue().stream().flatMap(List::stream).toList();
            String key = entry.getKey();
            result.add(byStatus
                ? new Group(key, TITLES.get(key.substring("status:".length())), false, members)
                : new Group(key, projectName(key, projects, members), true, members));
        }
        if (!byStatus) result.sort(Comparator.comparingInt((Group group) -> switch (text(projects.getOrDefault(group.key(), new JsonObject()), "kind")) {
                case "world" -> 0; case "personal" -> 2; default -> 1; })
            // Between this world and Personal, the project you last did something in comes first.
            .thenComparing(group -> TooManyAgentsClientSettings.get().projectUsed(group.key()), Comparator.reverseOrder())
            .thenComparing(Group::title, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /** Agents that want you: blocked ones first (a question, an approval, an error), then finished; oldest first. */
    static final Comparator<JsonObject> NEEDS_YOU = Comparator.comparingInt((JsonObject agent) -> blocked(agent) ? 0 : 1)
        .thenComparingLong(agent -> agent.has("latestAttentionAt") && !agent.get("latestAttentionAt").isJsonNull() ? agent.get("latestAttentionAt").getAsLong() : 0);

    /** Whether the agent is in a turn, or starting or stopping one. */
    static boolean working(JsonObject agent) {
        return Set.of("active", "pending", "starting", "stopping").contains(text(agent, "status"));
    }

    /** Working and actually running: a turn BB holds is pending, but nothing runs until it starts. */
    static boolean busy(JsonObject agent) { return working(agent) && !AgentModels.held(agent); }

    /** Whether it waits for you: on an answer, or stopped by an error. */
    static boolean blocked(JsonObject agent) { return failed(agent) || asks(agent); }

    static boolean failed(JsonObject agent) { return text(agent, "status").equals("error"); }

    /** Whether it has a question or an approval waiting for you. */
    static boolean asks(JsonObject agent) {
        for (var value : AgentModels.interactions(agent))
            if (text(value.getAsJsonObject(), "status").equals("pending")) return true;
        return false;
    }

    private static List<Member> family(JsonObject root, Map<String, List<JsonObject>> children, Set<String> added) {
        var members = new ArrayList<Member>();
        append(root, 0, children, added, members);
        return members;
    }

    private static void append(JsonObject agent, int depth, Map<String, List<JsonObject>> children, Set<String> added, List<Member> members) {
        String id = text(agent, "id");
        if (!added.add(id)) return;
        var own = children.getOrDefault(id, List.of());
        if (own.isEmpty()) collapsed.remove(id);
        else collapsed.putIfAbsent(id, TooManyAgentsClientSettings.get().collapseNewChildThreads());
        int place = members.size(), folded = 0;
        if (collapsed(id)) for (var child : own) folded += fold(child, depth + 1, children, added, members);
        else for (var child : own) append(child, depth + 1, children, added, members);
        members.add(place, new Member(agent, depth, !own.isEmpty(), folded));
    }

    /** Under a collapsed parent, only the child threads blocked on you show, all just beneath it. Gives how many don't. */
    private static int fold(JsonObject agent, int depth, Map<String, List<JsonObject>> children, Set<String> added, List<Member> members) {
        if (!added.add(text(agent, "id"))) return 0;
        int folded = 1;
        if (blocked(agent)) { members.add(new Member(agent, depth, false, 0)); folded = 0; }
        for (var child : children.getOrDefault(text(agent, "id"), List.of())) folded += fold(child, depth, children, added, members);
        return folded;
    }

    /** A family is as urgent as its most urgent member. */
    private static String activity(List<Member> family) {
        int most = ACTIVITIES.size() - 1;
        for (var member : family) {
            int index = ACTIVITIES.indexOf(text(member.agent(), "activity"));
            if (index >= 0) most = Math.min(most, index);
        }
        return ACTIVITIES.get(most);
    }

    private static String projectName(String id, Map<String, JsonObject> projects, List<Member> members) {
        String name = projects.containsKey(id) ? text(projects.get(id), "name")
            : members.isEmpty() ? "" : text(members.getFirst().agent(), "projectName");
        return name.isBlank() ? (id.equals("proj_personal") ? "No project" : "Disconnected project") : name;
    }

    private static String text(JsonObject object, String key) { return AgentModels.text(object, key); }
}
