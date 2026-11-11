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

    /** An item carrying a station's settings, never its id or occupant. */
    public static ItemStack stack(Station station) {
        var stack = new ItemStack(Stations.STATION_ITEM.get());
        stack.set(Stations.STATION_DATA.get(), station.settings());
        return stack;
    }

    /** Resolve the portable item reference after loading an inventory, and when BB availability changes. */
    @Override public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        super.inventoryTick(stack, level, entity, slot, selected);
        if (!(level instanceof ServerLevel server) || entity.tickCount % 20 != 0) return;
        var settings = stack.get(Stations.STATION_DATA.get());
        if (settings == null) return;
        // Its project is the one the reference names in its holder's BB.
        var resolved = settings.withProject(StationIndex.get(server.getServer()).project(Stations.actor(entity), settings.projectRef()));
        if (!resolved.projectId().equals(settings.projectId())) stack.set(Stations.STATION_DATA.get(), resolved);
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
