package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import toomanyagents.screens.ScreenChoices;

/**
 * Visualization cards in the chat. Each names the screen it would show on, and its arrow lists the few best screens
 * with what they show now, so the player always chooses where it goes.
 */
final class VisualCards {
    private static final int LIMIT = 5, BUTTON = 16, ARROW = 14, MENU_ROW = 22, MENU_WIDTH = 236;
    private static final int GOLD = 0xFFE2D4A7, TEXT = 0xFFE6E8EB, DIM = 0xFF9AA0A9, FAINT = 0xFF6B717B;

    interface PagePath { CompletableFuture<JsonObject> resolve(String source); }

    private final Supplier<Font> font;
    private final Supplier<String> agentId, threadId;
    private final PagePath pages;
    private final Consumer<String> feedback;
    private List<ScreenChoices.Choice> choices = List.of();
    private long fetchedAt;
    private boolean fetching, fetched;
    /** Where each visualization was last shown, by its source. */
    private final Map<String, ScreenChoices.Choice> shown = new HashMap<>();
    private record Hit(ChatMarkdown.Panel panel, int x0, int y0, int x1, int y1, boolean arrow) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }
    private final List<Hit> hits = new ArrayList<>();
    /** The arrow whose list is open, and where that list was last drawn. */
    private Hit menu;
    private int[] menuBounds;

    VisualCards(Supplier<Font> font, Supplier<String> agentId, Supplier<String> threadId, PagePath pages, Consumer<String> feedback) {
        this.font = font; this.agentId = agentId; this.threadId = threadId; this.pages = pages; this.feedback = feedback;
    }

    /** Called before the cards are drawn each frame. */
    void beginFrame() {
        hits.clear();
        if (!fetching && System.currentTimeMillis() - fetchedAt > 2000) refresh();
    }

    private void refresh() {
        fetching = true;
        ScreenChoices.list(agentId.get(), threadId.get(), LIMIT).whenComplete((list, failure) -> Minecraft.getInstance().execute(() -> {
            fetching = false;
            fetched = true;
            fetchedAt = System.currentTimeMillis();
            if (failure == null) choices = list;
        }));
    }

    /** The screen the button names: where it was last shown if that screen is still offered, else the best one. */
    private ScreenChoices.Choice target(ChatMarkdown.Panel panel) {
        var last = shown.get(panel.source);
        if (last != null) for (var choice : choices) if (choice.id().equals(last.id())) return choice;
        return choices.isEmpty() ? null : choices.getFirst();
    }

    String label(ChatMarkdown.Panel panel) {
        var target = target(panel);
        if (target == null) return fetched ? "No screens" : "Finding screens…";
        var last = shown.get(panel.source);
        return (last != null && last.id().equals(target.id()) ? "Showing on " : "Show on ") + target.name();
    }

    void renderCard(GuiGraphics graphics, ChatMarkdown.Panel panel, int x, int y, int bottom, int mouseX, int mouseY) {
        var font = this.font.get();
        graphics.fill(x, y + 2, x + panel.width, bottom - 2, AgentCard.background());
        graphics.fill(x, y + 2, x + 2, bottom - 2, GOLD);
        String label = label(panel);
        boolean enabled = target(panel) != null;
        int by = (y + bottom) / 2 - BUTTON / 2, right = x + panel.width - 6;
        int arrowX = right - ARROW, mainX = arrowX - font.width(label) - 12;
        var main = new Hit(panel, mainX, by, arrowX, by + BUTTON, false);
        var arrow = new Hit(panel, arrowX, by, right, by + BUTTON, true);
        button(graphics, main, enabled && main.contains(mouseX, mouseY) && menu == null);
        button(graphics, arrow, arrow.contains(mouseX, mouseY) || menu != null && menu.panel == panel);
        graphics.fill(arrowX, by + 3, arrowX + 1, by + BUTTON - 3, 0xFF3A3F47);
        graphics.drawString(font, label, mainX + 6, by + 4, enabled ? TEXT : DIM, false);
        chevron(graphics, arrowX + ARROW / 2, by + BUTTON / 2 - 1);
        hits.add(main);
        hits.add(arrow);
    }

    /** A small downward chevron centred on x; the font's ▾ is too small to read. */
    private static void chevron(GuiGraphics graphics, int x, int y) {
        for (int row = 0; row < 3; row++) graphics.fill(x - 3 + row, y + row, x + 4 - row, y + row + 1, TEXT);
    }

    private static void button(GuiGraphics graphics, Hit hit, boolean hovered) {
        graphics.fill(hit.x0, hit.y0, hit.x1, hit.y1, hovered ? 0xFF2E333B : 0xFF22262C);
    }

    /** The open list, drawn over the transcript within top and bottom. */
    void renderMenu(GuiGraphics graphics, int top, int bottom, int mouseX, int mouseY) {
        var font = this.font.get();
        if (menu == null) return;
        var rows = choices;
        int height = Math.max(1, rows.size()) * MENU_ROW + 4;
        int x = Math.max(4, menu.x1 - MENU_WIDTH), y = menu.y1 + 2;
        if (y + height > bottom) y = Math.max(top, menu.y0 - 2 - height);
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 400);
        graphics.fill(x - 1, y - 1, x + MENU_WIDTH + 1, y + height + 1, 0xFF3A3F47);
        graphics.fill(x, y, x + MENU_WIDTH, y + height, 0xFF15171B);
        if (rows.isEmpty())
            graphics.drawString(font, fetched ? "No screens in this world" : "Finding screens…", x + 8, y + 8, DIM, false);
        var last = shown.get(menu.panel.source);
        for (int i = 0; i < rows.size(); i++) {
            var choice = rows.get(i);
            int ry = y + 2 + i * MENU_ROW;
            if (mouseX >= x && mouseX < x + MENU_WIDTH && mouseY >= ry && mouseY < ry + MENU_ROW)
                graphics.fill(x + 1, ry, x + MENU_WIDTH - 1, ry + MENU_ROW, 0xFF24272D);
            String tag = choice.station() ? "station" : choice.opened() ? "opened by agent" : "";
            String distance = choice.distance() == null ? "elsewhere" : choice.distance() + " m";
            int nameWidth = MENU_WIDTH - 16 - font.width(distance) - 8;
            graphics.drawString(font, AgentCard.ellipsis(font, choice.name(), nameWidth), x + 8, ry + 2, TEXT, false);
            graphics.drawString(font, distance, x + MENU_WIDTH - 8 - font.width(distance), ry + 2, FAINT, false);
            String detail = (last != null && last.id().equals(choice.id()) ? "Showing this - " : "") + choice.showing() + (tag.isEmpty() ? "" : " - " + tag);
            graphics.drawString(font, AgentCard.ellipsis(font, detail, MENU_WIDTH - 16), x + 8, ry + 12, choice.station() ? GOLD : DIM, false);
        }
        graphics.pose().popPose();
        menuBounds = new int[] {x, y, x + MENU_WIDTH, y + height};
    }

    /** Whether the open list is over this point, hiding what lies beneath it. */
    boolean covers(double x, double y) {
        var bounds = menuBounds;
        return menu != null && bounds != null && x >= bounds[0] && x < bounds[2] && y >= bounds[1] && y < bounds[3];
    }

    boolean mouseClicked(double mouseX, double mouseY) {
        if (menu != null) {
            var open = menu;
            menu = null;
            var bounds = menuBounds;
            if (bounds != null && mouseX >= bounds[0] && mouseX < bounds[2] && mouseY >= bounds[1] && mouseY < bounds[3]) {
                int row = (int) ((mouseY - bounds[1] - 2) / MENU_ROW);
                var rows = choices;
                if (row >= 0 && row < rows.size()) show(open.panel, rows.get(row));
                return true;
            }
            for (var hit : hits) if (hit.contains(mouseX, mouseY) && hit.arrow && hit.panel == open.panel) return true;
        }
        for (var hit : hits) {
            if (!hit.contains(mouseX, mouseY)) continue;
            if (hit.arrow) { menu = hit; refresh(); }
            else {
                var target = target(hit.panel);
                if (target != null) show(hit.panel, target);
            }
            return true;
        }
        return false;
    }

    private void show(ChatMarkdown.Panel panel, ScreenChoices.Choice choice) {
        CompletableFuture<Path> file;
        if (panel.visual.equals("fence")) {
            try { file = CompletableFuture.completedFuture(ScreenChoices.save(panel.source)); }
            catch (java.io.IOException failure) { file = CompletableFuture.failedFuture(failure); }
        } else file = pages.resolve(panel.source).thenApply(json -> {
            var path = Path.of(AgentModels.text(json, "path"));
            if (!java.nio.file.Files.isRegularFile(path)) throw new IllegalStateException(path.getFileName() + " wasn't found.");
            return path;
        });
        feedback.accept("Showing on " + choice.name() + "…");
        file.thenCompose(path -> ScreenChoices.show(choice.id(), path)).whenComplete((ignored, failure) -> Minecraft.getInstance().execute(() -> {
            if (failure != null) { feedback.accept("Could not show the visualization: " + AgentModels.error(failure)); return; }
            shown.put(panel.source, choice);
            feedback.accept("Showing on " + choice.name());
            refresh();
        }));
    }
}
