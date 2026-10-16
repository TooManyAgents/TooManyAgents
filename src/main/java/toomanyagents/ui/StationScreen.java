package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/** One placed station on one page: its name and area, how its agent behaves, and the defaults for its next spawn. */
public final class StationScreen extends SettingsFormScreen {
    private final AgentUiAccess access;
    private final Screen parent;
    private final BlockPos pos;
    private final String dimension, id;
    private JsonObject draft, saved;
    private JsonObject catalog = new JsonObject();
    private String catalogKey = null, effectiveProvider = "", inheritedModel = "", liveLinks = "";
    private boolean busy, loadingCatalog;
    private int ticks;
    private final AgentModels models = new AgentModels();
    // Terminal folders, asked of BB once each; a terminal's address names only its id.
    private final Map<String, String> terminalFolders = new HashMap<>();
    // Set by a station block, which reopens its own container instead of returning to a parent screen.
    private Runnable back;
    private static final String[] FIELDS = {"name", "providerId", "model", "reasoningLevel", "serviceTier", "permissionMode", "instructions", "behaviors", "radius", "height", "body"};

    public StationScreen(AgentUiAccess access, Screen parent, JsonObject station) {
        super(Component.literal("Station settings"));
        this.access = access; this.parent = parent; this.dimension = AgentModels.text(station, "dimension"); this.id = AgentModels.text(station, "id");
        var p = station.getAsJsonArray("pos"); pos = new BlockPos(p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt());
        draft = station.deepCopy(); saved = fields();
    }
    StationScreen returningTo(Runnable back) { this.back = back; return this; }
    public static JsonObject find(AgentUiAccess access, String id) {
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "stations")) {
            var row = item.getAsJsonObject();
            if (AgentModels.text(row, "id").equals(id) || AgentModels.text(row, "name").equalsIgnoreCase(id)) return row.deepCopy();
        }
        throw new IllegalArgumentException("Station not found: " + id);
    }
    @Override protected String heading() { return text("name").isBlank() ? "Station" : text("name"); }
    private String text(String key) { return AgentModels.text(draft, key); }
    private JsonObject fields() { var fields = new JsonObject(); for (String key : FIELDS) if (draft.has(key)) fields.add(key, draft.get(key).deepCopy()); return fields; }
    private void change(String key, String value) { draft.addProperty(key, value); }
    private String occupant() {
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "stations"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(id)) return AgentModels.text(item.getAsJsonObject(), "agentId");
        return text("agentId");
    }

    @Override protected void init() {
        requestCatalog();
        liveLinks = live();
        begin();
        boolean enabled = !busy, choices = enabled && !loadingCatalog;
        int gap = GAP;
        // Name, then the area's width and height.
        int stepper = 68, nameWidth = contentWidth - 2 * (stepper + gap);
        int y = above(left, nameWidth, "Name");
        above(left + nameWidth + gap, stepper, "Width");
        above(left + nameWidth + gap * 2 + stepper, stepper, "Height");
        var name = new EditBox(font, left, 0, nameWidth, 20, Component.literal("Name"));
        name.setMaxLength(32); name.setValue(text("name")); name.setResponder(v -> change("name", v)); name.setEditable(enabled);
        place(name, y);
        int radius = draft.get("radius").getAsInt();
        stepper(left + nameWidth + gap, y, radius * 2 + 1, 1, 99, 2, v -> { draft.addProperty("radius", (v - 1) / 2); rebuildForm(); }, enabled);
        stepper(left + nameWidth + gap * 2 + stepper, y, draft.get("height").getAsInt(), 1, 99, 1, v -> { draft.addProperty("height", v); rebuildForm(); }, enabled);
        next(y);

        if (draft.has("projectMissing") && draft.get("projectMissing").getAsBoolean() && AgentModels.bbConnected(access))
            note("Project unavailable. Choose a project at this station to reconnect it.");

        behaviorRow(AgentModels.object(draft, "behaviors"), (state, behavior) -> {
            var all = AgentModels.object(draft, "behaviors").deepCopy(); all.add(state, behavior); draft.add("behaviors", all); rebuildForm();
        }, enabled);

        if (!occupant().isBlank()) note("The agent here keeps its settings. These apply to the next one spawned.");
        executionRow(choices);

        int quarter = (contentWidth - gap) / 4;
        y = above(left, quarter, "Body");
        above(left + quarter + gap, contentWidth - quarter - gap, "Instructions");
        var bodies = defaults("Random");
        for (var body : AgentModels.array(catalog, "bodies")) bodies.add(new Choice(body.getAsString(), body.getAsString().replace("minecraft:", "")));
        pinned(left, quarter, y, "body", bodies, choices);
        var instructions = new MultiLineEditBox(font, left + quarter + gap, 0, contentWidth - quarter - gap, 64, Component.literal("Added before the first task"), Component.literal("Instructions"));
        instructions.setCharacterLimit(64000); instructions.setValue(text("instructions")); instructions.setValueListener(v -> change("instructions", v)); instructions.active = enabled;
        place(instructions, y);
        // The box counts characters on the line below it.
        rowY = y + 82;

        screens();
        done();
    }
    // Provider, model, reasoning and approvals; blank is whatever BB would choose.
    private void executionRow(boolean enabled) {
        int width = columnWidth(4), y = columns(4, "Provider", "Model", "Reasoning", "Approvals");
        var providers = defaults("BB default");
        for (var item : AgentModels.array(catalog, "providers")) {
            var provider = item.getAsJsonObject();
            providers.add(new Choice(AgentModels.text(provider, "id"), AgentModels.text(provider, "displayName"), provider.has("available") && provider.get("available").getAsBoolean()));
        }
        pinned(column(4, 0), width, y, "providerId", providers, enabled);
        // A blank model is the one BB would pick, so its reasoning choices apply.
        models.model = text("model").isBlank() ? inheritedModel : text("model"); models.load(catalog);
        var modelChoices = defaults("BB default");
        for (var model : models.choices()) {
            String id = AgentModels.text(model, "model"), name = AgentModels.text(model, "displayName");
            modelChoices.add(new Choice(id, name.isBlank() ? id : name));
        }
        pinned(column(4, 1), width, y, "model", modelChoices, enabled);
        var reasoning = defaults("BB default"); for (String effort : models.efforts()) reasoning.add(new Choice(effort, effort));
        pinned(column(4, 2), width, y, "reasoningLevel", reasoning, enabled);
        var approvals = defaults("BB default");
        for (var item : AgentModels.array(catalog, "providers")) {
            var provider = item.getAsJsonObject(); if (!AgentModels.text(provider, "id").equals(effectiveProvider)) continue;
            for (String mode : AgentModels.permissionModes(provider)) approvals.add(new Choice(mode, AgentModels.permissionLabel(mode)));
        }
        pinned(column(4, 3), width, y, "permissionMode", approvals, enabled);
        next(y);
    }
    private void screens() {
        int y = above(left, contentWidth, "Screens");
        var links = new ArrayList<JsonObject>();
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "screenLinks"))
            if (AgentModels.text(item.getAsJsonObject(), "stationId").equals(id)) links.add(item.getAsJsonObject());
        if (links.isEmpty()) { rowY = y; note("None. Screens placed inside the area link to it."); return; }
        int nameWidth = Math.min(120, contentWidth / 3);
        for (var link : links) {
            label(left, nameWidth - 8, y, AgentModels.text(link, "screenName"), 0xE0E0E0);
            label(left + nameWidth, contentWidth - nameWidth, y, address(AgentModels.text(link, "url")), 0x909090);
            y += 12;
        }
        rowY = y + 6;
    }
    /** Built-in pages read as what they show; web pages drop their scheme. */
    private String address(String url) {
        if (url.isBlank()) return "Off";
        try {
            var uri = URI.create(url);
            if ("tma".equals(uri.getScheme()) && "terminal".equals(uri.getHost())) {
                String terminal = uri.getPath().replaceFirst("^/", "");
                if (!terminalFolders.containsKey(terminal)) {
                    terminalFolders.put(terminal, "");
                    access.terminalFolder(terminal).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
                        terminalFolders.put(terminal, error == null ? AgentModels.text(result, "cwd") : "");
                        if (minecraft != null && minecraft.screen == this) rebuildForm();
                    }));
                }
                String folder = terminalFolders.get(terminal);
                return "[terminal] " + (folder.isBlank() ? "" : ProjectScreen.home(folder));
            }
            if ("tma".equals(uri.getScheme()) && "files".equals(uri.getHost())) {
                if (uri.getPath().startsWith("/_app/")) return "[start]";
                String query = uri.getQuery() == null ? "" : uri.getQuery();
                return (query.contains("mode=changes") ? "[changes] " : "[files] ") + ProjectScreen.home(uri.getPath());
            }
        } catch (IllegalArgumentException ignored) {}
        return url.replaceFirst("^https?://", "");
    }
    private ArrayList<Choice> defaults(String label) { var choices = new ArrayList<Choice>(); choices.add(new Choice("", label)); return choices; }
    // A saved value the catalog no longer lists stays visible; changing a provider or model resets what depends on it.
    private void pinned(int x, int width, int offset, String field, List<Choice> choices, boolean enabled) {
        if (!text(field).isBlank() && choices.stream().noneMatch(c -> c.id().equals(text(field)))) choices.add(new Choice(text(field), text(field)));
        dropdown(x, width, offset, text(field), choices, value -> {
            change(field, value);
            if (field.equals("providerId")) for (String dependent : new String[]{"model", "reasoningLevel", "serviceTier", "permissionMode"}) change(dependent, "");
            if (field.equals("model")) { change("reasoningLevel", ""); change("serviceTier", ""); }
            rebuildForm();
        }, enabled);
    }
    private void requestCatalog() {
        String key = text("providerId") + ":" + text("projectId"); if (key.equals(catalogKey)) return;
        catalogKey = key; loadingCatalog = true; String pinned = text("providerId"), project = text("projectId");
        var defaults = project.isBlank() ? java.util.concurrent.CompletableFuture.completedFuture(new JsonObject()) : access.projectExecutionOptions(project, true);
        defaults.thenCompose(options -> {
            String provider = pinned.isBlank() ? AgentModels.text(options, "providerId") : pinned;
            // As at spawn: the project's model is inherited only on the project's own provider.
            String model = provider.equals(AgentModels.text(options, "providerId")) ? AgentModels.text(options, "model") : "";
            return access.catalog(provider).thenApply(result -> {
                var copy = result.deepCopy(); copy.addProperty("stationCatalogProvider", provider); copy.addProperty("stationInheritedModel", model); return copy;
            });
        }).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            if (!key.equals(catalogKey)) return; loadingCatalog = false;
            if (error == null) { catalog = result; effectiveProvider = AgentModels.text(result, "stationCatalogProvider"); inheritedModel = AgentModels.text(result, "stationInheritedModel"); }
            else feedback = "Choices unavailable: " + AgentModels.error(error);
            if (minecraft != null && minecraft.screen == this) rebuildForm();
        }));
    }

    private void saveThen(Runnable done) {
        if (busy) return;
        var fields = fields();
        if (fields.equals(saved)) { done.run(); return; }
        busy = true; feedback = "Saving…"; rebuildForm();
        var request = new JsonObject(); request.addProperty("operation", "save"); request.addProperty("dimension", dimension); request.addProperty("id", id);
        var xyz = new JsonArray(); xyz.add(pos.getX()); xyz.add(pos.getY()); xyz.add(pos.getZ()); request.add("pos", xyz);
        request.add("fields", fields);
        access.blockAction(request).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            busy = false; feedback = error == null ? "" : AgentModels.error(error);
            if (error == null) { for (String key : FIELDS) if (result.has(key)) draft.add(key, result.get(key).deepCopy()); saved = fields(); done.run(); }
            else cancelClose();
            if (minecraft.screen == this) rebuildForm();
        }));
    }
    private void leave() { if (back != null && !docked()) back.run(); else leave(parent); }
    // Set when closing could not save; an immediate second Escape discards the draft.
    private boolean closing, discardOnEscape;
    @Override public void onClose() { closing = true; saveThen(this::leave); }
    @Override protected void cancelClose() {
        super.cancelClose();
        if (closing && !feedback.isBlank()) { discardOnEscape = true; feedback += " Esc again to discard."; }
        closing = false;
    }
    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE && discardOnEscape && !busy) { leave(); return true; }
        discardOnEscape = false;
        return super.keyPressed(key, scan, modifiers);
    }
    @Override public boolean mouseClicked(double x, double y, int button) { discardOnEscape = false; return super.mouseClicked(x, y, button); }
    @Override public void tick() {
        if (++ticks % 10 != 0 || busy) return;
        String current = live();
        if (!current.equals(liveLinks)) { liveLinks = current; rebuildForm(); }
    }
    /** The occupant and this station's linked screens; only their changes redraw the form. */
    private String live() {
        var live = new StringBuilder(occupant());
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "screenLinks"))
            if (AgentModels.text(item.getAsJsonObject(), "stationId").equals(id)) live.append('\n').append(item);
        return live.toString();
    }
    /** The editor previews its own area without changing the shared linking decision. */
    public JsonObject outline() {
        var row = draft.deepCopy(); int radius = draft.get("radius").getAsInt(), height = draft.get("height").getAsInt();
        var min = new JsonArray(); min.add(pos.getX() - radius); min.add(pos.getY()); min.add(pos.getZ() - radius);
        var max = new JsonArray(); max.add(pos.getX() + radius); max.add(pos.getY() + height - 1); max.add(pos.getZ() + radius);
        row.add("min", min); row.add("max", max); return row;
    }
}
