package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import toomanyagents.StarterAgents;

/**
 * A settings form's mob list: portraits, typed search, arrows and Enter. It picks one mob, or with several it
 * toggles mobs and stays open. A blank id is the form's fallback, such as Random.
 */
final class MobPicker {
    record Choice(String id, String label) {}
    // A divider row above other mods' mobs; never chosen.
    private static final Choice MODDED = new Choice("#modded", "Modded");
    // The last row of a list that leads to where its mobs are chosen.
    static final String EDIT_LIST = "Edit mob list…";

    // The same frame, rows and colors as the form's other dropdowns.
    private static final int ROW = 22, ICON = 16, FRAME = 0xFFAAAAAA, PANEL = 0xFF252525, HIGHLIGHT = 0xFF505050;
    private static final int WHITE = 0xFFFFFFFF, MUTED = 0xFFA0A0A0, DIM = 0xFF777777;
    private final Font font = Minecraft.getInstance().font;
    private final List<Choice> mobs;
    private final Set<String> chosen;
    private final boolean several;
    private final Consumer<String> pick;
    private final Consumer<List<String>> change;
    // A row under the list that leads elsewhere; clicked only, never keyed.
    private final String footer;
    private final Runnable footerAction;
    private final int x0, y0, width, rows, headers, footers;
    private List<Choice> visible;
    private String filter = "";
    private int highlight, scroll, lastMouseX = -1, lastMouseY = -1;

    /** Picks one mob, opening just under a 20-high button at (x, y), with a footer row when footerAction isn't null. */
    MobPicker(List<Choice> mobs, String selected, Consumer<String> pick, String footer, Runnable footerAction, int x, int y, int width, int screenHeight) {
        this(mobs, Set.of(selected), false, pick, null, footer, footerAction, x, y, width, screenHeight);
    }

    /** Toggles mobs in and out of chosen, reporting each change in the list's order. */
    MobPicker(List<Choice> mobs, List<String> chosen, Consumer<List<String>> change, int x, int y, int width, int screenHeight) {
        this(mobs, chosen, true, null, change, "", null, x, y, width, screenHeight);
    }

    private MobPicker(List<Choice> mobs, java.util.Collection<String> chosen, boolean several, Consumer<String> pick, Consumer<List<String>> change,
                       String footer, Runnable footerAction, int x, int y, int width, int screenHeight) {
        // The fallback first, then defaults, the others that work well, the quirky rest, and other mods' mobs.
        this.mobs = mobs.stream().sorted(java.util.Comparator.<Choice>comparingInt(mob -> mob.id().isBlank() ? -1 : StarterAgents.rank(mob.id()))
            .thenComparing(mob -> StarterAgents.modded(mob.id()))).toList();
        this.chosen = new LinkedHashSet<>(chosen);
        this.several = several;
        this.pick = pick;
        this.change = change;
        this.footer = footer;
        this.footerAction = footerAction;
        this.width = width;
        // Several adds a row for adding and clearing all.
        headers = several ? 2 : 1;
        footers = footerAction == null ? 0 : 1;
        rows = Math.max(1, Math.min(7, (screenHeight - 40) / ROW) - headers - footers);
        x0 = x;
        // Moved up when the screen has no room below.
        y0 = Math.clamp(y + 22, 8, Math.max(8, screenHeight - (rows + headers + footers) * ROW - 4 - 8));
        refilter("");
    }

    // The list shrinks to its matches from the bottom, so the search stays put.
    private int height() { return (Math.clamp(visible.size(), 1, rows) + headers + footers) * ROW + 4; }
    private int listTop() { return y0 + 2 + headers * ROW; }
    private int footerTop() { return listTop() + Math.clamp(visible.size(), 1, rows) * ROW; }

    void render(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int x1 = x0 + width, y1 = y0 + height();
        // The mouse takes the highlight only when it moves, so a resting cursor doesn't fight the arrow keys.
        boolean moved = mouseX != lastMouseX || mouseY != lastMouseY;
        lastMouseX = mouseX; lastMouseY = mouseY;
        g.pose().pushMatrix();
        Draw.lift(g, 300);
        g.fill(x0 - 1, y0 - 1, x1 + 1, y1 + 1, FRAME);
        g.fill(x0, y0, x1, y1, PANEL);
        int y = y0 + 2, text = (ROW - 8) / 2;
        if (filter.isEmpty()) g.text(font, "Type to filter", x0 + 8, y + text, DIM, false);
        else g.text(font, font.plainSubstrByWidth(filter, width - 20) + "_", x0 + 8, y + text, WHITE, false);
        y += ROW;
        if (several) {
            // Add all and Clear all act on the matching mobs; quirky ones are only added one at a time.
            int middle = x0 + width / 2;
            boolean over = mouseY >= y && mouseY < y + ROW && mouseX >= x0 + 2 && mouseX < x1 - 2;
            if (over) g.fill(mouseX < middle ? x0 + 2 : middle, y, mouseX < middle ? middle : x1 - 2, y + ROW, HIGHLIGHT);
            g.fill(x0 + 2, y - 1, x1 - 2, y, 0xFF3A3A3A);
            g.centeredText(font, "Add all", (x0 + middle) / 2, y + text, WHITE);
            g.centeredText(font, "Clear all", (middle + x1) / 2, y + text, WHITE);
            y += ROW;
        }
        g.fill(x0 + 2, y - 1, x1 - 2, y, 0xFF3A3A3A);
        if (visible.isEmpty()) g.text(font, "No matches", x0 + 8, y + text, DIM, false);
        // Dimmed rows say why on hover.
        boolean overQuirky = false;
        for (int i = 0; i < rows && scroll + i < visible.size(); i++) {
            int index = scroll + i, rowY = y + i * ROW;
            var mob = visible.get(index);
            if (mob == MODDED) {
                int ruleY = rowY + ROW / 2, labelEnd = x0 + 8 + font.width(mob.label());
                g.text(font, mob.label(), x0 + 8, rowY + text, DIM, false);
                g.fill(labelEnd + 6, ruleY, x1 - 8, ruleY + 1, 0xFF3A3A3A);
                continue;
            }
            boolean over = mouseX >= x0 + 2 && mouseX < x1 - 2 && mouseY >= rowY && mouseY < rowY + ROW;
            boolean quirky = !mob.id().isBlank() && StarterAgents.quirky(mob.id());
            if (moved && over) highlight = index;
            if (over && quirky) overQuirky = true;
            if (index == highlight) g.fill(x0 + 2, rowY, x1 - 2, rowY + ROW, HIGHLIGHT);
            icon(g, mob.id(), x0 + 6, rowY + (ROW - ICON) / 2, ICON);
            boolean current = chosen.contains(mob.id());
            int labelX = x0 + 6 + ICON + 6, mark = x1 - 8 - 10, room = mark - 6 - labelX;
            g.text(font, font.plainSubstrByWidth(mob.label(), room), labelX, rowY + text, StarterAgents.quirky(mob.id()) ? MUTED : WHITE, false);
            // A box for each mob when choosing several; a tick for the one in use otherwise.
            if (several) g.outline(mark, rowY + 6, 10, 10, current ? WHITE : DIM);
            if (current) g.text(font, "✔", mark + (10 - font.width("✔")) / 2 + 1, rowY + text, WHITE, false);
        }
        if (visible.size() > rows) {
            // A thin bar shows where the visible rows sit in the longer list.
            int track = rows * ROW, thumb = Math.max(8, track * rows / visible.size()), top = y + (track - thumb) * scroll / (visible.size() - rows);
            g.fill(x1 - 3, top, x1 - 1, top + thumb, 0xFFB0B0B0);
        }
        if (footerAction != null) {
            int top = footerTop();
            boolean over = mouseX >= x0 + 2 && mouseX < x1 - 2 && mouseY >= top && mouseY < top + ROW;
            g.fill(x0 + 2, top - 1, x1 - 2, top, 0xFF3A3A3A);
            if (over) g.fill(x0 + 2, top, x1 - 2, top + ROW, HIGHLIGHT);
            g.text(font, font.plainSubstrByWidth(footer, width - 16), x0 + 8, top + text, over ? WHITE : MUTED, false);
        }
        if (overQuirky) g.setTooltipForNextFrame(font, net.minecraft.network.chat.Component.literal("May be limited by size or where they can move"), mouseX, mouseY);
        g.pose().popMatrix();
    }

    /** A mob's portrait, or a quiet mark for the blank fallback. */
    static void icon(GuiGraphicsExtractor g, String mob, int x, int y, int size) {
        if (!mob.isBlank()) { AgentPortraits.render(g, mob, x, y, size); return; }
        var font = Minecraft.getInstance().font;
        g.outline(x, y, size, size, 0xFF777777);
        g.text(font, "?", x + (size - font.width("?") + 1) / 2, y + (size - 8) / 2, MUTED, false);
    }

    /** False when the list should close: a click outside, or on the footer. */
    boolean mouseClicked(double x, double y) {
        if (x < x0 - 1 || x > x0 + width || y < y0 - 1 || y > y0 + height()) return false;
        if (several && y >= y0 + 2 + ROW && y < listTop()) {
            boolean add = x < x0 + width / 2;
            var ids = visible.stream().map(Choice::id).filter(id -> !add || !StarterAgents.quirky(id)).toList();
            if (add) chosen.addAll(ids); else ids.forEach(chosen::remove);
            report();
            return true;
        }
        if (footerAction != null && y >= footerTop()) { footerAction.run(); return false; }
        int index = scroll + (int) Math.floor((y - listTop()) / ROW);
        if (y >= listTop() && index < visible.size()) choose(index);
        return true;
    }

    void scrolled(double amount) { scroll = Math.clamp(scroll - (int) Math.signum(amount), 0, Math.max(0, visible.size() - rows)); }

    /** False when Escape closes the list; the first Escape only clears a filter. */
    boolean keyPressed(int key) {
        switch (key) {
            case InputConstants.KEY_ESCAPE -> { if (filter.isEmpty()) return false; refilter(""); }
            case InputConstants.KEY_BACKSPACE -> { if (!filter.isEmpty()) refilter(filter.substring(0, filter.length() - 1)); }
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> choose(highlight);
            case InputConstants.KEY_UP, InputConstants.KEY_DOWN -> {
                if (visible.isEmpty()) break;
                int step = key == InputConstants.KEY_DOWN ? 1 : -1;
                highlight = Math.floorMod(highlight + step, visible.size());
                if (visible.get(highlight) == MODDED) highlight = Math.floorMod(highlight + step, visible.size());
                scroll = Math.clamp(scroll, Math.max(0, highlight - rows + 1), highlight);
            }
            default -> {}
        }
        return true;
    }

    void charTyped(int character) {
        if (Character.isLetterOrDigit(character) || character == ' ' || character == '-') refilter(filter + Character.toString(character));
    }

    private void refilter(String text) {
        filter = text;
        String needle = text.toLowerCase(Locale.ROOT);
        visible = new java.util.ArrayList<>(mobs.stream().filter(mob -> mob.label().toLowerCase(Locale.ROOT).contains(needle)).toList());
        for (int i = 0; i < visible.size(); i++)
            if (StarterAgents.modded(visible.get(i).id())) { visible.add(i, MODDED); break; }
        // The mob in use stays highlighted while it matches.
        highlight = several ? 0 : Math.max(0, visible.stream().map(Choice::id).toList().indexOf(chosen.iterator().next()));
        if (!visible.isEmpty() && visible.get(highlight) == MODDED) highlight++;
        scroll = Math.clamp(highlight - rows / 2, 0, Math.max(0, visible.size() - rows));
    }

    private void choose(int index) {
        if (index < 0 || index >= visible.size()) return;
        if (visible.get(index) == MODDED) return;
        String id = visible.get(index).id();
        if (!several) { pick.accept(id); return; }
        if (!chosen.remove(id)) chosen.add(id);
        report();
    }

    private void report() { change.accept(mobs.stream().map(Choice::id).filter(chosen::contains).toList()); }
}
