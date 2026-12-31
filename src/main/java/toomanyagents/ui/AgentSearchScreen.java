package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
//? if >=1.21.9
import net.minecraft.client.input.CharacterEvent;
import toomanyagents.ProjectColor;

/**
 * Finds this world's agents, archived ones too, by name, project, task or anything said, and once asked to, sessions a new
 * agent can continue. It shows in the chat's place until something is picked; over the world it finds only sessions.
 */
final class AgentSearchScreen extends PlainInputScreen {
    static final String[] ICON = {".###...", "#...#..", "#...#..", "#...#..", ".###...", "....##.", ".....##"};
    static final String[] TICK = {".......", "......#", ".....#.", "#...#..", ".#.#...", "..#....", "......."};
    private static final int WHITE = Composer.WHITE, TEXT = 0xFFAEB6B5, DIM = Composer.DIM;
    private static final int WIDTH = 320, FIELD = 18, LINE = 14, TALL = 26, ICONS = 22;

    /** An agent, or else a session. detail: the task or what was said, below its name; blank for a row of one line. */
    private record Row(JsonObject agent, JsonObject session, String detail) {
        String key() { return agent != null ? AgentModels.text(agent, "id") : AgentModels.text(session, "providerId") + " " + AgentModels.text(session, "id"); }
        int height() { return detail.isEmpty() ? LINE : TALL; }
    }
    private record Hit(int x0, int y0, int x1, int y1, Runnable action) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }

    private final AgentUiAccess access;
    private final boolean overWorld;
    private final Consumer<String> openAgent;
    private final Consumer<JsonObject> openSession;
    private final Runnable close;
    private final EditBox field;
    private final List<Hit> hits = new ArrayList<>();
    private Map<String, JsonObject> projects = Map.of();
    private List<Row> rows = List.of();
    // Continuing a session spawns a project agent, which the player can have turned off.
    private final boolean canContinue = toomanyagents.TooManyAgentsClientSettings.get().spawns(false);
    private boolean withSessions;

    // What each agent's conversation says with the words searched for, by thread, and the query that was asked.
    private Map<String, String> said = Map.of();
    private String saidQuery = "";
    private boolean saidBusy;
    // The sessions found, and what they were asked for. They are looked for afresh once, then searched as they were.
    private List<JsonObject> sessions = List.of();
    private String sessionsQuery;
    private int sessionsLimit, limit;
    // looking: whether some agents have yet to say which sessions they have, to ask again at askAt.
    private boolean sessionsBusy, looked, looking, more;
    private long askAt;
    // failed: whether looking for sessions can be tried again.
    private boolean failed;
    private String error = "", opening = "";
    private int highlight = -1, scroll;
    // Whether the list still has to scroll to the row the arrows reached.
    private boolean follow;
    // moved: whether the arrows chose the lit row. entered: whether Enter waits for what the query finds.
    private boolean moved, entered;
    private String tooltip = "";

    AgentSearchScreen(AgentUiAccess access, boolean withSessions, boolean overWorld, Consumer<String> openAgent, Consumer<JsonObject> openSession, Runnable close) {
        super(Component.literal("Search"));
        this.access = access;
        this.withSessions = withSessions && canContinue;
        this.overWorld = overWorld;
        this.openAgent = openAgent;
        this.openSession = openSession;
        this.close = close;
        field = new EditBox(net.minecraft.client.Minecraft.getInstance().font, 0, 0, 0, 9, Component.literal("Search"));
        field.setBordered(false);
        field.setMaxLength(100);
        field.setResponder(text -> restart());
    }

    private String query() { return field.getValue().strip(); }
    private void clearError() { error = ""; failed = false; }

    /** A new search starts at its top, with what it finds first ready for Enter. */
    private void restart() {
        limit = 30;
        scroll = 0;
        clearError();
        moved = entered = false;
        highlight = query().isEmpty() ? -1 : 0;
        refresh();
    }

    @Override protected void init() {
        addRenderableWidget(field);
        type();
        if (limit == 0) restart();
    }

    /** Takes typing again, as after a click elsewhere. */
    void type() { setFocused(field); }

    @Override public void tick() {
        String query = query();
        if (!overWorld && !saidBusy && !query.equals(saidQuery)) {
            saidQuery = query;
            saidBusy = true;
            receive(access.searchAgents(query), found -> {
                var next = new HashMap<String, String>();
                for (var entry : AgentModels.object(found, "said").entrySet()) next.put(entry.getKey(), entry.getValue().getAsString());
                said = next;
            }, failure -> {
                said = Map.of();
                if (error.isEmpty()) error = Errors.couldNot("search what agents said", failure);
            }, () -> saidBusy = false);
        }
        if (withSessions && !sessionsBusy && (!query.equals(sessionsQuery) || limit != sessionsLimit || looking && System.currentTimeMillis() >= askAt)) {
            boolean same = query.equals(sessionsQuery);
            sessionsBusy = true;
            sessionsQuery = query;
            sessionsLimit = limit;
            receive(access.searchSessions(query, limit, !looked), this::found, failure -> {
                looking = more = false;
                if (!same) sessions = List.of();
                failed = true;
                error = Errors.couldNot("look for sessions", failure);
            }, () -> sessionsBusy = false);
        }
        refresh();
        if (entered) enter();
    }

    private <T> void receive(CompletableFuture<T> reply, Consumer<T> received, Consumer<Throwable> failed, Runnable done) {
        reply.whenComplete((result, failure) -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
            done.run();
            if (failure == null) received.accept(result); else failed.accept(failure);
            refresh();
        }));
    }

    private void found(JsonObject found) {
        looked = true;
        looking = AgentModels.flag(found, "looking");
        askAt = System.currentTimeMillis() + 300;
        sessions = AgentModels.array(found, "sessions").asList().stream().map(item -> item.getAsJsonObject()).toList();
        more = AgentModels.flag(found, "more");
        String missed = AgentModels.array(found, "failed").asList().stream().map(name -> name.getAsString()).collect(Collectors.joining(" or "));
        failed = !missed.isEmpty() && !looking;
        if (failed) error = "Could not look for " + missed + " sessions.";
        refresh();
    }

    private void lookAgain() {
        looked = false;
        clearError();
        sessionsQuery = null;
    }

    private void toggleSessions() {
        withSessions = !withSessions;
        if (!failed) clearError();
        else if (withSessions) lookAgain();
        refresh();
    }

    // --- what was found

    private void refresh() {
        projects = AgentModels.array(access.projects(), "projects").asList().stream().map(item -> item.getAsJsonObject())
            .collect(Collectors.toMap(project -> AgentModels.text(project, "id"), project -> project, (first, second) -> first));
        var next = new ArrayList<Row>();
        if (!overWorld && !query().isEmpty()) agents(next);
        if (withSessions) for (var session : sessions) next.add(new Row(null, session, AgentModels.text(session, "said")));
        String at = moved && highlight >= 0 && highlight < rows.size() ? rows.get(highlight).key() : "";
        rows = next;
        // What is found meanwhile leaves a row the arrows chose lit.
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).key().equals(at)) highlight = i;
        highlight = Math.min(highlight, rows.size() - 1);
        if (highlight < 0 && !query().isEmpty() && !rows.isEmpty()) highlight = 0;
    }

    /** Agents found by name, project or task, then those found by what was said, then archived ones alike; the latest of each first. */
    private void agents(List<Row> into) {
        var words = List.of(query().toLowerCase(Locale.ROOT).split("\\s+"));
        var found = List.of(new ArrayList<Row>(), new ArrayList<Row>(), new ArrayList<Row>(), new ArrayList<Row>());
        for (var value : access.list()) {
            var agent = value.getAsJsonObject();
            if (!AgentModels.flag(agent, "currentWorld") || AgentModels.text(agent, "bodyState").equals("removed")) continue;
            String task = AgentModels.text(agent, "taskTitle"), message = said.get(AgentModels.text(agent, "threadId"));
            String text = (AgentModels.text(agent, "name") + "\n" + projectName(agent) + "\n" + task).toLowerCase(Locale.ROOT);
            boolean named = words.stream().allMatch(text::contains);
            if (!named && message == null) continue;
            String detail = named || message.isBlank() ? task : message;
            found.get((archived(agent) ? 2 : 0) + (named ? 0 : 1)).add(new Row(agent, null, detail.isBlank() ? "No task yet" : detail));
        }
        for (var some : found) {
            some.sort(Comparator.comparing(row -> -at(row.agent())));
            into.addAll(some);
        }
    }

    private static boolean archived(JsonObject agent) { return AgentModels.text(agent, "conversation").equals("archived"); }
    private static long at(JsonObject agent) { return AgentModels.number(AgentModels.object(agent, "thread"), "updatedAt"); }

    private String projectName(JsonObject agent) {
        var project = projects.getOrDefault(AgentModels.text(agent, "projectId"), new JsonObject());
        return AgentModels.text(project, "kind").equals("world") ? "This world" : AgentModels.text(project, "name");
    }

    // --- drawing

    @Override public void /*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {
        //? if >=26.4
        int mouseX = g.mouseX(), mouseY = g.mouseY();
        hits.clear();
        tooltip = "";
        int w = Math.min(WIDTH, width - 16), x0 = (width - w) / 2, x1 = x0 + w, y = Math.clamp(height / 6, 8, 80);
        if (overWorld) {
            y = Math.max(8, height - 260);
            g.fill(x0 - 8, y - 8, x1 + 8, height - 1, 0xFF101010);
            Composer.panel(g, x0 - 8, y - 8, x1 + 8, height - 1, Composer.EDGE);
        }
        g.fill(x0, y, x1, y + FIELD, 0xFF060707);
        g.outline(x0, y, w, FIELD, 0xFFA0A0A0);
        Draw.pattern(g, ICON, x0 + 6, y + 6, 1, Composer.MUTED);
        field.setX(x0 + 19);
        field.setY(y + 5);
        field.setWidth(w - 19 - 18);
        super./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(g/*? if <26.4 {*//*, mouseX, mouseY, partialTick*//*?}*/);
        // Minecraft's own hint goes once a field has the keyboard, as this one always does.
        if (field.getValue().isEmpty()) g.text(font, overWorld ? "Search sessions" : withSessions ? "Search agents and sessions" : "Search agents", x0 + 19, y + 5, DIM, false);
        boolean overClose = place(x1 - 16, y, x1, y + FIELD, mouseX, mouseY, close);
        g.text(font, "×", x1 - 11, y + 5, overClose ? WHITE : Composer.MUTED, false);
        y += FIELD + 6;
        if (!overWorld && canContinue) {
            String label = "All sessions on this computer";
            boolean over = place(x0, y - 2, x0 + 14 + font.width(label) + 4, y + 11, mouseX, mouseY, this::toggleSessions);
            int ink = withSessions || over ? WHITE : TEXT;
            g.outline(x0 + 1, y - 1, 9, 9, ink);
            if (withSessions) Draw.pattern(g, TICK, x0 + 2, y, 1, WHITE);
            g.text(font, label, x0 + 15, y, ink, false);
            y += LINE;
        }
        list(g, x0, x1, y + 4, height - 8, mouseX, mouseY);
        // Last, as 1.21.1 draws it right away, where the list would cut it off.
        if (!tooltip.isEmpty()) g.setTooltipForNextFrame(font, Component.literal(tooltip), mouseX, mouseY);
    }

    private void list(GuiGraphicsExtractor g, int x0, int x1, int top, int bottom, int mouseX, int mouseY) {
        String note = note(), again = "Try again";
        var lines = note.isEmpty() ? List.<net.minecraft.util.FormattedCharSequence>of() : font.split(Component.literal(note), x1 - x0);
        boolean retry = failed && withSessions && !lines.isEmpty();
        int againX = retry ? font.width(lines.getLast()) + 8 : 0;
        boolean wraps = againX + font.width(again) > x1 - x0;
        // What it is doing or what went wrong goes below what was found, which leaves it room.
        if (!lines.isEmpty()) bottom -= (lines.size() + (wraps && retry ? 1 : 0)) * 10 + 8;
        int first = 0;
        while (first < rows.size() && rows.get(first).agent() != null) first++;
        boolean heading = first > 0 && first < rows.size();
        int content = rows.stream().mapToInt(Row::height).sum() + (heading ? LINE + 8 : 0) + 4;
        scroll = Math.clamp(scroll, 0, Math.max(0, content - (bottom - top)));
        if (withSessions && more && !sessionsBusy && scroll + 2 * (bottom - top) > content) limit = sessionsLimit + 60;
        int y = top - scroll, listed = hits.size();
        boolean inside = mouseY >= top && mouseY < bottom;
        g.enableScissor(x0 - 5, top, x1 + 6, bottom);
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            if (heading && i == first) {
                g.text(font, "Sessions", x0, y + 11, DIM, false);
                y += LINE + 8;
            }
            if (i == highlight && follow) {
                follow = false;
                scroll = Math.max(0, Math.min(Math.max(scroll, y + scroll + row.height() - bottom), y + scroll - top));
            }
            if (y + row.height() > top && y < bottom) {
                boolean over = place(x0 - 4, y, x1 + 4, y + row.height(), mouseX, inside ? mouseY : -1, () -> pick(row));
                if (over || i == highlight) g.fill(x0 - 4, y, x1 + 4, y + row.height(), over ? Composer.HOVER : 0x18FFFFFF);
                row(g, row, x0, x1, y, over || i == highlight, over, mouseX, mouseY);
            }
            y += row.height();
        }
        g.disableScissor();
        for (int i = hits.size() - 1; i >= listed; i--) {
            var hit = hits.get(i);
            hits.set(i, new Hit(hit.x0(), Math.max(top, hit.y0()), hit.x1(), Math.min(bottom, hit.y1()), hit.action()));
        }
        if (content > bottom - top) {
            int track = bottom - top, thumb = Math.max(8, track * track / content), at = top + (track - thumb) * scroll / Math.max(1, content - track);
            g.fill(x1 + 5, at, x1 + 6, at + thumb, 0x80FFFFFF);
        }
        int noteY = Math.min(y + (rows.isEmpty() ? 2 : 8), bottom + 8);
        for (var line : lines) { g.text(font, line, x0, noteY, TEXT, false); noteY += 10; }
        if (!retry) return;
        if (wraps) noteY += 10;
        int x = wraps ? x0 : x0 + againX;
        boolean over = place(x - 3, noteY - 13, x + font.width(again) + 3, noteY, mouseX, mouseY, this::lookAgain);
        g.text(font, again, x, noteY - 10, over ? WHITE : Composer.SOFT, false);
    }

    /** What it is doing, or why there is nothing to see; blank when what it found speaks for itself. */
    private String note() {
        if (!error.isEmpty() && (withSessions || !failed)) return error;
        boolean busy = withSessions && (sessionsBusy || looking || !query().equals(sessionsQuery));
        if (busy && (sessions.isEmpty() || !looked)) return "Looking for sessions…";
        if (withSessions && looking) return "Looking for more sessions…";
        if (!rows.isEmpty() || busy || saidBusy) return "";
        if (query().isEmpty()) return withSessions ? "No other sessions on this computer." : "";
        return "Nothing found.";
    }

    private void row(GuiGraphicsExtractor g, Row row, int x0, int x1, int y, boolean lit, boolean over, int mouseX, int mouseY) {
        var agent = row.agent();
        var session = row.session();
        int line = y + 3, x = x0 + ICONS;
        // Beside the inventory there is little room, so titles have what ages would take.
        int ages = x1 - x0 < 240 ? x1 : x1 - font.width("archived") - 8;
        if (agent != null && archived(agent)) {
            boolean restores = over && place(x1 - font.width("Restore") - 4, y, x1 + 4, y + row.height(), mouseX, mouseY, () -> restore(row.key()));
            String label = row.key().equals(opening) ? "restoring…" : over ? "Restore" : "archived";
            ages = x1 - font.width("archived") - 8;
            g.text(font, label, x1 - font.width(label), line, restores ? WHITE : over ? TEXT : DIM, false);
        } else {
            long at = agent != null ? at(agent) : AgentModels.number(session, "at");
            String label = row.key().equals(opening) ? "opening…" : at == 0 || ages == x1 ? "" : AgentModels.ago(at);
            if (!label.isEmpty()) ages = Math.min(ages, x1 - font.width(label) - 8);
            g.text(font, label, x1 - font.width(label), line, DIM, false);
        }
        var project = projects.get(AgentModels.text(agent != null ? agent : session, "projectId"));
        String folder = agent != null ? "" : AgentModels.text(session, "folder");
        // Without a project yet, the folder that will be one.
        String place = agent != null ? projectName(agent) : project != null ? AgentModels.text(project, "name") : name(folder);
        String shown = Draw.ellipsis(font, place, (x1 - x0) / 4);
        int placeX = ages - font.width(shown);
        g.text(font, shown, placeX, line, project == null ? DIM : 0xFF000000 | ProjectColor.rgb(ProjectColor.of(project)), false);
        if (over && !folder.isEmpty() && mouseX >= placeX && mouseX < ages && mouseY < y + LINE)
            tooltip = ProjectScreen.home(folder);
        int room = placeX - 8;
        if (agent != null) {
            int color = 0xFF000000 | ProjectColor.rgb(AgentModels.text(agent, "projectColor"));
            AgentAvatars.face(g, agent, AgentAvatars.activity(agent), color, x0, y + (TALL - AgentAvatars.CELL) / 2, System.currentTimeMillis());
            String name = Draw.ellipsis(font, AgentModels.text(agent, "name"), room - x), task = AgentModels.text(agent, "taskTitle");
            g.text(font, name, x, line, WHITE, false);
            if (!task.equals(row.detail())) g.text(font, Draw.ellipsis(font, task, room - x - font.width(name) - 6), x + font.width(name) + 6, line, lit ? WHITE : TEXT, false);
        } else {
            String title = AgentModels.text(session, "title");
            ProviderIcon.render(g, AgentModels.text(session, "providerId"), x0 + 5, line);
            g.text(font, Draw.ellipsis(font, title.isBlank() ? "Untitled" : title, room - x), x, line, lit ? WHITE : TEXT, false);
        }
        if (!row.detail().isEmpty()) detail(g, Draw.ellipsis(font, row.detail(), x1 - x), x, line + 11);
    }

    /** The second line, with the words searched for lit. */
    private void detail(GuiGraphicsExtractor g, String text, int x, int y) {
        var lower = text.toLowerCase(Locale.ROOT);
        var lit = new boolean[text.length()];
        // Lowercase can be longer in some languages, where a word's place in it isn't its place in the text.
        if (lower.length() == text.length()) for (String word : query().toLowerCase(Locale.ROOT).split("\\s+"))
            if (!word.isEmpty()) for (int at = lower.indexOf(word); at >= 0; at = lower.indexOf(word, at + word.length())) java.util.Arrays.fill(lit, at, at + word.length(), true);
        for (int from = 0, to; from < text.length(); from = to) {
            for (to = from + 1; to < text.length() && lit[to] == lit[from]; ) to++;
            String part = text.substring(from, to);
            g.text(font, part, x, y, lit[from] ? WHITE : Composer.MUTED, false);
            x += font.width(part);
        }
    }

    private static String name(String folder) {
        var name = folder.isEmpty() ? null : Path.of(folder).getFileName();
        return name == null ? folder : name.toString();
    }

    private boolean place(int x0, int y0, int x1, int y1, int mouseX, int mouseY, Runnable action) {
        hits.add(new Hit(x0, y0, x1, y1, action));
        return Composer.within(mouseX, mouseY, x0, y0, x1, y1);
    }

    // --- picking

    private void pick(Row row) {
        if (!opening.isEmpty()) return;
        entered = false;
        if (row.agent() != null) { openAgent.accept(row.key()); return; }
        opening = row.key();
        clearError();
        receive(access.openSession(row.session()), opened -> { if (InventoryAgents.searching(this)) openSession.accept(opened); }, failure -> error = Errors.couldNot("open this session", failure), () -> opening = "");
    }

    /** Picks the lit row: the one the arrows chose, or the first the query finds, once it is known. */
    private void enter() {
        var row = highlight >= 0 && highlight < rows.size() ? rows.get(highlight) : null;
        boolean known = (overWorld || !saidBusy && query().equals(saidQuery)) && (!withSessions || row != null && row.agent() != null || !sessionsBusy && query().equals(sessionsQuery));
        entered = !known && !moved;
        if (!entered && row != null) pick(row);
    }

    private void restore(String id) {
        if (!opening.isEmpty()) return;
        opening = id;
        receive(access.archiveConversation(id, false), done -> { if (InventoryAgents.searching(this)) openAgent.accept(id); }, failure -> error = Errors.couldNot("restore", failure), () -> opening = "");
    }

    // --- input

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == InputConstants.KEY_ESCAPE) close.run();
        else if (key == InputConstants.KEY_DOWN || key == InputConstants.KEY_UP) {
            highlight = Math.clamp(highlight + (key == InputConstants.KEY_DOWN ? 1 : -1), Math.min(0, rows.size() - 1), Math.max(0, rows.size() - 1));
            follow = moved = true;
            entered = false;
        } else if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) enter();
        else if (key != InputConstants.KEY_TAB) {
            type();
            return super.keyPressed(key, scanCode, modifiers);
        }
        return true;
    }

    @Override public boolean charTyped(/*? if >=1.21.9 {*/CharacterEvent event/*?} else {*//*char character, int modifiers*//*?}*/) {
        // Nothing types while the agent key is held.
        return Composer.keys() || super.charTyped(/*? if >=1.21.9 {*/event/*?} else {*//*character, modifiers*//*?}*/);
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (button == InputConstants.MOUSE_BUTTON_LEFT) for (int i = hits.size() - 1; i >= 0; i--) if (hits.get(i).contains(x, y)) {
            type();
            hits.get(i).action().run();
            return true;
        }
        super.mouseClicked(x, y, button);
        type();
        return true;
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        scroll -= (int) Math.round(vertical * 2 * LINE);
        return true;
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void extractBackground(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {}
    @Override public void onClose() { close.run(); }
}
