package toomanyagents.stations;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.Block;

/** A station in an inventory, carrying its settings. Equal settings stack. */
public final class StationItem extends BlockItem {
    StationItem(Block block, Properties properties) {
        super(block, properties);
    }

    /** An item carrying a station's settings, never its id or occupant, as owner's. */
    public static ItemStack stack(Station station, java.util.UUID owner) {
        var stack = new ItemStack(Stations.STATION_ITEM.get());
        stack.set(Stations.STATION_DATA.get(), station.settings());
        if (owner != null) stack.set(Stations.STATION_OWNER.get(), owner);
        return stack;
    }

    /**
     * Resolve the portable item reference after loading an inventory, and when BB availability changes. Every tick, a
     * holder who doesn't own the item's settings is left only what every player sees of them (owned).
     */
    @Override public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        super.inventoryTick(stack, level, entity, slot, selected);
        if (!(level instanceof ServerLevel server)) return;
        var settings = stack.get(Stations.STATION_DATA.get());
        if (settings == null) return;
        var holder = Stations.actor(entity);
        if (holder != null) settings = owned(stack, settings, server.getServer(), holder);
        if (entity.tickCount % 20 != 0) return;
        // Its project is the one the reference names in its holder's BB.
        var resolved = settings.withProject(StationIndex.get(server.getServer()).project(Stations.actor(entity), settings.projectRef()));
        if (!resolved.projectId().equals(settings.projectId())) stack.set(Stations.STATION_DATA.get(), resolved);
    }

    /**
     * What holder keeps of an item's settings. Instructions, provider, model and project are their owner's: anyone else
     * who picks the item up keeps only its name, area and body, as every player sees a placed station. A copy picked from
     * a placed station on a player's client names only the station: its owner gets that station's settings.
     */
    static Station owned(ItemStack stack, Station settings, net.minecraft.server.MinecraftServer server, java.util.UUID holder) {
        java.util.UUID owner = stack.get(Stations.STATION_OWNER.get());
        boolean picked = !settings.id().isEmpty();
        if (picked) {
            var index = StationIndex.get(server);
            var entry = index.entries().stream().filter(row -> row.station().id().equals(settings.id())).findFirst().orElse(null);
            owner = entry == null ? null : Stations.owner(server, index.owner(entry.station().id()));
            if (entry != null && holder.equals(owner)) {
                stack.set(Stations.STATION_DATA.get(), entry.station().settings());
                stack.set(Stations.STATION_OWNER.get(), owner);
                return entry.station().settings();
            }
        } else if (owner == null || owner.equals(holder)) return settings;
        var shown = settings.shown().settings();
        stack.set(Stations.STATION_DATA.get(), shown);
        stack.remove(Stations.STATION_OWNER.get());
        return shown;
    }

    /** The connected project's line is added on the client, which knows project names. */
    @Override public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        var station = stack.get(Stations.STATION_DATA.get());
        if (station == null) return;
        int width = 2 * station.radius() + 1;
        String area = width + "×" + width + ", " + station.up() + " up, " + station.down() + " down";
        lines.add(Component.literal(station.name().isEmpty() ? area : station.name() + " - " + area).withStyle(ChatFormatting.GRAY));
        if (!station.projectRef().isEmpty() && station.projectId().isEmpty())
            lines.add(Component.literal("Project checked on placement").withStyle(ChatFormatting.DARK_GRAY));
    }
}
