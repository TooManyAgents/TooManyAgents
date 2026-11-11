package toomanyagents.wards;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Areas the user keeps world agents from changing. Inside an active ward, agents can look, walk and use doors, but can't
 * change one block into another. No agent may place or remove a ward, and the player is never affected.
 * Every placed ward, including unloaded ones, so an area stays protected while its ward's chunk is unloaded.
 * A ward applies to every agent, whoever placed it; only its placer, the host or an operator configures or breaks it.
 */
public final class Wards extends SavedData {
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("too_many_agents");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("too_many_agents");
    private static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, "too_many_agents");
    public static final DeferredBlock<WardBlock> WARD = BLOCKS.register("ward", () -> new WardBlock(BlockBehaviour.Properties.of()
        .noOcclusion().lightLevel(state -> state.getValue(WardBlock.ACTIVE) ? 7 : 0).mapColor(MapColor.COLOR_PURPLE).requiresCorrectToolForDrops()
        .strength(3.0F, 3_600_000F).sound(SoundType.AMETHYST).pushReaction(PushReaction.BLOCK)));
    public static final DeferredItem<BlockItem> WARD_ITEM = ITEMS.registerSimpleBlockItem(WARD, new Item.Properties());
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<WardBlockEntity>> WARD_ENTITY = BLOCK_ENTITIES.register("ward",
        () -> BlockEntityType.Builder.of(WardBlockEntity::new, WARD.get()).build(null));

    public static final int MAX_SIZE = 129, MAX_REACH = (MAX_SIZE - 1) / 2;
    private static final String FILE = "too_many_agents_wards";

    /** A ward and its area: size blocks across centered on the block, and up and down blocks from its layer. Its owner placed it; null is the host. */
    public record Ward(String dimension, BlockPos pos, int size, int up, int down, boolean active, UUID owner) {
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
            if (owner != null) row.addProperty("owner", owner.toString());
            return row;
        }

        /** A ward as the published world info carries it. */
        public static Ward of(JsonObject row) {
            var xyz = row.getAsJsonArray("pos");
            return new Ward(row.get("dimension").getAsString(), new BlockPos(xyz.get(0).getAsInt(), xyz.get(1).getAsInt(), xyz.get(2).getAsInt()),
                row.get("size").getAsInt(), row.get("up").getAsInt(), row.get("down").getAsInt(), row.get("active").getAsBoolean(),
                row.has("owner") ? UUID.fromString(row.get("owner").getAsString()) : null);
        }
    }

    private final Map<String, Ward> wards = new LinkedHashMap<>();
    // Who is placing a ward that hasn't joined the index yet, and in which tick. Never saved.
    private record Placing(UUID owner, long tick) {}
    private final Map<String, Placing> placers = new java.util.HashMap<>();

    private record Published(MinecraftServer server, List<Ward> wards) {}
    private static volatile Published published;

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        modBus.addListener((BuildCreativeModeTabContentsEvent event) -> {
            if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) event.accept(WARD_ITEM);
        });
        // The ward screen and area view read what's published, so publish as the world opens.
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> get(event.getServer()));
    }

    public static Wards get(MinecraftServer server) {
        var wards = saved(server);
        if (published == null || published.server() != server) wards.publish(server);
        return wards;
    }

    private static Wards saved(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(Wards::new, Wards::load), FILE);
    }

    /** Server thread: the players recorded as placing wards, read without publishing, as the world's owner is decided. */
    public static List<UUID> placers(MinecraftServer server) {
        return saved(server).wards.values().stream().map(Ward::owner).filter(java.util.Objects::nonNull).toList();
    }

    /** Any thread: the wards of this integrated server, as last changed. Clients read them from the published world info. */
    public static List<Ward> all(MinecraftServer server) {
        var current = published;
        return current != null && current.server() == server ? current.wards() : List.of();
    }

    /** Server thread: whether agents are kept from changing the block here, because an active ward covers it, or it is a ward. */
    public static boolean locked(ServerLevel level, BlockPos pos) {
        if (level.getBlockState(pos).getBlock() instanceof WardBlock) return true;
        var wards = get(level.getServer()).wards.values();
        if (wards.isEmpty()) return false;
        String dimension = level.dimension().location().toString();
        for (var ward : wards)
            if (ward.active() && ward.covers(dimension, pos)) return true;
        return false;
    }

    void placed(ServerLevel level, BlockPos pos) {
        // Only a placement confirmed in the tick it was made; a refused one leaves its placer behind.
        var placing = placers.remove(key(level, pos));
        var owner = placing != null && placing.tick() == level.getGameTime() ? placing.owner() : null;
        wards.putIfAbsent(key(level, pos), new Ward(level.dimension().location().toString(), pos.immutable(), 33, 16, 16, true, owner));
        changed(level.getServer());
    }

    /** A player placed it, after it appeared: it is theirs. The world's owner's is unmarked, as for stations. */
    void placedBy(ServerLevel level, BlockPos pos, UUID owner) {
        long now = level.getGameTime();
        placers.values().removeIf(placing -> placing.tick() != now);
        placers.remove(key(level, pos));
        owner = toomanyagents.stations.Stations.recorded(level.getServer(), owner);
        if (owner == null) return;
        var ward = wards.get(key(level, pos));
        // A player's placement reaches placed() only after this, once NeoForge confirms it.
        if (ward == null) { placers.put(key(level, pos), new Placing(owner, now)); return; }
        wards.put(key(level, pos), new Ward(ward.dimension(), ward.pos(), ward.size(), ward.up(), ward.down(), ward.active(), owner));
        changed(level.getServer());
    }

    /** Who placed the ward here, as recorded: null is the world's owner (Stations.owner). */
    public UUID owner(ServerLevel level, BlockPos pos) {
        var ward = wards.get(key(level, pos));
        return ward == null ? null : ward.owner();
    }

    void removed(ServerLevel level, BlockPos pos) {
        if (wards.remove(key(level, pos)) != null) changed(level.getServer());
    }

    /** Applies the ward screen's size, reach up and down, and whether it's active. The block shows whether it is. */
    public Ward configure(ServerLevel level, BlockPos pos, JsonObject fields) {
        var ward = wards.get(key(level, pos));
        if (ward == null) throw new IllegalStateException("That ward no longer exists.");
        ward = new Ward(ward.dimension(), ward.pos(),
            fields.has("size") ? odd(fields.get("size").getAsInt()) : ward.size(),
            fields.has("up") ? reach(fields.get("up").getAsInt()) : ward.up(),
            fields.has("down") ? reach(fields.get("down").getAsInt()) : ward.down(),
            fields.has("active") ? fields.get("active").getAsBoolean() : ward.active(), ward.owner());
        wards.put(key(level, pos), ward);
        var state = level.getBlockState(pos);
        if (state.getBlock() instanceof WardBlock && state.getValue(WardBlock.ACTIVE) != ward.active())
            level.setBlock(pos, state.setValue(WardBlock.ACTIVE, ward.active()), Block.UPDATE_ALL);
        changed(level.getServer());
        return ward;
    }

    private static int odd(int size) { return Math.clamp(size | 1, 1, MAX_SIZE); }
    private static int reach(int blocks) { return Math.clamp(blocks, 0, MAX_REACH); }

    private void changed(MinecraftServer server) {
        setDirty();
        publish(server);
    }

    private void publish(MinecraftServer server) { published = new Published(server, List.copyOf(wards.values())); }

    private static String key(ServerLevel level, BlockPos pos) { return level.dimension().location() + " " + pos.asLong(); }

    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    private static Wards load(CompoundTag tag, HolderLookup.Provider registries) {
        var result = new Wards();
        if (toomanyagents.TooManyAgents.newer(tag)) result.newer = tag.copy();
        for (var item : tag.getList("wards", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) item;
            var pos = BlockPos.of(row.getLong("pos"));
            // Older saves have one height, centered on the block.
            int height = Math.clamp(row.getInt("height"), 1, MAX_SIZE), down = row.contains("down") ? reach(row.getInt("down")) : (height - 1) / 2;
            int up = row.contains("up") ? reach(row.getInt("up")) : height - 1 - down;
            var ward = new Ward(row.getString("dimension"), pos, odd(row.getInt("size")), up, down, !row.contains("active") || row.getBoolean("active"),
                row.hasUUID("owner") ? row.getUUID("owner") : null);
            result.wards.put(ward.dimension() + " " + pos.asLong(), ward);
        }
        return result;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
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
            if (ward.owner() != null) row.putUUID("owner", ward.owner());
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
