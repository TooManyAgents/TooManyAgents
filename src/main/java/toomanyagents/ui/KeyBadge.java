package toomanyagents.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/**
 * A small key cap: white text on grey. It draws one step below the GUI scale, like the inventory panels, but not below
 * 2 screen pixels, so it reads as a hint beside full-size text.
 */
final class KeyBadge {
    /** The row a badge sits centred in. */
    static final int ROW = 10;

    private KeyBadge() {}

    static float scale() { return scale((int) Minecraft.getInstance().getWindow().getGuiScale()); }

    private static float scale(int gui) { return Math.max(Math.min(gui, 2), gui - 1) / (float) gui; }

    /** Width in GUI units, rounded up. */
    static int width(String label) { return (int) Math.ceil((Minecraft.getInstance().font.width(label) + 4) * scale()); }

    /** Draws a badge centred in the 10-unit row starting at y. Returns its width. */
    static int draw(GuiGraphics graphics, String label, int x, int y) {
        paint(graphics, label, x, y + ROW * (1 - scale()) / 2, scale());
        return width(label);
    }

    /** Draws a badge in a face's corner, one step below the faces' scale, its bottom-right corner exactly at right, bottom. */
    static void drawCorner(GuiGraphics graphics, String label, int right, int bottom) {
        float scale = scale(Math.round((float) Minecraft.getInstance().getWindow().getGuiScale() * InventoryAgents.faceScale()));
        paint(graphics, label, right - (Minecraft.getInstance().font.width(label) + 4) * scale, bottom - ROW * scale, scale);
    }

    private static void paint(GuiGraphics graphics, String label, float x, float y, float scale) {
        var font = Minecraft.getInstance().font;
        int width = font.width(label) + 4;
        graphics.pose().pushPose();
        graphics.pose().translate(x, y, 0);
        graphics.pose().scale(scale, scale, 1);
        graphics.fill(0, 0, width, ROW, 0xFF3A3A3A);
        graphics.fill(0, ROW - 1, width, ROW, 0xFF1A1A1A);
        graphics.drawString(font, label, 2, 1, 0xFFFFFFFF, false);
        graphics.pose().popPose();
    }
}
