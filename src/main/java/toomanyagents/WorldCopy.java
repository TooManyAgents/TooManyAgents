package toomanyagents;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import toomanyagents.bluemap.resources.pack.datapack.DataPack;
import toomanyagents.bluemap.util.Key;
import toomanyagents.bluemap.world.Chunk;
import toomanyagents.bluemap.world.LightData;
import toomanyagents.bluemap.world.World;

/**
 * Blocks and biomes copied on the server thread, for rays and meshing on any thread. Each section with blocks also
 * records which of its blocks a ray has seen. Pictures are fully lit.
 */
final class WorldCopy implements World {
    private static final Map<BlockState, toomanyagents.bluemap.world.BlockState> STATES = new ConcurrentHashMap<>();
    // By key: a holder keeps its world's registry alive.
    private static final Map<ResourceKey<Biome>, toomanyagents.bluemap.world.biome.Biome> BIOMES = new ConcurrentHashMap<>();

    final int minChunkX, minChunkZ, chunksX, chunksZ, minY, sections;
    private final Column[] columns;
    /**
     * The highest block in each 4 by 4 group of columns, from the game's own heightmaps, by chunk x, then z, then group z
     * and x; below the world where nothing was copied. Everything above is air. Null for plans.
     */
    int[] tops;
    private final toomanyagents.bluemap.world.DimensionType dimension;
    // Biomes are resolved while meshing, once BlueMap's data is loaded.
    private volatile DataPack data;

    private WorldCopy(ServerLevel level, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ, int minY, int sections) {
        this.minChunkX = minChunkX;
        this.minChunkZ = minChunkZ;
        chunksX = maxChunkX - minChunkX + 1;
        chunksZ = maxChunkZ - minChunkZ + 1;
        columns = new Column[chunksX * chunksZ];
        this.minY = minY;
        this.sections = sections;
        var type = level.dimensionType();
        dimension = new toomanyagents.bluemap.world.DimensionType() {
            @Override public boolean hasSkylight() { return type.hasSkyLight(); }
            @Override public boolean hasCeiling() { return type.hasCeiling(); }
            @Override public float getAmbientLight() { return type.ambientLight(); }
            @Override public int getMinY() { return type.minY(); }
            @Override public int getHeight() { return type.height(); }
            @Override public Long getFixedTime() { return type.fixedTime().isPresent() ? type.fixedTime().getAsLong() : null; }
            @Override public double getCoordinateScale() { return type.coordinateScale(); }
        };
    }

    // Turn ground the body hasn't seen into rock, section by section; run off the server thread before drawing.
    private final java.util.List<Runnable> masks = new java.util.ArrayList<>();

    /**
     * The sections of loaded chunks from one chunk corner to the other that are in view, as a body knows them with sight,
     * or as they are without. Server thread only; a copy is cheap, and hiding what the body hasn't seen waits for hideUnseen.
     */
    @SuppressWarnings("unchecked")
    static WorldCopy of(ServerLevel level, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ, FrustumIntersection view, Vec3 eye, GroundSight sight) {
        var copy = new WorldCopy(level, minChunkX, minChunkZ, maxChunkX, maxChunkZ, level.getMinBuildHeight(), level.getSectionsCount());
        copy.tops = new int[copy.columns.length * 16];
        Arrays.fill(copy.tops, copy.minY - 1);
        for (int cx = minChunkX; cx <= maxChunkX; cx++) for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
            float x = (float) (cx * 16 - eye.x), z = (float) (cz * 16 - eye.z);
            if (!view.testAab(x, (float) (copy.minY - eye.y), z, x + 16, (float) (copy.minY + copy.sections * 16 - eye.y), z + 16)) continue;
            var chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) continue;
            var column = copy.new Column();
            var sections = chunk.getSections();
            int[] ground = sight == null ? null : GroundSight.surfaces(chunk);
            int highest = ground == null ? 0 : Arrays.stream(ground).max().getAsInt();
            for (int i = 0; i < sections.length; i++) {
                var section = sections[i];
                float y = (float) (copy.minY + i * 16 - eye.y);
                // Out of view is left as air: the faces it would hide are out of view too.
                if (!view.testAab(x, y, z, x + 16, y + 16, z + 16)) continue;
                boolean empty = section.hasOnlyAir();
                int index = i, bottom = level.getSectionYFromSectionIndex(i) << 4;
                column.biomes[i] = ((PalettedContainer<Holder<Biome>>) section.getBiomes()).copy();
                // An empty section under the ground can be a cave the body hasn't found; above it, nothing is hidden.
                boolean masked = sight != null && (!empty || bottom < highest);
                if (empty && !masked) continue;
                var states = section.getStates().copy();
                // Kept even empty when it may turn to rock, so the picture reaches it.
                column.states[i] = states;
                if (!masked) continue;
                var known = sight.known(cx, bottom >> 4, cz);
                var seen = known == null ? null : (java.util.BitSet) known.clone();
                var rock = GroundSight.ground(level, bottom);
                copy.masks.add(() -> {
                    var shown = GroundSight.unseen(states, bottom, seen, rock, ground);
                    column.states[index] = shown == states && empty ? null : shown;
                });
            }
            copy.columns[copy.index(cx, cz)] = column;
            var surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE);
            for (int i = 0; i < 256; i++) {
                int group = copy.index(cx, cz) * 16 + (i >> 6 << 2 | (i & 15) >> 2);
                copy.tops[group] = Math.max(copy.tops[group], surface.getFirstAvailable(i & 15, i >> 4 & 15) - 1);
            }
        }
        return copy;
    }

    /** A plan's blocks alone where the picture puts them, with the biome at the body. */
    static WorldCopy of(ServerLevel level, CameraCapture.Plan plan, BlockPos body) {
        var size = plan.placement().size(plan.schematic());
        // A plan stands on y 0 and is as tall as itself, whatever the body's world allows.
        var copy = new WorldCopy(level, 0, 0, (size.getX() - 1) >> 4, (size.getZ() - 1) >> 4, 0, (size.getY() + 15) >> 4);
        var biome = level.getBiome(body);
        var biomes = level.registryAccess().registryOrThrow(Registries.BIOME).asHolderIdMap();
        var schematic = plan.schematic();
        for (int y = 0; y < schematic.sizeY; y++) for (int z = 0; z < schematic.sizeZ; z++) for (int x = 0; x < schematic.sizeX; x++) {
            var state = schematic.at(schematic.index(x, y, z));
            if (state == null || state.isAir()) continue;
            var pos = plan.placement().world(schematic, x, y, z);
            int section = (pos.getY() - copy.minY) >> 4;
            if (section < 0 || section >= copy.sections) continue;
            int index = copy.index(pos.getX() >> 4, pos.getZ() >> 4);
            var column = copy.columns[index] != null ? copy.columns[index] : (copy.columns[index] = copy.new Column());
            if (column.states[section] == null) {
                column.states[section] = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
                column.biomes[section] = new PalettedContainer<>(biomes, biome, PalettedContainer.Strategy.SECTION_BIOMES);
            }
            column.states[section].getAndSetUnchecked(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, plan.placement().state(state));
        }
        return copy;
    }

    WorldCopy biomes(DataPack data) { this.data = data; return this; }

    /** Turns what the body hasn't seen into rock, as its scripts see it. Any thread, once, before anything reads the blocks. */
    void hideUnseen() {
        masks.parallelStream().forEach(Runnable::run);
        masks.clear();
    }

    private int index(int cx, int cz) { return (cx - minChunkX) * chunksZ + cz - minChunkZ; }

    /** A copied column, or null outside the copy or where nothing was copied. */
    Column column(int cx, int cz) {
        int x = cx - minChunkX, z = cz - minChunkZ;
        return x < 0 || z < 0 || x >= chunksX || z >= chunksZ ? null : columns[x * chunksZ + z];
    }

    /** Whether sight stops at a block: a full opaque cube. */
    static boolean opaque(BlockState state) { return state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO); }

    /** How far the farthest copied block reaches from a point. */
    double reach(Vec3 from) {
        double farthest = 0;
        for (int cx = minChunkX; cx < minChunkX + chunksX; cx++) for (int cz = minChunkZ; cz < minChunkZ + chunksZ; cz++) {
            var column = column(cx, cz);
            if (column == null) continue;
            double x = Math.max(Math.abs(cx * 16 - from.x), Math.abs(cx * 16 + 16 - from.x));
            double z = Math.max(Math.abs(cz * 16 - from.z), Math.abs(cz * 16 + 16 - from.z));
            for (int i = 0; i < sections; i++) if (column.states[i] != null) {
                double y = Math.max(Math.abs(minY + i * 16 - from.y), Math.abs(minY + i * 16 + 16 - from.y));
                farthest = Math.max(farthest, Math.sqrt(x * x + y * y + z * z));
            }
        }
        return farthest;
    }

    static toomanyagents.bluemap.world.BlockState convert(BlockState state) {
        var converted = STATES.get(state);
        return converted != null ? converted : STATES.computeIfAbsent(state, WorldCopy::converted);
    }

    private static toomanyagents.bluemap.world.BlockState converted(BlockState state) {
        var id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        var properties = new HashMap<String, String>();
        for (var property : state.getProperties()) properties.put(property.getName(), name(state, property));
        return new toomanyagents.bluemap.world.BlockState(new Key(id.getNamespace(), id.getPath()), properties);
    }

    private static <T extends Comparable<T>> String name(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }

    /**
     * A section's blocks by index (y, then z, then x, four bits each) as BlueMap's states, with bits for which are there
     * and opaque, which 4-block bricks have any (y, then z, then x, two bits each), and which 8-block octants do.
     */
    record Section(toomanyagents.bluemap.world.BlockState[] states, long[] filled, long[] opaque, long bricks, int octants) {}

    final class Column implements Chunk {
        @SuppressWarnings("unchecked") final PalettedContainer<BlockState>[] states = new PalettedContainer[sections];
        @SuppressWarnings("unchecked") final PalettedContainer<Holder<Biome>>[] biomes = new PalettedContainer[sections];
        /** Per section with blocks, one bit per block a ray has reached, set from any thread. */
        final AtomicLongArray[] seen = new AtomicLongArray[sections];
        private final Section[] decoded = new Section[sections];

        /** A section's blocks, unpacked the first time a ray or the mesher needs them; null without blocks. */
        Section section(int section) {
            var states = this.states[section];
            if (states == null) return null;
            var known = decoded[section];
            if (known != null) return known;
            var converted = new toomanyagents.bluemap.world.BlockState[4096];
            long[] filled = new long[64], opaque = new long[64];
            long bricks = 0;
            BlockState last = null;
            toomanyagents.bluemap.world.BlockState lastConverted = null;
            boolean lastOpaque = false;
            for (int index = 0; index < 4096; index++) {
                var state = states.get(index & 15, index >> 8, index >> 4 & 15);
                // Neighbors are mostly the same block, so convert and test only on a change.
                if (state != last) { last = state; lastConverted = convert(state); lastOpaque = opaque(state); }
                converted[index] = lastConverted;
                if (state.isAir()) continue;
                filled[index >> 6] |= 1L << index;
                if (lastOpaque) opaque[index >> 6] |= 1L << index;
                bricks |= 1L << ((index >> 10) << 4 | (index >> 6 & 3) << 2 | index >> 2 & 3);
            }
            int octants = 0;
            for (int brick = 0; brick < 64; brick++) if ((bricks & 1L << brick) != 0) octants |= 1 << ((brick >> 5) << 2 | (brick >> 3 & 1) << 1 | brick >> 1 & 1);
            // Racing threads may both unpack it; either answer is the same.
            return decoded[section] = new Section(converted, filled, opaque, bricks, octants);
        }

        /** Marks a block as seen, by its index within the section: y, then z, then x, four bits each. */
        void see(int section, int index) {
            var marks = seen[section];
            if (marks == null) {
                synchronized (this) { if ((marks = seen[section]) == null) marks = seen[section] = new AtomicLongArray(64); }
            }
            long bit = 1L << index;
            if ((marks.getPlain(index >> 6) & bit) == 0) marks.getAndAccumulate(index >> 6, bit, (a, b) -> a | b);
        }

        @Override public toomanyagents.bluemap.world.BlockState getBlockState(int x, int y, int z) {
            int section = (y - minY) >> 4;
            if (section < 0 || section >= sections || states[section] == null) return toomanyagents.bluemap.world.BlockState.AIR;
            return section(section).states()[(y & 15) << 8 | (z & 15) << 4 | x & 15];
        }

        @Override public LightData getLightData(int x, int y, int z, LightData target) { return target.set(15, 0); }

        @Override public toomanyagents.bluemap.world.biome.Biome getBiome(int x, int y, int z) {
            var biomes = this.biomes[Math.clamp((y - minY) >> 4, 0, sections - 1)];
            if (biomes == null) return toomanyagents.bluemap.world.biome.Biome.DEFAULT;
            if (!(biomes.get((x & 15) >> 2, (y & 15) >> 2, (z & 15) >> 2) instanceof Holder.Reference<Biome> holder))
                return toomanyagents.bluemap.world.biome.Biome.DEFAULT;
            var key = holder.key();
            var biome = BIOMES.get(key);
            if (biome != null) return biome;
            biome = data.getBiome(new Key(key.location().getNamespace(), key.location().getPath()));
            if (biome == null) biome = toomanyagents.bluemap.world.biome.Biome.DEFAULT;
            BIOMES.putIfAbsent(key, biome);
            return biome;
        }

    }

    @Override public toomanyagents.bluemap.world.DimensionType getDimensionType() { return dimension; }
    @Override public Chunk getChunkAtBlock(int x, int z) { return getChunk(x >> 4, z >> 4); }
    @Override public Chunk getChunk(int x, int z) {
        Chunk column = column(x, z);
        return column == null ? Chunk.EMPTY_CHUNK : column;
    }
}
