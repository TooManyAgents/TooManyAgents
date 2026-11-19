package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import net.minecraft.client.Minecraft;

/**
 * An approval or question waiting on you, and your answer so far. The game chat's buttons and the agent chat answer
 * the same one, so an answer started in either carries on in the other.
 */
final class AgentRequest {
    /** Minecraft's gold: an agent waiting on you. */
    static final int GOLD = 0xFFFFAA00;

    /** One choice: a decision, an option or Other. */
    record Choice(String label, String description, boolean checked, Runnable pick) {}

    private static final class Answer {
        final Set<String> selected = new LinkedHashSet<>();
        boolean other;
        String text = "";
    }

    // Recent requests by interaction id, so both views find the same answers.
    private static final Map<String, AgentRequest> OPEN = new LinkedHashMap<>(16, 0.75F, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, AgentRequest> eldest) { return size() > 32; }
    };

    private JsonObject interaction;
    private BiFunction<JsonObject, JsonObject, CompletableFuture<Void>> respond;
    private Runnable changed;
    private int page;
    private final Map<String, Answer> answers = new HashMap<>();
    private boolean sending, sent;
    private String error;
    // What was sent, once it went.
    private JsonObject resolution;

    private AgentRequest() {}

    /**
     * The request for this interaction, sent with respond; changed runs when sending settles. Each view calls this as
     * it shows the request, so the latest interaction, and the view showing it, are the ones used.
     */
    static AgentRequest of(JsonObject interaction, BiFunction<JsonObject, JsonObject, CompletableFuture<Void>> respond, Runnable changed) {
        var request = OPEN.computeIfAbsent(AgentModels.text(interaction, "id"), unused -> new AgentRequest());
        request.interaction = interaction;
        request.respond = respond;
        request.changed = changed;
        return request;
    }

    String id() { return AgentModels.text(interaction, "id"); }

    boolean approval() { return AgentInteractions.kind(interaction).equals("approval"); }

    private JsonArray questions() { return AgentInteractions.questions(interaction); }

    /** The open question, or null for an approval or a form we can't show. */
    JsonObject question() {
        var questions = questions();
        if (approval() || questions.isEmpty()) return null;
        page = Math.clamp(page, 0, questions.size() - 1);
        return questions.get(page).getAsJsonObject();
    }

    /** Whether one pick answers it: an approval, or a lone question with one choice to make. */
    boolean oneClick() {
        var question = question();
        return approval() || question != null && questions().size() == 1 && !flag(question, "multiSelect") && !AgentModels.array(question, "options").isEmpty();
    }

    /** "Approval", "Question", or "Question 2 of 3". */
    String heading() {
        int count = questions().size();
        return approval() ? "Approval" : count > 1 ? "Question " + (page + 1) + " of " + count : "Question";
    }

    /**
     * What a request was answered with, if it was answered from this game: the decision, or the options chosen and
     * anything written. Blank otherwise; BB's list of what waits on you doesn't keep answers.
     */
    static String answered(String id) {
        var request = OPEN.get(id);
        if (request == null || !request.sent) return "";
        if (request.approval()) return switch (AgentModels.text(request.resolution, "decision")) {
            case "allow_once" -> "allowed";
            case "allow_for_session" -> "allowed for this session";
            case "deny" -> "denied";
            default -> "";
        };
        var answers = AgentModels.object(request.resolution, "answers");
        var parts = new ArrayList<String>();
        for (var asked : request.questions()) {
            var question = asked.getAsJsonObject();
            var given = AgentModels.object(answers, AgentModels.text(question, "id"));
            for (var selected : AgentModels.array(given, "selected")) {
                String label = selected.getAsString();
                for (var option : AgentModels.array(question, "options"))
                    if (AgentModels.text(option.getAsJsonObject(), "value").equals(label)) label = AgentModels.text(option.getAsJsonObject(), "label");
                parts.add(label);
            }
            String written = AgentModels.text(given, "freeText");
            if (!written.isBlank()) parts.add(written);
        }
        return String.join(", ", parts).replaceAll("\\s+", " ");
    }

    /** Whether an answer to this request is on its way. */
    static boolean answering(String id) {
        var request = OPEN.get(id);
        return request != null && request.sending;
    }

    /** Forgets every answer, for a chat preview that reuses its interactions' ids. */
    static void forget() { OPEN.clear(); }

    /** The question you're on in a request, 0 before you've started it. */
    static int page(String id) {
        var request = OPEN.get(id);
        return request == null ? 0 : request.page;
    }

    /** What's asked, in full: the approval's reason and subject, the open question, or the form's title. */
    String text() { return AgentInteractions.said(interaction); }

    /** A line under what's asked: how to answer, or that it can't be answered here. */
    String note() {
        var question = question();
        if (question != null) return flag(question, "multiSelect") ? "Select all that apply" : null;
        return approval() ? null : "Open this interaction in BB.";
    }

    boolean editable() { return !sending && !sent && !AgentModels.text(interaction, "status").equals("resolving"); }

    boolean sending() { return sending; }

    String error() { return error; }

    private Answer answer(JsonObject question) {
        return answers.computeIfAbsent(AgentModels.text(question, "id"), unused -> new Answer());
    }

    private static boolean flag(JsonObject question, String key) {
        return question.has(key) && question.get(key).isJsonPrimitive() && question.get(key).getAsBoolean();
    }

    /** Whether the open question's answer is written: Other is chosen, or there is nothing else to choose. */
    boolean writing() {
        var question = question();
        return question != null && flag(question, "allowFreeText") && (answer(question).other || AgentModels.array(question, "options").isEmpty());
    }

    String written() { var question = question(); return question == null ? "" : answer(question).text; }

    void write(String text) { var question = question(); if (question != null) answer(question).text = text; }

    private boolean answered(JsonObject question) {
        var answer = answer(question);
        if (flag(question, "allowFreeText") && (answer.other || AgentModels.array(question, "options").isEmpty())) return !answer.text.isBlank();
        return !answer.selected.isEmpty();
    }

    /** Whether Enter has something to do: Next, or Submit on the last question. */
    boolean ready() { var question = question(); return question != null && editable() && answered(question); }

    boolean last() { return page >= questions().size() - 1; }

    boolean canGoBack() { return question() != null && page > 0; }

    List<Choice> choices() {
        var choices = new ArrayList<Choice>();
        if (approval()) {
            var decisions = AgentModels.array(AgentModels.object(interaction, "payload"), "availableDecisions");
            if (decisions.isEmpty()) for (String decision : new String[] {"allow_once", "allow_for_session", "deny"}) decisions.add(decision);
            for (var value : decisions) {
                String decision = value.getAsString();
                choices.add(new Choice(AgentInteractions.decisionLabel(decision), "", false,
                    () -> send(AgentInteractions.approvalResolution(interaction, decision))));
            }
            return choices;
        }
        var question = question();
        if (question == null) return choices;
        var answer = answer(question);
        boolean multi = flag(question, "multiSelect");
        var available = new HashSet<String>();
        for (var item : AgentModels.array(question, "options")) {
            var option = item.getAsJsonObject();
            String value = AgentModels.text(option, "value"), label = AgentModels.text(option, "label");
            String description = AgentModels.text(option, "description");
            available.add(value);
            choices.add(new Choice(label, description.equals(label) ? "" : description, answer.selected.contains(value), () -> {
                if (multi) { if (!answer.selected.remove(value)) answer.selected.add(value); return; }
                // One choice answers the question.
                answer.selected.clear();
                answer.other = false;
                answer.selected.add(value);
                next();
            }));
        }
        answer.selected.retainAll(available);
        if (flag(question, "allowFreeText") && !available.isEmpty()) choices.add(new Choice("Other", "", answer.other, () -> {
            answer.other = multi ? !answer.other : true;
            if (answer.other && !multi) answer.selected.clear();
        }));
        return choices;
    }

    /** Picks a choice, if it can be picked now. */
    void pick(Choice choice) { if (editable()) choice.pick().run(); }

    /** Next, or on the last question, Submit. */
    void next() {
        if (!ready()) return;
        var questions = questions();
        if (page < questions.size() - 1) { page++; return; }
        var result = new JsonObject();
        for (int i = 0; i < questions.size(); i++) {
            var question = questions.get(i).getAsJsonObject();
            if (!answered(question)) { page = i; return; }
            var answer = answer(question);
            boolean written = flag(question, "allowFreeText") && (answer.other || AgentModels.array(question, "options").isEmpty());
            var entry = new JsonObject();
            var selected = new JsonArray();
            if (!written || flag(question, "multiSelect")) for (String value : answer.selected) selected.add(value);
            entry.add("selected", selected);
            if (written) entry.addProperty("freeText", answer.text.strip());
            result.add(AgentModels.text(question, "id"), entry);
        }
        send(AgentInteractions.questionAnswer(interaction, result));
    }

    void back() { if (canGoBack()) page--; }

    private void send(JsonObject resolution) {
        if (!editable()) return;
        sending = true;
        error = null;
        CompletableFuture<Void> operation;
        try { operation = respond.apply(interaction, resolution); }
        catch (RuntimeException failure) { operation = CompletableFuture.failedFuture(failure); }
        operation.whenComplete((unused, failure) -> Minecraft.getInstance().execute(() -> {
            sending = false;
            // Kept, answered, until the agent's view drops it, so neither view starts it over meanwhile.
            if (failure == null) { sent = true; this.resolution = resolution; }
            else error = Errors.couldNot("answer", failure);
            changed.run();
        }));
    }
}
