package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Account limits share one percent-used scale; opening this never starts an agent turn. Each BB machine has its own
 * accounts. Each provider loads on its own, so a slow or failing one doesn't hold up the rest.
 */
final class ProviderUsagePopup {
    private static final int WHITE = Composer.WHITE, SOFT = Composer.SOFT, MUTED = Composer.MUTED, DIM = Composer.DIM, ROW = Composer.ROW;
    // Each limit: its label and percent, a bar, then when it resets.
    private static final int WINDOW = ROW + 5 + ROW + 2;
    private final AgentUiAccess access;
    // By machine, then provider. A provider without limits on that machine has no entry.
    private final Map<String, Map<String, JsonObject>> reports = new HashMap<>();
    // By machine and provider, as "host/provider".
    private final Map<String, Long> requestedAt = new HashMap<>();
    private final java.util.Set<String> fetching = new java.util.HashSet<>();
    private JsonArray machines = new JsonArray(), catalog = new JsonArray();
    private long machinesAt;
    // Whether the machines and catalog have answered once, so an empty list means none rather than not yet.
    private boolean listed;
    // The machine shown, this computer when blank, and where each machine's tab was drawn.
    private String host = "";
    private record Tab(int x0, int x1, String id) {}
    private final List<Tab> tabs = new ArrayList<>();
    private boolean open;
    // Laid out at the panels' text size; scale converts the sidebar's coordinates to it.
    private float scale = 1;
    private int x, y, width, height, scroll, contentHeight;

    ProviderUsagePopup(AgentUiAccess access) { this.access = access; }

    void close() { open = false; }
    void toggle() { open = !open; }
    boolean visible() { return open; }
    boolean contains(double mx, double my) { return open && inside(mx / scale, my / scale); }
    private boolean inside(double px, double py) { return px >= x && px < x + width && py >= y && py < y + height; }
    /** A click on the popup, which a machine's tab chooses. */
    boolean click(double mx, double my) {
        if (!contains(mx, my)) return false;
        for (var tab : tabs)
            if (mx / scale >= tab.x0 && mx / scale < tab.x1 && my / scale < y + 3 + ROW) { host = tab.id; scroll = 0; }
        return true;
    }
    boolean scroll(double mx, double my, double amount) {
        if (!contains(mx, my)) return false;
        scroll = Math.clamp(scroll - (int) Math.round(amount * ROW * 2), 0, Math.max(0, contentHeight - height));
        return true;
    }

    /** Rises from just above the sidebar's footer, its text at scale like the chat's lists, until clicked away. */
    void render(GuiGraphicsExtractor g, Font font, float scale, int sidebarWidth, int sidebarHeight, int mouseX, int mouseY) {
        this.scale = scale;
        int bottom = (int) ((sidebarHeight - 22) / scale);
        if (!open) return;
        long now = System.currentTimeMillis();
        if (now - machinesAt >= 60_000) {
            machinesAt = now;
            access.machines().whenComplete((value, failure) -> Minecraft.getInstance().execute(() -> {
                if (failure == null) machines = AgentModels.array(value, "machines");
            }));
            access.catalog().whenComplete((value, failure) -> Minecraft.getInstance().execute(() -> {
                if (failure == null) catalog = AgentModels.array(value, "providers");
                listed = true;
            }));
        }
        JsonObject machine = machine();
        boolean offline = machines.size() > 0 && !AgentModels.flag(machine, "connected");
        if (!offline) for (String id : providerIds()) {
            String requested = host, key = host + "/" + id;
            if (fetching.contains(key) || now - requestedAt.getOrDefault(key, 0L) < 60_000) continue;
            requestedAt.put(key, now);
            fetching.add(key);
            access.usage(requested, id).whenComplete((value, failure) -> Minecraft.getInstance().execute(() -> {
                fetching.remove(key);
                var shown = reports.computeIfAbsent(requested, unused -> new HashMap<>());
                var report = failure == null && value.get(id) instanceof JsonObject found ? found : null;
                if (report != null) shown.put(id, report);
                else if (failure != null) {
                    var message = new JsonObject();
                    message.addProperty("message", "Could not load usage");
                    shown.put(id, message);
                }
                else shown.remove(id);
            }));
        }
        boolean loading = !offline && providerIds().stream().anyMatch(id -> fetching.contains(host + "/" + id));
        x = 4;
        width = Math.max(100, (int) (sidebarWidth / scale) - 8);
        // Limits and notes sit under the provider's name, past its icon.
        int textWidth = width - 12 - 13;
        contentHeight = 3 + ROW + 4 + 3;
        if (offline || providers().isEmpty()) contentHeight += ROW;
        else {
            for (var entry : providers()) {
                var windows = AgentModels.array(entry.getValue(), "windows");
                int count = windows.size();
                contentHeight += ROW + (count == 0 ? note(font, entry, textWidth).size() * ROW : count * WINDOW + (int) labels(windows).stream().filter(label -> label.heading() != null).count() * ROW) + 4;
            }
            if (loading) contentHeight += ROW;
        }
        height = Math.min(contentHeight, Math.max(40, bottom - 8));
        y = bottom - height;
        scroll = Math.clamp(scroll, 0, Math.max(0, contentHeight - height));
        int x1 = x + width, y1 = y + height;
        g.pose().pushMatrix();
        Draw.lift(g, 500);
        Draw.scale(g, scale);
        // Over the agents' own text, the list needs a darker ground to read.
        g.fill(x, y, x1, y1, 0xFF101010);
        Composer.panel(g, x, y, x1, y1, Composer.EDGE);
        //? if >=1.21.6 {
        g.enableScissor(x, y + 1, x1, y1 - 1);
        //?} else
        //g.enableScissor(Math.round(x * scale), Math.round((y + 1) * scale), Math.round(x1 * scale), Math.round((y1 - 1) * scale));
        int left = x + 6, right = x1 - 6, rowY = y + 3 - scroll;
        String unit = "% used";
        tabs.clear();
        if (machines.size() <= 1) g.text(font, "Usage", left, rowY + 2, MUTED, false);
        else {
            // One tab per machine, the shown one bright; names are cut short only when they don't all fit beside the unit.
            int at = left, room = right - font.width(unit) - 8 - left, natural = 0;
            for (var item : machines) natural += font.width(tabName(item.getAsJsonObject())) + 8;
            int share = natural <= room ? Integer.MAX_VALUE : Math.max(12, room / machines.size() - 8);
            for (var item : machines) {
                var row = item.getAsJsonObject();
                String id = AgentModels.flag(row, "local") ? "" : AgentModels.text(row, "id");
                String name = font.plainSubstrByWidth(tabName(row), share);
                boolean shown = id.equals(host);
                g.text(font, name, at, rowY + 2, shown ? WHITE : AgentModels.flag(row, "connected") ? MUTED : DIM, false);
                if (shown) g.fill(at, rowY + ROW - 1, at + font.width(name), rowY + ROW, WHITE);
                tabs.add(new Tab(at - 3, at + font.width(name) + 4, id));
                at += font.width(name) + 8;
            }
        }
        g.text(font, unit, right - font.width(unit), rowY + 2, DIM, false);
        rowY += ROW + 1;
        g.fill(x + 4, rowY, x1 - 4, rowY + 1, 0x20FFFFFF);
        rowY += 3;
        if (offline) {
            g.text(font, machine.has("lastSeenAt") && machine.get("lastSeenAt").isJsonPrimitive() ? "Disconnected, " + AgentModels.lastSeen(machine) : "Disconnected", left, rowY + 2, DIM, false);
        } else if (providers().isEmpty()) {
            g.text(font, loading || !listed ? "Loading…" : "Usage unavailable", left, rowY + 2, DIM, false);
        } else for (var entry : providers()) {
            JsonObject provider = entry.getValue();
            String id = entry.getKey();
            ProviderIcon.render(g, id, left, rowY + 2);
            g.text(font, providerName(id), left + 13, rowY + 2, WHITE, false);
            rowY += ROW;
            int at = left + 13;
            var windows = AgentModels.array(provider, "windows");
            if (windows.isEmpty()) for (var line : note(font, entry, textWidth)) {
                g.text(font, line, at, rowY + 2, DIM, false);
                rowY += ROW;
            }
            var labels = labels(windows);
            for (int i = 0; i < windows.size(); i++) {
                JsonObject window = windows.get(i).getAsJsonObject();
                Label label = labels.get(i);
                if (label.heading() != null) {
                    g.text(font, font.plainSubstrByWidth(label.heading(), right - at), at, rowY + 2, MUTED, false);
                    rowY += ROW;
                }
                boolean known = window.has("usedPercent") && !window.get("usedPercent").isJsonNull();
                double used = known ? window.get("usedPercent").getAsDouble() : 0;
                known &= Double.isFinite(used);
                boolean high = known && used >= 90;
                String percent = known ? Math.round(used) + "%" : "-";
                int labelWidth = right - at - font.width(percent) - 6;
                g.text(font, font.plainSubstrByWidth(label.name(), labelWidth), at, rowY + 2, SOFT, false);
                g.text(font, percent, right - font.width(percent), rowY + 2, high ? WHITE : MUTED, false);
                int barY = rowY + ROW + 1;
                g.fill(at, barY, right, barY + 2, 0x20FFFFFF);
                if (known) g.fill(at, barY, at + (int) Math.round((right - at) * Math.clamp(used, 0, 100) / 100), barY + 2, high ? WHITE : MUTED);
                g.text(font, font.plainSubstrByWidth(reset(window, now), right - at), at, barY + 4 + 2, DIM, false);
                rowY += WINDOW;
            }
            rowY += 4;
        }
        if (!offline && loading && !providers().isEmpty()) g.text(font, "Loading…", left, rowY + 2, DIM, false);
        g.disableScissor();
        if (contentHeight > height) {
            // A thin bar shows where the visible part sits, as in the chat's lists.
            int track = height - 6, thumb = Math.max(6, track * height / contentHeight);
            int top = y + 3 + (track - thumb) * scroll / (contentHeight - height);
            g.fill(x1 - 3, top, x1 - 2, top + thumb, 0x80FFFFFF);
        }
        g.pose().popMatrix();
    }

    /** The providers set up on the shown machine, or BB's available ones until the machines load. */
    private List<String> providerIds() {
        var ids = new ArrayList<String>();
        if (!machines.isEmpty()) for (var id : AgentModels.array(machine(), "providers")) ids.add(id.getAsString());
        else for (var item : catalog)
            if (AgentModels.flag(item.getAsJsonObject(), "available")) ids.add(AgentModels.text(item.getAsJsonObject(), "id"));
        return ids;
    }

    /** The shown machine's limits that have loaded, in its providers' order. */
    private List<Map.Entry<String, JsonObject>> providers() {
        var shown = reports.getOrDefault(host, Map.of());
        return providerIds().stream().filter(shown::containsKey).map(id -> Map.entry(id, shown.get(id))).toList();
    }

    /** Why a provider shows no limits, wrapped: a sign-in shows the provider's own hint for it. */
    private List<net.minecraft.util.FormattedCharSequence> note(Font font, Map.Entry<String, JsonObject> entry, int width) {
        String message = AgentModels.text(entry.getValue(), "message");
        if (message.isBlank() && AgentModels.text(entry.getValue(), "status").equals("unauthenticated")) {
            message = "Not signed in";
            for (var item : catalog)
                if (AgentModels.text(item.getAsJsonObject(), "id").equals(entry.getKey())) {
                    String hint = AgentModels.text(AgentModels.object(item.getAsJsonObject(), "strings"), "signInHint");
                    if (!hint.isBlank()) message = hint;
                }
        }
        return font.split(net.minecraft.network.chat.Component.literal(message.isBlank() ? "Usage unavailable" : message), width);
    }

    private String providerName(String id) {
        for (var item : catalog)
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(id)) return AgentModels.text(item.getAsJsonObject(), "displayName");
        return id;
    }

    private static String tabName(JsonObject machine) { return AgentModels.flag(machine, "local") ? "Local" : AgentModels.text(machine, "name"); }

    private JsonObject machine() {
        for (var item : machines) {
            var row = item.getAsJsonObject();
            if (host.isBlank() ? AgentModels.flag(row, "local") : AgentModels.text(row, "id").equals(host)) return row;
        }
        return new JsonObject();
    }

    /** A window's name, and the group heading shown above it when it starts a group. */
    private record Label(String heading, String name) {}

    /**
     * Some providers name windows "Group: window", such as Antigravity's "Gemini Models: Weekly Limit": the group is
     * shown once above its windows. Others have no group.
     */
    private static List<Label> labels(JsonArray windows) {
        var labels = new ArrayList<Label>();
        String group = null;
        for (var window : windows) {
            // Providers' own labels may use middle dots; the game's separator is a hyphen.
            String text = AgentModels.text(window.getAsJsonObject(), "label").replace(" · ", " - ");
            int colon = text.indexOf(": ");
            String next = colon < 0 ? null : text.substring(0, colon);
            labels.add(new Label(next != null && !next.equals(group) ? next : null, colon < 0 ? text : text.substring(colon + 2)));
            group = next;
        }
        return labels;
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
