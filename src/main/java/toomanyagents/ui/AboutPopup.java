package toomanyagents.ui;

import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import toomanyagents.BbSetup;
import toomanyagents.TooManyAgents;

/** The mod's name and version, its GitHub links to report a bug, request a feature or star it, and where to support it. */
final class AboutPopup {
    private static final int WHITE = Composer.WHITE, SOFT = Composer.SOFT, DIM = Composer.DIM, ROW = Composer.ROW;
    private static final String[] BUG = {".#...#.", "..#.#..", ".#####.", "#.###.#", ".#####.", "#.###.#", "..###.."};
    private static final String[] BULB = {"..###..", ".#...#.", ".#...#.", ".#...#.", "..#.#..", "..###..", "...#..."};
    static final String[] STAR = {"...#...", "...#...", "#######", ".#####.", "..###..", ".##.##.", ".#...#."};
    static final String[] HEART = {".##.##.", "#######", "#######", "#######", ".#####.", "..###..", "...#..."};
    // Starring and supporting stand out in the lightened project colors, yellow and red.
    static final int STAR_COLOR = 0xFF000000 | toomanyagents.ProjectColor.rgb("yellow"), HEART_COLOR = 0xFF000000 | toomanyagents.ProjectColor.rgb("red");
    // A color of 0 is the popup's own.
    private record Link(String[] icon, String label, Supplier<URI> uri, int color) {}
    private static final List<Link> LINKS = List.of(
        new Link(BUG, "Report a bug", () -> TooManyAgents.github("issues"), 0),
        new Link(BULB, "Request a feature", () -> TooManyAgents.github("issues"), 0),
        new Link(STAR, "Star on GitHub", () -> TooManyAgents.github(""), STAR_COLOR),
        new Link(HEART, "Support on Ko-fi", () -> TooManyAgents.SUPPORT, HEART_COLOR));
    // Asked of GitHub once per game, and blank until it answers.
    private static String stars = "";
    private static boolean starsAsked;

    private boolean open;
    private float scale = 1;
    private int x, y, width, height;

    void close() { open = false; }
    void toggle() { open = !open; if (open) askStars(); }
    boolean visible() { return open; }

    /** A click on the popup, which opens the link under it. */
    boolean click(double mx, double my) {
        if (!open) return false;
        double px = mx / scale, py = my / scale;
        if (px < x || px >= x + width || py < y || py >= y + height) return false;
        int row = (int) Math.floor((py - linksTop()) / ROW);
        if (py >= linksTop() && row < LINKS.size()) {
            com.mojang.blaze3d.Blaze3D.openUri(LINKS.get(row).uri().get());
            open = false;
        }
        return true;
    }

    /** Rises from just above the sidebar's footer, at the chat's text size, like the usage popup. */
    void render(GuiGraphicsExtractor g, Font font, float scale, int sidebarWidth, int sidebarHeight, int mouseX, int mouseY) {
        this.scale = scale;
        if (!open) return;
        int bottom = (int) ((sidebarHeight - 22) / scale);
        x = 4;
        width = Math.max(100, (int) (sidebarWidth / scale) - 8);
        height = 3 + ROW + 4 + LINKS.size() * ROW + 3;
        y = bottom - height;
        int x1 = x + width, left = x + 6, right = x1 - 6;
        double px = mouseX / scale, py = mouseY / scale;
        g.pose().pushMatrix();
        Draw.lift(g, 500);
        Draw.scale(g, scale);
        g.fill(x, y, x1, y + height, 0xFF101010);
        Composer.panel(g, x, y, x1, y + height, Composer.EDGE);
        g.text(font, "Too Many Agents", left, y + 5, WHITE, false);
        String version = BbSetup.version();
        g.text(font, version, right - font.width(version), y + 5, DIM, false);
        g.fill(x + 4, y + 3 + ROW + 1, x1 - 4, y + 3 + ROW + 2, 0x20FFFFFF);
        int rowY = linksTop();
        for (var link : LINKS) {
            boolean over = px >= x && px < x1 && py >= rowY && py < rowY + ROW;
            if (over) g.fill(x + 2, rowY, x1 - 2, rowY + ROW, Composer.HOVER);
            int color = link.color() != 0 ? link.color() : over ? WHITE : SOFT;
            Draw.pattern(g, link.icon(), left, rowY + 2, 1, color);
            g.text(font, link.label(), left + 13, rowY + 2, color, false);
            if (link.icon() == STAR && !stars.isEmpty()) g.text(font, stars, right - font.width(stars), rowY + 2, DIM, false);
            rowY += ROW;
        }
        g.pose().popMatrix();
    }

    private int linksTop() { return y + 3 + ROW + 4; }

    private static void askStars() {
        if (starsAsked) return;
        starsAsked = true;
        var request = HttpRequest.newBuilder(URI.create("https://api.github.com/repos/" + TooManyAgents.repository()))
            .timeout(Duration.ofSeconds(10)).header("Accept", "application/vnd.github+json").header("User-Agent", "too-many-agents").build();
        HttpClient.newHttpClient().sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenAccept(response -> {
            if (response.statusCode() != 200) return;
            int count = JsonParser.parseString(response.body()).getAsJsonObject().get("stargazers_count").getAsInt();
            if (count == 0) return;
            stars = count < 1000 ? String.valueOf(count) : String.format("%.1fk", count / 1000.0);
        });
    }
}
