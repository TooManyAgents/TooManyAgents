package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import toomanyagents.ProjectColor;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * The page of a new agent, in its draft's empty chat: beside each other, where it goes, which is this world or a project, and
 * who it is once that is picked. While the player imports some projects, the repositories to choose from are there instead.
 */
final class DraftChoices {
    static final String NEW = "New project…", CONTINUE = "Continue a session…";
    private static final int WHITE = Composer.WHITE, TEXT = 0xFFAEB6B5, DIM = Composer.DIM, ROW = 14, LEAD = 18;
    // The two kinds' cards, and the most room beside them.
    private static final int CARD = 24, WIDEST = 308;
    // A portrait in the sidebar, inside its border.
    private static final int FACE = AgentAvatars.CELL - 2;
    private static final String[] PENCIL = {".....##", "....#.#", "...#.#.", "..#.#..", ".#.#...", "##.....", "#......"};
    // How much of the last row shows while there are more.
    private static final int PEEK = 9;
    // The most projects that show at once, and how tall that makes the page. The mobs end there too.
    private static final int PROJECTS = 5, PAGE = CARD + 8 + CARD + 11 + PROJECTS * ROW + PEEK + 6 + 2 * ROW - 3;
    // A composer with one line of text. The page is centered above it, so it stays put while a message grows.
    private static final int COMPOSER = 56;

    private record Hit(int x0, int y0, int x1, int y1, Runnable action) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }

    private final AgentUiAccess access;
    private final AgentChatScreen draft;
    private final Font font = Minecraft.getInstance().font;
    private final List<Hit> hits = new ArrayList<>();
    // The projects to import, in the choices' place while they are being chosen.
    private ProjectImport importing;
    // editing: the player is changing which mobs are theirs. listing: in a narrow chat, where it goes shows instead of who it is.
    private boolean editing, listing;
    // How far the list on the left and the mobs, which begin at gridX, are scrolled, and by how much a turn of the wheel moves the mobs.
    private int listScroll, gridScroll, gridStep, gridX, mouseX, mouseY;
    // The projects a new agent can go in, read once a second, as reading them copies the world's.
    private List<JsonObject> projects = List.of();
    private long readMs;
    // What the mouse is on: a mob's name, what a choice does, or why a project couldn't be imported.
    private String tooltip = "";

    DraftChoices(AgentUiAccess access, AgentChatScreen draft) {
        this.access = access;
        this.draft = draft;
    }

    /** Fills the empty chat between these bounds. Until something is picked there is no composer, so what doesn't fit goes on down to floor. covered: whether an open list is under the mouse. */
    void render(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int floor, boolean covered, int mouseX, int mouseY) {
        hits.clear();
        tooltip = "";
        gridX = Integer.MAX_VALUE;
        this.mouseX = covered ? -1 : mouseX;
        this.mouseY = covered ? -1 : mouseY;
        if (System.currentTimeMillis() - readMs >= 1_000) {
            readMs = System.currentTimeMillis();
            projects = AgentModels.projectChoices(access.projects());
        }
        int room = x1 - x0 - 16, bottom = draft.offered() ? Math.max(y1, floor) : y1;
        if (importing != null) {
            int width = Math.min(WIDEST, room);
            drawImport(g, x0 + (x1 - x0 - width) / 2, y0, width, bottom - y0);
        } else {
            boolean narrow = room < 300;
            listing &= narrow;
            int gap = room < 440 ? 16 : 28, side = narrow ? Math.min(room, 180) : Math.clamp(room * 3 / 10, 110, 140), agent = narrow ? room : Math.min(WIDEST, room - side - gap);
            int y = Math.max(y0, Math.min((y0 + floor - COMPOSER - PAGE) / 2, y1 - PAGE)), x = x0 + (x1 - x0 - (narrow ? draft.offered() || listing ? side : agent : side + gap + agent)) / 2;
            if (!narrow || draft.offered() || listing) places(g, x, y, side, bottom);
            else y = chosen(g, x, y, agent) + 6;
            if (!draft.offered() && !(narrow && listing)) agent(g, narrow ? x : x + side + gap, y, agent, Math.min(y1, y + PAGE), mouseX, mouseY);
        }
        // Last, as 1.21.1 draws it right away, where a list would cut it off.
        if (!tooltip.isEmpty()) g.setTooltipForNextFrame(font, font.split(Component.literal(tooltip), 170), mouseX, mouseY);
    }

    private JsonObject world() { return projects.stream().filter(project -> AgentModels.text(project, "kind").equals("world")).findFirst().orElse(null); }
    private List<JsonObject> others() { return projects.stream().filter(project -> !AgentModels.text(project, "kind").equals("world")).toList(); }

    /** Where the agent goes: this world, or one of the projects under Project agent. */
    private void places(GuiGraphicsExtractor g, int x, int y, int width, int bottom) {
        var world = world();
        boolean picked = !draft.offered(), worlds = picked && draft.worldDraft();
        if (world != null) {
            card(g, x, y, width, "World agent", -1, worlds, !picked, !picked ? () -> draft.selectProject(AgentModels.text(world, "id")) : worlds ? this::picked : draft::switchKind);
            y += CARD + 8;
        }
        if (!TooManyAgentsClientSettings.get().spawns(false)) return;
        // The project it is for, or was before it became a world agent. One it makes comes first.
        var settings = !picked ? new JsonObject() : worlds ? draft.otherKind() : draft.creationSettings();
        String made = AgentChatScreen.newProjectLabel(settings), chosen = AgentModels.text(settings, "projectId");
        var others = new ArrayList<>(others());
        if (!made.isEmpty()) {
            var project = new JsonObject();
            project.addProperty("id", chosen);
            project.addProperty("name", made);
            others.addFirst(project);
        }
        boolean current = picked && !worlds;
        int ink = others.stream().filter(project -> current && AgentModels.text(project, "id").equals(chosen)).mapToInt(DraftChoices::color).findFirst().orElse(0xFF6E7678);
        Runnable click = current ? this::picked : picked ? draft::switchKind : others.isEmpty() ? draft::chooseFolder : () -> draft.selectProject(AgentModels.text(others.getFirst(), "id"));
        card(g, x, y, width, "Project agent", ink, current, !picked, click);
        if (picked) draft.composer().place(g, draft.projectControl(), x, y, x + width, y + CARD, click);
        y += CARD + 11;
        // Offered until there is a project; after that it is in Mod settings.
        boolean imports = others.stream().allMatch(project -> AgentModels.text(project, "kind").equals("personal"));
        int shown = shown(others.size(), PROJECTS, bottom - y - (imports ? 3 : 2) * ROW - 6), text = worlds ? DIM : TEXT;
        listScroll = list(g, others.size(), x + 4, y, width - 8, shown, i -> {
            String id = AgentModels.text(others.get(i), "id");
            // The one it was for comes back as it was left.
            if (worlds && id.equals(chosen)) draft.switchKind(); else draft.selectProject(id);
        }, (i, line, lit) -> {
            var project = others.get(i);
            boolean on = current && AgentModels.text(project, "id").equals(chosen);
            if (on) {
                g.fill(x, line - 3, x + width, line + ROW - 3, 0x20FFFFFF);
                Draw.pattern(g, AgentSearchScreen.TICK, x + width - 14, line, 1, WHITE);
            }
            Draw.project(g, worlds && !lit ? color(project) & 0x80FFFFFF : color(project), x + 5, line + 1);
            g.text(font, Draw.ellipsis(font, AgentModels.text(project, "name"), width - 36), x + 17, line, on || lit ? WHITE : text, false);
        });
        y += shown + 6;
        // A long message in a small window takes the room of the last ones.
        if (y + ROW <= bottom) link(g, NEW, x + 5, y, width, text, draft::chooseFolder);
        if (imports && (y += ROW) + ROW <= bottom) link(g, "Import projects…", "Choose from recently updated git repositories on this computer", x + 5, y, width, text, () -> { listScroll = 0; importing = new ProjectImport(access, this::imported); });
        if ((y += ROW) + ROW <= bottom) link(g, CONTINUE, "Pick up a Claude, Codex or other agent session from this computer", x + 5, y, width, text, () -> InventoryAgents.searchSessions(draft));
    }

    /** Shows who the agent is again, once it is settled where it goes. */
    void picked() { listing = false; }

    /** In a narrow chat, where the agent goes in one line, which leads back to the choices. Gives where it ends. */
    private int chosen(GuiGraphicsExtractor g, int x, int y, int width) {
        boolean worlds = draft.worldDraft();
        var project = projects.stream().filter(each -> AgentModels.text(each, "id").equals(draft.projectId())).findFirst().orElse(new JsonObject());
        card(g, x, y, width, Draw.ellipsis(font, worlds ? "World agent" : draft.projectControl().label.get(), width - 46), worlds ? -1 : color(project), true, false, () -> listing = true);
        Draw.pattern(g, DOWN, x + width - 16, y + (CARD - 4) / 2, 1, WHITE);
        return y + CARD;
    }

    private static final String[] DOWN = {"#######", ".#####.", "..###..", "...#..."};

    /** A button for where the agent goes, with a square in this color, or for -1 the world's grass block. ready: before anything is picked, when none is dimmed. */
    private void card(GuiGraphicsExtractor g, int x, int y, int width, String label, int ink, boolean current, boolean ready, Runnable action) {
        boolean over = over(x, y, x + width, y + CARD);
        g.fill(x, y, x + width, y + CARD, current ? 0x20FFFFFF : over ? 0x18FFFFFF : 0x0CFFFFFF);
        g.outline(x, y, width, CARD, current ? WHITE : over ? 0xFFA0A0A0 : 0xFF5C6264);
        if (ink == -1) g.item(new ItemStack(Items.GRASS_BLOCK), x + 5, y + (CARD - 16) / 2);
        else g.fill(x + 9, y + (CARD - 8) / 2, x + 17, y + (CARD + 8) / 2, ink);
        g.text(font, Draw.ellipsis(font, label, width - 30), x + 26, y + (CARD - 8) / 2, current || ready || over ? WHITE : Composer.MUTED, false);
        hits.add(new Hit(x, y, x + width, y + CARD, action));
    }

    /** Who the agent is: its body, name and behaviors, and the mobs it can be instead. */
    private void agent(GuiGraphicsExtractor g, int x, int y, int width, int bottom, int lookX, int lookY) {
        boolean roomy = bottom - y >= 110;
        int line = roomy ? 16 : 12, tall = 3 * line + 6, wide = width >= 240 ? 62 : 44, text = x;
        var body = SpawnGhost.body(draft.creationSettings());
        if (width >= 190) {
            if (body != null) AgentPortraits.body(g, body, x, y, x + wide, y + tall, lookX, lookY);
            draft.composer().place(g, draft.composer().mob, x, y, x + wide, y + tall, () -> draft.composer().press(draft.composer().mob));
            text += wide + (width >= 240 ? 14 : 8);
        }
        draft.composer().page(g, text, y + 3, x + width, line, mouseX, mouseY);
        y += tall + (roomy ? 14 : 6);
        if (editing) {
            String done = "Done", title = yours(), note = "New agents get one at random";
            int from = x + font.width(title) + 8, to = x + width - font.width(done);
            g.text(font, Draw.ellipsis(font, title, to - 8 - x), x, y, WHITE, false);
            if (from + font.width(note) + 8 <= to) g.text(font, note, from, y, DIM, false);
            link(g, done, to, y, width, TEXT, this::back);
            y += 16;
        }
        mobs(g, x, y, width, bottom, body != null);
    }

    /** Whose mobs are being changed. */
    private String yours() {
        String provider = AgentModels.text(AgentModels.object(draft.creationSettings(), "provider"), "displayName");
        return TooManyAgentsClientSettings.get().mobsByProvider() && !provider.isBlank() ? "Mobs for " + provider : "Your mobs";
    }

    /** The player's mobs, ending with a pencil that offers every mob, to add or take out. */
    private void mobs(GuiGraphicsExtractor g, int x, int y, int width, int bottom, boolean dressed) {
        var mobs = editing ? draft.allMobs() : draft.mobs();
        var yours = editing ? Set.copyOf(draft.yours()) : Set.of();
        // As large as the sidebar's.
        float scale = InventoryAgents.faceScale() / InventoryAgents.panelScale();
        int size = (int) Math.ceil(FACE * scale), cell = size + 4, cells = mobs.size() + (editing ? 0 : 1), columns = Math.max(1, (width + 4) / cell), all = Math.ceilDiv(cells, columns) * cell, shown = Math.min(all, bottom - y);
        if (shown < cell || draft.allMobs().isEmpty()) return;
        gridX = x;
        gridStep = cell;
        gridScroll = Math.clamp(gridScroll, 0, all - shown);
        // Making a portrait takes a moment, so a list opened for the first time fills in over a few frames.
        int makes = 4;
        g.enableScissor(x - 2, y - 2, x + width + 2, y + shown - 2);
        for (int i = gridScroll / cell * columns; i < cells && i / columns * cell - gridScroll < shown; i++) {
            int left = x + i % columns * cell, top = y + i / columns * cell - gridScroll, right = left + size, low = top + size;
            boolean over = mouseY >= y - 2 && mouseY < y + shown - 2 && over(left - 2, top - 2, right + 2, low + 2);
            Runnable action;
            if (i == mobs.size()) {
                g.fill(left, top, right, low, over ? 0x40FFFFFF : 0x18FFFFFF);
                Draw.pattern(g, PENCIL, left + (size - 7) / 2, top + (size - 7) / 2, 1, over ? WHITE : Composer.MUTED);
                if (over) tooltip = "Choose your mobs";
                action = this::editMobs;
            } else {
                String mob = mobs.get(i);
                boolean current = !editing && mob.equals(draft.mob()), in = !editing || yours.contains(mob);
                g.pose().pushMatrix();
                Draw.translate(g, left, top);
                Draw.scale(g, scale);
                if (current && dressed && !toomanyagents.Variants.modded(mob)) AgentPortraits.render(g, mob, SpawnGhost.bodyVariants(), 0, 0, FACE);
                else if (AgentPortraits.made(mob) || makes-- > 0) AgentPortraits.render(g, mob, 0, 0, FACE);
                g.pose().popMatrix();
                if (!in) g.fill(left, top, right, low, over ? 0x30181E1A : 0x78181E1A);
                else if (editing) {
                    g.fill(right - 9, low - 8, right, low, 0xFF101214);
                    Draw.pattern(g, AgentSearchScreen.TICK, right - 8, low - 7, 1, WHITE);
                }
                if (current) g.outline(left - 2, top - 2, cell, cell, WHITE);
                else if (over && in) g.fill(left, top, right, low, 0x30FFFFFF);
                if (over) tooltip = Composer.mobLabel(mob);
                action = editing ? () -> draft.toggleYours(mob) : () -> draft.setMob(mob);
            }
            hits.add(new Hit(left - 2, Math.max(top, y) - 2, right + 2, Math.min(top + cell, y + shown) - 2, action));
        }
        g.disableScissor();
        bar(g, x + width + 5, y, shown - 4, all, gridScroll);
    }

    /** The git repositories to import as projects, each ticked or not. */
    private void drawImport(GuiGraphicsExtractor g, int x, int y0, int width, int height) {
        var choosing = importing;
        var note = font.split(Component.literal(choosing.note()), width);
        int fixed = LEAD + (note.isEmpty() ? 0 : note.size() * 10 + 6) + ROW + 6, shown = shown(choosing.repos().size(), choosing.repos().size(), height - fixed);
        int y = y0 + Math.max(0, (height - fixed - shown) / 2);
        g.text(font, "Import projects", x, y, WHITE, false);
        y += LEAD;
        listScroll = list(g, choosing.repos().size(), x, y, width, shown, i -> choosing.toggle(choosing.repos().get(i)), (i, line, lit) -> {
            var repo = choosing.repos().get(i);
            boolean ticked = choosing.ticked(repo);
            String failure = choosing.failure(repo), ago = failure.isEmpty() ? AgentModels.ago(repo.activeAt()) : "";
            int right = x + width - font.width(ago), ink = ticked || lit ? WHITE : TEXT;
            g.outline(x, line - 1, 9, 9, ink);
            if (ticked) Draw.pattern(g, AgentSearchScreen.TICK, x + 1, line, 1, WHITE);
            String name = Draw.ellipsis(font, repo.name(), (failure.isEmpty() ? right - x - 24 : width / 2 - 16));
            g.text(font, name, x + 15, line, ink, false);
            g.text(font, ago, right, line, DIM, false);
            // The folder it is in tells two of the same name apart, where there is room.
            var folder = Path.of(repo.path()).getParent();
            int at = x + 15 + font.width(name) + 8;
            String beside = !failure.isEmpty() ? failure : folder == null ? "" : ProjectScreen.home(folder.toString());
            if (right - 8 - at > 30) g.text(font, Draw.ellipsis(font, beside, right - 8 - at), at, line, failure.isEmpty() ? DIM : Composer.ERROR, false);
            if (lit) tooltip = failure;
        });
        y += shown + 6;
        for (var line : note) { g.text(font, line, x, y, TEXT, false); y += 10; }
        if (!note.isEmpty()) y += 6;
        int next = x;
        if (!choosing.action().isEmpty()) next += link(g, choosing.action(), next, y, width, TEXT, choosing::add);
        if (choosing.lookFailed()) next += link(g, "Try again", next, y, width, TEXT, choosing::look);
        link(g, "Back", next, y, width, TEXT, this::stopImporting);
    }

    void editMobs() { editing = true; gridScroll = 0; }

    /** Whether Esc leads back to the page: from importing, from choosing the player's mobs, or from where it goes in a narrow chat. */
    boolean busy() { return importing != null || editing || listing; }
    void back() {
        if (importing != null) stopImporting();
        else if (listing) listing = false;
        else { editing = false; gridScroll = 0; }
    }
    private void stopImporting() { importing = null; listScroll = 0; readMs = 0; }

    /** A single project imported is the one for this draft; of several, the player picks. */
    private void imported() {
        if (importing == null || !importing.done()) return;
        var ids = importing.imported();
        stopImporting();
        if (ids.size() == 1) draft.selectProject(ids.getFirst());
    }

    // --- lists

    private interface Line { void draw(int index, int y, boolean lit); }

    /** How much of a list shows: all of it, or as many rows as there is room for, up to most, and part of one more. */
    private static int shown(int count, int most, int room) {
        if (room < ROW) return 0;
        return count * ROW <= Math.min(most * ROW, room) ? count * ROW : Math.min(Math.clamp((room - PEEK) / ROW, 1, Math.max(1, most)) * ROW + PEEK, Math.max(ROW, room));
    }

    /** Rows that scroll when only some of them show. Gives how far they are scrolled. */
    private int list(GuiGraphicsExtractor g, int count, int x, int y, int width, int shown, IntConsumer pick, Line row) {
        int all = count * ROW, top = y - 3, bottom = top + shown;
        // Minecraft clips to whole GUI pixels, up or down by version, so the cut goes where there is one.
        float scale = InventoryAgents.panelScale();
        if (shown < all) while (Math.abs(bottom * scale - Math.round(bottom * scale)) > 0.01F) bottom--;
        shown = bottom - top;
        int scroll = Math.clamp(listScroll, 0, Math.max(0, all - shown));
        g.enableScissor(x - 4, top, x + width + 8, bottom);
        for (int i = scroll / ROW; i < count && i * ROW - scroll < shown; i++) {
            int index = i, line = y + i * ROW - scroll, from = Math.max(top, line - 3), to = Math.min(bottom, line - 3 + ROW);
            row.draw(i, line, area(g, x - 4, from, width + 8, to - from, () -> pick.accept(index)));
        }
        g.disableScissor();
        bar(g, x + width + 5, top, shown, all, scroll);
        return scroll;
    }

    /** Where in a list of this height the part that shows is. */
    private void bar(GuiGraphicsExtractor g, int x, int top, int shown, int all, int scroll) {
        if (all <= shown + 5) return;
        int thumb = Math.max(6, shown * shown / all), at = top + (shown - thumb) * scroll / (all - shown);
        g.fill(x, at, x + 1, Math.min(top + shown, at + thumb), 0x80FFFFFF);
    }

    /** What a click here does, or null. */
    Runnable at(double x, double y) {
        return hits.stream().filter(hit -> hit.contains(x, y)).map(Hit::action).findFirst().orElse(null);
    }

    void mouseScrolled(double x, double vertical) {
        int by = (int) Math.signum(vertical);
        if (x < gridX - 4) listScroll -= by * ROW; else gridScroll -= by * gridStep;
    }

    // --- places

    private boolean over(int x0, int y0, int x1, int y1) { return Composer.within(mouseX, mouseY, x0, y0, x1, y1); }

    static int color(JsonObject project) { return 0xFF000000 | ProjectColor.rgb(ProjectColor.of(project)); }

    /** A place that runs action when clicked; says whether the mouse is over it, which lights it. */
    private boolean area(GuiGraphicsExtractor g, int x, int y, int width, int height, Runnable action) {
        boolean over = over(x, y, x + width, y + height);
        if (over) g.fill(x, y, x + width, y + height, Composer.HOVER);
        hits.add(new Hit(x, y, x + width, y + height, action));
        return over;
    }

    /** Words alone that run action; gives the room they take in a line of them. */
    private int link(GuiGraphicsExtractor g, String label, int x, int y, int width, int ink, Runnable action) {
        String shown = Draw.ellipsis(font, label, width);
        g.text(font, shown, x, y, area(g, x - 4, y - 3, font.width(shown) + 8, ROW, action) ? WHITE : ink, false);
        return font.width(shown) + 16;
    }

    /** The same with a tooltip. */
    private void link(GuiGraphicsExtractor g, String label, String tip, int x, int y, int width, int ink, Runnable action) {
        if (over(x - 4, y - 3, x + 4 + font.width(Draw.ellipsis(font, label, width)), y - 3 + ROW)) tooltip = tip;
        link(g, label, x, y, width, ink, action);
    }
}
