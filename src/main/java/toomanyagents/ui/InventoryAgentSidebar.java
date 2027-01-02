package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import toomanyagents.ProjectColor;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * This world's agents beside the chat. Faces keep their places whether open or collapsed, but for child threads, which
 * step in from their parent when open. The HUD's face strip uses the same places; opening fills the headers' empty room
 * and slides each face's name and task out beside it.
 * Drawn at the faces' scale from the screen's corner so the faces sit exactly where the strip draws them;
 * its text, task titles included, matches the chat's size. Collapsed, the face under the pointer slides its own row
 * out over whatever is beside it; as the inventory's icons it stays collapsed. The host owns input routing.
 */
public final class InventoryAgentSidebar extends PlainInputScreen {
    static final int RAIL = 26;
    private static final int CELL = AgentAvatars.CELL, EDGE = AgentAvatars.EDGE, TOP = AgentAvatars.TOP;
    // Where the list is cut off as it scrolls, just below the header row.
    private static final int CLIP = 22;
    private static final int WHITE = 0xFFFFFFFF, MUTED = 0xFF9A9A9A, DIM = 0xFF6E6E6E, HEADING = 0xFFB8B8B8;
    private static final long TOGGLE_MS = 220, SORT_MS = 320;
    private static final String[] INFO = {"..#####..", ".#.....#.", "#...#...#", "#.......#", "#...#...#", "#...#...#", "#...#...#", ".#.....#.", "..#####.."};
    private static final String[] SORT = {"..#...#..", ".###..#..", "#.#.#.#..", "..#...#..", "..#...#..", "..#...#..", "..#.#.#.#", "..#..###.", "..#...#.."};
    static final String[] ARCHIVE = {"#########", "#########", ".#.....#.", ".#.###.#.", ".#.....#.", ".#.....#.", ".#######.", ".........", "........."};
    private static final String[] CONFIRM = {".........", ".......#.", "......##.", ".#...##..", ".##.##...", "..###....", "...#.....", ".........", "........."};
    private static final String[] GEAR = {"...#.#...", ".#######.", ".##...##.", "##.....##", ".#.....#.", "##.....##", ".##...##.", ".#######.", "...#.#..."};
    private static final String[] USAGE = {"#........", "#.....#..", "#.....#..", "#.#...#..", "#.#.#.#..", "#.#.#.#.#", "#.#.#.#.#", "#........", ".########"};
    private static final String[] UPDATE = {"....#....", "....#....", "....#....", "..#.#.#..", "...###...", "....#....", ".........", "#.......#", "#########"};
    private static final String[] FOLDED = {".........", "..##.....", "...##....", "....##...", ".....##..", "....##...", "...##....", "..##.....", "........."};
    private static final String[] UNFOLDED = {".........", ".........", ".#.....#.", ".##...##.", "..##.##..", "...###...", "....#....", ".........", "........."};
    private static final String[] UNREAD = {".........", "...###...", "..#####..", ".#######.", ".#######.", ".#######.", "..#####..", "...###...", "........."};
    private static final String[] READ = {".........", "...###...", "..#...#..", ".#.....#.", ".#.....#.", ".#.....#.", "..#...#..", "...###...", "........."};
    private static final String[] LOCATE = {"..#####..", ".##...##.", ".#.....#.", ".#..#..#.", ".#.....#.", ".##...##.", "..##.##..", "...###...", "....#...."};
    private static final String SEARCH = "Search", NEW = "+ New Agent";
    // Where the header's words can start, past the toggle, and the room between them.
    private static final int HEADER = 22, GAP = 8;
    // How wide each of a row's buttons is. They are as tall as the row.
    private static final int BUTTON = 13;

    private record Row(JsonObject agent, String id, int depth, boolean parent, int folded, int y, int number) {}
    private record Header(AgentOrder.Group group, int y) {}
    private record Layout(List<Row> rows, List<Header> headers, int bottom) {}
    private record Hit(int x0, int y0, int x1, int y1, Runnable action) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }

    private final AgentUiAccess access;
    private final Screen parent;
    private final Consumer<String> select, newAgent, editProject;
    private final Runnable search, openSettings, resolveWorld;
    private final BooleanSupplier keysShown, numbersShown;
    private final boolean icons;
    private final Map<String, JsonObject> projects = new LinkedHashMap<>();
    private ProviderUsagePopup usagePopup;
    private final AboutPopup aboutPopup = new AboutPopup();
    private List<AgentOrder.Group> groups = List.of();
    private String selected = "", order = "", archivePending = "";
    private long projectsReadMs, updatesReadMs, frameMs;
    // The header's world location link, blank when none is needed: read once a tick rather than every frame, as reading it copies the world's projects.
    private String worldLabel;
    // Provider CLIs with an update, and BB's page for installing them.
    private List<String> updates = List.of();
    private String updatesUrl = "";
    private boolean previewUpdates;
    // How open the sidebar is, 0 to 1, easing toward the saved setting.
    private float open;
    // The row slid out of a collapsed sidebar, where it ends and where it is, as last drawn.
    private String popped;
    private int poppedRight, poppedY;
    // A change of order slides each face from where it was drawn to its new place.
    private final Map<String, Integer> drawnY = new HashMap<>(), fromY = new HashMap<>();
    private float sorting = 1;
    private int scroll;
    // Dragging the edge sets the width live and saves it on release.
    private int preferred = TooManyAgentsClientSettings.get().sidebarWidth();
    private boolean resizing;
    private final List<Hit> hits = new ArrayList<>();
    private String actionTooltip = "";

    /**
     * keysShown says when the number keys work, and
     * numbersShown whether the numbers are the strip's rather than an open request's. icons keeps it collapsed, with
     * nothing to open it.
     */
    public InventoryAgentSidebar(AgentUiAccess access, Screen parent, Consumer<String> select, Consumer<String> newAgent, Consumer<String> editProject,
                                 Runnable search, Runnable openSettings, Runnable resolveWorld, BooleanSupplier keysShown, BooleanSupplier numbersShown, boolean icons) {
        super(Component.literal("Agents"));
        this.access = access;
        this.parent = parent;
        this.select = select;
        this.newAgent = newAgent;
        this.editProject = editProject;
        this.search = search;
        this.openSettings = openSettings;
        this.resolveWorld = resolveWorld;
        this.keysShown = keysShown;
        this.numbersShown = numbersShown;
        this.icons = icons;
        open = opening() ? 1 : 0;
    }

    public void selected(String id) {
        String next = id == null ? "" : id;
        if (!selected.equals(next)) archivePending = "";
        selected = next;
    }

    @Override protected void init() {
        projectsReadMs = 0;
        worldLabel = null;
        if (usagePopup == null) usagePopup = new ProviderUsagePopup(access);
        if (System.currentTimeMillis() - updatesReadMs >= 60_000) updatesReadMs = 0;
        refresh();
    }

    /** How much of the pane shows: the rail when collapsed, the whole width when open. */
    int visibleWidth() { return Math.round(lerp(RAIL, width, ease(open))); }
    /** Whether this is the inventory's faces alone, which never open into the full sidebar. */
    boolean icons() { return icons; }
    /** Whether the sidebar is opening or open, as opposed to closing or closed. */
    boolean opening() { return !icons && !TooManyAgentsClientSettings.get().sidebarCollapsed(); }
    float openness() { return ease(open); }
    /** Whether the pointer still belongs to the sidebar: open, its edge's grip reaches just past it; collapsed, so does a face's slid-out row. */
    boolean reaches(double x, double y) {
        return x < visibleWidth() + (open >= 1 ? 2 : 0) || popped != null && x < poppedRight && y >= poppedY - 2 && y < poppedY + CELL + 2;
    }

    /** The width the edge was dragged to, never narrower than the details column's minimum or what the header and footer need. */
    int preferredWidth() { return Math.max(preferred, minimumWidth()); }

    private int minimumWidth() {
        int header = HEADER + searchWidth() + GAP + width(NEW) + 6;
        // Keep two updates and the overflow indicator visible at the minimum width.
        int footer = 6 + 4 * 7 + 13 + 2 * MARK + width("+") + 3 + 4 * 6 + 6;
        return Math.max(Math.round(ChatDetails.MIN * type()), Math.max(header, footer));
    }

    private void readUpdates(JsonObject value) {
        var available = new ArrayList<String>();
        for (var id : AgentModels.array(value, "providers")) available.add(id.getAsString());
        updates = List.copyOf(available);
        updatesUrl = text(value, "url");
    }

    void previewUpdates(JsonObject value) {
        previewUpdates = value != null;
        if (value != null) readUpdates(value);
        else updatesReadMs = 0;
    }

    private int usageX0, usageX1;

    private boolean onEdge(int x, int y) { return open >= 1 && !pickerOpen() && x >= width - 3 && x < width + 2 && y >= 0 && y < height; }

    /** Closes the usage or about popup, saying whether one was open. */
    public boolean closeUsage() {
        boolean was = aboutPopup.visible() || usagePopup != null && usagePopup.visible();
        aboutPopup.close();
        if (usagePopup != null) usagePopup.close();
        return was;
    }
    public boolean pickerOpen() { return !archivePending.isBlank() || aboutPopup.visible() || usagePopup != null && usagePopup.visible(); }

    @Override public void tick() { worldLabel = null; refresh(); }

    private void refresh() {
        long now = System.currentTimeMillis();
        if (now - projectsReadMs >= 1_000) {
            projectsReadMs = now;
            projects.clear();
            for (var value : AgentModels.array(access.projects(), "projects")) projects.put(text(value.getAsJsonObject(), "id"), value.getAsJsonObject());
        }
        if (!previewUpdates && now - updatesReadMs >= 300_000) {
            updatesReadMs = now;
            // The host can tick this before laying it out, while its minecraft is unset.
            access.updates().whenComplete((value, failure) -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
                if (failure != null || previewUpdates) return;
                readUpdates(value);
            }));
        }
        var visible = new ArrayList<JsonObject>();
        for (var value : access.list()) {
            var agent = value.getAsJsonObject();
            // Only this world's active agents; archived ones are restored from the settings' Agents tab.
            if (text(agent, "conversation").equals("archived") || !AgentModels.flag(agent, "currentWorld") || text(agent, "bodyState").equals("removed")) continue;
            visible.add(agent);
        }
        groups = AgentOrder.groups(visible, projects, TooManyAgentsClientSettings.get().sortByStatus());
        var signature = new StringBuilder();
        for (var group : groups) {
            signature.append(group.key()).append(':');
            for (var member : group.members()) signature.append(text(member.agent(), "id")).append(',');
        }
        if (!signature.toString().equals(order)) {
            if (!order.isEmpty()) { fromY.clear(); fromY.putAll(drawnY); sorting = 0; }
            order = signature.toString();
        }
    }

    private void toggle() { archivePending = ""; TooManyAgentsClientSettings.get().setSidebarCollapsed(opening()); }

    private void toggleSort() {
        archivePending = "";
        var settings = TooManyAgentsClientSettings.get();
        settings.setSortByStatus(!settings.sortByStatus());
        refresh();
    }

    /** Where every header and face goes. */
    private Layout layout() {
        var rows = new ArrayList<Row>();
        var headers = new ArrayList<Header>();
        int y = TOP, number = 0;
        for (var group : groups) {
            y += AgentAvatars.HEADER;
            headers.add(new Header(group, y));
            for (var member : group.members()) {
                rows.add(new Row(member.agent(), text(member.agent(), "id"), member.depth(), member.parent(), member.folded(), y, ++number));
                y += AgentAvatars.ROW;
            }
        }
        return new Layout(rows, headers, y);
    }

    private int listBottom() { return height - 22; }

    // --- drawing

    @Override public void /*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {
        //? if >=26.4
        int mouseX = g.mouseX(), mouseY = g.mouseY();
        long now = System.currentTimeMillis();
        float dt = frameMs == 0 ? 0 : Math.min(100, now - frameMs);
        frameMs = now;
        open = Math.clamp(open + (opening() ? 1 : -1) * dt / TOGGLE_MS, 0, 1);
        sorting = Math.min(1, sorting + dt / SORT_MS);
        float e = ease(open), text = Math.max(0, (e - 0.45F) / 0.55F), u = ease(sorting);
        int w = visibleWidth();
        boolean keys = keysShown.getAsBoolean();
        hits.clear();
        actionTooltip = "";
        boolean edge = resizing || onEdge(mouseX, mouseY);
        if (edge) InventoryAgents.wantResize();
        if (e > 0) g.fill(w - 1, 0, w, height, alpha(edge ? 0x40FFFFFF : 0x14FFFFFF, e));

        // The corner toggle sits above the strip, like a header row.
        if (!icons) {
            int ink = within(mouseX, mouseY, 2, 6, 20, 21) ? WHITE : MUTED;
            g.outline(4, 10, 12, 9, ink);
            g.fill(4, 10, 4 + Math.round(lerp(3, 5, e)), 19, ink);
            hits.add(new Hit(2, 6, 20, 21, this::toggle));
        }
        if (text > 0) {
            if (worldLabel == null) worldLabel = WorldLocationScreen.needed(access) ? WorldLocationScreen.label(access) : "";
            if (!worldLabel.isEmpty()) quiet(g, worldLabel, w - 6 - width(worldLabel), 10, text, mouseX, mouseY, resolveWorld);
            else header(g, w, text, mouseX, mouseY);
        }

        var layout = layout();
        int viewport = listBottom() - TOP;
        scroll = Math.clamp(scroll, 0, Math.max(0, layout.bottom() - TOP + 4 - viewport));
        g.enableScissor(0, CLIP, w, listBottom());
        int listHits = hits.size();
        if (text > 0) for (var header : layout.headers()) headerRow(g, header, header.y() - scroll, w, text * (sorting < 1 ? u : 1), mouseX, mouseY);
        Row hovered = null;
        drawnY.clear();
        for (var row : layout.rows()) {
            int target = row.y() - scroll;
            int from = fromY.getOrDefault(row.id(), target);
            int y = Math.round(lerp(from, target, u));
            drawnY.put(row.id(), y);
            boolean moving = sorting < 1 && from != target;
            boolean over = within(mouseX, mouseY, 0, y - 2, w, y + CELL + 2) && mouseY >= TOP - 2 && mouseY < listBottom();
            if (over) hovered = row;
            agentRow(g, row, y, w, e, text * (moving ? Math.abs(1 - 2 * u) : 1), over, keys, mouseX, mouseY, now);
        }
        g.disableScissor();
        clipHits(listHits, CLIP, listBottom());
        if (layout.rows().isEmpty() && text > 0) label(g, "No agents here", 8, TOP + 20, alpha(DIM, text), type(), false);
        if (layout.bottom() - TOP > viewport && text > 0) {
            int thumb = Math.max(14, viewport * viewport / (layout.bottom() - TOP));
            int thumbY = TOP + scroll * (viewport - thumb) / Math.max(1, layout.bottom() - TOP + 4 - viewport);
            g.fill(w - 2, thumbY, w - 1, thumbY + thumb, alpha(0x60FFFFFF, text));
        }

        if (text > 0) footer(g, w, text, mouseX, mouseY);
        // The slid-out row stays while the pointer is anywhere on it.
        if (hovered == null && popped != null && reaches(mouseX, mouseY))
            for (var row : layout.rows()) if (row.id().equals(popped)) hovered = row;
        popped = null;
        if (hovered != null && e <= 0) slideOut(g, layout.rows(), hovered, drawnY.get(hovered.id()), keys, mouseX, mouseY, now);
        else if (hovered != null) {
            int faceX = faceX(hovered, e), faceY = drawnY.get(hovered.id());
            if (within(mouseX, mouseY, faceX, faceY, faceX + CELL, faceY + CELL)) tag(g, hovered, faceX, faceY);
        }
        usagePopup.render(g, font, type(), w, height, mouseX, mouseY);
        aboutPopup.render(g, font, type(), w, height, mouseX, mouseY);
        if (!actionTooltip.isBlank()) g.setTooltipForNextFrame(font, font.split(Component.literal(actionTooltip), Math.max(120, width / 2)),
            (screenWidth, screenHeight, x, y, tooltipWidth, tooltipHeight) -> new org.joml.Vector2i(
                // A slid-out row's actions lie beyond the rail.
                Math.max(4, Math.min(x + 10, (popped == null ? width : screenWidth()) - tooltipWidth - 4)),
                // Near the bottom it goes above the pointer rather than sliding up over what it names.
                y + 10 + tooltipHeight <= height - 4 ? y + 10 : Math.max(4, y - tooltipHeight - 8)), mouseX, mouseY/*? if >=1.21.6 {*/, true/*?}*/);
    }

    /** Search and a new agent, right of the corner toggle. A window too small for the sidebar's least width shortens the second. */
    private void header(GuiGraphicsExtractor g, int w, float alpha, int mouseX, int mouseY) {
        String label = HEADER + searchWidth() + GAP + width(NEW) + 6 <= width ? NEW : "+ New";
        int newX = w - 6 - width(label), x = newX - GAP - searchWidth();
        quiet(g, label, newX, 10, alpha, mouseX, mouseY, () -> newAgent.accept(""));
        boolean over = within(mouseX, mouseY, x - 2, 8, x + searchWidth() + 2, 20);
        float type = type();
        int ink = alpha(over ? WHITE : MUTED, alpha);
        Draw.pattern(g, AgentSearchScreen.ICON, x, middle(10, type), type, ink);
        label(g, SEARCH, x + 10 * type, middle(10, type), ink, type, false);
        hits.add(new Hit(x - 2, 8, x + searchWidth() + 2, 20, search));
    }

    private int searchWidth() { return width(SEARCH) + (int) Math.ceil(10 * type()); }

    private int screenWidth() { return (int) (minecraft.getWindow().getGuiScaledWidth() / InventoryAgents.faceScale()); }

    private void quiet(GuiGraphicsExtractor g, String label, int x, int y, float alpha, int mouseX, int mouseY, Runnable action) {
        boolean over = within(mouseX, mouseY, x - 2, y - 2, x + width(label) + 2, y + 10);
        label(g, label, x, middle(y, type()), alpha(over ? WHITE : MUTED, alpha), type(), false);
        hits.add(new Hit(x - 2, y - 2, x + width(label) + 2, y + 10, action));
    }

    // --- text, at the chat's size

    // Text at the panels' size, within a pane at the faces' scale.
    private static float type() { return InventoryAgents.panelScale() / InventoryAgents.faceScale(); }

    private void label(GuiGraphicsExtractor g, String text, float x, float y, int color, float scale, boolean shadow) {
        g.pose().pushMatrix();
        Draw.translate(g, x, y);
        Draw.scale(g, scale);
        g.text(font, text, 0, 0, color, shadow);
        g.pose().popMatrix();
    }

    private int width(String text) { return width(text, type()); }
    // The host sizes the sidebar before its first init, so this can't wait for the screen's font.
    private int width(String text, float scale) { return (int) Math.ceil(net.minecraft.client.Minecraft.getInstance().font.width(text) * scale); }
    private String fit(String text, int room, float scale) { return Draw.ellipsis(text, (int) (room / scale)); }

    /**
     * A label cut to fit. With the pointer on its text, and only there, a tooltip shows whole what it leaves out
     * even in the room it has at rest.
     */
    private String fitted(GuiGraphicsExtractor g, String text, String whole, int room, int rest, float x, float y, int color, float scale, boolean shadow, int mouseX, int mouseY) {
        String shown = fit(text, room, scale);
        label(g, shown, x, y, color, scale, shadow);
        if (within(mouseX, mouseY, (int) x, (int) y, (int) x + width(shown, scale), (int) Math.ceil(y + 8 * scale)) && !fit(text, rest, scale).equals(whole))
            actionTooltip = whole;
        return shown;
    }
    /** Where scaled text goes so it centers on the line full-size text at y would fill. */
    private static float middle(int y, float scale) { return y + 4 * (1 - scale); }

    /** A project's name above its agents, with a key for a new agent in it and, on hover, its settings. */
    private void headerRow(GuiGraphicsExtractor g, Header header, int y, int w, float alpha, int mouseX, int mouseY) {
        int top = y - 13;
        if (y < CLIP || top > listBottom()) return;
        var group = header.group();
        var project = projects.get(group.key());
        boolean world = project != null && text(project, "kind").equals("world");
        boolean over = within(mouseX, mouseY, 0, top - 2, w, top + 11);
        boolean spawns = toomanyagents.TooManyAgentsClientSettings.get().spawns(world);
        int actions = group.project() && project != null ? (spawns ? 14 : 0) + (world ? 0 : 12) : 0;
        // It meets the row beneath.
        if (over && actions > 0) g.fill(2, top - 2, w - 2, top + 11, alpha(0x0CFFFFFF, alpha));
        int x = 6;
        if (group.project()) {
            int color = 0xFF000000 | ProjectColor.rgb(world ? "white" : project == null ? "" : ProjectColor.of(project));
            Draw.project(g, alpha(color, alpha), x, middle(top + 1, type()) + 3.5F * type());
            x += 11;
        }
        fitted(g, group.title(), group.title(), w - x - 6 - actions, w - x - 6 - actions, x, middle(top + 1, type()), alpha(HEADING, alpha), type(), false, mouseX, mouseY);
        if (actions == 0) return;
        String id = group.key();
        int plusX = w - 11;
        if (spawns) {
            boolean overPlus = within(mouseX, mouseY, plusX - 3, top - 2, plusX + 8, top + 11);
            label(g, "+", plusX, middle(top + 1, type()), alpha(overPlus ? WHITE : over ? MUTED : DIM, alpha), type(), false);
            hits.add(new Hit(plusX - 3, top - 2, plusX + 8, top + 11, () -> newAgent.accept(id)));
        }
        if (world || text(project, "kind").equals("personal") || !over) return;
        int editX = spawns ? plusX - 12 : plusX;
        boolean overEdit = within(mouseX, mouseY, editX - 3, top - 2, editX + 9, top + 11);
        label(g, "…", editX, middle(top + 1, type()), alpha(overEdit ? WHITE : MUTED, alpha), type(), false);
        hits.add(new Hit(editX - 3, top - 2, editX + 9, top + 11, () -> editProject.accept(id)));
    }

    /** Where a row's face starts. Child threads step in from their parent as the sidebar opens; collapsed, every face is in line with the HUD's. */
    private static int faceX(Row row, float e) { return EDGE + Math.round(Math.min(row.depth(), 3) * 8 * e); }

    /** Name and provider above the task title. */
    private void agentRow(GuiGraphicsExtractor g, Row row, int y, int w, float e, float alpha, boolean over, boolean keys, int mouseX, int mouseY, long now) {
        if (y + CELL < CLIP || y > listBottom()) return;
        var agent = row.agent();
        boolean chosen = !icons && row.id().equals(selected);
        boolean confirming = row.id().equals(archivePending);
        if (chosen && alpha > 0) g.fill(2, y - 2, w - 2, y + CELL + 2, alpha(0x14FFFFFF, alpha));
        else if (over && alpha > 0) g.fill(2, y - 2, w - 2, y + CELL + 2, alpha(0x0CFFFFFF, alpha));
        hits.add(new Hit(0, y - 2, w, y + CELL + 2, () -> select.accept(row.id())));
        boolean locating = row.id().equals(AgentLocator.target());
        // Open, the row says itself which is chosen and located.
        int faceX = faceX(row, e);
        AgentItem.draw(g, agent, faceX, y, now, new AgentItem.Extra(row.folded(), keys && numbersShown.getAsBoolean() && row.number() <= 9 ? row.number() : 0,
            chosen ? 1 - e : 0, icons && locating));
        if (alpha <= 0) return;

        int x = faceX + CELL + 5, rest = w - 6, right = w - 2;
        boolean working = AgentOrder.busy(agent);
        // Hovering shows the row's buttons, from the right, and its text ends before them. The pin stays, lit, while its
        // agent is being located, in the place it has among them, so none of them comes up under a pointer on its way to it.
        boolean buttons = over || confirming, pinned = AgentLocator.locatable(agent) && (buttons || locating);
        if (buttons || pinned) {
            if (!working) right = !buttons ? right - BUTTON : button(g, confirming ? CONFIRM : ARCHIVE, right, y, alpha, confirming ? 0xFFFF6858 : MUTED, confirming ? 0xFFFF9A8A : WHITE,
                confirming ? "Confirm archive" : "Archive", mouseX, mouseY, () -> { if (confirming) archive(row.id()); else archivePending = row.id(); });
            // The dot marks it unread and the ring marks it read. A request stays until it's answered, so neither would do anything.
            if (!AgentOrder.blocked(agent)) {
                boolean unread = AgentModels.unread(agent);
                right = !buttons ? right - BUTTON : button(g, unread ? READ : UNREAD, right, y, alpha, MUTED, WHITE, unread ? "Mark read" : "Mark unread", mouseX, mouseY,
                    () -> { if (unread) access.markRead(row.id(), 0); else markUnread(row.id()); });
            }
        }
        if (pinned) right = button(g, LOCATE, right, y, alpha, locating ? WHITE : MUTED, WHITE, locating ? "Stop locating" : "Locate", mouseX, mouseY, () -> locate(row.id()));
        if (row.parent() && buttons) {
            boolean collapsed = AgentOrder.collapsed(row.id());
            right = button(g, collapsed ? FOLDED : UNFOLDED, right, y, alpha, MUTED, WHITE, collapsed ? "Show child agents" : "Hide child agents", mouseX, mouseY,
                () -> { AgentOrder.toggle(row.id()); refresh(); });
        }
        int end = Math.min(rest, right - 3);
        String provider = text(agent, "providerId");
        float type = type();
        int iconW = ProviderIcon.textureFor(provider) == null ? 0 : Math.round((ProviderIcon.SIZE + 3) * type);
        // The name and task title center as one block on the face.
        float top = y + (CELL - 15 * type - 2) / 2;
        String name = fitted(g, text(agent, "name"), text(agent, "name"), end - iconW - x, rest - iconW - x, x, top, alpha(WHITE, alpha), type, true, mouseX, mouseY);
        if (iconW > 0 && alpha > 0.5F) {
            // At the name's scale, as the chat draws it beside its text.
            g.pose().pushMatrix();
            Draw.translate(g, x + width(name) + 3 * type, top);
            Draw.scale(g, type);
            ProviderIcon.render(g, provider, 0, 0);
            g.pose().popMatrix();
        }
        int project = 0xFF000000 | ProjectColor.rgb(text(agent, "projectColor"));
        fitted(g, AgentUiAccess.task(agent), AgentModels.fullTask(agent), end - x, rest - x, x, top + 8 * type + 2, alpha(project, alpha), type, false, mouseX, mouseY);
    }

    /** One of a row's buttons, ending at right. Returns where it starts. */
    private int button(GuiGraphicsExtractor g, String[] icon, int right, int y, float alpha, int color, int lit, String name, int mouseX, int mouseY, Runnable action) {
        int left = right - BUTTON;
        boolean over = within(mouseX, mouseY, left, y - 2, right, y + CELL + 2);
        Draw.pattern(g, icon, left + 2, y + 5, 1, alpha(over ? lit : color, alpha));
        if (over) actionTooltip = name;
        hits.add(new Hit(left, y - 2, right, y + CELL + 2, action));
        return left;
    }

    /** Hovering an open sidebar's face says where it works: the color is the project, the tag names it. */
    private void tag(GuiGraphicsExtractor g, Row row, int faceX, int y) {
        var agent = row.agent();
        String project = text(agent, "projectName").isBlank() ? "No project" : text(agent, "projectName");
        int x0 = faceX + CELL + 4, x1 = x0 + width(project) + 19, y1 = y + Math.round(9 * type()) + 6;
        g.pose().pushMatrix();
        Draw.lift(g, 400);
        g.fill(x0, y, x1, y1, 0xE0000000);
        g.outline(x0, y, x1 - x0, y1 - y, 0x30FFFFFF);
        Draw.project(g, 0xFF000000 | ProjectColor.rgb(text(agent, "projectColor")), x0 + 4, y + 3 + 3.5F * type());
        label(g, project, x0 + 15, y + 3, WHITE, type(), false);
        g.pose().popMatrix();
    }

    /**
     * Collapsed, the face under the pointer slides out the row an open sidebar gives it, framed with its face. Every
     * row slides out as far as the longest name or task among them needs, up to half the screen.
     */
    private void slideOut(GuiGraphicsExtractor g, List<Row> rows, Row row, int y, boolean keys, int mouseX, int mouseY, long now) {
        int need = 0;
        for (var each : rows) {
            var agent = each.agent();
            int icon = ProviderIcon.textureFor(text(agent, "providerId")) == null ? 0 : Math.round((ProviderIcon.SIZE + 3) * type());
            need = Math.max(need, EDGE + CELL + 5 + Math.max(width(text(agent, "name")) + icon, width(AgentUiAccess.task(agent))) + (each.parent() ? 4 : 3) * BUTTON + 6);
        }
        popped = row.id();
        poppedY = y;
        poppedRight = Math.min(screenWidth() / 2, need);
        g.pose().pushMatrix();
        Draw.lift(g, 400);
        g.fill(1, y - 3, poppedRight, y + CELL + 3, 0xE0000000);
        g.outline(1, y - 3, poppedRight - 1, CELL + 6, 0x30FFFFFF);
        agentRow(g, row, y, poppedRight, 0, 1, true, keys, mouseX, mouseY, now);
        g.pose().popMatrix();
    }

    /** Settings, usage, any updates and sort spread evenly across the footer, and About at its end. */
    private void footer(GuiGraphicsExtractor g, int w, float alpha, int mouseX, int mouseY) {
        int y = height - 12;
        g.fill(0, height - 19, w - 1, height - 18, alpha(0x14FFFFFF, alpha));
        var marks = updates.isEmpty() || updatesUrl.isBlank() ? null
            : updates.stream().filter(id -> ProviderIcon.textureFor(id) != null)
                .limit(2).toList();
        int room = w - 12, chip = 0;
        if (marks != null) {
            chip = chipWidth(marks);
            // A constrained inventory layout sheds provider marks from the right first.
            while (!marks.isEmpty() && 4 * 7 + chip + 4 * 6 > room) {
                marks = marks.subList(0, marks.size() - 1);
                chip = chipWidth(marks);
            }
        }
        int items = marks == null ? 4 : 5;
        float gap = (room - 4 * 7 - chip) / (float) (items - 1), x = 6;
        footerIcon(g, GEAR, Math.round(x), y, alpha, mouseX, mouseY, "Settings", openSettings);
        x += 7 + gap;
        usageX0 = Math.round(x) - 2;
        usageX1 = Math.round(x) + 9;
        // Usage opens its popup on click, and closes it on another click anywhere.
        footerIcon(g, USAGE, Math.round(x), y, alpha, mouseX, mouseY, usagePopup.visible() ? "" : "Usage", usagePopup::toggle);
        x += 7 + gap;
        if (marks != null) {
            updateChip(g, Math.round(x), chip, marks, y, alpha, mouseX, mouseY);
            x += chip + gap;
        }
        footerIcon(g, SORT, Math.round(x), y, alpha, mouseX, mouseY,
            "Sorted by " + (TooManyAgentsClientSettings.get().sortByStatus() ? "status" : "project"), this::toggleSort);
        footerIcon(g, INFO, w - 13, y, alpha, mouseX, mouseY, aboutPopup.visible() ? "" : "About", aboutPopup::toggle);
    }

    private void footerIcon(GuiGraphicsExtractor g, String[] icon, int x, int y, float alpha, int mouseX, int mouseY, String tooltip, Runnable action) {
        boolean over = within(mouseX, mouseY, x - 2, y - 3, x + 9, y + 10);
        Draw.pattern(g, icon, x, y, 7 / 9F, alpha(over ? WHITE : MUTED, alpha));
        if (over && !tooltip.isEmpty()) actionTooltip = tooltip;
        hits.add(new Hit(x - 2, y - 3, x + 9, y + 10, action));
    }

    /** A provider's mark in the update chip. */
    private static final int MARK = 9;

    /** The arrow, up to two updates, and a plus for the rest. */
    private int chipWidth(List<String> marks) {
        int width = 13 + marks.size() * MARK;
        return updates.size() > marks.size() ? width + width("+") + 3 : width + (marks.isEmpty() ? 0 : 1);
    }

    /** Opens BB's provider updates page. */
    private void updateChip(GuiGraphicsExtractor g, int x0, int width, List<String> marks, int y, float alpha, int mouseX, int mouseY) {
        int x1 = x0 + width;
        boolean over = within(mouseX, mouseY, x0, y - 3, x1, y + 10);
        g.outline(x0, y - 3, x1 - x0, 13, alpha(over ? 0x60FFFFFF : 0x30FFFFFF, alpha));
        Draw.pattern(g, UPDATE, x0 + 3, y, 7 / 9F, alpha(over ? WHITE : MUTED, alpha));
        int markX = x0 + 13;
        for (String mark : marks) {
            g.pose().pushMatrix();
            Draw.translate(g, markX, y);
            Draw.scale(g, 7 / 9F);
            ProviderIcon.render(g, mark, 0, 1, Math.round(alpha * 255) << 24 | 0xFFFFFF);
            g.pose().popMatrix();
            markX += MARK;
        }
        if (updates.size() > marks.size()) label(g, "+", markX, middle(y, type()), alpha(over ? WHITE : MUTED, alpha), type(), false);
        if (over) actionTooltip = "Open in BB";
        hits.add(new Hit(x0, y - 3, x1, y + 10, () -> { if (!previewUpdates) ProjectScreen.open(updatesUrl); }));
    }

    // --- actions

    /** Starting to locate an agent leaves the screen, to go and look. */
    private void locate(String id) {
        AgentLocator.toggle(id);
        if (id.equals(AgentLocator.target())) parent.onClose();
    }

    private void markUnread(String id) {
        access.markUnread(id).whenComplete((unused, failure) -> minecraft.execute(() -> {
            // The row shows whether it worked, so a failure needs no message.
            if (failure != null) com.mojang.logging.LogUtils.getLogger().warn("Could not mark {} unread", id, failure);
        }));
    }

    private void archive(String id) {
        archivePending = "";
        access.archiveConversation(id, true).whenComplete((unused, failure) -> minecraft.execute(() -> {
            // The sidebar has no line of its own and the action bar is behind it.
            if (failure != null) Toasts.show("Could not archive", Errors.sentence(failure));
            // The open chat closes with its agent; ClientControls clears the selection.
            else if (id.equals(selected)) AgentChatScreen.archived = id;
        }));
    }

    /** 1-9 open the faces the strip numbers. Returns whether it acted. */
    boolean shortcut(int key) {
        if (key < InputConstants.KEY_1 || key > InputConstants.KEY_9) return false;
        int number = key - InputConstants.KEY_1 + 1;
        for (var row : layout().rows()) if (row.number() == number) { select.accept(row.id()); return true; }
        return false;
    }

    /** The agent ids by strip number, for diagnostics. */
    List<String> numbered() { return layout().rows().stream().filter(row -> row.number() <= 9).map(Row::id).toList(); }

    JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("sortByStatus", TooManyAgentsClientSettings.get().sortByStatus());
        result.addProperty("sorting", sorting);
        result.addProperty("archivePending", archivePending);
        result.addProperty("actionTooltip", actionTooltip);
        result.add("updates", new com.google.gson.Gson().toJsonTree(updates));
        var rows = new com.google.gson.JsonArray();
        for (var row : layout().rows()) {
            var item = new JsonObject();
            item.addProperty("id", row.id());
            item.addProperty("y", drawnY.getOrDefault(row.id(), row.y() - scroll));
            item.addProperty("visible", row.y() - scroll >= TOP - 2 && row.y() - scroll + CELL < listBottom());
            item.addProperty("unread", AgentModels.unread(row.agent()));
            rows.add(item);
        }
        result.add("rows", rows);
        return result;
    }

    /** The scrolled list's hits take clicks only where the list shows, so rows under the header or footer don't. */
    private void clipHits(int from, int top, int bottom) {
        for (int i = hits.size() - 1; i >= from; i--) {
            var hit = hits.get(i);
            if (hit.y1() <= top || hit.y0() >= bottom) hits.remove(i);
            else hits.set(i, new Hit(hit.x0(), Math.max(top, hit.y0()), hit.x1(), Math.min(bottom, hit.y1()), hit.action()));
        }
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (usagePopup.click(x, y) || aboutPopup.click(x, y)) return true;
        boolean onUsage = within((int) x, (int) y, usageX0, height - 15, usageX1, height - 2);
        if (!onUsage) usagePopup.close();
        if (!within((int) x, (int) y, visibleWidth() - 15, height - 15, visibleWidth() - 2, height - 2)) aboutPopup.close();
        if (button == InputConstants.MOUSE_BUTTON_LEFT && onEdge((int) x, (int) y)) { resizing = true; return true; }
        if (button != InputConstants.MOUSE_BUTTON_LEFT || !reaches(x, y)) return false;
        for (int i = hits.size() - 1; i >= 0; i--) if (hits.get(i).contains(x, y)) { archivePending = ""; hits.get(i).action().run(); return true; }
        return false;
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (!resizing) return false;
        preferred = Math.max(minimumWidth(), (int) Math.round(x));
        return true;
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        if (!resizing) return false;
        resizing = false;
        // Dragged past what the screen allows, it keeps the width it reached.
        preferred = Math.min(preferredWidth(), width);
        TooManyAgentsClientSettings.get().setSidebarWidth(preferred);
        return true;
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (usagePopup.scroll(x, y, vertical)) return true;
        if (y >= CLIP && y < listBottom() && vertical != 0) { scroll -= (int) Math.round(22 * vertical); return true; }
        return false;
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == InputConstants.KEY_ESCAPE && !archivePending.isBlank()) { archivePending = ""; return true; }
        if (key == InputConstants.KEY_ESCAPE && (usagePopup.visible() || aboutPopup.visible())) { closeUsage(); return true; }
        return shortcut(key);
    }

    private static float ease(float t) { return t < 0.5F ? 4 * t * t * t : 1 - (float) Math.pow(-2 * t + 2, 3) / 2; }
    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    // Minecraft draws text with almost no alpha as opaque, so faded colors keep a sliver.
    private static int alpha(int color, float amount) { return Math.max(4, Math.round((color >>> 24) * Math.clamp(amount, 0, 1))) << 24 | color & 0xFFFFFF; }
    private static boolean within(int x, int y, int x0, int y0, int x1, int y1) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    private static String text(JsonObject object, String key) { return AgentModels.text(object, key); }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void extractBackground(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {}
    @Override public void onClose() { minecraft.gui.setScreen(parent); }
}
