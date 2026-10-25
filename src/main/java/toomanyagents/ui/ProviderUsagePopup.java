package toomanyagents.ui;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Account limits share one percent-used scale; opening this never starts an agent turn. */
final class ProviderUsagePopup {
    private static final int WHITE = Composer.WHITE, SOFT = Composer.SOFT, MUTED = Composer.MUTED, DIM = Composer.DIM, ROW = Composer.ROW;
    // Each limit: its label and percent, a bar, then when it resets.
    private static final int WINDOW = ROW + 5 + ROW + 2;
    private final AgentUiAccess access;
    private JsonObject report;
    private boolean open, pinned, fetching, dismissed;
    private long requestedAt;
    // Laid out at the panels' text size; scale converts the sidebar's coordinates to it.
    private float scale = 1;
    private int x, y, width, height, scroll, contentHeight;

    ProviderUsagePopup(AgentUiAccess access) { this.access = access; }

    void toggle() { pinned = !pinned; open = pinned; dismissed = !pinned; }
    void close() { pinned = false; open = false; dismissed = true; }
    boolean visible() { return open; }
    boolean contains(double mx, double my) { return open && inside(mx / scale, my / scale); }
    private boolean inside(double px, double py) { return px >= x && px < x + width && py >= y && py < y + height; }
    boolean scroll(double mx, double my, double amount) {
        if (!contains(mx, my)) return false;
        scroll = Math.clamp(scroll - (int) Math.round(amount * ROW * 2), 0, Math.max(0, contentHeight - height));
        return true;
    }

    /** Rises from just above the sidebar's footer, its text at scale like the chat's lists. */
    void render(GuiGraphics g, Font font, float scale, int sidebarWidth, int sidebarHeight, int mouseX, int mouseY, boolean hover) {
        this.scale = scale;
        double mx = mouseX / scale, my = mouseY / scale;
        int bottom = (int) ((sidebarHeight - 22) / scale);
        if (!hover) dismissed = false;
        boolean bridge = open && mx >= x && mx < x + width && my >= y + height && my < sidebarHeight / scale;
        open = pinned || !dismissed && hover || open && inside(mx, my) || bridge;
        if (!open) return;
        long now = System.currentTimeMillis();
        if (!fetching && now - requestedAt >= 60_000) {
            requestedAt = now;
            fetching = true;
            access.usage().whenComplete((value, failure) -> Minecraft.getInstance().execute(() -> {
                report = failure == null ? value : new JsonObject();
                fetching = false;
            }));
        }
        contentHeight = 3 + ROW + 4 + 3;
        if (providers().isEmpty()) contentHeight += ROW;
        else for (var entry : providers()) {
            int count = AgentModels.array(entry.getValue().getAsJsonObject(), "windows").size();
            contentHeight += ROW + (count == 0 ? ROW : count * WINDOW) + 4;
        }
        x = 4;
        width = Math.max(100, (int) (sidebarWidth / scale) - 8);
        height = Math.min(contentHeight, Math.max(40, bottom - 8));
        y = bottom - height;
        scroll = Math.clamp(scroll, 0, Math.max(0, contentHeight - height));
        int x1 = x + width, y1 = y + height;
        g.pose().pushPose();
        g.pose().translate(0, 0, 500);
        g.pose().scale(scale, scale, 1);
        // Over the agents' own text, the list needs a darker ground to read.
        g.fill(x, y, x1, y1, 0xFF101010);
        Composer.panel(g, x, y, x1, y1, Composer.EDGE);
        g.enableScissor(Math.round(x * scale), Math.round((y + 1) * scale), Math.round(x1 * scale), Math.round((y1 - 1) * scale));
        int left = x + 6, right = x1 - 6, rowY = y + 3 - scroll;
        g.drawString(font, "Usage", left, rowY + 2, MUTED, false);
        String unit = "% used";
        g.drawString(font, unit, right - font.width(unit), rowY + 2, DIM, false);
        rowY += ROW + 1;
        g.fill(x + 4, rowY, x1 - 4, rowY + 1, 0x20FFFFFF);
        rowY += 3;
        if (providers().isEmpty()) {
            g.drawString(font, fetching ? "Loading..." : "Usage unavailable", left, rowY + 2, DIM, false);
        } else for (var entry : providers()) {
            JsonObject provider = entry.getValue().getAsJsonObject();
            String id = entry.getKey();
            ProviderIcon.render(g, id, left, rowY + 2);
            g.drawString(font, id, left + 13, rowY + 2, WHITE, false);
            rowY += ROW;
            int at = left + 13;
            var windows = AgentModels.array(provider, "windows");
            if (windows.isEmpty()) {
                String message = AgentModels.text(provider, "message");
                g.drawString(font, font.plainSubstrByWidth(message.isBlank() ? "Usage unavailable" : message, right - at), at, rowY + 2, DIM, false);
                rowY += ROW;
            }
            for (var limit : windows) {
                JsonObject window = limit.getAsJsonObject();
                boolean known = window.has("usedPercent") && !window.get("usedPercent").isJsonNull();
                double used = known ? window.get("usedPercent").getAsDouble() : 0;
                known &= Double.isFinite(used);
                boolean high = known && used >= 90;
                String percent = known ? Math.round(used) + "%" : "-";
                int labelWidth = right - at - font.width(percent) - 6;
                g.drawString(font, font.plainSubstrByWidth(AgentModels.text(window, "label"), labelWidth), at, rowY + 2, SOFT, false);
                g.drawString(font, percent, right - font.width(percent), rowY + 2, high ? WHITE : MUTED, false);
                int barY = rowY + ROW + 1;
                g.fill(at, barY, right, barY + 2, 0x20FFFFFF);
                if (known) g.fill(at, barY, at + (int) Math.round((right - at) * Math.clamp(used, 0, 100) / 100), barY + 2, high ? WHITE : MUTED);
                g.drawString(font, font.plainSubstrByWidth(reset(window, now), right - at), at, barY + 4 + 2, DIM, false);
                rowY += WINDOW;
            }
            rowY += 4;
        }
        g.disableScissor();
        if (contentHeight > height) {
            // A thin bar shows where the visible part sits, as in the chat's lists.
            int track = height - 6, thumb = Math.max(6, track * height / contentHeight);
            int top = y + 3 + (track - thumb) * scroll / (contentHeight - height);
            g.fill(x1 - 3, top, x1 - 2, top + thumb, 0x80FFFFFF);
        }
        g.pose().popPose();
    }

    private java.util.Set<java.util.Map.Entry<String, com.google.gson.JsonElement>> providers() {
        return report==null?java.util.Set.of():report.entrySet();
    }

    private static String reset(JsonObject window, long now) {
        String reset = AgentModels.text(window,"resetsAt");
        if(reset.isBlank())return "Reset time unavailable";
        long resetTime;
        try { resetTime=java.time.Instant.parse(reset).toEpochMilli(); }
        catch(java.time.format.DateTimeParseException ignored){return reset;}
        long minutes=Math.max(0,(resetTime-now+59_999)/60_000);
        if (minutes == 0) return "Reset due";
        if (minutes < 60) return "Resets in " + minutes + "m";
        if (minutes < 1440) return "Resets in " + minutes / 60 + "h " + minutes % 60 + "m";
        return "Resets in " + minutes / 1440 + "d " + minutes % 1440 / 60 + "h";
    }
}
