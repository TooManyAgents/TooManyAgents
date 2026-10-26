package toomanyagents.ui;

import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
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
    private boolean confirmInstall;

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

    @Override protected int controlColumn() { return 140; }

    @Override protected void init() {
        begin();
        bbConnection();
        gap();
        toggle("Agent messages in chat", "Show short summaries of delivered agent messages. Full messages stay in their conversations. This does not change who can communicate.",
            settings.showAgentCommunication(), v -> { settings.setShowAgentCommunication(v); rebuildForm(); }, true);
        gap();
        toggle("Agent faces", "Show this world's agents along the left edge while you play. The border shows each agent's project and status.",
            settings.agentFaces(), v -> { settings.setAgentFaces(v); rebuildForm(); }, true);
        toggle("Agents in inventory", "Show the agents sidebar and the open chat beside your inventory.",
            settings.inventoryAgents(), v -> { settings.setInventoryAgents(v); rebuildForm(); }, true);
        toggle("Modern chat font", "Set the chat and the message box in Inter, and code in JetBrains Mono.",
            settings.modernChatFont(), v -> { settings.setModernChatFont(v); rebuildForm(); }, true);
        // Only the sizes that differ at this GUI scale.
        int gui = (int) minecraft.getWindow().getGuiScale(), smallest = gui - Math.min(gui, 2);
        if (smallest > 0) segments("Panel size", "How many steps below Minecraft's GUI scale the chat and sidebar text draw. Agent faces draw one step larger. Nothing goes below scale 2.",
            java.util.stream.IntStream.rangeClosed(0, smallest).mapToObj(Integer::toString).toList(), Math.min(settings.panelScaleStep(), smallest),
            steps -> { settings.setPanelScaleStep(steps); rebuildForm(); });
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
        place(distance, row("Agent render distance", "How far world agents can see and keep active while working. Higher values use more resources."));
        gap();
        choice("World agents", settings.worldBehavior(), options("stand", "Stand", "wander", "Wander", "follow", "Follow me"),
            v -> { settings.setWorldBehavior(v); rebuildForm(); }, true);
        choice("World agent game mode", settings.worldMode(),
            java.util.Arrays.stream(toomanyagents.BodySettings.Mode.values()).map(m -> new Choice(m.id, m.label)).toList(),
            v -> { settings.setWorldMode(v); rebuildForm(); }, true);
        String stationTip = "Station agents follow their station.";
        for (String[] state : new String[][] {{"working", "Project agents working"}, {"wants_you", "Wanting you"}, {"idle", "Idle"}})
            dropdown(controlX, controlWidth, row(state[1], state[0].equals("working") ? stationTip : ""), behaviorType(settings.behaviors(), state[0]), behaviorOptions(), v -> {
                var all = settings.behaviors();
                // Standing is no behavior.
                if (v.equals("stand")) all.remove(state[0]); else all.add(state[0], behavior(v));
                settings.setBehaviors(all);
                rebuildForm();
            }, true);
        gap();
        if (!DevelopmentClient.enabled()) { connectionDetails(); gap(); }
        int links = access != null ? 2 : 1;
        place(Button.builder(Component.literal("Key binds"), b -> minecraft.setScreen(new KeyBindsScreen(back(), minecraft.options)))
            .bounds(column(links, 0), 0, columnWidth(links), 20).build(), rowY);
        if (access != null) place(Button.builder(Component.literal("Archived agents"), b -> minecraft.setScreen(new ArchiveScreen(access, back())))
            .bounds(column(links, 1), 0, columnWidth(links), 20).build(), rowY);
        rowY += 24;
        feedback = settings.error();
        done();
    }

    private void bbConnection() {
        var open = bb.instances().stream().filter(i -> i.id().equals(bb.instanceId()) && !i.url().isBlank()).findFirst();
        // Green when connected, yellow while setup works, red when it needs attention.
        int y = status(bb.message(), bb.ready() ? 0x55FF55 : bb.busy() || bb.action() == BbSetup.Action.WAIT ? 0xFFFF55 : 0xFF5555);
        if (open.isPresent()) place(Button.builder(Component.literal("Open BB settings…"),
            b -> net.minecraft.Util.getPlatform().openUri(java.net.URI.create(open.get().url()).resolve("/settings"))).bounds(controlX, 0, controlWidth, 20).build(), y);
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
        } else if (bb.action() == BbSetup.Action.RESTORE && !confirmInstall) {
            action("", installLabel, () -> { confirmInstall = true; rebuildForm(); }, enabled);
        }
        if (bb.action() == BbSetup.Action.RESTORE) confirmation(enabled);
        if (bb.needsLocation()) bbLocation(enabled);
    }

    // Confirmation shows beside whichever install button asked for it.
    private void confirmation(boolean enabled) {
        if (confirmInstall) {
            note((setup.development() ? "Reload the plugin from this checkout?" : "Install the bundled Too Many Agents plugin " + BbSetup.version() + "?")
                + " Agents’ Minecraft actions will stop briefly. Your world stays open.");
            if (!bb.pluginVersion().isBlank() && !bb.pluginVersion().equals(BbSetup.version()))
                note("This replaces plugin version " + bb.pluginVersion() + " with " + BbSetup.version() + ".");
            actions("", setup.development() ? "Reload plugin" : "Install plugin", () -> { confirmInstall = false; setup.install(); rebuildForm(); },
                "Cancel", () -> { confirmInstall = false; rebuildForm(); }, enabled);
        }
    }

    private void connectionDetails() {
        boolean enabled = !bb.busy() && bb.action() != BbSetup.Action.WAIT;
        if (setup.development()) value("Plugin source", "This checkout (development)");
        value("Mod version", BbSetup.version());
        value("Plugin version", bb.pluginVersion().isBlank() ? "Not connected" : bb.pluginVersion());
        bb.instances().stream().filter(i -> i.id().equals(bb.instanceId())).findFirst()
            .ifPresent(i -> value("BB data location", i.label()));
        if (bb.action() != BbSetup.Action.RESTORE) {
            if (!confirmInstall) action("Plugin", setup.development() ? "Reload plugin…" : "Reinstall plugin…", () -> { confirmInstall = true; rebuildForm(); }, enabled && !bb.cli().isBlank());
            confirmation(enabled);
        }
        if (!bb.needsLocation()) bbLocation(enabled);
    }

    private void bbLocation(boolean enabled) {
        place(new net.minecraft.client.gui.components.EditBox(font, controlX, 0, controlWidth, 20, Component.literal("BB app location")) {{
            setMaxLength(4096); setValue(bbPath); setEditable(enabled);
            setResponder(value -> { bbPath = value; bbPathApplyAt = System.currentTimeMillis() + 700; });
        }}, row("BB app location", "Paste the path to BB here if Minecraft can't find it."));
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
