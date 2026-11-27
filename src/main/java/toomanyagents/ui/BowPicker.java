package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterClientTooltipComponentFactoriesEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import org.lwjgl.glfw.GLFW;
import toomanyagents.ProjectColor;
import toomanyagents.stations.Stations;
import toomanyagents.stations.SummoningBow;

/**
 * The summoning bow's tooltip: a row of provider slots, scrolled through like a bundle's items or stepped with the arrow
 * keys, then its provider and project.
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
    }

    /** No provider first, then those BB has set up, marked ones first, keeping the bow's own even when it isn't. */
    private List<String> choices(String current) {
        var ready = new ArrayList<String>();
        if (catalog != null) for (var item : catalog)
            if (AgentModels.flag(item.getAsJsonObject(), "available")) ready.add(AgentModels.text(item.getAsJsonObject(), "id"));
        ready.sort(java.util.Comparator.comparingInt(toomanyagents.ProviderMarks::order));
        var result = new ArrayList<String>(List.of(""));
        result.addAll(ready);
        if (!result.contains(current)) result.add(current);
        return result;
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
        lines.add(Component.literal(bow.providerId().isEmpty() ? "Default provider" : providerName(bow.providerId())).withStyle(ChatFormatting.GRAY));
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
        int key = event.getKeyCode();
        if ((key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) && step(event.getScreen(), key == GLFW.GLFW_KEY_RIGHT ? 1 : -1)) event.setCanceled(true);
    }

    /** Moves the provider of the bow under the mouse by one, if there is one there to change. */
    private boolean step(net.minecraft.client.gui.screens.Screen open, int by) {
        if (!(open instanceof AbstractContainerScreen<?> screen)) return false;
        var slot = screen.getSlotUnderMouse();
        var client = Minecraft.getInstance();
        if (slot == null || !(slot.container instanceof Inventory) || !(slot.getItem().getItem() instanceof SummoningBow)
            || !screen.getMenu().getCarried().isEmpty() || !toomanyagents.TooManyAgentsClient.inWorld() || client.player == null) return false;
        var stack = slot.getItem();
        var bow = SummoningBow.settings(stack);
        var choices = choices(bow.providerId());
        int index = Math.max(0, choices.indexOf(bow.providerId())) + by;
        String provider = choices.get(Math.floorMod(index, choices.size()));
        // Show the choice now; the server's copy follows within a tick.
        stack.set(Stations.BOW_DATA.get(), bow.withProvider(provider));
        // Creative's slots wrap the inventory's and pass on only its index.
        int inventorySlot = slot.getSlotIndex();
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
        return true;
    }

    private final class Slots implements ClientTooltipComponent {
        private final SummoningBow.Settings bow;
        private final List<String> choices;

        Slots(SummoningBow.Settings bow) {
            this.bow = bow;
            choices = choices(bow.providerId());
        }

        @Override public int getHeight() { return CELL + 3; }
        @Override public int getWidth(Font font) { return choices.size() * (CELL + GAP) - GAP; }

        @Override public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            for (int i = 0; i < choices.size(); i++) {
                int left = x + i * (CELL + GAP);
                boolean selected = choices.get(i).equals(bow.providerId());
                graphics.fill(left, y, left + CELL, y + CELL, selected ? 0x50FFFFFF : 0x24FFFFFF);
                if (selected) graphics.renderOutline(left, y, CELL, CELL, 0xFFFFFFFF);
                var icon = ProviderIcon.textureFor(choices.get(i));
                if (icon != null) graphics.blit(icon, left + (CELL - ICON) / 2, y + (CELL - ICON) / 2, 0, 0, ICON, ICON, ICON, ICON);
            }
            RenderSystem.disableBlend();
        }
    }
}
