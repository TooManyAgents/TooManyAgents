package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayDeque;
import java.text.BreakIterator;
import java.util.Locale;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Whence;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
//? if >=26.3 {
import net.minecraft.client.input.InputQuirks;
//?} else {
/*import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.renderer.rendertype.RenderType;
*///?}

/** Native multiline editing with chat's insertion and read-only behavior. */
final class ChatInput extends /*? if >=26.3 {*/TextArea/*?} else {*//*MultiLineEditBox*//*?}*/ {
    private record Edit(String text, int cursor, int anchor, java.util.List<ComposerMentions.Mention> mentions) {}
    private final ArrayDeque<Edit> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private Edit lastEdit;
    private String editKind = "";
    private long editedAt, clickedAt;
    private double clickedX, clickedY;
    private int clicks, unitStart, unitEnd;

    private boolean bare;
    private ComposerMentions mentions;
    private final Font font;
    // The native field wraps at the width it was made with, whatever width it is given later.
    private final int wrapWidth;
    private static final int TEXT = 0xFFE0E0E0, CURSOR = 0xFFD0D0D0;
    private long focusedAt = Util.getMillis();

    Font font() { return font; }

    ChatInput(Font font, int x, int y, int width) {
        super(font, x, y, width, 20, Component.literal("Message your agent…"), Component.literal("Message to agent"));
        this.font = font;
        wrapWidth = width - totalInnerPadding();
        setCharacterLimit(32768);
    }

    /** Text only, for a screen that draws its own field. */
    ChatInput bare() { bare = true; return this; }

    /** Mentions are tinted where they sit in the text. */
    ChatInput mentions(ComposerMentions mentions) { this.mentions = mentions; return this; }

    int cursor() { return textField.cursor(); }

    /** Replaces start to end with text, as one undoable edit, leaving the caret after it. */
    void replace(int start, int end, String text) {
        var before = snapshot();
        select(start, end);
        textField.insertText(text);
        recordEdit(before, "insert");
        editKind = "";
    }

    @Override protected void extractBackground(GuiGraphicsExtractor graphics) { if (!bare) super.extractBackground(graphics); }

    void insertText(String text) {
        if (!active) return;
        var before = snapshot();
        textField.insertText(text.replace("\r\n", "\n").replace('\r', '\n'));
        recordEdit(before, "insert");
        editKind = "";
    }

    @Override public void setHeight(int height) {
        super.setHeight(height);
        setScrollAmount(scrollAmount());
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        return isMouseOver(mouseX, mouseY) && super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    static boolean shortcut(int modifiers) {
        return (modifiers & (InputConstants.MOD_CONTROL | Keys.MOD_SUPER)) != 0;
    }

    private Edit snapshot() {
        return new Edit(getValue(), textField.cursor(), textField.selectCursor, mentions == null ? java.util.List.of() : java.util.List.copyOf(mentions.placed()));
    }

    private void select(int anchor, int cursor) {
        textField.setSelecting(false);
        textField.seekCursor(Whence.ABSOLUTE, anchor);
        textField.setSelecting(true);
        textField.seekCursor(Whence.ABSOLUTE, cursor);
        textField.setSelecting(false);
    }

    private void recordEdit(Edit before, String kind) {
        if (before.text().equals(getValue())) return;
        long now = Util.getMillis();
        if (!kind.equals(editKind) || now - editedAt > 750 || !before.equals(lastEdit)) {
            undo.addLast(before);
            if (undo.size() > 100) undo.removeFirst();
        }
        redo.clear();
        editedAt = now;
        editKind = kind;
        lastEdit = snapshot();
    }

    private void restore(Edit edit) {
        super.setValue(edit.text());
        // Undo brings back the mentions the edit had removed.
        if (mentions != null) mentions.place(edit.text(), edit.mentions());
        select(edit.anchor(), edit.cursor());
        editKind = "";
    }

    void keepEditingState(ChatInput previous) {
        if (previous == null || !getValue().equals(previous.getValue())) return;
        undo.addAll(previous.undo);
        redo.addAll(previous.redo);
        select(previous.textField.selectCursor, previous.textField.cursor());
    }

    @Override public void setValue(String text) {
        super.setValue(text);
        if (undo != null) { undo.clear(); redo.clear(); }
        editKind = "";
    }

    private int wordBoundary(boolean right) {
        String text = getValue();
        int cursor = textField.cursor();
        if (right) {
            while (cursor < text.length() && !Character.isWhitespace(text.charAt(cursor))) cursor++;
            while (cursor < text.length() && Character.isWhitespace(text.charAt(cursor))) cursor++;
        } else {
            while (cursor > 0 && Character.isWhitespace(text.charAt(cursor - 1))) cursor--;
            while (cursor > 0 && !Character.isWhitespace(text.charAt(cursor - 1))) cursor--;
        }
        return cursor;
    }

    private boolean navigate(int key, int modifiers) {
        boolean mac = /*? if >=26.3 {*/InputQuirks.ON_OSX/*?} else {*//*Minecraft.ON_OSX*//*?}*/;
        boolean shift = (modifiers & Keys.MOD_SHIFT) != 0;
        boolean macCommand = mac && (modifiers & Keys.MOD_SUPER) != 0;
        boolean word = (modifiers & InputConstants.MOD_CONTROL) != 0
            || mac && (modifiers & Keys.MOD_ALT) != 0;
        int cursor = textField.cursor(), target;
        String text = getValue();
        if (macCommand && (key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN)) {
            target = key == InputConstants.KEY_UP ? 0 : text.length();
        } else if (macCommand && (key == InputConstants.KEY_LEFT || key == InputConstants.KEY_RIGHT || key == InputConstants.KEY_BACKSPACE)) {
            int end = text.indexOf('\n', cursor);
            target = key == InputConstants.KEY_RIGHT ? (end < 0 ? text.length() : end) : text.lastIndexOf('\n', cursor - 1) + 1;
        } else if (word && (key == InputConstants.KEY_LEFT || key == InputConstants.KEY_RIGHT || key == InputConstants.KEY_BACKSPACE || key == InputConstants.KEY_DELETE)) {
            target = wordBoundary(key == InputConstants.KEY_RIGHT || key == InputConstants.KEY_DELETE);
        } else if (!shift && !word && !macCommand && textField.hasSelection() && (key == InputConstants.KEY_LEFT || key == InputConstants.KEY_RIGHT)) {
            target = key == InputConstants.KEY_LEFT ? Math.min(cursor, textField.selectCursor) : Math.max(cursor, textField.selectCursor);
        } else return false;
        if (key == InputConstants.KEY_BACKSPACE || key == InputConstants.KEY_DELETE) {
            if (!textField.hasSelection()) select(cursor, target);
            textField.insertText("");
        } else select(shift ? textField.selectCursor : target, target);
        return true;
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (!active) return false;
        boolean command = shortcut(modifiers), shift = (modifiers & Keys.MOD_SHIFT) != 0;
        if (command && (key == InputConstants.KEY_Z || key == InputConstants.KEY_Y)) {
            boolean forward = key == InputConstants.KEY_Y || shift;
            var source = forward ? redo : undo;
            var destination = forward ? undo : redo;
            if (!source.isEmpty()) { destination.addLast(snapshot()); restore(source.removeLast()); }
            return true;
        }
        var before = snapshot();
        boolean handled;
        if (command && key == InputConstants.KEY_A) { select(0, getValue().length()); handled = true; }
        else if (command && (key == InputConstants.KEY_C || key == InputConstants.KEY_X)) {
            if (textField.hasSelection()) {
                Minecraft.getInstance().keyboardHandler.setClipboard(textField.getSelectedText());
                if (key == InputConstants.KEY_X) textField.insertText("");
            }
            handled = true;
        } else if (command && key == InputConstants.KEY_V) {
            insertText(Minecraft.getInstance().keyboardHandler.getClipboard());
            return true;
        } else handled = navigate(key, modifiers) || super.keyPressed(key, scanCode, modifiers);
        boolean deleting = key == InputConstants.KEY_BACKSPACE || key == InputConstants.KEY_DELETE;
        recordEdit(before, deleting ? "delete" + key : "command");
        if (!deleting) editKind = "";
        clicks = 0;
        return handled;
    }

    @Override public boolean charTyped(char character, int modifiers) {
        if (!active) return false;
        var before = snapshot();
        boolean handled = super.charTyped(character, modifiers);
        recordEdit(before, "typing");
        clicks = 0;
        return handled;
    }

    private int[] selectionUnit(int cursor) {
        String text = getValue();
        if (text.isEmpty()) return new int[]{0, 0};
        int position = Math.min(cursor, text.length() - 1);
        if (clicks == 3) {
            int start = text.lastIndexOf('\n', position - 1) + 1;
            int end = text.indexOf('\n', position);
            return new int[]{start, end < 0 ? text.length() : end + 1};
        }
        var words = BreakIterator.getWordInstance(Locale.ROOT);
        words.setText(text);
        int start = words.preceding(position + 1), end = words.following(position);
        return new int[]{Math.max(0, start), end < 0 ? text.length() : end};
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        editKind = "";
        boolean handled = super.mouseClicked(x, y, button);
        if (!handled || button != InputConstants.MOUSE_BUTTON_LEFT || !withinContentAreaPoint(x, y)) return handled;
        long now = Util.getMillis();
        clicks = now - clickedAt <= 350 && Math.abs(x - clickedX) <= 4 && Math.abs(y - clickedY) <= 4 ? clicks % 3 + 1 : 1;
        clickedAt = now; clickedX = x; clickedY = y;
        if (clicks > 1) {
            var unit = selectionUnit(textField.cursor());
            unitStart = unit[0]; unitEnd = unit[1];
            select(unitStart, unitEnd);
        }
        return true;
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (clicks > 1 && button == InputConstants.MOUSE_BUTTON_LEFT && withinContentAreaPoint(x, y)) {
            textField.seekCursorToPoint(x - getX() - innerPadding(), y - getY() - innerPadding() + scrollAmount());
            var unit = selectionUnit(textField.cursor());
            if (unit[0] < unitStart) select(unitEnd, unit[0]);
            else select(unitStart, Math.max(unitEnd, unit[1]));
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override public void setFocused(boolean focused) {
        super.setFocused(focused);
        if (focused) focusedAt = Util.getMillis();
    }

    @Override protected void renderContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        String text = getValue();
        if (text.isEmpty() && !isFocused()) { if (!bare) /*? if >=26.3 {*/renderPlaceholder(graphics)/*?} else {*//*super.renderContents(graphics, mouseX, mouseY, partialTick)*//*?}*/; return; }
        boolean marked = mentions != null && !mentions.placed().isEmpty();
        // Tints go under the text, and the mentions' own letters are drawn again over it in their color.
        if (marked) eachMention(text, (x0, x1, y, segment) -> fill(graphics, false, x0 - 1, y - 1, x1 + 1, y + 9, ComposerMentions.TINT));
        renderText(graphics, text);
        if (!marked) return;
        eachMention(text, (x0, x1, y, segment) -> text(graphics, segment, x0, y, ComposerMentions.INK, ChatFont.shadow(font)));
        // A command's arguments, until some are typed.
        for (var mention : mentions.placed()) {
            if (mention.hint().isEmpty() || !text.substring(Math.min(mention.end(), text.length())).isBlank()) continue;
            int lineY = getY() + innerPadding();
            float x = -1;
            for (var line : lines(text)) {
                if (mention.end() >= line[0] && mention.end() <= line[1]) {
                    x = getX() + innerPadding() + width(text.substring(line[0], mention.end())) + width(" ");
                    break;
                }
                lineY += 9;
            }
            float room = getX() + getWidth() - innerPadding() - x;
            if (x < 0 || room <= 0) continue;
            String hint = font.width(mention.hint()) <= room ? mention.hint() : font.plainSubstrByWidth(mention.hint(), (int) room - font.width("…")) + "…";
            text(graphics, hint, x, lineY, Composer.DIM, false);
        }
    }

    /**
     * The native editor's text, cursor and selection, each line drawn whole. The native editor draws a line in two
     * parts either side of the cursor, from a rounded position, so text with fractional widths shifts as it blinks.
     */
    private void renderText(GuiGraphicsExtractor graphics, String text) {
        int cursor = textField.cursor(), x = getX() + innerPadding(), y = getY() + innerPadding();
        boolean blink = isFocused() && (Util.getMillis() - focusedAt) / 300 % 2 == 0;
        int selectFrom = Math.min(cursor, textField.selectCursor), selectTo = Math.max(cursor, textField.selectCursor);
        var lines = lines(text);
        for (int i = 0; i < lines.size(); i++, y += 9) {
            int begin = lines.get(i)[0], end = lines.get(i)[1];
            if (!withinContentAreaTopBottom(y, y + 9)) continue;
            graphics.text(font, text.substring(begin, end), x, y, TEXT, ChatFont.shadow(font));
            if (blink && cursor >= begin && cursor <= end) {
                float at = x + width(text.substring(begin, cursor));
                if (cursor < text.length()) fill(graphics, false, at, y - 1, at + 1, y + 10, CURSOR);
                else text(graphics, "_", at, y, CURSOR, ChatFont.shadow(font));
            }
            if (selectFrom < selectTo && selectFrom <= end && selectTo >= begin) {
                float from = x + width(text.substring(begin, Math.max(selectFrom, begin)));
                float to = selectTo > end ? getX() + width - innerPadding() : x + width(text.substring(begin, selectTo));
                fill(graphics, true, from, y, to, y + 9, 0xFF0000FF);
            }
        }
    }

    private float width(String text) { return font.getSplitter().stringWidth(text); }

    /** A fill at fractional positions, which the native fill can't take; a highlight inverts the text under it. */
    private static void fill(GuiGraphicsExtractor graphics, boolean highlight, float x0, float y0, float x1, float y1, int color) {
        graphics.pose().pushMatrix();
        //? if >=1.21.6 {
        graphics.pose().translate(x0, y0);
        graphics.pose().scale(x1 - x0, y1 - y0);
        if (!highlight) graphics.fill(0, 0, 1, 1, color);
        else graphics.textHighlight(0, 0, 1, 1, true);
        //?} else {
        /*graphics.pose().translate(x0, y0, 0);
        graphics.pose().scale(x1 - x0, y1 - y0, 1);
        if (!highlight) graphics.fill(0, 0, 1, 1, color);
        else graphics.fill(RenderType.guiTextHighlight(), 0, 0, 1, 1, color);
        *///?}
        graphics.pose().popMatrix();
    }

    /** Text at a fractional x. */
    private void text(GuiGraphicsExtractor graphics, String text, float x, int y, int color, boolean shadow) {
        //? if >=1.21.6 {
        graphics.pose().pushMatrix();
        graphics.pose().translate(x, y);
        graphics.text(font, text, 0, 0, color, shadow);
        graphics.pose().popMatrix();
        //?} else
        //graphics.text(font, text, x, y, color, shadow);
    }

    /** The text's wrapped lines, as the native field wraps them. */
    private java.util.List<int[]> lines(String text) {
        var lines = new java.util.ArrayList<int[]>();
        font.getSplitter().splitLines(text, wrapWidth, net.minecraft.network.chat.Style.EMPTY, false,
            (style, start, end) -> lines.add(new int[] {start, end}));
        // The splitter gives no line for empty text or after a final newline, where the cursor still sits.
        if (text.isEmpty() || text.endsWith("\n")) lines.add(new int[] {text.length(), text.length()});
        return lines;
    }

    private interface Segment { void at(float x0, float x1, int y, String text); }

    private void eachMention(String text, Segment segment) {
        int y = getY() + innerPadding();
        for (var line : lines(text)) {
            for (var mention : mentions.placed()) {
                int start = Math.max(mention.start(), line[0]), end = Math.min(mention.end(), line[1]);
                if (start >= end || end > text.length() || !withinContentAreaTopBottom(y, y + 9)) continue;
                float x0 = getX() + innerPadding() + width(text.substring(line[0], start));
                segment.at(x0, x0 + width(text.substring(start, end)), y, text.substring(start, end));
            }
            y += 9;
        }
    }

    @Override protected void renderDecorations(GuiGraphicsExtractor graphics) {
        // A thin line like the chat's scrollbar, without the native editor's character-count footer, clear of the send key.
        if (!scrollbarVisible()) return;
        int thumbHeight = Math.clamp(getHeight() * getHeight() / (getInnerHeight() + 4), 8, getHeight());
        int thumbY = getY() + (int) (scrollAmount() * (getHeight() - thumbHeight) / Math.max(1, getMaxScrollAmount()));
        ChatDetails.guiBar(graphics, getX() + getWidth() + 2, thumbY, thumbY + thumbHeight, 1, 0x80FFFFFF);
    }
}
