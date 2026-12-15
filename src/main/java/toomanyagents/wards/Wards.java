package toomanyagents.wards;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import toomanyagents.Nbt;
import toomanyagents.SavedTag;

/**
 * Areas the user keeps world agents from changing, each around a guardian ward. Inside an active ward, agents can look,
 * walk and use doors, but can't change one block into another. No agent may place or remove a ward, and the player is
 * never affected.
 * Every placed ward, including unloaded ones, so an area stays protected while its ward's chunk is unloaded.
 * A ward applies to every agent and belongs to no one: any player places, breaks, turns on or off and resizes it.
 */
public final class Wards extends SavedTag {
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("too_many_agents");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("too_many_agents");
    public static final DeferredBlock<GuardianWardBlock> GUARDIAN_WARD = BLOCKS.registerBlock("guardian_ward", GuardianWardBlock::new,
        /*? if >=1.21.2 {*/ () -> /*?}*/ BlockBehaviour.Properties.of()
        .noOcclusion().lightLevel(state -> state.getValue(GuardianWardBlock.ACTIVE) ? 7 : 0)
        .mapColor(MapColor.QUARTZ).requiresCorrectToolForDrops().strength(3.0F, 3_600_000F).sound(BlockSoundSets.CHAIN)
        .pushReaction(PushReaction.IMMOVEABLE));
    public static final DeferredItem<BlockItem> GUARDIAN_WARD_ITEM = ITEMS.registerSimpleBlockItem(GUARDIAN_WARD);

    public static final int MAX_SIZE = 129, MAX_REACH = (MAX_SIZE - 1) / 2;
    /** A new ward's area: its width across, and how far it reaches up and down. */
    private static final int DEFAULT_SIZE = 33, DEFAULT_REACH = 16;
    private static final String FILE = "wards";

    /** A ward and its area: size blocks across centered on the block, and up and down blocks from its layer. */
    public record Ward(String dimension, BlockPos pos, int size, int up, int down, boolean active) {
        public BlockPos min() { return pos.offset(-(size - 1) / 2, -down, -(size - 1) / 2); }
        public BlockPos max() { return pos.offset((size - 1) / 2, up, (size - 1) / 2); }

        // As min() and max(), without making them: this runs for every block an agent changes.
        boolean covers(String dimension, BlockPos at) {
            int half = (size - 1) / 2;
            return this.dimension.equals(dimension) && at.getX() >= pos.getX() - half && at.getX() <= pos.getX() + half
                && at.getY() >= pos.getY() - down && at.getY() <= pos.getY() + up
                && at.getZ() >= pos.getZ() - half && at.getZ() <= pos.getZ() + half;
        }

        public JsonObject json() {
            var row = new JsonObject();
            row.addProperty("dimension", dimension);
            row.add("pos", xyz(pos));
            row.addProperty("size", size);
            row.addProperty("up", up);
            row.addProperty("down", down);
            row.addProperty("active", active);
            return row;
        }

        /** A ward as the published world info carries it. */
        public static Ward of(JsonObject row) {
            var xyz = row.getAsJsonArray("pos");
            return new Ward(row.get("dimension").getAsString(), new BlockPos(xyz.get(0).getAsInt(), xyz.get(1).getAsInt(), xyz.get(2).getAsInt()),
                row.get("size").getAsInt(), row.get("up").getAsInt(), row.get("down").getAsInt(), row.get("active").getAsBoolean());
        }
    }

    private final Map<String, Ward> wards = new LinkedHashMap<>();

    private record Published(MinecraftServer server, List<Ward> wards) {}
    private static volatile Published published;

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        modBus.addListener((BuildCreativeModeTabContentsEvent event) -> {
            if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) event.accept(GUARDIAN_WARD_ITEM);
        });
        // The ward screen and area view read what's published, so publish as the world opens.
        toomanyagents.Contained.listen(ServerStartedEvent.class, event -> get(event.getServer()));
    }

    public static Wards get(MinecraftServer server) {
        var wards = saved(server);
        if (published == null || published.server() != server) wards.publish(server);
        return wards;
    }

    /** The server stopped: its wards go with it. */
    public static void stopped() { published = null; }

    private static Wards saved(MinecraftServer server) {
        return SavedTag.get(server, FILE, Wards::new, Wards::load);
    }

    /** Any thread: the wards of this integrated server, as last changed. Clients read them from the published world info. */
    public static List<Ward> all(MinecraftServer server) {
        var current = published;
        return current != null && current.server() == server ? current.wards() : List.of();
    }

    /** Server thread: whether agents are kept from changing the block here, because an active ward covers it, or it is a ward. */
    public static boolean locked(ServerLevel level, BlockPos pos) {
        if (level.getBlockState(pos).getBlock() instanceof GuardianWardBlock) return true;
        // What's published is copied at every change to the record, so it's as current; get() publishes it when it isn't there.
        var current = published;
        var wards = current != null && current.server() == level.getServer() ? current.wards() : get(level.getServer()).wards.values();
        if (wards.isEmpty()) return false;
        String dimension = level.dimension().identifier().toString();
        for (var ward : wards)
            if (ward.active() && ward.covers(dimension, pos)) return true;
        return false;
    }

    /** A ward block appeared here. Any record already here outlived its block, so it starts again. */
    void placed(ServerLevel level, BlockPos pos, boolean active) {
        wards.put(key(level, pos), new Ward(level.dimension().identifier().toString(), pos.immutable(), DEFAULT_SIZE, DEFAULT_REACH, DEFAULT_REACH, active));
        changed(level.getServer());
    }

    /** A ward block was switched on or off, by its button, its screen or a command: the block is what's true. */
    void switched(ServerLevel level, BlockPos pos, boolean active) {
        var ward = wards.get(key(level, pos));
        if (ward == null || ward.active() == active) return;
        wards.put(key(level, pos), new Ward(ward.dimension(), ward.pos(), ward.size(), ward.up(), ward.down(), active));
        changed(level.getServer());
    }

    void removed(ServerLevel level, BlockPos pos) {
        if (wards.remove(key(level, pos)) != null) changed(level.getServer());
    }

    //? if >=26.3 {
    /** Server thread: a block here became another, by any means. A ward's record appears and goes with its block, and keeps whether it's on. */
    public static void blockChanged(ServerLevel level, BlockPos pos, BlockState old, BlockState now) {
        boolean was = old.getBlock() instanceof GuardianWardBlock, is = now.getBlock() instanceof GuardianWardBlock;
        if (!was && !is) return;
        var wards = get(level.getServer());
        if (!is) wards.removed(level, pos);
        else if (was) wards.switched(level, pos, now.getValue(GuardianWardBlock.ACTIVE));
        else wards.placed(level, pos, now.getValue(GuardianWardBlock.ACTIVE));
    }
    //?}

    /** Applies the ward screen's size, reach up and down, and whether it's on, which it switches on the block. */
    public Ward configure(ServerLevel level, BlockPos pos, JsonObject fields) {
        var ward = wards.get(key(level, pos));
        if (ward == null) throw new IllegalStateException("That ward no longer exists.");
        wards.put(key(level, pos), new Ward(ward.dimension(), ward.pos(),
            fields.has("size") ? odd(fields.get("size").getAsInt()) : ward.size(),
            fields.has("up") ? reach(fields.get("up").getAsInt()) : ward.up(),
            fields.has("down") ? reach(fields.get("down").getAsInt()) : ward.down(), ward.active()));
        changed(level.getServer());
        if (fields.has("active")) GuardianWardBlock.turn(level, pos, fields.get("active").getAsBoolean());
        return wards.get(key(level, pos));
    }

    private static int odd(int size) { return Math.clamp(size | 1, 1, MAX_SIZE); }
    private static int reach(int blocks) { return Math.clamp(blocks, 0, MAX_REACH); }

    private void changed(MinecraftServer server) {
        setDirty();
        publish(server);
    }

    private void publish(MinecraftServer server) { published = new Published(server, List.copyOf(wards.values())); }

    private static String key(ServerLevel level, BlockPos pos) { return level.dimension().identifier() + " " + pos.asLong(); }

    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    private static Wards load(CompoundTag tag) {
        var result = new Wards();
        if (toomanyagents.TooManyAgents.newer(tag)) result.newer = tag.copy();
        Nbt.compounds(tag, "wards").forEach(row -> {
            var pos = BlockPos.of(Nbt.longValue(row, "pos", 0));
            var ward = new Ward(Nbt.string(row, "dimension"), pos, odd(Nbt.integer(row, "size", 0)), reach(Nbt.integer(row, "up", 0)),
                reach(Nbt.integer(row, "down", 0)), Nbt.flag(row, "active", true));
            result.wards.put(ward.dimension() + " " + pos.asLong(), ward);
        });
        return result;
    }

    @Override protected CompoundTag write(CompoundTag tag) {
        if (newer != null) return newer.copy();
        var list = new ListTag();
        for (var ward : wards.values()) {
            var row = new CompoundTag();
            row.putString("dimension", ward.dimension());
            row.putLong("pos", ward.pos().asLong());
            row.putInt("size", ward.size());
            row.putInt("up", ward.up());
            row.putInt("down", ward.down());
            row.putBoolean("active", ward.active());
            list.add(row);
        }
        tag.put("wards", list);
        tag.putInt("format", toomanyagents.TooManyAgents.SAVE_FORMAT);
        return tag;
    }

    private static JsonArray xyz(BlockPos pos) {
        var xyz = new JsonArray();
        xyz.add(pos.getX()); xyz.add(pos.getY()); xyz.add(pos.getZ());
        return xyz;
    }
}
