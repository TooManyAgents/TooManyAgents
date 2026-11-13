package toomanyagents.ui;

import toomanyagents.AgentRules;

import java.nio.file.Path;
import java.util.List;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import toomanyagents.TooManyAgentsClientSettings;
import toomanyagents.BbSetup;
import toomanyagents.DevelopmentClient;
import toomanyagents.Listen;
import org.lwjgl.glfw.GLFW;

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
    private KeyMapping listening;
    // The default names' editor while it is open.
    private net.minecraft.client.gui.components.MultiLineEditBox names;
    // BB's providers and the world's bodies, once asked for.
    private com.google.gson.JsonObject catalog;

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
        return client.level != null && toomanyagents.TooManyAgentsClient.inWorld() ? AgentWorkspaceScreen.modSettings() : new TooManyAgentsSettingsScreen(parent);
    }

    @Override protected int controlColumn() { return 140; }

    /** The most of each thing every player may have in a world. */
    private record Limit(String label, String description, net.minecraft.world.level.GameRules.Key<net.minecraft.world.level.GameRules.IntegerValue> rule) {}
    private static final List<Limit> LIMITS = List.of(
        new Limit("Agent bodies per player", "Bodies in this world at once. Archived agents' don't count.", AgentRules.BODIES),
        new Limit("Stations per player", "", AgentRules.STATIONS),
        new Limit("Screens per player", "", AgentRules.SCREENS),
        new Limit("Archived bodies per player", "Kept to bring back as they were. Past this, the oldest agent gets a fresh body.", AgentRules.ARCHIVED_BODIES));

    private static boolean rule(net.minecraft.server.MinecraftServer server, net.minecraft.world.level.GameRules.Key<net.minecraft.world.level.GameRules.BooleanValue> key) {
        return server.getGameRules().getBoolean(key);
    }

    private void setRule(net.minecraft.server.MinecraftServer server, net.minecraft.world.level.GameRules.Key<net.minecraft.world.level.GameRules.BooleanValue> key, boolean value) {
        server.submit(() -> server.getGameRules().getRule(key).set(value, server)).thenRunAsync(this::rebuildForm, minecraft);
    }

    @Override protected void init() {
        begin();
        bbConnection();
        gap();
        keyBinds();
        gap();
        toggle("Agent messages in chat", "Show a short preview in the game chat when one agent messages another.",
            settings.showAgentCommunication(), v -> { settings.setShowAgentCommunication(v); rebuildForm(); }, true);
        gap();
        group("Agent replies", "How agents' replies, questions and approvals reach you.");
        toggle("Speech bubbles", "Over agents' heads: yours, and other players' agents whose players let you see them speak.",
            settings.speechBubbles(), v -> { settings.setSpeechBubbles(v); rebuildForm(); }, true);
        toggle("In chat", "Your own agents' replies, questions and approvals, whispered to you in chat.",
            settings.repliesInChat(), v -> { settings.setRepliesInChat(v); rebuildForm(); }, true);
        dropdown(controlX, controlWidth, row("Read aloud", "In your computer's voice. When you spoke: your agents you talked to by voice answer aloud, and those nearby read out their questions."),
            settings.readAloud(), options("off", "Off", "spoken", "When you spoke", "nearby", "Always nearby"), v -> { settings.setReadAloud(v); rebuildForm(); }, true);
        gap();
        otherPlayers();
        // Name the agent key as the player has bound it.
        String quickKey = java.util.Arrays.stream(minecraft.options.keyMappings).filter(k -> k.getName().equals("Agent key"))
            .findFirst().map(k -> k.getTranslatedKeyMessage().getString()).orElse("the agent key");
        toggle("Always show agent status bar", "Show agents on the left while playing the game. You can always press " + quickKey + " for quick actions.",
            settings.agentFaces(), v -> { settings.setAgentFaces(v); rebuildForm(); }, true);
        toggle("Show chat UI in inventory", "Show the agents sidebar and the open chat beside your inventory.",
            settings.inventoryAgents(), v -> { settings.setInventoryAgents(v); rebuildForm(); }, true);
        toggle("Modern chat font", "Use a smooth sans-serif font for better readability in the chat. Does not apply anywhere else.",
            settings.modernChatFont(), v -> { settings.setModernChatFont(v); rebuildForm(); }, true);
        toggle("Collapse new child threads", "", settings.collapseNewChildThreads(), v -> { settings.setCollapseNewChildThreads(v); rebuildForm(); }, true);
        // Otherwise a nametag shows only while you look at its thing.
        toggle("Always show screen nametags", "", settings.screenNames(), v -> { settings.setScreenNames(v); rebuildForm(); }, true);
        toggle("Always show station nametags", "", settings.stationNames(), v -> { settings.setStationNames(v); rebuildForm(); }, true);
        toggle("Always show project nametags", "", settings.projectNames(), v -> { settings.setProjectNames(v); rebuildForm(); }, true);
        toggle("Highlight who hears you", "Outline the agent you're talking to by voice.", settings.listenerGlow(), v -> { settings.setListenerGlow(v); rebuildForm(); }, true);
        // Only the sizes that differ at this GUI scale.
        int gui = (int) minecraft.getWindow().getGuiScale(), smallest = gui - Math.min(gui, 2);
        if (smallest > 0) segments("Chat UI shrink", "How many steps below Minecraft's GUI scale the chat and sidebar text draw.",
            java.util.stream.IntStream.rangeClosed(0, smallest).mapToObj(Integer::toString).toList(), Math.min(settings.panelScaleStep(), smallest),
            steps -> { settings.setPanelScaleStep(steps); rebuildForm(); });
        // On a joined world the agent gamerules are the host's, shown below.
        boolean guest = Players.guest();
        gap();
        group("World agent defaults", "Agents under the special project \"This world\" can play the game. Choose the default behavior and game mode for new ones.");
        dropdown(controlX, controlWidth, row("Behavior"), settings.worldBehavior(), options("stand", "Stand", "wander", "Wander", "follow", "Follow me"),
            v -> { settings.setWorldBehavior(v); rebuildForm(); }, true);
        // Modes above the player's own are greyed out; Match world gives way to their cap.
        var cap = toomanyagents.TooManyAgentsClient.modeCap();
        dropdown(controlX, controlWidth, row("Game mode"), settings.worldMode(),
            java.util.stream.Stream.concat(java.util.stream.Stream.of(new Choice("world", "Match world")),
                // The saved choice shows by its name even where it can't be picked, as from the title screen.
                java.util.Arrays.stream(toomanyagents.BodySettings.Mode.values())
                    .filter(m -> toomanyagents.BodySettings.pickable(cap).contains(m) || m.id.equals(settings.worldMode()))
                    .map(m -> new Choice(m.id, m.label, !m.above(cap), Composer.aboveOwnMode(cap)))).toList(),
            v -> { settings.setWorldMode(v); rebuildForm(); }, true);
        toggle("Send API bug reports", "Let agents send bugs they find in the scripting API to the developers. Only the agent's description of the bug is sent.",
            settings.sendBugReports(), v -> { settings.setSendBugReports(v); rebuildForm(); }, true);
        // Gamerules are the host's.
        var server = minecraft.getSingleplayerServer();
        if (server != null) {
            gap();
            group("Agents in this world", "Saved with this world as gamerules, which /gamerule also changes.");
            place(distance(AgentRules.workingDistance(server), blocks -> server.submit(() -> server.getGameRules().getRule(AgentRules.WORKING_DISTANCE).set(blocks, server))),
                row("Agent working distance", "How far around them agents that play the game keep the world loaded, see and act."));
            toggle("Undo creative agents' turns", "Remember the blocks creative-mode agents change, so you can undo a turn from its chat. Survival agents keep what they mine, so their turns can't be undone. Forgotten when the agent is archived or you quit.",
                rule(server, AgentRules.UNDO), v -> setRule(server, AgentRules.UNDO, v), true);
            toggle("Keep inventory", "Agents keep what they carry when they die.", rule(server, AgentRules.KEEP_INVENTORY),
                v -> setRule(server, AgentRules.KEEP_INVENTORY, v), true);
            dropdown(controlX, controlWidth, row("Respawn", "Where an agent comes back after it dies."),
                rule(server, AgentRules.RESPAWN_LIKE_PLAYERS) ? "spawn" : "beside_me",
                options("beside_me", "Next to its player", "spawn", "Bed or world spawn"), v -> setRule(server, AgentRules.RESPAWN_LIKE_PLAYERS, v.equals("spawn")), true);
            toggle("Hostile mobs hunt agents", "Off: mobs leave agents alone until an agent hurts them.", rule(server, AgentRules.HOSTILES_HUNT),
                v -> setRule(server, AgentRules.HOSTILES_HUNT, v), true);
            for (var limit : LIMITS) stepper(controlX + controlWidth - 68, row(limit.label(), limit.description()), AgentRules.limit(server, limit.rule()), 1, 1024, 1,
                v -> server.submit(() -> server.getGameRules().getRule(limit.rule()).set(v, server)), true);
        } else if (guest && toomanyagents.TooManyAgentsClient.inWorld()) joinedRules();
        gap();
        group("Project agent defaults", "These are regular agent threads without access to Minecraft. Choose the default behavior for new ones. Agents at a station follow the station-set behaviors instead.");
        for (String[] state : new String[][] {{"working", "Working"}, {"wants_you", "Wanting you"}, {"idle", "Idle"}})
            dropdown(controlX, controlWidth, row(state[1]), behaviorType(settings.behaviors(), state[0]), behaviorOptions(), v -> {
                var all = settings.behaviors();
                // Standing is no behavior.
                if (v.equals("stand")) all.remove(state[0]); else all.add(state[0], behavior(v));
                settings.setBehaviors(all);
                rebuildForm();
            }, true);
        gap();
        defaultBodies();
        gap();
        defaultNames();
        gap();
        if (access != null) {
            place(Button.builder(Component.literal("Open archive…"), b -> minecraft.setScreen(new ArchiveScreen(access, back())))
                .bounds(controlX, 0, controlWidth, 20).build(), row("Archived agents", "Bring back agents you have archived."));
            gap();
        }
        if (!DevelopmentClient.enabled()) connectionDetails();
        feedback = settings.error();
        done();
    }

    /** How far agents see, in blocks, as a slider of whole chunks; read-only without set. */
    private AbstractSliderButton distance(int blocks, java.util.function.IntConsumer set) {
        var slider = new AbstractSliderButton(controlX, 0, controlWidth, 20, Component.empty(), (blocks / 16.0 - 1) / 5) {
            { updateMessage(); }
            private int chunks() { return 1 + (int) Math.round(value * 5); }
            @Override protected void updateMessage() {
                setMessage(Component.literal(chunks() + (chunks() == 1 ? " chunk" : " chunks")));
            }
            @Override protected void applyValue() {
                if (set != null) set.accept(chunks() * 16);
            }
        };
        slider.active = set != null;
        return slider;
    }

    /** A guest sees the world's gamerules for everyone's agents, as the world reports them, but can't change them. */
    private void joinedRules() {
        gap();
        String setBy = Players.setByHost();
        group("Agents in this world", setBy + ", for every player's agents.");
        var world = access == null ? new com.google.gson.JsonObject() : AgentModels.object(access.projects(), "world");
        if (!(world.get("rules") instanceof com.google.gson.JsonObject rules)) {
            note("Undoing creative agents' turns, agent working distance, keep inventory, respawn, hostile mobs and how many of each thing a player may have are " + (Players.host("").isBlank() ? "set by the server." : Players.host("") + "'s."));
            return;
        }
        toggle("Undo creative agents' turns", setBy, AgentModels.flag(rules, AgentRules.UNDO.getId()), v -> {}, false);
        String distance = AgentRules.WORKING_DISTANCE.getId();
        place(distance(rules.has(distance) ? rules.get(distance).getAsInt() : 48, null), row("Agent working distance", setBy));
        toggle("Keep inventory", setBy, AgentModels.flag(rules, AgentRules.KEEP_INVENTORY.getId()), v -> {}, false);
        dropdown(controlX, controlWidth, row("Respawn", setBy), AgentModels.flag(rules, AgentRules.RESPAWN_LIKE_PLAYERS.getId()) ? "spawn" : "beside_me",
            options("beside_me", "Next to its player", "spawn", "Bed or world spawn"), v -> {}, false);
        toggle("Hostile mobs hunt agents", setBy, AgentModels.flag(rules, AgentRules.HOSTILES_HUNT.getId()), v -> {}, false);
        for (var limit : LIMITS) if (rules.has(limit.rule().getId()))
            stepper(controlX + controlWidth - 68, row(limit.label(), setBy), rules.get(limit.rule().getId()).getAsInt(), 1, 1024, 1, v -> {}, false);
    }

    private void defaultBodies() {
        if (catalog == null && access != null) {
            catalog = new com.google.gson.JsonObject();
            access.catalog().thenAccept(result -> minecraft.execute(() -> { catalog = result; rebuildForm(); }));
        }
        group("Default mobs", "New agents get one of these at random unless you, their station or their parent choose a mob.");
        toggle("Choose only from selections", "When spawning a new agent, only the selected mobs will be shown, also applies to agents spawning agents",
            settings.onlySelectedBodies(), v -> { settings.setOnlySelectedBodies(v); rebuildForm(); }, true);
        toggle("Choose by provider", "", settings.bodiesByProvider(), v -> { settings.setBodiesByProvider(v); rebuildForm(); }, true);
        // Without a world there's no body list, so offer the bodies already in use.
        var bodies = new java.util.TreeSet<String>();
        if (catalog != null) for (var body : AgentModels.array(catalog, "allBodies")) bodies.add(body.getAsString());
        if (bodies.isEmpty()) bodies.addAll(toomanyagents.StarterAgents.BODIES);
        var all = List.copyOf(bodies);
        if (!settings.bodiesByProvider()) {
            bodiesDropdown(controlX, controlWidth, row("Mobs"), settings.defaultBodies(), all, settings::setDefaultBodies);
            return;
        }
        var providers = new java.util.LinkedHashMap<String, String>();
        if (catalog != null) for (var item : AgentModels.array(catalog, "providers"))
            providers.put(AgentModels.text(item.getAsJsonObject(), "id"), AgentModels.text(item.getAsJsonObject(), "displayName"));
        if (providers.isEmpty()) { providers.put("claude-code", "Claude"); providers.put("codex", "Codex"); }
        providers.forEach((id, name) ->
            bodiesDropdown(controlX, controlWidth, row(name.isBlank() ? id : name), settings.providerBodies(id), all, chosen -> settings.setProviderBodies(id, chosen)));
    }

    /** What your agents take from everyone else in this world, whoever joins: saved with your records for this world. */
    private void otherPlayers() {
        String level = access == null ? null : access.otherPlayers();
        if (level == null) return;
        dropdown(controlX, controlWidth, row("Other players in this world", "Whether your agents hear other players' chat, and answer their @mentions."), level,
            java.util.Arrays.stream(Listen.values()).map(l -> new Choice(l.id, l.label)).toList(), v -> {
                // The world may have closed while the form was open.
                try { access.setOtherPlayers(v); } catch (RuntimeException closed) {}
                rebuildForm();
            }, true);
        gap();
    }

    private void defaultNames() {
        int count = settings.defaultNames().size();
        place(Button.builder(Component.literal(names != null ? "Close" : "Edit " + count + " names…"), b -> { names = names != null ? null : namesEditor(); rebuildForm(); })
            .bounds(controlX, 0, controlWidth, 20).build(),
            row("Default names", "New agents get one of these at random unless you name them."));
        if (names == null) return;
        note("One name per line. Clear the box to use the built-in names.");
        names.setX(left);
        names.setWidth(contentWidth);
        place(names, rowY);
        rowY += 104;
    }

    /** Made each time the names open, and kept while they are, so rebuilding the form leaves what is being typed as it is. */
    private net.minecraft.client.gui.components.MultiLineEditBox namesEditor() {
        // Filling the box leaves it scrolled to its last line, so start it at the top.
        var box = new net.minecraft.client.gui.components.MultiLineEditBox(font, left, 0, contentWidth, 100, Component.literal(""), Component.literal("Default names")) {{
            setValue(String.join("\n", settings.defaultNames()));
            setScrollAmount(0);
        }};
        box.setValueListener(value -> settings.setDefaultNames(value.lines().toList()));
        return box;
    }

    @Override protected void rebuildWidgets() {
        boolean typing = names != null && getFocused() == names;
        super.rebuildWidgets();
        if (typing) setFocused(names);
    }

    // The mod's own keys, set here as in Minecraft's key binds. Escape unbinds.
    private void keyBinds() {
        for (var key : minecraft.options.keyMappings) {
            if (!key.getCategory().equals("Too Many Agents")) continue;
            Component shown = key == listening
                ? Component.literal("> ").append(key.getTranslatedKeyMessage().copy().withStyle(ChatFormatting.UNDERLINE)).append(" <").withStyle(ChatFormatting.YELLOW)
                : key.getTranslatedKeyMessage();
            place(Button.builder(shown, b -> { listening = key; rebuildForm(); }).bounds(controlX, 0, controlWidth, 20).build(), row(Component.translatable(key.getName()).getString(), switch (key.getName()) {
                case "Agent key" -> "Tap to answer the agent that most needs you. Hold and press a number or scroll to pick another, or hold and right-click a block to spawn an agent there. In the chats, hold it to use the lettered settings.";
                case "Locate agent" -> "In an agent's quick card, show where it is: its face leaves the strip and points the way. Press again to stop.";
                default -> "";
            }));
        }
    }

    @Override public boolean capturesKeys() { return listening != null || super.capturesKeys(); }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (listening == null) return super.keyPressed(key, scan, modifiers);
        minecraft.options.setKey(listening, key == GLFW.GLFW_KEY_ESCAPE ? InputConstants.UNKNOWN : InputConstants.getKey(key, scan));
        KeyMapping.resetMapping();
        listening = null;
        rebuildForm();
        return true;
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
            note("Install and open BB on this computer, then return here. Minecraft will connect automatically. Agents can still run on BB's other machines.");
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
