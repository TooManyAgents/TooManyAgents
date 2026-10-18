package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import toomanyagents.ProjectColor;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * This world's agents beside the chat. Collapsed, it is the HUD's face strip, face for face; expanding opens the gaps
 * between groups into project headers and slides each face's name and task out beside it. Drawn at the game's own GUI
 * scale from the screen's corner so the faces sit exactly where the strip draws them. The host owns input routing.
 */
public final class InventoryAgentSidebar extends Screen {
    static final int WIDTH = 170, RAIL = 26;
    private static final int CELL = AgentAvatars.CELL, EDGE = AgentAvatars.EDGE, TOP = AgentAvatars.TOP;
    private static final int WHITE = 0xFFFFFFFF, MUTED = 0xFF9A9A9A, DIM = 0xFF6E6E6E, SOFT = 0xFFD0D0D0, LIT = 0xFFFFDE7A, DONE = 0xFFF0A040;
    private static final long TOGGLE_MS = 220, SORT_MS = 320;
    private static final String[] BUG = {"...###...", "#..#.#..#", ".#.###.#.", "..#...#..", "###...###", "..#.#.#..", "..#.#.#..", ".#.###.#.", "#.......#"};
    private static final String[] SORT = {"#########", ".........", "#######..", ".........", "#####....", ".........", "###......", ".........", "#........"};
    private static final String[] ARCHIVE = {"#########", "#########", ".#.....#.", ".#.###.#.", ".#.....#.", ".#.....#.", ".#######.", ".........", "........."};
    private static final String[] CONFIRM = {".........", ".......#.", "......##.", ".#...##..", ".##.##...", "..###....", "...#.....", ".........", "........."};
    private static final String[] UNREAD = {".........", "...###...", "..#####..", ".#######.", ".#######.", ".#######.", "..#####..", "...###...", "........."};

    private record Row(JsonObject agent, String id, int depth, int y, int number) {}
    private record Header(AgentOrder.Group group, int y) {}
    private record Layout(List<Row> rows, List<Header> headers, int bottom) {}
    private record Hit(int x0, int y0, int x1, int y1, Runnable action) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }

    private final AgentUiAccess access;
    private final Screen parent;
    private final Consumer<String> select, newAgent, editProject;
    private final Runnable openSettings, resolveWorld;
    private final BooleanSupplier keysShown;
    private final Map<String, JsonObject> projects = new LinkedHashMap<>();
    private final AgentPortraits portraits = new AgentPortraits();
    private ProviderUsagePopup usagePopup;
    private List<AgentOrder.Group> groups = List.of();
    private String selected = "", order = "", archivePending = "";
    private long projectsReadMs, frameMs;
    // How open the sidebar is, 0 to 1, easing toward the saved setting.
    private float open = TooManyAgentsClientSettings.get().sidebarCollapsed() ? 0 : 1;
    // A change of order slides each face from where it was drawn to its new place.
    private final Map<String, Integer> drawnY = new HashMap<>(), fromY = new HashMap<>();
    private float sorting = 1;
    private int scroll;
    private final List<Hit> hits = new ArrayList<>();
    private int usageX0, usageX1;
    private String actionTooltip = "";

    /** editProject receives a project id, or "" to create one. keysShown says when the number and letter keys work. */
    public InventoryAgentSidebar(AgentUiAccess access, Screen parent, Consumer<String> select, Consumer<String> newAgent, Consumer<String> editProject,
                                 Runnable openSettings, Runnable resolveWorld, BooleanSupplier keysShown) {
        super(Component.literal("Agents"));
        this.access = access;
        this.parent = parent;
        this.select = select;
        this.newAgent = newAgent;
        this.editProject = editProject;
        this.openSettings = openSettings;
        this.resolveWorld = resolveWorld;
        this.keysShown = keysShown;
    }

    public void selected(String id) {
        String next = id == null ? "" : id;
        if (!selected.equals(next)) archivePending = "";
        selected = next;
    }
    void closePortraits() { portraits.close(); }

    @Override protected void init() {
        projectsReadMs = 0;
        if (usagePopup == null) usagePopup = new ProviderUsagePopup(access);
        refresh();
    }

    /** How much of the pane shows: the rail when collapsed, the whole width when open. */
    int visibleWidth() { return Math.round(lerp(RAIL, width, ease(open))); }
    /** Whether the sidebar is opening or open, as opposed to closing or closed. */
    boolean opening() { return !TooManyAgentsClientSettings.get().sidebarCollapsed(); }
    float openness() { return ease(open); }

    public boolean pickerOpen() { return !archivePending.isBlank() || usagePopup != null && usagePopup.visible(); }

    @Override public void tick() { refresh(); }

    private void refresh() {
        long now = System.currentTimeMillis();
        if (now - projectsReadMs >= 1_000) {
            projectsReadMs = now;
            projects.clear();
            for (var value : AgentModels.array(access.projects(), "projects")) projects.put(text(value.getAsJsonObject(), "id"), value.getAsJsonObject());
        }
        var visible = new ArrayList<JsonObject>();
        for (var value : access.list()) {
            var agent = value.getAsJsonObject();
            // Only this world's active agents; archived ones live in Mod settings → Archive.
            if (flag(agent, "conversationArchived") || !flag(agent, "currentWorld") || Set.of("removed", "archived").contains(text(agent, "lifecycle"))) continue;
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

    /** Where every header and face goes at an openness: the strip's pitch and group gaps closed, rows and headers open. */
    private Layout layout(float e) {
        var rows = new ArrayList<Row>();
        var headers = new ArrayList<Header>();
        int y = TOP, number = 0;
        for (var group : groups) {
            // The strip only parts groups between faces; open, every group has its header.
            boolean parts = !rows.isEmpty() && !group.members().isEmpty();
            y += Math.round(lerp(parts ? AgentAvatars.GROUP_GAP - AgentAvatars.GAP : 0, 15, e));
            headers.add(new Header(group, y));
            for (var member : group.members()) {
                rows.add(new Row(member.agent(), text(member.agent(), "id"), member.depth(), y, ++number));
                y += Math.round(lerp(CELL + AgentAvatars.GAP, 22, e));
            }
        }
        return new Layout(rows, headers, y);
    }

    private int listBottom() { return height - 22; }

    // --- drawing

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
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
        if (e > 0) g.fill(w - 1, 0, w, height, alpha(0x14FFFFFF, e));

        // The corner toggle sits above the strip, like a header row.
        int kx = keys ? KeyBadge.width("S") + 3 : 0;
        if (keys) KeyBadge.draw(g, "S", 4, 9);
        boolean overToggle = within(mouseX, mouseY, 2, 6, 6 + kx + 14, 21);
        int ink = overToggle ? WHITE : MUTED;
        g.renderOutline(4 + kx, 10, 12, 9, ink);
        g.fill(4 + kx, 10, 4 + kx + Math.round(lerp(3, 5, e)), 19, ink);
        hits.add(new Hit(2, 6, 6 + kx + 14, 21, this::toggle));
        if (text > 0) {
            if (WorldLocationScreen.needed(access)) quiet(g, "Resolve world location", w - 6 - font.width("Resolve world location"), 10, text, mouseX, mouseY, resolveWorld);
            else {
                int threadX = w - 6 - font.width("+ Thread");
                quiet(g, "+ Thread", threadX, 10, text, mouseX, mouseY, () -> newAgent.accept(""));
                quiet(g, "+ Project", threadX - 8 - font.width("+ Project"), 10, text, mouseX, mouseY, () -> editProject.accept(""));
            }
        }

        var layout = layout(e);
        int viewport = listBottom() - TOP;
        scroll = Math.clamp(scroll, 0, Math.max(0, layout.bottom() - TOP + 4 - viewport));
        g.enableScissor(0, TOP - 16, w, listBottom());
        if (text > 0) for (var header : layout.headers()) headerRow(g, header, header.y() - scroll, w, text * (sorting < 1 ? u : 1), mouseX, mouseY);
        Row hovered = null;
        drawnY.clear();
        for (var row : layout.rows()) {
            int target = row.y() - scroll;
            int from = fromY.getOrDefault(row.id(), target);
            int y = Math.round(lerp(from, target, u));
            drawnY.put(row.id(), y);
            boolean moving = sorting < 1 && from != target;
            boolean over = within(mouseX, mouseY, 0, y - 1, w, y + CELL + 1) && mouseY >= TOP - 2 && mouseY < listBottom();
            if (over) hovered = row;
            agentRow(g, row, y, w, e, text * (moving ? Math.abs(1 - 2 * u) : 1), over, keys, mouseX, mouseY, now);
        }
        g.disableScissor();
        if (layout.rows().isEmpty() && text > 0) g.drawString(font, "No agents here", 8, TOP + 20, alpha(DIM, text), false);
        if (layout.bottom() - TOP > viewport && text > 0) {
            int thumb = Math.max(14, viewport * viewport / (layout.bottom() - TOP));
            int thumbY = TOP + scroll * (viewport - thumb) / Math.max(1, layout.bottom() - TOP + 4 - viewport);
            g.fill(w - 3, thumbY, w - 2, thumbY + thumb, alpha(0x60FFFFFF, text));
        }

        if (text > 0) footer(g, w, text, mouseX, mouseY);
        if (hovered != null && within(mouseX, mouseY, EDGE, drawnY.get(hovered.id()), EDGE + CELL, drawnY.get(hovered.id()) + CELL)) tag(g, hovered, drawnY.get(hovered.id()), e);
        usagePopup.render(g, font, Math.max(w, 160), height, mouseX, mouseY, text > 0 && within(mouseX, mouseY, usageX0, height - 15, usageX1, height - 2));
        if (!actionTooltip.isBlank()) g.renderTooltip(font, List.of(Component.literal(actionTooltip).getVisualOrderText()),
            (screenWidth, screenHeight, x, y, tooltipWidth, tooltipHeight) -> new org.joml.Vector2i(
                Math.max(4, Math.min(x + 10, width - tooltipWidth - 4)),
                Math.max(4, Math.min(y + 10, height - tooltipHeight - 4))), mouseX, mouseY);
    }

    private void quiet(GuiGraphics g, String label, int x, int y, float alpha, int mouseX, int mouseY, Runnable action) {
        boolean over = within(mouseX, mouseY, x - 2, y - 2, x + font.width(label) + 2, y + 10);
        g.drawString(font, label, x, y, alpha(over ? WHITE : MUTED, alpha), false);
        hits.add(new Hit(x - 2, y - 2, x + font.width(label) + 2, y + 10, action));
    }

    /** A project's name above its agents, with a key for a new agent in it and, on hover, its settings. */
    private void headerRow(GuiGraphics g, Header header, int y, int w, float alpha, int mouseX, int mouseY) {
        int top = y - 12;
        if (top < TOP - 16 || top > listBottom()) return;
        var group = header.group();
        var project = projects.get(group.key());
        boolean world = project != null && text(project, "kind").equals("world");
        int x = 6;
        if (world) {
            // The world's own color is never shown; its grass block marks it instead.
            g.pose().pushPose();
            g.pose().translate(x - 1, top + 1, 0);
            g.pose().scale(0.5F, 0.5F, 1);
            g.renderItem(new ItemStack(Items.GRASS_BLOCK), 0, 0);
            g.pose().popPose();
            x += 10;
        } else if (group.project()) {
            g.fill(x, top + 2, x + 6, top + 8, alpha(0xFF000000 | ProjectColor.rgb(project == null ? "" : ProjectColor.of(project)), alpha));
            x += 9;
        }
        boolean over = within(mouseX, mouseY, 0, top - 1, w, top + 11);
        int actions = group.project() && project != null ? (world ? 14 : 26) : 0;
        g.drawString(font, AgentCard.ellipsis(group.title(), w - x - 6 - actions), x, top + 1, alpha(DIM, alpha), false);
        if (actions == 0) return;
        String id = group.key();
        int plusX = w - 11;
        boolean overPlus = within(mouseX, mouseY, plusX - 3, top - 1, plusX + 8, top + 11);
        g.drawString(font, "+", plusX, top + 1, alpha(overPlus ? WHITE : over ? MUTED : DIM, alpha), false);
        hits.add(new Hit(plusX - 3, top - 1, plusX + 8, top + 11, () -> newAgent.accept(id)));
        if (world || !over) return;
        int editX = plusX - 12;
        boolean overEdit = within(mouseX, mouseY, editX - 3, top - 1, editX + 9, top + 11);
        g.drawString(font, "…", editX, top + 1, alpha(overEdit ? WHITE : MUTED, alpha), false);
        hits.add(new Hit(editX - 3, top - 1, editX + 9, top + 11, () -> editProject.accept(id)));
    }

    /** Name and provider above a smaller task title. */
    private void agentRow(GuiGraphics g, Row row, int y, int w, float e, float alpha, boolean over, boolean keys, int mouseX, int mouseY, long now) {
        if (y + CELL < TOP - 16 || y > listBottom()) return;
        var agent = row.agent();
        boolean chosen = row.id().equals(selected);
        boolean confirming = row.id().equals(archivePending);
        if (chosen && alpha > 0) g.fill(2, y - 1, w - 2, y + 19, alpha(0x14FFFFFF, alpha));
        else if (over && alpha > 0) g.fill(2, y - 1, w - 2, y + 19, alpha(0x0CFFFFFF, alpha));
        hits.add(new Hit(0, y - 1, w, y + CELL + 1, () -> select.accept(row.id())));
        String activity = text(agent, "activity");
        AgentAvatars.face(g, portraits, text(agent, "bodyType"), activity, 0xFF000000 | ProjectColor.rgb(text(agent, "projectColor")), EDGE, y, now);
        if (chosen && e < 1) g.renderOutline(EDGE - 2, y - 2, CELL + 4, CELL + 4, alpha(WHITE, 1 - e));
        if (keys && row.number() <= 9) KeyBadge.drawCorner(g, String.valueOf(row.number()), EDGE + CELL - 1, y + CELL - 1);
        if (alpha <= 0) return;

        int x = EDGE + CELL + 5 + Math.min(row.depth(), 3) * 6, right = w - 6;
        boolean working = Set.of("active", "pending", "starting", "stopping").contains(text(agent, "status"));
        boolean wanting = AgentOrder.blocked(agent);
        // Hovering trades the mark for the row's own actions.
        int actionsX = right - 19;
        if (over || confirming) {
            boolean overUnread = within(mouseX, mouseY, right - 21, y - 1, right - 10, y + 10);
            AgentCard.pattern(g, UNREAD, right - 19, y + 1, 7 / 9F, alpha(overUnread ? WHITE : MUTED, alpha));
            if (overUnread) actionTooltip = "Mark unread";
            hits.add(new Hit(right - 21, y - 1, right - 10, y + 10, () -> markUnread(row.id())));
            if (!working) {
                boolean overArchive = within(mouseX, mouseY, right - 9, y - 1, right + 2, y + 10);
                AgentCard.pattern(g, confirming ? CONFIRM : ARCHIVE, right - 7, y + 1, 7 / 9F,
                    alpha(confirming ? (overArchive ? 0xFFFF9A8A : 0xFFFF6858) : overArchive ? WHITE : MUTED, alpha));
                if (overArchive) actionTooltip = confirming ? "Confirm archive" : "Archive";
                hits.add(new Hit(right - 9, y - 1, right + 2, y + 10, () -> { if (confirming) archive(row.id()); else archivePending = row.id(); }));
            }
        } else if (wanting) {
            g.drawString(font, "?", right - font.width("?"), y + 1, alpha(LIT, alpha), true);
            actionsX = right - font.width("?") - 4;
        } else if (!working && AgentCard.unread(agent)) {
            g.fill(right - 4, y + 3, right, y + 7, alpha(DONE, alpha));
            actionsX = right - 8;
        } else actionsX = right;
        String provider = text(agent, "providerId");
        int iconW = ProviderIcon.textureFor(provider) == null ? 0 : ProviderIcon.SIZE + 3;
        String name = AgentCard.ellipsis(text(agent, "name"), actionsX - 4 - iconW - x);
        g.drawString(font, name, x, y + 1, alpha(WHITE, alpha), true);
        if (iconW > 0 && alpha > 0.5F) ProviderIcon.render(g, provider, x + font.width(name) + 3, y + 1);

        String task = text(agent, "taskTitle");
        AgentCard.text(g, AgentCard.ellipsis(task, (int)((right - x) / AgentCard.DETAIL)),
            x, y + 11, alpha(chosen ? SOFT : MUTED, alpha), AgentCard.DETAIL);
    }

    /** Hovering a face says where it works: the color is the project, the tag names it. Collapsed, it names the agent too. */
    private void tag(GuiGraphics g, Row row, int y, float e) {
        var agent = row.agent();
        var lines = new ArrayList<String>();
        if (e < 0.5F) lines.add(text(agent, "name"));
        String project = text(agent, "projectName");
        lines.add(project.isBlank() ? "No project" : project);
        int width = 0;
        for (int i = 0; i < lines.size(); i++)
            width = Math.max(width, font.width(lines.get(i)) + (i == lines.size() - 1 ? 9 : 0));
        int x0 = EDGE + CELL + 4, y0 = y, x1 = x0 + width + 8, y1 = y0 + lines.size() * 10 + 4;
        g.pose().pushPose();
        g.pose().translate(0, 0, 400);
        g.fill(x0, y0, x1, y1, 0xE0000000);
        g.renderOutline(x0, y0, x1 - x0, y1 - y0, 0x30FFFFFF);
        int at = y0 + 3;
        for (int i = 0; i < lines.size(); i++) {
            int x = x0 + 4;
            boolean projectLine = i == lines.size() - 1;
            if (projectLine) {
                g.fill(x, at + 1, x + 6, at + 7, 0xFF000000 | ProjectColor.rgb(text(agent, "projectColor")));
                x += 9;
            }
            g.drawString(font, lines.get(i), x, at, e < 0.5F && i == 0 ? WHITE : projectLine && e < 0.5F ? MUTED : WHITE, false);
            at += 10;
        }
        g.pose().popPose();
    }

    private void footer(GuiGraphics g, int w, float alpha, int mouseX, int mouseY) {
        int y = height - 12;
        g.fill(4, height - 19, w - 4, height - 18, alpha(0x14FFFFFF, alpha));
        quiet(g, "Settings", 6, y, alpha, mouseX, mouseY, openSettings);
        usageX0 = 6 + font.width("Settings") + 6;
        usageX1 = usageX0 + font.width("Usage") + 4;
        quiet(g, "Usage", usageX0 + 2, y, alpha, mouseX, mouseY, usagePopup::toggle);
        boolean overBug = within(mouseX, mouseY, w - 15, y - 3, w - 2, y + 10);
        AgentCard.pattern(g, BUG, w - 13, y, 7 / 9F, alpha(overBug ? WHITE : MUTED, alpha));
        hits.add(new Hit(w - 15, y - 3, w - 2, y + 10, () -> net.minecraft.Util.getPlatform().openUri(
            java.net.URI.create("https://github.com/else-am/too-many-agents/issues"))));
        String sort = TooManyAgentsClientSettings.get().sortByStatus() ? "Status" : "Project";
        boolean keys = keysShown.getAsBoolean();
        int labelX = w - 22 - font.width(sort), iconX = labelX - 11, kx = keys ? KeyBadge.width("O") + 3 : 0;
        boolean overSort = within(mouseX, mouseY, iconX - kx - 2, y - 3, labelX + font.width(sort) + 2, y + 10);
        if (keys) KeyBadge.draw(g, "O", iconX - kx, y - 1);
        AgentCard.pattern(g, SORT, iconX, y, 7 / 9F, alpha(overSort ? WHITE : MUTED, alpha));
        g.drawString(font, sort, labelX, y, alpha(overSort ? WHITE : MUTED, alpha), false);
        hits.add(new Hit(iconX - kx - 2, y - 3, labelX + font.width(sort) + 2, y + 10, this::toggleSort));
    }

    // --- actions

    private void markUnread(String id) {
        access.markUnread(id).whenComplete((unused, failure) -> minecraft.execute(() -> {
            if (failure != null) toast("Could not mark unread", failure);
        }));
    }

    private void archive(String id) {
        archivePending = "";
        access.archiveConversation(id, true).whenComplete((unused, failure) -> minecraft.execute(() -> {
            if (failure != null) toast("Could not archive", failure);
            // The open chat closes with its agent; ClientControls clears the selection.
            else if (id.equals(selected)) AgentChatScreen.archived = id;
        }));
    }

    private void toast(String title, Throwable failure) {
        net.minecraft.client.gui.components.toasts.SystemToast.addOrUpdate(minecraft.getToasts(),
            net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
            Component.literal(title), Component.literal(AgentModels.error(failure)));
    }

    /** S opens or closes, O switches the sort, and 1-9 open the faces the strip numbers. Returns whether it acted. */
    boolean shortcut(int key) {
        if (key == GLFW.GLFW_KEY_S) { toggle(); return true; }
        if (key == GLFW.GLFW_KEY_O) { toggleSort(); return true; }
        if (key < GLFW.GLFW_KEY_1 || key > GLFW.GLFW_KEY_9) return false;
        int number = key - GLFW.GLFW_KEY_0;
        for (var row : layout(1).rows()) if (row.number() == number) { select.accept(row.id()); return true; }
        return false;
    }

    /** The agent ids by strip number, for diagnostics. */
    List<String> numbered() { return layout(1).rows().stream().filter(row -> row.number() <= 9).map(Row::id).toList(); }

    JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("sortByStatus", TooManyAgentsClientSettings.get().sortByStatus());
        result.addProperty("sorting", sorting);
        result.addProperty("archivePending", archivePending);
        result.addProperty("actionTooltip", actionTooltip);
        var rows = new com.google.gson.JsonArray();
        for (var row : layout(openness()).rows()) {
            var item = new JsonObject();
            item.addProperty("id", row.id());
            item.addProperty("y", drawnY.getOrDefault(row.id(), row.y() - scroll));
            item.addProperty("visible", row.y() - scroll >= TOP - 2 && row.y() - scroll + CELL < listBottom());
            item.addProperty("unread", AgentCard.unread(row.agent()));
            rows.add(item);
        }
        result.add("rows", rows);
        return result;
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (usagePopup.contains(x, y)) return true;
        boolean onUsage = within((int) x, (int) y, usageX0, height - 15, usageX1, height - 2);
        if (!onUsage) usagePopup.close();
        if (button != 0 || x >= visibleWidth()) return false;
        for (int i = hits.size() - 1; i >= 0; i--) if (hits.get(i).contains(x, y)) { archivePending = ""; hits.get(i).action().run(); return true; }
        return false;
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (usagePopup.scroll(x, y, vertical)) return true;
        if (y >= TOP - 16 && y < listBottom() && vertical != 0) { scroll -= (int) Math.round(22 * vertical); return true; }
        return false;
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE && !archivePending.isBlank()) { archivePending = ""; return true; }
        if (key == GLFW.GLFW_KEY_ESCAPE && usagePopup.visible()) { usagePopup.close(); return true; }
        return shortcut(key);
    }

    private static float ease(float t) { return t < 0.5F ? 4 * t * t * t : 1 - (float) Math.pow(-2 * t + 2, 3) / 2; }
    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    // Minecraft draws text with almost no alpha as opaque, so faded colors keep a sliver.
    private static int alpha(int color, float amount) { return Math.max(4, Math.round((color >>> 24) * Math.clamp(amount, 0, 1))) << 24 | color & 0xFFFFFF; }
    private static boolean within(int x, int y, int x0, int y0, int x1, int y1) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    private static String text(JsonObject object, String key) { return AgentModels.text(object, key); }
    private static boolean flag(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() && object.get(key).getAsBoolean();
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {}
    @Override public void onClose() { minecraft.setScreen(parent); }
}
