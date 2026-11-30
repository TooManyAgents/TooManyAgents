package toomanyagents.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.TooltipRenderUtil;

/**
 * A small key cap: white text on grey. It draws one step below the GUI scale, like the inventory panels, but not below
 * 2 screen pixels, so it reads as a hint beside full-size text.
 */
final class KeyBadge {
    /** The row a badge sits centred in. */
    static final int ROW = 10;
    /** Option's symbol, which the game's font draws too small to read; its cap draws it in pixels. */
    static final String OPTION = "\u2325";
    private static final String[] OPTION_ICON = {"###...###", "...#.....", "....#....", ".....#...", "......###"};

    private KeyBadge() {}

    static float scale() { return scale((int) Minecraft.getInstance().getWindow().getGuiScale()); }

    private static float scale(int gui) { return InventoryAgents.panelGuiScale(gui, 1) / (float) gui; }

    /** Width in GUI units, rounded up. */
    static int width(String label) { return (int) Math.ceil((labelWidth(label) + 4) * scale()); }

    private static int labelWidth(String label) { return label.equals(OPTION) ? OPTION_ICON[0].length() : Minecraft.getInstance().font.width(label); }

    /** Draws a badge centred in the 10-unit row starting at y. Returns its width. */
    static int draw(GuiGraphicsExtractor graphics, String label, int x, int y) {
        paint(graphics, label, x, y + ROW * (1 - scale()) / 2, scale());
        return width(label);
    }

    /**
     * A control's name and the keys that reach it, in the game's tooltip by the pointer: Inventory [⌥] [I]. A blank name
     * shows the keys alone. Nothing shows while the agent key is held, when the badges are already out, or while it is unbound.
     */
    static void tooltip(GuiGraphicsExtractor graphics, String name, String key, int mouseX, int mouseY, int right, int bottom) {
        String agent = AgentKey.keyName();
        if (agent.isEmpty() || AgentKey.down()) return;
        var font = Minecraft.getInstance().font;
        int nameWidth = name.isEmpty() ? 0 : font.width(name) + 5;
        int width = nameWidth + width(agent) + 2 + width(key);
        int x = mouseX + 12 + width + 4 <= right ? mouseX + 12 : Math.max(4, mouseX - 16 - width);
        int y = Math.clamp(mouseY - 12, 4, Math.max(4, bottom - ROW - 4));
        //? if >=26.1 {
        TooltipRenderUtil.extractTooltipBackground(graphics, x, y, width, ROW, null);
        //?} else
        /*TooltipRenderUtil.renderTooltipBackground(graphics, x, y, width, ROW, 400);*/
        graphics.pose().pushMatrix();
        Draw.lift(graphics, 400);
        if (!name.isEmpty()) graphics.text(font, name, x, y + 1, 0xFFFFFFFF, true);
        draw(graphics, key, x + nameWidth + draw(graphics, agent, x + nameWidth, y) + 2, y);
        graphics.pose().popMatrix();
    }

    /** Draws a badge in a face's corner, one step below the faces' scale, its bottom-right corner exactly at right, bottom. */
    static void drawCorner(GuiGraphicsExtractor graphics, String label, int right, int bottom) {
        float scale = scale(Math.round((float) Minecraft.getInstance().getWindow().getGuiScale() * InventoryAgents.faceScale()));
        paint(graphics, label, right - (labelWidth(label) + 4) * scale, bottom - ROW * scale, scale);
    }

    private static void paint(GuiGraphicsExtractor graphics, String label, float x, float y, float scale) {
        var font = Minecraft.getInstance().font;
        int width = labelWidth(label) + 4;
        graphics.pose().pushMatrix();
        Draw.translate(graphics, x, y);
        Draw.scale(graphics, scale);
        graphics.fill(0, 0, width, ROW, 0xFF3A3A3A);
        graphics.fill(0, ROW - 1, width, ROW, 0xFF1A1A1A);
        if (label.equals(OPTION)) Draw.pattern(graphics, OPTION_ICON, 2, 2.5F, 1, 0xFFFFFFFF);
        else graphics.text(font, label, 2, 1, 0xFFFFFFFF, false);
        graphics.pose().popMatrix();
    }
}
