package toomanyagents.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Small drawing pieces the agent views share: pixel icons, shortened text and the plate color. */
final class Draw {
    private static final String[] WORKTREE = {
        "......###", ".......##", "......#.#", ".....#...", "#####....",
        ".....#...", "......#.#", ".......##", "......###"
    };

    private Draw() {}

    /** The worktree mark: a branch splitting off, nine pixels square at scale 1. */
    static void worktree(GuiGraphics graphics, float x, float y, float scale, int color) { pattern(graphics, WORKTREE, x, y, scale, color); }

    /** A pixel icon from rows of '#', each pixel scale units square, drawn together rather than a draw each. */
    static void pattern(GuiGraphics graphics, String[] rows, float x, float y, float scale, int color) {
        var pose = graphics.pose();
        graphics.drawManaged(() -> {
            for (int row = 0; row < rows.length; row++) for (int col = 0; col < rows[row].length(); col++) {
                if (rows[row].charAt(col) != '#') continue;
                pose.pushPose();
                pose.translate(x + col * scale, y + row * scale, 0);
                pose.scale(scale, scale, 1);
                graphics.fill(0, 0, 1, 1, color);
                pose.popPose();
            }
        });
    }

    static int background() { return Minecraft.getInstance().options.getBackgroundColor(0.25F); }

    static String ellipsis(String value, int available) { return ellipsis(Minecraft.getInstance().font, value, available); }

    static String ellipsis(Font font, String value, int available) {
        value = value.replace('\n', ' ').replace('\r', ' ');
        if (font.width(value) <= available) return value;
        if (available < font.width("…")) return "";
        return font.plainSubstrByWidth(value, available - font.width("…")) + "…";
    }
}
