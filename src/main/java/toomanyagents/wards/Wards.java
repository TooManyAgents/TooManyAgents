package toomanyagents.wards;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    public static final int MAX_SIZE = 129;
    private static final String FILE = "too_many_agents_wards";

    /** A ward and its area: a box centered on the block, size blocks across and height blocks tall. */
    public record Ward(String dimension, BlockPos pos, int size, int height, boolean active) {
        public BlockPos min() { return pos.offset(-(size - 1) / 2, -(height - 1) / 2, -(size - 1) / 2); }
        public BlockPos max() { return min().offset(size - 1, height - 1, size - 1); }

        boolean covers(String dimension, BlockPos at) {
            var min = min();
            var max = max();
            return this.dimension.equals(dimension) && at.getX() >= min.getX() && at.getX() <= max.getX()
                && at.getY() >= min.getY() && at.getY() <= max.getY() && at.getZ() >= min.getZ() && at.getZ() <= max.getZ();
        }

        public JsonObject json() {
            var row = new JsonObject();
            row.addProperty("dimension", dimension);
            row.add("pos", xyz(pos));
            row.addProperty("size", size);
            row.addProperty("height", height);
            row.addProperty("active", active);
            return row;
        }
    }

    private final Map<String, Ward> wards = new LinkedHashMap<>();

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
        var wards = server.overworld().getDataStorage().computeIfAbsent(new Factory<>(Wards::new, Wards::load), FILE);
        if (published == null || published.server() != server) wards.publish(server);
        return wards;
    }

    /** Any thread: the wards of this integrated server, as last changed. */
    public static List<Ward> all(MinecraftServer server) {
        var current = published;
        return current != null && current.server() == server ? current.wards() : List.of();
    }

    /** Server thread: whether agents are kept from changing the block here, because an active ward covers it, or it is a ward. */
    public static boolean locked(ServerLevel level, BlockPos pos) {
        if (level.getBlockState(pos).getBlock() instanceof WardBlock) return true;
        String dimension = level.dimension().location().toString();
        for (var ward : get(level.getServer()).wards.values())
            if (ward.active() && ward.covers(dimension, pos)) return true;
        return false;
    }

    void placed(ServerLevel level, BlockPos pos) {
        wards.putIfAbsent(key(level, pos), new Ward(level.dimension().location().toString(), pos.immutable(), 33, 33, true));
        changed(level.getServer());
    }

    void removed(ServerLevel level, BlockPos pos) {
        if (wards.remove(key(level, pos)) != null) changed(level.getServer());
    }

    /** Applies the ward screen's size, height and whether it's active. The block shows whether it is. */
    public Ward configure(ServerLevel level, BlockPos pos, JsonObject fields) {
        var ward = wards.get(key(level, pos));
        if (ward == null) throw new IllegalStateException("That ward no longer exists.");
        ward = new Ward(ward.dimension(), ward.pos(),
            fields.has("size") ? odd(fields.get("size").getAsInt()) : ward.size(),
            fields.has("height") ? Math.clamp(fields.get("height").getAsInt(), 1, MAX_SIZE) : ward.height(),
            fields.has("active") ? fields.get("active").getAsBoolean() : ward.active());
        wards.put(key(level, pos), ward);
        var state = level.getBlockState(pos);
        if (state.getBlock() instanceof WardBlock && state.getValue(WardBlock.ACTIVE) != ward.active())
            level.setBlock(pos, state.setValue(WardBlock.ACTIVE, ward.active()), Block.UPDATE_ALL);
        changed(level.getServer());
        return ward;
    }

    private static int odd(int size) { return Math.clamp(size | 1, 1, MAX_SIZE); }

    private void changed(MinecraftServer server) {
        setDirty();
        publish(server);
    }

    private void publish(MinecraftServer server) { published = new Published(server, List.copyOf(wards.values())); }

    private static String key(ServerLevel level, BlockPos pos) { return level.dimension().location() + " " + pos.asLong(); }

    private static Wards load(CompoundTag tag, HolderLookup.Provider registries) {
        var result = new Wards();
        for (var item : tag.getList("wards", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) item;
            var pos = BlockPos.of(row.getLong("pos"));
            var ward = new Ward(row.getString("dimension"), pos, odd(row.getInt("size")), Math.clamp(row.getInt("height"), 1, MAX_SIZE),
                !row.contains("active") || row.getBoolean("active"));
            result.wards.put(ward.dimension() + " " + pos.asLong(), ward);
        }
        return result;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        var list = new ListTag();
        for (var ward : wards.values()) {
            var row = new CompoundTag();
            row.putString("dimension", ward.dimension());
            row.putLong("pos", ward.pos().asLong());
            row.putInt("size", ward.size());
            row.putInt("height", ward.height());
            row.putBoolean("active", ward.active());
            list.add(row);
        }
        tag.put("wards", list);
        return tag;
    }

    private static JsonArray xyz(BlockPos pos) {
        var xyz = new JsonArray();
        xyz.add(pos.getX()); xyz.add(pos.getY()); xyz.add(pos.getZ());
        return xyz;
    }
}
