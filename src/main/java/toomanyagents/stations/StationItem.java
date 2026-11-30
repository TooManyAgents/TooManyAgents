package toomanyagents.stations;

//? if <1.21.5
/*import java.util.List;*/
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
//? if <1.21.5
/*import net.minecraft.world.level.Level;*/
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.Block;
//? if >=1.21.5 {
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.component.TooltipDisplay;
//?}

/** A station in an inventory, carrying its settings. Equal settings stack. */
public final class StationItem extends BlockItem {
    StationItem(Block block, Properties properties) {
        super(block, properties);
    }

    /**
     * Resolve the portable item reference after loading an inventory, and when BB availability changes. Every tick, a
     * holder who doesn't own the item's settings is left only what every player sees of them (owned).
     */
    //? if >=1.21.5 {
    @Override public void inventoryTick(ItemStack stack, ServerLevel server, Entity entity, @Nullable EquipmentSlot slot) {
        super.inventoryTick(stack, server, entity, slot);
    //?} else {
    /*@Override public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        super.inventoryTick(stack, level, entity, slot, selected);
        if (!(level instanceof ServerLevel server)) return;
    *///?}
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
     * who picks the item up keeps only its name, area and body, as every player sees a placed station, and those are
     * theirs from then on. A creative pick carries only that and the station's id: its owner gets that station's settings.
     */
    static Station owned(ItemStack stack, Station settings, net.minecraft.server.MinecraftServer server, java.util.UUID holder) {
        if (!settings.id().isEmpty()) {
            var entry = StationIndex.get(server).entries().stream().filter(row -> row.station().id().equals(settings.id())).findFirst().orElse(null);
            if (entry != null && holder.equals(entry.owner())) {
                stack.set(Stations.STATION_DATA.get(), entry.station().settings());
                stack.set(Stations.STATION_OWNER.get(), holder);
                return entry.station().settings();
            }
        } else if (holder.equals(stack.get(Stations.STATION_OWNER.get()))) return settings;
        var shown = settings.shown().settings();
        stack.set(Stations.STATION_DATA.get(), shown);
        stack.set(Stations.STATION_OWNER.get(), holder);
        return shown;
    }

    /** The connected project's line is added on the client, which knows project names. */
    //? if >=1.21.5 {
    @Override public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay display, Consumer<Component> lines, TooltipFlag flag) {
    //?} else
    /*@Override public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {*/
        var station = stack.get(Stations.STATION_DATA.get());
        if (station == null) return;
        int width = 2 * station.radius() + 1;
        String area = width + "×" + width + ", " + station.up() + " up, " + station.down() + " down";
        lines./*? if >=1.21.5 {*/ accept /*?} else {*/ /*add*//*?}*/(Component.literal(station.name().isEmpty() ? area : station.name() + " - " + area).withStyle(ChatFormatting.GRAY));
        if (!station.projectRef().isEmpty() && station.projectId().isEmpty())
            lines./*? if >=1.21.5 {*/ accept /*?} else {*/ /*add*//*?}*/(Component.literal("Project checked on placement").withStyle(ChatFormatting.DARK_GRAY));
    }
}
