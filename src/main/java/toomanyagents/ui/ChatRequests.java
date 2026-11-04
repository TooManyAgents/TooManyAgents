package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

/**
 * Approvals and questions waiting on the player, docked above the composer like BB's prompt stack. The oldest is
 * shown and the rest peek out beneath it, like the queue. Choices look like the composer's lists: number keys pick
 * them, and a form asks its questions one at a time.
 */
final class ChatRequests {
    private static final int ROW = 12, PAD = 6, MAX_BODY = 6, SLIVER = 3, DEPTH = 3, SLIVER_TINT = 0x38FFFFFF;
    private record Hit(int x0, int y0, int x1, int y1, Runnable action) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }
    /** One choice row: a decision, an option or Other. */
    private record Choice(String label, String description, boolean checked, Runnable pick) {}

    private static final class Answer {
        final Set<String> selected = new LinkedHashSet<>();
        boolean other;
        String text = "";
    }
    private static final class Form {
        int page;
        final Map<String, Answer> answers = new HashMap<>();
    }

    private final BiFunction<JsonObject, JsonObject, CompletableFuture<Void>> respond;
    private final BooleanSupplier usable, keys;
    private final Runnable relayout;
    private final List<Hit> hits = new ArrayList<>();
    private final Map<String, Form> forms = new HashMap<>();
    private final Set<String> sending = new HashSet<>();
    private final Map<String, String> errors = new HashMap<>();
    private List<JsonObject> pending = List.of();
    private Font font;
    private int width;
    private ChatInput editor;
    private String editorFor = "";
    private boolean focused, skipChar;

    /**
     * @param respond sends a resolution; the future settles when the agent's state has it
     * @param usable whether the agent can be answered at all
     * @param keys whether number keys reach the choices rather than the composer
     */
    ChatRequests(BiFunction<JsonObject, JsonObject, CompletableFuture<Void>> respond, BooleanSupplier usable, BooleanSupplier keys, Runnable relayout) {
        this.respond = respond;
        this.usable = usable;
        this.keys = keys;
        this.relayout = relayout;
    }

    /** Takes the agent's interactions; returns the height the dock will draw. */
    int layout(Font font, JsonArray interactions, int width) {
        this.font = font;
        this.width = width;
        var waiting = new ArrayList<JsonObject>();
        for (var item : interactions) {
            var interaction = item.getAsJsonObject();
            String status = AgentModels.text(interaction, "status");
            if (status.equals("pending") || status.equals("resolving")) waiting.add(interaction);
        }
        pending = waiting;
        var ids = new HashSet<String>();
        for (var interaction : pending) ids.add(id(interaction));
        forms.keySet().retainAll(ids);
        errors.keySet().retainAll(ids);
        editor();
        if (pending.isEmpty()) return 0;
        return openHeight(pending.get(0)) + slivers();
    }

    /** True while keys belong to an answer being written rather than the composer. */
    boolean focused() { return focused && editor != null; }

    void blur() { focused = false; if (editor != null) editor.setFocused(false); }

    /**
     * Starts writing the open question's answer, as choosing Other does, after answers: those already given elsewhere,
     * one per question in order, as the quick card gives them.
     */
    void write(JsonObject answers) {
        var interaction = openInteraction();
        if (interaction == null || approval(interaction)) return;
        var questions = AgentInteractions.questions(interaction);
        for (var item : questions) {
            var given = AgentModels.object(answers, AgentModels.text(item.getAsJsonObject(), "id"));
            for (var value : AgentModels.array(given, "selected")) answer(interaction, item.getAsJsonObject()).selected.add(value.getAsString());
        }
        form(interaction).page = Math.min(answers.size(), Math.max(0, questions.size() - 1));
        var question = question(interaction);
        if (question == null || !flag(question, "allowFreeText")) return;
        var answer = answer(interaction, question);
        if (!flag(question, "multiSelect")) answer.selected.clear();
        answer.other = true;
        focused = true;
        relayout.run();
    }

    // --- model

    private static String id(JsonObject interaction) { return AgentModels.text(interaction, "id"); }

    private static boolean approval(JsonObject interaction) {
        return AgentModels.text(AgentModels.object(interaction, "payload"), "kind").equals("approval");
    }

    private JsonObject openInteraction() { return pending.isEmpty() ? null : pending.get(0); }

    private int slivers() { return Math.min(pending.size() - 1, DEPTH) * SLIVER; }

    private boolean editable(JsonObject interaction) {
        return usable.getAsBoolean() && !sending.contains(id(interaction)) && !AgentModels.text(interaction, "status").equals("resolving");
    }

    private Form form(JsonObject interaction) {
        var form = forms.computeIfAbsent(id(interaction), unused -> new Form());
        form.page = Math.clamp(form.page, 0, Math.max(0, AgentInteractions.questions(interaction).size() - 1));
        return form;
    }

    private JsonObject question(JsonObject interaction) {
        var questions = AgentInteractions.questions(interaction);
        return questions.isEmpty() ? null : questions.get(form(interaction).page).getAsJsonObject();
    }

    private Answer answer(JsonObject interaction, JsonObject question) {
        return form(interaction).answers.computeIfAbsent(AgentModels.text(question, "id"), unused -> new Answer());
    }

    private static boolean flag(JsonObject question, String key) { return question.has(key) && question.get(key).getAsBoolean(); }

    /** Whether this question's answer is written: Other is chosen, or there is nothing else to choose. */
    private boolean writing(JsonObject interaction, JsonObject question) {
        if (!flag(question, "allowFreeText")) return false;
        return answer(interaction, question).other || AgentModels.array(question, "options").isEmpty();
    }

    private boolean answered(JsonObject interaction, JsonObject question) {
        var answer = answer(interaction, question);
        if (writing(interaction, question)) return !answer.text.isBlank();
        return !answer.selected.isEmpty();
    }

    private List<Choice> choices(JsonObject interaction) {
        var choices = new ArrayList<Choice>();
        if (approval(interaction)) {
            for (var value : AgentModels.array(AgentModels.object(interaction, "payload"), "availableDecisions")) {
                String decision = value.getAsString();
                choices.add(new Choice(AgentInteractions.decisionLabel(decision), "", false,
                    () -> send(interaction, AgentInteractions.approvalResolution(interaction, decision))));
            }
            return choices;
        }
        var question = question(interaction);
        if (question == null) return choices;
        var answer = answer(interaction, question);
        boolean multi = flag(question, "multiSelect");
        var available = new HashSet<String>();
        for (var item : AgentModels.array(question, "options")) {
            var option = item.getAsJsonObject();
            String value = AgentModels.text(option, "value"), label = AgentModels.text(option, "label");
            String description = AgentModels.text(option, "description");
            available.add(value);
            choices.add(new Choice(label, description.equals(label) ? "" : description, answer.selected.contains(value), () -> {
                if (answer.selected.remove(value)) return;
                if (!multi) { answer.selected.clear(); answer.other = false; }
                answer.selected.add(value);
            }));
        }
        answer.selected.retainAll(available);
        if (flag(question, "allowFreeText") && !available.isEmpty()) choices.add(new Choice("Other", "", answer.other, () -> {
            answer.other = !answer.other;
            if (answer.other && !multi) answer.selected.clear();
            focused = answer.other;
        }));
        return choices;
    }

    private void pick(JsonObject interaction, Choice choice) {
        if (!editable(interaction)) return;
        choice.pick().run();
        relayout.run();
    }

    /** Next, or on the last question, Submit. */
    private void advance(JsonObject interaction) {
        if (!editable(interaction) || approval(interaction)) return;
        var questions = AgentInteractions.questions(interaction);
        var form = form(interaction);
        if (!answered(interaction, question(interaction))) return;
        if (form.page < questions.size() - 1) { form.page++; focused = writing(interaction, question(interaction)); relayout.run(); return; }
        var answers = new JsonObject();
        for (var item : questions) {
            var question = item.getAsJsonObject();
            if (!answered(interaction, question)) { form.page = questions.asList().indexOf(item); relayout.run(); return; }
            var answer = answer(interaction, question);
            var result = new JsonObject();
            var selected = new JsonArray();
            if (!writing(interaction, question) || flag(question, "multiSelect")) for (String value : answer.selected) selected.add(value);
            result.add("selected", selected);
            if (writing(interaction, question)) result.addProperty("freeText", answer.text.strip());
            answers.add(AgentModels.text(question, "id"), result);
        }
        send(interaction, AgentInteractions.questionAnswer(interaction, answers));
    }

    private void back(JsonObject interaction) {
        var form = form(interaction);
        if (form.page > 0) { form.page--; focused = false; relayout.run(); }
    }

    private void send(JsonObject interaction, JsonObject resolution) {
        String id = id(interaction);
        if (!editable(interaction) || !sending.add(id)) return;
        errors.remove(id);
        blur();
        relayout.run();
        CompletableFuture<Void> operation;
        try { operation = respond.apply(interaction, resolution); }
        catch (RuntimeException failure) { operation = CompletableFuture.failedFuture(failure); }
        operation.whenComplete((unused, failure) -> Minecraft.getInstance().execute(() -> {
            sending.remove(id);
            if (failure == null) forms.remove(id);
            else errors.put(id, AgentModels.error(failure));
            relayout.run();
        }));
    }

    // --- layout

    private int inner() { return width - 2 * PAD; }

    private int labelX() { return PAD + KeyBadge.width("9") + 5; }

    private List<FormattedCharSequence> body(JsonObject interaction) {
        String text;
        if (approval(interaction)) text = AgentInteractions.approvalSummary(interaction);
        else if (question(interaction) != null) text = AgentModels.text(question(interaction), "prompt");
        else text = AgentModels.text(AgentModels.object(interaction, "payload"), "title");
        var lines = font.split(Component.literal(text), inner());
        if (lines.size() <= MAX_BODY) return lines;
        var shown = new ArrayList<>(lines.subList(0, MAX_BODY - 1));
        shown.add(Component.literal("…").getVisualOrderText());
        return shown;
    }

    private List<FormattedCharSequence> descriptionLines(Choice choice) {
        return choice.description().isBlank() ? List.of() : font.split(Component.literal(choice.description()), width - labelX() - PAD - 12);
    }

    private int choiceHeight(Choice choice) { return ROW * (1 + descriptionLines(choice).size()); }

    private boolean footer(JsonObject interaction) {
        return !approval(interaction) && question(interaction) != null || sending.contains(id(interaction)) || errors.containsKey(id(interaction));
    }

    private int openHeight(JsonObject interaction) {
        int height = 4 + ROW + body(interaction).size() * ROW + 4;
        var question = question(interaction);
        if (!approval(interaction) && (question == null || flag(question, "multiSelect"))) height += ROW;
        for (var choice : choices(interaction)) height += choiceHeight(choice);
        if (!approval(interaction) && question != null && writing(interaction, question)) height += editor.getHeight() + 4;
        if (footer(interaction)) height += 4 + ROW;
        return height + 4;
    }

    /** The answer field, kept for whichever question is open and writing. */
    private void editor() {
        var interaction = openInteraction();
        var question = interaction == null || approval(interaction) ? null : question(interaction);
        String key = question == null || !writing(interaction, question) ? "" : id(interaction) + "/" + AgentModels.text(question, "id");
        if (key.isEmpty()) { editorFor = ""; focused = false; return; }
        var answer = answer(interaction, question);
        if (editor == null || editor.font() != font || editor.getWidth() != inner() - 4 || !editorFor.equals(key)) {
            var previous = editorFor.equals(key) ? editor : null;
            editor = new ChatInput(font, 0, 0, inner() - 4).bare();
            editor.setValue(answer.text);
            editor.keepEditingState(previous);
            editor.setValueListener(value -> { answer.text = value; relayout.run(); });
            editorFor = key;
        }
        editor.setFocused(focused);
        editor.setHeight(Math.clamp(editor.getInnerHeight() + 8, 17, 17 + 4 * font.lineHeight));
    }

    // --- drawing

    void render(GuiGraphics graphics, int x0, int x1, int y, int mouseX, int mouseY) {
        hits.clear();
        if (pending.isEmpty() || font == null) return;
        var interaction = pending.get(0);
        int bottom = y + openHeight(interaction);
        Composer.panel(graphics, x0, y, x1, bottom, Composer.EDGE);
        renderOpen(graphics, interaction, x0, x1, y, mouseX, mouseY);
        for (int level = 1; level <= Math.min(pending.size() - 1, DEPTH); level++) {
            int top = bottom + (level - 1) * SLIVER + 1;
            graphics.fill(x0 + level * 5, top, x1 - level * 5, top + SLIVER - 1, SLIVER_TINT - level * 0x08000000);
        }
    }

    private void renderOpen(GuiGraphics graphics, JsonObject interaction, int x0, int x1, int y, int mouseX, int mouseY) {
        boolean editable = editable(interaction), live = editable && keys.getAsBoolean() && !focused();
        var questions = AgentInteractions.questions(interaction);
        var question = approval(interaction) ? null : question(interaction);
        y += 4;
        String kind = approval(interaction) ? "Approval" : questions.size() > 1 ? "Question " + (form(interaction).page + 1) + " of " + questions.size() : "Question";
        graphics.drawString(font, kind, x0 + PAD, y + 2, Composer.MUTED, false);
        if (pending.size() > 1) {
            String count = (pending.size() - 1) + " more";
            graphics.drawString(font, count, x1 - PAD - font.width(count), y + 2, Composer.DIM, false);
        }
        y += ROW;
        for (var line : body(interaction)) { graphics.drawString(font, line, x0 + PAD, y + 2, Composer.WHITE, false); y += ROW; }
        if (question != null && flag(question, "multiSelect")) { graphics.drawString(font, "Select all that apply", x0 + PAD, y + 2, Composer.DIM, false); y += ROW; }
        if (!approval(interaction) && question == null) { graphics.drawString(font, "Open this interaction in BB.", x0 + PAD, y + 2, Composer.MUTED, false); y += ROW; }
        y += 4;
        var choices = choices(interaction);
        for (int i = 0; i < choices.size(); i++) {
            var choice = choices.get(i);
            int height = choiceHeight(choice);
            if (editable && Composer.within(mouseX, mouseY, x0 + 2, y, x1 - 2, y + height)) graphics.fill(x0 + 2, y, x1 - 2, y + height, Composer.HOVER);
            String number = String.valueOf(i + 1);
            if (i < 9 && live) KeyBadge.draw(graphics, number, x0 + PAD, y + 1);
            else if (i < 9) graphics.drawString(font, number, x0 + PAD + (KeyBadge.width("9") - font.width(number)) / 2, y + 2, Composer.DIM, false);
            int label = x0 + labelX();
            graphics.drawString(font, font.plainSubstrByWidth(choice.label(), x1 - label - PAD - 12), label, y + 2, editable ? Composer.WHITE : Composer.DIM, false);
            if (choice.checked()) graphics.drawString(font, "✔", x1 - PAD - font.width("✔"), y + 2, Composer.WHITE, false);
            int lineY = y + ROW;
            for (var line : descriptionLines(choice)) { graphics.drawString(font, line, label, lineY + 2, Composer.MUTED, false); lineY += ROW; }
            if (editable) hits.add(new Hit(x0 + 2, y, x1 - 2, y + height, () -> pick(interaction, choice)));
            y += height;
        }
        if (question != null && writing(interaction, question)) {
            y += 2;
            graphics.fill(x0 + PAD, y, x1 - PAD, y + editor.getHeight(), 0x60000000);
            graphics.renderOutline(x0 + PAD, y, x1 - x0 - 2 * PAD, editor.getHeight(), focused ? 0x90FFFFFF : Composer.EDGE);
            editor.setX(x0 + PAD + 2);
            editor.setY(y);
            if (editor.getValue().isEmpty() && !focused) graphics.drawString(font, "Write an answer", x0 + PAD + 6, y + 5, Composer.DIM, false);
            editor.render(graphics, mouseX, mouseY, 0);
            int top = y;
            if (editable) hits.add(new Hit(x0 + PAD, top, x1 - PAD, top + editor.getHeight(), () -> { focused = true; editor.setFocused(true); }));
            y += editor.getHeight() + 2;
        }
        if (!footer(interaction)) return;
        y += 4;
        String id = id(interaction);
        int right = x1 - PAD;
        if (question != null) {
            boolean ready = editable && answered(interaction, question);
            boolean last = form(interaction).page == questions.size() - 1;
            right = key(graphics, "↵", last ? "Submit" : "Next", right, y + 2, ready, mouseX, mouseY, () -> advance(interaction)) - 8;
            if (form(interaction).page > 0) right = key(graphics, "←", "Back", right, y + 2, editable, mouseX, mouseY, () -> back(interaction)) - 8;
        }
        String note = errors.getOrDefault(id, sending.contains(id) ? "Sending…" : "");
        graphics.drawString(font, font.plainSubstrByWidth(note, Math.max(0, right - x0 - PAD - 4)), x0 + PAD, y + 2,
            errors.containsKey(id) ? Composer.ERROR : Composer.DIM, false);
    }

    /** A key hint and its label, clickable, ending at right. Returns where it starts. */
    private int key(GuiGraphics graphics, String key, String label, int right, int y, boolean ready, int mouseX, int mouseY, Runnable action) {
        int x = right - KeyBadge.width(key) - 3 - font.width(label);
        if (ready && Composer.within(mouseX, mouseY, x - 3, y - 2, right + 3, y + font.lineHeight + 1)) graphics.fill(x - 3, y - 2, right + 3, y + font.lineHeight + 1, 0x70000000);
        KeyBadge.draw(graphics, key, x, y - 1);
        graphics.drawString(font, label, x + KeyBadge.width(key) + 3, y, ready ? Composer.MUTED : Composer.DIM, false);
        if (ready) hits.add(new Hit(x - 3, y - 2, right + 3, y + font.lineHeight + 1, action));
        return x;
    }

    // --- input

    boolean mouseClicked(double x, double y, int button) {
        if (focused() && button == 0 && editor.isMouseOver(x, y)) return editor.mouseClicked(x, y, button);
        for (var hit : List.copyOf(hits)) if (button == 0 && hit.contains(x, y)) { hit.action().run(); return true; }
        blur();
        return false;
    }

    boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return focused() && editor.mouseDragged(x, y, button, dx, dy);
    }

    /**
     * Keys for the open card: its answer field while focused, and otherwise, when the composer lets them through,
     * numbers for choices, Enter for Next or Submit and Left for Back.
     */
    boolean keyPressed(int key, int scanCode, int modifiers) {
        var interaction = openInteraction();
        if (interaction == null) return false;
        boolean enter = (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && (modifiers & GLFW.GLFW_MOD_SHIFT) == 0;
        if (focused()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) blur();
            else if (enter) advance(interaction);
            else editor.keyPressed(key, scanCode, modifiers);
            return true;
        }
        if (!keys.getAsBoolean() || !editable(interaction)) return false;
        var choices = choices(interaction);
        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9) {
            if (key - GLFW.GLFW_KEY_1 < choices.size()) pick(interaction, choices.get(key - GLFW.GLFW_KEY_1));
            // Other focuses the answer field; the number that chose it isn't part of the answer.
            skipChar = true;
            return true;
        }
        if (approval(interaction) || question(interaction) == null) return false;
        if (enter) { advance(interaction); return true; }
        if (key == GLFW.GLFW_KEY_LEFT && form(interaction).page > 0) { back(interaction); return true; }
        return false;
    }

    /** Whether the number keys belong to the open card, all of them, so a stray one can't switch agents. */
    boolean claimsNumbers() {
        var interaction = openInteraction();
        return interaction != null && !focused() && keys.getAsBoolean() && editable(interaction);
    }

    boolean charTyped(char character, int modifiers) {
        if (skipChar) { skipChar = false; return true; }
        if (!focused()) return false;
        editor.charTyped(character, modifiers);
        return true;
    }
}
