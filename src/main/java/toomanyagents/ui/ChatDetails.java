package toomanyagents.ui;

import static toomanyagents.ui.AgentModels.number;
import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.joml.Vector2i;
import toomanyagents.ProjectColor;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * The column on the chat's right: who the agent is, where it works, and how its work stands, read from what BB's
 * details panel and prompt cards show. Sections with nothing to show stay hidden. It collapses to just its toggle,
 * keeping that corner clear; a chat too narrow to share its width gets the column over the transcript instead.
 */
final class ChatDetails {
    static final int RAIL = 26, MIN = 168;
    // The narrowest the chat gets beside the column before the column moves over it instead.
    private static final int CHAT_MIN = 300;
    private static final long TOGGLE_MS = 220;
    private static final int WHITE = 0xFFFFFFFF, SOFT = 0xFFD0D0D0, TEXT = 0xFF9A9A9A, PAST = 0xFF6C6C6C, BRIGHT = 0xFFD2D2D2;
    private static final int RULE = 0x14FFFFFF, ADDED = 0xFF000000 | ChatTimeline.ADDED, REMOVED = 0xFF000000 | ChatTimeline.REMOVED;
    // A row of the location list is spaced like the identity rows above it.
    private static final int TOP = 24, LINE = 12, ROW = 16;

    private static final String[] MACHINE = {"#######", "#.....#", "#.....#", "#.....#", "#######", "...#...", ".#####."};
    private static final String[] FOLDER = {".......", "###....", "#######", "#.....#", "#.....#", "#.....#", "#######"};
    private static final String[] STATION = {"..###..", ".#####.", ".##.##.", ".#####.", "..###..", "...#...", "...#..."};
    private static final String[] BRANCH = {".#...#.", ".#...#.", ".#..#..", ".#.#...", ".##....", ".#.....", ".#....."};
    private static final String[] CHANGES = {"...#...", "...#...", ".#####.", "...#...", "...#...", ".......", ".#####."};
    private static final String[] TARGET = {".....##", ".....##", ".####..", "#..##..", "#.#.#..", "#...#..", ".###..."};
    private static final String[] TASKS = {".......", "#.#####", ".......", "#.#####", ".......", "#.#####", "......."};
    private static final String[] CHEST = {"#######", "#.....#", "#.....#", "###.###", "#.....#", "#.....#", "#######"};
    private static final String[] PLAY = {"#......", "##.....", "###....", "####...", "###....", "##.....", "#......"};
    private static final String[] KEPT_GOING = {"##.#.#.", "#.#.#.#", "##.#.#.", "#.#.#.#", "#......", "#......", "#......"};
    private static final String[] CLOSED = {"#..", "##.", "###", "##.", "#.."}, OPEN = {"#####", ".###.", "..#.."};
    private static final Map<String, Integer> TODO_ORDER = Map.of("in_progress", 0, "pending", 1, "completed", 2);

    private record Hit(int x0, int y0, int x1, int y1, Runnable action) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }

    private final Font font = Minecraft.getInstance().font;
    private final Supplier<Composer> composer;
    private final Supplier<JsonObject> state, transcript;
    private final Supplier<String> projectName, projectColor;
    private final BooleanSupplier draft, fullHeight;
    private final Runnable relayout;
    private final Supplier<Carried> carried;
    private final Supplier<String> tradeBlocked;
    private final Runnable openInventory, toggleKeepGoing;
    // A row's tooltip under the pointer, drawn once the column's clipping ends, and the row's top and bottom.
    private String tip = "";
    private int tipTop, tipBottom;
    // The item under the pointer, whose tooltip draws once the column's clipping ends.
    private ItemStack hovered = ItemStack.EMPTY;
    private int hoverX, hoverY;
    private final List<Hit> hits = new ArrayList<>();
    // How open the column is, 0 to 1, easing toward the saved setting.
    private float open = collapsed() ? 0 : 1;
    private long frameMs;
    private int scroll, maxScroll, x0 = Integer.MAX_VALUE, screenWidth;
    // The scrolled rows' visible span: a row scrolled out of it can't be clicked.
    private int viewTop, viewBottom;
    // Dragging the edge sets the width live and saves it on release.
    private int preferred = TooManyAgentsClientSettings.get().detailsWidth();
    private boolean resizing;
    private boolean changesOpen, goalOpen = true, tasksOpen = true, backgroundOpen = true, inventoryOpen = true;
    // A chat too narrow to share opens the column over itself only for a moment, leaving the saved setting alone.
    private boolean peek, narrow;
    // Docked away from the chat, between dockX0 and dockX1 in its coordinates: always open, fixed in place.
    private boolean docked;
    private int dockX0, dockX1;
    // What shows in the column instead of its sections, such as a side chat.
    private Cover cover;

    /** Draws between x0 and x1, its first row where the details' first row would be, at top. */
    interface Cover { void render(GuiGraphicsExtractor g, int x0, int x1, int top, int bottom, int mouseX, int mouseY); }

    /** A world agent's inventory as last read: its 36 slots and selected hotbar slot, or why it couldn't be read. */
    record Carried(List<ItemStack> slots, int selected, String unread) {
        static Carried of(JsonObject inventory) {
            var level = Minecraft.getInstance().level;
            var ops = level == null ? null : level.registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
            var slots = new ArrayList<ItemStack>();
            for (var item : AgentModels.array(inventory, "slots")) {
                var stack = ops == null ? ItemStack.EMPTY : ItemStack.OPTIONAL_CODEC.parse(ops, item.getAsJsonObject().get("nativeItemStack")).result().orElse(ItemStack.EMPTY);
                slots.add(stack);
            }
            return new Carried(slots, (int) number(inventory, "selected"), "");
        }
        static Carried unread(String why) { return new Carried(List.of(), 0, why); }
    }

    /**
     * relayout re-fits the chat to the width the column leaves it; fullHeight runs its edge the screen's height. carried is
     * null for an agent without an inventory; tradeBlocked says why openInventory can't open it, or is blank. toggleKeepGoing
     * turns this agent's Keep going mode on or off.
     */
    ChatDetails(Supplier<Composer> composer, Supplier<JsonObject> state, Supplier<JsonObject> transcript,
                Supplier<String> projectName, Supplier<String> projectColor, BooleanSupplier draft, BooleanSupplier fullHeight, Runnable relayout,
                Supplier<Carried> carried, Supplier<String> tradeBlocked, Runnable openInventory, Runnable toggleKeepGoing) {
        this.composer = composer;
        this.state = state;
        this.transcript = transcript;
        this.projectName = projectName;
        this.projectColor = projectColor;
        this.draft = draft;
        this.fullHeight = fullHeight;
        this.relayout = relayout;
        this.carried = carried;
        this.tradeBlocked = tradeBlocked;
        this.openInventory = openInventory;
        this.toggleKeepGoing = toggleKeepGoing;
    }

    /** Places the column at x0..x1, outside the chat; returns whether that changed the chat's room. */
    boolean dock(int x0, int x1) {
        boolean changed = !docked;
        docked = true;
        dockX0 = x0;
        dockX1 = x1;
        return changed;
    }

    boolean undock() {
        boolean changed = docked;
        docked = false;
        return changed;
    }

    private static boolean collapsed() { return TooManyAgentsClientSettings.get().detailsCollapsed(); }
    /** The dragged width, leaving the chat its minimum; over a narrow chat, the column's own minimum. */
    private int fullWidth(int screenWidth) {
        return overlays(screenWidth) ? Math.min(MIN, screenWidth - 60) : Math.clamp(preferred, MIN, Math.max(MIN, screenWidth - CHAT_MIN));
    }
    private static boolean overlays(int screenWidth) { return screenWidth - MIN < CHAT_MIN; }

    /** The width the chat leaves on its right: the whole column while it shows beside the chat, else the rail. */
    int reserved(int screenWidth) { return docked || draft.getAsBoolean() ? 0 : overlays(screenWidth) || collapsed() && open <= 0 ? RAIL : fullWidth(screenWidth); }

    void toggle() {
        if (docked) return;
        if (narrow) { peek = !peek; return; }
        TooManyAgentsClientSettings.get().setDetailsCollapsed(!collapsed());
        // Opening makes room first; closing gives the room back once the column is gone.
        if (!collapsed()) relayout.run();
    }

    /** A details key opens the column, so what it edits shows. */
    void reveal() { if (narrow ? !peek : collapsed()) toggle(); }

    private boolean opening() { return narrow ? peek : !collapsed(); }

    boolean contains(double x, double y) { return x >= x0 && (!docked || x < dockX1); }

    /** Shows cover in the column instead of its sections, or the sections again for null. */
    void cover(Cover cover) { this.cover = cover; }

    boolean showsCover() { return cover != null && open > 0; }

    /** Whether a point is on the cover rather than the column's edge or toggle. */
    boolean covering(double x, double y) {
        return showsCover() && contains(x, y) && !onEdge(x) && hits.stream().noneMatch(hit -> hit.contains(x, y));
    }

    /** Where the column's edge is drawn, for the transcript's scroll thumb to rest against. */
    int edge(int screenWidth) { return docked ? screenWidth : x0 == Integer.MAX_VALUE ? screenWidth - reserved(screenWidth) : x0; }

    private boolean onEdge(double x) { return !docked && !narrow && open >= 1 && x >= x0 - 2 && x < x0 + 3; }

    /** A bar a whole number of GUI pixels wide, to the right of x or, for negative pixels, its left, matching the sidebar's lines. */
    static void guiBar(GuiGraphicsExtractor g, int x, int y0, int y1, int pixels, int color) {
        g.pose().pushMatrix();
        Draw.translate(g, x, 0);
        g.pose().scale(1 / Draw.poseScale(g), 1/*? if <1.21.6 {*//*, 1*//*?}*/);
        g.fill(Math.min(0, pixels), y0, Math.max(0, pixels), y1, color);
        g.pose().popMatrix();
    }

    // --- drawing

    void render(GuiGraphicsExtractor g, int screenWidth, int bottom, int mouseX, int mouseY) {
        // Over the chat, the column sits above the chat's own text.
        g.pose().pushMatrix();
        Draw.lift(g, 150);
        try { draw(g, screenWidth, bottom, mouseX, mouseY); } finally { g.pose().popMatrix(); }
    }

    private void draw(GuiGraphicsExtractor g, int screenWidth, int bottom, int mouseX, int mouseY) {
        long now = System.currentTimeMillis();
        float dt = frameMs == 0 ? 0 : Math.min(100, now - frameMs);
        frameMs = now;
        this.screenWidth = screenWidth;
        // A draft's identity sits above its message, so the column waits for the agent, then slides in.
        if (draft.getAsBoolean()) { hits.clear(); x0 = Integer.MAX_VALUE; open = 0; return; }
        if (docked) { drawDocked(g, bottom, mouseX, mouseY, now); return; }
        if (narrow != overlays(screenWidth)) { narrow = overlays(screenWidth); peek = false; open = opening() ? 1 : 0; }
        float before = open;
        open = Math.clamp(open + (opening() ? 1 : -1) * dt / TOGGLE_MS, 0, 1);
        if (before > 0 && open <= 0 && !narrow) relayout.run();
        float e = ease(open);
        int full = fullWidth(screenWidth);
        x0 = screenWidth - Math.round(RAIL + (full - RAIL) * e);
        int x1 = screenWidth;
        hits.clear();
        // A full-height column's edge runs from the screen's top to its bottom, past the chat's margins.
        int top = 0, base = bottom;
        if (fullHeight.getAsBoolean()) {
            float y = Draw.poseY(g), scale = Draw.poseScale(g);
            top = (int) Math.floor(-y / scale);
            base = (int) Math.ceil((Minecraft.getInstance().getWindow().getGuiScaledHeight() - y) / scale);
        }
        boolean edge = resizing || onEdge(mouseX);
        if (edge) InventoryAgents.wantResize();
        if (narrow && e > 0) g.fill(x0, top, x1, base, 0xF0101010);
        if (open > 0) guiBar(g, x0, top, base, 1, edge ? 0x40FFFFFF : RULE);

        if (open > 0 && cover != null) covered(g, screenWidth - full, x1, bottom, mouseX, mouseY);
        toggleButton(g, x1, e, mouseX, mouseY);

        // Collapsed, only the toggle shows.
        if (open <= 0 || cover != null) return;
        // While moving, the open column slides in and out from under the edge at its full width.
        content(g, screenWidth - full + 8, screenWidth - 8, x1, bottom, mouseX, mouseY, now);
    }

    /** Docked, the column is simply open where it was put, its own height. */
    private void drawDocked(GuiGraphicsExtractor g, int bottom, int mouseX, int mouseY, long now) {
        open = 1;
        hits.clear();
        x0 = dockX0;
        if (cover != null) covered(g, dockX0, dockX1, bottom, mouseX, mouseY);
        else content(g, dockX0 + 8, dockX1 - 8, dockX1, bottom, mouseX, mouseY, now);
    }

    /** The cover at its full width, sliding in and out from under the edge with the column. */
    private void covered(GuiGraphicsExtractor g, int left, int x1, int bottom, int mouseX, int mouseY) {
        g.enableScissor(x0 + 1, 0, x1, bottom);
        try { cover.render(g, left, x1, TOP, bottom, mouseX, mouseY); } finally { g.disableScissor(); }
    }

    /** The column's rows between left and right, scrolled, with rules across to x1. */
    private void content(GuiGraphicsExtractor g, int left, int right, int x1, int bottom, int mouseX, int mouseY, long now) {
        g.enableScissor(x0 + 1, TOP - 4, x1, bottom);
        viewTop = TOP - 4;
        viewBottom = bottom;
        int y = TOP - scroll;
        // Each section ends a line below its last text; the identity rows end a little further, below their hover boxes.
        y = composer.get().details(g, left, y, right, TOP - 4, bottom, mouseX, mouseY) - 3;
        int at = left + KeyBadge.width("W") + 5;
        hovered = ItemStack.EMPTY;
        tip = "";
        var sections = new ArrayList<Section>();
        sections.add(this::environment);
        sections.add(this::inventory);
        sections.add(this::changes);
        sections.add(this::goal);
        sections.add(this::tasks);
        sections.add(this::background);
        for (var section : sections) {
            // A rule with as much space above as below, spanning the column, edge to screen edge.
            int start = y + 17;
            int end = section.draw(g, left, start, right, at, bottom, mouseX, mouseY, now);
            if (end == start) continue;
            g.fill(x0 + 1, y + 6, x1, y + 7, RULE);
            y = end;
        }
        g.disableScissor();
        if (!hovered.isEmpty()) g.setTooltipForNextFrame(font, hovered, hoverX, hoverY);
        if (!tip.isEmpty()) g.setTooltipForNextFrame(font, font.split(Component.literal(tip), 170), beside(tipTop, tipBottom), mouseX, mouseY/*? if >=1.21.6 {*/, false/*?}*/);
        int height = y + scroll - TOP;
        maxScroll = Math.max(0, height + 8 - (bottom - TOP));
        scroll = Math.clamp(scroll, 0, maxScroll);
        if (height + 8 > bottom - TOP) {
            int viewport = bottom - TOP, thumb = Math.max(12, viewport * viewport / (height + 8));
            int thumbY = TOP + scroll * (viewport - thumb) / Math.max(1, height + 8 - viewport);
            g.fill(x1 - 3, thumbY, x1 - 2, thumbY + thumb, 0x60FFFFFF);
        }
    }

    /**
     * The corner toggle mirrors the agents sidebar's at the faces' scale, whatever the chat's scale: the same size, as
     * far from the pane's top right corner as the sidebar's is from the screen's top left.
     */
    private void toggleButton(GuiGraphicsExtractor g, int x1, float e, int mouseX, int mouseY) {
        float s = Draw.poseScale(g), tx = Draw.poseX(g), ty = Draw.poseY(g), f = InventoryAgents.faceScale();
        int right = Math.round(tx + x1 * s), top = Math.round(ty);
        float fx = (tx + mouseX * s - right) / f, fy = (ty + mouseY * s - top) / f;
        boolean over = fx >= -18 && fx < -2 && fy >= 2 && fy < 17;
        int ink = over ? WHITE : TEXT;
        g.pose().pushMatrix();
        Draw.translate(g, -tx / s, -ty / s);
        Draw.scale(g, 1 / s);
        Draw.translate(g, right, top);
        Draw.scale(g, f);
        g.outline(-16, 6, 12, 9, ink);
        int bar = Math.round(3 + 2 * e);
        g.fill(-4 - bar, 6, -4, 15, ink);
        g.pose().popMatrix();
        hits.add(new Hit((int) ((right - 18 * f - tx) / s), (int) ((top + 2 * f - ty) / s), x1, (int) Math.ceil((top + 17 * f - ty) / s), this::toggle));
    }

    private interface Section { int draw(GuiGraphicsExtractor g, int x, int y, int x1, int at, int bottom, int mouseX, int mouseY, long now); }

    /** Project, station, machine, folder and branch, each an icon and its value. */
    private int environment(GuiGraphicsExtractor g, int x, int y, int x1, int at, int bottom, int mouseX, int mouseY, long now) {
        String station = composer.get().stationName();
        // A draft picks its project with the composer's own P.
        if (draft.getAsBoolean()) return station.isBlank() ? y : row(g, STATION, station, x, y, x1, at) - ROW + LINE;
        Draw.project(g, 0xFF000000 | ProjectColor.rgb(projectColor.get()), x + 1, y + 1);
        String project = projectName.get();
        text(g, Draw.ellipsis(project.isBlank() ? "No project" : project, x1 - at), at, y, SOFT);
        y += ROW;
        y = keptGoing(g, x, y, x1, at, mouseX, mouseY);
        y = row(g, STATION, station, x, y, x1, at);
        var environment = AgentModels.object(state.get(), "environment");
        y = row(g, MACHINE, AgentModels.text(environment, "machine"), x, y, x1, at);
        // A world agent's folder is its own scratch space, so its folder, branch and changes stay hidden.
        if (worldAgent()) return y - ROW + LINE;
        String path = AgentModels.text(environment, "path"), home = System.getProperty("user.home", "");
        if (!home.isBlank() && (path.equals(home) || path.startsWith(home + "/"))) path = "~" + path.substring(home.length());
        if (!path.isBlank()) {
            Draw.pattern(g, FOLDER, x, y, 1, PAST);
            // Long folders keep their end, where the project's own name is.
            String shown = font.width(path) <= x1 - at ? path : "…" + font.plainSubstrByWidth(path, x1 - at - font.width("…"), true);
            text(g, shown, at, y, SOFT);
            y += ROW;
        }
        String branch = AgentModels.text(environment, "branchName");
        if (AgentModels.flag(environment, "isGitRepo") && !branch.isBlank()) {
            if (AgentModels.flag(environment, "isWorktree")) Draw.worktree(g, x - 1, y - 1, 1, PAST);
            else Draw.pattern(g, BRANCH, x, y, 1, PAST);
            text(g, Draw.ellipsis(branch, x1 - at), at, y, SOFT);
            y += ROW;
        }
        return y - ROW + LINE;
    }

    /**
     * Whether Keep going mode wakes this world agent when it stops. One with an idle script runs that instead, so the
     * row stays hidden, as it does for an archived agent or one whose body was removed. Clicking turns it on or off for
     * this agent.
     */
    private int keptGoing(GuiGraphicsExtractor g, int x, int y, int x1, int at, int mouseX, int mouseY) {
        if (!worldAgent() || AgentModels.text(state.get(), "conversation").equals("archived")
            || AgentModels.text(state.get(), "bodyState").equals("removed")) return y;
        var settings = AgentModels.object(state.get(), "settings");
        if (!AgentModels.text(settings, "idleScript").isBlank()) return y;
        boolean kept = AgentModels.flag(settings, "keepGoing");
        String label = kept ? "Kept going" : "Not kept going";
        boolean over = Composer.within(mouseX, mouseY, x - 3, y - 2, x1 + 3, y + 10) && mouseY >= viewTop && mouseY < viewBottom;
        if (over) {
            g.fill(x - 3, y - 2, x1 + 3, y + 10, 0x0CFFFFFF);
            tip = "Gives automatic nudges to finish what they are doing. Click to turn " + (kept ? "off." : "on.");
            tipTop = y - 2;
            tipBottom = y + 10;
        }
        rowHit(x - 3, y - 2, x1 + 3, y + 10, toggleKeepGoing);
        int ink = over ? WHITE : kept ? SOFT : PAST;
        Draw.pattern(g, KEPT_GOING, x, y, 1, ink);
        text(g, label, at, y, ink);
        return y + ROW;
    }

    /**
     * Left of the column, level with the row it explains, so the row stays readable; below or above it when there is no
     * room on the left. Docked, the chat's panel starts at the column, so the tip can't go left of it.
     */
    private ClientTooltipPositioner beside(int top, int bottom) {
        int edge = x0, start = docked ? dockX0 : 0;
        return (screenWidth, screenHeight, x, y, w, h) -> edge - 8 - w >= start + 4
            ? new Vector2i(edge - 8 - w, Math.max(4, Math.min(top + 2, screenHeight - h - 4)))
            : new Vector2i(Math.max(start + 4, Math.min(x - w / 2, screenWidth - w - 4)), bottom + 4 + h + 4 <= screenHeight ? bottom + 4 : Math.max(4, top - h - 4));
    }

    private int row(GuiGraphicsExtractor g, String[] icon, String value, int x, int y, int x1, int at) {
        if (value.isBlank()) return y;
        Draw.pattern(g, icon, x, y, 1, PAST);
        text(g, Draw.ellipsis(value, x1 - at), at, y, SOFT);
        return y + ROW;
    }

    /**
     * A world agent's inventory, laid out as the player's own: three rows of storage, then the hotbar with its selected
     * slot lit. Clicking it opens the inventory to trade items, when the agent is near enough.
     */
    private int inventory(GuiGraphicsExtractor g, int x, int y, int x1, int at, int bottom, int mouseX, int mouseY, long now) {
        var carried = this.carried.get();
        if (carried == null) return y;
        y = header(g, CHEST, "Inventory", List.of(), inventoryOpen, () -> inventoryOpen = !inventoryOpen, x, y, x1, at, mouseX, mouseY);
        if (!inventoryOpen) return y;
        y += 4;
        if (!carried.unread().isBlank()) {
            for (var line : font.split(Component.literal(carried.unread()), x1 - x)) { g.text(font, line, x, y, PAST, false); y += LINE; }
            return y;
        }
        String blocked = tradeBlocked.get();
        int cell = Math.min(18, (x1 - x) / 9), gridHeight = cell * 4 + 3;
        boolean over = blocked.isBlank() && Composer.within(mouseX, mouseY, x, y, x + cell * 9, y + gridHeight);
        if (blocked.isBlank()) rowHit(x, y, x + cell * 9, y + gridHeight, openInventory);
        for (int i = 0; i < Math.min(36, carried.slots().size()); i++) {
            // Storage first, then the hotbar a little below it.
            int row = i < 9 ? 3 : i / 9 - 1, column = i % 9;
            int cx = x + column * cell, cy = y + row * cell + (i < 9 ? 3 : 0);
            boolean selected = i == carried.selected();
            g.fill(cx, cy, cx + cell - 1, cy + cell - 1, selected ? 0x30FFFFFF : over ? 0x1CFFFFFF : 0x12FFFFFF);
            if (selected) g.outline(cx - 1, cy - 1, cell + 1, cell + 1, 0x80FFFFFF);
            var stack = carried.slots().get(i);
            if (stack.isEmpty()) continue;
            float scale = (cell - 1) / 17F;
            g.pose().pushMatrix();
            Draw.translate(g, cx, cy);
            Draw.scale(g, scale);
            g.item(stack, 0, 0);
            g.itemDecorations(font, stack, 0, 0);
            g.pose().popMatrix();
            if (Composer.within(mouseX, mouseY, cx, cy, cx + cell - 1, cy + cell - 1) && mouseY >= viewTop && mouseY < viewBottom) { hovered = stack; hoverX = mouseX; hoverY = mouseY; }
        }
        y += gridHeight + 5;
        if (blocked.isBlank()) {
            boolean link = Composer.within(mouseX, mouseY, x, y - 2, x + font.width("Open inventory"), y + 10);
            rowHit(x, y - 2, x + font.width("Open inventory"), y + 10, openInventory);
            text(g, "Open inventory", x, y, link || over ? WHITE : SOFT);
            return y + LINE;
        }
        var lines = font.split(Component.literal(blocked), x1 - x);
        for (var line : lines) { g.text(font, line, x, y, PAST, false); y += LINE; }
        return y;
    }

    /** Uncommitted changes, closed until asked: the totals, then each file. */
    private int changes(GuiGraphicsExtractor g, int x, int y, int x1, int at, int bottom, int mouseX, int mouseY, long now) {
        var changes = changes();
        if (changes.isEmpty()) return y;
        var stats = new ArrayList<Stat>();
        stats.add(new Stat("+" + String.format(Locale.ROOT, "%,d", number(changes, "insertions")), ADDED));
        stats.add(new Stat("-" + String.format(Locale.ROOT, "%,d", number(changes, "deletions")), REMOVED));
        y = header(g, CHANGES, "Changes", stats, changesOpen, () -> changesOpen = !changesOpen, x, y, x1, at, mouseX, mouseY);
        if (!changesOpen) return y;
        y += 3;
        var files = AgentModels.array(changes, "files");
        for (var item : files) {
            var file = item.getAsJsonObject();
            String path = AgentModels.text(file, "path");
            int slash = path.lastIndexOf('/');
            String name = path.substring(slash + 1), folder = slash < 0 ? "" : path.substring(0, slash + 1);
            var counts = new ArrayList<Stat>();
            if (number(file, "insertions") > 0) counts.add(new Stat("+" + number(file, "insertions"), ADDED));
            if (number(file, "deletions") > 0) counts.add(new Stat("-" + number(file, "deletions"), REMOVED));
            int end = stats(g, counts, x1, y);
            String shownName = Draw.ellipsis(name, end - 6 - at);
            text(g, shownName, at, y, SOFT);
            int folderX = at + font.width(shownName) + 4;
            // A folder too cut to place the file is left out.
            if (!folder.isBlank() && end - 6 - folderX >= Math.min(font.width(folder), 36))
                text(g, font.width(folder) <= end - 6 - folderX ? folder : "…" + font.plainSubstrByWidth(folder, end - 6 - folderX - font.width("…"), true), folderX, y, PAST);
            y += LINE;
        }
        long more = number(changes, "total") - files.size();
        if (more > 0) { text(g, "and " + more + " more", at, y, PAST); y += LINE; }
        return y;
    }

    /** BB's goal card shows only while the goal is active: its objective, tokens and time so far. */
    private int goal(GuiGraphicsExtractor g, int x, int y, int x1, int at, int bottom, int mouseX, int mouseY, long now) {
        var goal = AgentModels.object(transcript.get(), "goal");
        if (!AgentModels.text(goal, "status").equals("active")) return y;
        // The provider reports time only now and then; while the agent works, count on from its last report.
        long seconds = number(goal, "timeUsedSeconds");
        long updated = number(goal, "updatedAt");
        if (updated > 0 && List.of("active", "starting").contains(AgentModels.text(state.get(), "status")))
            seconds += Math.max(0, (now - updated) / 1000);
        var time = seconds > 0 ? List.of(new Stat(ChatTimeline.compactDuration(seconds * 1000), TEXT)) : List.<Stat>of();
        y = header(g, TARGET, "Goal", time, goalOpen, () -> goalOpen = !goalOpen, x, y, x1, at, mouseX, mouseY);
        if (!goalOpen) return y;
        y += 3;
        String objective = AgentModels.text(goal, "objective").strip();
        var lines = font.split(Component.literal(objective.isEmpty() ? "No goal objective." : objective), x1 - at);
        for (int i = 0; i < Math.min(lines.size(), 8); i++) { g.text(font, lines.get(i), at, y, BRIGHT, false); y += LINE; }
        String tokens = String.format(Locale.ROOT, "%,d", number(goal, "tokensUsed"));
        if (goal.has("tokenBudget") && !goal.get("tokenBudget").isJsonNull()) tokens += String.format(Locale.ROOT, " / %,d", number(goal, "tokenBudget"));
        text(g, Draw.ellipsis(tokens + " tokens", x1 - at), at, y + 2, PAST);
        return y + 2 + LINE;
    }

    /** The agent's to-do list, in progress first as BB orders it: filled when done, lit while current, open when not. */
    private int tasks(GuiGraphicsExtractor g, int x, int y, int x1, int at, int bottom, int mouseX, int mouseY, long now) {
        var todos = todos();
        if (todos.isEmpty()) return y;
        y = header(g, TASKS, "Tasks", List.of(new Stat(done(todos) + "/" + todos.size(), SOFT)), tasksOpen, () -> tasksOpen = !tasksOpen, x, y, x1, at, mouseX, mouseY);
        if (!tasksOpen) return y;
        y += 3;
        for (var todo : todos) {
            String status = AgentModels.text(todo, "status");
            int box = switch (status) { case "completed" -> 0xFF4E4E4E; case "in_progress" -> BRIGHT; default -> 0xFF5A5A5A; };
            if (status.equals("pending")) g.outline(x + 1, y + 1, 5, 5, box);
            else g.fill(x + 1, y + 1, x + 6, y + 6, box);
            int color = switch (status) { case "completed" -> PAST; case "in_progress" -> WHITE; default -> TEXT; };
            text(g, Draw.ellipsis(AgentModels.text(todo, "text"), x1 - at), at, y, color);
            y += LINE;
        }
        return y;
    }

    /** Commands and agents still running in the background, each with how long it has run. */
    private int background(GuiGraphicsExtractor g, int x, int y, int x1, int at, int bottom, int mouseX, int mouseY, long now) {
        var background = AgentModels.array(transcript.get(), "activeBackgroundCommands");
        if (background.isEmpty()) return y;
        y = header(g, PLAY, "Background", List.of(new Stat(String.valueOf(background.size()), SOFT)), backgroundOpen,
            () -> backgroundOpen = !backgroundOpen, x, y, x1, at, mouseX, mouseY);
        if (!backgroundOpen) return y;
        y += 3;
        for (var item : background) {
            var task = item.getAsJsonObject();
            long elapsed = now - number(task, "startedAt");
            String time = number(task, "startedAt") > 0 && elapsed > 1000 ? ChatTimeline.compactDuration(elapsed) : "";
            int end = x1 - (time.isEmpty() ? 0 : font.width(time) + 6);
            if (!time.isEmpty()) text(g, time, x1 - font.width(time), y, PAST);
            text(g, Draw.ellipsis(AgentModels.text(task, "description").replaceAll("\\s+", " ").strip(), end - at), at, y, TEXT);
            y += LINE;
        }
        return y;
    }

    private record Stat(String text, int color) {}

    /** A section's icon and title, its figures on the right, and a disclosure; clicking anywhere on it toggles. */
    private int header(GuiGraphicsExtractor g, String[] icon, String title, List<Stat> stats, boolean open, Runnable toggle,
                       int x, int y, int x1, int at, int mouseX, int mouseY) {
        boolean over = Composer.within(mouseX, mouseY, x - 3, y - 2, x1 + 3, y + 10);
        if (over) g.fill(x - 3, y - 2, x1 + 3, y + 10, 0x0CFFFFFF);
        rowHit(x - 3, y - 2, x1 + 3, y + 10, toggle);
        int ink = over ? BRIGHT : TEXT;
        Draw.pattern(g, icon, x, y, 1, ink);
        if (open) Draw.pattern(g, OPEN, x1 - 5, y + 2, 1, ink);
        else Draw.pattern(g, CLOSED, x1 - 4, y + 1, 1, ink);
        int start = stats(g, stats, x1 - 10, y);
        text(g, Draw.ellipsis(title, start - 2 - at), at, y, ink);
        return y + LINE;
    }

    /** A click target on a scrolled row, cut to the part of it that shows. */
    private void rowHit(int x0, int y0, int x1, int y1, Runnable action) {
        y0 = Math.max(y0, viewTop);
        y1 = Math.min(y1, viewBottom);
        if (y0 < y1) hits.add(new Hit(x0, y0, x1, y1, action));
    }

    /** Whether the inventory section shows, so it's only read while it does. */
    boolean showsInventory() { return (docked || open > 0) && cover == null && inventoryOpen; }

    /** Draws figures right-aligned to right, returning where they start. */
    private int stats(GuiGraphicsExtractor g, List<Stat> stats, int right, int y) {
        for (int i = stats.size() - 1; i >= 0; i--) {
            var stat = stats.get(i);
            right -= font.width(stat.text());
            text(g, stat.text(), right, y, stat.color());
            right -= 4;
        }
        return right;
    }

    // --- data

    private JsonObject changes() {
        if (draft.getAsBoolean() || worldAgent()) return new JsonObject();
        return AgentModels.object(AgentModels.object(state.get(), "environment"), "changes");
    }

    private boolean worldAgent() { return AgentModels.flag(state.get(), "minecraftAccess"); }

    private List<JsonObject> todos() {
        var items = new ArrayList<JsonObject>();
        for (var item : AgentModels.array(AgentModels.object(transcript.get(), "pendingTodos"), "items")) items.add(item.getAsJsonObject());
        items.sort(Comparator.comparingInt(item -> TODO_ORDER.getOrDefault(AgentModels.text(item, "status"), 1)));
        return items;
    }

    private static long done(List<JsonObject> todos) { return todos.stream().filter(todo -> AgentModels.text(todo, "status").equals("completed")).count(); }

    // --- input

    boolean mouseClicked(double x, double y, int button) {
        if (button == InputConstants.MOUSE_BUTTON_LEFT && onEdge(x)) { resizing = true; return true; }
        if (!contains(x, y)) { peek = false; return false; }
        if (button == InputConstants.MOUSE_BUTTON_LEFT) for (int i = hits.size() - 1; i >= 0; i--) if (hits.get(i).contains(x, y)) { hits.get(i).action().run(); return true; }
        return true;
    }

    boolean mouseDragged(double x) {
        if (!resizing) return false;
        int next = Math.clamp(screenWidth - (int) Math.round(x), MIN, Math.max(MIN, screenWidth - CHAT_MIN));
        if (next != fullWidth(screenWidth)) { preferred = next; relayout.run(); }
        return true;
    }

    boolean mouseReleased() {
        if (!resizing) return false;
        resizing = false;
        TooManyAgentsClientSettings.get().setDetailsWidth(preferred);
        return true;
    }

    boolean mouseScrolled(double x, double y, double vertical) {
        if (!contains(x, y)) return false;
        // Clamped now, so a column with nothing to scroll never draws a frame out of place.
        if (open >= 1) scroll = Math.clamp(scroll - (int) Math.round(vertical * 12), 0, maxScroll);
        return true;
    }

    JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("open", open);
        result.addProperty("x", x0);
        result.addProperty("scroll", scroll);
        result.addProperty("changesOpen", changesOpen);
        var sections = new JsonArray();
        if (carried.get() != null) sections.add("inventory");
        if (!changes().isEmpty()) sections.add("changes");
        if (AgentModels.text(AgentModels.object(transcript.get(), "goal"), "status").equals("active")) sections.add("goal");
        if (!todos().isEmpty()) sections.add("tasks");
        if (!AgentModels.array(transcript.get(), "activeBackgroundCommands").isEmpty()) sections.add("background");
        result.add("sections", sections);
        return result;
    }

    // --- helpers

    private void text(GuiGraphicsExtractor g, String text, int x, int y, int color) { g.text(font, text, x, y, color, false); }


    private static float ease(float t) { return t < 0.5F ? 4 * t * t * t : 1 - (float) Math.pow(-2 * t + 2, 3) / 2; }
}
