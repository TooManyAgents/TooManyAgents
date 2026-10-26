package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import toomanyagents.ProjectColor;
import toomanyagents.stations.ProjectBlockEntity;
import toomanyagents.stations.StationBlockEntity;
import toomanyagents.stations.StationItemMenu;
import toomanyagents.stations.Stations;

/**
 * A station or project block: its project, a few actions, and a slot that copies its settings onto station items.
 * A real container the server opens, so the slots use vanilla's inventory clicks and packets.
 */
public final class BlockScreen extends AbstractContainerScreen<StationItemMenu> {
    /** A project block has no station id. */
    private record Block(AgentUiAccess access, BlockPos pos, String dimension, String stationId) {
        boolean station() { return !stationId.isBlank(); }
    }
    private record Choice(String id, String name, String color) {}
    private static final ResourceLocation ANVIL = ResourceLocation.withDefaultNamespace("textures/gui/container/anvil.png");
    private static final ResourceLocation ERROR = ResourceLocation.withDefaultNamespace("container/anvil/error");
    private static final int ROW = 12;
    private static Block opening;
    private final Block block;
    private String projectId;
    private boolean busy, choosing, projectMissing, connected;
    private int scroll;

    /** Asks the server to open the block's container; the screen appears when it does. A project block has no station id. */
    public static void open(AgentUiAccess access, BlockPos pos, String dimension, String stationId) {
        var block = new Block(access, pos, dimension, stationId);
        opening = block;
        action(block, "items", null).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            if (error == null) return;
            var client = Minecraft.getInstance();
            if (!(client.screen instanceof BlockScreen)) client.setScreen(null);
            if (client.player != null) client.player.displayClientMessage(Component.literal(AgentModels.error(error)), true);
        }));
    }
    private static java.util.concurrent.CompletableFuture<JsonObject> action(Block block, String operation, JsonObject fields) {
        var request = new JsonObject(); request.addProperty("operation", operation); request.addProperty("dimension", block.dimension()); request.addProperty("id", block.stationId());
        var xyz = new JsonArray(); xyz.add(block.pos().getX()); xyz.add(block.pos().getY()); xyz.add(block.pos().getZ()); request.add("pos", xyz);
        if (fields != null) request.add("fields", fields);
        return block.access().blockAction(request);
    }

    public BlockScreen(StationItemMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        block = opening; opening = null;
        readProject();
        imageWidth = 176; imageHeight = station() ? 205 : 182;
        titleLabelX = 8; titleLabelY = 6; inventoryLabelX = 8; inventoryLabelY = imageHeight - 94;
    }
    @Override protected void containerTick() {
        super.containerTick();
        if (busy || block == null || minecraft.level == null) return;
        String previous = projectId;
        boolean missing = projectMissing, wasConnected = connected;
        readProject();
        if (!projectId.equals(previous) || projectMissing != missing || connected != wasConnected) {
            choosing = false;
            rebuildWidgets();
        }
    }
    /** The block's project as the server last sent it, and whether BB can be asked to change it. */
    private void readProject() {
        var entity = block == null ? null : Minecraft.getInstance().level.getBlockEntity(block.pos());
        projectId = entity instanceof ProjectBlockEntity project ? project.projectId()
            : entity instanceof StationBlockEntity station ? station.station().projectId() : "";
        projectMissing = entity instanceof ProjectBlockEntity project ? project.projectMissing()
            : entity instanceof StationBlockEntity station && !station.station().projectRef().isBlank() && projectId.isBlank();
        connected = block != null && AgentModels.bbConnected(block.access());
    }

    private boolean station() { return block != null && block.station(); }
    /** The station's published row, with its occupant and saved settings. */
    private JsonObject stationRow() {
        try { return StationScreen.find(block.access(), block.stationId()); } catch (IllegalArgumentException missing) { return new JsonObject(); }
    }
    private String occupant() { return station() ? AgentModels.text(stationRow(), "agentId") : ""; }

    private List<Choice> choices() {
        var choices = new ArrayList<Choice>(); choices.add(new Choice("", "Unassigned", ""));
        if (block == null) return choices;
        for (var item : AgentModels.array(block.access().projects(), "projects")) {
            var project = item.getAsJsonObject();
            if (!AgentModels.text(project, "kind").equals("world"))
                choices.add(new Choice(AgentModels.text(project, "id"), AgentModels.text(project, "name"), ProjectColor.of(project)));
        }
        return choices;
    }
    private Choice current() {
        if (!connected) return new Choice("", "BB not connected", "");
        if (projectMissing) return new Choice("", "Project unavailable", "");
        for (var choice : choices()) if (choice.id().equals(projectId)) return choice;
        return new Choice(projectId, projectId.isBlank() ? "Unassigned" : "Unknown project", "");
    }
    // The dropdown lists the choices, then "New project…".
    private int rows() { return choices().size() + 1; }
    private int visibleRows() { return Math.max(3, Math.min(rows(), (height - topPos - 41) / ROW)); }

    @Override protected void init() {
        super.init();
        boolean ready = block != null && !busy;
        String agent = occupant();
        var project = addRenderableWidget(new Button(leftPos + 7, topPos + 17, 162, 20, Component.literal("Project"), b -> { choosing = !choosing; scroll = 0; }, n -> n.get()) {
            @Override public void renderString(GuiGraphics g, Font font, int color) {
                var choice = current();
                int x = getX() + 6, y = getY() + (getHeight() - 8) / 2;
                if (!choice.color().isBlank()) { g.fill(x, y, x + 8, y + 8, 0xFF000000 | ProjectColor.rgb(choice.color())); x += 12; }
                g.drawString(font, font.plainSubstrByWidth(choice.name(), getX() + getWidth() - 16 - x), x, y, color);
                if (active) chevron(g, getX() + getWidth() - 12, y + 2, color);
            }
        });
        project.active = ready && connected && (agent.isBlank() || projectId.isBlank());
        if (!connected) project.setTooltip(Tooltip.create(Component.literal("Connect BB to change the project.")));
        else if (projectMissing) project.setTooltip(Tooltip.create(Component.literal("Choose a project to reconnect this block. Its settings are kept.")));
        else if (!agent.isBlank() && !projectId.isBlank()) project.setTooltip(Tooltip.create(Component.literal("Archive the agent here to change the station's project.")));
        int y = topPos + 40;
        if (station()) {
            if (agent.isBlank()) {
                var spawn = addRenderableWidget(Button.builder(Component.literal("Spawn agent here"), b -> spawn()).bounds(leftPos + 7, y, 162, 20).build());
                spawn.active = ready && !projectId.isBlank();
                if (projectId.isBlank()) spawn.setTooltip(Tooltip.create(Component.literal("Choose a project first.")));
            } else addRenderableWidget(occupantButton(agent, y)).active = ready;
            y += 23;
        }
        var area = addRenderableWidget(Button.builder(Component.literal(station() ? "Show area" : "Show areas"), b -> { leaveContainer(); SurveyMode.start(); })
            .bounds(leftPos + 7, y, 80, 20).build());
        area.active = ready;
        var settings = addRenderableWidget(Button.builder(Component.literal("Settings…"), b -> settings()).bounds(leftPos + 89, y, 80, 20).build());
        settings.active = ready && (station() || choices().stream().anyMatch(c -> !c.id().isBlank() && c.id().equals(projectId)));
    }
    // The occupant's name, with what it is doing at the right; clicking opens its chat.
    private Button occupantButton(String agent, int y) {
        var snapshot = block.access().snapshot(agent);
        String name = AgentModels.text(snapshot, "name").isBlank() ? agent : AgentModels.text(snapshot, "name");
        boolean working = List.of("active", "pending", "starting", "stopping").contains(AgentModels.text(snapshot, "status"));
        return new Button(leftPos + 7, y, 162, 20, Component.literal(name), b -> { leaveContainer(); minecraft.setScreen(new AgentWorkspaceScreen(agent, null)); }, n -> n.get()) {
            @Override public void renderString(GuiGraphics g, Font font, int color) {
                String state = working ? "working" : "idle";
                int ty = getY() + (getHeight() - 8) / 2, right = getX() + getWidth() - 6 - font.width(state);
                g.drawString(font, font.plainSubstrByWidth(name, right - getX() - 12), getX() + 6, ty, color);
                g.drawString(font, state, right, ty, working ? 0xFFD860 : 0xA0A0A0);
            }
        };
    }
    private static void chevron(GuiGraphics g, int x, int y, int color) {
        for (int i = 0; i < 3; i++) g.fill(x + i, y + i, x + 5 - i, y + i + 1, color | 0xFF000000);
    }

    // As LocalPlayer.closeContainer, but straight to the next screen: closing to no screen would grab and recenter the cursor.
    private void leaveContainer() {
        var player = minecraft.player;
        player.connection.send(new ServerboundContainerClosePacket(menu.containerId));
        player.containerMenu = player.inventoryMenu;
    }
    private Runnable reopen() { var b = block; return () -> open(b.access(), b.pos(), b.dimension(), b.stationId()); }
    private void settings() {
        if (station()) {
            var row = stationRow();
            if (row.size() == 0) return;
            leaveContainer();
            minecraft.setScreen(AgentWorkspaceScreen.form((access, parent) -> new StationScreen(access, parent, row), reopen()));
            return;
        }
        leaveContainer();
        var project = projectId;
        minecraft.setScreen(AgentWorkspaceScreen.form((access, parent) -> ProjectScreen.edit(access, parent, project), reopen()));
    }
    // The creation chat starts with this station's saved defaults; the agent appears once its first message is sent.
    private void spawn() {
        var row = stationRow();
        var settings = new JsonObject(); settings.addProperty("stationId", block.stationId()); settings.addProperty("projectId", projectId);
        for (String key : new String[]{"providerId", "model", "reasoningLevel", "serviceTier", "permissionMode", "body"})
            if (!AgentModels.text(row, key).isBlank()) settings.addProperty(key, AgentModels.text(row, key));
        settings.add("behaviors", AgentModels.object(row, "behaviors").deepCopy());
        leaveContainer();
        minecraft.setScreen(null);
        InventoryAgents.spawn(settings);
    }
    private void create() {
        leaveContainer();
        var b = block;
        minecraft.setScreen(ProjectScreen.create(b.access(), null, id -> bind(b, id, reopen())).returningTo(reopen()));
    }
    private static void bind(Block block, String id, Runnable then) {
        var fields = new JsonObject(); fields.addProperty("projectId", id);
        action(block, "save", fields).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            var player = Minecraft.getInstance().player;
            if (error != null && player != null) player.displayClientMessage(Component.literal(AgentModels.error(error)), true);
            then.run();
        }));
    }
    private void choose(String id) {
        choosing = false;
        if (id.equals(projectId) && !projectMissing) return;
        busy = true; rebuildWidgets();
        var fields = new JsonObject(); fields.addProperty("projectId", id);
        // The open container's result follows the block's project, so the slot updates in place.
        action(block, "save", fields).whenComplete((result, error) -> minecraft.execute(() -> {
            busy = false;
            if (error == null) {
                projectId = AgentModels.text(result, "projectId");
                projectMissing = result.has("projectMissing") && result.get("projectMissing").getAsBoolean();
            }
            else minecraft.player.displayClientMessage(Component.literal(AgentModels.error(error)), true);
            if (minecraft.screen == this) rebuildWidgets();
        }));
    }

    @Override protected void renderBg(GuiGraphics g, float delta, int x, int y) {
        Panel.frame(g, leftPos, topPos, imageWidth, imageHeight);
        for (var slot : menu.slots) Panel.slot(g, leftPos + slot.x, topPos + slot.y);
        var input = menu.getSlot(0);
        // A faint station item shows what the empty slot takes, like a recipe ghost.
        if (!input.hasItem()) {
            g.renderFakeItem(new ItemStack(Stations.STATION_ITEM.get()), leftPos + input.x, topPos + input.y);
            g.fill(net.minecraft.client.renderer.RenderType.guiGhostRecipeOverlay(), leftPos + input.x, topPos + input.y, leftPos + input.x + 16, topPos + input.y + 16, 0x808B8B8B);
        }
        int arrowX = leftPos + 85, arrowY = topPos + input.y + 1;
        g.blit(ANVIL, arrowX, arrowY, 102, 48, 22, 15);
        if (input.hasItem() && !menu.getSlot(1).hasItem()) g.blitSprite(ERROR, arrowX - 3, arrowY - 3, 28, 21);
    }
    @Override public void render(GuiGraphics g, int x, int y, float delta) {
        super.render(g, x, y, delta);
        if (choosing) dropdown(g, x, y); else renderTooltip(g, x, y);
    }
    @Override protected void renderTooltip(GuiGraphics g, int x, int y) {
        var input = menu.getSlot(0);
        if (menu.getCarried().isEmpty() && !input.hasItem() && isHovering(input.x, input.y, 16, 16, x, y))
            g.renderTooltip(font, font.split(Component.literal(station()
                ? "Put a station item here, then take a copy carrying this station's settings. No agent comes with it."
                : projectId.isBlank() ? "Choose a project, then put a station item here to assign it."
                : "Put a station item here, then take it back assigned to " + current().name() + ". Its other settings are kept."), 160), x, y);
        else super.renderTooltip(g, x, y);
    }

    // A dark list over the container, as tall as the screen allows.
    private int dropdownX() { return leftPos + 7; }
    private int dropdownY() { return topPos + 37; }
    private int rowAt(double x, double y) {
        int rx = dropdownX(), ry = dropdownY();
        if (x < rx || x >= rx + 162 || y < ry + 1 || y >= ry + 1 + visibleRows() * ROW) return -1;
        return scroll + (int) ((y - ry - 1) / ROW);
    }
    private void dropdown(GuiGraphics g, int mx, int my) {
        var choices = choices();
        int x = dropdownX(), y = dropdownY(), shown = visibleRows(), hovered = rowAt(mx, my);
        g.pose().pushPose(); g.pose().translate(0, 0, 400);
        g.fill(x, y, x + 162, y + shown * ROW + 2, 0xFFA0A0A0);
        g.fill(x + 1, y + 1, x + 161, y + shown * ROW + 1, 0xF0101010);
        for (int i = 0; i < shown && scroll + i < rows(); i++) {
            int index = scroll + i, ry = y + 1 + i * ROW;
            if (index == hovered) g.fill(x + 1, ry, x + 161, ry + ROW, 0xFF3A3A3A);
            int tx = x + 6, ty = ry + 2;
            if (index == choices.size()) { g.drawString(font, "New project…", tx + 12, ty, 0xA0A0A0); continue; }
            var choice = choices.get(index);
            if (!choice.color().isBlank()) g.fill(tx, ty, tx + 8, ty + 8, 0xFF000000 | ProjectColor.rgb(choice.color()));
            g.drawString(font, font.plainSubstrByWidth(choice.name(), 140), tx + 12, ty, choice.id().equals(projectId) ? 0xFFFFA0 : 0xFFFFFF);
        }
        g.pose().popPose();
    }
    @Override public boolean mouseClicked(double x, double y, int button) {
        if (!choosing) return super.mouseClicked(x, y, button);
        int row = rowAt(x, y);
        choosing = false;
        if (row >= 0 && row < rows()) {
            var choices = choices();
            if (row == choices.size()) create(); else choose(choices.get(row).id());
        }
        return true;
    }
    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (!choosing) return super.mouseScrolled(x, y, horizontal, vertical);
        scroll = Math.clamp(scroll - (int) Math.signum(vertical), 0, Math.max(0, rows() - visibleRows()));
        return true;
    }
    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (choosing && key == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) { choosing = false; return true; }
        return super.keyPressed(key, scan, modifiers);
    }
    public JsonObject diagnostics() {
        var result = new JsonObject(); var slots = new JsonArray();
        result.addProperty("containerId", menu.containerId);
        for (var slot : menu.slots) {
            var row = new JsonObject(); row.addProperty("slot", slot.index);
            row.addProperty("x", leftPos + slot.x); row.addProperty("y", topPos + slot.y);
            row.addProperty("width", 16); row.addProperty("height", 16);
            var stack = slot.getItem(); row.addProperty("count", stack.getCount());
            row.addProperty("item", net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            var station = stack.get(Stations.STATION_DATA.get()); if (station != null) row.add("station", station.json());
            slots.add(row);
        }
        result.add("slots", slots); result.addProperty("carriedCount", menu.getCarried().getCount());
        result.addProperty("projectId", projectId); result.addProperty("projectMissing", projectMissing); result.addProperty("choosing", choosing);
        return result;
    }
}
