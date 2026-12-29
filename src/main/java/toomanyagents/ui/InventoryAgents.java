package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
//? if >=26.3 {
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.input.MouseButtonEvent;
//?}
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderHudLayerEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.VanillaHudLayers;
import net.neoforged.neoforge.common.NeoForge;
//? if <26.3
//import org.lwjgl.glfw.GLFW;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * Shared sidebar and chat, arranged around the inventory or a settings panel, or together in a standalone screen. Beside
 * the inventory and settings they are the player's choice: nothing, only the agents' faces, or the sidebar and chat in full.
 */
public final class InventoryAgents {
    private static InventoryAgents instance;
    private final Supplier<AgentUiAccess> access;
    // The empty pane's rows, as last drawn.
    private final java.util.List<Start> starts = new java.util.ArrayList<>();
    private record Start(Runnable action, int x0, int y0, int x1, int y1) {}
    // The projects to import, in the empty pane's place while they are being chosen.
    private ProjectImport importing;
    private final Consumer<String> select;
    private final KeyMapping workspaceKey;
    private final Map<String, AgentChatScreen> chats = new HashMap<>();
    private final Map<String, AgentChatScreen> drafts = new HashMap<>();
    private static final String PLACED = "placed:";
    // The world session the chats and drafts belong to; a new dimension or a respawn keeps it.
    private String world;
    private Screen parent;
    private InventoryAgentSidebar sidebar;
    private AgentChatScreen chat;
    private String selected;
    private Pane left, right, focus, pressed;
    private boolean hostOpen;
    private long newAgentRequest;
    // A panel edge under the pointer asks for the resize cursor while drawing; the next frame shows it.
    private static boolean resizeWanted;
    //? if <26.3 {
    /*private static boolean resizeShown;
    *///?}
    // The chat's widest, enough to keep the composer's settings on one row.
    private static final int CHAT_WIDTH = 540;
    //? if <26.3
    //private static long resizeCursor;

    /** Where the chat's details sit outside it, in screen coordinates, or null. */
    private int[] details;

    private record Pane(Screen screen, int x, int y, int width, int height, float scale) {
        boolean contains(double px, double py) { return px >= x && px < x + width && py >= y && py < y + height; }
        double localX(double px) { return (px - x) / scale; }
        double localY(double py) { return (py - y) / scale; }
    }

    public InventoryAgents(Supplier<AgentUiAccess> access, Consumer<String> select, KeyMapping workspaceKey) {
        this.access = access;
        this.select = select;
        this.workspaceKey = workspaceKey;
        instance = this;
        toomanyagents.Contained.listen(ScreenEvent.Render.Post.class, this::render);
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, this::tick);
        toomanyagents.Contained.listen(ScreenEvent.MouseButtonPressed.Pre.class, this::click);
        toomanyagents.Contained.listen(ScreenEvent.MouseButtonReleased.Pre.class, this::release);
        toomanyagents.Contained.listen(ScreenEvent.MouseDragged.Pre.class, this::drag);
        toomanyagents.Contained.listen(ScreenEvent.MouseScrolled.Pre.class, this::scroll);
        toomanyagents.Contained.listen(ScreenEvent.KeyPressed.Pre.class, this::key);
        toomanyagents.Contained.listen(ScreenEvent.KeyReleased.Pre.class, this::keyReleased);
        toomanyagents.Contained.listen(ScreenEvent.CharacterTyped.Pre.class, this::character);
        toomanyagents.Contained.listen(ScreenEvent.RenderInventoryMobEffects.class, this::effects);
        toomanyagents.Contained.listen(ScreenEvent.Closing.class, event -> showCursor());
        // The game's chat lines would run through the composer over the world, so they wait until it closes.
        toomanyagents.Contained.listen(RenderHudLayerEvent.Pre.class, event -> {
            if (event.getName().equals(VanillaHudLayers.CHAT) && Minecraft.getInstance().gui.screen() instanceof AgentComposerScreen) event.setCanceled(true);
        });
        // The smooth chat font takes a moment to load: load it behind the world's loading screen, at the panels' scale.
        toomanyagents.Contained.listen(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingIn.class, event -> ChatFont.warm(
            panelGuiScale((int) Minecraft.getInstance().getWindow().getGuiScale(), TooManyAgentsClientSettings.get().panelScaleStep())));
    }

    static void wantResize() { resizeWanted = true; }

    private static void showCursor() {
        //? if <26.3 {
        /*if (resizeWanted != resizeShown) {
            if (resizeCursor == 0) resizeCursor = GLFW.glfwCreateStandardCursor(GLFW.GLFW_HRESIZE_CURSOR);
            GLFW.glfwSetCursor(Minecraft.getInstance().getWindow().handle(), resizeWanted ? resizeCursor : 0);
            resizeShown = resizeWanted;
        }
        *///?}
        resizeWanted = false;
    }

    public boolean standalone() { return parent instanceof AgentWorkspaceScreen; }

    /** Only the composer, over the world. */
    private boolean overlay() { return parent instanceof AgentComposerScreen; }

    static KeyMapping workspaceKey() { return instance == null ? null : instance.workspaceKey; }

    public JsonObject developmentState() {
        var saved = new JsonObject();
        saved.addProperty("selected", selected == null ? "" : selected);
        saved.addProperty("open", supports(Minecraft.getInstance().gui.screen()));
        saved.addProperty("settings", Minecraft.getInstance().gui.screen() instanceof TooManyAgentsSettingsScreen);
        var conversations = new JsonObject();
        chats.forEach((id, screen) -> conversations.add(id, screen.developmentState()));
        saved.add("chats", conversations);
        var compositions = new JsonObject();
        drafts.forEach((id, screen) -> compositions.add(id, screen.developmentState()));
        saved.add("drafts", compositions);
        if (chat != null && chat.draft())
            drafts.forEach((id, screen) -> { if (screen == chat) saved.addProperty("draftKey", id); });
        return saved;
    }

    public void restoreDevelopmentState(JsonObject saved) {
        var client = Minecraft.getInstance();
        // prepare() establishes the new world's maps before restoring their contents.
        client.gui.setScreen(new AgentWorkspaceScreen(AgentModels.text(saved, "selected")));
        prepare(client.gui.screen());
        if (saved.get("chats") instanceof JsonObject conversations) conversations.entrySet().forEach(entry -> {
            if (!entry.getValue().isJsonObject()) return;
            var screen = chats.computeIfAbsent(entry.getKey(), id -> new AgentChatScreen(access.get(), id));
            screen.restoreDevelopmentState(entry.getValue().getAsJsonObject());
        });
        if (saved.get("drafts") instanceof JsonObject compositions) compositions.entrySet().forEach(entry -> {
            if (!entry.getValue().isJsonObject()) return;
            var state = entry.getValue().getAsJsonObject();
            if (!(state.get("creation") instanceof JsonObject creation)) return;
            var screen = new AgentChatScreen(access.get(), creation, id -> {
                var created = drafts.remove(entry.getKey());
                if (created != null) chats.put(id, created);
                selected = id; select.accept(id);
                if (sidebar != null) sidebar.selected(id);
            });
            screen.restoreDevelopmentState(state);
            drafts.put(entry.getKey(), screen);
        });
        String draftKey = AgentModels.text(saved, "draftKey");
        if (drafts.containsKey(draftKey)) {
            chat = drafts.get(draftKey);
            selected = null;
            sidebar.selected(null);
            chat.dock(parent, this::closeChat, this::openInventory, this::openSettings, this::chatHasKeyboard);
            right = null;
        }
        if (saved.has("settings") && saved.get("settings").getAsBoolean()) openModSettings();
        else prepare(client.gui.screen());
        if (!saved.has("open") || !saved.get("open").getAsBoolean()) client.gui.setScreen(null);
    }

    public void forget(String id) {
        var forgotten=chats.remove(id);
        if(forgotten!=null)forgotten.removed();
        if (id.equals(selected)) {
            chat = null; right = null; focus = null; pressed = null; selected = null;
            if (sidebar != null) sidebar.selected(null);
        }
    }

    /** The player's inventory and settings panels, beside which the agents show as the player chose. */
    private static boolean beside(Screen screen) {
        return screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen || screen instanceof SettingsFormScreen;
    }

    /** Whether a screen shows only the agents' faces beside it. */
    private static boolean icons(Screen screen) {
        return beside(screen) && TooManyAgentsClientSettings.get().inventoryAgents().equals("icons");
    }

    /** How far in from each side a panel keeps, so the agents' faces beside it don't cover it. */
    static int reserve(Screen screen) {
        return instance != null && beside(screen) && instance.supports(screen) ? Math.round(InventoryAgentSidebar.RAIL * faceScale()) + 4 : 0;
    }

    public boolean supports(Screen screen) {
        var client = Minecraft.getInstance();
        return (beside(screen) && !TooManyAgentsClientSettings.get().inventoryAgents().equals("off")
            || screen instanceof AgentWorkspaceScreen || screen instanceof AgentComposerScreen)
            && client.level != null && toomanyagents.TooManyAgentsClient.inWorld() && access.get() != null;
    }

    private boolean prepare(Screen screen) {
        var client = Minecraft.getInstance();
        if (screen != client.gui.screen() || !supports(screen)) return false;
        String session = toomanyagents.TooManyAgentsClient.currentSession();
        if (!Objects.equals(world, session)) {
            chats.values().forEach(AgentChatScreen::removed);drafts.values().forEach(AgentChatScreen::removed);
            world = session;
            chats.clear(); drafts.clear(); selected = null; chat = null; parent = null;
        }
        // A new screen, or a change between faces alone and the full sidebar, as from the settings beside them.
        if (parent != screen || sidebar == null || sidebar.icons() != icons(screen)) {
            newAgentRequest++;
            parent = screen;
            importing = null;
            // A face among the inventory's icons opens its agent's chat in full.
            sidebar = new InventoryAgentSidebar(access.get(), parent, icons(screen) ? this::openInFull : this::open, project -> newAgent(projectSettings(project)), this::openProject, this::openModSettings,
                this::openWorldLocation, this::keysShown, () -> !chatClaimsNumbers(), icons(screen));
            // A workspace returned to keeps the chat that was open; a new one opens on its agent.
            if (screen instanceof AgentWorkspaceScreen workspace && workspace.firstShown()) {
                boolean keepDraft = workspace.initialAgentId().isBlank() && chat != null && chat.draft();
                selected = workspace.initialAgentId().isBlank() ? null : workspace.initialAgentId();
                if (!keepDraft) chat = selected == null ? null : chats.computeIfAbsent(selected, key -> new AgentChatScreen(access.get(), key));
                if (chat != null) select.accept(selected);
                workspace.setFileDropHandler(paths -> { if (chat != null && right != null) chat.onFilesDrop(paths); });
            }
            // A new agent's draft comes once its settings load.
            if (screen instanceof AgentComposerScreen composer) {
                selected = composer.agentId().isBlank() ? null : composer.agentId();
                chat = selected == null ? null : chats.computeIfAbsent(selected, key -> new AgentChatScreen(access.get(), key));
                if (chat != null) select.accept(selected);
            }
            sidebar.selected(selected);
            if (chat != null) chat.dock(parent, this::closeChat, this::openInventory, this::openSettings, this::chatHasKeyboard);
            left = right = focus = pressed = null;
        }
        if (screen instanceof AgentWorkspaceScreen) {
            details = null;
            if (chat != null) chat.dockDetails(null);
            prepareStandalone(screen);
            return true;
        }
        if (screen instanceof AgentComposerScreen composer) {
            details = null;
            left = null;
            if (chat != null) chat.dockDetails(null);
            // Resting on the hotbar, and tall enough for the composer's lists to rise above it.
            float scale = panelScale();
            int width = Math.min(screen.width - 8, Math.round(CHAT_WIDTH * scale));
            right = chat == null ? null : layout(right, chat, (screen.width - width) / 2, 0, width, screen.height - 25, scale);
            if (focus == null && right != null) focus = right;
            if (right != null && composer.takeAnswering()) chat.answer();
            return true;
        }
        int margin = 8, leftEdge, rightEdge;
        if (screen instanceof SettingsFormScreen form) {
            leftEdge = form.outerLeft();
            rightEdge = form.outerRight();
        } else {
            var inventory = (AbstractContainerScreen<?>) screen;
            leftEdge = inventory.getLeftPos();
            //? if >=26.3 {
            if (screen instanceof InventoryScreen survival && survival.children().stream().anyMatch(child -> child instanceof RecipeBookComponent<?> book && book.isVisible())) leftEdge -= 154;
            //?} else
            //if (screen instanceof InventoryScreen survival && survival.getRecipeBookComponent().isVisible()) leftEdge -= 154;
            rightEdge = inventory.getLeftPos() + inventory./*? if >=26.1 {*/getImageWidth/*?} else {*//*getXSize*//*?}*/();
            // Keep vanilla effect icons and their tooltips reachable beside the inventory.
            if (!client.player.getActiveEffects().isEmpty()) rightEdge += 36;
        }
        int rightSpace = Math.max(0, screen.width - rightEdge - margin * 2);
        int availableHeight = Math.max(1, screen.height - margin * 2);
        float scale = panelScale();
        // The sidebar sits in the corner at the faces' scale, its faces where the HUD strip draws them.
        float faces = faceScale();
        if (icons(screen)) {
            left = layout(left, sidebar, 0, 0, Math.round(InventoryAgentSidebar.RAIL * faces), screen.height, faces);
            right = null;
            details = null;
            return true;
        }
        left = layout(left, sidebar, 0, 0, Math.round(Math.max(InventoryAgentSidebar.RAIL * faces, Math.min(sidebar.preferredWidth() * faces, leftEdge - margin))), screen.height, faces);
        int chatWidth = Math.min(rightSpace, Math.round(CHAT_WIDTH * scale));
        right = chat == null ? null : layout(right, chat, rightEdge + margin, margin, chatWidth, availableHeight, scale);
        // The chat's details fill the free space between the sidebar and the inventory, when it fits them.
        int gap0 = left == null ? 0 : left.x + Math.round(sidebar.visibleWidth() * faces), gap1 = Math.min(leftEdge - margin, gap0 + Math.round(TooManyAgentsClientSettings.get().detailsWidth() * scale));
        details = right != null && gap1 - gap0 >= ChatDetails.MIN * scale ? new int[] {gap0, gap1} : null;
        if (chat != null) chat.dockDetails(right == null || details == null ? null
            : new int[] {(int) Math.floor(right.localX(gap0)), (int) Math.ceil(right.localX(gap1))});
        return true;
    }

    /**
     * Panels draw the chosen number of steps below the game's GUI scale, since they hold more text than the HUD, but not
     * below 2 screen pixels, where text gets hard to read. They don't shrink to fit a small window; they narrow instead.
     */
    static float panelScale() {
        int gui = (int) Minecraft.getInstance().getWindow().getGuiScale();
        return panelGuiScale(gui, TooManyAgentsClientSettings.get().panelScaleStep()) / (float) gui;
    }

    /** Faces, in the HUD strip and the sidebar, draw one step larger than the panels, up to the game's scale. */
    static float faceScale() {
        int gui = (int) Minecraft.getInstance().getWindow().getGuiScale();
        return Math.min(gui, panelGuiScale(gui, TooManyAgentsClientSettings.get().panelScaleStep()) + 1) / (float) gui;
    }

    static int panelGuiScale(int gui, int steps) { return Math.max(Math.min(gui, 2), gui - steps); }

    /**
     * The sidebar fills the left edge; the chat takes the rest. While the sidebar moves, the chat keeps its wide
     * layout and slides with the sidebar's edge, narrowing only once the sidebar is fully open.
     */
    private void prepareStandalone(Screen screen) {
        float faces = faceScale();
        left = layout(left, sidebar, 0, 0, Math.round(Math.min(sidebar.preferredWidth() * faces, screen.width * 2 / 5)), screen.height, faces);
        int target = Math.round((sidebar.opening() && sidebar.openness() >= 1 ? sidebar.width : InventoryAgentSidebar.RAIL) * faces);
        int edge = left == null ? 0 : Math.round(sidebar.visibleWidth() * faces);
        int height = Math.max(1, screen.height - 8);
        int width = Math.max(1, screen.width - target - 2);
        float scale = panelScale();
        int x = edge + 2;
        right = chat == null ? null : layout(right, chat, x, 4, width, height, scale);
        if (focus == null && right != null) focus = right;
    }

    /** While the chat's open request takes the number keys, the strip's numbers wait. */
    private boolean chatClaimsNumbers() { return focus == right && chat != null && chat.claimsNumbers(); }

    /** Whether the focused pane types: a field has focus, or the chat, which always types. */
    private boolean typesText() {
        if (focus == null || focus == left) return false;
        var focused = focus.screen.getFocused();
        return focused instanceof EditBox || focused instanceof MultiLineEditBox || focus == right && chat != null;
    }

    /** Whether a pane beside screen takes typed keys, which the screen then leaves alone, as it would for its own field. */
    public static boolean typing(Screen screen) { return instance != null && instance.parent == screen && instance.typesText(); }

    /** Typed keys go to the chat. */
    private boolean chatHasKeyboard() { return focus != null && focus.screen == chat; }

    /**
     * The sidebar's number keys work while the agent key is held and the chat has no list or field open; in the inventory
     * only once a pane has focus.
     */
    private boolean keysShown() {
        boolean here = !overlay() && (focus == left || focus == right || focus == null && standalone());
        return here && Composer.keys() && (chat == null || !chat.consumesEscape());
    }

    public void openStandalone(String id) {
        Minecraft.getInstance().gui.setScreen(new AgentWorkspaceScreen(id));
    }

    /** Opens an agent's composer over the world, on the question it waits on. */
    public void answer(String id) {
        Minecraft.getInstance().gui.setScreen(new AgentComposerScreen(id, true));
    }

    /** A sneak-click on an agent's body opens its inventory, as on a horse; an agent without one opens its composer over the world. */
    public void sneakClick(String id) {
        var agent = access.get().snapshot(id);
        if (!AgentModels.flag(agent, "minecraftAccess")) {
            Minecraft.getInstance().gui.setScreen(new AgentComposerScreen(id, AgentOrder.blocked(agent)));
            return;
        }
        AgentInventoryScreen.open(access.get(), id, null).whenComplete((unused, failure) -> {
            if (failure != null) Minecraft.getInstance().execute(() -> {
                var player = Minecraft.getInstance().player;
                if (player != null) toomanyagents.Compat.tell(player, net.minecraft.network.chat.Component.literal(Errors.reasonOr(failure, "Could not open the inventory.")), true);
            });
        });
    }

    /** Opens a project's settings, or a new project for "". */
    private void openProject(String projectId) {
        var back = backTo(parent);
        leaveFor(projectId.isBlank() ? ProjectScreen.create(access.get(), back) : ProjectScreen.edit(access.get(), projectId, back));
    }

    private void openModSettings() {
        if (!(parent instanceof TooManyAgentsSettingsScreen)) leaveFor(new TooManyAgentsSettingsScreen(access.get(), backTo(parent)));
    }

    private void openSettings(String tab) {
        if (!(parent instanceof TooManyAgentsSettingsScreen)) leaveFor(new TooManyAgentsSettingsScreen(access.get(), backTo(parent)).on(tab));
    }

    private void openWorldLocation() {
        if (!(parent instanceof WorldLocationScreen)) leaveFor(new WorldLocationScreen(access.get(), backTo(parent)));
    }

    /** Shows an agent's chat as clicking it in the sidebar does; false when no agent list is open to show it in. */
    static boolean openAgent(String id) {
        if (instance == null || instance.parent == null || instance.sidebar == null) return false;
        if (icons(instance.parent)) instance.openInFull(id); else instance.open(id);
        return true;
    }
    private void openInFull(String agentId) { leaveFor(new AgentWorkspaceScreen(agentId)); }

    /**
     * Where a screen opened from screen goes back to: the workspace or settings as they were, the player's inventory
     * opened afresh, and for one form opened from another, where that one would have gone.
     */
    private Runnable backTo(Screen screen) {
        if (screen instanceof SettingsFormScreen form) return form.back();
        if (screen instanceof AbstractContainerScreen<?>) return () -> {
            // In creative, the survival inventory opens the creative one.
            var player = Minecraft.getInstance().player;
            if (player != null) Minecraft.getInstance().gui.setScreen(new InventoryScreen(player));
        };
        return SettingsFormScreen.backTo(screen);
    }

    /** Leaves the open screen for next: a container closes first, and a form saves first, staying open if it can't. */
    private void leaveFor(Screen next) {
        String requestWorld = world;
        Screen requestParent = parent;
        Runnable show = () -> {
            if (!Objects.equals(world, requestWorld) || Minecraft.getInstance().level == null) return;
            if (requestParent instanceof AbstractContainerScreen<?>) leaveContainer();
            Minecraft.getInstance().gui.setScreen(next);
        };
        if (parent instanceof SettingsFormScreen form) form.closeThen(show);
        else show.run();
    }

    /**
     * Closes the open container on the way to another screen. As LocalPlayer.closeContainer, without its moment of no
     * screen, which grabs the cursor and puts it back in the middle.
     */
    static void leaveContainer() {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        player.connection.send(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(player.containerMenu.containerId));
        player.containerMenu = player.inventoryMenu;
    }

    /**
     * Every new agent starts as a draft: in the workspace from its sidebar, and from the world in the composer alone,
     * over the world, when you right-click a ghost placed by the agent key, a summoning bow or a station (see SpawnGhost).
     */
    public static void spawn(JsonObject settings) { if (instance != null) instance.newAgent(settings); }

    public static JsonObject projectSettings(String projectId) {
        var settings = new JsonObject();
        settings.addProperty("projectId", projectId == null ? "" : projectId);
        return settings;
    }

    public void newAgent(JsonObject settings) {
        if (!toomanyagents.BbSetup.get().view().ready()) {
            if (Minecraft.getInstance().gui.screen() instanceof AbstractContainerScreen<?>) leaveContainer();
            DownloadPrompt.fromWorld();
            return;
        }
        settings = withDefaultProject(settings, access.get());
        var client = Minecraft.getInstance();
        if (!supports(client.gui.screen())) client.gui.setScreen(new AgentComposerScreen(null, false));
        if (prepare(client.gui.screen())) draftAgent(settings);
    }

    /** These settings, with the default project when they name none. */
    static JsonObject withDefaultProject(JsonObject settings, AgentUiAccess access) {
        if (access == null || !AgentModels.text(settings, "projectId").isBlank()) return settings;
        var result = settings.deepCopy();
        result.addProperty("projectId", AgentModels.defaultProject(access.projects()));
        return result;
    }

    static AgentUiAccess access() { return instance == null ? null : instance.access.get(); }

    /** The waiting ghost's composer, once opened. */
    private static AgentChatScreen placed() { return instance == null ? null : instance.drafts.get(PLACED + SpawnGhost.placement()); }

    /** The waiting ghost's draft as its composer left it, once opened. */
    static JsonObject placedDraft() {
        var draft = placed();
        return draft == null ? null : draft.creationSettings();
    }

    /** The waiting ghost's draft with the model its composer chose, once opened. */
    static JsonObject placedSpawn() {
        var draft = placed();
        return draft == null ? null : draft.spawnSettings();
    }

    /** The waiting ghost became this agent by voice, so its open composer becomes the agent's chat. */
    static void placedBecame(String agentId) {
        var self = instance;
        if (self == null || self.chat == null || self.chat != placed() || Minecraft.getInstance().gui.screen() != self.parent) return;
        self.open(agentId);
    }

    /**
     * Drops the drafts of ghosts that are gone, except one still creating its agent, which finishes as usual.
     * A composer still showing for a gone ghost closes with it.
     */
    static void forgetPlaced() {
        var self = instance;
        if (self == null) return;
        var gone = self.drafts.entrySet().stream().filter(entry -> entry.getKey().startsWith(PLACED)
            && !entry.getKey().equals(PLACED + SpawnGhost.placement()) && !entry.getValue().sending()).map(Map.Entry::getKey).toList();
        boolean shown = false;
        for (var key : gone) {
            var draft = self.drafts.remove(key);
            if (draft == self.chat) shown = true;
            else draft.removed();
        }
        if (!shown) return;
        if (Minecraft.getInstance().gui.screen() == self.parent) self.closeChat();
        else { self.chat.removed(); self.chat = null; self.right = null; }
    }

    /** Whether this chat is the one on screen. */
    static boolean showing(AgentChatScreen chat) {
        var self = instance;
        return self != null && self.chat == chat && self.right != null && Minecraft.getInstance().gui.screen() == self.parent;
    }

    /** The open draft's creation settings, while it shows. */
    public static JsonObject shownDraft() {
        var self = instance;
        if (self == null || self.chat == null || !self.chat.draft() || self.right == null || Minecraft.getInstance().gui.screen() != self.parent) return null;
        return self.chat.creationSettings();
    }

    /** Opens a new agent's draft once BB's defaults for it arrive. */
    private void draftAgent(JsonObject settings) {
        var client = Minecraft.getInstance();
        // A blank project, with none loaded, leaves the choice to the draft.
        String draftProject = AgentModels.text(settings, "projectId");
        var requestWorld = world;
        var requestScreen = parent;
        var requestAccess = access.get();
        long request = ++newAgentRequest;
        requestAccess.backendConfig().thenCombine(requestAccess.projectExecutionOptions(draftProject), (config, defaults) -> {
            var result = config.deepCopy();
            result.add("draftDefaults", defaults);
            return result;
        }).whenComplete((config, failure) -> client.execute(() -> {
            if (request != newAgentRequest || client.gui.screen() != requestScreen
                    || !Objects.equals(world, requestWorld) || parent != requestScreen || access.get() != requestAccess) return;
            if (failure != null) {
                Toasts.show("Could not start a new chat", Errors.sentence(failure));
                if (overlay()) parent.onClose();
                return;
            }
            var draft = settings.deepCopy();
            String provider = AgentModels.text(draft, "providerId");
            if (provider.isBlank()) provider = AgentModels.text(AgentModels.object(config, "draftDefaults"), "providerId");
            if (provider.isBlank()) provider = AgentModels.text(AgentModels.object(config, "generalSettings"), "defaultProviderId");
            if (!provider.isBlank()) draft.addProperty("providerId", provider);
            // A ghost placed in the world keeps its draft for as long as it waits; see SpawnGhost.
            boolean placed = draft.has("spawnAt");
            openDraft(placed ? PLACED + SpawnGhost.placement() : draftProject + ":" + provider, draft, requestAccess);
        }));
    }

    /** Development only: shows a fixture chat in the agent workspace, as an agent's chat would show. */
    public void showPreview(AgentChatScreen preview, JsonObject updates) {
        var client = Minecraft.getInstance();
        // Always the workspace: an open inventory would otherwise keep its own layout.
        if (!(client.gui.screen() instanceof AgentWorkspaceScreen)) openStandalone(null);
        if (!prepare(client.gui.screen())) throw new IllegalStateException("The agent view isn't ready");
        sidebar.previewUpdates(updates);
        if (chat != null) chat.removed();
        chat = preview;
        showChat();
    }

    private void openDraft(String key, JsonObject settings, AgentUiAccess draftAccess) {
        if (chat != null) chat.removed();
        chat = drafts.computeIfAbsent(key, unused -> {
            String draftWorld = world;
            long ghost = SpawnGhost.placement();
            // A placed ghost's composer spawns through the ghost, so nothing else you say to it spawns it too.
            Function<JsonObject, java.util.concurrent.CompletableFuture<String>> spawn = key.startsWith(PLACED)
                ? creation -> SpawnGhost.spawn(ghost, () -> draftAccess.spawn(creation)) : draftAccess::spawn;
            return new AgentChatScreen(draftAccess, settings, spawn, id -> {
                if (!Objects.equals(world, draftWorld)) return;
                var created = drafts.remove(key);
                if (created == null) return;
                if (key.startsWith(PLACED)) SpawnGhost.became(ghost, id);
                chats.put(id, created);
                if (chat == created) {
                    selected = id;
                    select.accept(id);
                    sidebar.selected(id);
                }
            });
        });
        showChat();
    }

    private void showChat() {
        selected = null;
        select.accept(null);
        sidebar.selected(null);
        chat.dock(parent, this::closeChat, this::openInventory, this::openSettings, this::chatHasKeyboard);
        right = null;
        prepare(parent);
        focus = right;
        parent.setFocused(null);
    }

    private Pane layout(Pane old, Screen screen, int x, int y, int width, int height, float scale) {
        if (width < 12) return null;
        Pane next = new Pane(screen, x, y, width, height, scale);
        if (old == null || old.screen != screen || old.width != width || old.height != height || old.scale != scale) {
            screen.init(/*? if <1.21.11 {*//*Minecraft.getInstance(), *//*?}*/Math.max(1, (int)(width / scale)), Math.max(1, (int)(height / scale)));
        }
        if (focus == old && old != null) focus = next;
        if (pressed == old && old != null) pressed = next;
        return next;
    }

    private void open(String id) {
        newAgentRequest++;
        selected = id;
        select.accept(id);
        sidebar.selected(id);
        var next = chats.computeIfAbsent(id, key -> new AgentChatScreen(access.get(), key));
        if (chat != null && chat != next) chat.removed();
        chat = next;
        chat.dock(parent, this::closeChat, this::openInventory, this::openSettings, this::chatHasKeyboard);
        right = null;
        prepare(parent);
        focus = right;
        parent.setFocused(null);
    }

    /** Opens the chat's agent's inventory in this screen's place; leaving it comes back here. A form saves first. */
    private void openInventory() {
        String id = selected;
        var from = chat;
        if (id == null || from == null) return;
        var back = backTo(parent);
        Runnable request = () -> from.inventoryResult(AgentInventoryScreen.open(access.get(), id, back));
        if (parent instanceof SettingsFormScreen form) form.closeThen(request);
        else request.run();
    }

    private void closeChat() {
        newAgentRequest++;
        if(chat!=null)chat.removed();
        dropEmptyDrafts();
        if (parent instanceof AgentWorkspaceScreen || overlay()) {
            parent.onClose();
            return;
        }
        chat = null; right = null; focus = null; pressed = null;
        selected = null;
        sidebar.selected(null);
    }

    /** A new agent you typed nothing to goes once you leave it; a placed ghost keeps its draft for as long as it waits. */
    private void dropEmptyDrafts() {
        drafts.entrySet().removeIf(entry -> {
            var draft = entry.getValue();
            if (entry.getKey().startsWith(PLACED) || draft.sending() || draft.hasDraft()) return false;
            if (draft == chat) { chat = null; right = null; }
            return true;
        });
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        if (client.level == null) {
            chats.values().forEach(AgentChatScreen::removed);drafts.values().forEach(AgentChatScreen::removed);
            world = null; parent = null; sidebar = null; chat = null;
            left = right = focus = pressed = null; selected = null; chats.clear(); drafts.clear();
            return;
        }
        boolean open = prepare(client.gui.screen());
        // Leaving the agent screens saves open settings, once.
        if (!open && hostOpen) {
            newAgentRequest++;
            chats.values().forEach(AgentChatScreen::removed);drafts.values().forEach(AgentChatScreen::removed);
            dropEmptyDrafts();
        }
        hostOpen = open;
        if (!open) return;
        sidebar.tick();
        if (chat != null) chat.tick();
    }

    private void render(ScreenEvent.Render.Post event) {
        //? if >=26.3
        if (resizeWanted) event.getGuiGraphics().requestCursor(CursorTypes.RESIZE_EW);
        showCursor();
        if (!prepare(event.getScreen())) return;
        var graphics = event.getGuiGraphics();
        //? if >=26.4 {
        int mouseX = graphics.mouseX(), mouseY = graphics.mouseY(); float partialTick = graphics.partialTicks();
        //?} else
        //int mouseX = event.getMouseX(), mouseY = event.getMouseY(); float partialTick = event.getPartialTick();
        draw(graphics, right, mouseX, mouseY, partialTick);
        // Last, so a face's tag can reach over the chat.
        draw(graphics, left, mouseX, mouseY, partialTick);
        starts.clear();
        if (parent instanceof AgentWorkspaceScreen && chat == null) {
            if (importing != null && importing.done()) importing = null;
            if (importing != null) drawImport(graphics, mouseX, mouseY);
            else drawStarts(graphics, mouseX, mouseY);
            // The screen has already drawn its own tooltip by now, so this pane's needs asking for.
            //? if >=26.4 {
            graphics.extractDeferredElements();
            //?} else if >=26.1
            //graphics.extractDeferredElements(mouseX, mouseY, partialTick);
        }
    }

    /** With no chat open, the empty pane starts an agent in this world or one of the projects used most recently. */
    private void drawStarts(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        var font = Minecraft.getInstance().font;
        var settings = TooManyAgentsClientSettings.get();
        var projects = new java.util.ArrayList<JsonObject>();
        JsonObject world = null;
        for (var item : AgentModels.array(access.get().projects(), "projects")) {
            var project = item.getAsJsonObject();
            boolean isWorld = AgentModels.text(project, "kind").equals("world");
            if (!settings.spawns(isWorld)) continue;
            if (isWorld) world = project; else projects.add(project);
        }
        projects.sort(java.util.Comparator.comparingLong((JsonObject project) -> settings.projectUsed(AgentModels.text(project, "id"))).reversed()
            .thenComparing(project -> AgentModels.text(project, "name"), String.CASE_INSENSITIVE_ORDER));
        if (world != null) projects.addFirst(world);
        var shown = projects.subList(0, Math.min(7, projects.size()));
        if (shown.isEmpty()) return;
        // Offered until the player has a project, or answers.
        boolean offer = settings.spawns(false) && !Tips.known(Tips.Tip.IMPORT)
            && projects.stream().allMatch(project -> java.util.Set.of("world", "personal").contains(AgentModels.text(project, "kind")));

        int width = offer ? Math.min(180, parent.width - paneStart() - 16) : font.width("New agent in");
        for (var project : shown) width = Math.max(width, 12 + font.width(startName(project)));
        int x = (paneStart() + parent.width - width) / 2, y = parent.height / 2 - (shown.size() * 14 + 14 + (offer ? 64 : 0)) / 2;
        g.text(font, "New agent in", x, y, 0xFF6E6E6E, false);
        y += 14;
        for (var project : shown) {
            boolean over = start(g, x, y, width, mouseX, mouseY, () -> newAgent(projectSettings(AgentModels.text(project, "id"))));
            Draw.project(g, 0xFF000000 | toomanyagents.ProjectColor.rgb(toomanyagents.ProjectColor.of(project)), x, y + 1);
            g.text(font, startName(project), x + 12, y, over ? 0xFFFFFFFF : 0xFFAEB6B5, false);
            y += 14;
        }
        if (!offer) return;
        y += 8;
        boolean over = area(g, x, y, width, 34, mouseX, mouseY, () -> importing = new ProjectImport(access.get(), () -> {}));
        g.outline(x, y, width, 34, over ? 0xFFFFFFFF : 0xFF6E6E6E);
        g.text(font, "Import projects", x + 8, y + 7, 0xFFFFFFFF, false);
        g.text(font, Draw.ellipsis("From this computer", width - 28), x + 8, y + 19, 0xFF8A8A8A, false);
        g.text(font, ">", x + width - 13, y + 13, over ? 0xFFFFFFFF : 0xFFAEB6B5, false);
        link(g, "Not now", x, y + 44, 0xFF6E6E6E, mouseX, mouseY, () -> Tips.learn(Tips.Tip.IMPORT));
    }

    /** The git repositories to import as projects, each ticked or not, where the empty pane's rows were. */
    private void drawImport(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        var choosing = importing;
        var font = Minecraft.getInstance().font;
        int width = Math.min(280, parent.width - paneStart() - 16);
        var note = font.split(net.minecraft.network.chat.Component.literal(choosing.note()), width);
        int noteHeight = note.isEmpty() ? 0 : note.size() * 10 + 6;
        int x = (paneStart() + parent.width - width) / 2, y = Math.max(8, (parent.height - (14 + choosing.repos().size() * 14 + noteHeight + 20)) / 2);
        g.text(font, "Import projects", x, y, 0xFF6E6E6E, false);
        y += 14;
        for (var repo : choosing.repos()) {
            boolean over = start(g, x, y, width, mouseX, mouseY, () -> choosing.toggle(repo)), ticked = choosing.ticked(repo);
            g.outline(x, y - 1, 10, 10, ticked ? 0xFFFFFFFF : 0xFF6E6E6E);
            if (ticked) g.text(font, "✔", x + (10 - font.width("✔")) / 2 + 1, y, 0xFFFFFFFF, false);
            String failure = choosing.failure(repo), ago = failure.isEmpty() ? AgentModels.ago(repo.activeAt()) : "";
            int right = x + width - font.width(ago);
            String name = Draw.ellipsis(repo.name(), failure.isEmpty() ? right - 8 - (x + 16) : width / 2 - 16);
            g.text(font, name, x + 16, y, over ? 0xFFFFFFFF : 0xFFAEB6B5, false);
            g.text(font, ago, right, y, 0xFF6E6E6E, false);
            int at = x + 16 + font.width(name) + 8;
            var folder = java.nio.file.Path.of(repo.path()).getParent();
            if (!failure.isEmpty()) {
                String shown = Draw.ellipsis(failure, right - at);
                g.text(font, shown, at, y, Composer.ERROR, false);
                if (over && !shown.equals(failure)) g.setTooltipForNextFrame(font, font.split(net.minecraft.network.chat.Component.literal(failure), 170), mouseX, mouseY);
            // The folder it is in tells two of the same name apart, where there is room.
            } else if (folder != null && right - 8 - at > 30) g.text(font, Draw.ellipsis(ProjectScreen.home(folder.toString()), right - 8 - at), at, y, 0xFF6E6E6E, false);
            y += 14;
        }
        y += 6;
        for (var line : note) { g.text(font, line, x, y, 0xFFAEB6B5, false); y += 10; }
        if (!note.isEmpty()) y += 6;
        if (!choosing.action().isEmpty()) x += link(g, choosing.action(), x, y, choosing.busy() ? 0xFF6E6E6E : 0xFFFFFFFF, mouseX, mouseY, choosing::add);
        if (choosing.lookFailed()) x += link(g, "Try again", x, y, 0xFFFFFFFF, mouseX, mouseY, choosing::look);
        if (!choosing.busy() && choosing.repos().isEmpty()) x += link(g, "Choose a folder…", x, y, 0xFFAEB6B5, mouseX, mouseY, () -> { importing = null; openProject(""); });
        link(g, "Back", x, y, 0xFF6E6E6E, mouseX, mouseY, () -> importing = null);
    }

    /** Where the empty pane begins, beside the sidebar. */
    private int paneStart() { return left == null ? 8 : left.x + left.width + 12; }

    /** A row of the empty pane that runs action when clicked; says whether the mouse is over it, which lights it. */
    private boolean start(GuiGraphicsExtractor g, int x, int y, int width, int mouseX, int mouseY, Runnable action) {
        return area(g, x - 4, y - 3, width + 8, 14, mouseX, mouseY, action);
    }

    private boolean area(GuiGraphicsExtractor g, int x, int y, int width, int height, int mouseX, int mouseY, Runnable action) {
        boolean over = mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
        if (over) g.fill(x, y, x + width, y + height, 0x28FFFFFF);
        starts.add(new Start(action, x, y, x + width, y + height));
        return over;
    }

    /** A row that is only its words. Returns the room it takes beside another. */
    private int link(GuiGraphicsExtractor g, String label, int x, int y, int color, int mouseX, int mouseY, Runnable action) {
        var font = Minecraft.getInstance().font;
        g.text(font, label, x, y, start(g, x, y, font.width(label), mouseX, mouseY, action) ? 0xFFFFFFFF : color, false);
        return font.width(label) + 14;
    }

    private static String startName(JsonObject project) {
        return AgentModels.text(project, "kind").equals("world") ? "This world" : AgentModels.text(project, "name");
    }

    private void draw(GuiGraphicsExtractor graphics, Pane pane, int mouseX, int mouseY, float partialTick) {
        if (pane == null) return;
        Draw.flush(graphics);
        //? if >=26.3 {
        var local = new PanelGraphics(graphics, pane, (int) pane.localX(mouseX), (int) pane.localY(mouseY));
        //?} else {
        /*var local = new PanelGraphics(graphics, pane);
        *///?}
        // The sidebar's face tags and slid-out rows reach far past its own width.
        int width = pane == left ? Minecraft.getInstance().getWindow().getGuiScaledWidth() : pane.screen.width;
        // Docked beside the sidebar, the chat's edges run the screen's full height like the sidebar's.
        int screenHeight = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        if (pane == right && details != null) local.enableScissor((int) Math.floor(pane.localX(details[0])), 0, width, pane.screen.height);
        else if (pane == right && standalone()) local.enableScissor(0, (int) Math.floor(-pane.y / pane.scale), width, (int) Math.ceil((screenHeight - pane.y) / pane.scale));
        else local.enableScissor(0, 0, width, pane.screen.height);
        pane.screen./*? if >=26.1 {*/extractRenderStateWithTooltipAndSubtitles/*?} else {*//*renderWithTooltip*//*?}*/(local/*? if <26.4 {*//*, (int)pane.localX(mouseX), (int)pane.localY(mouseY), partialTick*//*?}*/);
        Draw.flush(local);
        local.disableScissor();
    }

    private Pane at(double x, double y) {
        if (left != null && y >= left.y && y < left.y + left.height && sidebar.reaches(left.localX(x), left.localY(y))) return left;
        if (right != null && details != null && x >= details[0] && x < details[1] && y >= right.y && y < right.y + right.height) return right;
        return right != null && right.contains(x, y) ? right : null;
    }

    /** Whether the sidebar or a chat is open here, over the screen's own. */
    static boolean covers(double x, double y) {
        return instance != null && instance.parent != null && instance.parent == Minecraft.getInstance().gui.screen() && instance.at(x, y) != null;
    }

    private void click(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!prepare(event.getScreen())) return;
        Pane pane = at(event.getMouseX(), event.getMouseY());
        // A click outside the usage popup only closes it.
        if (pane != left && sidebar != null && sidebar.closeUsage()) { event.setCanceled(true); return; }
        if (pane == null) {
            for (var start : starts) if (event.getMouseX() >= start.x0() && event.getMouseX() < start.x1() && event.getMouseY() >= start.y0() && event.getMouseY() < start.y1()) {
                event.setCanceled(true);
                start.action().run();
                return;
            }
            if (focus != null) focus.screen.setFocused(null);
            focus = pressed = null;
            return;
        }
        event.setCanceled(true);
        pressed = pane;
        // The sidebar takes no typed keys, so an open chat keeps the keyboard.
        if (pane == left && right != null) {
            focus = right;
            parent.setFocused(null);
            //? if >=26.3 {
            pane.screen.mouseClicked(new MouseButtonEvent(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getMouseButtonEvent().buttonInfo()), event.isDoubleClick());
            //?} else
            //pane.screen.mouseClicked(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getButton());
            return;
        }
        if (focus != null && focus.screen != pane.screen) focus.screen.setFocused(null);
        focus = pane;
        parent.setFocused(null);
        //? if >=26.3 {
        pane.screen.mouseClicked(new MouseButtonEvent(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getMouseButtonEvent().buttonInfo()), event.isDoubleClick());
        //?} else
        //pane.screen.mouseClicked(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getButton());
    }

    private void release(ScreenEvent.MouseButtonReleased.Pre event) {
        if (!prepare(event.getScreen())) return;
        Pane pane = pressed;
        pressed = null;
        if (pane != null) {
            event.setCanceled(true);
            //? if >=26.3 {
            pane.screen.mouseReleased(new MouseButtonEvent(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getMouseButtonEvent().buttonInfo()));
            //?} else
            //pane.screen.mouseReleased(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getButton());
        }
    }

    private void drag(ScreenEvent.MouseDragged.Pre event) {
        if (!prepare(event.getScreen()) || pressed == null) return;
        event.setCanceled(true);
        //? if >=26.3 {
        pressed.screen.mouseDragged(new MouseButtonEvent(pressed.localX(event.getMouseX()), pressed.localY(event.getMouseY()), event.getMouseButtonEvent().buttonInfo()),
            event.getDragX() / pressed.scale, event.getDragY() / pressed.scale);
        //?} else {
        /*pressed.screen.mouseDragged(pressed.localX(event.getMouseX()), pressed.localY(event.getMouseY()),
            event.getMouseButton(), event.getDragX() / pressed.scale, event.getDragY() / pressed.scale);
        *///?}
    }

    private void scroll(ScreenEvent.MouseScrolled.Pre event) {
        if (!prepare(event.getScreen())) return;
        Pane pane = at(event.getMouseX(), event.getMouseY());
        if (pane == null) return;
        event.setCanceled(true);
        pane.screen.mouseScrolled(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getScrollDeltaX(), event.getScrollDeltaY());
    }

    private void key(ScreenEvent.KeyPressed.Pre event) {
        if (!prepare(event.getScreen())) return;
        int key = event./*? if >=26.3 {*/getKey/*?} else {*//*getKeyCode*//*?}*/();
        // The digit isn't typed: the agent key is still held when its character comes.
        if (keysShown() && !chatClaimsNumbers() && sidebar.shortcut(key)) { event.setCanceled(true); return; }
        // The sidebar types nothing: after a click on it, only Escape is its key, and the rest stay the inventory's.
        if (focus == null || focus == left && key != InputConstants.KEY_ESCAPE) return;
        event.setCanceled(true);
        boolean text = typesText();
        // The inventory key leaves, as it does in Minecraft's own menus, and so does the key that opened the workspace, unless it is
        // being typed; with the agent key held it leaves from the chat too.
        //? if >=26.3 {
        boolean leave = Minecraft.getInstance().options.keyInventory.matches(event.getKeyEvent()) || standalone() && workspaceKey.matches(event.getKeyEvent());
        //?} else
        //boolean leave = Minecraft.getInstance().options.keyInventory.matches(key, event.getScanCode()) || standalone() && workspaceKey.matches(key, event.getScanCode());
        if ((!text || Composer.keys()) && leave) parent.onClose();
        // Escape dismisses a popup, then anything the chat has open, then leaves the whole screen.
        else if (key == InputConstants.KEY_ESCAPE && sidebar.pickerOpen()) sidebar.keyPressed(/*? if >=26.3 {*/event.getKeyEvent()/*?} else {*//*key, event.getScanCode(), event.getModifiers()*//*?}*/);
        else if (key == InputConstants.KEY_ESCAPE && focus == right && chat != null && chat.consumesEscape()) chat.keyPressed(/*? if >=26.3 {*/event.getKeyEvent()/*?} else {*//*key, event.getScanCode(), event.getModifiers()*//*?}*/);
        else if (key == InputConstants.KEY_ESCAPE) parent.onClose();
        else focus.screen.keyPressed(/*? if >=26.3 {*/event.getKeyEvent()/*?} else {*//*key, event.getScanCode(), event.getModifiers()*//*?}*/);
    }

    private void keyReleased(ScreenEvent.KeyReleased.Pre event) {
        if (!prepare(event.getScreen()) || focus == null || focus == left) return;
        event.setCanceled(true);
        //? if >=26.3 {
        focus.screen.keyReleased(event.getKeyEvent());
        //?} else
        //focus.screen.keyReleased(event.getKeyCode(), event.getScanCode(), event.getModifiers());
    }

    private void character(ScreenEvent.CharacterTyped.Pre event) {
        if (!prepare(event.getScreen()) || focus == null || focus == left) return;
        event.setCanceled(true);
        //? if >=26.3 {
        focus.screen.charTyped(event.getCharacterEvent());
        //?} else
        //focus.screen.charTyped(event.getCodePoint(), event.getModifiers());
    }

    private void effects(ScreenEvent.RenderInventoryMobEffects event) {
        if (supports(event.getScreen())) event.setCompact(true);
    }

    public Screen inputScreen(Screen screen) { return prepare(screen) && focus != null ? focus.screen : screen; }

    /** Diagnostic coordinates are converted back to the host screen's coordinate space. */
    public JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("selectedAgent", selected);
        result.addProperty("draft", chat != null && chat.draft());
        var widgets = new JsonArray();
        if (prepare(Minecraft.getInstance().gui.screen())) {
            if (left != null) describe(left, "sidebar", result, widgets);
            if (right != null) describe(right, "chat", result, widgets);
            result.addProperty("sidebarOpen", sidebar.openness());
            result.add("sidebarState", sidebar.diagnostics());
            var numbered = new JsonArray();
            sidebar.numbered().forEach(numbered::add);
            result.add("numbered", numbered);
            result.addProperty("keysShown", keysShown());
            if (chat != null) result.add("composer", chat.composerDiagnostics());
            if (parent instanceof AgentWorkspaceScreen)
                result.addProperty("sidebarCollapsed", TooManyAgentsClientSettings.get().sidebarCollapsed());
            if (parent instanceof AbstractContainerScreen<?> inventory) {
                var bounds = new JsonObject();
                bounds.addProperty("x", inventory.getLeftPos()); bounds.addProperty("y", inventory.getTopPos());
                bounds.addProperty("width", inventory./*? if >=26.1 {*/getImageWidth/*?} else {*//*getXSize*//*?}*/()); bounds.addProperty("height", inventory./*? if >=26.1 {*/getImageHeight/*?} else {*//*getYSize*//*?}*/());
                var carried = inventory.getMenu().getCarried();
                bounds.addProperty("carriedCount", carried.getCount());
                var slots = new JsonArray();
                for (var slot : inventory.getMenu().slots) {
                    var row = new JsonObject();
                    row.addProperty("index", slot.index);
                    row.addProperty("x", inventory.getLeftPos() + slot.x + 8);
                    row.addProperty("y", inventory.getTopPos() + slot.y + 8);
                    row.addProperty("count", slot.getItem().getCount());
                    row.addProperty("item", net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(slot.getItem().getItem()).toString());
                    slots.add(row);
                }
                bounds.add("slots", slots);
                result.add("inventory", bounds);
            }
        }
        result.add("widgets", widgets);
        return result;
    }

    private void describe(Pane pane, String name, JsonObject result, JsonArray widgets) {
        var bounds = new JsonObject();
        bounds.addProperty("x", pane.x); bounds.addProperty("y", pane.y);
        bounds.addProperty("width", pane.width); bounds.addProperty("height", pane.height); bounds.addProperty("scale", pane.scale);
        result.add(name, bounds);
        describeWidgets(pane.screen, pane, name, widgets);
    }

    private void describeWidgets(ContainerEventHandler handler, Pane pane, String name, JsonArray widgets) {
        for (var child : handler.children()) {
            if (child instanceof AbstractWidget widget) {
                var row = new JsonObject();
                row.addProperty("panel", name); row.addProperty("type", widget.getClass().getSimpleName());
                row.addProperty("label", widget.getMessage().getString());
                row.addProperty("x", pane.x + widget.getX() * pane.scale); row.addProperty("y", pane.y + widget.getY() * pane.scale);
                row.addProperty("width", widget.getWidth() * pane.scale); row.addProperty("height", widget.getHeight() * pane.scale);
                row.addProperty("active", widget.active); row.addProperty("visible", widget.visible); row.addProperty("focused", widget.isFocused());
                if (widget instanceof EditBox edit) row.addProperty("text", edit.getValue());
                if (widget instanceof MultiLineEditBox edit) row.addProperty("text", edit.getValue());
                //? if >=26.3
                if (widget instanceof TextArea edit) row.addProperty("text", edit.getValue());
                widgets.add(row);
            }
            if (child instanceof ContainerEventHandler nested) describeWidgets(nested, pane, name, widgets);
        }
    }

    private static final class PanelGraphics extends GuiGraphicsExtractor {
        private final Pane pane;
        //? if >=26.3 {
        PanelGraphics(GuiGraphicsExtractor parent, Pane pane, int mouseX, int mouseY) {
            super(Minecraft.getInstance(), Minecraft.getInstance().gameRenderer.gameRenderState().guiRenderState, mouseX, mouseY);
            this.pane = pane;
            pose().set(parent.pose());
            pose().translate(pane.x, pane.y);
            pose().scale(pane.scale, pane.scale);
        }
        // The super constructor sizes its scissor stack, in screen coordinates, before the pane is known.
        @Override public int guiWidth() { return pane == null ? super.guiWidth() : pane.screen.width; }
        @Override public int guiHeight() { return pane == null ? super.guiHeight() : pane.screen.height; }
        //?} else {
        /*PanelGraphics(GuiGraphicsExtractor parent, Pane pane) {
            super(Minecraft.getInstance(), Minecraft.getInstance().renderBuffers().bufferSource());
            this.pane = pane;
            pose().last().pose().set(parent.pose().last().pose());
            pose().translate(pane.x, pane.y, 400);
            pose().scale(pane.scale, pane.scale, 1);
        }
        @Override public int guiWidth() { return pane.screen.width; }
        @Override public int guiHeight() { return pane.screen.height; }
        @Override public void enableScissor(int x, int y, int right, int bottom) {
            super.enableScissor((int)Math.floor(pane.x + x * pane.scale), (int)Math.floor(pane.y + y * pane.scale),
                (int)Math.ceil(pane.x + right * pane.scale), (int)Math.ceil(pane.y + bottom * pane.scale));
        }
        *///?}
        @Override public boolean containsPointInScissor(int x, int y) {
            return super.containsPointInScissor((int)(pane.x + x * pane.scale), (int)(pane.y + y * pane.scale));
        }
    }
}
