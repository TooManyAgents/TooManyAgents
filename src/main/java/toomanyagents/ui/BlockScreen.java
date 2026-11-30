package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
//? if >=1.21.9 {
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
//?}
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
//? if >=26.3
import net.minecraft.util.StringUtil;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import toomanyagents.ProjectColor;
import toomanyagents.stations.ProjectBlockEntity;
import toomanyagents.stations.Station;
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
    /**
     * A dropdown row: a project with its color square, or a machine heading with its status dot and note, as BB lists them.
     * Headings and disabled rows are dimmed and can't be picked.
     */
    private record Row(String id, String label, int swatch, boolean heading, boolean enabled, boolean current, String note) {
        Row(String id, String label, boolean enabled, boolean current) { this(id, label, 0, false, enabled, current, ""); }
    }
    private static final Identifier ANVIL = Identifier.withDefaultNamespace("textures/gui/container/anvil.png");
    private static final Identifier ERROR = Identifier.withDefaultNamespace("container/anvil/error");
    private static final int ROW = 12;
    private final Block block;
    private String projectId;
    private boolean busy, choosing, choosingMachine, projectMissing, connected;
    /** BB's machines for the project, asked once per project. */
    private JsonArray machines = new JsonArray();
    private String machinesProject = "";
    private int scroll;
    /** A station's name, at the top in place of the title. It saves on Enter or when the screen closes. */
    private EditBox name;
    /** A station's width, above and below as being set; they save when the screen closes or shows the area. */
    private int[] area;
    private AreaRow areaRow;
    private boolean hasRow;
    /** A refusal of something done here, pinned as a tooltip under the control it came from for a few seconds. */
    private String problem = "";
    private int problemX, problemY;
    private long problemUntil;

    /** Asks the server to open the block's container; the screen appears when it does. A project block has no station id. */
    public static void open(AgentUiAccess access, BlockPos pos, String dimension, String stationId) {
        var client = Minecraft.getInstance();
        var block = new Block(access, pos, dimension, stationId);
        // Another player's station is theirs alone to change; the host would refuse it anyway.
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "stations")) {
            var row = item.getAsJsonObject();
            String owner = block.station() && AgentModels.text(row, "id").equals(stationId) ? Players.owner(row) : null;
            if (owner == null) continue;
            // As the host says it.
            String name = AgentModels.text(row, "name");
            toomanyagents.Compat.tell(client.player, Component.literal(Players.ownerless(row)
                ? name + " has no owner. Break it and place your own." : name + " is " + owner + "'s station."), true);
            return;
        }
        action(block, "items", null).whenComplete((result, error) -> client.execute(() -> {
            if (error == null) return;
            if (!(client.gui.screen() instanceof BlockScreen)) client.gui.setScreen(null);
            if (client.player != null) toomanyagents.Compat.tell(client.player, Component.literal(Errors.sentence(error)), true);
        }));
    }
    private static java.util.concurrent.CompletableFuture<JsonObject> action(Block block, String operation, JsonObject fields) {
        var request = new JsonObject(); request.addProperty("operation", operation); request.addProperty("dimension", block.dimension()); request.addProperty("id", block.stationId());
        var xyz = new JsonArray(); xyz.add(block.pos().getX()); xyz.add(block.pos().getY()); xyz.add(block.pos().getZ()); request.add("pos", xyz);
        if (fields != null) request.add("fields", fields);
        return block.access().blockAction(request);
    }

    public BlockScreen(AgentUiAccess access, StationItemMenu menu, Inventory inventory, Component title) {
        //? if >=26.1 {
        super(menu, inventory, title, station(access, menu) ? StationItemMenu.STATION_WIDTH : 176, station(access, menu) ? 228 : 182);
        //?} else {
        /*super(menu, inventory, title);
        *///?}
        // The block is the one the server opened, not the last one asked for: a later request may have been refused.
        block = access == null ? null : new Block(access, menu.pos(), inventory.player.level().dimension().identifier().toString(), menu.stationId());
        readProject();
        //? if <26.1
        //imageWidth = station() ? StationItemMenu.STATION_WIDTH : 176; imageHeight = station() ? 228 : 182;
        titleLabelX = 8; titleLabelY = 6; inventoryLabelY = imageHeight - 94;
        // Over the inventory's first slot, which a station centres.
        inventoryLabelX = menu.getSlot(2).x;
    }
    @Override protected void containerTick() {
        super.containerTick();
        if (busy || block == null || minecraft.level == null) return;
        String previous = projectId, previousMachine = machine();
        boolean missing = projectMissing, wasConnected = connected;
        readProject();
        // A just-placed station's row may arrive after its screen opens; its settings and area wait for it.
        if (!projectId.equals(previous) || projectMissing != missing || connected != wasConnected || !machine().equals(previousMachine)
            || hasRow != (stationRow().size() > 0)) {
            choosing = false;
            rebuildWidgets();
        }
    }
    /** The block's project as the server last sent it, and whether BB can be asked to change it. A station's is only in its owner's row. */
    private void readProject() {
        var entity = block == null ? null : Minecraft.getInstance().level.getBlockEntity(block.pos());
        projectId = entity instanceof ProjectBlockEntity project ? project.projectId()
            : entity instanceof StationBlockEntity ? AgentModels.text(stationRow(), "projectId") : "";
        projectMissing = entity instanceof ProjectBlockEntity project ? project.projectMissing()
            : entity instanceof StationBlockEntity && AgentModels.flag(stationRow(), "projectMissing");
        connected = block != null && AgentModels.bbConnected(block.access());
    }

    private boolean station() { return block != null && block.station(); }
    //? if >=26.1
    private static boolean station(AgentUiAccess access, StationItemMenu menu) { return access != null && !menu.stationId().isBlank(); }
    private String stationName() {
        return Minecraft.getInstance().level.getBlockEntity(block.pos()) instanceof StationBlockEntity station ? station.station().name() : "";
    }
    /** Saves the typed name; a blank or taken one goes back to the station's. */
    private void rename() {
        if (name == null || !stillThere()) return;
        String typed = name.getValue().strip(), current = stationName();
        if (typed.equals(current)) return;
        if (typed.isEmpty()) { name.setValue(current); return; }
        var fields = new JsonObject(); fields.addProperty("name", typed);
        var field = name;
        action(block, "save", fields).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            if (error == null) return;
            if (minecraft.gui.screen() == this) field.setValue(stationName());
            say(Errors.sentence(error), field.getX(), field.getY() + field.getHeight());
        }));
    }
    /** Saves a changed area as the screen closes; a refusal shows above the hotbar. */
    private void saveArea() {
        var row = stationRow();
        if (area == null || row.size() == 0 || !stillThere()) return;
        int radius = (area[0] - 1) / 2;
        if (radius == number(row, "radius") && area[1] == number(row, "up") && area[2] == number(row, "down")) return;
        var fields = new JsonObject(); fields.addProperty("radius", radius); fields.addProperty("up", area[1]); fields.addProperty("down", area[2]);
        action(block, "save", fields).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            if (error == null) return;
            com.mojang.logging.LogUtils.getLogger().warn("Could not save a station's area", error);
            var player = Minecraft.getInstance().player;
            if (player != null) toomanyagents.Compat.tell(player, Component.literal("Could not save the area."), true);
        }));
    }
    /** Whether this screen's block is still in the world. One broken or replaced while open has nothing left to save. */
    private boolean stillThere() {
        var entity = block == null || minecraft == null || minecraft.level == null ? null : minecraft.level.getBlockEntity(block.pos());
        return station() ? entity instanceof StationBlockEntity s && s.station().id().equals(block.stationId()) : entity instanceof ProjectBlockEntity;
    }
    /** Shows text under a control for a few seconds, or above the hotbar once this screen has closed. */
    private void say(String text, int x, int y) {
        if (minecraft.gui.screen() != this) {
            if (minecraft.player != null) toomanyagents.Compat.tell(minecraft.player, Component.literal(text), true);
            return;
        }
        problem = text; problemX = x; problemY = y;
        problemUntil = net.minecraft.util.Util.getMillis() + 4000;
    }
    private static int number(JsonObject row, String key) { return row.has(key) ? row.get(key).getAsInt() : 0; }
    @Override public void removed() {
        rename();
        saveArea();
        super.removed();
    }
    @Override protected void /*? if >=26.1 {*/extractLabels/*?} else {*//*renderLabels*//*?}*/(GuiGraphicsExtractor g, int x, int y) {
        if (!station()) { super./*? if >=26.1 {*/extractLabels/*?} else {*//*renderLabels*//*?}*/(g, x, y); return; }
        g.text(font, playerInventoryTitle, inventoryLabelX, inventoryLabelY, 0xFF404040, false);
    }
    private void readMachines() {
        if (!station() || projectId.equals(machinesProject)) return;
        String project = machinesProject = projectId;
        machines = new JsonArray();
        if (project.isBlank() || !connected) return;
        block.access().projectCreationOptions(project).whenComplete((result, error) -> minecraft.execute(() -> {
            if (!project.equals(machinesProject) || error != null) return;
            machines = AgentModels.array(result, "machines");
            if (minecraft.gui.screen() == this) rebuildWidgets();
        }));
    }
    /** The station's machine; blank is this computer. */
    private String machine() { return station() ? AgentModels.text(stationRow(), "machine") : ""; }
    private boolean worktree() { return station() && AgentModels.flag(stationRow(), "worktree"); }
    /** The station's machine as BB lists it, or empty when BB no longer has it. */
    private JsonObject stationMachine() { return machineRow(machine()); }
    private JsonObject machineRow(String id) {
        for (var item : machines) {
            var row = item.getAsJsonObject();
            if (id.isBlank() ? AgentModels.flag(row, "local") : AgentModels.text(row, "id").equals(id)) return row;
        }
        return new JsonObject();
    }
    /** Blank until BB answers, so an unknown machine doesn't flash as offline. */
    private boolean machineOffline() { return !machines.isEmpty() && !AgentModels.flag(stationMachine(), "connected"); }
    /** "Checkout" with one machine, else "Local checkout" or "cachybon worktree", as the chat shows it. */
    private String whereLabel() {
        if (projectId.isBlank() || projectMissing) return "No project";
        if (machines.isEmpty()) return "…";
        String kind = worktree() ? "worktree" : personal() ? "workspace" : "checkout";
        if (machines.size() == 1) return kind.substring(0, 1).toUpperCase() + kind.substring(1);
        var row = stationMachine();
        if (row.size() == 0) return "Machine removed";
        return (AgentModels.flag(row, "local") ? "Local" : AgentModels.text(row, "name")) + " " + kind;
    }
    private boolean personal() { return block != null && AgentModels.personalProject(block.access().projects(), projectId); }
    private String projectUrl() {
        for (var item : AgentModels.array(block.access().projects(), "projects"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(projectId)) return AgentModels.text(item.getAsJsonObject(), "url");
        return "";
    }
    /** The station's published row, with its occupant and saved settings. */
    private JsonObject stationRow() {
        if (block == null) return new JsonObject();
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
        if (!connected) return new Choice("", "Not connected to BB", "");
        if (projectMissing) return new Choice("", "Project unavailable", "");
        for (var choice : choices()) if (choice.id().equals(projectId)) return choice;
        return new Choice(projectId, projectId.isBlank() ? "Unassigned" : "Unknown project", "");
    }
    // Projects end with "New project…". Machines list their checkout and worktree, or how to set the project up there.
    private List<Row> rows() {
        var rows = new ArrayList<Row>();
        if (!choosingMachine) {
            for (var choice : choices()) rows.add(new Row(choice.id(), choice.name(), choice.color().isBlank() ? 0 : 0xFF000000 | ProjectColor.rgb(choice.color()),
                false, true, choice.id().equals(projectId), ""));
            rows.add(new Row(null, "New project…", true, false));
            return rows;
        }
        for (var item : machines) {
            var m = item.getAsJsonObject();
            boolean local = AgentModels.flag(m, "local"), online = AgentModels.flag(m, "connected"), setUp = AgentModels.flag(m, "setUp");
            // This computer is saved as blank, so station items carry it to other worlds as "here".
            String id = local ? "" : AgentModels.text(m, "id"), name = AgentModels.text(m, "name");
            boolean chosen = id.equals(machine());
            // The screen is too narrow for BB's name and "this computer" badge, so this computer goes by that alone.
            if (machines.size() > 1) rows.add(new Row("", local ? "This computer" : name, online ? 0xFF5FD068 : 0, true, false, false, local || online ? "" : AgentModels.lastSeen(m)));
            if (!setUp) rows.add(new Row("setup", "+ Set up on " + name + "…", !projectUrl().isBlank(), false));
            else if (!online) rows.add(new Row("", checkoutLabel(), false, false));
            else {
                rows.add(new Row(id + ":checkout", checkoutLabel(), true, chosen && !worktree()));
                if (AgentModels.flag(m, "worktree")) rows.add(new Row(id + ":worktree", "Worktree", true, chosen && worktree()));
            }
        }
        return rows;
    }
    private String checkoutLabel() { return personal() ? "Personal workspace" : "Project checkout"; }
    private int visibleRows() { return Math.max(3, Math.min(rows().size(), (height - dropdownY() - 4) / ROW)); }

    @Override protected void init() {
        super.init();
        boolean ready = block != null && !busy;
        String agent = occupant();
        readMachines();
        // A station pairs its controls two to a row: name and agent, project and where it runs.
        int half = (inner() - 2) / 2, right = leftPos + 9 + half;
        if (station()) {
            // Rebuilding keeps what you've typed.
            var typed = name;
            //? if >=26.3 {
            name = addRenderableWidget(new EditBox(font, leftPos + 7, topPos + 7, half, 20, Component.literal("Name")) {
                // Text with an unprintable character is refused whole.
                @Override public void insertText(String text) { if (StringUtil.filterText(text).codePoints().noneMatch(Station::unprintable)) super.insertText(text); }
            });
            //?} else
            //name = addRenderableWidget(new EditBox(font, leftPos + 7, topPos + 7, half, 20, Component.literal("Name")));
            name.setMaxLength(32);
            //? if <26.3
            //name.setFilter(text -> text.codePoints().noneMatch(Station::unprintable));
            name.setValue(typed != null ? typed.getValue() : stationName());
            name.setFocused(typed != null && typed.isFocused());
            name.setEditable(block != null);
            if (agent.isBlank()) {
                var spawn = addRenderableWidget(Button.builder(Component.literal("Spawn agent here"), b -> spawn()).bounds(right, topPos + 7, half, 20).build());
                boolean spawns = toomanyagents.TooManyAgentsClientSettings.get().spawns(false);
                spawn.active = ready && spawns && !projectId.isBlank() && !machineOffline();
                if (!spawns) spawn.setTooltip(Tooltip.create(Component.literal("Project agents are turned off in your settings.")));
                else if (projectId.isBlank()) spawn.setTooltip(Tooltip.create(Component.literal("Choose a project first.")));
                else if (machineOffline()) spawn.setTooltip(Tooltip.create(Component.literal(stationMachine().size() == 0
                    ? "This station's machine was removed from BB. Choose another machine."
                    : AgentModels.text(stationMachine(), "name") + " is offline. Reconnect it in BB, or choose another machine.")));
            } else addRenderableWidget(occupantButton(agent, right, topPos + 7, half)).active = ready;
        }
        var project = addRenderableWidget(new Button(leftPos + 7, projectY(), station() ? half : inner(), 20, Component.literal("Project"), b -> toggleDropdown(false), n -> n.get()) {
            //? if >=26.1 {
            @Override protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
                extractDefaultSprite(g);
                renderString(g, font, getLabelTextColor() & 0xFFFFFF | Mth.ceil(alpha * 255.0F) << 24);
            }
            //?}
            /*? if <26.1 {*//*@Override*//*?}*/ public void renderString(GuiGraphicsExtractor g, Font font, int color) {
                var choice = current();
                int x = getX() + 6, y = getY() + (getHeight() - 8) / 2;
                if (!choice.color().isBlank()) { g.fill(x, y, x + 8, y + 8, 0xFF000000 | ProjectColor.rgb(choice.color())); x += 12; }
                g.text(font, font.plainSubstrByWidth(choice.name(), getX() + getWidth() - 16 - x), x, y, color);
                if (active) chevron(g, getX() + getWidth() - 12, y + 2, color);
            }
        });
        project.active = ready && connected && (agent.isBlank() || projectId.isBlank());
        if (!connected) project.setTooltip(Tooltip.create(Component.literal("BB isn't connected yet.")));
        else if (projectMissing) project.setTooltip(Tooltip.create(Component.literal("Choose a project to reconnect this block. Its settings are kept.")));
        else if (!agent.isBlank() && !projectId.isBlank()) project.setTooltip(Tooltip.create(Component.literal("Archive the agent here to change the station's project.")));
        if (station()) {
            // Where the station's agents run: a machine, and its checkout or a worktree.
            var where = addRenderableWidget(new Button(right, projectY(), half, 20, Component.literal("Where"), b -> toggleDropdown(true), n -> n.get()) {
                //? if >=26.1 {
            @Override protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
                extractDefaultSprite(g);
                renderString(g, font, getLabelTextColor() & 0xFFFFFF | Mth.ceil(alpha * 255.0F) << 24);
            }
            //?}
            /*? if <26.1 {*//*@Override*//*?}*/ public void renderString(GuiGraphicsExtractor g, Font font, int color) {
                    int x = getX() + 6, ty = getY() + (getHeight() - 8) / 2;
                    g.text(font, font.plainSubstrByWidth(whereLabel(), getX() + getWidth() - 16 - x), x, ty, machineOffline() ? 0xFFFF9A9A : color);
                    if (active) chevron(g, getX() + getWidth() - 12, ty + 2, color);
                }
            });
            where.active = ready && agent.isBlank() && !machines.isEmpty();
            if (!agent.isBlank()) where.setTooltip(Tooltip.create(Component.literal("Archive the agent here to change where this station's agents run.")));
        }
        int y = projectY() + 23;
        // Leaving the container saves the area first, so the area shown is the one just set.
        var show = addRenderableWidget(Button.builder(Component.literal(station() ? "Show area" : "Show areas"), b -> { InventoryAgents.leaveContainer(); SurveyMode.start(); })
            .bounds(leftPos + 7, y, half, 20).build());
        show.active = ready;
        var settings = addRenderableWidget(Button.builder(Component.literal("Settings…"), b -> settings()).bounds(right, y, half, 20).build());
        settings.active = ready && (station() ? stationRow().size() > 0 : !personal() && choices().stream().anyMatch(c -> !c.id().isBlank() && c.id().equals(projectId)));
        areaRow = null;
        var row = stationRow();
        hasRow = row.size() > 0;
        if (station() && row.size() > 0) {
            if (area == null) area = new int[] {number(row, "radius") * 2 + 1, number(row, "up"), number(row, "down")};
            areaRow = new AreaRow(leftPos + 7, y + 23,
                new Stepper(font, area[0], 1, Station.MAX_RADIUS * 2 + 1, 2, v -> area[0] = v, ready),
                new Stepper(font, area[1], 0, Station.MAX_HEIGHT, 1, v -> area[1] = v, ready),
                new Stepper(font, area[2], 0, Station.MAX_HEIGHT, 1, v -> area[2] = v, ready));
            areaRow.widgets().forEach(this::addRenderableWidget);
        }
    }
    /** The width of a full row of controls, 7 in from each side. */
    private int inner() { return imageWidth - 14; }
    // The occupant's name, with what it is doing at the right; clicking opens its chat.
    private Button occupantButton(String agent, int x, int y, int width) {
        var snapshot = block.access().snapshot(agent);
        String name = AgentModels.text(snapshot, "name").isBlank() ? agent : AgentModels.text(snapshot, "name");
        boolean working = AgentOrder.working(snapshot);
        return new Button(x, y, width, 20, Component.literal(name), b -> { InventoryAgents.leaveContainer(); minecraft.gui.setScreen(new AgentWorkspaceScreen(agent)); }, n -> n.get()) {
            //? if >=26.1 {
            @Override protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
                extractDefaultSprite(g);
                renderString(g, font, getLabelTextColor() & 0xFFFFFF | Mth.ceil(alpha * 255.0F) << 24);
            }
            //?}
            /*? if <26.1 {*//*@Override*//*?}*/ public void renderString(GuiGraphicsExtractor g, Font font, int color) {
                String state = working ? "working" : "idle";
                int ty = getY() + (getHeight() - 8) / 2, right = getX() + getWidth() - 6 - font.width(state);
                g.text(font, font.plainSubstrByWidth(name, right - getX() - 12), getX() + 6, ty, color);
                g.text(font, state, right, ty, working ? 0xFFFFD860 : 0xFFA0A0A0);
            }
        };
    }
    private static void chevron(GuiGraphicsExtractor g, int x, int y, int color) {
        for (int i = 0; i < 3; i++) g.fill(x + i, y + i, x + 5 - i, y + i + 1, color | 0xFF000000);
    }

    private Runnable reopen() { var b = block; return () -> open(b.access(), b.pos(), b.dimension(), b.stationId()); }
    private void settings() {
        if (station()) {
            var row = stationRow();
            if (row.size() == 0) return;
            InventoryAgents.leaveContainer();
            minecraft.gui.setScreen(new StationScreen(block.access(), row, reopen()));
            return;
        }
        InventoryAgents.leaveContainer();
        minecraft.gui.setScreen(ProjectScreen.edit(block.access(), projectId, reopen()));
    }
    // A ghost waits on the station with its saved defaults; the agent appears once you talk to it or send from its composer.
    private void spawn() {
        var row = stationRow();
        var settings = new JsonObject(); settings.addProperty("stationId", block.stationId()); settings.addProperty("projectId", projectId);
        for (String key : new String[]{"machine", "providerId", "model", "reasoningLevel", "serviceTier", "permissionMode", "mob"})
            if (!AgentModels.text(row, key).isBlank()) settings.addProperty(key, AgentModels.text(row, key));
        settings.addProperty("worktree", worktree());
        settings.add("behaviors", AgentModels.object(row, "behaviors").deepCopy());
        InventoryAgents.leaveContainer();
        minecraft.gui.setScreen(null);
        SpawnGhost.place(settings, block.pos().above());
    }
    private void create() {
        InventoryAgents.leaveContainer();
        var b = block;
        minecraft.gui.setScreen(ProjectScreen.create(b.access(), reopen(), id -> bind(b, id, reopen())));
    }
    private static void bind(Block block, String id, Runnable then) {
        var fields = new JsonObject(); fields.addProperty("projectId", id);
        action(block, "save", fields).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            var player = Minecraft.getInstance().player;
            // Reopening would hide the reason under the screen.
            if (error == null) then.run();
            else if (player != null) toomanyagents.Compat.tell(player, Component.literal(Errors.sentence(error)), true);
        }));
    }
    private void toggleDropdown(boolean machine) {
        choosing = !(choosing && choosingMachine == machine);
        choosingMachine = machine; scroll = 0;
    }
    private void chooseWhere(String value) {
        choosing = false;
        if (value.equals("setup")) {
            //? if >=26.3 {
            try { com.mojang.blaze3d.Blaze3D.openUri(new java.net.URI(projectUrl())); }
            catch (java.net.URISyntaxException failure) { com.mojang.logging.LogUtils.getLogger().error("Couldn't open uri '{}'", projectUrl(), failure); }
            //?} else
            //net.minecraft.util.Util.getPlatform().openUri(projectUrl());
            return;
        }
        int split = value.lastIndexOf(':');
        String machine = value.substring(0, split);
        boolean worktree = value.endsWith(":worktree");
        if (machine.equals(machine()) && worktree == worktree()) return;
        busy = true; rebuildWidgets();
        var fields = new JsonObject(); fields.addProperty("machine", machine); fields.addProperty("worktree", worktree);
        // A provider that isn't set up on the new machine gives way to BB's default, which spawns pick from what is.
        String provider = AgentModels.text(stationRow(), "providerId");
        var row = machineRow(machine);
        boolean reset = !provider.isBlank() && AgentModels.flag(row, "connected") && !AgentModels.array(row, "providers").contains(new com.google.gson.JsonPrimitive(provider));
        if (reset) for (String key : new String[]{"providerId", "model", "reasoningLevel", "serviceTier", "permissionMode"}) fields.addProperty(key, "");
        action(block, "save", fields).whenComplete((result, error) -> minecraft.execute(() -> {
            busy = false;
            String said = error != null ? Errors.sentence(error) : reset ? "That provider isn't on " + AgentModels.text(row, "name") + ", so BB's default is used." : "";
            if (minecraft.gui.screen() == this) rebuildWidgets();
            if (!said.isEmpty()) say(said, leftPos + 9 + (inner() - 2) / 2, projectY() + 20);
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
                projectMissing = AgentModels.flag(result, "projectMissing");
            }
            if (minecraft.gui.screen() == this) rebuildWidgets();
            if (error != null) say(Errors.sentence(error), leftPos + 7, projectY() + 20);
        }));
    }

    //? if >=26.1 {
    @Override public void extractBackground(GuiGraphicsExtractor g, int x, int y, float delta) {
        super.extractBackground(g, x, y, delta);
    //?} else
    //@Override protected void renderBg(GuiGraphicsExtractor g, float delta, int x, int y) {
        Panel.frame(g, leftPos, topPos, imageWidth, imageHeight);
        for (var slot : menu.slots) Panel.slot(g, leftPos + slot.x, topPos + slot.y);
        var input = menu.getSlot(0);
        // A faint station item shows what the empty slot takes, like a recipe ghost.
        if (!input.hasItem()) {
            g.fakeItem(new ItemStack(Stations.STATION_ITEM.get()), leftPos + input.x, topPos + input.y);
            //? if >=1.21.6 {
            g.fill(leftPos + input.x, topPos + input.y, leftPos + input.x + 16, topPos + input.y + 16, 0x808B8B8B);
            //?} else
            //g.fill(net.minecraft.client.renderer.rendertype.RenderType.guiGhostRecipeOverlay(), leftPos + input.x, topPos + input.y, leftPos + input.x + 16, topPos + input.y + 16, 0x808B8B8B);
        }
        if (areaRow != null) areaRow.render(g, font);
        int arrowX = leftPos + input.x + 23, arrowY = topPos + input.y + 1;
        Draw.blit(g, ANVIL, arrowX, arrowY, 22, 15, 102, 48, 22, 15, 256, 256, -1);
        if (input.hasItem() && !menu.getSlot(1).hasItem()) Draw.sprite(g, ERROR, arrowX - 3, arrowY - 3, 28, 21, -1);
    }
    @Override public void /*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(GuiGraphicsExtractor g, int x, int y, float delta) {
        super./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(g, x, y, delta);
        if (choosing) dropdown(g, x, y);
        else {
            if (net.minecraft.util.Util.getMillis() < problemUntil) g./*? if >=1.21.6 {*/setTooltipForNextFrame/*?} else {*//*renderTooltip*//*?}*/(font, font.split(Component.literal(problem), 160), problemX - 12, problemY + 16);
            // The container draws its own tooltips last.
            //? if <26.1
            //renderTooltip(g, x, y);
        }
    }
    @Override protected void /*? if >=26.1 {*/extractTooltip/*?} else {*//*renderTooltip*//*?}*/(GuiGraphicsExtractor g, int x, int y) {
        //? if >=26.1
        if (choosing) return;
        var input = menu.getSlot(0);
        if (menu.getCarried().isEmpty() && !input.hasItem() && isHovering(input.x, input.y, 16, 16, x, y))
            g./*? if >=1.21.6 {*/setTooltipForNextFrame/*?} else {*//*renderTooltip*//*?}*/(font, font.split(Component.literal(station()
                ? "Put a station item here, then take a copy carrying this station's settings. No agent comes with it."
                : projectId.isBlank() ? "Choose a project, then put a station item here to assign it."
                : "Put a station item here, then take it back assigned to " + current().name() + ". Its other settings are kept."), 160), x, y);
        else super./*? if >=26.1 {*/extractTooltip/*?} else {*//*renderTooltip*//*?}*/(g, x, y);
    }

    private int dropdownX() { return leftPos + 7; }
    /** The project button's top: under the title, or under a station's name. */
    private int projectY() { return topPos + (station() ? 30 : 17); }
    private int dropdownY() { return projectY() + 20; }
    private int rowAt(double x, double y) {
        int rx = dropdownX(), ry = dropdownY();
        if (x < rx || x >= rx + inner() || y < ry + 1 || y >= ry + 1 + visibleRows() * ROW) return -1;
        return scroll + (int) ((y - ry - 1) / ROW);
    }
    /** A dark list over the container, as tall as the screen allows. */
    private void dropdown(GuiGraphicsExtractor g, int mx, int my) {
        var rows = rows();
        int x = dropdownX(), y = dropdownY(), shown = visibleRows(), hovered = rowAt(mx, my);
        g.pose().pushMatrix(); Draw.lift(g, 400);
        g.fill(x, y, x + inner(), y + shown * ROW + 2, 0xFFA0A0A0);
        g.fill(x + 1, y + 1, x + inner() - 1, y + shown * ROW + 1, 0xF0101010);
        for (int i = 0; i < shown && scroll + i < rows.size(); i++) {
            int index = scroll + i, ry = y + 1 + i * ROW;
            var row = rows.get(index);
            if (index == hovered && row.enabled()) g.fill(x + 1, ry, x + inner() - 1, ry + ROW, 0xFF3A3A3A);
            int tx = x + 6, ty = ry + 2;
            if (row.heading()) {
                // A machine's dot is filled while it is connected and hollow while offline.
                if (row.swatch() != 0) g.fill(tx, ty + 2, tx + 4, ty + 6, row.swatch()); else g.outline(tx, ty + 2, 4, 4, 0xFF808080);
                int note = row.note().isEmpty() ? 0 : font.width(row.note()) + 6;
                g.text(font, font.plainSubstrByWidth(row.label(), inner() - 20 - note), tx + 8, ty, 0xFFA0A0A0);
                if (note > 0) g.text(font, row.note(), x + inner() - 6 - font.width(row.note()), ty, 0xFF707070);
                continue;
            }
            if (row.swatch() != 0) g.fill(tx, ty, tx + 8, ty + 8, row.swatch());
            int color = !row.enabled() || row.id() == null ? 0xFFA0A0A0 : row.current() ? 0xFFFFFFA0 : 0xFFFFFFFF;
            g.text(font, font.plainSubstrByWidth(row.label(), inner() - 22), tx + 12, ty, color);
        }
        g.pose().popMatrix();
    }
    //? if >=1.21.9 {
    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double x = event.x(), y = event.y();
        if (!choosing) return super.mouseClicked(event, doubleClick);
    //?} else {
    /*@Override public boolean mouseClicked(double x, double y, int button) {
        if (!choosing) return super.mouseClicked(x, y, button);
    *///?}
        int index = rowAt(x, y);
        var rows = rows();
        if (index >= 0 && index < rows.size() && !rows.get(index).enabled()) return true;
        choosing = false;
        if (index >= 0 && index < rows.size()) {
            var row = rows.get(index);
            if (choosingMachine) chooseWhere(row.id());
            else if (row.id() == null) create(); else choose(row.id());
        }
        return true;
    }
    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (!choosing) return super.mouseScrolled(x, y, horizontal, vertical);
        scroll = Math.clamp(scroll - (int) Math.signum(vertical), 0, Math.max(0, rows().size() - visibleRows()));
        return true;
    }
    //? if >=1.21.9 {
    @Override public boolean keyPressed(KeyEvent event) {
        int key = event.key();
    //?} else
    //@Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (choosing && key == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE) { choosing = false; return true; }
        // Typing a name or a number takes every key but Escape, so the inventory key doesn't close the screen.
        if (getFocused() instanceof EditBox box && box.isFocused() && key != com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE) {
            if (key == com.mojang.blaze3d.platform.InputConstants.KEY_RETURN || key == com.mojang.blaze3d.platform.InputConstants.KEY_NUMPADENTER) { if (box == name) rename(); box.setFocused(false); setFocused(null); return true; }
            return box.keyPressed(/*? if >=1.21.9 {*/event/*?} else {*//*key, scan, modifiers*//*?}*/) || box.canConsumeInput();
        }
        return super.keyPressed(/*? if >=1.21.9 {*/event/*?} else {*//*key, scan, modifiers*//*?}*/);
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
