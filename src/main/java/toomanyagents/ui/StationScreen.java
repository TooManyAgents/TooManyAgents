package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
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
    private static final String[] FIELDS = {"providerId", "model", "reasoningLevel", "serviceTier", "permissionMode", "instructions", "behaviors", "radius", "up", "down", "body"};

    public StationScreen(AgentUiAccess access, Screen parent, JsonObject station) {
        super(Component.literal("Station settings"));
        this.access = access; this.parent = parent; this.dimension = AgentModels.text(station, "dimension"); this.id = AgentModels.text(station, "id");
        var p = station.getAsJsonArray("pos"); pos = new BlockPos(p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt());
        draft = station.deepCopy(); saved = fields();
    }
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

    @Override protected int controlColumn() { return 140; }
    @Override protected void init() {
        requestCatalog();
        liveLinks = live();
        begin();
        boolean enabled = !busy, choices = enabled && !loadingCatalog;

        int radius = draft.get("radius").getAsInt();
        stepper(controlX + controlWidth - 68, row("Area width", "In blocks. Screens placed inside the area link to this station."), radius * 2 + 1, 1, 99, 2, v -> draft.addProperty("radius", (v - 1) / 2), enabled);
        stepper(controlX + controlWidth - 68, row("Area up", "Blocks above the station's layer."), draft.get("up").getAsInt(), 0, 99, 1, v -> draft.addProperty("up", v), enabled);
        stepper(controlX + controlWidth - 68, row("Area down", "Blocks below the station's layer."), draft.get("down").getAsInt(), 0, 99, 1, v -> draft.addProperty("down", v), enabled);
        if (draft.has("projectMissing") && draft.get("projectMissing").getAsBoolean() && AgentModels.bbConnected(access))
            note("Project unavailable. Choose a project at this station to reconnect it.");
        gap();

        group("Behavior", "What agents at this station do in each state.");
        for (String[] state : new String[][] {{"working", "Working"}, {"wants_you", "Wanting you"}, {"idle", "Idle"}})
            dropdown(controlX, controlWidth, row(state[1]), behaviorType(AgentModels.object(draft, "behaviors"), state[0]), behaviorOptions(), v -> {
                var all = AgentModels.object(draft, "behaviors").deepCopy(); all.add(state[0], behavior(v)); draft.add("behaviors", all); rebuildForm();
            }, enabled);
        gap();

        group("Next agent", occupant().isBlank() ? "Settings for the next agent spawned here." : "Settings for the next agent spawned here. The agent here now keeps its own.");
        executionRows(choices);
        var bodies = new ArrayList<String>();
        for (var body : AgentModels.array(catalog, "bodies")) bodies.add(body.getAsString());
        bodyDropdown(controlX, controlWidth, row("Mob"), text("body"), "Mod default", bodies, value -> { change("body", value); rebuildForm(); }, choices);
        row("Instructions", "Added before its first task.");
        var instructions = new MultiLineEditBox(font, left, 0, contentWidth, 64, Component.literal(""), Component.literal("Instructions"));
        instructions.setCharacterLimit(64000); instructions.setValue(text("instructions")); instructions.setValueListener(v -> change("instructions", v)); instructions.active = enabled;
        place(instructions, rowY);
        // The box counts characters on the line below it.
        rowY += 82;
        gap();

        screens();
        done();
    }
    // Provider, model, reasoning and approvals; blank is whatever BB would choose.
    private void executionRows(boolean enabled) {
        var providers = defaults("BB default");
        for (var item : AgentModels.array(catalog, "providers")) {
            var provider = item.getAsJsonObject();
            providers.add(new Choice(AgentModels.text(provider, "id"), AgentModels.text(provider, "displayName"), provider.has("available") && provider.get("available").getAsBoolean()));
        }
        pinned(controlX, controlWidth, row("Provider"), "providerId", providers, enabled);
        // A blank model is the one BB would pick, so its reasoning choices apply.
        models.model = text("model").isBlank() ? inheritedModel : text("model"); models.load(catalog);
        var modelChoices = defaults("BB default");
        for (var model : models.choices()) {
            String id = AgentModels.text(model, "model"), name = AgentModels.text(model, "displayName");
            modelChoices.add(new Choice(id, name.isBlank() ? id : name));
        }
        pinned(controlX, controlWidth, row("Model"), "model", modelChoices, enabled);
        var reasoning = defaults("BB default"); for (String effort : models.efforts()) reasoning.add(new Choice(effort, effort));
        pinned(controlX, controlWidth, row("Reasoning"), "reasoningLevel", reasoning, enabled);
        var approvals = defaults("BB default");
        for (var item : AgentModels.array(catalog, "providers")) {
            var provider = item.getAsJsonObject(); if (!AgentModels.text(provider, "id").equals(effectiveProvider)) continue;
            for (String mode : AgentModels.permissionModes(provider)) approvals.add(new Choice(mode, AgentModels.permissionLabel(mode)));
        }
        pinned(controlX, controlWidth, row("Approvals"), "permissionMode", approvals, enabled);
    }
    private void screens() {
        var links = new ArrayList<JsonObject>();
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "screenLinks"))
            if (AgentModels.text(item.getAsJsonObject(), "stationId").equals(id)) links.add(item.getAsJsonObject());
        group("Screens", links.isEmpty() ? "None yet. Screens placed inside the area link to this station." : "Screens inside the area, and what they show.");
        // A page is known only on its owner's client: this one's own screens show theirs.
        for (var link : links) value(AgentModels.text(link, "screenName"), address(toomanyagents.screens.ScreenViews.url(AgentModels.text(link, "screenId"))));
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
                        if (minecraft != null && (docked() || minecraft.screen == this)) rebuildForm();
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
        String key = text("providerId") + ":" + text("projectId") + ":" + text("machine"); if (key.equals(catalogKey)) return;
        catalogKey = key; loadingCatalog = true; String pinned = text("providerId"), project = text("projectId"), machine = text("machine");
        var defaults = project.isBlank() ? java.util.concurrent.CompletableFuture.completedFuture(new JsonObject()) : access.projectExecutionOptions(project);
        defaults.thenCompose(options -> {
            String provider = pinned.isBlank() ? AgentModels.text(options, "providerId") : pinned;
            // As at spawn: the project's model is inherited only on the project's own provider.
            String model = provider.equals(AgentModels.text(options, "providerId")) ? AgentModels.text(options, "model") : "";
            // Providers not set up on the station's machine show, but can't be chosen.
            return access.catalog(provider, "", machine).thenApply(result -> {
                var copy = result.deepCopy(); copy.addProperty("stationCatalogProvider", provider); copy.addProperty("stationInheritedModel", model); return copy;
            });
        }).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            if (!key.equals(catalogKey)) return; loadingCatalog = false;
            if (error == null) { catalog = result; effectiveProvider = AgentModels.text(result, "stationCatalogProvider"); inheritedModel = AgentModels.text(result, "stationInheritedModel"); }
            else feedback = "Choices unavailable: " + AgentModels.error(error);
            if (minecraft != null && (docked() || minecraft.screen == this)) rebuildForm();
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
            if (docked() || minecraft.screen == this) rebuildForm();
        }));
    }
    private void leave() { leave(parent); }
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
            if (AgentModels.text(item.getAsJsonObject(), "stationId").equals(id))
                live.append('\n').append(item).append(toomanyagents.screens.ScreenViews.url(AgentModels.text(item.getAsJsonObject(), "screenId")));
        return live.toString();
    }
}
