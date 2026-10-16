package toomanyagents.ui;

import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Vanilla container drawing shared by tabbed forms and the station item tab, which is a real container. */
final class Panel {
    /** A creative-inventory tab: hovering shows its title, which also heads the panel. */
    record Tab(String title, ItemStack icon) {}
    static final int WIDTH = 304, HEIGHT = 204, TAB_HEIGHT = 28, INK = 0x404040, FAINT = 0x707070;
    private static final int TAB_WIDTH = 26, TAB_STEP = 27;
    private Panel() {}

    /** Vanilla's automatic GUI scale guarantees 320×240, which fits this panel and its tabs. */
    static int top(int screenHeight, int panelHeight, boolean tabbed) {
        return (screenHeight - panelHeight) / 2 + (tabbed ? TAB_HEIGHT / 2 : 0);
    }
    static int tabAt(List<Tab> tabs, int panelX, int panelY, double x, double y) {
        if (tabs.size() < 2 || y < panelY - TAB_HEIGHT || y >= panelY) return -1;
        for (int i = 0; i < tabs.size(); i++) { int tx = panelX + i * TAB_STEP; if (x >= tx && x < tx + TAB_WIDTH) return i; }
        return -1;
    }
    /** Unselected tabs sit behind the frame; the selected one joins it, as in the creative inventory. */
    static void frame(GuiGraphics g, List<Tab> tabs, int selected, int x, int y, int w, int h) {
        if (tabs.size() > 1) for (int i = 0; i < tabs.size(); i++) if (i != selected) tab(g, tabs, i, false, x, y);
        frame(g, x, y, w, h);
        if (tabs.size() > 1) tab(g, tabs, selected, true, x, y);
    }
    private static void tab(GuiGraphics g, List<Tab> tabs, int i, boolean selected, int panelX, int panelY) {
        int x = panelX + i * TAB_STEP, y = panelY - TAB_HEIGHT;
        g.blitSprite(ResourceLocation.withDefaultNamespace("container/creative_inventory/tab_top_" + (selected ? "selected_" : "unselected_") + (Math.min(i, 6) + 1)), x, y, TAB_WIDTH, 32);
        g.renderItem(tabs.get(i).icon(), x + 5, y + 9);
    }
    /** Rounded black outline, white highlight, dark shadow. */
    static void frame(GuiGraphics g, int x0, int y0, int w, int h) {
        int x1 = x0 + w, y1 = y0 + h, black = 0xFF000000, white = 0xFFFFFFFF, shadow = 0xFF555555, stone = 0xFFC6C6C6;
        g.fill(x0+1,y0+2,x1-1,y1-2,stone);
        g.fill(x0+2,y0,x1-3,y0+1,black);g.fill(x0,y0+2,x0+1,y1-3,black);g.fill(x0+3,y1-1,x1-2,y1,black);g.fill(x1-1,y0+3,x1,y1-2,black);
        g.fill(x0+1,y0+1,x0+2,y0+2,black);g.fill(x1-3,y0+1,x1-2,y0+2,black);g.fill(x1-2,y0+2,x1-1,y0+3,black);
        g.fill(x0+1,y1-3,x0+2,y1-2,black);g.fill(x0+2,y1-2,x0+3,y1-1,black);g.fill(x1-2,y1-2,x1-1,y1-1,black);
        g.fill(x0+2,y0+1,x1-3,y0+3,white);g.fill(x0+1,y0+2,x0+3,y1-3,white);g.fill(x0+3,y0+3,x0+4,y0+4,white);
        g.fill(x1-3,y0+3,x1-1,y1-2,shadow);g.fill(x0+3,y1-3,x1-2,y1-1,shadow);g.fill(x1-4,y1-4,x1-3,y1-3,shadow);
        g.fill(x1-3,y0+2,x1-2,y0+3,stone);g.fill(x0+2,y1-3,x0+3,y1-2,stone);
    }
    /** A recessed 18×18 slot around an item at x, y. */
    static void slot(GuiGraphics g, int x, int y) {
        g.fill(x-1,y-1,x+17,y+17,0xFF8B8B8B);
        g.fill(x-1,y-1,x+16,y,0xFF373737);g.fill(x-1,y-1,x,y+16,0xFF373737);
        g.fill(x,y+16,x+17,y+17,0xFFFFFFFF);g.fill(x+16,y,x+17,y+17,0xFFFFFFFF);
    }
}
