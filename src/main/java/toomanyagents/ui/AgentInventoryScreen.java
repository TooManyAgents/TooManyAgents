package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import java.util.concurrent.CompletableFuture;
import toomanyagents.AgentInventoryMenu;

/** A chest-style transfer view of the full agent inventory and player storage, on its own. */
public final class AgentInventoryScreen extends AbstractContainerScreen<AgentInventoryMenu> {
    private static final Identifier BACKGROUND = Identifier.withDefaultNamespace("textures/gui/container/generic_54.png");
    // Where the next screen to open goes back to. The world opens the screen, so the request leaves this for it.
    private static Runnable nextBack;
    private static CompletableFuture<Void> pending;
    private final Runnable back;
    private boolean inventoryPositioned;
    private int previousHeight;

    public AgentInventoryScreen(AgentInventoryMenu menu, Inventory inventory, Component title) {
        //? if >=26.1 {
        super(menu, inventory, title, 176, AgentInventoryMenu.PLAYER_Y + 96);
        //?} else {
        /*super(menu, inventory, title);
        imageWidth = 176;
        imageHeight = AgentInventoryMenu.PLAYER_Y + 96;
        *///?}
        back = nextBack;
    }

    /** Asks the world to open an agent's inventory; leaving it runs back, or returns to the world for null. One request at a time. */
    public static CompletableFuture<Void> open(AgentUiAccess access, String agentId, Runnable back) {
        if (pending != null && !pending.isDone()) return pending;
        nextBack = back;
        return pending = access.openInventory(agentId);
    }

    @Override protected void init() {
        int previousTop = topPos;
        boolean wasScrollable = inventoryPositioned && previousHeight < imageHeight + 30;
        super.init();
        // The panel starts centred, as super.init places it.
        if (scrollable()) movePanel(clampTop(wasScrollable ? previousTop : minimumTop()));
        inventoryPositioned = true;
        previousHeight = height;
    }

    @Override public void onClose() {
        if (back == null) { super.onClose(); return; }
        InventoryAgents.leaveContainer();
        back.run();
    }
    private int playerInventoryLeft() { return leftPos + AgentInventoryMenu.PLAYER_X; }
    private int playerInventoryTop() { return topPos + AgentInventoryMenu.PLAYER_Y; }

    // Under the carried item, which the screen draws after its contents.
    //? if >=26.1 {
    @Override public void extractContents(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {
        super.extractContents(graphics/*? if <26.4 {*//*, mouseX, mouseY, partialTick*//*?}*/);
    //?} else {
    /*@Override public void render(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        extractTransparentBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
    *///?}
        renderVitals(graphics);
        if (scrollable()) graphics.centeredText(font, "Scroll to view both inventories", leftPos + imageWidth / 2,
            height - 9, 0xFFAEB6B5);
        //? if <26.1
        //renderTooltip(graphics, mouseX, mouseY);
    }

    //? if >=26.1 {
    @Override public void extractBackground(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {
        super.extractBackground(graphics/*? if <26.4 {*//*, mouseX, mouseY, partialTick*//*?}*/);
    //?} else {
    /*@Override public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        renderBg(graphics, partialTick, mouseX, mouseY);
    }

    @Override protected void renderBg(GuiGraphicsExtractor graphics, float partialTick, int mouseX, int mouseY) {
    *///?}
        Draw.blit(graphics, BACKGROUND, leftPos, topPos, imageWidth, AgentInventoryMenu.PLAYER_Y, 0, 0, imageWidth, AgentInventoryMenu.PLAYER_Y, 256, 256, -1);
        Draw.blit(graphics, BACKGROUND, leftPos, playerInventoryTop(), imageWidth, 96, 0, 126, imageWidth, 96, 256, 256, -1);
        // The last agent row contains equipment, not four extra storage slots.
        graphics.fill(leftPos + 97, topPos + 89, leftPos + 169, topPos + 107, 0xFFC6C6C6);
    }

    @Override protected void /*? if >=26.1 {*/extractLabels/*?} else {*//*renderLabels*//*?}*/(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY*//*?}*/) {
        graphics.text(font, font.plainSubstrByWidth(title.getString(), imageWidth - 16), 8, 6, 0xFF404040, false);
        graphics.text(font, playerInventoryTitle, 8, AgentInventoryMenu.PLAYER_Y + 3, 0xFF404040, false);
    }

    private static final Identifier HEART_CONTAINER = Identifier.withDefaultNamespace("hud/heart/container"),
        HEART_FULL = Identifier.withDefaultNamespace("hud/heart/full"), HEART_HALF = Identifier.withDefaultNamespace("hud/heart/half"),
        FOOD_EMPTY = Identifier.withDefaultNamespace("hud/food_empty"), FOOD_FULL = Identifier.withDefaultNamespace("hud/food_full"),
        FOOD_HALF = Identifier.withDefaultNamespace("hud/food_half");

    /** A mortal body's hearts and hunger above the panel, laid out as the HUD lays out the player's above the hotbar. */
    private void renderVitals(GuiGraphicsExtractor graphics) {
        int health = menu.vitals.get(0), max = menu.vitals.get(1), food = menu.vitals.get(2);
        if (max <= 0) return;
        int bottom = topPos - 10, hearts = (max + 1) / 2, rows = (hearts + 9) / 10;
        // Like the HUD, rows of more than twenty health crowd together, and closer still to fit above the panel.
        int rowHeight = rows == 1 ? 10 : Math.max(1, Math.min(10 - (rows - 2), bottom / (rows - 1)));
        for (int i = hearts - 1; i >= 0; i--) {
            int x = leftPos + i % 10 * 8, y = bottom - i / 10 * rowHeight;
            Draw.sprite(graphics, HEART_CONTAINER, x, y, 9, 9, -1);
            if (i * 2 + 1 < health) Draw.sprite(graphics, HEART_FULL, x, y, 9, 9, -1);
            else if (i * 2 + 1 == health) Draw.sprite(graphics, HEART_HALF, x, y, 9, 9, -1);
        }
        for (int i = 0; i < 10; i++) {
            int x = leftPos + imageWidth - i * 8 - 9;
            Draw.sprite(graphics, FOOD_EMPTY, x, bottom, 9, 9, -1);
            if (i * 2 + 1 < food) Draw.sprite(graphics, FOOD_FULL, x, bottom, 9, 9, -1);
            else if (i * 2 + 1 == food) Draw.sprite(graphics, FOOD_HALF, x, bottom, 9, 9, -1);
        }
    }

    private boolean scrollable() { return height < imageHeight + 30; }
    private int minimumTop() { return height - imageHeight - 8; }
    private int clampTop(int y) { return Math.max(minimumTop(), Math.min(22, y)); }

    /** Moves the panel, and the slots, which are widgets placed where it was. */
    private void movePanel(int top) {
        if (top == topPos) return;
        topPos = top;
        //? if >=26.4
        updateSlotWidgets();
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (scrollable() && x >= leftPos && x < leftPos + imageWidth && vertical != 0) {
            movePanel(clampTop(topPos + (int)Math.round(vertical * 18)));
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    private JsonObject playerInventoryBounds() {
        var result = new JsonObject();
        result.addProperty("x", playerInventoryLeft());
        result.addProperty("y", playerInventoryTop());
        result.addProperty("width", 176);
        result.addProperty("height", 96);
        return result;
    }

    /** Native diagnostics read client menu copies, never the server's live inventory. */
    public JsonObject inventoryState() {
        var result = new JsonObject();
        result.addProperty("containerId", menu.containerId);
        result.addProperty("agentId", menu.agentId);
        result.addProperty("carriedCount", menu.getCarried().getCount());
        result.addProperty("scrollable", scrollable());
        result.add("playerBounds", playerInventoryBounds());
        var slots = new JsonArray();
        for (var slot : menu.slots) {
            var row = new JsonObject();
            row.addProperty("slot", slot.index);
            row.addProperty("x", leftPos + slot.x);
            row.addProperty("y", topPos + slot.y);
            row.addProperty("size", 16);
            row.addProperty("item", net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(slot.getItem().getItem()).toString());
            row.addProperty("count", slot.getItem().getCount());
            slots.add(row);
        }
        result.add("slots", slots);
        return result;
    }
}
