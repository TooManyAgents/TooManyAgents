package toomanyagents.screens;

import java.awt.Cursor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import toomanyagents.ui.Draw;

/** The page's cursor, drawn in place of the crosshair: '#' outline, '.' fill, 'o' the pen's color. */
final class CursorArt {
    /** Drawing on the page: a pen tip's dot in the world, a pen in the screen's GUI. Not one of AWT's cursors. */
    static final int PEN = -1;

    private record Art(String[] rows, int hotX, int hotY) {}

    private static final Art ARROW = new Art(new String[] {
        "#",
        "##",
        "#.#",
        "#..#",
        "#...#",
        "#....#",
        "#.....#",
        "#......#",
        "#.......#",
        "#........#",
        "#.....#####",
        "#..#..#",
        "#.# #..#",
        "##  #..#",
        "#    #..#",
        "     #..#",
        "      ##",
    }, 0, 0);

    private static final Art HAND = new Art(new String[] {
        "     ##",
        "    #..#",
        "    #..#",
        "    #..#",
        "    #..###",
        "    #..#..##",
        "    #..#..#.##",
        " ## #..#..#..#",
        "#..##........#",
        "#...#........#",
        " #...........#",
        "  #..........#",
        "  #.........#",
        "   #........#",
        "    #......#",
        "    ########",
    }, 5, 0);

    private static final Art TEXT = new Art(new String[] {
        "### ###",
        "#..#..#",
        " ##.## ",
        "  #.#  ",
        "  #.#  ",
        "  #.#  ",
        "  #.#  ",
        "  #.#  ",
        "  #.#  ",
        "  #.#  ",
        "  #.#  ",
        "  #.#  ",
        " ##.## ",
        "#..#..#",
        "### ###",
    }, 3, 7);

    private static final Art CROSS = new Art(new String[] {
        "   ###   ",
        "   #.#   ",
        "   #.#   ",
        "####.####",
        "#.......#",
        "####.####",
        "   #.#   ",
        "   #.#   ",
        "   ###   ",
    }, 4, 4);

    private static final Art DOT = new Art(new String[] {
        " ### ",
        "#ooo#",
        "#ooo#",
        "#ooo#",
        " ### ",
    }, 2, 2);

    private static final Art PEN_ART = new Art(new String[] {
        "         ##",
        "        #..#",
        "       #..#",
        "      #..#",
        "     #..#",
        "    #..#",
        "   #..#",
        "  #oo#",
        " #oo#",
        "#o##",
        "##",
    }, 0, 10);

    private CursorArt() {}

    private static Art art(int shape) {
        return switch (shape) {
            case PEN -> DOT;
            case Cursor.HAND_CURSOR -> HAND;
            case Cursor.TEXT_CURSOR -> TEXT;
            case Cursor.DEFAULT_CURSOR -> ARROW;
            default -> CROSS;
        };
    }

    static void draw(GuiGraphicsExtractor graphics, int shape, int x, int y) { draw(graphics, art(shape), x, y); }

    /** The pen the screen's GUI shows over its page while it's drawn on. */
    static void pen(GuiGraphicsExtractor graphics, int x, int y) { draw(graphics, PEN_ART, x, y); }

    private static void draw(GuiGraphicsExtractor graphics, Art art, int x, int y) {
        // About two screen pixels per art pixel at common GUI scales.
        float pixel = Minecraft.getInstance().getWindow().getGuiScale() >= 3 ? 0.5f : 1f;
        int pen = 0xFF000000 | ScreenDrawing.pen();
        graphics.pose().pushMatrix();
        Draw.translate(graphics, x, y);
        Draw.scale(graphics, pixel);
        for (int row = 0; row < art.rows.length; row++) {
            String line = art.rows[row];
            for (int column = 0; column < line.length(); column++) {
                char c = line.charAt(column);
                int px = column - art.hotX, py = row - art.hotY;
                if (c != ' ') graphics.fill(px, py, px + 1, py + 1, c == '#' ? 0xFF101114 : c == 'o' ? pen : 0xFFFFFFFF);
            }
        }
        graphics.pose().popMatrix();
    }
}
