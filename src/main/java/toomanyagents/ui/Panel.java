package toomanyagents.ui;

import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
//? if >=26.1
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;

/** Vanilla container drawing shared by settings panels and the station item tab, which is a real container. */
final class Panel {
    /** A creative-inventory tab, along a panel's left edge: hovering shows its title, which also heads the panel. */
    record Tab(String title, ItemLike icon, String texture) {}
    static final int INK = 0xFF404040;
    /** How far tabs reach left of their panel, and the room each takes down it: seven fit the smallest screen. */
    static final int TAB_REACH = 28, TAB_STEP = 25;
    private static final int TAB_WIDTH = 32, TAB_HEIGHT = 24, TAB_TOP = 4;
    private static final int BLACK = 0xFF000000, WHITE = 0xFFFFFFFF, SHADOW = 0xFF555555, STONE = 0xFFC6C6C6, DARK = 0xFF8B8B8B, DEEP = 0xFF373737;
    /** The creative scroller's size, its least length here. */
    static final int SCROLLER_WIDTH = 12, SCROLLER_HEIGHT = 15;
    private Panel() {}

    static int tabAt(List<Tab> tabs, int panelX, int panelY, double x, double y) {
        if (tabs.size() < 2 || x < panelX - TAB_REACH || x >= panelX) return -1;
        for (int i = 0; i < tabs.size(); i++) { int ty = panelY + TAB_TOP + i * TAB_STEP; if (y >= ty && y < ty + TAB_HEIGHT) return i; }
        return -1;
    }

    /** Unselected tabs sit behind the frame; the selected one joins it, as in the creative inventory. */
    static void frame(GuiGraphicsExtractor g, List<Tab> tabs, int selected, int x, int y, int w, int h) {
        if (tabs.size() > 1) for (int i = 0; i < tabs.size(); i++) if (i != selected) tab(g, tabs.get(i), false, x - TAB_REACH, y + TAB_TOP + i * TAB_STEP);
        frame(g, x, y, w, h);
        if (tabs.size() > 1) tab(g, tabs.get(selected), true, x - TAB_REACH, y + TAB_TOP + selected * TAB_STEP);
    }

    /**
     * The creative inventory's top tab turned to face left, 2 pixels narrower: drawn in the top tab's own coordinates, along and across, then
     * swapped. An unselected tab sits 2 pixels further in and is darker.
     */
    private static void tab(GuiGraphicsExtractor g, Tab tab, boolean selected, int x, int y) {
        int s = selected ? 0 : 2, fill = selected ? STONE : DARK, end = selected ? 29 : TAB_WIDTH;
        // across, from, across, to (exclusive), along: the top tab's x and y.
        var rect = new Object() {
            void fill(int a0, int b0, int a1, int b1, int color) { g.fill(x + b0, y + a0, x + b1, y + a1, color); }
        };
        rect.fill(2, s, 21, s + 1, BLACK);
        rect.fill(1, s + 1, 2, s + 2, BLACK); rect.fill(2, s + 1, 21, s + 2, WHITE); rect.fill(21, s + 1, 22, s + 2, BLACK);
        rect.fill(0, s + 2, 1, s + 3, BLACK); rect.fill(1, s + 2, 21, s + 3, WHITE); rect.fill(21, s + 2, 22, s + 3, fill); rect.fill(22, s + 2, 23, s + 3, BLACK);
        rect.fill(0, s + 3, 1, end, BLACK); rect.fill(1, s + 3, 3, end, WHITE); rect.fill(3, s + 3, 4, s + 4, WHITE);
        rect.fill(3, s + 4, 21, end, fill); rect.fill(4, s + 3, 21, s + 4, fill);
        rect.fill(21, s + 3, 23, end, SHADOW); rect.fill(23, s + 3, 24, end, BLACK);
        if (selected) {
            // Where it meets the panel, its edges turn into the panel's own highlight.
            rect.fill(0, 29, 3, 30, WHITE); rect.fill(3, 29, 21, 30, fill); rect.fill(21, 29, 23, 30, SHADOW); rect.fill(23, 29, 24, 30, WHITE);
            rect.fill(0, 30, 3, 31, WHITE); rect.fill(3, 30, 21, 31, fill); rect.fill(21, 30, 22, 31, SHADOW); rect.fill(22, 30, 24, 31, WHITE);
            rect.fill(0, 31, 24, 32, fill);
        }
        //? if >=26.1 {
        // Minecraft gives items their data as a world loads, and none can be drawn before.
        if (!tab.icon().asItem().builtInRegistryHolder().areComponentsBound()) {
            Draw.blit(g, Identifier.parse(tab.texture()).withPath(path -> "textures/" + path + ".png"), x + 9 + s / 2, y + 4, 16, 16, 0, 0, 16, 16, 16, 16, -1);
            return;
        }
        //?}
        g.item(new ItemStack(tab.icon()), x + 9 + s / 2, y + 4);
    }

    /** Rounded black outline, white highlight, dark shadow. */
    static void frame(GuiGraphicsExtractor g, int x0, int y0, int w, int h) {
        int x1 = x0 + w, y1 = y0 + h, black = BLACK, white = WHITE, shadow = SHADOW, stone = STONE;
        g.fill(x0+1,y0+2,x1-1,y1-2,stone);
        g.fill(x0+2,y0,x1-3,y0+1,black);g.fill(x0,y0+2,x0+1,y1-3,black);g.fill(x0+3,y1-1,x1-2,y1,black);g.fill(x1-1,y0+3,x1,y1-2,black);
        g.fill(x0+1,y0+1,x0+2,y0+2,black);g.fill(x1-3,y0+1,x1-2,y0+2,black);g.fill(x1-2,y0+2,x1-1,y0+3,black);
        g.fill(x0+1,y1-3,x0+2,y1-2,black);g.fill(x0+2,y1-2,x0+3,y1-1,black);g.fill(x1-2,y1-2,x1-1,y1-1,black);
        g.fill(x0+2,y0+1,x1-3,y0+3,white);g.fill(x0+1,y0+2,x0+3,y1-3,white);g.fill(x0+3,y0+3,x0+4,y0+4,white);
        g.fill(x1-3,y0+3,x1-1,y1-2,shadow);g.fill(x0+3,y1-3,x1-2,y1-1,shadow);g.fill(x1-4,y1-4,x1-3,y1-3,shadow);
        g.fill(x1-3,y0+2,x1-2,y0+3,stone);g.fill(x0+2,y1-3,x0+3,y1-2,stone);
    }

    /** A recessed 18×18 slot around an item at x, y. */
    static void slot(GuiGraphicsExtractor g, int x, int y) { recess(g, x - 1, y - 1, x + 17, y + 17, DEEP, DARK); }

    /** A sunken area, like the creative inventory's item grid: a dark edge above and left, a white one below and right. */
    static void recess(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1) { recess(g, x0, y0, x1, y1, DEEP, DARK); }

    /** The creative search field's shallower recess. */
    static void field(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1) { recess(g, x0, y0, x1, y1, SHADOW, DARK); }

    private static void recess(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int edge, int fill) {
        g.fill(x0, y0, x1, y1, fill);
        g.fill(x0, y0, x1 - 1, y0 + 1, edge); g.fill(x0, y0, x0 + 1, y1 - 1, edge);
        g.fill(x0 + 1, y1 - 1, x1, y1, WHITE); g.fill(x1 - 1, y0 + 1, x1, y1, WHITE);
    }

    /**
     * The creative inventory's scrollbar: a track from y0 to y1 and a scroller from top, length long. The scroller is the
     * creative one stretched, its grip kept centred; it is greyed out when nothing scrolls.
     */
    static void scrollbar(GuiGraphicsExtractor g, int x, int y0, int y1, int top, int length, boolean scrolls) {
        recess(g, x, y0, x + 14, y1);
        int x0 = x + 1, x1 = x0 + SCROLLER_WIDTH, bottom = top + length, fill = scrolls ? STONE : DARK, groove = scrolls ? DARK : SHADOW;
        g.fill(x0, top, x1 - 1, top + 1, WHITE); g.fill(x1 - 1, top, x1, top + 1, DARK);
        g.fill(x0, top + 1, x0 + 1, bottom - 1, WHITE); g.fill(x0 + 1, top + 1, x1 - 1, bottom - 1, fill); g.fill(x1 - 1, top + 1, x1, bottom - 1, SHADOW);
        g.fill(x0, bottom - 1, x0 + 1, bottom, DARK); g.fill(x0 + 1, bottom - 1, x1, bottom, SHADOW);
        int grip = top + 1 + (length - 2 - 11) / 2;
        for (int i = 0; i < 6; i++) g.fill(x0 + 2, grip + i * 2, x1 - 2, grip + i * 2 + 1, groove);
    }
}
