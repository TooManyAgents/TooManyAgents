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
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import toomanyagents.stations.Station;

/** One placed station on one page: its name and area, how its agent behaves, and the defaults for its next spawn. */
public final class StationScreen extends SettingsFormScreen {
    private final AgentUiAccess access;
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
    // Kept across rebuilds, so what is being typed stays.
    private MultiLineEditBox instructions;
    private static final String[][] STATES = {{"working", "When working", "working"}, {"wants_you", "When wanting you", "wanting you"}, {"idle", "When idle", "idle"}};
    private static final String[] FIELDS = {"providerId", "model", "reasoningLevel", "serviceTier", "permissionMode", "instructions", "behaviors", "mob"};

    /** Back reopens the station's own container. */
    public StationScreen(AgentUiAccess access, JsonObject station, Runnable back) {
        super(Component.literal("Station settings"), back);
        this.access = access; this.dimension = AgentModels.text(station, "dimension"); this.id = AgentModels.text(station, "id");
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

    @Override protected int preferredWidth() { return 320; }

    @Override protected void build() {
        requestCatalog();
        liveLinks = live();
        boolean enabled = !busy, choices = enabled && !loadingCatalog;

        if (draft.has("projectMissing") && draft.get("projectMissing").getAsBoolean() && AgentModels.bbConnected(access))
            note("Project unavailable. Choose a project at this station to reconnect it.");

        for (String[] state : STATES)
            row(state[1], "What agents at this station do when " + state[2] + ".",
                dropdown(behaviorType(state[0]), BEHAVIORS, v -> { setBehavior(state[0], v); rebuildForm(); }, enabled), null);

        if (!occupant().isBlank()) note("These are for the next agent here. The one here now keeps its own.");
        executionRows(choices);
        var mobs = new ArrayList<String>();
        for (var mob : AgentModels.array(catalog, "mobs")) mobs.add(mob.getAsString());
        row("Mob", "The mob it spawns as. Mod default draws one from the Mod settings' default mobs.",
            mobDropdown(text("mob"), "Mod default", mobs, value -> { change("mob", value); rebuildForm(); }, choices), null);
        row("Instructions", "Added before its first task.", null);
        if (instructions == null) {
            //? if >=1.21.6 {
            instructions = MultiLineEditBox.builder().setPlaceholder(Component.literal("")).build(font, 100, 64, Component.literal("Instructions"));
            //?} else
            /*instructions = new MultiLineEditBox(font, 0, 0, 100, 64, Component.literal(""), Component.literal("Instructions"));*/
            instructions.setCharacterLimit(Station.MAX_INSTRUCTIONS); instructions.setValue(text("instructions"));
            instructions.setValueListener(v -> change("instructions", v));
        }
        instructions.active = enabled;
        // The box counts characters on the line below it.
        block(78, (x, width, y) -> { instructions.setX(x); instructions.setWidth(width); place(instructions, y); });

        screens();
    }


    private static final List<Choice> BEHAVIORS = List.of(new Choice("stand", "Stand"), new Choice("wander", "Wander"), new Choice("follow", "Follow me"),
        new Choice("jump", "Jump"), new Choice("spin", "Spin"), new Choice("look", "Look at me"));

    private String behaviorType(String state) {
        String kind = AgentModels.object(draft, "behaviors").get(state) instanceof JsonObject b ? AgentModels.text(b, "type") : "";
        return kind.isBlank() ? "stand" : kind;
    }

    private void setBehavior(String state, String type) {
        var behavior = new JsonObject();
        behavior.addProperty("type", type);
        if (type.equals("look")) behavior.addProperty("target", "player");
        var all = AgentModels.object(draft, "behaviors").deepCopy();
        all.add(state, behavior);
        draft.add("behaviors", all);
    }

    // Provider, model, reasoning and approvals; blank is whatever BB would choose.
    private void executionRows(boolean enabled) {
        var providers = defaults("BB default");
        for (var item : AgentModels.array(catalog, "providers")) {
            var provider = item.getAsJsonObject();
            providers.add(new Choice(AgentModels.text(provider, "id"), AgentModels.text(provider, "displayName"), provider.has("available") && provider.get("available").getAsBoolean()));
        }
        pinned("Provider", "Who runs it. BB default is the project's provider.", "providerId", providers, enabled);
        // A blank model is the one BB would pick, so its reasoning choices apply.
        models.model = text("model").isBlank() ? inheritedModel : text("model"); models.load(catalog);
        var modelChoices = defaults("BB default");
        for (var model : models.choices()) {
            String id = AgentModels.text(model, "model"), name = AgentModels.text(model, "displayName");
            modelChoices.add(new Choice(id, name.isBlank() ? id : name));
        }
        pinned("Model", "", "model", modelChoices, enabled);
        var reasoning = defaults("BB default"); for (String effort : models.efforts()) reasoning.add(new Choice(effort, effort));
        pinned("Reasoning", "", "reasoningLevel", reasoning, enabled);
        var approvals = defaults("BB default");
        for (var item : AgentModels.array(catalog, "providers")) {
            var provider = item.getAsJsonObject(); if (!AgentModels.text(provider, "id").equals(effectiveProvider)) continue;
            for (String mode : AgentModels.permissionModes(provider)) approvals.add(new Choice(mode, AgentModels.permissionLabel(mode)));
        }
        pinned("Approvals", "Which of its actions wait for you to approve them.", "permissionMode", approvals, enabled);
    }
    private void screens() {
        var links = new ArrayList<JsonObject>();
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "screenLinks"))
            if (AgentModels.text(item.getAsJsonObject(), "stationId").equals(id)) links.add(item.getAsJsonObject());
        // A page is known only on its owner's client: this one's own screens show theirs.
        for (var link : links) row(AgentModels.text(link, "screenName"), "A screen linked to this station, and the page it shows.", value(address(toomanyagents.screens.ScreenViews.url(AgentModels.text(link, "screenId")))));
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
                    // Queued even when it has already failed, so the form never rebuilds while it is being built.
                    access.terminalFolder(terminal).whenComplete((result, error) -> Minecraft.getInstance()./*? if >=26.3 {*/schedule/*?} else {*//*tell*//*?}*/(() -> {
                        terminalFolders.put(terminal, error == null ? AgentModels.text(result, "cwd") : "");
                        if (minecraft != null && minecraft.gui.screen() == this) rebuildForm();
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
    // A saved value the catalog no longer lists stays visible. Blank is BB's own choice.
    private void pinned(String label, String description, String field, List<Choice> choices, boolean enabled) {
        if (!text(field).isBlank() && choices.stream().noneMatch(c -> c.id().equals(text(field)))) choices.add(new Choice(text(field), text(field)));
        row(label, description, dropdown(text(field), choices, value -> pin(field, value), enabled), null);
    }

    // Changing a provider or model resets what depends on it.
    private void pin(String field, String value) {
        change(field, value);
        if (field.equals("providerId")) for (String dependent : new String[]{"model", "reasoningLevel", "serviceTier", "permissionMode"}) change(dependent, "");
        if (field.equals("model")) { change("reasoningLevel", ""); change("serviceTier", ""); }
        rebuildForm();
    }
    private void requestCatalog() {
        String key = text("providerId") + ":" + text("projectId") + ":" + text("machine"); if (key.equals(catalogKey)) return;
        catalogKey = key; loadingCatalog = true; String pinned = text("providerId"), project = text("projectId"), machine = text("machine");
        var defaults = project.isBlank() ? java.util.concurrent.CompletableFuture.completedFuture(new JsonObject()) : access.projectExecutionOptions(project);
        // The answer is queued even when it has already failed, so the form never rebuilds while it is being built.
        defaults.thenCompose(options -> {
            String provider = pinned.isBlank() ? AgentModels.text(options, "providerId") : pinned;
            // As at spawn: the project's model is inherited only on the project's own provider.
            String model = provider.equals(AgentModels.text(options, "providerId")) ? AgentModels.text(options, "model") : "";
            // Providers not set up on the station's machine show, but can't be chosen.
            return access.catalog(provider, "", machine).thenApply(result -> {
                var copy = result.deepCopy(); copy.addProperty("stationCatalogProvider", provider); copy.addProperty("stationInheritedModel", model); return copy;
            });
        }).whenComplete((result, error) -> Minecraft.getInstance()./*? if >=26.3 {*/schedule/*?} else {*//*tell*//*?}*/(() -> {
            if (!key.equals(catalogKey)) return; loadingCatalog = false;
            if (error == null) { catalog = result; effectiveProvider = AgentModels.text(result, "stationCatalogProvider"); inheritedModel = AgentModels.text(result, "stationInheritedModel"); }
            else feedback = Errors.couldNot("load models", error);
            if (minecraft != null && minecraft.gui.screen() == this) rebuildForm();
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
            busy = false; feedback = error == null ? "" : Errors.couldNot("save", error);
            if (error == null) { for (String key : FIELDS) if (result.has(key)) draft.add(key, result.get(key).deepCopy()); saved = fields(); done.run(); }
            else cancelClose();
            if (minecraft.gui.screen() == this) rebuildForm();
        }));
    }
    // Set when closing could not save; an immediate second Escape discards the draft.
    private boolean closing, discardOnEscape;
    @Override public void onClose() { closing = true; saveThen(this::leave); }
    @Override protected void cancelClose() {
        super.cancelClose();
        if (closing && !feedback.isBlank()) { discardOnEscape = true; feedback += " Esc again to discard."; }
        closing = false;
    }
    //? if >=1.21.9 {
    @Override public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        int key = event.key();
    //?} else
    /*@Override public boolean keyPressed(int key, int scan, int modifiers) {*/
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE && discardOnEscape && !busy) { leave(); return true; }
        discardOnEscape = false;
        return super.keyPressed(/*? if >=1.21.9 {*/event/*?} else {*//*key, scan, modifiers*//*?}*/);
    }
    //? if >=1.21.9 {
    @Override public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) { discardOnEscape = false; return super.mouseClicked(event, doubleClick); }
    //?} else
    /*@Override public boolean mouseClicked(double x, double y, int button) { discardOnEscape = false; return super.mouseClicked(x, y, button); }*/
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
