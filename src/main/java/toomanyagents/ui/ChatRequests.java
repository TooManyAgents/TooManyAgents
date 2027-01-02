package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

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

    private final BiFunction<JsonObject, JsonObject, CompletableFuture<Void>> respond;
    private final BooleanSupplier usable, keys;
    private final Runnable relayout;
    private final List<Hit> hits = new ArrayList<>();
    private List<JsonObject> pending = List.of();
    private Font font;
    private int width;
    private ChatInput editor;
    private String editorFor = "";
    private boolean focused;
    /** The key named by the hovered choice or button, drawn after the card. */
    private String tip;
    // The request whose long text is shown whole, how many of its lines fit, the first of them, and where they are drawn.
    private String whole = "";
    private int rows, first, textTop, textBottom;
    private String wrapped;
    private List<FormattedCharSequence> wrappedLines = List.of();

    /**
     * @param respond sends a resolution; the future settles when the agent's state has it
     * @param usable whether the agent can be answered at all
     * @param keys whether the agent key's numbers reach the choices rather than the composer
     */
    ChatRequests(BiFunction<JsonObject, JsonObject, CompletableFuture<Void>> respond, BooleanSupplier usable, BooleanSupplier keys, Runnable relayout) {
        this.respond = respond;
        this.usable = usable;
        this.keys = keys;
        this.relayout = relayout;
    }

    /** Takes the agent's interactions; returns the height the dock will draw, within room unless it takes more to answer. */
    int layout(Font font, JsonArray interactions, int width, int room) {
        this.font = font;
        this.width = width;
        wrapped = null;
        var waiting = new ArrayList<JsonObject>();
        for (var item : interactions) {
            var interaction = item.getAsJsonObject();
            String status = AgentModels.text(interaction, "status");
            if (status.equals("pending") || status.equals("resolving")) waiting.add(interaction);
        }
        // Open the one overhead shows: a pending approval before questions, then the oldest.
        var shown = AgentInteractions.pending(interactions);
        if (shown != null) { waiting.remove(shown); waiting.addFirst(shown); }
        pending = waiting;
        editor();
        if (pending.isEmpty()) return 0;
        var request = open();
        int lines = text(request).size();
        rows = Math.min(lines, MAX_BODY - 1);
        first = Math.clamp(first, 0, lines - rows);
        if (whole.equals(request.id())) rows = Math.clamp(rows + (room - openHeight(request) - slivers()) / ROW, rows, lines);
        first = Math.clamp(first, 0, lines - rows);
        return openHeight(request) + slivers();
    }

    /** True while keys belong to an answer being written rather than the composer. */
    boolean focused() { return focused && editor != null; }

    void blur() { focused = false; if (editor != null) editor.setFocused(false); }

    /** Starts writing the open question's answer, as choosing Other does. */
    void write() {
        var request = open();
        if (request == null || !request.writing()) return;
        focused = true;
        relayout.run();
    }

    // --- model

    /** The request the dock shows open. */
    private AgentRequest open() { return pending.isEmpty() ? null : AgentRequest.of(pending.get(0), respond, relayout); }

    private int slivers() { return Math.min(pending.size() - 1, DEPTH) * SLIVER; }

    private boolean editable(AgentRequest request) { return usable.getAsBoolean() && request.editable(); }

    private void pick(AgentRequest request, AgentRequest.Choice choice) {
        if (!editable(request)) return;
        request.pick(choice);
        // Choosing Other starts writing the answer.
        focused = request.writing();
        relayout.run();
    }

    private void next(AgentRequest request) {
        if (!editable(request)) return;
        request.next();
        focused = request.writing() && !request.sending();
        relayout.run();
    }

    private void back(AgentRequest request) {
        request.back();
        focused = false;
        relayout.run();
    }

    // --- layout

    private int inner() { return width - 2 * PAD; }

    private int labelX() { return PAD + KeyBadge.width("9") + 5; }

    /** Kept between layouts, as a command can be a whole file. */
    private List<FormattedCharSequence> text(AgentRequest request) {
        String asked = request.text();
        if (!asked.equals(wrapped)) {
            wrapped = asked;
            wrappedLines = font.split(Component.literal(ChatFont.shown(asked)), inner());
        }
        return wrappedLines;
    }

    /** Long text shows its start and a row that opens the rest. */
    private static boolean clamped(List<FormattedCharSequence> text) { return text.size() > MAX_BODY; }

    private List<FormattedCharSequence> body(AgentRequest request) {
        var text = text(request);
        if (!clamped(text)) return text;
        return whole.equals(request.id()) ? text.subList(first, first + rows) : text.subList(0, MAX_BODY - 1);
    }

    private void toggle(AgentRequest request) {
        whole = whole.equals(request.id()) ? "" : request.id();
        first = 0;
        relayout.run();
    }

    private List<FormattedCharSequence> descriptionLines(AgentRequest.Choice choice) {
        return choice.description().isBlank() ? List.of() : font.split(Component.literal(ChatFont.shown(choice.description())), width - labelX() - PAD - 12);
    }

    private int choiceHeight(AgentRequest.Choice choice) { return ROW * (1 + descriptionLines(choice).size()); }

    private static boolean footer(AgentRequest request) {
        return request.question() != null || request.sending() || request.error() != null;
    }

    private int openHeight(AgentRequest request) {
        int height = 4 + ROW + body(request).size() * ROW + 4;
        if (clamped(text(request))) height += ROW;
        if (request.note() != null) height += ROW;
        for (var choice : request.choices()) height += choiceHeight(choice);
        if (request.writing()) height += editor.getHeight() + 4;
        if (footer(request)) height += 4 + ROW;
        return height + 4;
    }

    /** The answer field, kept for whichever question is open and writing. */
    private void editor() {
        var request = open();
        var question = request == null ? null : request.question();
        String key = question == null || !request.writing() ? "" : request.id() + "/" + AgentModels.text(question, "id");
        if (key.isEmpty()) { editorFor = ""; focused = false; return; }
        if (editor == null || editor.font() != font || editor.getWidth() != inner() - 4 || !editorFor.equals(key)) {
            var previous = editorFor.equals(key) ? editor : null;
            editor = new ChatInput(font, 0, 0, inner() - 4).bare();
            editor.setValue(request.written());
            editor.keepEditingState(previous);
            editor.setValueListener(value -> { request.write(value); relayout.run(); });
            editorFor = key;
        }
        editor.setFocused(focused);
        editor.setHeight(Math.clamp(editor.getInnerHeight() + 8, 17, 17 + 4 * font.lineHeight));
    }

    // --- drawing

    void render(GuiGraphicsExtractor graphics, int x0, int x1, int y, int mouseX, int mouseY) {
        hits.clear();
        if (pending.isEmpty() || font == null) return;
        var request = open();
        int bottom = y + openHeight(request);
        // Gold: the agent is waiting on you.
        Composer.panel(graphics, x0, y, x1, bottom, AgentRequest.GOLD);
        tip = null;
        renderOpen(graphics, request, x0, x1, y, mouseX, mouseY);
        if (tip != null) KeyBadge.tooltip(graphics, "", tip, mouseX, mouseY, x1, Integer.MAX_VALUE);
        for (int level = 1; level <= Math.min(pending.size() - 1, DEPTH); level++) {
            int top = bottom + (level - 1) * SLIVER + 1;
            graphics.fill(x0 + level * 5, top, x1 - level * 5, top + SLIVER - 1, SLIVER_TINT - level * 0x08000000);
        }
    }

    private void renderOpen(GuiGraphicsExtractor graphics, AgentRequest request, int x0, int x1, int y, int mouseX, int mouseY) {
        boolean editable = editable(request), works = editable && keys.getAsBoolean() && !focused(), live = works && Composer.keys();
        y += 4;
        graphics.text(font, request.heading(), x0 + PAD, y + 2, Composer.MUTED, false);
        if (pending.size() > 1) {
            String count = (pending.size() - 1) + " more";
            graphics.text(font, count, x1 - PAD - font.width(count), y + 2, Composer.DIM, false);
        }
        y += ROW;
        textTop = y;
        for (var line : body(request)) { graphics.text(font, line, x0 + PAD, y + 2, Composer.WHITE, false); y += ROW; }
        textBottom = y;
        int lines = text(request).size();
        if (lines > MAX_BODY) {
            boolean shown = whole.equals(request.id()), over = Composer.within(mouseX, mouseY, x0 + 2, y, x1 - 2, y + ROW);
            if (over) graphics.fill(x0 + 2, y, x1 - 2, y + ROW, Composer.HOVER);
            graphics.text(font, shown ? "Show less" : "Show all " + lines + " lines", x0 + PAD, y + 2, over ? Composer.WHITE : Composer.MUTED, false);
            if (shown && rows < lines) {
                String place = "Lines " + (first + 1) + "-" + (first + rows) + " of " + lines;
                graphics.text(font, place, x1 - PAD - font.width(place), y + 2, Composer.DIM, false);
            }
            hits.add(new Hit(x0 + 2, y, x1 - 2, y + ROW, () -> toggle(request)));
            y += ROW;
        }
        if (request.note() != null) { graphics.text(font, request.note(), x0 + PAD, y + 2, Composer.DIM, false); y += ROW; }
        y += 4;
        var choices = request.choices();
        for (int i = 0; i < choices.size(); i++) {
            var choice = choices.get(i);
            int height = choiceHeight(choice);
            String number = String.valueOf(i + 1);
            if (editable && Composer.within(mouseX, mouseY, x0 + 2, y, x1 - 2, y + height)) {
                graphics.fill(x0 + 2, y, x1 - 2, y + height, Composer.HOVER);
                if (works && i < 9) tip = number;
            }
            if (i < 9 && live) KeyBadge.draw(graphics, number, x0 + PAD, y + 1);
            else if (i < 9) graphics.text(font, number, x0 + PAD + (KeyBadge.width("9") - font.width(number)) / 2, y + 2, Composer.DIM, false);
            int label = x0 + labelX();
            graphics.text(font, font.plainSubstrByWidth(ChatFont.shown(choice.label()), x1 - label - PAD - 12), label, y + 2, editable ? Composer.WHITE : Composer.DIM, false);
            if (choice.checked()) graphics.text(font, "✔", x1 - PAD - font.width("✔"), y + 2, Composer.WHITE, false);
            int lineY = y + ROW;
            for (var line : descriptionLines(choice)) { graphics.text(font, line, label, lineY + 2, Composer.MUTED, false); lineY += ROW; }
            if (editable) hits.add(new Hit(x0 + 2, y, x1 - 2, y + height, () -> pick(request, choice)));
            y += height;
        }
        if (request.writing()) {
            y += 2;
            graphics.fill(x0 + PAD, y, x1 - PAD, y + editor.getHeight(), 0x60000000);
            graphics.outline(x0 + PAD, y, x1 - x0 - 2 * PAD, editor.getHeight(), focused ? 0x90FFFFFF : Composer.EDGE);
            editor.setX(x0 + PAD + 2);
            editor.setY(y);
            if (editor.getValue().isEmpty() && !focused) graphics.text(font, "Write an answer", x0 + PAD + 6, y + 5, Composer.DIM, false);
            editor./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(graphics/*? if <26.4 {*//*, mouseX, mouseY, 0*//*?}*/);
            if (editable) hits.add(new Hit(x0 + PAD, y, x1 - PAD, y + editor.getHeight(), () -> { focused = true; editor.setFocused(true); }));
            y += editor.getHeight() + 2;
        }
        if (!footer(request)) return;
        y += 4;
        int right = x1 - PAD;
        if (request.question() != null) {
            boolean ready = editable && request.ready();
            // The answer field takes Enter itself; otherwise these keys need the agent key, like the numbers.
            right = key(graphics, "↵", request.last() ? "Submit" : "Next", right, y + 2, ready, works, live || focused(), mouseX, mouseY, () -> next(request)) - 8;
            if (request.canGoBack()) right = key(graphics, "←", "Back", right, y + 2, editable, works, live, mouseX, mouseY, () -> back(request)) - 8;
        }
        String note = request.error() != null ? request.error() : request.sending() ? "Sending…" : "";
        graphics.text(font, font.plainSubstrByWidth(note, Math.max(0, right - x0 - PAD - 4)), x0 + PAD, y + 2,
            request.error() != null ? Composer.ERROR : Composer.DIM, false);
    }

    /**
     * A label, clickable, ending at right, with its key's hint before it while the key works, and in a tooltip on hover
     * when it works with the agent key. Returns where it starts.
     */
    private int key(GuiGraphicsExtractor graphics, String key, String label, int right, int y, boolean ready, boolean works, boolean keyed, int mouseX, int mouseY, Runnable action) {
        int x = right - KeyBadge.width(key) - 3 - font.width(label);
        if (ready && Composer.within(mouseX, mouseY, x - 3, y - 2, right + 3, y + font.lineHeight + 1)) {
            graphics.fill(x - 3, y - 2, right + 3, y + font.lineHeight + 1, 0x70000000);
            if (works) tip = key;
        }
        if (keyed) KeyBadge.draw(graphics, key, x, y - 1);
        graphics.text(font, label, x + KeyBadge.width(key) + 3, y, ready ? Composer.MUTED : Composer.DIM, false);
        if (ready) hits.add(new Hit(x - 3, y - 2, right + 3, y + font.lineHeight + 1, action));
        return x;
    }

    // --- input

    boolean mouseClicked(double x, double y, int button) {
        if (focused() && button == InputConstants.MOUSE_BUTTON_LEFT && editor.isMouseOver(x, y)) return editor.mouseClicked(x, y, button);
        for (var hit : List.copyOf(hits)) if (button == InputConstants.MOUSE_BUTTON_LEFT && hit.contains(x, y)) { hit.action().run(); return true; }
        blur();
        return false;
    }

    /** Scrolls text shown whole that doesn't fit. */
    boolean mouseScrolled(double y, double vertical) {
        if (pending.isEmpty() || !whole.equals(open().id()) || y < textTop || y >= textBottom) return false;
        first = Math.clamp(first - (int) Math.signum(vertical) * 3, 0, text(open()).size() - rows);
        return true;
    }

    boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return focused() && editor.mouseDragged(x, y, button, dx, dy);
    }

    /**
     * Keys for the open card: its answer field while focused, and otherwise, with the agent key held, numbers for
     * choices, Enter for Next or Submit and Left for Back.
     */
    boolean keyPressed(int key, int scanCode, int modifiers) {
        var request = open();
        if (request == null) return false;
        boolean enter = (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) && (modifiers & Keys.MOD_SHIFT) == 0;
        if (focused()) {
            if (key == InputConstants.KEY_ESCAPE) blur();
            else if (enter) next(request);
            else editor.keyPressed(key, scanCode, modifiers);
            return true;
        }
        if (!Composer.keys() || !keys.getAsBoolean() || !editable(request)) return false;
        var choices = request.choices();
        if (key >= InputConstants.KEY_1 && key <= InputConstants.KEY_9) {
            // Its character isn't typed: the agent key is still held when it comes.
            if (key - InputConstants.KEY_1 < choices.size()) pick(request, choices.get(key - InputConstants.KEY_1));
            return true;
        }
        if (request.question() == null) return false;
        if (enter) { next(request); return true; }
        if (key == InputConstants.KEY_LEFT && request.canGoBack()) { back(request); return true; }
        return false;
    }

    /** Whether the agent key's numbers belong to the open card, all of them, so a stray one can't switch agents. */
    boolean claimsNumbers() {
        var request = open();
        return request != null && !focused() && keys.getAsBoolean() && editable(request);
    }

    boolean charTyped(char character, int modifiers) {
        if (!focused()) return false;
        editor.charTyped(character, modifiers);
        return true;
    }
}
