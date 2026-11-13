package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * Shared sidebar and chat, arranged around the inventory or together in a standalone screen. Beside the inventory they
 * are the player's choice: nothing, only the agents' faces, or the sidebar and chat in full.
 */
public final class InventoryAgents {
    private static InventoryAgents instance;
    private final Supplier<AgentUiAccess> access;
    private final Consumer<String> select;
    private final KeyMapping workspaceKey;
    private final Map<String, AgentChatScreen> chats = new HashMap<>();
    private final Map<String, AgentChatScreen> drafts = new HashMap<>();
    private static final String PLACED = "placed:";
    private Object world;
    private Screen parent;
    private InventoryAgentSidebar sidebar;
    private AgentChatScreen chat;
    private String selected;
    private String inventoryTarget, inventoryPending;
    // Closing an agent inventory opened from the agent view goes back there, not to the player inventory.
    private boolean inventoryFromWorkspace;
    private Pane left, right, formPane, focus, pressed;
    // Project or mod settings take the chat's place while open.
    private SettingsFormScreen form;
    private boolean pendingModSettings;
    private java.util.function.BiFunction<AgentUiAccess, Screen, SettingsFormScreen> pendingForm;
    private boolean hostOpen;
    private long newAgentRequest;
    // A panel edge under the pointer asks for the resize cursor while drawing; the next frame shows it.
    private static boolean resizeWanted, resizeShown;
    // Wide enough to keep the composer's settings on one row.
    private static final int OVERLAY_WIDTH = 540;
    private static long resizeCursor;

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
        NeoForge.EVENT_BUS.addListener(this::render);
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::click);
        NeoForge.EVENT_BUS.addListener(this::release);
        NeoForge.EVENT_BUS.addListener(this::drag);
        NeoForge.EVENT_BUS.addListener(this::scroll);
        NeoForge.EVENT_BUS.addListener(this::key);
        NeoForge.EVENT_BUS.addListener(this::keyReleased);
        NeoForge.EVENT_BUS.addListener(this::character);
        NeoForge.EVENT_BUS.addListener(this::effects);
        NeoForge.EVENT_BUS.addListener((ScreenEvent.Closing event) -> showCursor());
    }

    static void wantResize() { resizeWanted = true; }

    private static void showCursor() {
        if (resizeWanted != resizeShown) {
            if (resizeCursor == 0) resizeCursor = GLFW.glfwCreateStandardCursor(GLFW.GLFW_HRESIZE_CURSOR);
            GLFW.glfwSetCursor(Minecraft.getInstance().getWindow().getWindow(), resizeWanted ? resizeCursor : 0);
            resizeShown = resizeWanted;
        }
        resizeWanted = false;
    }

    public boolean standalone() { return parent instanceof AgentWorkspaceScreen; }

    /** Only the composer, over the world. */
    private boolean overlay() { return parent instanceof AgentComposerScreen; }

    static KeyMapping workspaceKey() { return instance == null ? null : instance.workspaceKey; }

    public JsonObject developmentState() {
        var saved = new JsonObject();
        saved.addProperty("selected", selected == null ? "" : selected);
        saved.addProperty("open", supports(Minecraft.getInstance().screen));
        saved.addProperty("settings", form instanceof TooManyAgentsSettingsScreen);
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
        client.setScreen(new AgentWorkspaceScreen(AgentModels.text(saved, "selected")));
        prepare(client.screen);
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
            chat.dock(parent, this::closeChat, this::toggleInventory, this::chatHasKeyboard);
            right = null;
        }
        if (saved.has("settings") && saved.get("settings").getAsBoolean()) openModSettings();
        else prepare(client.screen);
        if (!saved.has("open") || !saved.get("open").getAsBoolean()) client.setScreen(null);
    }

    public void forget(String id) {
        var forgotten=chats.remove(id);
        if(forgotten!=null)forgotten.removed();
        if (id.equals(selected)) {
            chat = null; right = null; focus = null; pressed = null; selected = null;
            if (sidebar != null) sidebar.selected(null);
        }
    }

    /** Whether a screen is the player's inventory showing only the agents' faces. */
    private static boolean icons(Screen screen) {
        return (screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen) && TooManyAgentsClientSettings.get().inventoryAgents().equals("icons");
    }

    public boolean supports(Screen screen) {
        var client = Minecraft.getInstance();
        boolean inventory = screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen;
        return (inventory && !TooManyAgentsClientSettings.get().inventoryAgents().equals("off")
            || screen instanceof AgentInventoryScreen || screen instanceof AgentWorkspaceScreen || screen instanceof AgentComposerScreen)
            && client.level != null && toomanyagents.TooManyAgentsClient.inWorld() && access.get() != null;
    }

    private boolean prepare(Screen screen) {
        var client = Minecraft.getInstance();
        if (screen != client.screen || !supports(screen)) return false;
        if (world != client.level) {
            chats.values().forEach(AgentChatScreen::removed);drafts.values().forEach(AgentChatScreen::removed);
            world = client.level;
            chats.clear(); drafts.clear(); selected = null; chat = null; parent = null; form = null;
            inventoryTarget = inventoryPending = null;
        }
        if (parent != screen) {
            newAgentRequest++;
            parent = screen;
            if (sidebar != null) sidebar.closePortraits();
            // A face among the inventory's icons opens its agent's chat in full.
            sidebar = new InventoryAgentSidebar(access.get(), parent, icons(screen) ? this::openInFull : this::open, project -> newAgent(projectSettings(project)), this::openProject, this::openModSettings,
                () -> showForm(new WorldLocationScreen(access.get(),parent)), this::keysShown, () -> !chatClaimsNumbers(), icons(screen));
            if (form instanceof TooManyAgentsSettingsScreen) form = null;
            if (screen instanceof AgentWorkspaceScreen workspace) {
                pendingModSettings = workspace.opensModSettings();
                pendingForm = workspace.opensForm();
                boolean keepDraft = workspace.initialAgentId().isBlank() && chat != null && chat.draft();
                selected = workspace.initialAgentId().isBlank() ? null : workspace.initialAgentId();
                if (!keepDraft) chat = selected == null ? null : chats.computeIfAbsent(selected, key -> new AgentChatScreen(access.get(), key));
                if (chat != null) select.accept(selected);
                workspace.setFileDropHandler(paths -> {
                    if (form != null) form.onFilesDrop(paths);
                    else if (chat != null) chat.onFilesDrop(paths);
                });
            }
            // A new agent's draft comes once its settings load.
            if (screen instanceof AgentComposerScreen composer) {
                selected = composer.agentId().isBlank() ? null : composer.agentId();
                chat = selected == null ? null : chats.computeIfAbsent(selected, key -> new AgentChatScreen(access.get(), key));
                if (chat != null) select.accept(selected);
            }
            if (screen instanceof AgentInventoryScreen inventory) {
                inventory.onClose(this::hideInventory);
                if (inventory.agentId().equals(inventoryPending)) {
                    inventoryPending = null;
                    if (!inventory.agentId().equals(inventoryTarget)) {
                        if (inventoryTarget == null) {
                            closeAgentInventory(inventory);
                            return prepare(client.screen);
                        }
                        requestInventory();
                    }
                } else {
                    inventoryFromWorkspace = false;
                    selected = inventory.agentId();
                    inventoryTarget = selected;
                    chat = chats.computeIfAbsent(selected, key -> new AgentChatScreen(access.get(), key));
                    select.accept(selected);
                }
            }
            sidebar.selected(selected);
            if (chat != null) chat.dock(parent, this::closeChat, this::toggleInventory, this::chatHasKeyboard);
            left = right = formPane = focus = pressed = null;
        }
        if (pendingModSettings) {
            pendingModSettings = false;
            openModSettings();
            return true;
        }
        if (pendingForm != null) {
            var next = pendingForm.apply(access.get(), parent);
            pendingForm = null;
            showForm(next);
            return true;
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
            int width = Math.min(screen.width - 8, Math.round(OVERLAY_WIDTH * scale));
            right = chat == null ? null : layout(right, chat, (screen.width - width) / 2, 0, width, screen.height - 25, scale);
            if (focus == null && right != null) focus = right;
            if (right != null && composer.takeAnswering()) chat.answer();
            return true;
        }
        var inventory = (AbstractContainerScreen<?>) screen;
        int margin = 8;
        int leftEdge = inventory.getGuiLeft();
        if (screen instanceof InventoryScreen survival && survival.getRecipeBookComponent().isVisible()) leftEdge -= 154;
        int rightEdge = inventory.getGuiLeft() + inventory.getXSize();
        // Keep vanilla effect icons and their tooltips reachable beside the inventory.
        if (!client.player.getActiveEffects().isEmpty()) rightEdge += 36;
        int rightSpace = Math.max(0, screen.width - rightEdge - margin * 2);
        int availableHeight = Math.max(1, screen.height - margin * 2);
        float scale = panelScale();
        // The sidebar sits in the corner at the faces' scale, its faces where the HUD strip draws them.
        float faces = faceScale();
        if (icons(screen)) {
            left = layout(left, sidebar, 0, 0, Math.round(InventoryAgentSidebar.RAIL * faces), screen.height, faces);
            right = formPane = null;
            details = null;
            return true;
        }
        left = layout(left, sidebar, 0, 0, Math.round(Math.max(InventoryAgentSidebar.RAIL * faces, Math.min(sidebar.preferredWidth() * faces, leftEdge - margin))), screen.height, faces);
        int chatWidth = Math.min(rightSpace, Math.round(540 * scale));
        right = chat == null || form != null ? null : layout(right, chat, rightEdge + margin, margin, chatWidth, availableHeight, scale);
        // The chat's details fill the free space between the sidebar and the inventory, when it fits them.
        int gap0 = left == null ? 0 : left.x + Math.round(sidebar.visibleWidth() * faces), gap1 = Math.min(leftEdge - margin, gap0 + Math.round(TooManyAgentsClientSettings.get().detailsWidth() * scale));
        details = right != null && gap1 - gap0 >= ChatDetails.MIN * scale ? new int[] {gap0, gap1} : null;
        if (chat != null) chat.dockDetails(right == null || details == null ? null
            : new int[] {(int) Math.floor(right.localX(gap0)), (int) Math.ceil(right.localX(gap1))});
        formPane = form == null ? null : layout(formPane, form, rightEdge + margin, margin,
            Math.min(rightSpace, Math.round(540 * scale)), availableHeight, scale);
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

    /** Text at the panels' size, as a fraction of the game's scale, for what draws at the game's scale. */
    static float textScale() { return panelScale(); }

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
        right = chat == null || form != null ? null : layout(right, chat, x, 4, width, height, scale);
        formPane = form == null ? null : layout(formPane, form, x + 4, 8, width - 12, height - 8, scale);
        if (focus == null && right != null) focus = right;
    }

    /** While the chat's open request takes the number keys, the strip's numbers wait. */
    private boolean chatClaimsNumbers() { return focus == right && chat != null && chat.claimsNumbers(); }

    /** Typed keys go to the chat. */
    private boolean chatHasKeyboard() { return focus != null && focus.screen == chat; }

    /**
     * The sidebar's number keys work while the agent key is held and the chat has no list or field open; in the inventory
     * only once a pane has focus.
     */
    private boolean keysShown() {
        boolean here = !overlay() && (focus == left || focus == right || focus == null && standalone());
        return here && form == null && Composer.keys() && (chat == null || !chat.consumesEscape());
    }

    public void openStandalone(String id) {
        Minecraft.getInstance().setScreen(new AgentWorkspaceScreen(id));
    }

    /** Opens an agent's composer over the world, on the question it waits on. */
    public void answer(String id) {
        Minecraft.getInstance().setScreen(new AgentComposerScreen(id, true));
    }

    // When a sneak-click last marked a reply read. The use key held a moment longer clicks again, which must not go on to open the composer.
    private long markedRead;

    /** A sneak-click on an agent's body marks its unread reply read. With nothing to mark, or a question waiting, it opens the composer over the world. */
    public void sneakClick(String id) {
        long now = System.currentTimeMillis();
        if (now - markedRead < 500) return;
        var agent = access.get().snapshot(id);
        boolean wanting = AgentOrder.blocked(agent);
        if (wanting || !AgentModels.unread(agent)) Minecraft.getInstance().setScreen(new AgentComposerScreen(id, wanting));
        else { access.get().markRead(id, 0); markedRead = now; }
    }

    /** Opens a project's settings, or a new project for "", in the chat's place. */
    private void openProject(String projectId) {
        showForm(projectId.isBlank() ? ProjectScreen.create(access.get(), parent) : ProjectScreen.edit(access.get(), parent, projectId));
    }

    private void openModSettings() {
        if (standalone()) { showForm(new TooManyAgentsSettingsScreen(parent, access.get())); return; }
        // From the inventory, settings open in the agent view instead.
        leaveFor(AgentWorkspaceScreen.modSettings());
    }

    private void openInFull(String agentId) { leaveFor(new AgentWorkspaceScreen(agentId)); }

    /** Closes the inventory for the agent view. */
    private void leaveFor(AgentWorkspaceScreen next) {
        leaveContainer();
        Minecraft.getInstance().setScreen(next);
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

    private void showForm(SettingsFormScreen next) {
        navigate(() -> showClosedForm(next));
    }

    private void showClosedForm(SettingsFormScreen next) {
        newAgentRequest++;
        next.dockWithHeader(() -> {
            if (form != next) return;
            form = null;
            if (focus == formPane) focus = null;
            formPane = null;
            if (prepare(parent) && focus == null) focus = right;
            // Closing settings opened from a project block returns there; going on to something else stays.
            if (parent instanceof AgentWorkspaceScreen workspace && workspace.returns()) {
                if (next.navigating()) workspace.stay();
                else workspace.onClose();
            }
        });
        form = next;
        if (focus != null) focus.screen.setFocused(null);
        prepare(parent);
        focus = formPane;
        parent.setFocused(null);
    }

    /** Saves and closes the open form; a failed save leaves it open with the error. */
    private void closeForm() { if (form != null) form.onClose(); }

    /** Keep the current pane visible until any edited settings have saved. */
    private void navigate(Runnable next) {
        Object requestWorld = world;
        Screen requestParent = parent;
        Runnable guarded = () -> {
            if (world == requestWorld && parent == requestParent && Minecraft.getInstance().screen == requestParent) next.run();
        };
        if (form != null) form.closeThen(() -> navigate(guarded));
        else guarded.run();
    }

    /**
     * Every new agent starts as a draft: in the workspace from its sidebar, and from the world in the composer alone,
     * over the world, when you right-click a ghost placed by the agent key, a summoning rod or a station (see SpawnGhost).
     */
    public static void spawn(JsonObject settings) { if (instance != null) instance.newAgent(settings); }

    public static JsonObject projectSettings(String projectId) {
        var settings = new JsonObject();
        settings.addProperty("projectId", projectId == null ? "" : projectId);
        return settings;
    }

    public void newAgent(JsonObject settings) {
        var client = Minecraft.getInstance();
        if (!supports(client.screen)) client.setScreen(new AgentComposerScreen(null, false));
        if (!prepare(client.screen)) return;
        navigate(() -> newClosedAgent(settings));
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
        if (self == null || self.chat == null || self.chat != placed() || Minecraft.getInstance().screen != self.parent) return;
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
        if (Minecraft.getInstance().screen == self.parent) self.closeChat();
        else { self.chat.removed(); self.chat = null; self.right = null; }
    }

    /** The open draft's creation settings, while it shows. */
    public static JsonObject shownDraft() {
        var self = instance;
        if (self == null || self.chat == null || !self.chat.draft() || self.right == null || Minecraft.getInstance().screen != self.parent) return null;
        return self.chat.creationSettings();
    }

    private void newClosedAgent(JsonObject settings) {
        var client = Minecraft.getInstance();
        // The global New thread action leaves project selection to the draft.
        String draftProject = AgentModels.text(settings, "projectId");
        var requestWorld = client.level;
        var requestScreen = parent;
        var requestAccess = access.get();
        long request = ++newAgentRequest;
        requestAccess.backendConfig().thenCombine(requestAccess.projectExecutionOptions(draftProject), (config, defaults) -> {
            var result = config.deepCopy();
            result.add("draftDefaults", defaults);
            return result;
        }).whenComplete((config, failure) -> client.execute(() -> {
            if (request != newAgentRequest || client.level != requestWorld || client.screen != requestScreen
                    || world != requestWorld || parent != requestScreen || access.get() != requestAccess) return;
            if (failure != null) {
                net.minecraft.client.gui.components.toasts.SystemToast.addOrUpdate(client.getToasts(),
                    net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                    net.minecraft.network.chat.Component.literal("Could not start a new chat"), net.minecraft.network.chat.Component.literal(Errors.sentence(failure)));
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
        if (!(client.screen instanceof AgentWorkspaceScreen)) openStandalone(null);
        if (!prepare(client.screen)) throw new IllegalStateException("The agent view isn't ready");
        sidebar.previewUpdates(updates);
        navigate(() -> {
            if (chat != null) chat.removed();
            chat = preview;
            showChat();
        });
    }

    private void openDraft(String key, JsonObject settings, AgentUiAccess draftAccess) {
        if (chat != null) chat.removed();
        chat = drafts.computeIfAbsent(key, unused -> {
            Object draftWorld = world;
            long ghost = SpawnGhost.placement();
            // A placed ghost's composer spawns through the ghost, so its voice can't spawn it too.
            Function<JsonObject, java.util.concurrent.CompletableFuture<String>> spawn = key.startsWith(PLACED)
                ? creation -> SpawnGhost.spawnFromComposer(ghost, () -> draftAccess.spawn(creation)) : draftAccess::spawn;
            return new AgentChatScreen(draftAccess, settings, spawn, id -> {
                if (world != draftWorld) return;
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
        hideInventory();
        selected = null;
        select.accept(null);
        sidebar.selected(null);
        chat.dock(parent, this::closeChat, this::toggleInventory, this::chatHasKeyboard);
        right = null;
        prepare(parent);
        focus = right;
        parent.setFocused(null);
    }

    private Pane layout(Pane old, Screen screen, int x, int y, int width, int height, float scale) {
        if (width < 12) return null;
        Pane next = new Pane(screen, x, y, width, height, scale);
        if (old == null || old.screen != screen || old.width != width || old.height != height || old.scale != scale) {
            screen.init(Minecraft.getInstance(), Math.max(1, (int)(width / scale)), Math.max(1, (int)(height / scale)));
        }
        if (focus == old && old != null) focus = next;
        if (pressed == old && old != null) pressed = next;
        return next;
    }

    private void open(String id) {
        navigate(() -> openClosed(id));
    }

    private void openClosed(String id) {
        newAgentRequest++;
        boolean keepInventory = inventoryTarget != null || parent instanceof AgentInventoryScreen;
        selected = id;
        select.accept(id);
        sidebar.selected(id);
        var next = chats.computeIfAbsent(id, key -> new AgentChatScreen(access.get(), key));
        if (chat != null && chat != next) chat.removed();
        chat = next;
        chat.dock(parent, this::closeChat, this::toggleInventory, this::chatHasKeyboard);
        right = null;
        prepare(parent);
        focus = right;
        parent.setFocused(null);
        if (keepInventory) {
            if (chat.hasMinecraftInventory()) {
                inventoryTarget = id;
                if (!(parent instanceof AgentInventoryScreen inventory) || !id.equals(inventory.agentId())) requestInventory();
            } else hideInventory();
        }
    }

    private void toggleInventory() {
        if (inventoryTarget != null || parent instanceof AgentInventoryScreen) hideInventory();
        else {
            inventoryTarget = selected;
            requestInventory();
        }
    }

    private void hideInventory() {
        inventoryTarget = null;
        // Wait for an outstanding open before closing: native close packets do not carry a checked menu id.
        if (inventoryPending == null && Minecraft.getInstance().screen instanceof AgentInventoryScreen inventory) {
            closeAgentInventory(inventory);
            prepare(Minecraft.getInstance().screen);
        }
    }

    private void closeAgentInventory(AgentInventoryScreen inventory) {
        inventory.closeAgentInventory(inventoryFromWorkspace ? new AgentWorkspaceScreen(selected) : null);
    }

    private void requestInventory() {
        if (inventoryPending != null || inventoryTarget == null) return;
        if (!(parent instanceof AgentInventoryScreen)) inventoryFromWorkspace = parent instanceof AgentWorkspaceScreen;
        String id = inventoryTarget;
        inventoryPending = id;
        Object requestWorld = world;
        var operation = access.get().openInventory(id);
        if (chat != null) chat.inventoryResult(operation);
        operation.whenComplete((unused, failure) -> Minecraft.getInstance().execute(() -> {
            if (failure == null || world != requestWorld || !id.equals(inventoryPending)) return;
            inventoryPending = null;
            if (inventoryTarget != null && !id.equals(inventoryTarget)) requestInventory();
            else hideInventory();
        }));
    }

    private void closeChat() {
        navigate(this::closeClosedChat);
    }

    private void closeClosedChat() {
        newAgentRequest++;
        if(chat!=null)chat.removed();
        dropEmptyDrafts();
        if (parent instanceof AgentWorkspaceScreen || overlay()) {
            parent.onClose();
            return;
        }
        hideInventory();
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
            if (sidebar != null) sidebar.closePortraits();
            world = null; parent = null; sidebar = null; chat = null;
            left = right = formPane = focus = pressed = null; selected = null; chats.clear(); drafts.clear(); form = null;
            inventoryTarget = inventoryPending = null;
            return;
        }
        boolean open = prepare(client.screen);
        // Leaving the agent screens saves open settings, once.
        if (!open && hostOpen) {
            newAgentRequest++;
            chats.values().forEach(AgentChatScreen::removed);drafts.values().forEach(AgentChatScreen::removed);
            dropEmptyDrafts();
            // Mod settings save as they change and stay open across their linked screens.
            if (form instanceof ProjectScreen) closeForm();
        }
        hostOpen = open;
        if (!open) {
            if (client.screen == null) inventoryTarget = null;
            return;
        }
        if (!(parent instanceof AgentInventoryScreen) && inventoryPending == null) inventoryTarget = null;
        sidebar.tick();
        if (chat != null) chat.tick();
        if (form != null) form.tick();
    }

    private void render(ScreenEvent.Render.Post event) {
        showCursor();
        if (!prepare(event.getScreen())) return;
        draw(event.getGuiGraphics(), right, event.getMouseX(), event.getMouseY(), event.getPartialTick());
        draw(event.getGuiGraphics(), formPane, event.getMouseX(), event.getMouseY(), event.getPartialTick());
        // Last, so a face's tag can reach over the chat.
        draw(event.getGuiGraphics(), left, event.getMouseX(), event.getMouseY(), event.getPartialTick());
        if (parent instanceof AgentWorkspaceScreen && chat == null && form == null) {
            String hint = TooManyAgentsClientSettings.get().sidebarCollapsed()
                ? "Expand the sidebar to choose an agent" : "Choose an agent to start chatting";
            int start = left == null ? 8 : left.x + left.width + 12;
            event.getGuiGraphics().drawCenteredString(Minecraft.getInstance().font, hint,
                (start + parent.width) / 2, parent.height / 2, 0xAEB6B5);
        }
    }

    private void draw(GuiGraphics graphics, Pane pane, int mouseX, int mouseY, float partialTick) {
        if (pane == null) return;
        graphics.flush();
        var local = new PanelGraphics(graphics, pane);
        // The sidebar sits at the origin at scale 1, so its face tags may reach across the whole screen.
        int width = pane == left ? Minecraft.getInstance().getWindow().getGuiScaledWidth() : pane.screen.width;
        // Docked beside the sidebar, the chat's edges run the screen's full height like the sidebar's.
        int screenHeight = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        if (pane == right && details != null) local.enableScissor((int) Math.floor(pane.localX(details[0])), 0, width, pane.screen.height);
        else if (pane == right && standalone()) local.enableScissor(0, (int) Math.floor(-pane.y / pane.scale), width, (int) Math.ceil((screenHeight - pane.y) / pane.scale));
        else local.enableScissor(0, 0, width, pane.screen.height);
        pane.screen.renderWithTooltip(local, (int)pane.localX(mouseX), (int)pane.localY(mouseY), partialTick);
        local.flush();
        local.disableScissor();
    }

    private Pane at(double x, double y) {
        if (left != null && y >= left.y && y < left.y + left.height && sidebar.reaches(left.localX(x), left.localY(y))) return left;
        if (formPane != null && formPane.contains(x, y)) return formPane;
        if (right != null && details != null && x >= details[0] && x < details[1] && y >= right.y && y < right.y + right.height) return right;
        return right != null && right.contains(x, y) ? right : null;
    }

    private void click(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!prepare(event.getScreen())) return;
        Pane pane = at(event.getMouseX(), event.getMouseY());
        // A click outside the usage popup only closes it.
        if (pane != left && sidebar != null && sidebar.closeUsage()) { event.setCanceled(true); return; }
        if (pane == null) {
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
            pane.screen.mouseClicked(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getButton());
            return;
        }
        if (focus != null && focus.screen != pane.screen) focus.screen.setFocused(null);
        focus = pane;
        parent.setFocused(null);
        pane.screen.mouseClicked(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getButton());
    }

    private void release(ScreenEvent.MouseButtonReleased.Pre event) {
        if (!prepare(event.getScreen())) return;
        Pane pane = pressed;
        pressed = null;
        if (pane != null) {
            event.setCanceled(true);
            pane.screen.mouseReleased(pane.localX(event.getMouseX()), pane.localY(event.getMouseY()), event.getButton());
        }
    }

    private void drag(ScreenEvent.MouseDragged.Pre event) {
        if (!prepare(event.getScreen()) || pressed == null) return;
        event.setCanceled(true);
        pressed.screen.mouseDragged(pressed.localX(event.getMouseX()), pressed.localY(event.getMouseY()),
            event.getMouseButton(), event.getDragX() / pressed.scale, event.getDragY() / pressed.scale);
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
        int key = event.getKeyCode();
        // The digit isn't typed: the agent key is still held when its character comes.
        if (keysShown() && !chatClaimsNumbers() && sidebar.shortcut(key)) { event.setCanceled(true); return; }
        // The sidebar types nothing: after a click on it, only Escape is its key, and the rest stay the inventory's.
        if (focus == null || focus == left && key != GLFW.GLFW_KEY_ESCAPE) return;
        event.setCanceled(true);
        var focused = focus.screen.getFocused();
        // The chat always types.
        boolean text = focused instanceof EditBox || focused instanceof MultiLineEditBox || focus == right && chat != null
            || focus.screen instanceof SettingsFormScreen form && form.capturesKeys();
        // The inventory key leaves, as it does in Minecraft's own menus, and so does the key that opened the workspace, unless it is
        // being typed; with the agent key held it leaves from the chat too.
        boolean leave = Minecraft.getInstance().options.keyInventory.matches(key, event.getScanCode()) || standalone() && workspaceKey.matches(key, event.getScanCode());
        if ((!text || Composer.keys()) && leave) navigate(parent::onClose);
        // Escape dismisses a popup, then anything the chat has open, then leaves the whole screen.
        else if (key == GLFW.GLFW_KEY_ESCAPE && sidebar.pickerOpen()) sidebar.keyPressed(key, event.getScanCode(), event.getModifiers());
        else if (key == GLFW.GLFW_KEY_ESCAPE && focus == right && chat != null && chat.consumesEscape()) chat.keyPressed(key, event.getScanCode(), event.getModifiers());
        else if (key == GLFW.GLFW_KEY_ESCAPE && focus != formPane) navigate(parent::onClose);
        else focus.screen.keyPressed(key, event.getScanCode(), event.getModifiers());
    }

    private void keyReleased(ScreenEvent.KeyReleased.Pre event) {
        if (!prepare(event.getScreen()) || focus == null || focus == left) return;
        event.setCanceled(true);
        focus.screen.keyReleased(event.getKeyCode(), event.getScanCode(), event.getModifiers());
    }

    private void character(ScreenEvent.CharacterTyped.Pre event) {
        if (!prepare(event.getScreen()) || focus == null || focus == left) return;
        event.setCanceled(true);
        focus.screen.charTyped(event.getCodePoint(), event.getModifiers());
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
        if (prepare(Minecraft.getInstance().screen)) {
            if (left != null) describe(left, "sidebar", result, widgets);
            if (right != null) describe(right, "chat", result, widgets);
            if (formPane != null) describe(formPane, "form", result, widgets);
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
                bounds.addProperty("x", inventory.getGuiLeft()); bounds.addProperty("y", inventory.getGuiTop());
                bounds.addProperty("width", inventory.getXSize()); bounds.addProperty("height", inventory.getYSize());
                var carried = inventory.getMenu().getCarried();
                bounds.addProperty("carriedCount", carried.getCount());
                var slots = new JsonArray();
                for (var slot : inventory.getMenu().slots) {
                    var row = new JsonObject();
                    row.addProperty("index", slot.index);
                    row.addProperty("x", inventory.getGuiLeft() + slot.x + 8);
                    row.addProperty("y", inventory.getGuiTop() + slot.y + 8);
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
                widgets.add(row);
            }
            if (child instanceof ContainerEventHandler nested) describeWidgets(nested, pane, name, widgets);
        }
    }

    private static final class PanelGraphics extends GuiGraphics {
        private final Pane pane;
        PanelGraphics(GuiGraphics parent, Pane pane) {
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
        @Override public boolean containsPointInScissor(int x, int y) {
            return super.containsPointInScissor((int)(pane.x + x * pane.scale), (int)(pane.y + y * pane.scale));
        }
    }
}
