package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.Path;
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
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import toomanyagents.BbSetup;
import toomanyagents.DevelopmentClient;
import toomanyagents.ModSettings;
import toomanyagents.StarterAgents;
import toomanyagents.TooManyAgentsClient;
import toomanyagents.TooManyAgentsClientSettings;
import toomanyagents.stations.Stations;

/** The mod's BB connection and links, installation-wide preferences, its keys and this world's agent rules. Each change saves at once. */
public final class TooManyAgentsSettingsScreen extends SettingsFormScreen {
    private static final String OVERVIEW = "Too Many Agents", CHAT = "Chat", DISPLAY = "Display", SCREENS = "Screens", CONTROLS = "Controls", NEW_AGENTS = "New agents",
        MOBS = "Mobs and names", WORLD = "This world";
    // The tab last looked at, for the next time these open.
    private static String lastTab = OVERVIEW;
    // Null outside a world.
    private final AgentUiAccess access;
    private final TooManyAgentsClientSettings settings = TooManyAgentsClientSettings.get();
    private final BbSetup setup = BbSetup.get();
    private BbSetup.View bb = setup.view();
    private toomanyagents.screens.Screens.Browser browser;
    private String bbPath = BbSetup.locationLabel(bb.cli());
    private long bbPathApplyAt;
    private boolean confirmInstall;
    private KeyMapping listening;
    // The default names' editor while it is open.
    private MultiLineEditBox names;
    // BB's providers and the world's mobs, once asked for.
    private JsonObject catalog;

    public TooManyAgentsSettingsScreen(AgentUiAccess access, Runnable back) {
        super(Component.literal("Too Many Agents settings"), back);
        this.access = access;
        // Setting up comes first until BB is connected.
        showTab(bb.ready() ? lastTab : OVERVIEW);
    }

    /** From outside the agent screens, such as the mods list: back returns to parent. */
    public static Screen open(Screen parent) {
        var client = Minecraft.getInstance();
        return new TooManyAgentsSettingsScreen(client.level != null && TooManyAgentsClient.inWorld() ? InventoryAgents.access() : null, backTo(parent));
    }

    @Override protected int preferredWidth() { return 360; }

    @Override protected void build() {
        if (catalog == null && access != null) {
            catalog = new JsonObject();
            access.catalog().thenAccept(result -> minecraft.execute(() -> { catalog = result; rebuildForm(); }));
        }
        var all = ModSettings.list(access, providers());

        tab(OVERVIEW, new ItemStack(Stations.STATION_ITEM.get()));
        bbConnection();
        versions();
        row("Website", "", button("toomanyagents.net", () -> net.minecraft.Util.getPlatform().openUri("https://toomanyagents.net"), true));
        if (!DevelopmentClient.enabled()) connectionDetails();

        tab(CHAT, new ItemStack(Items.WRITABLE_BOOK));
        settings(all, ModSettings.Section.CHAT);

        tab(DISPLAY, new ItemStack(Items.PAINTING));
        settings(all, ModSettings.Section.DISPLAY);

        tab(SCREENS, new ItemStack(toomanyagents.screens.Screens.ITEM.get()));
        browser();
        settings(all, ModSettings.Section.SCREENS);

        tab(CONTROLS, new ItemStack(Items.COMPARATOR));
        keyBinds();

        tab(NEW_AGENTS, new ItemStack(Stations.SUMMONING_ROD.get()));
        settings(all, ModSettings.Section.NEW_AGENTS);

        tab(MOBS, new ItemStack(Items.NAME_TAG));
        settings(all, ModSettings.Section.MOBS);

        if (access != null) {
            tab(WORLD, new ItemStack(Items.GRASS_BLOCK));
            settings(all, ModSettings.Section.WORLD);
            if (Players.guest() && all.stream().noneMatch(s -> s.section() == ModSettings.Section.WORLD && !s.locked().isBlank()))
                note("Undoing creative agents' turns, agent working distance, keep inventory, respawn, hostile mobs and how many of each thing a player may have are "
                    + (Players.host("").isBlank() ? "set by the server." : Players.host("") + "'s."));
            row("Archived agents", "Bring back agents you have archived in this world.",
                button("Open archive…", () -> minecraft.setScreen(new ArchiveScreen(access, backTo(this))), true));
        }

        if (feedback.isBlank()) feedback = settings.error();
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
            case ModSettings.Range r when (r.max() - r.min()) / r.step() <= 32 ->
                slider(s.value().getAsInt(), r.min(), r.max(), r.step(), r.shown(), v -> set.accept(new JsonPrimitive(v)), enabled);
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

    /** Without a world there's no mob list, so the starter mobs are offered. */
    private List<String> mobs() {
        var mobs = new java.util.TreeSet<String>();
        if (catalog != null) for (var mob : AgentModels.array(catalog, "allMobs")) mobs.add(mob.getAsString());
        if (mobs.isEmpty()) mobs.addAll(StarterAgents.MOBS);
        return List.copyOf(mobs);
    }

    /** Made each time the names open, and kept while they are, so a rebuild leaves what is being typed as it is. */
    private MultiLineEditBox namesEditor(ModSettings.Setting s, JsonElement[] current) {
        // Filling the box leaves it scrolled to its last line, so start it at the top.
        var box = new MultiLineEditBox(font, 0, 0, 100, 100, Component.empty(), Component.literal("Default names")) {{
            setValue(String.join("\n", strings(s.value())));
            setScrollAmount(0);
        }};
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
    private void keyBinds() {
        for (var key : minecraft.options.keyMappings) {
            if (!key.getCategory().equals("Too Many Agents")) continue;
            Component shown = key == listening
                ? Component.literal("> ").append(key.getTranslatedKeyMessage().copy().withStyle(ChatFormatting.UNDERLINE)).append(" <").withStyle(ChatFormatting.YELLOW)
                : key.getTranslatedKeyMessage();
            row(Component.translatable(key.getName()).getString(), switch (key.getName()) {
                    case "Agent key" -> "Hold and press a number to open that agent's chat, or scroll to one and let go. Hold and right-click a block to spawn an agent there. In the chats, hold it to use the lettered settings.";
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
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (listening == null) return super.keyPressed(key, scan, modifiers);
        minecraft.options.setKey(listening, key == GLFW.GLFW_KEY_ESCAPE ? InputConstants.UNKNOWN : InputConstants.getKey(key, scan));
        KeyMapping.resetMapping();
        listening = null;
        rebuildForm();
        return true;
    }

    // BB

    private void bbConnection() {
        var open = bb.instances().stream().filter(i -> i.id().equals(bb.instanceId()) && !i.url().isBlank()).findFirst();
        // Green when connected, yellow while setup works, red when it needs attention.
        status(bb.message(), bb.ready() ? 0x55FF55 : bb.busy() || bb.action() == BbSetup.Action.WAIT ? 0xFFFF55 : 0xFF5555, open.isEmpty() ? null
            : button("Open BB settings…", () -> net.minecraft.Util.getPlatform().openUri(java.net.URI.create(open.get().url()).resolve("/settings")), true));
        if (DevelopmentClient.enabled()) return;
        String installLabel = setup.development() ? "Reload plugin…" : bb.pluginVersion().isBlank() ? "Install plugin…" : "Reinstall plugin…";
        boolean enabled = !bb.busy() && bb.action() != BbSetup.Action.WAIT;
        // Every running BB, plus the saved one while it isn't running. The saved choice stays until the player switches.
        var choices = new ArrayList<>(bb.instances().stream().map(i -> new Choice(i.id(), i.label())).toList());
        if (!bb.instanceId().isBlank() && bb.instances().stream().noneMatch(i -> i.id().equals(bb.instanceId())))
            choices.add(new Choice(bb.instanceId(), bb.label().isBlank() ? "Saved BB" : bb.label()));
        choices.sort(java.util.Comparator.comparing(Choice::label));
        if (choices.size() > 1)
            row("Use BB", "Which BB on this computer Minecraft connects to.", dropdown(bb.instanceId(), choices, setup::select, enabled));
        if (bb.bbNotFound()) {
            note("Install and open BB on this computer, then return here. Minecraft will connect automatically. Agents can still run on BB's other machines.");
            row("", "", button("Get BB…", () -> net.minecraft.Util.getPlatform().openUri(java.net.URI.create("https://getbb.app/")), true));
        } else if (bb.action() == BbSetup.Action.RESTORE && !confirmInstall) {
            row("", "", button(installLabel, () -> { confirmInstall = true; rebuildForm(); }, enabled));
        }
        if (bb.action() == BbSetup.Action.RESTORE) confirmation(enabled);
        if (bb.needsLocation()) bbLocation(enabled);
    }

    // Confirmation shows beside whichever install button asked for it.
    private void confirmation(boolean enabled) {
        if (!confirmInstall) return;
        note((setup.development() ? "Reload the plugin from this checkout?" : "Install the bundled Too Many Agents plugin " + BbSetup.version() + "?")
            + " Agents' Minecraft actions will stop briefly. Your world stays open.");
        if (!bb.pluginVersion().isBlank() && !bb.pluginVersion().equals(BbSetup.version()))
            note("This replaces plugin version " + bb.pluginVersion() + " with " + BbSetup.version() + ".");
        row("", "", buttons(setup.development() ? "Reload plugin" : "Install plugin", () -> { confirmInstall = false; setup.install(); rebuildForm(); },
            "Cancel", () -> { confirmInstall = false; rebuildForm(); }, enabled));
    }

    /** Screens show pages in a browser downloaded, about 150 MB, only when the player says so. */
    private void browser() {
        browser = toomanyagents.screens.Screens.browser();
        String about = "Screens show pages in a browser of about 150 MB, downloaded only when you choose to.";
        if (browser.download() == null) row("Browser", about, value(browser.state()));
        else row("Browser", about, button(browser.download(), () -> { toomanyagents.screens.Screens.downloadBrowser(); rebuildForm(); }, true));
    }

    private void versions() {
        row("Mod version", "", value(BbSetup.version()));
        row("Plugin version", "The Too Many Agents plugin BB is running.", value(bb.pluginVersion().isBlank() ? "Not connected" : bb.pluginVersion()));
    }

    /** For when the connection needs fixing: where BB keeps its data, putting the plugin back, and where BB is. */
    private void connectionDetails() {
        boolean enabled = !bb.busy() && bb.action() != BbSetup.Action.WAIT;
        if (!bb.label().isBlank()) row("BB data location", "", value(bb.label()));
        if (bb.action() != BbSetup.Action.RESTORE) {
            if (!confirmInstall) row("Plugin", "Put this mod's own plugin back into BB.",
                button(setup.development() ? "Reload plugin…" : "Reinstall plugin…", () -> { confirmInstall = true; rebuildForm(); }, enabled && !bb.cli().isBlank()));
            confirmation(enabled);
        }
        if (!bb.needsLocation()) bbLocation(enabled);
    }

    private void bbLocation(boolean enabled) {
        row("BB app location", "Paste the path to BB here if Minecraft can't find it, or drop the app on this window.",
            field(bbPath, 4096, value -> { bbPath = value; bbPathApplyAt = System.currentTimeMillis() + 700; }, enabled));
    }

    private void useBbPath() {
        bbPathApplyAt = 0;
        if (!bbPath.equals(BbSetup.locationLabel(setup.view().cli()))) setup.chooseCli(bbPath);
    }

    @Override public void onFilesDrop(List<Path> files) {
        if (!DevelopmentClient.enabled() && files.size() == 1 && !bb.busy()) {
            bbPath = files.getFirst().toString(); useBbPath(); rebuildForm();
        }
    }

    @Override public void tick() {
        super.tick();
        if (bbPathApplyAt != 0 && System.currentTimeMillis() >= bbPathApplyAt && !setup.view().busy()) useBbPath();
        // The browser row follows its download.
        if (browser != null && !toomanyagents.screens.Screens.browser().equals(browser)) rebuildForm();
        var latest = setup.view();
        if (!latest.equals(bb)) {
            boolean unchanged = bbPath.equals(BbSetup.locationLabel(bb.cli()));
            bb = latest;
            if (unchanged) bbPath = BbSetup.locationLabel(bb.cli());
            rebuildForm();
        }
    }

    @Override public void onClose() {
        if (bbPathApplyAt != 0) useBbPath();
        lastTab = shownTab();
        leave();
    }
}
