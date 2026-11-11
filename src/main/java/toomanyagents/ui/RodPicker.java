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
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import toomanyagents.ProjectColor;
import toomanyagents.stations.Stations;
import toomanyagents.stations.SummoningRod;

/** The summoning rod's tooltip: a row of provider slots, scrolled through like a bundle's items, then its provider and project. */
public final class RodPicker {
    private static final int CELL = 17, GAP = 1, ICON = 11;
    private final Supplier<? extends AgentUiAccess> agents;
    private JsonArray catalog;
    private long requested;

    public RodPicker(IEventBus modBus, Supplier<? extends AgentUiAccess> agents) {
        this.agents = agents;
        modBus.addListener((RegisterClientTooltipComponentFactoriesEvent event) -> event.register(SummoningRod.Settings.class, Slots::new));
        NeoForge.EVENT_BUS.addListener(this::lines);
        NeoForge.EVENT_BUS.addListener(this::scroll);
    }

    /** No provider first, then those BB has set up, keeping the rod's own even when it isn't. */
    private List<String> choices(String current) {
        var result = new ArrayList<String>();
        for (String id : SummoningRod.PROVIDERS)
            if (id.isEmpty() || id.equals(current) || catalog == null || available(id)) result.add(id);
        return result;
    }

    private boolean available(String id) {
        for (var item : catalog) {
            var info = item.getAsJsonObject();
            if (AgentModels.text(info, "id").equals(id)) return AgentModels.flag(info, "available");
        }
        return false;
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
        if (!(event.getItemStack().getItem() instanceof SummoningRod)) return;
        refreshCatalog();
        var rod = SummoningRod.settings(event.getItemStack());
        var lines = event.getToolTip();
        lines.add(Component.literal(rod.providerId().isEmpty() ? "Default provider" : providerName(rod.providerId())).withStyle(ChatFormatting.GRAY));
        var project = project(rod.projectId());
        // A rod without a project summons world agents, shown in the world project's light gray.
        if (!rod.hasProject()) lines.add(Component.literal("This world").withColor(ProjectColor.rgb("light_gray")));
        else if (project == null) lines.add(Component.literal("Unknown project").withStyle(ChatFormatting.DARK_GRAY));
        else lines.add(Component.literal(AgentModels.text(project, "name")).withColor(ProjectColor.rgb(rod.color())));
    }

    private JsonObject project(String projectId) {
        var access = agents.get();
        if (access == null || projectId.isEmpty()) return null;
        for (var item : AgentModels.array(access.projects(), "projects"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(projectId)) return item.getAsJsonObject();
        return null;
    }

    /** Scrolling over a rod in the player's inventory picks the next or previous provider, like a bundle. */
    private void scroll(ScreenEvent.MouseScrolled.Pre event) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> screen) || event.getScrollDeltaY() == 0) return;
        var slot = screen.getSlotUnderMouse();
        var client = Minecraft.getInstance();
        if (slot == null || !(slot.container instanceof Inventory) || !(slot.getItem().getItem() instanceof SummoningRod)
            || !screen.getMenu().getCarried().isEmpty() || !toomanyagents.TooManyAgentsClient.inWorld() || client.player == null) return;
        event.setCanceled(true);
        var stack = slot.getItem();
        var rod = SummoningRod.settings(stack);
        var choices = choices(rod.providerId());
        int index = Math.max(0, choices.indexOf(rod.providerId())) + (event.getScrollDeltaY() < 0 ? 1 : -1);
        String provider = choices.get(Math.floorMod(index, choices.size()));
        // Show the choice now; the server's copy follows within a tick.
        stack.set(Stations.ROD_DATA.get(), rod.withProvider(provider));
        // Creative's slots wrap the inventory's and pass on only its index.
        int inventorySlot = slot.getSlotIndex();
        var player = client.player.getUUID();
        var server = client.getSingleplayerServer();
        if (server == null) {
            // A guest asks the host to change its own rod.
            var message = new JsonObject();
            message.addProperty("slot", inventorySlot);
            message.addProperty("provider", provider);
            toomanyagents.GuestLink.publish("pickRodProvider", message);
        } else server.execute(() -> {
            var owner = server.getPlayerList().getPlayer(player);
            if (owner != null) SummoningRod.pickProvider(owner.getInventory().getItem(inventorySlot), provider);
        });
    }

    private final class Slots implements ClientTooltipComponent {
        private final SummoningRod.Settings rod;
        private final List<String> choices;

        Slots(SummoningRod.Settings rod) {
            this.rod = rod;
            choices = choices(rod.providerId());
        }

        @Override public int getHeight() { return CELL + 3; }
        @Override public int getWidth(Font font) { return choices.size() * (CELL + GAP) - GAP; }

        @Override public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            for (int i = 0; i < choices.size(); i++) {
                int left = x + i * (CELL + GAP);
                boolean selected = choices.get(i).equals(rod.providerId());
                graphics.fill(left, y, left + CELL, y + CELL, selected ? 0x50FFFFFF : 0x24FFFFFF);
                if (selected) graphics.renderOutline(left, y, CELL, CELL, 0xFFFFFFFF);
                var icon = ProviderIcon.outlinedFor(choices.get(i));
                if (icon != null) graphics.blit(icon, left + (CELL - ICON) / 2, y + (CELL - ICON) / 2, 0, 0, ICON, ICON, ICON, ICON);
            }
            RenderSystem.disableBlend();
        }
    }
}
