package toomanyagents;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainer;
//? if >=1.21.9
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.common.Tags;

/**
 * What a Survival body knows of the ground, as a player would: the surface, and below it only the space it is in.
 * Its scripts are sent everything else underground as plain rock - caves it has no way into, what lies in them, and
 * ore that no open space of its own touches. Nor does it see creatures and things in ground it doesn't know.
 *
 * The surface is each column's natural ground, a few blocks deep, and everything standing on it, at any distance, with
 * the faces of cliffs and of buildings made of the same blocks as the ground. The body's space is the cave, tunnel or
 * room around it, followed through air and water for a number of steps; that space and its walls are known, and stay
 * known, and so is the drop under its far edge. The body's size and where it faces don't matter. Ore shows only where the body's space touches it, even at the surface.
 */
final class GroundSight {
    // How far the body's space is followed, and the most cells of it looked at.
    private static final int STEPS = 32, CELLS = 48_000, SIDE = 2 * STEPS + 1;
    // How many blocks under a column's top show without being reached.
    static final int SURFACE = 6;
    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    // Known cells by chunk section, 4096 bits each.
    private final Long2ObjectOpenHashMap<BitSet> known = new Long2ObjectOpenHashMap<>();
    // Ore on the faces of cliffs and walls, which reads as rock like the ore in the surface.
    private final LongOpenHashSet faceOre = new LongOpenHashSet();
    private final BitSet visited = new BitSet(SIDE * SIDE * SIDE);
    private final int[] queue = new int[CELLS];
    private final byte[] steps = new byte[CELLS];
    // Each column's surface, for the length of one look.
    private final Long2IntOpenHashMap surfaces = new Long2IntOpenHashMap();
    // Each column's highest block, likewise.
    private final Long2IntOpenHashMap tops = new Long2IntOpenHashMap();
    private BlockPos lookedFrom;
    private boolean changed = true;
    private long lookedAt = -100;

    static boolean ore(BlockState state) { return state.is(Tags.BlockItems.ORES.block()) || state.is(Blocks.ANCIENT_DEBRIS); }

    /** The rock unknown ground is taken for at this height. */
    static BlockState ground(Level level, int y) {
        return (level.dimension() == Level.NETHER ? Blocks.NETHERRACK : level.dimension() == Level.END ? Blocks.END_STONE
            : y < 0 ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState();
    }

    /**
     * The lowest height of a column that shows from above: a little under its natural ground or sea bed. What stands on
     * the ground - trees, buildings and the rooms in them - is above it. Where the world has a roof, as the Nether
     * does, there is no ground to be under and only ore is hidden.
     */
    static int surface(LevelChunk chunk, int x, int z) {
        var level = chunk.getLevel();
        if (level.dimensionType().hasCeiling()) return level.getMinY();
        int y = Math.min(chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x & 15, z & 15), chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15));
        var pos = new BlockPos.MutableBlockPos(x, y, z);
        for (int bottom = Math.max(level.getMinY(), y - 64); y > bottom && !natural(chunk.getBlockState(pos.setY(y))); y--);
        return y - SURFACE;
    }

    /** Ground the world is made of, as against what is built or grows on it. 26.3's dirt tag no longer holds grass, podzol, mycelium, moss or mud; its substrate does. */
    private static boolean natural(BlockState state) {
        return state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(/*? if >=26.3 {*/BlockTags.SUBSTRATE_OVERWORLD/*?} else {*//*BlockTags.DIRT*//*?}*/) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA)
            || state.is(BlockTags.ICE) || state.is(Tags.BlockItems.GRAVELS.block()) || state.is(Tags.BlockItems.SANDSTONE_BLOCKS.block()) || state.is(Tags.BlockItems.END_STONES.block())
            || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.CLAY);
    }

    /** The known cells of a chunk section, bit x + 16 z + 256 y, or null when none are. */
    BitSet known(int sectionX, int sectionY, int sectionZ) { return known.get(SectionPos.asLong(sectionX, sectionY, sectionZ)); }

    private boolean knows(BlockPos pos) {
        var bits = known(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
        return bits != null && bits.get(bit(pos));
    }

    private void know(BlockPos pos) {
        known.computeIfAbsent(SectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4), key -> new BitSet(4096)).set(bit(pos));
    }

    private static int bit(BlockPos pos) { return pos.getX() & 15 | (pos.getZ() & 15) << 4 | (pos.getY() & 15) << 8; }

    private boolean sees(LevelChunk chunk, BlockPos pos) { return knows(pos) || pos.getY() >= surface(chunk, pos.getX(), pos.getZ()); }

    /** What the body takes this block for. */
    BlockState shown(LevelChunk chunk, BlockPos pos, BlockState state) {
        return (ore(state) ? knows(pos) : sees(chunk, pos)) ? state : ground(chunk.getLevel(), pos.getY());
    }

    /** Whether this cell is in ground the body hasn't seen, or isn't loaded. */
    boolean hides(Level level, BlockPos pos) {
        // getChunkNow never starts a load.
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk == null || !sees(chunk, pos);
    }

    /** Reads many loaded blocks as a body with this sight knows them, or as they are with none, working each column's surface out once. */
    static final class Reading {
        private final ServerLevel level;
        private final GroundSight sight;
        private final Long2IntOpenHashMap surfaces = new Long2IntOpenHashMap();

        Reading(ServerLevel level, GroundSight sight) { this.level = level; this.sight = sight; }

        /** The block, rock for ore the body hasn't reached, or null in ground it hasn't seen. */
        BlockState at(BlockPos pos) {
            var state = level.getBlockState(pos);
            if (sight == null || sight.knows(pos)) return state;
            int surface = surfaces.computeIfAbsent(column(pos.getX(), pos.getZ()), key -> surface(level.getChunkAt(pos), pos.getX(), pos.getZ()));
            return pos.getY() < surface && !sight.faceOre.contains(pos.asLong()) ? null : ore(state) ? ground(level, pos.getY()) : state;
        }
    }

    //? if >=1.21.9
    private static final Strategy<BlockState> SECTION_STATES = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);

    /** A section of block states, all this one. */
    private static PalettedContainer<BlockState> states(BlockState fill) {
        //? if >=1.21.9 {
        return new PalettedContainer<>(fill, SECTION_STATES);
        //?} else
        //return new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, fill, PalettedContainer.Strategy.SECTION_STATES);
    }

    /**
     * A section's states as the body knows them: what it doesn't know under the surface, and ore it hasn't reached,
     * turned to rock. The states themselves when it knows all of them; otherwise new ones, which can be built off the
     * server thread from copies. bottom is the section's lowest y, known its known cells or null, and surface each
     * column's lowest height that shows from above.
     */
    static PalettedContainer<BlockState> unseen(PalettedContainer<BlockState> states, int bottom, BitSet known, BlockState ground, int[] surface) {
        int lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
        for (int height : surface) { lowest = Math.min(lowest, height); highest = Math.max(highest, height); }
        // All above ground: only ore can be hidden.
        if (bottom >= highest && !states.maybeHas(GroundSight::ore)) return states;
        // All below ground and none of it reached: solid rock.
        if (known == null && bottom + 15 < lowest) return states(ground);
        var hidden = new IntArrayList();
        BlockState last = null;
        boolean ore = false;
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int cell = x | z << 4 | y << 8;
            if (known != null && known.get(cell)) continue;
            var state = states.get(x, y, z);
            if (state == ground) continue;
            if (state != last) { last = state; ore = ore(state); }
            if (ore || bottom + y < surface[x | z << 4]) hidden.add(cell);
        }
        if (hidden.isEmpty()) return states;
        // A copied container still grows the original's palette, so a copy only takes rock the states already have;
        // otherwise they are built again cell by cell into a container of their own.
        PalettedContainer<BlockState> shown;
        if (states.maybeHas(state -> state == ground)) shown = states.copy();
        else {
            shown = states(Blocks.AIR.defaultBlockState());
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) shown.getAndSetUnchecked(x, y, z, states.get(x, y, z));
        }
        for (int i = 0; i < hidden.size(); i++) {
            int cell = hidden.getInt(i);
            shown.getAndSetUnchecked(cell & 15, cell >> 8, cell >> 4 & 15, ground);
        }
        return shown;
    }

    /** Each column's lowest height that shows from above, by x + 16 z within the chunk. */
    static int[] surfaces(LevelChunk chunk) {
        var surface = new int[256];
        for (int i = 0; i < 256; i++) surface[i] = surface(chunk, i & 15, i >> 4);
        return surface;
    }

    /** The cells of a chunk section in ground the body hasn't seen, bit x + 16 z + 256 y. surface is each column's, as surfaces gives them. */
    BitSet hidden(SectionPos section, int[] surface) {
        var hidden = new BitSet(4096);
        for (int i = 0; i < 256; i++) for (int y = Math.min(15, surface[i] - section.minBlockY() - 1); y >= 0; y--) hidden.set(i | y << 8);
        var known = known(section.x(), section.y(), section.z());
        if (known != null) hidden.andNot(known);
        return hidden;
    }

    /** Learns the faces of a chunk's cliffs and walls, which show from afar: what is beside an open cell that shows. */
    void faces(LevelChunk chunk, int[] surface) {
        var pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 256; i++) for (var side : Direction.Plane.HORIZONTAL) {
            int x = chunk.getPos().getMinBlockX() + (i & 15), z = chunk.getPos().getMinBlockZ() + (i >> 4);
            int besideX = x + side.getStepX(), besideZ = z + side.getStepZ();
            var beside = chunk.getLevel().getChunkSource().getChunkNow(besideX >> 4, besideZ >> 4);
            if (beside == null) continue;
            for (int y = beside == chunk ? surface[besideX & 15 | (besideZ & 15) << 4] : surface(beside, besideX, besideZ); y < surface[i]; y++)
                if (!beside.getBlockState(pos.set(besideX, y, besideZ)).isSolidRender(/*? if <1.21.2 {*/ /*chunk.getLevel(), pos*//*?}*/)) {
                    if (ore(chunk.getBlockState(pos.set(x, y, z)))) faceOre.add(pos.asLong());
                    else know(pos);
                }
        }
    }

    /** The ground may have changed while nothing was watching. */
    void changed() { changed = true; }

    /** A block changed: digging opens the way, and one the body sees go in stays known under whatever is built over it. */
    void changed(ServerLevel level, BlockPos pos) {
        changed = true;
        if (!hides(level, pos)) know(pos);
    }

    /** Blocks the body's space has just reached that aren't the rock they were taken for. Looks four times a second at most, and only once the body has moved or blocks have changed. Server thread. */
    List<BlockPos> look(ServerLevel level, Mob body) {
        var from = BlockPos.containing(body.getEyePosition());
        // By the game's clock: the body may be a new one, after a death.
        if (level.getGameTime() - lookedAt < 5 || !changed && from.equals(lookedFrom)) return List.of();
        lookedFrom = from;
        lookedAt = level.getGameTime();
        changed = false;
        var found = new ArrayList<BlockPos>();
        visited.clear();
        surfaces.clear();
        tops.clear();
        int head = 0, tail = 0;
        // From the eyes and the feet: a tall body's are in different cells.
        for (var start : new BlockPos[] {from, body.blockPosition()}) {
            int cell = cell(start.getX() - from.getX(), start.getY() - from.getY(), start.getZ() - from.getZ());
            var chunk = level.getChunkSource().getChunkNow(start.getX() >> 4, start.getZ() >> 4);
            if (cell < 0 || visited.get(cell) || chunk == null || level.isOutsideBuildHeight(start)) continue;
            visited.set(cell);
            learn(chunk, start, chunk.getBlockState(start), found);
            queue[tail] = cell;
            steps[tail++] = 0;
        }
        var pos = new BlockPos.MutableBlockPos();
        LevelChunk chunk = null;
        while (head < tail) {
            int cell = queue[head], step = steps[head++];
            int x = cell % SIDE - STEPS, y = cell / SIDE % SIDE - STEPS, z = cell / (SIDE * SIDE) - STEPS;
            for (var side : SIDES) {
                int next = cell(x + side[0], y + side[1], z + side[2]);
                if (next < 0 || visited.get(next)) continue;
                visited.set(next);
                pos.set(from.getX() + x + side[0], from.getY() + y + side[1], from.getZ() + z + side[2]);
                if (level.isOutsideBuildHeight(pos)) continue;
                // getChunkNow never starts a load; what isn't loaded is as good as rock.
                if (chunk == null || chunk.getPos().getMinBlockX() != (pos.getX() & ~15) || chunk.getPos().getMinBlockZ() != (pos.getZ() & ~15))
                    chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (chunk == null) continue;
                var state = chunk.getBlockState(pos);
                learn(chunk, pos, state, found);
                if (state.isSolidRender(/*? if <1.21.2 {*/ /*level, pos*//*?}*/) || sky(level, pos.getX(), pos.getY(), pos.getZ())) continue;
                if (step < STEPS && tail < CELLS) { queue[tail] = next; steps[tail++] = (byte) (step + 1); }
                // Where the following stops, the drop below is still looked down: open space the body knows never
                // has a floor it only supposes.
                else if (pos.getY() < surfaceNow(chunk, pos.getX(), pos.getZ())) while (pos.getY() > level.getMinY()) {
                    var below = chunk.getBlockState(pos.move(0, -1, 0));
                    learn(chunk, pos, below, found);
                    if (below.isSolidRender(/*? if <1.21.2 {*/ /*level, pos*//*?}*/)) break;
                }
            }
        }
        return found;
    }

    /** The body's space or a wall of it. Only what wouldn't show anyway is kept. */
    private void learn(LevelChunk chunk, BlockPos pos, BlockState state, List<BlockPos> found) {
        if (!ore(state) && pos.getY() >= surfaceNow(chunk, pos.getX(), pos.getZ())) return;
        if (knows(pos)) return;
        know(pos);
        if (state != ground(chunk.getLevel(), pos.getY())) found.add(pos.immutable());
    }

    /**
     * Open air clear of the ground and of any wall beside it. Nothing up there is hidden, so the look keeps to the
     * ground and the faces of hills and buildings, where ore can show.
     */
    private boolean sky(ServerLevel level, int x, int y, int z) {
        int clear = y - 3;
        return clear > top(level, x, z) && clear > top(level, x + 1, z) && clear > top(level, x - 1, z) && clear > top(level, x, z + 1) && clear > top(level, x, z - 1);
    }

    private int top(ServerLevel level, int x, int z) {
        long key = column(x, z);
        if (tops.containsKey(key)) return tops.get(key);
        var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        int top = chunk == null ? Integer.MIN_VALUE : chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
        tops.put(key, top);
        return top;
    }

    private int surfaceNow(LevelChunk chunk, int x, int z) {
        long key = column(x, z);
        if (!surfaces.containsKey(key)) surfaces.put(key, surface(chunk, x, z));
        return surfaces.get(key);
    }

    private static long column(int x, int z) { return (long) x << 32 | z & 0xFFFFFFFFL; }

    /** A cell of the box around the eyes, by its offset from them, or -1 outside it. */
    private static int cell(int x, int y, int z) {
        return Math.abs(x) > STEPS || Math.abs(y) > STEPS || Math.abs(z) > STEPS ? -1 : x + STEPS + (y + STEPS) * SIDE + (z + STEPS) * SIDE * SIDE;
    }
}
