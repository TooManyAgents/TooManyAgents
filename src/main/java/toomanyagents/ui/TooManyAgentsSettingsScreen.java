package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.Screen;
//? if >=1.21.9
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;
import toomanyagents.BbSetup;
import toomanyagents.ModSettings;
import toomanyagents.StarterAgents;
import toomanyagents.TooManyAgentsClient;
import toomanyagents.TooManyAgentsClientSettings;
import toomanyagents.audio.MicrophoneAccess;

/** The mod's BB connection and links, your preferences and keys, and this world's rules for agents, by tab. Each change saves at once. */
public final class TooManyAgentsSettingsScreen extends SettingsFormScreen {
    private static final String GENERAL = "General", VOICE = "Voice", INTERFACE = "Interface", SCREENS = "Screens", PROJECT_AGENTS = "Project agents", NAME = "Too Many Agents";
    // Mouthpiece's settings in BB.
    private static final String MOUTHPIECE = "/settings/plugins/mouthpiece";
    // Tabs other screens open the settings on.
    static final String AGENTS = "Agents", WORLD_AGENTS = "World agents";
    // The tab last looked at, for the next time these open.
    private static String lastTab = GENERAL;
    // Null outside a world.
    private final AgentUiAccess access;
    private final TooManyAgentsClientSettings settings = TooManyAgentsClientSettings.get();
    private final BbSetup setup = BbSetup.get();
    private BbSetup.View bb = setup.view();
    private toomanyagents.screens.Screens.Browser browser;
    /** The bytes of browsing data screens keep, or -1 until measured. */
    private long browsingData = -1;
    private boolean measuring;
    /** When Clear was first clicked, so a second click within a few seconds clears. */
    private long clearArmedAt;
    /** While the folder dialog for downloads is open. */
    private boolean choosingDownloads;
    // Whether calls can be made, as Mouthpiece last said, and why it couldn't be asked.
    private toomanyagents.Mouthpiece.Status talk;
    private String talkProblem = "";
    private toomanyagents.MouthpiecePlugin.State mouthpiecePlugin;
    /** When Mouthpiece was last asked. */
    private long talkAskedAt;
    private String microphoneProblem = "";
    private toomanyagents.audio.EchoLibrary.State echo;
    private int echoPercent;
    private final MicrophoneMeter meter = new MicrophoneMeter();
    // The microphone is on for its meter, wherever that shows.
    private boolean testing, metered;
    private KeyMapping listening;
    // The default names' editor while it is open.
    private MultiLineEditBox names;
    // BB's providers and the world's mobs, once asked for.
    private JsonObject catalog;
    // BB's own steer-or-queue setting, once asked for.
    private Boolean steer;
    // The provider whose bow slots show, and each provider's models once asked for.
    private String bowProvider = "";
    private final Map<String, JsonObject> bowCatalogs = new java.util.HashMap<>();
    private final java.util.Set<String> bowCatalogsAsked = new java.util.HashSet<>();

    public TooManyAgentsSettingsScreen(AgentUiAccess access, Runnable back) {
        super(Component.literal("Too Many Agents settings"), back);
        this.access = access;
        // Setting up comes first until BB is connected.
        showTab(bb.ready() ? lastTab : GENERAL);
    }

    /** Opens on this tab, unless BB still needs setting up. */
    TooManyAgentsSettingsScreen on(String tab) {
        if (bb.ready()) showTab(tab);
        return this;
    }

    /** From outside the agent screens, such as the mods list: back returns to parent. */
    public static Screen open(Screen parent) {
        var client = Minecraft.getInstance();
        return new TooManyAgentsSettingsScreen(client.level != null && TooManyAgentsClient.inWorld() ? InventoryAgents.access() : null, backTo(parent));
    }

    @Override protected int preferredWidth() { return 360; }

    @Override protected void build() {
        metered = false;
        if (catalog == null && access != null) {
            catalog = new JsonObject();
            access.catalog().thenAccept(result -> minecraft.execute(() -> { catalog = result; rebuildForm(); }));
            access.backendConfig().thenAccept(config -> minecraft.execute(() -> {
                steer = AgentModels.object(config, "generalSettings").get("steerActiveThreadOnEnter").getAsBoolean();
                rebuildForm();
            }));
        }
        var all = ModSettings.list(access, providers());

        tab(GENERAL, Items.COMPASS, "item/compass_00");
        row("Too Many Agents " + BbSetup.version(), "", button("Updates…", this::updates, true));
        bbConnection();
        keyBinds();

        tab(VOICE, Items.GOAT_HORN, "item/goat_horn");
        voice(all);

        tab(INTERFACE, Items.PAINTING, "item/painting");
        if (steer != null) row("Messages to a working agent", "Whether messages to agents reach them immediately or wait for the turn to be over. Dictated messages and @mentions always steer.",
            dropdown(steer ? "steer" : "queue", List.of(new Choice("steer", "Steer"), new Choice("queue", "Queue")), v -> {
                steer = v.equals("steer");
                access.setSteerOnEnter(steer);
                rebuildForm();
            }, true));
        settings(all, ModSettings.Section.INTERFACE);

        tab(SCREENS, toomanyagents.screens.Screens.ITEM, "too_many_agents:item/screen");
        browser();
        settings(all, ModSettings.Section.SCREENS);

        tab(AGENTS, Items.ARMOR_STAND, "item/armor_stand");
        settings(all, ModSettings.Section.AGENTS);
        if (access != null) row("Restore archived agents", "Restores agents as they were in the world. Their conversations stay in BB until you delete them there.", button("Open archive…", () -> minecraft.gui.setScreen(new ArchiveScreen(access, backTo(this))), true));
        if (access != null) bowSlots();

        tab(PROJECT_AGENTS, Items.CRAFTING_TABLE, "block/crafting_table_front");
        note("Project agents are regular coding agents that you can manage in the game. They can't be hurt and don't interact with the world outside of screens and scripted behaviors.");
        settings(all, ModSettings.Section.PROJECT_AGENTS);
        if (access != null) projects();

        tab(WORLD_AGENTS, Items.GRASS_BLOCK, "block/grass_block_side");
        note("World agents see and play the game. Choose World agent on a new agent's page to spawn one.");
        settings(all, ModSettings.Section.WORLD_AGENTS);
        if (access != null) {
            var workspace = access.worldWorkspace();
            if (workspace != null) row("World workspace", "The folder world agents share on this computer.", button("Open folder", () -> {
                try { com.mojang.blaze3d.Blaze3D.openPath(java.nio.file.Files.createDirectories(workspace)); }
                catch (java.io.IOException failure) { feedback = "Could not open the world workspace: " + failure.getMessage(); rebuildForm(); }
            }, true));
            if (Players.guest() && all.stream().noneMatch(s -> s.section() == ModSettings.Section.WORLD_AGENTS && !s.locked().isBlank()))
                note("Their rules in this world are " + (Players.host("").isBlank() ? "set by the server." : Players.host("") + "'s."));
        }

        if (feedback.isBlank()) feedback = settings.error();
    }

    /** Whether you can talk with agents, how your microphone and voices behave, and dictation. Agents' voices are Mouthpiece's to set. */
    private void voice(List<ModSettings.Setting> all) {
        microphoneProblem = MicrophoneAccess.problem();
        boolean denied = microphoneProblem.startsWith(MicrophoneAccess.BLOCKED);
        if (!microphoneProblem.isEmpty()) status(denied ? MicrophoneAccess.BLOCKED : microphoneProblem, denied ? microphoneProblem : "", 0xFF5555, null);
        if (!bb.address().isBlank()) talk();
        keyBind(MUTE);
        // Then whether you talk with players: with neither them nor agents, most of the rest is of no use and hides.
        var players = all.stream().filter(s -> s.key().equals("playerVoices")).toList();
        settings(players, ModSettings.Section.VOICE);
        settings(all.stream().filter(s -> !players.contains(s)).toList(), ModSettings.Section.VOICE);
        if (toomanyagents.Calls.used()) echoLibrary();

        heading("Dictation");
        keyBind(DICTATE);
        if (!bb.address().isBlank()) row("Dictation settings", "Dictation uses the voice service chosen in BB (Codex by default).", openInBb("/settings/ai-services"));
    }

    private void talk() {
        if (talk == null) {
            if (talkProblem.isBlank()) status("Checking if you can talk with agents", "", 0xFFFF55, null);
            else status("Can't talk with agents", talkProblem, 0xFF5555, null);
        } else if (talk.missing() || toomanyagents.MouthpiecePlugin.state() == toomanyagents.MouthpiecePlugin.State.INSTALLING) getMouthpiece();
        else if (!talk.available()) status("Can't talk with agents", talk.problem(), 0xFF5555, openInBb(MOUTHPIECE));
        else {
            status("Voice mode installed", "Talk to agents (any provider) in game with a speech model on top.", 0x55FF55, value("Hold " + toomanyagents.Calls.talkKeys() + " on agent"));
            row("BB Plugin settings", "Change providers, give custom instructions to the speech model, etc.", openInBb(MOUTHPIECE));
        }
    }

    /** Mouthpiece isn't in BB. The row follows its installation. */
    private void getMouthpiece() {
        mouthpiecePlugin = toomanyagents.MouthpiecePlugin.state();
        Runnable install = () -> { toomanyagents.MouthpiecePlugin.install(); rebuildForm(); };
        switch (mouthpiecePlugin) {
            case IDLE -> status("Voice mode", "Talk to agents (any provider) in game with a speech model on top. Requires an additional bb plugin and uses Codex voice mode if you have a plan but can be used with other models through paid APIs", 0x555555,
                button("Get BB plugin", install, true));
            case INSTALLING -> status("Getting the BB plugin", "This takes up to a few minutes. You can close this and play.", 0xFFFF55, null);
            case FAILED -> status("Could not get the BB plugin", toomanyagents.MouthpiecePlugin.failure(), 0xFF5555, button("Try again", install, true));
        }
    }

    private void askMouthpiece() {
        talkAskedAt = System.currentTimeMillis();
        toomanyagents.Mouthpiece.status().whenComplete((status, failure) -> minecraft.execute(() -> {
            String problem = failure == null ? "" : Errors.sentence(failure);
            if (java.util.Objects.equals(status, talk) && problem.equals(talkProblem)) return;
            talk = status;
            talkProblem = problem;
            rebuildForm();
        }));
    }

    private Controls openInBb(String page) { return button("Open in BB…", () -> openBb(page), true); }
    private static void openBb(String page) { com.mojang.blaze3d.Blaze3D.openUri(java.net.URI.create(BbSetup.get().view().address() + page)); }
    /** Mouthpiece's settings, in BB. */
    static void openMouthpiece() { openBb(MOUTHPIECE); }

    /** A button that turns the microphone on, beside the slider that shows how loud it is. */
    private Controls tested(Controls slider) {
        return (x, width, y) -> {
            var test = new LabelButton(x, 0, 20, 20, Component.literal("Test microphone"), b -> testing = !testing) {
                @Override public void renderString(net.minecraft.client.gui.GuiGraphicsExtractor g, net.minecraft.client.gui.Font font, int color) {
                    Draw.pattern(g, VoiceSlots.SMALL_MIC, getX() + 6.5F, getY() + 5.5F, 1, testing ? 0xFFFFFFFF : 0xFF3F3F3F);
                }
            };
            place(test, y);
            metered = true;
            slider.place(x + 22, width - 22, y);
        };
    }

    /** Whether the microphone should be on for its meter. */
    public boolean testingMicrophone() { return testing && metered; }

    /** Echo cancellation is a library downloaded the first time the player talks, or from here. */
    private void echoLibrary() {
        echo = toomanyagents.audio.EchoLibrary.state();
        echoPercent = toomanyagents.audio.EchoLibrary.percent();
        String about = toomanyagents.audio.EchoLibrary.megabytes() + " MB download, fetched when you first use voice mode.";
        Runnable download = () -> { toomanyagents.audio.EchoLibrary.download(); rebuildForm(); };
        switch (echo) {
            case UNSUPPORTED -> status("No echo cancellation", toomanyagents.audio.EchoLibrary.CANT_RUN, 0xFFB347, null);
            case MISSING -> row("Echo cancellation", about, button("Download", download, true));
            case DOWNLOADING -> status("Downloading echo cancellation " + echoPercent + "%", about, 0xFFFF55, null);
            case FAILED -> status("Echo cancellation didn't download", toomanyagents.audio.EchoLibrary.failure(), 0xFF5555, button("Try again", download, true));
            case READY -> {
                String problem = toomanyagents.audio.VoiceAudio.get().echoProblem();
                if (!problem.isBlank()) status("Echo cancellation isn't working", problem, 0xFFB347, null);
            }
        }
    }

    /** One provider's summoning bow slots at a time, each a model and reasoning, in the order the bow charges through them. */
    private void bowSlots() {
        var providers = new LinkedHashMap<String, String>();
        if (catalog != null) for (var item : AgentModels.array(catalog, "providers")) {
            var provider = item.getAsJsonObject();
            if (!provider.has("available") || AgentModels.flag(provider, "available"))
                providers.put(AgentModels.text(provider, "id"), AgentModels.text(provider, "displayName"));
        }
        if (providers.isEmpty()) return;
        var order = providers.keySet().stream().sorted(java.util.Comparator.comparingInt(toomanyagents.ProviderMarks::order)).toList();
        if (!providers.containsKey(bowProvider)) bowProvider = order.getFirst();
        String provider = bowProvider;
        heading("Bow presets");
        row("Provider", "", dropdown(provider, order.stream().map(id -> new Choice(id, providers.get(id).isBlank() ? id : providers.get(id))).toList(),
            id -> { bowProvider = id; rebuildForm(); }, true));
        var bowCatalog = bowCatalogs.get(provider);
        if (bowCatalog == null) {
            // Asked once at a time; after a failure, asked again when the form next rebuilds.
            if (bowCatalogsAsked.add(provider)) access.discoveredCatalog(provider).whenComplete((result, failure) -> minecraft.execute(() -> {
                bowCatalogsAsked.remove(provider);
                if (result == null) return;
                bowCatalogs.put(provider, result);
                rebuildForm();
            }));
            return;
        }
        var offered = BowSlots.models(bowCatalog);
        if (offered.isEmpty()) {
            note(providers.get(provider) + " doesn't list its models, so the bow summons its default.");
            return;
        }
        var slots = BowSlots.of(provider, bowCatalog);
        var models = new ArrayList<Choice>();
        offered.forEach((id, model) -> models.add(new Choice(id, model.label())));
        for (int i = 0; i < slots.size(); i++) {
            int index = i;
            var slot = slots.get(i);
            // A new model keeps the slot's reasoning if it has it.
            var model = dropdown(slot.model(), models, id -> {
                var picked = offered.get(id);
                BowSlots.set(provider, bowCatalog, index, id, picked.choices().contains(slot.effort()) ? slot.effort() : picked.usual());
                rebuildForm();
            }, true);
            var efforts = offered.get(slot.model()).efforts();
            var effort = dropdown(slot.effort(), efforts.stream().map(e -> new Choice(e, e)).toList(),
                e -> { BowSlots.set(provider, bowCatalog, index, slot.model(), e); rebuildForm(); }, true);
            Controls remove = (x, width, y) -> place(Button.builder(Component.literal("-"), b -> { BowSlots.remove(provider, bowCatalog, index); rebuildForm(); })
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal("Remove"))).bounds(x, 0, width, 20).build(), y);
            var number = value(String.valueOf(i + 1));
            // Across the list's width, so model names and efforts read in full: 1 [model] [reasoning] [-]
            block(20, (x, width, y) -> {
                number.place(x, 10, y);
                // A model without reasoning levels takes the room its levels would.
                int left = x + 16, room = width - 16 - 22, split = efforts.isEmpty() ? room + 2 : room * 3 / 5;
                model.place(left, split - 2, y);
                if (!efforts.isEmpty()) effort.place(left + split, room - split, y);
                remove.place(x + width - 20, 20, y);
            });
        }
        if (slots.size() < BowSlots.MOST) item("Add slot", "", 0, () -> { BowSlots.add(provider, bowCatalog); rebuildForm(); });
    }

    /** Your projects, each opening its settings, and a new one. This world's and No project have none. */
    private void projects() {
        Runnable back = backTo(this);
        heading("Projects");
        for (var element : AgentModels.array(access.projects(), "projects")) {
            var project = element.getAsJsonObject();
            if (java.util.Set.of("world", "personal").contains(AgentModels.text(project, "kind"))) continue;
            String id = AgentModels.text(project, "id");
            item(AgentModels.text(project, "name"), folder(project), 0xFF000000 | toomanyagents.ProjectColor.rgb(toomanyagents.ProjectColor.of(project)),
                () -> minecraft.gui.setScreen(ProjectScreen.edit(access, id, back)));
        }
        item("New project", "", 0, () -> minecraft.gui.setScreen(ProjectScreen.create(access, back)));
        item("Import projects", "", 0, () -> minecraft.gui.setScreen(new ImportProjectsScreen(access, back)));
    }

    /** A project's folder on this computer, with the home folder as ~, or its first folder elsewhere. */
    private static String folder(JsonObject project) {
        String path = "";
        for (var element : AgentModels.array(project, "folders")) {
            var folder = element.getAsJsonObject();
            if (path.isEmpty() || folder.has("local") && folder.get("local").getAsBoolean()) path = AgentModels.text(folder, "path");
        }
        String home = System.getProperty("user.home");
        return !home.isEmpty() && path.startsWith(home) ? "~" + path.substring(home.length()) : path;
    }

    // Mod settings

    /** BB's providers by id and display name, or the usual two until BB lists them. */
    private Map<String, String> providers() {
        var providers = new LinkedHashMap<String, String>();
        if (catalog != null) for (var item : AgentModels.array(catalog, "providers"))
            providers.put(AgentModels.text(item.getAsJsonObject(), "id"), AgentModels.text(item.getAsJsonObject(), "displayName"));
        if (providers.isEmpty()) { providers.put("claude-code", "Claude"); providers.put("codex", "Codex"); }
        return providers;
    }

    /** One section's settings that apply. */
    private void settings(List<ModSettings.Setting> all, ModSettings.Section section) {
        for (var setting : all) if (setting.section() == section && setting.applies()) setting(setting);
    }

    /**
     * A setting's row. Its control saves each change; most rebuild the form, since other rows may follow a value, but a
     * stepper or text being typed in doesn't, so its reset button follows the value it holds now.
     */
    private void setting(ModSettings.Setting s) {
        var current = new JsonElement[] {s.value()};
        boolean enabled = s.locked().isBlank();
        Consumer<JsonElement> set = v -> change(s, current, v, true);
        Controls controls = switch (s.kind()) {
            case ModSettings.Toggle t -> checkbox(s.value().getAsBoolean(), v -> set.accept(new JsonPrimitive(v)), enabled);
            case ModSettings.Choice c -> dropdown(s.value().getAsString(),
                c.options().stream().map(o -> new Choice(o.id(), o.label(), o.enabled(), o.reason())).toList(), v -> set.accept(new JsonPrimitive(v)), enabled);
            case ModSettings.Range r when (r.max() - r.min()) / r.step() <= 32 -> {
                boolean metered = s.key().equals("quietestVoice");
                var slider = slider(s.value().getAsInt(), r.min(), r.max(), r.step(), r.shown(), v -> set.accept(new JsonPrimitive(v)), enabled, metered ? meter : null);
                yield metered ? tested(slider) : slider;
            }
            case ModSettings.Range r -> stepper(s.value().getAsInt(), r.min(), r.max(), r.step(), v -> change(s, current, new JsonPrimitive(v), false), enabled);
            case ModSettings.Mobs m -> mobsDropdown(strings(s.value()), mobs(), chosen -> change(s, current, array(chosen), false), enabled);
            case ModSettings.Names n -> button(names != null ? "Close" : "Edit " + s.value().getAsJsonArray().size() + " names…",
                () -> { names = names != null ? null : namesEditor(s, current); rebuildForm(); }, enabled);
        };
        row(s.label(), s.description(), s.locked(), controls,
            new Reset(() -> current[0].equals(s.defaultValue()), shown(s, s.defaultValue()), () -> { names = null; change(s, current, s.defaultValue(), true); }));
        if (s.kind() instanceof ModSettings.Names && names != null) {
            note("One name per line. Clear the box to use the built-in names.");
            block(100, (x, width, y) -> { names.setX(x); names.setWidth(width); place(names, y); });
        }
    }

    private void change(ModSettings.Setting s, JsonElement[] current, JsonElement value, boolean rebuild) {
        current[0] = value;
        // A world's gamerule changes on its server thread.
        s.change(value).whenComplete((done, failure) -> minecraft.execute(() -> {
            if (rebuild || failure != null) rebuildForm();
            if (failure != null) feedback = "Could not change " + s.label() + ": " + Errors.sentence(failure);
        }));
    }

    /** How a value reads, for a reset button's tooltip. */
    private static String shown(ModSettings.Setting s, JsonElement value) {
        return switch (s.kind()) {
            case ModSettings.Toggle t -> value.getAsBoolean() ? "On" : "Off";
            case ModSettings.Choice c -> c.options().stream().filter(o -> o.id().equals(value.getAsString())).map(ModSettings.Option::label).findFirst().orElse(value.getAsString());
            case ModSettings.Range r -> r.shown().apply(value.getAsInt());
            case ModSettings.Mobs m -> {
                var mobs = strings(value);
                yield mobs.size() > 4 ? mobs.size() + " mobs" : String.join(", ", mobs.stream().map(Composer::mobLabel).toList());
            }
            case ModSettings.Names n -> "the built-in names";
        };
    }

    /** Without a world there's no mob list, so those that work well are offered. */
    private List<String> mobs() {
        var mobs = new java.util.TreeSet<String>();
        if (catalog != null) for (var mob : AgentModels.array(catalog, "allMobs")) mobs.add(mob.getAsString());
        if (mobs.isEmpty()) mobs.addAll(StarterAgents.GOOD_MOBS);
        return List.copyOf(mobs);
    }

    /** Made each time the names open, and kept while they are, so a rebuild leaves what is being typed as it is. */
    private MultiLineEditBox namesEditor(ModSettings.Setting s, JsonElement[] current) {
        // Filling the box leaves it scrolled to its last line, so start it at the top.
        //? if >=1.21.6 {
        var box = MultiLineEditBox.builder().setPlaceholder(Component.empty()).build(font, 100, 100, Component.literal("Default names"));
        box.setValue(String.join("\n", strings(s.value())));
        box.setScrollAmount(0);
        //?} else {
        /*var box = new MultiLineEditBox(font, 0, 0, 100, 100, Component.empty(), Component.literal("Default names")) {{
            setValue(String.join("\n", strings(s.value())));
            setScrollAmount(0);
        }};
        *///?}
        box.setValueListener(value -> change(s, current, array(value.lines().toList()), false));
        return box;
    }

    private static List<String> strings(JsonElement values) {
        var result = new ArrayList<String>();
        values.getAsJsonArray().forEach(v -> result.add(v.getAsString()));
        return result;
    }

    private static JsonArray array(List<String> values) {
        var array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    // Keys

    /** The mod's own keys, set here as in Minecraft's key binds. Escape unbinds. */
    private static final List<Link> LINKS = List.of(new Link("Website", java.net.URI.create("https://toomanyagents.net")),
        new Link(AboutPopup.STAR, "Star on GitHub", toomanyagents.TooManyAgents.github("")),
        new Link(AboutPopup.HEART, "Support on Ko-fi", toomanyagents.TooManyAgents.SUPPORT));
    private static final List<String> KEYS = List.of("Agent key", "Open chat interface");
    // On the Voice tab, beside what they go with.
    private static final String DICTATE = "Talk to agent", MUTE = "Mute or speak";

    /** The mod's keys but for the Voice tab's, those in KEYS first and in its order. */
    private void keyBinds() {
        var keys = java.util.Arrays.stream(minecraft.options.keyMappings).filter(key -> key.getCategory().equals(Keys.CATEGORY) && !List.of(DICTATE, MUTE).contains(key.getName()))
            .sorted(java.util.Comparator.comparingInt(key -> KEYS.contains(key.getName()) ? KEYS.indexOf(key.getName()) : KEYS.size())).toList();
        for (var key : keys) keyBind(key);
    }

    private void keyBind(String name) {
        for (var key : minecraft.options.keyMappings) if (key.getName().equals(name)) keyBind(key);
    }

    private void keyBind(KeyMapping key) {
        Component shown = key == listening
            ? Component.literal("> ").append(key.getTranslatedKeyMessage().copy().withStyle(ChatFormatting.UNDERLINE)).append(" <").withStyle(ChatFormatting.YELLOW)
            : key.getTranslatedKeyMessage();
        row(Component.translatable(key.getName()).getString(), switch (key.getName()) {
                case "Agent key" -> "Modifier key for agent and chat interface shortcuts. Hold and right click to spawn an agent, left click to archive one.";
                case DICTATE -> "Hold to use speech-to-text with an agent you are looking at. Hold and look at multiple to address them all.";
                default -> "";
            },
            (x, width, y) -> place(Button.builder(shown, b -> { listening = key; rebuildForm(); }).bounds(x, 0, width, 20).build(), y),
            new Reset(key::isDefault, key.getDefaultKey().getDisplayName().getString(), () -> {
                key.setToDefault();
                minecraft.options.save();
                KeyMapping.resetMapping();
                rebuildForm();
            }));
    }

    //? if >=1.21.9 {
    @Override public boolean keyPressed(KeyEvent event) {
        if (listening == null) return super.keyPressed(event);
        listening.setKey(event.key() == InputConstants.KEY_ESCAPE ? InputConstants.UNKNOWN : InputConstants.getKey(event));
    //?} else {
    /*@Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (listening == null) return super.keyPressed(key, scan, modifiers);
        listening.setKey(key == InputConstants.KEY_ESCAPE ? InputConstants.UNKNOWN : InputConstants.getKey(key, scan));
    *///?}
        minecraft.options.save();
        KeyMapping.resetMapping();
        listening = null;
        rebuildForm();
        return true;
    }

    private void updates() {
        toomanyagents.update.Updates.open(this);
    }

    // BB

    /** The mod's own BB: how it is doing, whether it outlives the game, and where the BB desktop app finds it. */
    private void bbConnection() {
        String about = "BB (getbb.app) runs on your computer and connects Minecraft to your coding agents.";
        if (bb.action() == BbSetup.Action.DOWNLOAD) {
            row("Agent runtime", about, button("Download…", () -> DownloadPrompt.agents(this), true));
        } else if (bb.action() == BbSetup.Action.UPDATE_MOD) {
            status("Agents need a mod update", bb.message(), 0xFFB347, button("Update…", this::updates, true));
        } else if (bb.action() == BbSetup.Action.RETRY) {
            status("Agent setup failed", bb.message(), 0xFF5555, button("Try again", () -> {
                setup.retry();
                DownloadPrompt.agents(this);
            }, true));
        } else if (bb.phase() == BbSetup.Phase.WAITING) {
            status("Waiting to install agents", bb.message(), 0xFFFF55, button("Show progress", () -> DownloadPrompt.agents(this), true));
        } else status(bb.message(), about, bb.ready() ? 0x55FF55 : bb.busy() ? 0xFFFF55 : 0xFF5555,
            bb.busy() ? button("Show progress", () -> DownloadPrompt.agents(this), true)
                : bb.address().isBlank() ? null
                : button("Open BB…", () -> com.mojang.blaze3d.Blaze3D.openUri(java.net.URI.create(bb.address())), true));
        row("Keep BB running", "Keep the BB server running in the background after closing Minecraft so you can keep up with agents in the BB app.",
            checkbox(setup.keepRunning(), keep -> {
                try { setup.keepRunning(keep); }
                catch (java.io.IOException failure) { feedback = "Could not change Keep BB running: " + Errors.sentence(failure); }
                rebuildForm();
            }, true));
    }

    /** Screens show pages in a browser downloaded only when the player says so. */
    private void browser() {
        if (browser == null) toomanyagents.screens.Screens.refreshBrowser();
        browser = toomanyagents.screens.Screens.browser();
        String about = "Screens show pages in Chromium, which downloads once you choose to use them.";
        Runnable show = () -> toomanyagents.screens.ScreenViews.downloadBrowser(this);
        switch (browser.phase()) {
            case UPDATE_MOD -> status("Browser needs a mod update", browser.state(), 0xFFB347, button("Update…", this::updates, true));
            case WAITING -> status("Waiting to install browser", browser.state(), 0xFFFF55, button("Show progress", show, true));
            case DOWNLOADING, UNPACKING, STARTING -> status(browser.state(), about, 0xFFFF55, button("Show progress", show, true));
            case DOWNLOAD_FAILED -> status("Browser setup failed", browser.state(), 0xFF5555, button("Try again", show, true));
            case NOT_DOWNLOADED, UPDATE -> row("Browser", about, button(browser.download(), show, true));
            default -> row("Browser", about, value(browser.state()));
        }
        var client = toomanyagents.TooManyAgentsClientSettings.get();
        row("Keep sign-ins", "Whether screens stay signed in to sites after you quit Minecraft. Until you quit also removes the sign-ins saved so far. A change applies when Minecraft next starts.",
            dropdown(client.keepSignIns(), List.of(new Choice("always", "Always"), new Choice("session", "Until you quit")), keep -> {
                client.setKeepSignIns(keep);
                rebuildForm();
            }, true),
            new Reset(() -> client.keepSignIns().equals("always"), "Always", () -> { client.setKeepSignIns("always"); rebuildForm(); }));
        browsingData();
        downloads();
    }

    /** Clearing takes a second click, since it signs screens out of every site. */
    private void browsingData() {
        if (toomanyagents.screens.Screens.clearWaiting()) {
            row("Browsing data", "Some of it goes only when Minecraft next starts.", value("Cleared"));
            return;
        }
        if (browsingData < 0 && !measuring) {
            measuring = true;
            java.util.concurrent.CompletableFuture.supplyAsync(toomanyagents.screens.Screens::browsingDataSize).thenAccept(size -> minecraft.execute(() -> {
                measuring = false;
                browsingData = size;
                rebuildForm();
            }));
        }
        boolean armed = System.currentTimeMillis() - clearArmedAt < 3000;
        String clear = armed ? "Click again to clear" : browsingData > 0 ? "Clear " + bytes(browsingData) : "Clear";
        row("Browsing data", "Sign-ins, site data, history and cache that screens keep.", button(clear, this::clearClicked, true));
    }

    private void clearClicked() {
        long since = System.currentTimeMillis() - clearArmedAt;
        if (since >= 3000) clearArmedAt = System.currentTimeMillis();
        // A double click isn't a second thought.
        else if (since >= 400) {
            clearArmedAt = 0;
            try { browsingData = toomanyagents.screens.Screens.clearBrowsingData() ? -1 : 0; }
            catch (java.io.IOException failure) { feedback = "Could not clear browsing data: " + Errors.sentence(failure); }
        }
        rebuildForm();
    }

    private static String bytes(long size) {
        return size >= 1_000_000_000 ? String.format(java.util.Locale.ROOT, "%.1f GB", size / 1e9) : Math.max(1, Math.round(size / 1e6)) + " MB";
    }

    /** Where screens save the files pages download, chosen like a project's folder. Chat links to each download's folder. */
    private void downloads() {
        var client = toomanyagents.TooManyAgentsClientSettings.get();
        var folder = client.downloadsFolder();
        row("Downloads", "Where screens save the files pages download.", button(ProjectScreen.home(folder.toString()), () -> {
            choosingDownloads = true;
            rebuildForm();
            FolderDialog.choose("Downloads folder", folder.toString()).thenAccept(path -> {
                choosingDownloads = false;
                if (path != null && !path.isBlank()) client.setDownloadsFolder(java.nio.file.Path.of(path).toString());
                rebuildForm();
            });
        }, !choosingDownloads), new Reset(client::downloadsFolderIsDefault, "Downloads", () -> { client.setDownloadsFolder(""); rebuildForm(); }));
    }

    @Override protected String tabHeading(String tab) { return tab.equals(GENERAL) ? NAME : tab; }
    @Override protected List<Link> links() { return LINKS; }
    @Override protected String titleNote(String title) { return title.equals(NAME) ? BbSetup.version() : ""; }

    @Override public void tick() {
        super.tick();
        // The browser row follows its download.
        if (browser != null && !toomanyagents.screens.Screens.browser().equals(browser)) rebuildForm();
        // Mouthpiece can be installed, and what it needs fixed, outside the game, so it is asked again every few seconds.
        if (!bb.address().isBlank() && System.currentTimeMillis() - talkAskedAt > 5000) askMouthpiece();
        if (mouthpiecePlugin != null && toomanyagents.MouthpiecePlugin.state() != mouthpiecePlugin) {
            // Asked afresh, since what it last said is from before.
            mouthpiecePlugin = null;
            talk = null;
            talkProblem = "";
            askMouthpiece();
            rebuildForm();
        }
        if (!MicrophoneAccess.problem().equals(microphoneProblem)) rebuildForm();
        // The echo cancellation row follows its download.
        if (echo != null && (toomanyagents.audio.EchoLibrary.state() != echo || toomanyagents.audio.EchoLibrary.percent() != echoPercent)) rebuildForm();
        // Clear asks for its second click only for a few seconds.
        if (clearArmedAt != 0 && System.currentTimeMillis() - clearArmedAt >= 3000) { clearArmedAt = 0; rebuildForm(); }
        var latest = setup.view();
        if (!latest.equals(bb)) {
            bb = latest;
            rebuildForm();
        }
    }

    @Override public void onClose() {
        lastTab = shownTab();
        leave();
    }
}
