package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

/** Native BB interaction and queued-message text for Minecraft widgets. */
public final class AgentInteractions {
    private AgentInteractions() {}

    /** The interaction an agent is waiting on you for, approvals first; null when there's none. */
    public static JsonObject pending(JsonObject agent) { return pending(AgentModels.interactions(agent)); }

    static JsonObject pending(JsonArray interactions) {
        JsonObject first = null;
        for (var value : interactions) {
            var item = value.getAsJsonObject();
            if (!AgentModels.text(item, "status").equals("pending")) continue;
            if (kind(item).equals("approval")) return item;
            if (first == null) first = item;
        }
        return first;
    }

    /** "approval", or "question" for anything else that waits on an answer. */
    public static String kind(JsonObject interaction) {
        return AgentModels.text(AgentModels.object(interaction, "payload"), "kind").equals("approval") ? "approval" : "question";
    }

    /** What the agent asks: an approval's reason and subject, the question you're on, or a form's title. */
    public static String said(JsonObject interaction) {
        if (kind(interaction).equals("approval")) return approvalLine(interaction);
        var questions = questions(interaction);
        if (questions.isEmpty()) return AgentModels.text(AgentModels.object(interaction, "payload"), "title");
        int page = Math.min(AgentRequest.page(AgentModels.text(interaction, "id")), questions.size() - 1);
        return AgentModels.text(questions.get(page).getAsJsonObject(), "prompt");
    }

    /** The question with its options, for a voice that would otherwise make some up. */
    public static String saidAloud(JsonObject interaction) {
        var options = AgentModels.array(questions(interaction).get(0).getAsJsonObject(), "options").asList().stream().map(each -> AgentModels.text(each.getAsJsonObject(), "label")).toList();
        String asked = said(interaction);
        if (options.isEmpty()) return asked;
        int last = options.size() - 1;
        return asked + " " + (last == 0 ? "" : String.join(", ", options.subList(0, last)) + " or ") + options.get(last) + "?";
    }

    /** A pending question's normalized questions; empty for anything else. */
    static JsonArray questions(JsonObject interaction) {
        var payload = AgentModels.object(interaction, "payload");
        if (AgentModels.text(payload, "kind").equals("user_question")) return AgentModels.array(payload, "questions");
        var questions = new JsonArray();
        if (!codexQuestion(interaction)) return questions;
        // Codex asks through BB's own form. Its ids mirror BB's: question-N, option-N, one choice, free text allowed.
        var asked = AgentModels.array(AgentModels.object(payload, "data"), "questions");
        for (int i = 0; i < asked.size(); i++) {
            var source = asked.get(i).getAsJsonObject();
            var options = new JsonArray();
            var labels = AgentModels.array(source, "options");
            for (int j = 0; j < labels.size(); j++) {
                var option = new JsonObject();
                option.addProperty("value", "option-" + (j + 1));
                option.addProperty("label", labels.get(j).getAsString());
                options.add(option);
            }
            var question = new JsonObject();
            question.addProperty("id", "question-" + (i + 1));
            question.addProperty("prompt", AgentModels.text(source, "title"));
            question.addProperty("multiSelect", false);
            question.addProperty("allowFreeText", true);
            question.add("options", options);
            questions.add(question);
        }
        return questions;
    }

    /** A question's answers in the shape its interaction takes: BB's resolution, or the value for Codex's form. */
    static JsonObject questionAnswer(JsonObject interaction, JsonObject answers) {
        var answer = new JsonObject();
        if (!codexQuestion(interaction)) answer.addProperty("kind", "user_answer");
        answer.add("answers", answers);
        return answer;
    }

    /** Whether what the player says aloud can answer this: it asks one thing, and isn't an approval. */
    public static boolean answeredAloud(JsonObject interaction) { return !kind(interaction).equals("approval") && questions(interaction).size() == 1; }

    /**
     * Answers a pending question with what the player said aloud, when their words do: they plainly choose one of its
     * options, or say anything else, such as "anything but oak", and it takes an answer as written. A question back isn't
     * an answer. Null when they don't answer it.
     */
    public static CompletableFuture<Void> answerSpoken(AgentUiAccess access, String agentId, JsonObject interaction, String spoken) {
        if (!answeredAloud(interaction)) return null;
        var question = questions(interaction).get(0).getAsJsonObject();
        String said = words(spoken), rest = said, picked = null;
        // The options they named. One whose words are part of another they named, as "oak" is of "dark oak", isn't one.
        var labels = new java.util.ArrayList<String>();
        for (var each : AgentModels.array(question, "options")) {
            String label = words(AgentModels.text(each.getAsJsonObject(), "label"));
            if (!label.isEmpty() && (" " + said + " ").contains(" " + label + " ")) labels.add(label);
        }
        int named = 0;
        for (var each : AgentModels.array(question, "options")) {
            String label = words(AgentModels.text(each.getAsJsonObject(), "label"));
            if (!labels.contains(label) || labels.stream().anyMatch(other -> !other.equals(label) && (" " + other + " ").contains(" " + label + " "))) continue;
            picked = AgentModels.text(each.getAsJsonObject(), "value");
            rest = (" " + said + " ").replace(" " + label + " ", " ").strip();
            named++;
        }
        boolean asks = spoken.strip().endsWith("?"), chose = named == 1 && !asks && CHOOSING.matcher(rest).matches();
        asks |= !chose && QUESTION.matcher(rest).matches();
        var entry = new JsonObject();
        var selected = new JsonArray();
        if (chose) selected.add(picked);
        else if (!asks && AgentModels.flag(question, "allowFreeText")) entry.addProperty("freeText", spoken.strip());
        else return null;
        entry.add("selected", selected);
        var answers = new JsonObject();
        answers.add(AgentModels.text(question, "id"), entry);
        return respond(access, agentId, interaction, questionAnswer(interaction, answers));
    }

    private static String words(String text) { return text.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip(); }

    // As words() leaves them: all a choice may have besides the option's own words, as in "let's go with oak", and a question's first word.
    private static final java.util.regex.Pattern CHOOSING = java.util.regex.Pattern.compile(
        "((yes|yeah|yep|ok|okay|sure|um|uh|please|thanks|i|we|you|let s|d|ll|want|would|like|prefer|go|do|use|pick|choose|take|make|with|for|to|it|that|the|a|an|one|option|just|then)( |$))*");
    private static final java.util.regex.Pattern QUESTION = java.util.regex.Pattern.compile("(what|which|why|how|is|are|does|do|can|should)( .*)?");

    /** Sends a resolution, or submits Codex's form. */
    static CompletableFuture<Void> respond(AgentUiAccess access, String agentId, JsonObject interaction, JsonObject answer) {
        String id = AgentModels.text(interaction, "id");
        return codexQuestion(interaction) ? access.submitForm(agentId, id, answer) : access.respond(agentId, id, answer);
    }

    private static boolean codexQuestion(JsonObject interaction) {
        var origin = AgentModels.object(interaction, "origin");
        return AgentModels.text(origin, "pluginId").equals("provider-codex") && AgentModels.text(origin, "rendererId").equals("async-question");
    }

    static String decisionLabel(String decision) {
        return switch (decision) {
            case "allow_once" -> "Allow once";
            case "allow_for_session" -> "Allow for this session";
            case "deny" -> "Deny";
            default -> decision;
        };
    }

    static JsonObject approvalResolution(JsonObject interaction, String decision) {
        var result = new JsonObject();
        result.addProperty("decision", decision);
        if (!decision.equals("deny")) {
            var subject = AgentModels.object(AgentModels.object(interaction, "payload"), "subject");
            String kind = AgentModels.text(subject, "kind");
            // Command and file-change permissions apply only to session approvals.
            var grant = kind.equals("permission_grant") ? subject.get("permissions")
                : decision.equals("allow_for_session") && (kind.equals("command") || kind.equals("file_change"))
                    ? subject.get("sessionGrant") : null;
            result.add("grantedPermissions", grant == null ? com.google.gson.JsonNull.INSTANCE : grant.deepCopy());
        }
        return result;
    }

    private static String approvalDetails(JsonObject interaction) {
        var payload = AgentModels.object(interaction, "payload");
        var subject = AgentModels.object(payload, "subject");
        var parts = new ArrayList<String>();
        for (String key : new String[]{"command", "cwd", "writeScope", "plan", "planFilePath", "tool", "toolName"}) {
            String text = AgentModels.text(subject, key);
            if (!text.isBlank()) parts.add(text);
        }
        var presentation = AgentModels.object(subject, "presentation");
        for (String key : new String[]{"title", "detail"}) {
            String text = AgentModels.text(presentation, key);
            if (!text.isBlank()) parts.add(text);
        }
        String permissions = permissionsText(AgentModels.object(subject, "permissions"));
        if (!permissions.isBlank()) parts.add(permissions);
        String reason = AgentModels.text(payload, "reason");
        if (!reason.isBlank()) parts.add(reason);
        return parts.isEmpty() ? AgentModels.text(subject, "kind") : String.join("\n\n", parts);
    }

    /** The reason, then what approving grants, so nothing is granted unseen. */
    private static String approvalLine(JsonObject interaction) { return approval(interaction, approvalSubject(interaction).replaceAll("\n+", ", ")); }

    /** The same with its lines as they are, where there is room for them. */
    static String approvalText(JsonObject interaction) { return approval(interaction, approvalSubject(interaction)); }

    private static String approval(JsonObject interaction, String subject) {
        String reason = AgentModels.text(AgentModels.object(interaction, "payload"), "reason");
        if (reason.isBlank()) return subject;
        if (subject.isBlank()) return reason;
        return reason + (reason.matches(".*[.!?:]") ? "" : ":") + (subject.contains("\n") ? "\n" : " ") + subject;
    }

    private static String approvalSubject(JsonObject interaction) {
        var subject = AgentModels.object(AgentModels.object(interaction, "payload"), "subject");
        return switch (AgentModels.text(subject, "kind")) {
            case "command" -> unwrapShell(AgentModels.text(subject, "command"));
            case "file_change" -> "Edit files" + (AgentModels.text(subject, "writeScope").isBlank() ? "" : " in " + AgentModels.text(subject, "writeScope"));
            case "permission_grant" -> {
                String tool = AgentModels.text(subject, "toolName"), reason = AgentModels.text(AgentModels.object(interaction, "payload"), "reason");
                String granted = permissionsText(AgentModels.object(subject, "permissions"));
                // Claude Code may give a PowerShell call's command as its reason; that shows alone, as a Bash call's command does.
                if (!reason.isBlank()) yield ChatTimeline.shellTool(tool) ? "" : granted;
                yield "Use " + (tool.isBlank() ? "a tool" : tool) + (granted.isBlank() ? "" : "\n" + granted);
            }
            case "plan" -> "Approve the plan";
            case "tool_use" -> AgentModels.text(AgentModels.object(subject, "presentation"), "title").isBlank()
                ? AgentModels.text(subject, "tool") : AgentModels.text(AgentModels.object(subject, "presentation"), "title");
            default -> approvalDetails(interaction);
        };
    }

    /** {@code /bin/zsh -lc 'curl example.com'} as {@code curl example.com}. Only for an installed shell: ./sh could be anything. */
    private static String unwrapShell(String command) {
        var match = java.util.regex.Pattern.compile("^/[\\w./-]*bin/(?:ba|z)?sh -l?c '(.*)'$", java.util.regex.Pattern.DOTALL).matcher(command);
        return match.matches() ? match.group(1).replace("'\\''", "'") : command;
    }

    /** BB permission grants as plain lines, e.g. "Network access" or "Write: /path". */
    private static String permissionsText(JsonObject permissions) {
        var lines = new ArrayList<String>();
        var network = AgentModels.object(permissions, "network");
        if (network.has("enabled") && network.get("enabled").isJsonPrimitive() && network.get("enabled").getAsBoolean()) lines.add("Network access");
        var files = AgentModels.object(permissions, "fileSystem");
        for (String key : new String[]{"read", "write"})
            for (var path : AgentModels.array(files, key))
                lines.add((key.equals("read") ? "Read: " : "Write: ") + path.getAsString());
        return String.join("\n", lines);
    }
}
