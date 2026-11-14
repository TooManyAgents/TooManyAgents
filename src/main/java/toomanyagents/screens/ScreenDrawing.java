package toomanyagents.screens;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import org.cef.browser.ScreenBrowser;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * The player's drawing on their own screen's page. Draw turns drawing on for one screen at a time: the left button
 * draws a stroke, the right erases every stroke it touches, and the page gets neither. The Color key opens the pen's
 * colors over the glass, drawing or not. The strokes live in the page, on draw.js's layer, so its screenshots and live
 * shares show them; the page says how many there are and where. Client thread, except where noted.
 */
final class ScreenDrawing {
    /**
     * The pen's colors, nearest the Color key first, and the first the default: pink, red, orange, yellow, green, teal,
     * blue, purple, white and black.
     */
    static final List<Integer> COLORS = List.of(0xF5479B, 0xEB4D4D, 0xF5921B, 0xFDE12D, 0x6BD35F, 0x5CCFC0, 0x3D7BF2, 0x9B5CF6, 0xFFFFFF, 0x000000);
    static final String SCRIPT = Chromium.script("draw.js");
    /** Drawing, and the open colors, go away once their screen hasn't been pointed at for this long. */
    private static final long IDLE_NANOS = 5_000_000_000L;

    /** What a page last said of its drawing: how many strokes, when they last changed, where they are and whether all of it shows. */
    record Drawn(ScreenBrowser page, int strokes, long changedAt, int[] rect, boolean inView) {}

    /** The view drawn on, and the one showing the pen's colors, and when the player last pointed at each. */
    private static ScreenView drawing, choosing;
    private static long drawingSeen, choosingSeen;
    /** Where the held press last went, in page pixels. */
    private static double lastX, lastY;

    private ScreenDrawing() {}

    /** Only a screen's owner draws on it, while its page runs. */
    static boolean available(ScreenView view) { return view.owned && view.browser != null && !view.crashed; }

    static boolean on(ScreenView view) { return drawing == view && available(view); }

    static void toggle(ScreenView view) {
        if (!available(view)) return;
        drawing = drawing == view ? null : view;
        drawingSeen = System.nanoTime();
    }

    /** The pen's colors show over this view's glass. */
    static boolean choosing(ScreenView view) { return choosing == view && view.owned; }

    static void toggleColors(ScreenView view) {
        if (!view.owned) return;
        choosing = choosing == view ? null : view;
        choosingSeen = System.nanoTime();
    }

    /** Stops drawing and closes the colors, as the screen's GUI closes. */
    static void off(ScreenView view) {
        if (drawing == view) drawing = null;
        if (choosing == view) choosing = null;
    }

    /** Each frame, with the screen the player points at, holds a press on or has open, if any. */
    static void frame(ScreenView pointed) {
        long now = System.nanoTime();
        if (pointed != null && pointed == drawing) drawingSeen = now;
        else if (drawing != null && now - drawingSeen > IDLE_NANOS) drawing = null;
        if (pointed != null && pointed == choosing) choosingSeen = now;
        else if (choosing != null && now - choosingSeen > IDLE_NANOS) choosing = null;
    }

    /** The pen's color as the player last picked it, or the first when that is no longer one of them. */
    static int pen() {
        String picked = TooManyAgentsClientSettings.get().penColor();
        for (int color : COLORS) if (hex(color).equals(picked)) return color;
        return COLORS.getFirst();
    }

    /** Picks a color, which closes the colors. */
    static void pick(ScreenView view, int index) {
        TooManyAgentsClientSettings.get().setPenColor(hex(COLORS.get(index)));
        if (choosing == view) choosing = null;
    }

    private static String hex(int color) { return String.format(Locale.ROOT, "#%06x", color); }

    /** The swatch under a point on the page while the colors show, or -1. */
    static int swatch(ScreenView view, double x, double y) {
        if (!choosing(view)) return -1;
        for (int i = 0; i < COLORS.size(); i++) if (view.swatch(i).contains(x, y)) return i;
        return -1;
    }

    /** A press on the page at x and y, in blocks from its top-left: a stroke in the pen's color, or erasing. */
    static void press(ScreenView view, boolean erase, double x, double y) {
        lastX = x / view.pageWidth * view.pixelWidth;
        lastY = y / view.pageHeight * view.pixelHeight;
        run(view, String.format(Locale.ROOT, "press(%.1f,%.1f,'%s')", lastX, lastY, erase ? "" : hex(pen())));
    }

    static void drag(ScreenView view, double x, double y) {
        double px = x / view.pageWidth * view.pixelWidth, py = y / view.pageHeight * view.pixelHeight;
        if (Math.abs(px - lastX) < 0.5 && Math.abs(py - lastY) < 0.5) return;
        lastX = px;
        lastY = py;
        run(view, String.format(Locale.ROOT, "move(%.1f,%.1f)", px, py));
    }

    static void release(ScreenView view) { run(view, "release()"); }

    private static void run(ScreenView view, String call) {
        var frame = view.browser == null ? null : view.browser.getMainFrame();
        if (frame != null) frame.executeJavaScript("window.__screenDraw?." + call, "", 0);
    }

    /** The main frame reports its drawing as {strokes, changed, rect, inView}, with rect while it has strokes. Any thread. */
    static void report(ScreenView view, ScreenBrowser page, String json) {
        int strokes;
        boolean changed, inView;
        int[] rect = new int[4];
        try {
            var report = JsonParser.parseString(json).getAsJsonObject();
            strokes = report.get("strokes").getAsInt();
            changed = report.get("changed").getAsBoolean();
            inView = report.get("inView").getAsBoolean();
            if (strokes > 0) {
                var box = report.getAsJsonArray("rect");
                for (int i = 0; i < 4; i++) rect[i] = box.get(i).getAsInt();
            }
        } catch (RuntimeException invalid) {
            return;
        }
        Minecraft.getInstance().execute(() -> {
            if (view.browser != page) return;
            var before = view.drawn;
            long changedAt = changed || before == null ? System.nanoTime() : before.changedAt();
            view.drawn = strokes > 0 ? new Drawn(page, strokes, changedAt, rect, inView) : null;
        });
    }

    private static Drawn current(ScreenView view) {
        var drawn = view.drawn;
        return drawn != null && drawn.page() == view.browser && !view.crashed ? drawn : null;
    }

    static int strokes(ScreenView view) {
        var drawn = current(view);
        return drawn == null ? 0 : drawn.strokes();
    }

    /**
     * What agents are told of the page's drawing, or null when it has none: {secondsAgo, rect: [x, y, width, height],
     * inView}. rect is where the drawing is in the viewport now, in page pixels; inView says whether all of it shows.
     */
    static JsonObject json(ScreenView view) {
        var drawn = current(view);
        if (drawn == null) return null;
        var json = new JsonObject();
        json.addProperty("secondsAgo", (int) ((System.nanoTime() - drawn.changedAt()) / 1_000_000_000L));
        var rect = new JsonArray();
        for (int value : drawn.rect()) rect.add(value);
        json.add("rect", rect);
        json.addProperty("inView", drawn.inView());
        return json;
    }

    /** Clears the page's drawing, and says how many strokes it had. The Clear key does this too. */
    static int erase(ScreenView view) {
        int strokes = strokes(view);
        if (strokes == 0) return 0;
        run(view, "clear()");
        view.drawn = null;
        return strokes;
    }
}
