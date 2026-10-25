package toomanyagents.ui;

import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.network.chat.Component;
import toomanyagents.TooManyAgentsClientSettings;
import toomanyagents.BbSetup;
import toomanyagents.DevelopmentClient;

/** Installation-wide preferences; each change saves immediately. */
public final class TooManyAgentsSettingsScreen extends SettingsFormScreen {
    private final Screen parent;
    private final AgentUiAccess access;
    private final TooManyAgentsClientSettings settings = TooManyAgentsClientSettings.get();
    private final BbSetup setup = BbSetup.get();
    private BbSetup.View bb = setup.view();
    private String bbPath = BbSetup.locationLabel(bb.cli());
    private long bbPathApplyAt;
    private boolean details, confirmInstall;

    public TooManyAgentsSettingsScreen(Screen parent) { this(parent, null); }
    /** With access (from inside a world), the screen also links to this world's archive. */
    public TooManyAgentsSettingsScreen(Screen parent, AgentUiAccess access) {
        super(Component.literal("Too Many Agents settings"));
        this.parent = parent;
        this.access = access;
    }

    /** In a world, the mod settings open beside the agent sidebar instead of on their own. */
    public static Screen open(Screen parent) {
        var client = Minecraft.getInstance();
        return client.level != null && client.hasSingleplayerServer() ? AgentWorkspaceScreen.modSettings() : new TooManyAgentsSettingsScreen(parent);
    }

    @Override protected String heading() { return "Mod settings"; }

    @Override protected void init() {
        begin();
        bbConnection();
        section("Notifications");
        toggle("Notification sound", settings.notificationSound(), v -> { settings.setNotificationSound(v); rebuildForm(); }, true)
            .setTooltip(Tooltip.create(Component.literal("A quiet sound for a new unread reply or request for attention.")));
        toggle("Agent messages in chat", settings.showAgentCommunication(), v -> { settings.setShowAgentCommunication(v); rebuildForm(); }, true)
            .setTooltip(Tooltip.create(Component.literal("Show short summaries of delivered agent messages. Full messages stay in their conversations. This does not change who can communicate.")));
        section("Display");
        toggle("Agent faces", settings.agentFaces(), v -> { settings.setAgentFaces(v); rebuildForm(); }, true)
            .setTooltip(Tooltip.create(Component.literal("Show this world's agents along the left edge while you play. The border shows each agent's project and status.")));
        toggle("Agents in inventory", settings.inventoryAgents(), v -> { settings.setInventoryAgents(v); rebuildForm(); }, true)
            .setTooltip(Tooltip.create(Component.literal("Show the agents sidebar and the open chat beside your inventory.")));
        toggle("Modern chat font", settings.modernChatFont(), v -> { settings.setModernChatFont(v); rebuildForm(); }, true)
            .setTooltip(Tooltip.create(Component.literal("Set the chat and the message box in Inter, and code in JetBrains Mono.")));
        // Cycles like Minecraft's own GUI scale button through the sizes that differ at this GUI scale:
        // click for the next, shift-click for the previous.
        int gui = (int) minecraft.getWindow().getGuiScale(), smallest = gui - Math.min(gui, 2);
        var panelSize = CycleButton.<Integer>builder(steps -> Component.literal(
                (steps == 0 ? "Same as GUI" : steps + " smaller") + " (scale " + InventoryAgents.panelGuiScale(gui, steps) + ")"))
            .withValues(java.util.stream.IntStream.rangeClosed(0, smallest).boxed().toList())
            .withInitialValue(Math.min(settings.panelScaleStep(), smallest))
            .displayOnlyValue()
            .create(controlX, 0, controlWidth, 20, Component.literal("Panel size"), (button, steps) -> settings.setPanelScaleStep(steps));
        place(panelSize, row("Panel size"))
            .setTooltip(Tooltip.create(Component.literal("How many steps below Minecraft's GUI scale the chat and sidebar text draw. Agent faces draw one step larger. Nothing goes below scale 2.")));
        section("World agents");
        var distance = new AbstractSliderButton(controlX, 0, controlWidth, 20, Component.empty(),
                (settings.agentWorkingDistance() / 16.0 - 1) / 5) {
            { updateMessage(); }
            private int chunks() { return 1 + (int) Math.round(value * 5); }
            @Override protected void updateMessage() {
                setMessage(Component.literal(chunks() + (chunks() == 1 ? " chunk" : " chunks")));
            }
            @Override protected void applyValue() {
                int blocks = chunks() * 16;
                if (blocks != settings.agentWorkingDistance()) settings.setAgentWorkingDistance(blocks);
            }
        };
        place(distance, row("Render distance"))
            .setTooltip(Tooltip.create(Component.literal("How far world agents can see and keep active while working. Higher values use more resources.")));
        section("New agents");
        note("World agents");
        int y = columns(3, "Behavior", "Game mode");
        dropdown(column(3, 0), columnWidth(3), y, settings.worldBehavior(), options("stand", "Stand", "wander", "Wander", "follow", "Follow me"),
            v -> { settings.setWorldBehavior(v); rebuildForm(); }, true);
        dropdown(column(3, 1), columnWidth(3), y, settings.worldMode(),
            java.util.Arrays.stream(toomanyagents.BodySettings.Mode.values()).map(m -> new Choice(m.id, m.label)).toList(),
            v -> { settings.setWorldMode(v); rebuildForm(); }, true);
        next(y);
        note("Project agents (station agents follow their station)");
        behaviorRow(settings.behaviors(), (state, behavior) -> {
            var all = settings.behaviors();
            // Standing is no behavior.
            if (AgentModels.text(behavior, "type").equals("stand")) all.remove(state); else all.add(state, behavior);
            settings.setBehaviors(all);
            rebuildForm();
        }, true);
        section("More");
        action("Providers", "Agent providers…", () -> minecraft.setScreen(new ProviderSettingsScreen(back(), access)), true);
        action("Key binds", "Minecraft key binds…", () -> minecraft.setScreen(new KeyBindsScreen(back(), minecraft.options)), true);
        if (access != null) action("Archive", "Archive…", () -> minecraft.setScreen(new ArchiveScreen(access, back())), true);
        feedback = settings.error();
        done();
    }

    private void bbConnection() {
        section("BB connection");
        note(bb.message());
        if (DevelopmentClient.enabled()) return;
        String installLabel = setup.development() ? "Reload plugin…" : bb.pluginVersion().isBlank() ? "Install plugin…" : "Reinstall plugin…";
        boolean enabled = !bb.busy() && bb.action() != BbSetup.Action.WAIT;
        if (bb.instances().size() > 1) {
            choice("Use BB", bb.instanceId(), bb.instances().stream()
                .map(i -> new Choice(i.id(), i.label())).toList(), setup::select, enabled);
        } else if (bb.instances().size() == 1 && !bb.instanceId().equals(bb.instances().getFirst().id())) {
            // Keep the saved choice until the user deliberately switches installations.
            action("BB found", "Use detected BB", () -> setup.select(bb.instances().getFirst().id()), enabled);
        }
        if (bb.bbNotFound()) {
            note("Install and open BB, then return here. Minecraft will connect automatically.");
            action("", "Get BB…", () -> net.minecraft.Util.getPlatform().openUri(java.net.URI.create("https://getbb.app/")), true);
        } else if (bb.action() == BbSetup.Action.ALLOW_UPDATES) {
            note("Let this mod install and update its Too Many Agents plugin in BB.");
            action("", "Allow plugin installation and updates", () -> setup.automatic(true), enabled);
        } else if (bb.action() == BbSetup.Action.RESTORE && !confirmInstall) {
            action("", installLabel, () -> { confirmInstall = true; rebuildForm(); }, enabled);
        }
        action("", details ? "Hide connection details" : "Connection details…", () -> { details = !details; rebuildForm(); }, true);
        if (details) {
            if (setup.development()) value("Plugin source", "This checkout (development)");
            else toggle("Plugin auto-updates", bb.automatic(), setup::automatic, enabled)
                .setTooltip(Tooltip.create(Component.literal("Allow this mod to install and update its Too Many Agents plugin in the selected BB.")));
            value("Mod version", BbSetup.version());
            value("Plugin version", bb.pluginVersion().isBlank() ? "Not connected" : bb.pluginVersion());
            bb.instances().stream().filter(i -> i.id().equals(bb.instanceId())).findFirst()
                .ifPresent(i -> value("BB data location", i.label()));
            if (!confirmInstall && bb.action() != BbSetup.Action.RESTORE)
                action("Plugin", installLabel, () -> { confirmInstall = true; rebuildForm(); }, enabled && !bb.cli().isBlank());
        }
        if (confirmInstall) {
            note((setup.development() ? "Reload the plugin from this checkout?" : "Install the bundled Too Many Agents plugin " + BbSetup.version() + "?")
                + " Agents’ Minecraft actions will stop briefly. Your world stays open.");
            if (!bb.pluginVersion().isBlank() && !bb.pluginVersion().equals(BbSetup.version()))
                note("This replaces plugin version " + bb.pluginVersion() + " with " + BbSetup.version() + ".");
            actions("", setup.development() ? "Reload plugin" : "Install plugin", () -> { confirmInstall = false; setup.install(); rebuildForm(); },
                "Cancel", () -> { confirmInstall = false; rebuildForm(); }, enabled);
        }
        if (details || bb.needsLocation()) {
            note("If detection fails, paste the path to your BB app or executable.");
            input("BB app location", bbPath, 4096, value -> {
                bbPath = value;
                bbPathApplyAt = System.currentTimeMillis() + 700;
            }, enabled);
        }
    }

    private void useBbPath() {
        bbPathApplyAt = 0;
        if (!bbPath.equals(BbSetup.locationLabel(setup.view().cli()))) setup.chooseCli(bbPath);
    }

    @Override public void onFilesDrop(List<Path> files) {
        if ((details || bb.needsLocation()) && files.size() == 1 && !bb.busy()) {
            bbPath = files.getFirst().toString(); useBbPath(); rebuildForm();
        }
    }

    @Override public void tick() {
        super.tick();
        if (bbPathApplyAt != 0 && System.currentTimeMillis() >= bbPathApplyAt && !setup.view().busy()) useBbPath();
        var latest = setup.view();
        if (!latest.equals(bb)) {
            boolean unchanged = bbPath.equals(BbSetup.locationLabel(bb.cli()));
            bb = latest;
            if (unchanged) bbPath = BbSetup.locationLabel(bb.cli());
            rebuildForm();
        }
    }

    @Override public boolean isPauseScreen() { return false; }

    // Linked screens return to whatever holds this form.
    private Screen back() { return docked() ? minecraft.screen : this; }

    @Override public void onClose() {
        if (bbPathApplyAt != 0) useBbPath();
        leave(parent);
    }
}
