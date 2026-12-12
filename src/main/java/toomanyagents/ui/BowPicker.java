package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
//? if <26.3
//import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientTooltipComponentFactoriesEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import toomanyagents.ProjectColor;
import toomanyagents.stations.Stations;
import toomanyagents.stations.SummoningBow;

/**
 * The summoning bow's tooltip: a row of provider slots, scrolled through like a bundle's items or stepped with the arrow
 * keys, then its provider and project. A bow without a provider in your inventory takes the first one, so every bow has
 * one once any provider is set up.
 */
public final class BowPicker {
    private static final int CELL = 17, GAP = 1, ICON = ProviderIcon.SIZE;
    private final Supplier<? extends AgentUiAccess> agents;
    private JsonArray catalog;
    private long requested;

    public BowPicker(IEventBus modBus, Supplier<? extends AgentUiAccess> agents) {
        this.agents = agents;
        modBus.addListener((RegisterClientTooltipComponentFactoriesEvent event) -> event.register(SummoningBow.Settings.class, Slots::new));
        toomanyagents.Contained.listen(ItemTooltipEvent.class, this::lines);
        toomanyagents.Contained.listen(ScreenEvent.MouseScrolled.Pre.class, this::scroll);
        toomanyagents.Contained.listen(ScreenEvent.KeyPressed.Pre.class, this::arrow);
        //? if >=26.4
        toomanyagents.Contained.listen(ScreenEvent.KeyReleased.Pre.class, this::released);
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, event -> giveDefaults());
    }

    /** Gives bows in your inventory without a provider the first one in the picker, once BB has any set up. */
    private void giveDefaults() {
        var player = Minecraft.getInstance().player;
        if (player == null || !toomanyagents.TooManyAgentsClient.inWorld() || player.tickCount % 20 != 0) return;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (!(stack.getItem() instanceof SummoningBow) || !SummoningBow.settings(stack).providerId().isEmpty()) continue;
            refreshCatalog();
            var choices = choices("");
            if (!choices.isEmpty()) pick(stack, slot, choices.getFirst());
        }
    }

    /** The providers BB has set up, marked ones first, keeping the bow's own even when it isn't. */
    private List<String> choices(String current) {
        var ready = new ArrayList<String>();
        if (catalog != null) for (var item : catalog)
            if (AgentModels.flag(item.getAsJsonObject(), "available")) ready.add(AgentModels.text(item.getAsJsonObject(), "id"));
        ready.sort(java.util.Comparator.comparingInt(toomanyagents.ProviderMarks::order));
        if (!current.isEmpty() && !ready.contains(current)) ready.add(current);
        return ready;
    }

    private String providerName(String id) {
        if (catalog != null) for (var item : catalog)
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(id)) return AgentModels.text(item.getAsJsonObject(), "displayName");
        return id;
    }

    private void refreshCatalog() {
        var access = agents.get();
        long now = System.currentTimeMillis();
        if (access == null || now - requested < 30_000) return;
        requested = now;
        access.catalog().whenComplete((result, failure) -> Minecraft.getInstance().execute(() -> {
            if (failure == null) catalog = AgentModels.array(result, "providers");
        }));
    }

    private void lines(ItemTooltipEvent event) {
        if (!(event.getItemStack().getItem() instanceof SummoningBow)) return;
        refreshCatalog();
        var bow = SummoningBow.settings(event.getItemStack());
        var lines = event.getToolTip();
        lines.add(Component.literal(bow.providerId().isEmpty() ? "No provider set up" : providerName(bow.providerId())).withStyle(ChatFormatting.GRAY));
        var project = project(bow.projectId());
        // A bow without a project summons world agents, shown in the world project's white.
        if (!bow.hasProject()) lines.add(Component.literal("This world").withColor(ProjectColor.rgb("white")));
        else if (project != null) lines.add(Component.literal(AgentModels.text(project, "name")).withColor(ProjectColor.rgb(bow.color())));
    }

    private JsonObject project(String projectId) {
        var access = agents.get();
        if (access == null || projectId.isEmpty()) return null;
        for (var item : AgentModels.array(access.projects(), "projects"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(projectId)) return item.getAsJsonObject();
        return null;
    }

    /** Scrolling over a bow in the player's inventory picks the next or previous provider, like a bundle. */
    private void scroll(ScreenEvent.MouseScrolled.Pre event) {
        if (event.getScrollDeltaY() != 0 && step(event.getScreen(), event.getScrollDeltaY() < 0 ? 1 : -1)) event.setCanceled(true);
    }

    /** So do the left and right arrow keys, for players without a scroll wheel. */
    private void arrow(ScreenEvent.KeyPressed.Pre event) {
        int key = event./*? if >=26.3 {*/getKey()/*?} else {*//*getKeyCode()*//*?}*/;
        if ((key == InputConstants.KEY_LEFT || key == InputConstants.KEY_RIGHT) && step(event.getScreen(), key == InputConstants.KEY_RIGHT ? 1 : -1)) {
            event.setCanceled(true);
            //? if >=26.4
            keepMouse();
        }
    }

    //? if >=26.4 {
    private void released(ScreenEvent.KeyReleased.Pre event) {
        if ((event.getKey() == InputConstants.KEY_LEFT || event.getKey() == InputConstants.KEY_RIGHT) && bowUnderMouse(event.getScreen()) != null) keepMouse();
    }

    /** An arrow's press and release make keyboard the input, which would hide the bow's hover and tooltip and leave the next arrow nothing to change. */
    private static void keepMouse() { Minecraft.getInstance().setLastInputType(net.minecraft.client.InputType.MOUSE); }
    //?}

    /** The slot under the mouse if it holds a bow of yours and nothing is in hand, or null. */
    private static net.minecraft.world.inventory.Slot bowUnderMouse(net.minecraft.client.gui.screens.Screen open) {
        if (!(open instanceof AbstractContainerScreen<?> screen) || !screen.getMenu().getCarried().isEmpty()) return null;
        var slot = hovered(screen);
        return slot != null && slot.container instanceof Inventory && slot.getItem().getItem() instanceof SummoningBow ? slot : null;
    }

    /** The slot under the mouse, or null. */
    private static net.minecraft.world.inventory.Slot hovered(AbstractContainerScreen<?> screen) {
        //? if >=26.4 {
        // As last drawn: an arrow key counts as keyboard input before its event, and from then nothing is under the mouse.
        for (var child : screen.children()) {
            if (!(child instanceof net.minecraft.client.gui.components.inventory.SlotGroup group)) continue;
            var hovered = group.getHoveredSlot();
            if (hovered != null) return hovered.slot();
        }
        return null;
        //?} else if >=26.3 {
        /*return screen.getHoveredSlot();
        *///?} else
        //return screen.getSlotUnderMouse();
    }

    /** Moves the provider of the bow under the mouse by one, if there is one there to change. */
    private boolean step(net.minecraft.client.gui.screens.Screen open, int by) {
        var slot = bowUnderMouse(open);
        var client = Minecraft.getInstance();
        if (slot == null || !toomanyagents.TooManyAgentsClient.inWorld() || client.player == null) return false;
        var stack = slot.getItem();
        var bow = SummoningBow.settings(stack);
        var choices = choices(bow.providerId());
        if (choices.isEmpty()) return false;
        int index = Math.max(0, choices.indexOf(bow.providerId())) + by;
        // Creative's slots wrap the inventory's and pass on only its index.
        pick(stack, slot.getSlotIndex(), choices.get(Math.floorMod(index, choices.size())));
        return true;
    }

    /** Sets the provider of the bow in an inventory slot of yours. */
    private static void pick(ItemStack stack, int inventorySlot, String provider) {
        var client = Minecraft.getInstance();
        // Show the choice now; the server's copy follows within a tick.
        stack.set(Stations.BOW_DATA.get(), SummoningBow.settings(stack).withProvider(provider));
        var player = client.player.getUUID();
        var server = client.getSingleplayerServer();
        if (server == null) {
            // A guest asks the host to change its own bow.
            var message = new JsonObject();
            message.addProperty("slot", inventorySlot);
            message.addProperty("provider", provider);
            toomanyagents.GuestLink.publish("pickBowProvider", message);
        } else server.execute(() -> {
            var owner = server.getPlayerList().getPlayer(player);
            if (owner != null) SummoningBow.pickProvider(owner.getInventory().getItem(inventorySlot), provider);
        });
    }

    private final class Slots implements ClientTooltipComponent {
        private final SummoningBow.Settings bow;
        private final List<String> choices;

        Slots(SummoningBow.Settings bow) {
            this.bow = bow;
            choices = choices(bow.providerId());
        }

        //? if >=26.3 {
        @Override public int getHeight(Font font) { return choices.isEmpty() ? 0 : CELL + 3; }
        //?} else
        //@Override public int getHeight() { return choices.isEmpty() ? 0 : CELL + 3; }
        @Override public int getWidth(Font font) { return Math.max(0, choices.size() * (CELL + GAP) - GAP); }

        //? if >=26.3 {
        @Override public void extractImage(Font font, int x, int y, int width, int height, GuiGraphicsExtractor graphics) {
        //?} else {
        /*@Override public void renderImage(Font font, int x, int y, GuiGraphicsExtractor graphics) {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
        *///?}
            for (int i = 0; i < choices.size(); i++) {
                int left = x + i * (CELL + GAP);
                boolean selected = choices.get(i).equals(bow.providerId());
                graphics.fill(left, y, left + CELL, y + CELL, selected ? 0x50FFFFFF : 0x24FFFFFF);
                if (selected) graphics.outline(left, y, CELL, CELL, 0xFFFFFFFF);
                var icon = ProviderIcon.textureFor(choices.get(i));
                if (icon != null) Draw.blit(graphics, icon, left + (CELL - ICON) / 2, y + (CELL - ICON) / 2, ICON, ICON, 0, 0, ICON, ICON, ICON, ICON, -1);
            }
            //? if <26.3
            //RenderSystem.disableBlend();
        }
    }
}
