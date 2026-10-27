package toomanyagents.ui;

import net.minecraft.client.gui.screens.Screen;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import toomanyagents.AgentInventoryMenu;

/** A chest-style transfer view of the full agent inventory and player storage. */
public final class AgentInventoryScreen extends AbstractContainerScreen<AgentInventoryMenu> {
    private static final ResourceLocation BACKGROUND = ResourceLocation.withDefaultNamespace("textures/gui/container/generic_54.png");
    private boolean inventoryPositioned;
    private int previousHeight;
    private Runnable close;

    public AgentInventoryScreen(AgentInventoryMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 176;
        imageHeight = AgentInventoryMenu.PLAYER_Y + 96;
    }

    @Override protected void init() {
        int previousTop = topPos;
        boolean wasScrollable = inventoryPositioned && previousHeight < imageHeight + 30;
        super.init();
        topPos = scrollable() ? clampTop(wasScrollable ? previousTop : minimumTop())
            : (height - imageHeight) / 2;
        inventoryPositioned = true;
        previousHeight = height;

    }

    public String agentId() { return menu.agentId; }
    void onClose(Runnable close) { this.close = close; }
    @Override public void onClose() {
        if (close != null) close.run();
        else super.onClose();
    }
    public int playerInventoryLeft() { return leftPos + AgentInventoryMenu.PLAYER_X; }
    public int playerInventoryTop() { return topPos + AgentInventoryMenu.PLAYER_Y; }

    /** Returns to next, or to the player inventory when it is null. */
    public void closeAgentInventory(Screen next) {
        var player = minecraft.player;
        if (player == null) return;
        // Close the native menu without briefly returning to the game and grabbing the mouse.
        player.connection.send(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(menu.containerId));
        player.containerMenu = player.inventoryMenu;
        minecraft.setScreen(next != null ? next : new InventoryScreen(player));
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderTransparentBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        if (scrollable()) graphics.drawCenteredString(font, "Scroll to view both inventories", leftPos + imageWidth / 2,
            height - 9, 0xAEB6B5);
        renderTooltip(graphics, mouseX, mouseY);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBg(graphics, partialTick, mouseX, mouseY);
    }

    @Override protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        graphics.blit(BACKGROUND, leftPos, topPos, 0, 0, imageWidth, AgentInventoryMenu.PLAYER_Y);
        graphics.blit(BACKGROUND, leftPos, playerInventoryTop(), 0, 126, imageWidth, 96);
        // The last agent row contains equipment, not four extra storage slots.
        graphics.fill(leftPos + 97, topPos + 89, leftPos + 169, topPos + 107, 0xFFC6C6C6);
    }

    @Override protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, font.plainSubstrByWidth(title.getString(), imageWidth - 16), 8, 6, 0x404040, false);
        graphics.drawString(font, playerInventoryTitle, 8, AgentInventoryMenu.PLAYER_Y + 3, 0x404040, false);
    }

    private boolean scrollable() { return height < imageHeight + 30; }
    private int minimumTop() { return height - imageHeight - 8; }
    private int clampTop(int y) { return Math.max(minimumTop(), Math.min(22, y)); }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (scrollable() && x >= leftPos && x < leftPos + imageWidth && vertical != 0) {
            topPos = clampTop(topPos + (int)Math.round(vertical * 18));
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    public JsonObject playerInventoryBounds() {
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
