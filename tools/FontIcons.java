import java.awt.image.BufferedImage;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Draws the symbols the Minecraft font only has as thin unifont fallbacks, like the Enter key's arrow, as pixel glyphs
 * on its own grid. assets/minecraft/font/default.json puts them ahead of vanilla's; its chars list follows this order.
 * Usage: java tools/FontIcons.java
 */
public class FontIcons {
    // Rows 0-6 are a capital letter's height; row 7 is for descenders.
    static final Map<String, String[]> GLYPHS = new LinkedHashMap<>();
    static {
        GLYPHS.put("↵", new String[] {"......#", "......#", "..#...#", ".#....#", "#######", ".#.....", "..#...."}); // ↵
        GLYPHS.put("←", new String[] {"", "..#....", ".#.....", "#######", ".#.....", "..#...."}); // ←
        GLYPHS.put("→", new String[] {"", "....#..", ".....#.", "#######", ".....#.", "....#.."}); // →
        GLYPHS.put("↑", new String[] {"..#..", ".###.", "#.#.#", "..#..", "..#..", "..#..", "..#.."}); // ↑
        GLYPHS.put("↓", new String[] {"..#..", "..#..", "..#..", "..#..", "#.#.#", ".###.", "..#.."}); // ↓
        GLYPHS.put("↗", new String[] {"", ".####", "...##", "..#.#", ".#..#", "#...."}); // ↗
        GLYPHS.put("↳", new String[] {"#.....", "#.....", "#...#.", "######", "....#.", "......"}); // ↳
        GLYPHS.put("⌫", new String[] {"...######", "..#.....#", ".#..#.#.#", "#....#..#", ".#..#.#.#", "..#.....#", "...######"}); // ⌫
        GLYPHS.put("✔", new String[] {"", "......##", ".....##.", "##..##..", ".####...", "..##...."}); // ✔
        GLYPHS.put("✓", new String[] {"", "......#", ".....#.", "#...#..", ".#.#...", "..#...."}); // ✓
        GLYPHS.put("×", new String[] {"", "#...#", ".#.#.", "..#..", ".#.#.", "#...#"}); // ×
        GLYPHS.put("▸", new String[] {"", "#..", "##.", "###", "##.", "#.."}); // ▸
        GLYPHS.put("▾", new String[] {"", "", "#####", ".###.", "..#.."}); // ▾
        GLYPHS.put("☐", new String[] {"#######", "#.....#", "#.....#", "#.....#", "#.....#", "#.....#", "#######"}); // ☐
        GLYPHS.put("☑", new String[] {"#######", "#.....#", "#.###.#", "#.###.#", "#.###.#", "#.....#", "#######"}); // ☑
        GLYPHS.put("◇", new String[] {"...#...", "..#.#..", ".#...#.", "#.....#", ".#...#.", "..#.#..", "...#..."}); // ◇
    }
    static final int CELL = 16, HEIGHT = 8;
    static final File OUT = new File("src/main/resources/assets/too_many_agents/textures/font/icons.png");

    public static void main(String[] args) throws Exception {
        var image = new BufferedImage(CELL * GLYPHS.size(), HEIGHT, BufferedImage.TYPE_INT_ARGB);
        int cell = 0;
        for (var rows : GLYPHS.values()) {
            for (int y = 0; y < rows.length; y++)
                for (int x = 0; x < rows[y].length(); x++)
                    if (rows[y].charAt(x) == '#') image.setRGB(cell * CELL + x, y, 0xFFFFFFFF);
            cell++;
        }
        OUT.getParentFile().mkdirs();
        ImageIO.write(image, "png", OUT);
        System.out.println(String.join("", GLYPHS.keySet()));
    }
}
