package toomanyagents.ui;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;
import toomanyagents.StarterAgents;

/**
 * A settings form's body list: portraits, typed search, arrows and Enter. It picks one body, or with several it
 * toggles bodies and stays open. A blank id is the form's fallback, such as Random.
 */
final class BodyPicker {
    record Body(String id, String label) {}
    // A divider row above the quirky bodies; never chosen.
    private static final Body QUIRKY = new Body("#quirky", "Quirky");

    // The same frame, rows and colors as the form's other dropdowns.
    private static final int ROW = 22, ICON = 16, FRAME = 0xFFAAAAAA, PANEL = 0xFF252525, HIGHLIGHT = 0xFF505050;
    private static final int WHITE = 0xFFFFFFFF, MUTED = 0xFFA0A0A0, DIM = 0xFF777777;
    private final Font font = Minecraft.getInstance().font;
    private final List<Body> bodies;
    private final Set<String> chosen;
    private final boolean several;
    private final Consumer<String> pick;
    private final Consumer<List<String>> change;
    private final int x0, y0, width, rows, headers;
    private List<Body> visible;
    private String filter = "";
    private int highlight, scroll, lastMouseX = -1, lastMouseY = -1;

    /** Picks one body, opening just under a 20-high button at (x, y). */
    BodyPicker(List<Body> bodies, String selected, Consumer<String> pick, int x, int y, int width, int screenHeight) {
        this(bodies, Set.of(selected), false, pick, null, x, y, width, screenHeight);
    }

    /** Toggles bodies in and out of chosen, reporting each change in the list's order. */
    BodyPicker(List<Body> bodies, List<String> chosen, Consumer<List<String>> change, int x, int y, int width, int screenHeight) {
        this(bodies, chosen, true, null, change, x, y, width, screenHeight);
    }

    private BodyPicker(List<Body> bodies, java.util.Collection<String> chosen, boolean several, Consumer<String> pick, Consumer<List<String>> change,
                       int x, int y, int width, int screenHeight) {
        // The fallback first, then defaults, the others that work well, and the quirky rest.
        this.bodies = bodies.stream().sorted(java.util.Comparator.comparingInt(body -> body.id().isBlank() ? -1 : StarterAgents.rank(body.id()))).toList();
        this.chosen = new LinkedHashSet<>(chosen);
        this.several = several;
        this.pick = pick;
        this.change = change;
        this.width = width;
        // Several adds a row for adding and clearing all.
        headers = several ? 2 : 1;
        rows = Math.max(1, Math.min(7, (screenHeight - 40) / ROW) - headers);
        x0 = x;
        // Moved up when the screen has no room below.
        y0 = Math.clamp(y + 22, 8, screenHeight - (rows + headers) * ROW - 4 - 8);
        refilter("");
    }

    // The list shrinks to its matches from the bottom, so the search stays put.
    private int height() { return (Math.clamp(visible.size(), 1, rows) + headers) * ROW + 4; }
    private int listTop() { return y0 + 2 + headers * ROW; }

    void render(GuiGraphics g, int mouseX, int mouseY) {
        int x1 = x0 + width, y1 = y0 + height();
        // The mouse takes the highlight only when it moves, so a resting cursor doesn't fight the arrow keys.
        boolean moved = mouseX != lastMouseX || mouseY != lastMouseY;
        lastMouseX = mouseX; lastMouseY = mouseY;
        g.pose().pushPose();
        g.pose().translate(0, 0, 300);
        g.fill(x0 - 1, y0 - 1, x1 + 1, y1 + 1, FRAME);
        g.fill(x0, y0, x1, y1, PANEL);
        int y = y0 + 2, text = (ROW - 8) / 2;
        if (filter.isEmpty()) g.drawString(font, "Type to filter", x0 + 8, y + text, DIM, false);
        else g.drawString(font, font.plainSubstrByWidth(filter, width - 20) + "_", x0 + 8, y + text, WHITE, false);
        y += ROW;
        if (several) {
            // Add all and Clear all act on the matching bodies; quirky ones are only added one at a time.
            int middle = x0 + width / 2;
            boolean over = mouseY >= y && mouseY < y + ROW && mouseX >= x0 + 2 && mouseX < x1 - 2;
            if (over) g.fill(mouseX < middle ? x0 + 2 : middle, y, mouseX < middle ? middle : x1 - 2, y + ROW, HIGHLIGHT);
            g.fill(x0 + 2, y - 1, x1 - 2, y, 0xFF3A3A3A);
            g.drawCenteredString(font, "Add all", (x0 + middle) / 2, y + text, WHITE);
            g.drawCenteredString(font, "Clear all", (middle + x1) / 2, y + text, WHITE);
            y += ROW;
        }
        g.fill(x0 + 2, y - 1, x1 - 2, y, 0xFF3A3A3A);
        if (visible.isEmpty()) g.drawString(font, "No matches", x0 + 8, y + text, DIM, false);
        boolean overDivider = false;
        for (int i = 0; i < rows && scroll + i < visible.size(); i++) {
            int index = scroll + i, rowY = y + i * ROW;
            var body = visible.get(index);
            if (body == QUIRKY) {
                int ruleY = rowY + ROW / 2, labelEnd = x0 + 8 + font.width(body.label());
                g.drawString(font, body.label(), x0 + 8, rowY + text, DIM, false);
                g.fill(labelEnd + 6, ruleY, x1 - 8, ruleY + 1, 0xFF3A3A3A);
                overDivider = mouseX >= x0 + 2 && mouseX < x1 - 2 && mouseY >= rowY && mouseY < rowY + ROW;
                continue;
            }
            if (moved && mouseX >= x0 + 2 && mouseX < x1 - 2 && mouseY >= rowY && mouseY < rowY + ROW) highlight = index;
            if (index == highlight) g.fill(x0 + 2, rowY, x1 - 2, rowY + ROW, HIGHLIGHT);
            icon(g, body.id(), x0 + 6, rowY + (ROW - ICON) / 2, ICON);
            boolean current = chosen.contains(body.id());
            int labelX = x0 + 6 + ICON + 6, mark = x1 - 8 - 10, room = mark - 6 - labelX;
            g.drawString(font, font.plainSubstrByWidth(body.label(), room), labelX, rowY + text, StarterAgents.quirky(body.id()) ? MUTED : WHITE, false);
            // A box for each body when choosing several; a tick for the one in use otherwise.
            if (several) g.renderOutline(mark, rowY + 6, 10, 10, current ? WHITE : DIM);
            if (current) g.drawString(font, "✔", mark + (10 - font.width("✔")) / 2 + 1, rowY + text, WHITE, false);
        }
        if (visible.size() > rows) {
            // A thin bar shows where the visible rows sit in the longer list.
            int track = rows * ROW, thumb = Math.max(8, track * rows / visible.size()), top = y + (track - thumb) * scroll / (visible.size() - rows);
            g.fill(x1 - 3, top, x1 - 1, top + thumb, 0xFFB0B0B0);
        }
        if (overDivider) g.renderTooltip(font, net.minecraft.network.chat.Component.literal("May be limited by size or where they can move"), mouseX, mouseY);
        g.pose().popPose();
    }

    /** A body's portrait, or a quiet mark for the blank fallback. */
    static void icon(GuiGraphics g, String body, int x, int y, int size) {
        if (!body.isBlank()) { Composer.PORTRAITS.render(g, body, x, y, size); return; }
        var font = Minecraft.getInstance().font;
        g.renderOutline(x, y, size, size, 0xFF777777);
        g.drawString(font, "?", x + (size - font.width("?") + 1) / 2, y + (size - 8) / 2, MUTED, false);
    }

    /** False when the click lands outside, which closes the list. */
    boolean mouseClicked(double x, double y) {
        if (x < x0 - 1 || x > x0 + width || y < y0 - 1 || y > y0 + height()) return false;
        if (several && y >= y0 + 2 + ROW && y < listTop()) {
            boolean add = x < x0 + width / 2;
            var ids = visible.stream().map(Body::id).filter(id -> !add || !StarterAgents.quirky(id)).toList();
            if (add) chosen.addAll(ids); else ids.forEach(chosen::remove);
            report();
            return true;
        }
        int index = scroll + (int) Math.floor((y - listTop()) / ROW);
        if (y >= listTop() && index < visible.size()) choose(index);
        return true;
    }

    void scrolled(double amount) { scroll = Math.clamp(scroll - (int) Math.signum(amount), 0, Math.max(0, visible.size() - rows)); }

    /** False when Escape closes the list; the first Escape only clears a filter. */
    boolean keyPressed(int key) {
        switch (key) {
            case GLFW.GLFW_KEY_ESCAPE -> { if (filter.isEmpty()) return false; refilter(""); }
            case GLFW.GLFW_KEY_BACKSPACE -> { if (!filter.isEmpty()) refilter(filter.substring(0, filter.length() - 1)); }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> choose(highlight);
            case GLFW.GLFW_KEY_UP, GLFW.GLFW_KEY_DOWN -> {
                if (visible.isEmpty()) break;
                int step = key == GLFW.GLFW_KEY_DOWN ? 1 : -1;
                highlight = Math.floorMod(highlight + step, visible.size());
                if (visible.get(highlight) == QUIRKY) highlight = Math.floorMod(highlight + step, visible.size());
                scroll = Math.clamp(scroll, Math.max(0, highlight - rows + 1), highlight);
            }
            default -> {}
        }
        return true;
    }

    void charTyped(char character) {
        if (Character.isLetterOrDigit(character) || character == ' ' || character == '-') refilter(filter + character);
    }

    private void refilter(String text) {
        filter = text;
        String needle = text.toLowerCase(Locale.ROOT);
        visible = new java.util.ArrayList<>(bodies.stream().filter(body -> body.label().toLowerCase(Locale.ROOT).contains(needle)).toList());
        for (int i = 0; i < visible.size(); i++)
            if (!visible.get(i).id().isBlank() && StarterAgents.quirky(visible.get(i).id())) { visible.add(i, QUIRKY); break; }
        // The body in use stays highlighted while it matches.
        highlight = several ? 0 : Math.max(0, visible.stream().map(Body::id).toList().indexOf(chosen.iterator().next()));
        if (!visible.isEmpty() && visible.get(highlight) == QUIRKY) highlight++;
        scroll = Math.clamp(highlight - rows / 2, 0, Math.max(0, visible.size() - rows));
    }

    private void choose(int index) {
        if (index < 0 || index >= visible.size()) return;
        if (visible.get(index) == QUIRKY) return;
        String id = visible.get(index).id();
        if (!several) { pick.accept(id); return; }
        if (!chosen.remove(id)) chosen.add(id);
        report();
    }

    private void report() { change.accept(bodies.stream().map(Body::id).filter(chosen::contains).toList()); }
}
