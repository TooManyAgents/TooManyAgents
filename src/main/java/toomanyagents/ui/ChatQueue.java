package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.util.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Messages waiting for the agent, stacked above the composer with the next one on top. Messages that don't fit peek
 * out as slivers. Edit opens a message in place, and BB holds it and those behind it until it is saved or let go.
 * A turn that failed sits on top, with BB's Resend or Continue.
 */
final class ChatQueue {
    private static final int GAP = 1, SLIVER = 3, DEPTH = 3, MAX_ROWS = 4, ROW_TINT = 0x80000000, SLIVER_TINT = 0x38FFFFFF;
    private static final String[] PEN = {".....#.", "....#.#", "...#.#.", "..#.#..", ".#.#...", "#.#....", "##....."};
    private record Hit(int x0, int y0, int x1, int y1, Runnable action) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }

    /** Where the queued messages live: BB, or a preview's own state. */
    interface Store {
        /** Keeps a message, and those behind it, from sending while it is edited. Replies with {@code leaseMs}. */
        java.util.concurrent.CompletableFuture<JsonObject> hold(String id);
        java.util.concurrent.CompletableFuture<Void> release(String id);
        /** Replaces a message's input, unless it changed since {@code expectedUpdatedAt}. Replies with the message. */
        java.util.concurrent.CompletableFuture<JsonObject> update(String id, long expectedUpdatedAt, JsonArray input);
        java.util.concurrent.CompletableFuture<Void> cancel(String id);
        /** Sends a failed turn again. */
        java.util.concurrent.CompletableFuture<Void> retry(String turnRequestId);
    }

    private final AgentUiAccess access;
    private final Supplier<String> agentId;
    private final Store store;
    private final BooleanSupplier usable;
    private final Consumer<String> steer;
    // Reports what went wrong with the queue to the chat; blank clears it.
    private final Consumer<String> fail;
    private final Runnable relayout;
    private final List<Hit> hits = new ArrayList<>();
    private JsonArray queued = new JsonArray();
    private boolean canSteer;
    private int offset, rows, budget, width;
    private Font font;
    private String deleting = "";
    // The failed turn, until a retry is on its way, and the one whose retry was just asked for.
    private JsonObject failed;
    private String retried = "";
    // Messages as our own saves left them, until the agent's state catches up.
    private final Map<String, JsonObject> saved = new HashMap<>();

    // The message being edited, as it was when editing began.
    private JsonObject editing;
    private ChatInput editor;
    private ComposerMentions editorMentions;
    private String error = "";
    private boolean saving, focused;
    // When the hold on the edited message lapses unless renewed, and when to renew it.
    private long heldUntil, renewAt;

    ChatQueue(AgentUiAccess access, Supplier<String> agentId, Store store, BooleanSupplier usable, Consumer<String> steer,
              Consumer<String> fail, Runnable relayout) {
        this.access = access;
        this.agentId = agentId;
        this.store = store;
        this.usable = usable;
        this.steer = steer;
        this.fail = fail;
        this.relayout = relayout;
    }

    private JsonArray withSaves(JsonArray queued) {
        if (saved.isEmpty()) return queued;
        var result = new JsonArray();
        var present = new HashSet<String>();
        for (var item : queued) {
            var message = item.getAsJsonObject();
            String id = id(message);
            present.add(id);
            var mine = saved.get(id);
            if (mine != null && updatedAt(mine) <= updatedAt(message)) { saved.remove(id); mine = null; }
            result.add(mine == null ? message : mine);
        }
        saved.keySet().retainAll(present);
        return result;
    }

    private static long updatedAt(JsonObject message) { return message.has("updatedAt") ? message.get("updatedAt").getAsLong() : 0; }

    private int rowHeight() { return font.lineHeight + 9; }

    /** Takes the agent's current queue and the room it may use; returns the height it will draw. */
    int layout(Font font, JsonArray all, JsonObject failedTurn, boolean canSteer, int width, int budget) {
        this.font = font;
        failed = failedTurn.isEmpty() || AgentModels.flag(failedTurn, "retryQueued") ? null : failedTurn;
        // Sending… lasts only until BB queues the retry, so a retry removed before it ran offers the button again.
        if (failed == null || !retried.equals(AgentModels.text(failed, "turnRequestId"))) retried = "";
        int top = failed == null ? 0 : rowHeight() + GAP;
        budget = Math.max(0, budget - top);
        var players = new JsonArray();
        for (var item : all)
            if (AgentModels.array(item.getAsJsonObject(), "content").asList().stream().anyMatch(ChatQueue::players)) players.add(item);
        this.queued = withSaves(players);
        this.canSteer = canSteer;
        this.budget = budget;
        if (editing != null && index(id(editing)) < 0) {
            // BB sent it, or it was removed elsewhere, before the edit was saved.
            fail.accept(saving ? "" : "Sent before your edit was saved.");
            closeEditor(false);
        }
        this.width = width;
        // Kept in step with the queue even while a message is edited: the queue can shrink meanwhile, and the rows
        // are drawn again the moment the editor closes.
        int row = rowHeight();
        rows = Math.min(queued.size(), Math.clamp(budget / (row + GAP), 1, MAX_ROWS));
        offset = Math.clamp(offset, 0, Math.max(0, queued.size() - rows));
        if (editing != null) {
            editor();
            int index = index(id(editing));
            return top + slivers(index) + editorHeight() + slivers(queued.size() - index - 1);
        }
        if (queued.isEmpty()) return top == 0 ? 0 : top - GAP;
        return top + slivers(offset) + rows * (row + GAP) - GAP + slivers(queued.size() - offset - rows);
    }

    private static int slivers(int hidden) { return Math.min(hidden, DEPTH) * SLIVER; }

    private int index(String id) {
        for (int i = 0; i < queued.size(); i++) if (id(queued.get(i).getAsJsonObject()).equals(id)) return i;
        return -1;
    }

    private static String id(JsonObject message) { return AgentModels.text(message, "id"); }

    /** True while keys belong to the edited message rather than the composer. */
    boolean focused() { return editing != null && focused; }

    private void blur() { focused = false; if (editor != null) editor.setFocused(false); }

    // --- drawing

    void render(GuiGraphicsExtractor graphics, int x0, int x1, int y, int mouseX, int mouseY) {
        hits.clear();
        if (font == null) return;
        var failed = this.failed;
        if (failed != null) {
            renderFailed(graphics, failed, x0, x1, y, y + rowHeight(), mouseX, mouseY);
            y += rowHeight() + GAP;
        }
        if (queued.isEmpty()) return;
        if (editing != null) { renderEditing(graphics, x0, x1, y, mouseX, mouseY); return; }
        // Drawn from what is here now: the queue may have changed since it was last laid out, and a row that has
        // gone must never be asked for.
        var queued = this.queued;
        int rows = Math.min(this.rows, queued.size()), offset = Math.clamp(this.offset, 0, Math.max(0, queued.size() - rows));
        int row = rowHeight(), below = queued.size() - offset - rows;
        y = drawSlivers(graphics, x0, x1, y, offset, true);
        for (int i = 0; i < rows; i++, y += row + GAP) {
            int index = offset + i;
            boolean last = i == rows - 1;
            renderRow(graphics, queued.get(index).getAsJsonObject(), x0, x1, y, y + row, i == 0 && offset > 0 ? offset : last && below > 0 ? below : 0, mouseX, mouseY);
        }
        drawSlivers(graphics, x0, x1, y - GAP, below, false);
    }

    /** What happened to the failed turn, and Resend for a message the agent never got, or Continue for a turn it began. */
    private void renderFailed(GuiGraphicsExtractor graphics, JsonObject turn, int x0, int x1, int y0, int y1, int mouseX, int mouseY) {
        boolean began = AgentModels.flag(turn, "inputAccepted"), sending = retried.equals(AgentModels.text(turn, "turnRequestId"));
        graphics.fill(x0, y0, x1, y1, ROW_TINT);
        int textY = y0 + (y1 - y0 - font.lineHeight) / 2 + 1, x = x0 + 7, right = x1 - 4;
        if (sending) {
            right -= font.width("Sending…") + 3;
            graphics.text(font, "Sending…", right, textY, Composer.DIM, false);
            right -= 4;
        } else if (usable.getAsBoolean()) right = action(graphics, null, began ? "Continue" : "Resend", true, right, y0, y1, mouseX, mouseY, () -> retry(turn));
        String title = began ? "Turn failed" : "Not delivered";
        graphics.text(font, title, x, textY, Composer.ERROR, false);
        x += font.width(title) + 6;
        String why = began ? "The agent stopped before finishing this turn." : "The agent never received this message.";
        String shown = font.width(why) <= right - x - 4 ? why : font.plainSubstrByWidth(why, Math.max(0, right - x - 4 - font.width("…"))) + "…";
        graphics.text(font, shown, x, textY, Composer.MUTED, false);
    }

    private void retry(JsonObject turn) {
        String id = AgentModels.text(turn, "turnRequestId");
        if (retried.equals(id)) return;
        retried = id;
        fail.accept("");
        store.retry(id).whenComplete((unused, failure) -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
            if (failure == null) return;
            retried = "";
            fail.accept(Errors.couldNot(AgentModels.flag(turn, "inputAccepted") ? "continue the turn" : "resend the message", failure));
        }));
    }

    /** Cards stacked behind the edge row, one per hidden message up to three, narrowing as they recede. */
    private int drawSlivers(GuiGraphicsExtractor graphics, int x0, int x1, int y, int hidden, boolean above) {
        int depth = Math.min(hidden, DEPTH);
        for (int level = 1; level <= depth; level++) {
            int inset = level * 5, top = above ? y + (depth - level) * SLIVER : y + (level - 1) * SLIVER + 1;
            graphics.fill(x0 + inset, top, x1 - inset, top + SLIVER - 1, SLIVER_TINT - level * 0x08000000);
        }
        return y + depth * SLIVER;
    }

    private void renderRow(GuiGraphicsExtractor graphics, JsonObject message, int x0, int x1, int y0, int y1, int hidden, int mouseX, int mouseY) {
        boolean hover = Composer.within(mouseX, mouseY, x0, y0, x1, y1), busy = deleting.equals(id(message));
        boolean enabled = usable.getAsBoolean() && !busy, editable = enabled && editable(message);
        graphics.fill(x0, y0, x1, y1, ROW_TINT);
        if (hover && enabled) graphics.outline(x0, y0, x1 - x0, y1 - y0, Composer.EDGE);
        int textY = y0 + (y1 - y0 - font.lineHeight) / 2 + 1, x = x0 + 7;
        // Actions at the right appear on hover; otherwise the row says what is unusual about it.
        int right = x1 - 4;
        if (hover && enabled) {
            right = action(graphics, null, "×", false, right, y0, y1, mouseX, mouseY, () -> delete(message));
            if (editable) right = action(graphics, PEN, "", false, right, y0, y1, mouseX, mouseY, () -> edit(message));
            if (canSteer) right = action(graphics, null, "Steer", true, right, y0, y1, mouseX, mouseY, () -> steer.accept(id(message)));
        } else {
            String note = busy ? "Deleting…" : !AgentModels.text(message, "failureReason").isBlank() ? "Not sent" : hidden > 0 ? "+" + hidden : "";
            if (!note.isEmpty()) {
                right -= font.width(note) + 3;
                graphics.text(font, note, right, textY, note.equals("Not sent") ? Composer.ERROR : Composer.DIM, false);
                right -= 4;
            }
        }
        String text = preview(message);
        String shown = font.width(text) <= right - x - 4 ? text : font.plainSubstrByWidth(text, Math.max(0, right - x - 4 - font.width("…"))) + "…";
        graphics.text(font, shown, x, textY, busy ? Composer.DIM : Composer.SOFT, false);
        if (editable) hits.add(new Hit(x0, y0, right, y1, () -> edit(message)));
    }

    /**
     * An action ending at right, centred in the row: an icon, a label, or both. A prominent one sits on its own tint.
     * Returns where the next one ends.
     */
    private int action(GuiGraphicsExtractor graphics, String[] icon, String label, boolean prominent, int right, int y0, int y1, int mouseX, int mouseY, Runnable action) {
        int iconWidth = icon == null ? 0 : icon[0].length(), gap = icon != null && !label.isEmpty() ? 4 : 0;
        int x = right - (iconWidth + gap + font.width(label) + 8);
        boolean hover = Composer.within(mouseX, mouseY, x, y0 + 2, right, y1 - 2);
        if (prominent || hover) graphics.fill(x, y0 + 2, right, y1 - 2, hover ? 0x40FFFFFF : Composer.HOVER);
        int color = hover ? Composer.WHITE : prominent ? Composer.SOFT : Composer.MUTED;
        if (icon != null) Draw.pattern(graphics, icon, x + 4, y0 + (y1 - y0 - icon.length) / 2, 1, color);
        if (!label.isEmpty()) graphics.text(font, label, x + 4 + iconWidth + gap, y0 + (y1 - y0 - font.lineHeight) / 2 + 1, color, false);
        hits.add(new Hit(x, y0 + 2, right, y1 - 2, action));
        return x - 2;
    }

    // --- editing

    private static boolean editable(JsonObject message) { return !message.has("editable") || message.get("editable").getAsBoolean(); }

    private int editorHeight() { return editor.getHeight() + 4 + font.lineHeight + 8; }

    private void editor() {
        int inner = width - 4;
        if (editor == null || editor.font() != font || editor.getWidth() != inner) {
            var previous = editor;
            editor = new ChatInput(font, 0, 0, inner).bare().mentions(editorMentions);
            editor.setValue(previous == null ? "" : previous.getValue());
            editor.keepEditingState(previous);
            editor.setFocused(focused);
            editor.setValueListener(value -> { editorMentions.edited(value); error = ""; relayout.run(); });
        }
        int lines = Math.max(budget, rowHeight() * 3);
        editor.setHeight(Math.clamp(editor.getInnerHeight() + 8, 17, Math.max(17, lines)));
    }

    private void edit(JsonObject message) {
        if (editing != null || !usable.getAsBoolean()) return;
        editing = message.deepCopy();
        var block = firstText(editing);
        String text = block == null ? "" : AgentModels.text(block, "text");
        // Mentions keep their place as ranges of the message's own text.
        editorMentions = new ComposerMentions(access, agentId, () -> "", () -> "");
        var placed = new ArrayList<ComposerMentions.Mention>();
        if (block != null) for (var value : AgentModels.array(block, "mentions")) {
            var mention = value.getAsJsonObject();
            int start = mention.get("start").getAsInt(), end = mention.get("end").getAsInt();
            if (start >= 0 && start < end && end <= text.length())
                placed.add(new ComposerMentions.Mention(start, end, text.substring(start, end), "", AgentModels.object(mention, "resource").deepCopy()));
        }
        editor = null;
        editor();
        editor.setValue(text);
        editorMentions.place(text, placed);
        focused = true;
        editor.setFocused(true);
        heldUntil = 0;
        saving = false;
        error = "";
        String id = id(editing);
        hold(id);
        relayout.run();
    }

    private boolean held() { return Util.getMillis() < heldUntil; }

    private void hold(String id) {
        renewAt = Long.MAX_VALUE;
        store.hold(id).whenComplete((reply, failure) -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
            if (editing == null || !id(editing).equals(id)) {
                // Saved or cancelled before the hold landed; don't leave it holding.
                if (failure == null) store.release(id).exceptionally(ignored -> null);
                return;
            }
            if (failure != null && held()) {
                // A renewal can fail for a moment while the hold still lasts; try again soon. If the message has gone
                // on, it leaves the queue and layout closes the editor.
                renewAt = Util.getMillis() + 5_000;
                return;
            }
            if (failure != null) {
                // Already on its way to the agent; nothing left to edit.
                fail.accept(Errors.couldNot("edit the message", failure));
                closeEditor(false);
                relayout.run();
                return;
            }
            long lease = reply != null && reply.has("leaseMs") ? reply.get("leaseMs").getAsLong() : 120_000;
            heldUntil = Util.getMillis() + lease;
            renewAt = Util.getMillis() + lease / 2;
        }));
    }

    // What the game tells the agent, such as its intro or a notice, isn't the player's to see or edit.
    private static boolean players(JsonElement item) {
        return item.isJsonObject() && !AgentModels.text(item.getAsJsonObject(), "visibility").equals("agent-only")
            && !ChatTimeline.fromGame(AgentModels.text(item.getAsJsonObject(), "text"));
    }

    private static JsonObject firstText(JsonObject message) {
        for (var item : AgentModels.array(message, "content"))
            if (players(item) && AgentModels.text(item.getAsJsonObject(), "type").equals("text")) return item.getAsJsonObject();
        return null;
    }

    private boolean hasOtherContent() {
        var block = firstText(editing);
        for (var item : AgentModels.array(editing, "content")) if (item != block && players(item)) return true;
        return false;
    }

    private boolean canSave() { return !saving && usable.getAsBoolean() && (!editor.getValue().isBlank() || hasOtherContent()); }

    private void save() {
        if (!canSave()) return;
        String id = id(editing);
        var outgoing = editorMentions.outgoing(editor.getValue().strip());
        var text = new JsonObject();
        text.addProperty("type", "text");
        text.addProperty("text", AgentModels.text(outgoing, "text"));
        text.add("mentions", outgoing.get("mentions"));
        var block = firstText(editing);
        var input = new JsonArray();
        if (block == null && !editor.getValue().isBlank()) input.add(text);
        for (var item : AgentModels.array(editing, "content")) {
            if (item != block) input.add(item.deepCopy());
            else if (!editor.getValue().isBlank()) input.add(text);
        }
        saving = true;
        store.update(id, updatedAt(editing), input)
            .whenComplete((reply, failure) -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
                if (editing == null || !id(editing).equals(id)) return;
                saving = false;
                if (failure != null) {
                    error = Errors.sentence(failure).contains("changed since editing") ? "Changed elsewhere. Reopen it to edit." : Errors.couldNot("save", failure);
                    return;
                }
                if (reply != null && reply.has("id")) saved.put(id, reply);
                closeEditor(false);
                relayout.run();
            }));
    }

    void cancel() {
        if (editing == null) return;
        closeEditor(true);
        relayout.run();
    }

    /** Ends editing; release lets a held message go on as it would have. */
    private void closeEditor(boolean release) {
        if (release && held()) {
            String id = id(editing);
            store.release(id).exceptionally(failure -> null);
        }
        editing = null;
        editor = null;
        // The editor's Save and field hits must not outlive it before the next frame redraws.
        hits.clear();
        heldUntil = 0;
        saving = focused = false;
        error = "";
    }

    /** The chat is going away: let any held message go. */
    void close() { if (editing != null) closeEditor(true); }

    private void renderEditing(GuiGraphicsExtractor graphics, int x0, int x1, int y, int mouseX, int mouseY) {
        if (Util.getMillis() >= renewAt) hold(id(editing));
        int index = index(id(editing));
        y = drawSlivers(graphics, x0, x1, y, index, true);
        int bottom = y + editorHeight();
        Composer.panel(graphics, x0, y, x1, bottom, focused ? 0x90FFFFFF : Composer.EDGE);
        editor.setX(x0 + 2);
        editor.setY(y + 2);
        editor./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(graphics/*? if <26.4 {*//*, mouseX, mouseY, 0*//*?}*/);
        hits.add(new Hit(x0, y, x1, y + editor.getHeight() + 4, this::focus));
        // Its footer: what the hold means, or what went wrong, then Cancel and Save.
        int footY = bottom - font.lineHeight - 5;
        int right = x1 - 6;
        right = key(graphics, "↵", "Save", right, footY, canSave(), mouseX, mouseY, this::save) - 8;
        right = key(graphics, "Esc", "Cancel", right, footY, true, mouseX, mouseY, this::cancel) - 8;
        String note = !error.isEmpty() ? error : saving ? "Saving…" : !held() ? "Holding…"
            : queued.size() - index > 1 ? "Held, with the messages behind it" : "Held while you edit";
        graphics.text(font, font.plainSubstrByWidth(note, Math.max(0, right - x0 - 8)), x0 + 6, footY, error.isEmpty() ? Composer.DIM : Composer.ERROR, false);
        drawSlivers(graphics, x0, x1, bottom, queued.size() - index - 1, false);
    }

    /** A key hint and its label, clickable, ending at right. Returns where it starts. */
    private int key(GuiGraphicsExtractor graphics, String key, String label, int right, int y, boolean ready, int mouseX, int mouseY, Runnable action) {
        int x = right - KeyBadge.width(key) - 3 - font.width(label);
        if (ready && Composer.within(mouseX, mouseY, x - 3, y - 2, right + 3, y + font.lineHeight + 1)) graphics.fill(x - 3, y - 2, right + 3, y + font.lineHeight + 1, 0x70000000);
        KeyBadge.draw(graphics, key, x, y - 1);
        graphics.text(font, label, x + KeyBadge.width(key) + 3, y, ready ? Composer.MUTED : Composer.DIM, false);
        if (ready) hits.add(new Hit(x - 3, y - 2, right + 3, y + font.lineHeight + 1, action));
        return x;
    }

    private void focus() { focused = true; editor.setFocused(true); }

    private void delete(JsonObject message) {
        String id = id(message);
        if (!deleting.isEmpty()) return;
        deleting = id;
        store.cancel(id).whenComplete((unused, failure) -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
            deleting = "";
            if (failure != null) fail.accept(Errors.couldNot("delete the message", failure));
        }));
    }

    // --- input

    /** Handles a click on the queue. Focus leaves the edited message when the click lands elsewhere. */
    boolean mouseClicked(double x, double y, int button) {
        if (editing != null && button == InputConstants.MOUSE_BUTTON_LEFT && editor.isMouseOver(x, y)) { focus(); return editor.mouseClicked(x, y, button); }
        for (var hit : List.copyOf(hits)) if (button == InputConstants.MOUSE_BUTTON_LEFT && hit.contains(x, y)) { hit.action().run(); return true; }
        blur();
        return false;
    }

    boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return focused() && editor.mouseDragged(x, y, button, dx, dy);
    }

    /** Scrolls the stack, or the edited message, while the pointer is over it. */
    boolean mouseScrolled(double x, double y, double vertical, int x0, int x1, int top, int bottom) {
        if (x < x0 || x >= x1 || y < top || y >= bottom) return false;
        if (editing != null) { editor.mouseScrolled(x, y, 0, vertical); return true; }
        int next = Math.clamp(offset - (int) Math.signum(vertical), 0, Math.max(0, queued.size() - rows));
        if (next != offset) { offset = next; relayout.run(); }
        return true;
    }

    boolean keyPressed(int key, int scanCode, int modifiers) {
        if (!focused()) return false;
        if (key == InputConstants.KEY_ESCAPE) { cancel(); return true; }
        if ((key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) && (modifiers & Keys.MOD_SHIFT) == 0) { save(); return true; }
        editor.keyPressed(key, scanCode, modifiers);
        return true;
    }

    boolean charTyped(char character, int modifiers) {
        if (!focused()) return false;
        editor.charTyped(character, modifiers);
        return true;
    }

    // --- text

    /** One line: the message's own words, then any attachments. */
    private static String preview(JsonObject message) {
        var words = new ArrayList<String>();
        int files = 0;
        for (var item : AgentModels.array(message, "content")) {
            if (!players(item)) continue;
            var block = item.getAsJsonObject();
            if (!AgentModels.text(block, "type").equals("text")) { files++; continue; }
            String text = AgentModels.text(block, "text");
            words.add(text.strip().replaceAll("\\s+", " "));
        }
        String text = String.join(" ", words).strip();
        String attached = files == 0 ? "" : files == 1 ? "1 attachment" : files + " attachments";
        return text.isEmpty() ? attached : attached.isEmpty() ? text : text + " - " + attached;
    }

    JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("count", queued.size());
        result.addProperty("offset", offset);
        result.addProperty("rows", rows);
        result.addProperty("editing", editing == null ? "" : id(editing));
        result.addProperty("held", held());
        result.addProperty("focused", focused);
        if (editor != null) result.addProperty("editorText", editor.getValue());
        result.addProperty("error", error);
        return result;
    }
}
