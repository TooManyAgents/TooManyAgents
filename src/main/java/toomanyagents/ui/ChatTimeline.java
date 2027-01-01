package toomanyagents.ui;

import static toomanyagents.ui.AgentModels.number;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * BB's timeline view rules, ported from its thread-view package: which activity collapses into step and
 * bundle summaries, how each row is titled, and which rows open on their own.
 */
final class ChatTimeline {
    /** Apply BB's tagged timeline patch without changing the last good snapshot. */
    static JsonObject applyDelta(JsonObject previous, JsonObject response) {
        var delta = AgentModels.object(response, "delta");
        if (!AgentModels.text(previous, "tag").equals(AgentModels.text(delta, "afterTag"))) return null;
        var oldRows = AgentModels.array(previous, "rows");
        var upserts = new java.util.HashMap<String, JsonElement>();
        for (var row : AgentModels.array(delta, "upsertRows"))
            upserts.put(AgentModels.text(row.getAsJsonObject(), "id"), row);
        // A changed row comes as edits to its previous version, which then replaces it like an upsert.
        var patches = AgentModels.array(delta, "patchRows");
        if (!patches.isEmpty()) {
            var byId = new java.util.HashMap<String, JsonObject>();
            for (var row : oldRows) byId.put(AgentModels.text(row.getAsJsonObject(), "id"), row.getAsJsonObject());
            for (var element : patches) {
                var patch = element.getAsJsonObject();
                var row = byId.get(AgentModels.text(patch, "id"));
                var edited = row == null ? null : patched(row, patch.getAsJsonArray("ops"));
                if (edited == null) return null;
                upserts.put(AgentModels.text(patch, "id"), edited);
            }
        }
        var rows = new JsonArray();
        int applied = 0;
        if (!delta.has("rowOrder")) {
            for (var row : oldRows) {
                var replacement = upserts.get(AgentModels.text(row.getAsJsonObject(), "id"));
                rows.add(replacement == null ? row : replacement);
                if (replacement != null) applied++;
            }
        } else {
            for (var part : delta.getAsJsonArray("rowOrder")) {
                if (part.isJsonPrimitive()) {
                    var row = upserts.get(part.getAsString());
                    if (row == null) return null;
                    rows.add(row);
                    applied++;
                } else {
                    var run = part.getAsJsonArray();
                    int start = run.get(0).getAsInt(), length = run.get(1).getAsInt();
                    if (start < 0 || length <= 0 || start > oldRows.size() - length) return null;
                    for (int i = start; i < start + length; i++) {
                        var row = oldRows.get(i);
                        var replacement = upserts.get(AgentModels.text(row.getAsJsonObject(), "id"));
                        rows.add(replacement == null ? row : replacement);
                        if (replacement != null) applied++;
                    }
                }
            }
        }
        if (applied != upserts.size()) return null;
        var result = new JsonObject();
        previous.entrySet().forEach(entry -> result.add(entry.getKey(), entry.getValue()));
        for (var entry : AgentModels.object(delta, "fields").entrySet()) {
            if (entry.getKey().equals("timelinePage")) {
                var page = AgentModels.object(previous, "timelinePage").deepCopy();
                entry.getValue().getAsJsonObject().entrySet().forEach(field -> {
                    if (field.getKey().equals("olderRowUpdates") && field.getValue().isJsonNull()) page.remove(field.getKey());
                    else page.add(field.getKey(), field.getValue());
                });
                result.add("timelinePage", page);
            } else if (entry.getKey().equals("contextWindowUsage") && entry.getValue().isJsonNull()) {
                result.remove(entry.getKey());
            } else result.add(entry.getKey(), entry.getValue());
        }
        result.add("rows", rows);
        result.add("tag", response.get("tag"));
        result.add("maxSeq", response.get("maxSeq"));
        return result;
    }

    /** BB's row edits in order: set a value, append to a string, or delete a key, each at a path of keys and indexes. */
    private static JsonObject patched(JsonObject row, JsonArray ops) {
        var copy = row.deepCopy();
        for (var element : ops) {
            var op = element.getAsJsonArray();
            var path = op.get(1).getAsJsonArray();
            JsonElement parent = copy;
            for (int i = 0; i < path.size() - 1 && parent != null; i++) parent = child(parent, path.get(i));
            if (parent == null) return null;
            var key = path.get(path.size() - 1);
            switch (op.get(0).getAsString()) {
                case "set" -> { if (!put(parent, key, op.get(2))) return null; }
                case "append" -> {
                    var text = child(parent, key);
                    if (text == null || !text.isJsonPrimitive() || !text.getAsJsonPrimitive().isString()) return null;
                    put(parent, key, new com.google.gson.JsonPrimitive(text.getAsString() + op.get(2).getAsString()));
                }
                case "delete" -> {
                    if (!(parent instanceof JsonObject object)) return null;
                    object.remove(key.getAsString());
                }
                default -> { return null; }
            }
        }
        return copy;
    }

    private static JsonElement child(JsonElement parent, JsonElement key) {
        if (parent instanceof JsonObject object && key.getAsJsonPrimitive().isString()) return object.get(key.getAsString());
        if (parent instanceof JsonArray array && key.getAsJsonPrimitive().isNumber() && key.getAsInt() < array.size()) return array.get(key.getAsInt());
        return null;
    }

    /** Sets a key, or an array index up to one past the end. */
    private static boolean put(JsonElement parent, JsonElement key, JsonElement value) {
        if (parent instanceof JsonObject object && key.getAsJsonPrimitive().isString()) {
            object.add(key.getAsString(), value);
            return true;
        }
        if (parent instanceof JsonArray array && key.getAsJsonPrimitive().isNumber()) {
            int index = key.getAsInt();
            if (index < array.size()) array.set(index, value);
            else if (index == array.size()) array.add(value);
            else return false;
            return true;
        }
        return false;
    }

    private ChatTimeline() {}

    static final int ADDED = 0x5E9E62, REMOVED = 0xB0605A;

    /** A decoration after the title, such as a duration or diff count; color 0 keeps the row's color. */
    record Part(String text, int color) {}

    /** The verb is drawn apart so it can shimmer while the row is running. */
    record Title(String verb, String rest, List<Part> decorations) {
        /** Titles are one line, so multi-line commands collapse to spaces. */
        Title {
            rest = ChatFont.shown(rest.strip().replaceAll("\\s+", " "));
        }

        String plain() {
            var text = new StringBuilder(verb);
            if (!rest.isEmpty()) text.append(text.isEmpty() ? "" : " ").append(rest);
            for (var part : decorations) if (!part.text().isEmpty()) text.append(" ").append(part.text());
            return text.toString();
        }
    }

    // --- grouping

    /**
     * Folds runs of activity: a run closed by a message becomes one step summary, while the open run at the end
     * splits into bundles of the same kind of work. Closed scopes, such as a finished turn, close their last run.
     */
    static List<JsonObject> viewRows(JsonArray rows, boolean closedScope) {
        var result = new ArrayList<JsonObject>();
        var open = new ArrayList<JsonObject>();
        for (var value : shellCommands(rows)) {
            if (!value.isJsonObject()) continue;
            var row = value.getAsJsonObject();
            if (summarizable(row)) { open.add(row); continue; }
            result.addAll(boundary(row) ? closeStep(open) : bundles(open));
            open.clear();
            result.add(row);
        }
        result.addAll(closedScope ? closeStep(open) : bundles(open));
        return result;
    }

    /**
     * Claude Code on Windows runs commands with its PowerShell tool, which BB passes on as a plain tool whose approval
     * is a row of its own. Such a call reads as a command, as a Bash call does, with that approval on the command.
     */
    private static JsonArray shellCommands(JsonArray rows) {
        var approvals = new java.util.HashMap<String, JsonObject>();
        for (var value : rows)
            if (value.isJsonObject() && shellApproval(value.getAsJsonObject()))
                approvals.put(text(object(value.getAsJsonObject(), "target"), "itemId"), value.getAsJsonObject());
        var commands = new java.util.HashSet<String>();
        var mapped = new JsonArray();
        for (var value : rows) {
            var row = value.isJsonObject() ? value.getAsJsonObject() : null;
            String command = row == null || !kind(row).equals("work") || !shellTool(text(row, "toolName")) ? "" : shellCommand(row);
            if (command.isBlank()) { mapped.add(value); continue; }
            var copy = row.deepCopy();
            copy.addProperty("workKind", "command");
            copy.addProperty("command", command);
            if (!copy.has("cwd")) copy.addProperty("cwd", "");
            // Bash's empty output arrives empty, not as this note.
            if (text(copy, "output").equals("(" + text(row, "toolName") + " completed with no output)")) copy.addProperty("output", "");
            var approval = approvals.get(text(row, "callId"));
            if (approval != null) {
                commands.add(text(row, "callId"));
                switch (text(approval, "lifecycle")) {
                    case "pending", "resolving" -> copy.addProperty("approvalStatus", "waiting_for_approval");
                    case "denied" -> copy.addProperty("approvalStatus", "denied");
                    default -> {}
                }
            }
            mapped.add(copy);
        }
        if (commands.isEmpty()) return mapped;
        var result = new JsonArray();
        for (var value : mapped)
            if (!(value.isJsonObject() && shellApproval(value.getAsJsonObject())
                && commands.contains(text(object(value.getAsJsonObject(), "target"), "itemId")))) result.add(value);
        return result;
    }

    private static boolean shellApproval(JsonObject row) {
        return workKind(row).equals("approval") && shellTool(text(object(row, "target"), "toolName"));
    }

    static boolean shellTool(String name) { return name.equals("PowerShell"); }

    /** The call's command; a background one keeps it on the task it started. */
    private static String shellCommand(JsonObject row) {
        String command = text(object(row, "toolArgs"), "command");
        if (command.isBlank())
            for (var child : array(row, "childRows"))
                if (child.isJsonObject() && text(child.getAsJsonObject(), "taskType").equals("local_bash")) return text(child.getAsJsonObject(), "description");
        return command;
    }

    private static boolean summarizable(JsonObject row) {
        if (kind(row).equals("system")) return reasoning(row) && status(row).equals("completed");
        if (!kind(row).equals("work")) return false;
        String work = workKind(row);
        return !work.equals("approval") && !work.equals("question") && !work.equals("workflow");
    }

    private static boolean boundary(JsonObject row) {
        if (!kind(row).equals("conversation")) return false;
        return !(role(row).equals("user") && text(object(row, "turnRequest"), "status").equals("pending"));
    }

    private static List<JsonObject> closeStep(List<JsonObject> work) {
        if (work.isEmpty() || work.stream().noneMatch(row -> kind(row).equals("work"))) return List.copyOf(work);
        if (work.size() == 1) {
            var row = work.getFirst().deepCopy();
            row.addProperty("inClosedStep", true);
            return List.of(row);
        }
        return List.of(summary("step-summary", work));
    }

    private static List<JsonObject> bundles(List<JsonObject> work) {
        var out = new ArrayList<JsonObject>();
        var groups = new ArrayList<List<JsonObject>>();
        var concepts = new ArrayList<String>();
        var leadingThoughts = new ArrayList<JsonObject>();
        for (var row : work) {
            if (kind(row).equals("system")) {
                if (groups.isEmpty()) leadingThoughts.add(row);
                else groups.getLast().add(row);
                continue;
            }
            String concept = concept(row);
            if (!groups.isEmpty() && concepts.getLast().equals(concept)) groups.getLast().add(row);
            else {
                var group = new ArrayList<>(leadingThoughts);
                leadingThoughts.clear();
                group.add(row);
                groups.add(group);
                concepts.add(concept);
            }
        }
        out.addAll(leadingThoughts);
        for (var group : groups) out.add(group.size() == 1 ? group.getFirst() : summary("bundle-summary", group));
        return out;
    }

    private static JsonObject summary(String kind, List<JsonObject> rows) {
        var children = dedupe(rows);
        var first = children.getFirst();
        long startedAt = Long.MAX_VALUE, createdAt = Long.MIN_VALUE;
        String status = status(first), turnId = text(first, "turnId");
        for (var child : children) {
            startedAt = Math.min(startedAt, number(child, "startedAt"));
            createdAt = Math.max(createdAt, number(child, "createdAt"));
            status = mergeStatus(status, status(child));
            if (!turnId.equals(text(child, "turnId"))) turnId = "";
        }
        var row = new JsonObject();
        row.addProperty("id", String.join(":", text(first, "threadId"), turnId.isEmpty() ? "thread" : turnId, "work-summary", text(first, "id")));
        row.addProperty("kind", kind);
        row.addProperty("status", status);
        row.addProperty("startedAt", startedAt);
        row.addProperty("createdAt", createdAt);
        var array = new JsonArray();
        children.forEach(array::add);
        row.add("children", array);
        return row;
    }

    private static String mergeStatus(String left, String right) {
        for (String status : new String[]{"error", "pending", "interrupted"})
            if (left.equals(status) || right.equals(status)) return status;
        return "completed";
    }

    /** Drops a read or search that repeats the one just before it. */
    private static List<JsonObject> dedupe(List<JsonObject> children) {
        String last = null;
        var out = new ArrayList<JsonObject>();
        for (var child : children) {
            String work = workKind(child);
            if (kind(child).equals("system")) { last = null; out.add(child); continue; }
            if (work.equals("file-read") || work.equals("search")) {
                var intents = intents(child);
                String key = intents.isEmpty() ? null : dedupeKey(intents.getFirst());
                if (key != null && key.equals(last)) continue;
                last = key;
                out.add(child);
                continue;
            }
            var intents = array(child, "activityIntents");
            if (!work.equals("command") || intents.isEmpty()) { last = null; out.add(child); continue; }
            boolean exploration = exploration(child);
            var kept = new JsonArray();
            for (var value : intents) {
                var intent = value.getAsJsonObject();
                if (type(intent).equals("unknown")) { kept.add(intent); continue; }
                String key = dedupeKey(intent);
                if (key != null && key.equals(last)) continue;
                kept.add(intent);
                last = key;
            }
            if (kept.size() == intents.size()) { out.add(child); continue; }
            boolean known = false;
            for (var value : kept) known |= !type(value.getAsJsonObject()).equals("unknown");
            if (exploration && !known) continue;
            var copy = child.deepCopy();
            copy.add("activityIntents", kept);
            out.add(copy);
        }
        return out;
    }

    private static String concept(JsonObject row) {
        return switch (workKind(row)) {
            case "command" -> exploration(row) ? "exploration" : "commands";
            case "file-read", "search" -> "exploration";
            case "plan-steps" -> "planUpdates";
            case "extension" -> "extensions";
            case "file-change" -> "fileChanges";
            case "delegation" -> "delegations";
            case "web-search", "web-fetch" -> "webResearch";
            case "image-generation" -> "imageGenerations";
            case "image-view" -> "imageViews";
            default -> "tools";
        };
    }

    // --- exploration intents

    /** What a read, search, or command did to explore; commands report their own. */
    private static List<JsonObject> intents(JsonObject row) {
        var out = new ArrayList<JsonObject>();
        switch (workKind(row)) {
            case "command" -> { for (var value : array(row, "activityIntents")) if (value.isJsonObject()) out.add(value.getAsJsonObject()); }
            case "file-read" -> {
                var intent = new JsonObject();
                intent.addProperty("type", "read");
                intent.addProperty("name", "fileRead");
                intent.addProperty("path", text(row, "path"));
                out.add(intent);
            }
            case "search" -> {
                var intent = new JsonObject();
                if (text(row, "mode").equals("content")) {
                    intent.addProperty("type", "search");
                    intent.addProperty("query", text(row, "query"));
                    intent.addProperty("path", text(row, "path"));
                } else {
                    intent.addProperty("type", "list_files");
                    intent.addProperty("path", text(row, "path").isEmpty() ? text(row, "query") : text(row, "path"));
                }
                out.add(intent);
            }
            default -> {}
        }
        return out;
    }

    private static boolean exploration(JsonObject row) {
        for (var intent : intents(row)) if (!type(intent).equals("unknown")) return true;
        return false;
    }

    private static String dedupeKey(JsonObject intent) {
        return switch (type(intent)) {
            case "read" -> "read:" + readTarget(intent);
            case "list_files" -> "list:" + text(intent, "path");
            case "search" -> "search:" + text(intent, "query") + "|" + text(intent, "path");
            default -> null;
        };
    }

    private static String readTarget(JsonObject intent) {
        return text(intent, "path").isEmpty() ? text(intent, "name") : text(intent, "path");
    }

    private static Title intentTitle(JsonObject intent, boolean pending, List<Part> decorations) {
        String path = text(intent, "path"), query = text(intent, "query");
        return switch (type(intent)) {
            case "read" -> new Title(pending ? "Reading" : "Read", compactReadTarget(readTarget(intent)), decorations);
            case "list_files" -> new Title(pending ? "Listing" : "Listed", path.isEmpty() ? "files" : "files in " + path, decorations);
            case "search" -> new Title(pending ? "Searching" : "Searched",
                !query.isEmpty() && !path.isEmpty() ? "for " + query + " in " + path
                    : !query.isEmpty() ? "for " + query : !path.isEmpty() ? "in " + path : "files", decorations);
            default -> new Title("", text(intent, "command"), decorations);
        };
    }

    /** A skill reads as its folder, so every SKILL.md is not just "SKILL.md". */
    private static String compactReadTarget(String path) {
        var segments = path.replace('\\', '/').split("/");
        int file = segments.length - 1;
        if (file < 0 || !segments[file].equals("SKILL.md")) return fileName(path);
        if (file >= 5 && segments[file - 4].equals("cache") && segments[file - 5].equals("plugins") && !segments[file - 2].isEmpty())
            return segments[file - 2] + "/SKILL.md";
        for (int i = file - 1; i >= 0; i--) if (!segments[i].isEmpty()) return segments[i] + "/SKILL.md";
        return fileName(path);
    }

    /** Inside a summary, an exploring command lists each thing it read or searched. */
    static List<Title> intentTitles(JsonObject row) {
        var titles = new ArrayList<Title>();
        if (!workKind(row).equals("command") || !text(row, "approvalStatus").isEmpty() || !exploration(row)) return titles;
        String status = status(row), last = null;
        var failure = status.equals("error") || status.equals("interrupted") ? List.of(statusPart(status, -1)) : List.<Part>of();
        for (var intent : intents(row)) {
            if (type(intent).equals("unknown")) continue;
            String key = dedupeKey(intent);
            if (key != null && key.equals(last)) continue;
            var decorations = new ArrayList<Part>();
            if (titles.isEmpty()) decorations.addAll(badges(row));
            decorations.addAll(failure);
            titles.add(intentTitle(intent, status.equals("pending"), decorations));
            last = key;
        }
        return titles;
    }

    // --- summaries

    private static final class Counts {
        int commands, delegations, extensions, lists, planUpdates, searches, tools, webFetches, webSearches, imageGenerations, imageViews;
        final Set<String> explored = new LinkedHashSet<>(), created = new LinkedHashSet<>(), deleted = new LinkedHashSet<>(),
            edited = new LinkedHashSet<>(), renamed = new LinkedHashSet<>();
        final List<String> explorationOrder = new ArrayList<>();
        void note(String kind) { if (!explorationOrder.contains(kind)) explorationOrder.add(kind); }
    }

    private static Counts count(List<JsonObject> work) {
        var counts = new Counts();
        for (var row : work) {
            switch (workKind(row)) {
                case "command" -> { if (exploration(row)) countExploration(row, counts); else counts.commands++; }
                case "file-read", "search" -> countExploration(row, counts);
                case "tool" -> counts.tools++;
                case "plan-steps" -> counts.planUpdates++;
                case "extension" -> counts.extensions++;
                case "file-change" -> {
                    var change = object(row, "change");
                    String identity = text(change, "movePath").isEmpty() ? text(change, "path") : text(change, "movePath");
                    switch (fileAction(change)) {
                        case "created" -> counts.created.add(identity);
                        case "deleted" -> counts.deleted.add(identity);
                        case "renamed" -> counts.renamed.add(identity);
                        default -> counts.edited.add(identity);
                    }
                }
                case "web-fetch" -> counts.webFetches++;
                case "web-search" -> counts.webSearches += Math.max(1, array(row, "queries").size());
                case "image-generation" -> counts.imageGenerations++;
                case "image-view" -> counts.imageViews++;
                case "delegation" -> counts.delegations++;
                default -> {}
            }
        }
        return counts;
    }

    private static void countExploration(JsonObject row, Counts counts) {
        for (var intent : intents(row)) {
            switch (type(intent)) {
                case "read" -> {
                    String identity = readTarget(intent);
                    if (!identity.isEmpty()) { counts.explored.add(identity); counts.note("files"); }
                }
                case "list_files" -> { counts.lists++; counts.note("lists"); }
                case "search" -> { counts.searches++; counts.note("searches"); }
                default -> {}
            }
        }
    }

    private static String explorationDetail(Counts counts) {
        var parts = new ArrayList<String>();
        for (String kind : counts.explorationOrder) {
            switch (kind) {
                case "files" -> { if (!counts.explored.isEmpty()) parts.add(plural(counts.explored.size(), "file", "files")); }
                case "searches" -> { if (counts.searches > 0) parts.add(plural(counts.searches, "search", "searches")); }
                default -> { if (counts.lists > 0) parts.add(plural(counts.lists, "list", "lists")); }
            }
        }
        return String.join(", ", parts);
    }

    private static String fileChangePhrase(Counts counts, boolean active) {
        String[][] actions = {{"created", "Creating", "Created"}, {"deleted", "Deleting", "Deleted"}, {"edited", "Editing", "Edited"}, {"renamed", "Renaming", "Renamed"}};
        int[] sizes = {counts.created.size(), counts.deleted.size(), counts.edited.size(), counts.renamed.size()};
        int present = 0, total = 0, only = -1;
        for (int i = 0; i < sizes.length; i++) if (sizes[i] > 0) { present++; total += sizes[i]; only = i; }
        if (present == 0) return null;
        if (present == 1) return actions[only][active ? 1 : 2] + " " + plural(sizes[only], "file", "files");
        return (active ? "Editing " : "Edited ") + plural(total, "file", "files");
    }

    private static String phrase(String category, Counts counts, String exploration, boolean active) {
        String run = active ? "Running " : "Ran ";
        return switch (category) {
            case "exploration" -> exploration.isEmpty() ? null : (active ? "Exploring " : "Explored ") + exploration;
            case "commands" -> counts.commands > 0 ? run + plural(counts.commands, "command", "commands") : null;
            case "fileChanges" -> fileChangePhrase(counts, active);
            case "webResearch" -> {
                var parts = new ArrayList<String>();
                if (counts.webSearches > 0) parts.add(plural(counts.webSearches, "search query", "search queries"));
                if (counts.webFetches > 0) parts.add(plural(counts.webFetches, "web page", "web pages"));
                yield parts.isEmpty() ? null : (active ? "Researching " : "Researched ") + String.join(", ", parts);
            }
            case "imageGenerations" -> counts.imageGenerations > 0 ? (active ? "Generating " : "Generated ") + plural(counts.imageGenerations, "image", "images") : null;
            case "imageViews" -> counts.imageViews > 0 ? (active ? "Viewing " : "Viewed ") + plural(counts.imageViews, "image", "images") : null;
            case "delegations" -> counts.delegations > 0 ? run + plural(counts.delegations, "subagent", "subagents") : null;
            case "tools" -> counts.tools > 0 ? run + plural(counts.tools, "tool", "tools") : null;
            case "planUpdates" -> counts.planUpdates == 0 ? null : active ? "Updating plan" : "Updated plan " + plural(counts.planUpdates, "time", "times");
            case "extensions" -> counts.extensions > 0 ? run + plural(counts.extensions, "plugin step", "plugin steps") : null;
            default -> null;
        };
    }

    /** "Waiting for approval on 2 commands" while every row in the run waits on the same decision. */
    private static String approvalLabel(List<JsonObject> work) {
        String status = null;
        int commands = 0, fileChanges = 0, tools = 0;
        for (var row : work) {
            String approval = text(row, "approvalStatus");
            switch (workKind(row)) {
                case "command" -> commands++;
                case "file-change" -> fileChanges++;
                case "tool" -> tools++;
                default -> { return null; }
            }
            if (approval.isEmpty()) return null;
            if (status == null) status = approval;
            else if (!status.equals(approval)) return null;
        }
        if (status == null) return null;
        var details = new ArrayList<String>();
        if (commands > 0) details.add(plural(commands, "command", "commands"));
        if (fileChanges > 0) details.add(plural(fileChanges, "file change", "file changes"));
        if (tools > 0) details.add(plural(tools, "tool", "tools"));
        return (status.equals("denied") ? "Denied " : "Waiting for approval on ") + String.join(", ", details);
    }

    private static Title summaryTitle(JsonObject row, boolean active) {
        var work = new ArrayList<JsonObject>();
        for (var child : children(row)) if (kind(child).equals("work")) work.add(child);
        var decorations = new ArrayList<Part>();
        int errors = 0, interrupted = 0;
        for (var child : children(row)) {
            if (status(child).equals("error")) errors++;
            if (status(child).equals("interrupted")) interrupted++;
        }
        var problems = new ArrayList<String>();
        if (errors > 0) problems.add(plural(errors, "error", "errors"));
        if (interrupted > 0) problems.add(interrupted + " interrupted");
        if (!problems.isEmpty()) decorations.add(new Part("(" + String.join(", ", problems) + ")", REMOVED));
        String approval = approvalLabel(work);
        if (approval != null) return split(approval, decorations);
        var counts = count(work);
        String exploration = explorationDetail(counts);
        var categories = new ArrayList<String>();
        for (var child : work) if (!categories.contains(concept(child))) categories.add(concept(child));
        var phrases = new ArrayList<String>();
        for (String category : categories) {
            String phrase = phrase(category, counts, exploration, active);
            if (phrase != null) phrases.add(phrases.isEmpty() ? phrase : Character.toLowerCase(phrase.charAt(0)) + phrase.substring(1));
        }
        if (phrases.isEmpty()) return new Title(active ? "Working" : "Worked", "", decorations);
        return split(String.join(", ", phrases), decorations);
    }

    private static Title split(String label, List<Part> decorations) {
        int space = label.indexOf(' ');
        return space < 0 ? new Title(label, "", decorations) : new Title(label.substring(0, space), label.substring(space + 1), decorations);
    }

    // --- titles

    static Title title(JsonObject row, boolean activeBundle) {
        return switch (kind(row)) {
            case "step-summary" -> summaryTitle(row, false);
            case "bundle-summary" -> summaryTitle(row, activeBundle);
            case "system" -> systemTitle(row);
            case "work" -> workTitle(row);
            default -> new Title(text(row, "title"), "", List.of());
        };
    }

    /** A message the game sent the agent, which the chat shows as the game's and not the player's: all of it inside <game> tags. */
    static boolean fromGame(String text) {
        return text.startsWith("<game>") && text.endsWith("</game>");
    }

    /** What a game message says, without its tags. */
    static String gameNote(String text) {
        return text.substring("<game>".length(), text.length() - "</game>".length()).strip();
    }

    /** A game note's first sentence or line, whichever ends first: its title while folded. */
    static String firstSentence(String note) {
        int end = note.indexOf('\n');
        if (end < 0) end = note.length();
        var sentence = java.util.regex.Pattern.compile("[.!?](?=\\s)").matcher(note);
        if (sentence.find() && sentence.start() < end) end = sentence.start() + 1;
        return note.substring(0, end).strip();
    }

    private static Title systemTitle(JsonObject row) {
        boolean pending = status(row).equals("pending");
        boolean compaction = text(row, "operationKind").equals("compaction");
        String title = reasoning(row) ? pending ? "Thinking…" : "Thought" : compaction && pending ? text(row, "title") + "…" : text(row, "title");
        var decorations = new ArrayList<Part>();
        if (text(row, "systemKind").equals("error") || status(row).equals("error")) decorations.add(statusPart("error", -1));
        else if (reasoning(row) || compaction && (pending || status(row).equals("completed"))) decorations.addAll(duration(row));
        return new Title(title, "", decorations);
    }

    private static Title workTitle(JsonObject row) {
        var presentation = object(row, "presentation");
        String status = status(row);
        return switch (workKind(row)) {
            case "command", "tool" -> executionTitle(row);
            case "file-change" -> fileChangeTitle(row);
            case "file-read" -> {
                if (!presentation.isEmpty()) yield presented(row, fileName(text(row, "path")));
                yield exploration(row) ? intentTitle(intents(row).getFirst(), status.equals("pending"), failure(row)) : new Title(status.equals("pending") ? "Reading" : "Read", text(row, "path"), List.of());
            }
            case "search" -> {
                if (!presentation.isEmpty()) yield presented(row, searchContent(row));
                yield exploration(row) ? intentTitle(intents(row).getFirst(), status.equals("pending"), failure(row)) : new Title(status.equals("pending") ? "Searching" : "Searched", searchContent(row), List.of());
            }
            case "web-search" -> {
                var queries = new ArrayList<String>();
                for (var query : array(row, "queries")) queries.add(query.getAsString());
                String content = String.join(", ", queries);
                if (!presentation.isEmpty()) yield presented(row, content);
                yield statusTitle(row, "Running web search:", "Ran web search:", "Interrupted web search:", content.isEmpty() ? "web search" : content);
            }
            case "web-fetch" -> presentation.isEmpty() ? statusTitle(row, "Fetching:", "Fetched:", "Interrupted fetch:", text(row, "url")) : presented(row, text(row, "url"));
            case "image-view" -> presentation.isEmpty() ? statusTitle(row, "Viewing image:", "Viewed image:", "Interrupted image view:", fileName(text(row, "path"))) : presented(row, fileName(text(row, "path")));
            case "image-generation" -> {
                if (!presentation.isEmpty()) yield presented(row, null);
                String label = switch (status) {
                    case "pending" -> "Generating image";
                    case "error" -> "Image generation failed";
                    case "interrupted" -> "Interrupted image generation";
                    default -> "Generated image";
                };
                yield new Title(label, "", status.equals("error") || status.equals("interrupted") ? List.of(statusPart(status, -1)) : duration(row));
            }
            case "delegation" -> {
                String description = text(row, "description");
                if (description.isEmpty()) description = text(row, "output").strip();
                if (description.isEmpty()) description = text(row, "toolName");
                if (!presentation.isEmpty()) yield presented(row, text(presentation, "title").isEmpty() ? description : text(presentation, "title"));
                String type = text(row, "subagentType");
                String verb = switch (status) {
                    case "pending" -> "Running subagent:";
                    case "error" -> "Failed subagent:";
                    case "interrupted" -> "Interrupted subagent:";
                    default -> "Ran subagent:";
                };
                yield new Title(verb, description + (type.isEmpty() ? "" : " (" + type + ")"), duration(row));
            }
            case "workflow" -> workflowTitle(row);
            case "approval" -> approvalTitle(row);
            case "question" -> questionTitle(row);
            case "form" -> switch (text(row, "lifecycle")) {
                case "pending" -> new Title(text(object(presentation, "label"), "pending"), "", List.of());
                case "cancelled" -> new Title(text(object(presentation, "label"), "completed"), "", List.of(statusPart("interrupted", -1)));
                default -> new Title(text(presentation, "title").isEmpty() ? text(object(presentation, "label"), "completed") : text(presentation, "title"), "", List.of());
            };
            case "plan-steps" -> {
                String content = activePlanStep(row);
                if (!presentation.isEmpty()) yield presented(row, text(presentation, "title").isEmpty() ? content : text(presentation, "title"));
                int done = 0;
                for (var step : array(row, "steps")) if (text(step.getAsJsonObject(), "status").equals("completed")) done++;
                yield new Title(status.equals("pending") ? "Updating plan" : "Updated plan",
                    content == null ? done + "/" + array(row, "steps").size() + " steps done" : content, duration(row));
            }
            case "extension" -> presented(row, null);
            default -> new Title(text(row, "workKind"), "", List.of());
        };
    }

    private static Title executionTitle(JsonObject row) {
        boolean command = workKind(row).equals("command");
        String status = displayStatus(row);
        var presentation = object(row, "presentation");
        if (!presentation.isEmpty() && !status.equals("waiting") && !status.equals("denied") && !command) return presented(row, null);
        String content = command ? text(row, "command") : toolCommand(text(row, "toolName"), object(row, "toolArgs"));
        if (command && exploration(row)) {
            var known = new ArrayList<JsonObject>();
            for (var intent : intents(row)) if (!type(intent).equals("unknown")) known.add(intent);
            if (known.size() == 1) {
                var intent = intentTitle(known.getFirst(), status.equals("pending"), List.of());
                String detail = (intent.verb() + " " + intent.rest()).strip();
                if (status.equals("denied")) return new Title("Permission denied:", detail, badges(row));
                if (status.equals("waiting")) return new Title("Waiting for approval", "to use " + detail, badges(row));
                var decorations = new ArrayList<>(badges(row));
                decorations.addAll(failure(row));
                return new Title(intent.verb(), intent.rest(), decorations);
            }
        }
        var decorations = new ArrayList<>(badges(row));
        return switch (status) {
            case "waiting" -> new Title("Waiting for approval", (command ? "to run " : "to use ") + content, decorations);
            case "denied" -> { decorations.addAll(duration(row)); yield new Title("Permission denied:", content, decorations); }
            case "pending" -> new Title(command ? "Running" : "Running tool:", content, decorations);
            case "error", "interrupted" -> { decorations.add(statusPart(status, elapsed(row))); yield new Title(command ? "Ran" : "Ran tool", content, decorations); }
            default -> { decorations.addAll(duration(row)); yield new Title(command ? "Ran" : "Ran tool", content, decorations); }
        };
    }

    private static Title fileChangeTitle(JsonObject row) {
        var change = object(row, "change");
        String action = fileAction(change), path = changePath(change);
        var stats = new ArrayList<Part>();
        var diff = object(change, "diffStats");
        long added = number(diff, "added"), removed = number(diff, "removed");
        if (added > 0) stats.add(new Part("+" + String.format("%,d", added), ADDED));
        if (removed > 0) stats.add(new Part("-" + String.format("%,d", removed), REMOVED));
        return switch (displayStatus(row)) {
            case "waiting" -> new Title("Waiting for approval", "to edit " + path, stats);
            case "denied" -> new Title("Permission denied:", path, stats);
            case "pending" -> new Title(presentTense(action), path, stats);
            case "error" -> new Title("Failed to " + infinitive(action), path, List.of(statusPart("error", -1)));
            case "interrupted" -> new Title("Interrupted while " + presentTense(action).toLowerCase(), path, List.of());
            default -> new Title(pastTense(action), path, stats);
        };
    }

    private static Title workflowTitle(JsonObject row) {
        String type = text(row, "taskType"), status = status(row);
        String subject = text(row, "description");
        String[] verbs;
        if (type.equals("local_bash")) verbs = new String[]{"Running background command:", "Ran background command:", "Background command failed:", "Background command interrupted:"};
        else if (type.equals("local_agent") || type.equals("local_subagent")) verbs = new String[]{"Running background agent:", "Ran background agent:", "Background agent failed:", "Background agent interrupted:"};
        else {
            verbs = new String[]{"Running workflow:", "Ran workflow:", "Failed workflow:", "Interrupted workflow:"};
            if (!text(row, "workflowName").isEmpty()) subject = text(row, "workflowName");
            var agents = array(object(row, "workflow"), "agents");
            if (!agents.isEmpty()) {
                int done = 0;
                for (var agent : agents) if (List.of("done", "failed", "skipped").contains(text(agent.getAsJsonObject(), "state"))) done++;
                subject += " (" + done + "/" + agents.size() + " agents)";
            }
        }
        String verb = switch (status) {
            case "pending" -> verbs[0];
            case "error" -> verbs[2];
            case "interrupted" -> verbs[3];
            default -> verbs[1];
        };
        return new Title(verb, subject, duration(row));
    }

    private static Title approvalTitle(JsonObject row) {
        String lifecycle = text(row, "lifecycle"), tool = text(object(row, "target"), "toolName");
        if (text(row, "approvalKind").equals("file-edit"))
            return lifecycle.equals("denied") ? new Title("Permission denied:", "file changes", List.of()) : new Title("Waiting for approval to edit", "files", List.of());
        String scope = switch (text(row, "grantScope")) {
            case "turn" -> " for this turn";
            case "session" -> " for this session";
            default -> "";
        };
        return switch (lifecycle) {
            case "pending" -> tool.isEmpty() ? new Title("Waiting for permissions", "", List.of()) : new Title("Waiting for permission", "to use " + tool, List.of());
            case "resolving" -> tool.isEmpty() ? new Title("Delivering permissions", "", List.of()) : new Title("Delivering permission", "to use " + tool, List.of());
            case "granted" -> tool.isEmpty() ? new Title("Permission granted" + scope, "", List.of()) : new Title("Permission granted" + scope + ":", tool, List.of());
            case "denied" -> tool.isEmpty() ? new Title("Permission denied", "", List.of()) : new Title("Permission denied:", tool, List.of());
            default -> {
                String reason = text(row, "statusReason").strip();
                yield new Title(tool.isEmpty() ? "Permission grant interrupted" : "Permission grant interrupted:",
                    (tool + (reason.isEmpty() ? "" : " (" + reason + ")")).strip(), List.of());
            }
        };
    }

    private static Title questionTitle(JsonObject row) {
        var questions = array(row, "questions");
        var question = questions.size() == 1 ? questions.get(0).getAsJsonObject() : null;
        String subject = question != null ? text(question, "prompt") : questions.size() + " questions";
        return switch (text(row, "lifecycle")) {
            case "pending" -> new Title(question != null ? "Waiting for answer" : "Waiting for answers to", subject, List.of());
            case "resolving" -> new Title(question != null ? "Delivering answer" : "Delivering answers to", subject, List.of());
            case "answered" -> {
                String answer = question == null ? "" : answerSummary(row, question);
                yield new Title("Answered", subject + (answer.isEmpty() ? "" : " - " + answer), List.of());
            }
            default -> new Title("Asked", subject, List.of(statusPart("interrupted", -1)));
        };
    }

    static String answerSummary(JsonObject row, JsonObject question) {
        var answer = object(object(row, "answers"), text(question, "id"));
        if (answer.isEmpty()) return "";
        var parts = new ArrayList<String>();
        for (var selected : array(answer, "selected")) {
            String value = selected.getAsString(), label = value;
            for (var option : array(question, "options"))
                if (text(option.getAsJsonObject(), "value").equals(value)) label = text(option.getAsJsonObject(), "label");
            parts.add(label);
        }
        if (!text(answer, "freeText").isEmpty()) parts.add(text(answer, "freeText"));
        return String.join(", ", parts);
    }

    private static Title presented(JsonObject row, String content) {
        var presentation = object(row, "presentation");
        String status = status(row);
        String verb = text(object(presentation, "label"), status.equals("pending") ? "pending" : "completed");
        String rest = content == null ? text(presentation, "title") : content;
        var decorations = new ArrayList<>(badges(row));
        if (status.equals("error") || status.equals("interrupted")) decorations.add(statusPart(status, elapsed(row)));
        else decorations.addAll(duration(row));
        return new Title(verb, rest, decorations);
    }

    private static Title statusTitle(JsonObject row, String pending, String completed, String interrupted, String content) {
        return switch (status(row)) {
            case "pending" -> new Title(pending, content, List.of());
            case "error" -> new Title(completed, content, List.of(statusPart("error", elapsed(row))));
            case "interrupted" -> new Title(interrupted, content, List.of(statusPart("interrupted", elapsed(row))));
            default -> new Title(completed, content, duration(row));
        };
    }

    private static String searchContent(JsonObject row) {
        String path = text(row, "path"), query = text(row, "query"), root = path.isEmpty() ? "" : " in " + path;
        return switch (text(row, "mode")) {
            case "content" -> "for " + query + root;
            case "path" -> "matching " + query + root;
            default -> !path.isEmpty() ? "in " + path : !query.isEmpty() ? "in " + query : "";
        };
    }

    private static String activePlanStep(JsonObject row) {
        for (var step : array(row, "steps"))
            if (text(step.getAsJsonObject(), "status").equals("active")) return text(step.getAsJsonObject(), "step");
        return text(row, "explanation").isEmpty() ? null : text(row, "explanation");
    }

    private static String toolCommand(String tool, JsonObject args) {
        if (args.isEmpty()) return tool;
        var parts = new ArrayList<String>();
        for (var entry : args.entrySet()) {
            var value = entry.getValue();
            String text = value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString().strip() : value.toString();
            parts.add(entry.getKey() + ": " + (text.length() > 40 ? text.substring(0, 37) + "..." : text));
        }
        return tool + " { " + String.join(", ", parts) + " }";
    }

    private static String displayStatus(JsonObject row) {
        return switch (text(row, "approvalStatus")) {
            case "waiting_for_approval" -> "waiting";
            case "denied" -> "denied";
            default -> status(row);
        };
    }

    private static List<Part> badges(JsonObject row) {
        var badge = object(object(row, "presentation"), "badge");
        return badge.isEmpty() || text(badge, "label").isEmpty() ? List.of() : List.of(new Part("(" + text(badge, "label") + ")", 0));
    }

    private static List<Part> failure(JsonObject row) {
        String status = status(row);
        return status.equals("error") || status.equals("interrupted") ? List.of(statusPart(status, -1)) : List.of();
    }

    private static Part statusPart(String status, long elapsed) {
        return new Part("(" + (elapsed > 1000 ? compactDuration(elapsed) + ", " : "") + status + ")", status.equals("error") ? REMOVED : 0);
    }

    /** Durations under a second are not worth reading; running rows have none yet. */
    private static List<Part> duration(JsonObject row) {
        long elapsed = elapsed(row);
        return elapsed > 1000 ? List.of(new Part("(" + compactDuration(elapsed) + ")", 0)) : List.of();
    }

    private static long elapsed(JsonObject row) {
        return completed(row) ? number(row, "completedAt") - number(row, "startedAt") : -1;
    }

    static boolean completed(JsonObject row) {
        var value = row.get("completedAt");
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber();
    }

    static String compactDuration(long millis) {
        if (millis < 1000) return Math.max(0, millis) + "ms";
        long seconds = Math.round(millis / 1000.0);
        if (seconds < 60) return seconds + "s";
        var parts = new ArrayList<String>();
        if (seconds >= 3600) parts.add(seconds / 3600 + "h");
        if (seconds % 3600 / 60 > 0) parts.add(seconds % 3600 / 60 + "m");
        if (seconds % 60 > 0) parts.add(seconds % 60 + "s");
        return String.join(" ", parts);
    }

    // --- file changes

    private static String fileAction(JsonObject change) {
        if (!text(change, "movePath").isEmpty()) {
            var diff = object(change, "diffStats");
            return substantiveDiff(text(change, "diff"), number(diff, "added") + number(diff, "removed")) ? "edited" : "renamed";
        }
        String kind = text(change, "kind").toLowerCase().replaceAll("[^a-z0-9]", "");
        if (kind.contains("add") || kind.contains("create")) return "created";
        if (kind.contains("delete") || kind.contains("remove")) return "deleted";
        return "edited";
    }

    private static boolean substantiveDiff(String diff, long stats) {
        if (diff.isEmpty()) return stats > 0;
        for (String line : diff.split("\n")) {
            if (line.startsWith("+++ ") || line.startsWith("--- ")) continue;
            if (line.startsWith("+") || line.startsWith("-")) return true;
        }
        return false;
    }

    private static String changePath(JsonObject change) {
        String path = fileName(text(change, "path")), moved = text(change, "movePath");
        if (moved.isEmpty()) return path;
        return fileAction(change).equals("edited") ? fileName(moved) : path + " → " + fileName(moved);
    }

    private static String pastTense(String action) {
        return switch (action) { case "created" -> "Created"; case "deleted" -> "Deleted"; case "renamed" -> "Renamed"; default -> "Edited"; };
    }

    private static String presentTense(String action) {
        return switch (action) { case "created" -> "Creating"; case "deleted" -> "Deleting"; case "renamed" -> "Renaming"; default -> "Editing"; };
    }

    private static String infinitive(String action) {
        return switch (action) { case "created" -> "create"; case "deleted" -> "delete"; case "renamed" -> "rename"; default -> "edit"; };
    }

    // --- expansion

    static boolean expandable(JsonObject row) {
        return switch (kind(row)) {
            case "system" -> row.has("contentDeferred") || !text(row, "detail").isBlank();
            case "step-summary", "bundle-summary" -> !children(row).isEmpty();
            case "turn" -> true;
            case "work" -> switch (workKind(row)) {
                case "web-search", "web-fetch", "approval", "file-read", "search" -> false;
                case "image-generation" -> !status(row).equals("pending") || !text(row, "path").isEmpty() || !text(row, "error").isEmpty();
                case "question" -> text(row, "lifecycle").equals("answered") || text(row, "lifecycle").equals("resolving");
                case "form", "extension" -> !text(object(row, "presentation"), "detail").isBlank();
                case "command" -> !exploration(row);
                case "plan-steps" -> !array(row, "steps").isEmpty();
                case "delegation" -> !row.has("childRows") || row.get("childRows").isJsonNull() || !array(row, "childRows").isEmpty() || !text(row, "output").isBlank();
                case "workflow" -> !object(row, "workflow").isEmpty() || !text(row, "summary").isEmpty() || !text(row, "error").isEmpty();
                default -> true;
            };
            default -> false;
        };
    }

    /** The newest thing the agent produced, skipping the user's own messages. */
    static JsonObject frontier(List<JsonObject> rows) {
        for (int i = rows.size() - 1; i >= 0; i--)
            if (!(kind(rows.get(i)).equals("conversation") && role(rows.get(i)).equals("user"))) return rows.get(i);
        return null;
    }

    /** While a scope runs, its frontier opens if it is a live bundle, a pending system row, or a subagent. */
    static boolean opensAtFrontier(JsonObject row) {
        if (!expandable(row)) return false;
        return switch (kind(row)) {
            case "system" -> status(row).equals("pending");
            case "bundle-summary" -> true;
            case "work" -> workKind(row).equals("delegation") || workKind(row).equals("image-view")
                || workKind(row).equals("workflow") && status(row).equals("pending");
            default -> false;
        };
    }

    /** A system error that ends a scope opens so its detail is seen. */
    static boolean opensAtEnd(JsonObject row) {
        return expandable(row) && kind(row).equals("system") && status(row).equals("error");
    }

    /** Finished rows recede; running rows and warnings stay at full strength. */
    static boolean past(JsonObject row) {
        return switch (kind(row)) {
            case "system" -> !List.of("warning", "deprecation").contains(text(row, "operationKind")) && status(row).equals("completed");
            case "work" -> status(row).equals("completed") || status(row).equals("error");
            case "turn", "bundle-summary", "step-summary" -> status(row).equals("completed");
            default -> false;
        };
    }

    // --- fields

    static List<JsonObject> children(JsonObject row) {
        var out = new ArrayList<JsonObject>();
        for (JsonElement child : array(row, "children")) if (child.isJsonObject()) out.add(child.getAsJsonObject());
        return out;
    }

    private static boolean reasoning(JsonObject row) {
        return text(row, "systemKind").equals("operation") && text(row, "operationKind").equals("reasoning");
    }

    static String kind(JsonObject row) { return text(row, "kind"); }
    static String workKind(JsonObject row) { return text(row, "workKind"); }
    static String status(JsonObject row) { return text(row, "status"); }
    private static String role(JsonObject row) { return text(row, "role"); }
    private static String type(JsonObject intent) { return text(intent, "type"); }

    static String fileName(String path) {
        String normalized = path.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1);
        return name.isEmpty() ? path : name;
    }

    private static String plural(long count, String singular, String plural) { return count + " " + (count == 1 ? singular : plural); }
    private static String text(JsonObject object, String key) { return AgentModels.text(object, key); }
    private static JsonObject object(JsonObject object, String key) { return AgentModels.object(object, key); }
    private static JsonArray array(JsonObject object, String key) { return AgentModels.array(object, key); }

}
