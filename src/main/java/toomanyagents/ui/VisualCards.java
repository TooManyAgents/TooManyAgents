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
 * Visualization cards in the chat. One button lists the few nearest screens with what they show now, so the player
 * always chooses where it goes.
 */
final class VisualCards {
    private static final int LIMIT = 5, BUTTON = 14, MENU_ROW = 22, MENU_WIDTH = 236;

    interface PagePath { CompletableFuture<JsonObject> resolve(String source); }

    private final Supplier<Font> font;
    private final Supplier<String> agentId, threadId;
    private final PagePath pages;
    private final Consumer<String> note, fail;
    private List<ScreenChoices.Choice> choices = List.of();
    private long fetchedAt;
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private boolean fetching, fetched, listFailed;
    /** Where each visualization was last shown, by its source. */
    private final Map<String, ScreenChoices.Choice> shown = new HashMap<>();
    private record Hit(ChatMarkdown.Panel panel, int x0, int y0, int x1, int y1) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }
    private final List<Hit> hits = new ArrayList<>();
    /** The button whose list is open, and where that list was last drawn. */
    private Hit menu;
    private int[] menuBounds;

    VisualCards(Supplier<Font> font, Supplier<String> agentId, Supplier<String> threadId, PagePath pages, Consumer<String> note, Consumer<String> fail) {
        this.font = font; this.agentId = agentId; this.threadId = threadId; this.pages = pages; this.note = note; this.fail = fail;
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
            // The open list says so; it is asked again in a moment.
            else if (!listFailed) LOG.warn("Could not list nearby screens", failure);
            listFailed = failure != null;
        }));
    }

    private String label(ChatMarkdown.Panel panel) {
        var last = shown.get(panel.source);
        return last == null ? "Show on screen" : "Showing on " + last.name();
    }

    void renderCard(GuiGraphics graphics, ChatMarkdown.Panel panel, int x, int y, int bottom, int mouseX, int mouseY) {
        var font = this.font.get();
        Composer.panel(graphics, x, y + 2, x + panel.width, bottom - 2, Composer.EDGE);
        String label = label(panel);
        int by = (y + bottom) / 2 - BUTTON / 2 - 1, right = x + panel.width - 5;
        var button = new Hit(panel, right - font.width(label) - 18, by, right, by + BUTTON);
        if (button.contains(mouseX, mouseY) || menu != null && menu.panel == panel) graphics.fill(button.x0, button.y0, button.x1, button.y1, 0x70000000);
        graphics.drawString(font, label, button.x0 + 5, by + 3, Composer.WHITE, false);
        chevron(graphics, right - 7, by + BUTTON / 2 - 1);
        hits.add(button);
    }

    /** A small downward chevron centred on x; the font's ▾ is too small to read. */
    private static void chevron(GuiGraphics graphics, int x, int y) {
        for (int row = 0; row < 3; row++) graphics.fill(x - 2 + row, y + row, x + 3 - row, y + row + 1, Composer.MUTED);
    }

    /** The open list, drawn over the transcript within top and bottom. */
    void renderMenu(GuiGraphics graphics, int top, int bottom, int mouseX, int mouseY) {
        var font = this.font.get();
        if (menu == null) return;
        var rows = choices;
        int height = Composer.ROW + Math.max(1, rows.size()) * MENU_ROW + 6;
        int x = Math.max(4, menu.x1 - MENU_WIDTH), y = menu.y1 + 1;
        if (y + height > bottom) y = Math.max(top, menu.y0 - 1 - height);
        int x1 = x + MENU_WIDTH;
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 400);
        graphics.fill(x, y, x1, y + height, 0xFF101010);
        Composer.panel(graphics, x, y, x1, y + height, Composer.EDGE);
        graphics.drawString(font, "Nearby screens", x + 6, y + 5, Composer.MUTED, false);
        int listY = y + 3 + Composer.ROW;
        if (rows.isEmpty())
            graphics.drawString(font, !fetched ? "Finding screens…" : listFailed ? "Could not find screens." : "You have no screens nearby", x + 6, listY + 2, Composer.DIM, false);
        var last = shown.get(menu.panel.source);
        for (int i = 0; i < rows.size(); i++) {
            var choice = rows.get(i);
            int ry = listY + i * MENU_ROW;
            if (Composer.within(mouseX, mouseY, x + 2, ry, x1 - 2, ry + MENU_ROW)) graphics.fill(x + 2, ry, x1 - 2, ry + MENU_ROW, Composer.HOVER);
            boolean current = last != null && last.id().equals(choice.id());
            String distance = choice.distance() == null ? "elsewhere" : choice.distance() + " m";
            int end = x1 - 6, distanceX = end - (current ? font.width("✔") + 6 : 0) - font.width(distance);
            graphics.drawString(font, Draw.ellipsis(font, choice.name(), distanceX - x - 14), x + 6, ry + 2, Composer.WHITE, false);
            graphics.drawString(font, distance, distanceX, ry + 2, Composer.DIM, false);
            if (current) graphics.drawString(font, "✔", end - font.width("✔"), ry + 2, Composer.WHITE, false);
            String tag = choice.station() ? " - station" : choice.opened() ? " - opened by agent" : "";
            graphics.drawString(font, Draw.ellipsis(font, choice.showing() + tag, MENU_WIDTH - 12), x + 6, ry + 12, Composer.MUTED, false);
        }
        graphics.pose().popPose();
        menuBounds = new int[] {x, y, x1, y + height, listY};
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
                int row = (int) Math.floor((mouseY - bounds[4]) / MENU_ROW);
                var rows = choices;
                if (row >= 0 && row < rows.size()) show(open.panel, rows.get(row));
                return true;
            }
            if (open.contains(mouseX, mouseY)) return true;
        }
        for (var hit : hits) {
            if (!hit.contains(mouseX, mouseY)) continue;
            menu = hit;
            refresh();
            return true;
        }
        return false;
    }

    private void show(ChatMarkdown.Panel panel, ScreenChoices.Choice choice) {
        CompletableFuture<Path> file;
        if (panel.visual.equals("fence")) {
            try { file = CompletableFuture.completedFuture(ScreenChoices.save(panel.source)); }
            catch (java.io.IOException failure) {
                LOG.warn("Could not save a visualization", failure);
                file = CompletableFuture.failedFuture(new Errors.Told("Could not save the visualization."));
            }
        } else file = pages.resolve(panel.source).thenApply(json -> {
            var path = Path.of(AgentModels.text(json, "path"));
            if (!java.nio.file.Files.isRegularFile(path)) throw new java.util.concurrent.CompletionException(new Errors.Told("The visualization's file is missing."));
            return path;
        });
        note.accept("Showing on " + choice.name() + "…");
        file.thenCompose(path -> ScreenChoices.show(choice.id(), path)).whenComplete((ignored, failure) -> Minecraft.getInstance().execute(() -> {
            // Each reason says what failed: the screen, the page, or BB.
            if (failure != null) { fail.accept(reason(failure)); return; }
            shown.put(panel.source, choice);
            note.accept("Showing on " + choice.name());
            refresh();
        }));
    }

    private static String reason(Throwable failure) {
        if (!(Errors.cause(failure) instanceof Errors.Told)) LOG.warn("Could not show a visualization", failure);
        return Errors.reasonOr(failure, "Could not show the visualization.");
    }
}
