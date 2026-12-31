package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private String catalogKey = null, effectiveProvider = "", liveLinks = "";
    // The project's choices a spawn here starts from: provider, model, reasoning and approvals.
    private JsonObject projectDefaults = new JsonObject();
    private boolean busy, loadingCatalog;
    private int ticks;
    private final AgentModels models = new AgentModels();
    // Terminal folders, asked of BB once each; a terminal's address names only its id.
    private final Map<String, String> terminalFolders = new HashMap<>();
    // Kept across rebuilds, so what is being typed stays.
    private MultiLineEditBox instructions;
    // States the station leaves unset, shown as yours but never saved unless chosen here.
    private final Set<String> unset = new HashSet<>();
    private static final String[][] STATES = {{"working", "When working", "working"}, {"wants_you", "When wanting you", "wanting you"}, {"idle", "When idle", "idle"}};
    private static final String[] FIELDS = {"providerId", "model", "reasoningLevel", "serviceTier", "permissionMode", "sessionOptions", "instructions", "behaviors", "mob"};

    /** Back reopens the station's own container. */
    public StationScreen(AgentUiAccess access, JsonObject station, Runnable back) {
        super(Component.literal("Station settings"), back);
        this.access = access; this.dimension = AgentModels.text(station, "dimension"); this.id = AgentModels.text(station, "id");
        var p = station.getAsJsonArray("pos"); pos = new BlockPos(p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt());
        draft = station.deepCopy(); showUnset(); saved = fields();
    }
    /** A state the station leaves unset is the agent's own, from Mod settings, so it shows as yours. */
    private void showUnset() {
        var defaults = toomanyagents.TooManyAgentsClientSettings.get().behaviors();
        var behaviors = AgentModels.object(draft, "behaviors").deepCopy();
        var stand = new JsonObject(); stand.addProperty("type", "stand");
        for (String[] state : STATES) if (!behaviors.has(state[0])) { unset.add(state[0]); behaviors.add(state[0], defaults.has(state[0]) ? defaults.get(state[0]) : stand); }
        draft.add("behaviors", behaviors);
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
    private JsonObject fields() {
        var fields = new JsonObject(); for (String key : FIELDS) if (draft.has(key)) fields.add(key, draft.get(key).deepCopy());
        if (fields.get("behaviors") instanceof JsonObject behaviors) for (String state : unset) behaviors.remove(state);
        return fields;
    }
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

        var mobs = new ArrayList<String>();
        var yours = toomanyagents.TooManyAgentsClientSettings.get().selectedMobs(AgentModels.array(catalog, "providers").asList().stream().map(provider -> AgentModels.text(provider.getAsJsonObject(), "id")).toList());
        for (var mob : AgentModels.array(catalog, "allMobs")) if (yours.isEmpty() || yours.contains(mob.getAsString())) mobs.add(mob.getAsString());
        row("Mob", "The mob it spawns as. Mod default draws one from your mobs in Mod settings.",
            mobDropdown(text("mob"), "Mod default", mobs, value -> { change("mob", value); rebuildForm(); }, choices, this::changeMobList), null);

        if (!occupant().isBlank()) note("These are for the next agent here. The one here now keeps its own.");
        executionRows(choices);
        row("Instructions", "Added before its first task.", null);
        if (instructions == null) {
            //? if >=1.21.6 {
            instructions = MultiLineEditBox.builder().setPlaceholder(Component.literal("")).build(font, 100, 64, Component.literal("Instructions"));
            //?} else
            //instructions = new MultiLineEditBox(font, 0, 0, 100, 64, Component.literal(""), Component.literal("Instructions"));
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
        return AgentModels.object(draft, "behaviors").get(state) instanceof JsonObject b ? AgentModels.text(b, "type") : "";
    }

    private void setBehavior(String state, String type) {
        // Choosing what an unset state already shows keeps it unset.
        if (type.equals(behaviorType(state))) return;
        unset.remove(state);
        var behavior = new JsonObject();
        behavior.addProperty("type", type);
        if (type.equals("look")) behavior.addProperty("target", "player");
        var all = AgentModels.object(draft, "behaviors").deepCopy();
        all.add(state, behavior);
        draft.add("behaviors", all);
    }

    /**
     * Provider, model, reasoning, approvals and the agent's own options, each showing what a spawn here gets: the
     * station's pin, else the project's choice or the provider's own default, which reset goes back to. Without a
     * provider there is nothing below it to choose.
     */
    private void executionRows(boolean enabled) {
        var providers = new ArrayList<Choice>();
        for (var item : AgentModels.array(catalog, "providers")) {
            var provider = item.getAsJsonObject();
            providers.add(new Choice(AgentModels.text(provider, "id"), AgentModels.text(provider, "displayName"), provider.has("available") && provider.get("available").getAsBoolean()));
        }
        String projectProvider = AgentModels.text(projectDefaults, "providerId");
        if (effectiveProvider.isBlank() && text("projectId").isBlank()) note("Choose this station's project to see what its agents start with.");
        pinned("Provider", "Who runs it. The default is the project's provider.", "providerId", projectProvider, providers, enabled);
        boolean known = enabled && !effectiveProvider.isBlank();
        // As at spawn: the project's model and reasoning carry over only on the project's own provider.
        boolean projects = effectiveProvider.equals(projectProvider);
        models.model = projects ? AgentModels.text(projectDefaults, "model") : ""; models.effort = projects ? AgentModels.text(projectDefaults, "reasoningLevel") : "";
        // Without a provider the catalog is only BB's fallback, which no spawn here would use.
        models.load(effectiveProvider.isBlank() ? new JsonObject() : catalog);
        String defaultModel = models.model, defaultEffort = models.effort;
        if (!text("model").isBlank() && !effectiveProvider.isBlank()) { models.model = text("model"); models.effort = ""; models.load(catalog); defaultEffort = models.defaultEffort(); }
        var modelChoices = new ArrayList<Choice>();
        for (var model : models.choices()) {
            String id = AgentModels.text(model, "model"), name = AgentModels.text(model, "displayName");
            modelChoices.add(new Choice(id, name.isBlank() ? id : name));
        }
        pinned("Model", "", "model", defaultModel, modelChoices, known);
        var reasoning = new ArrayList<Choice>(); for (String effort : models.efforts()) reasoning.add(new Choice(effort, Composer.capitalize(effort)));
        if (!reasoning.isEmpty() || !text("reasoningLevel").isBlank()) pinned("Reasoning", "", "reasoningLevel", defaultEffort, reasoning, known);
        var modes = new ArrayList<String>();
        for (var item : AgentModels.array(catalog, "providers"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(effectiveProvider)) modes.addAll(AgentModels.permissionModes(item.getAsJsonObject()));
        var approvals = new ArrayList<Choice>();
        for (String mode : modes) approvals.add(new Choice(mode, AgentModels.permissionLabel(mode), true, AgentModels.permissionDescription(mode)));
        // The project's approvals, or the closest with less access this provider has.
        String projectMode = AgentModels.text(projectDefaults, "permissionMode");
        pinned("Approvals", "Which of its actions wait for you to approve them.", "permissionMode", AgentModels.atMost(projectMode.isBlank() ? "auto" : projectMode, modes), approvals, known);
        agentOptionRows(known);
    }

    /** The agent's own options its model offers, such as Antigravity's Mode. The default is what you last picked for its provider. */
    private void agentOptionRows(boolean enabled) {
        for (var item : models.sessionOptions()) {
            var option = item.getAsJsonObject();
            String id = AgentModels.text(option, "id");
            boolean flag = AgentModels.text(option, "type").equals("boolean");
            var choices = new ArrayList<Choice>();
            var pins = AgentModels.object(draft, "sessionOptions");
            String pinned = pins.has(id) ? pins.get(id).getAsString() : "", fallback = option.has("value") ? option.get("value").getAsString() : "";
            if (flag) {
                boolean fixed = AgentModels.fixed(option);
                choices.add(new Choice("true", "On", !fixed || fallback.equals("true"), fixed ? AgentModels.FIXED : ""));
                choices.add(new Choice("false", "Off", !fixed || fallback.equals("false"), fixed ? AgentModels.FIXED : ""));
            }
            else for (var value : AgentModels.array(option, "values")) {
                var row = value.getAsJsonObject();
                choices.add(new Choice(AgentModels.text(row, "id"), AgentModels.text(row, "label"), true, AgentModels.text(row, "description")));
            }
            String description = AgentModels.text(option, "description");
            row(AgentModels.text(option, "label"), description.isBlank() ? "The agent's own setting. The default is what you last picked for this provider." : description,
                dropdown(pinned.isBlank() ? fallback : pinned, choices, value -> pinOption(id, flag ? new com.google.gson.JsonPrimitive(Boolean.parseBoolean(value)) : new com.google.gson.JsonPrimitive(value)), enabled),
                new Reset(() -> !AgentModels.object(draft, "sessionOptions").has(id), label(choices, fallback), () -> pinOption(id, null)));
        }
    }

    /** Pins one of the agent's own options, or unpins it for null. */
    private void pinOption(String id, com.google.gson.JsonElement value) {
        var next = AgentModels.object(draft, "sessionOptions").deepCopy();
        if (value == null) next.remove(id); else next.add(id, value);
        draft.add("sessionOptions", next);
        rebuildForm();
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
                    access.terminalFolder(terminal).whenComplete((result, error) -> Minecraft.getInstance().schedule(() -> {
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
    /** A pinned value, or the default a spawn takes without one. A saved value the catalog no longer lists stays visible. */
    private void pinned(String label, String description, String field, String fallback, List<Choice> choices, boolean enabled) {
        if (!text(field).isBlank() && choices.stream().noneMatch(c -> c.id().equals(text(field)))) choices.add(new Choice(text(field), text(field)));
        row(label, description, dropdown(text(field).isBlank() ? fallback : text(field), choices, value -> pin(field, value), enabled),
            new Reset(() -> text(field).isBlank(), label(choices, fallback), () -> pin(field, "")));
    }
    private static String label(List<Choice> choices, String id) { return choices.stream().filter(c -> c.id().equals(id)).map(Choice::label).findFirst().orElse(id); }

    // Changing a provider or model resets what depends on it.
    private void pin(String field, String value) {
        change(field, value);
        if (field.equals("providerId")) {
            for (String dependent : new String[]{"model", "reasoningLevel", "serviceTier", "permissionMode"}) change(dependent, "");
            draft.add("sessionOptions", new JsonObject());
        }
        if (field.equals("model")) { change("reasoningLevel", ""); change("serviceTier", ""); }
        rebuildForm();
    }
    /** The mod settings' mob lists; the mobs load again on return, since they may change there. */
    private void changeMobList() {
        catalogKey = null;
        minecraft.gui.setScreen(new TooManyAgentsSettingsScreen(access, backTo(this)).on(TooManyAgentsSettingsScreen.AGENTS));
    }

    private void requestCatalog() {
        String key = text("providerId") + ":" + text("projectId") + ":" + text("machine"); if (key.equals(catalogKey)) return;
        catalogKey = key; loadingCatalog = true; String pinned = text("providerId"), project = text("projectId"), machine = text("machine");
        var defaults = project.isBlank() ? java.util.concurrent.CompletableFuture.completedFuture(new JsonObject()) : access.projectExecutionOptions(project);
        // The answer is queued even when it has already failed, so the form never rebuilds while it is being built.
        defaults.thenCompose(options -> {
            String provider = pinned.isBlank() ? AgentModels.text(options, "providerId") : pinned;
            // Providers not set up on the station's machine show, but can't be chosen.
            return access.catalog(provider, "", machine).thenApply(result -> {
                var copy = result.deepCopy(); copy.addProperty("stationCatalogProvider", provider); copy.add("stationProjectDefaults", options); return copy;
            });
        }).whenComplete((result, error) -> Minecraft.getInstance().schedule(() -> {
            if (!key.equals(catalogKey)) return; loadingCatalog = false;
            if (error == null) { catalog = result; effectiveProvider = AgentModels.text(result, "stationCatalogProvider"); projectDefaults = AgentModels.object(result, "stationProjectDefaults"); }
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
            if (error == null) { for (String key : FIELDS) if (result.has(key)) draft.add(key, result.get(key).deepCopy()); showUnset(); saved = fields(); done.run(); }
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
    //@Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE && discardOnEscape && !busy) { leave(); return true; }
        discardOnEscape = false;
        return super.keyPressed(/*? if >=1.21.9 {*/event/*?} else {*//*key, scan, modifiers*//*?}*/);
    }
    //? if >=1.21.9 {
    @Override public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) { discardOnEscape = false; return super.mouseClicked(event, doubleClick); }
    //?} else
    //@Override public boolean mouseClicked(double x, double y, int button) { discardOnEscape = false; return super.mouseClicked(x, y, button); }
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
