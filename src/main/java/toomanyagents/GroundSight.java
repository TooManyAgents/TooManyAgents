package toomanyagents;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.common.Tags;

/**
 * What a Survival body knows of the ground, as a player would: the surface, and below it only the space it is in.
 * Its scripts are sent everything else underground as plain rock - caves it has no way into, what lies in them, and
 * ore that no open space of its own touches.
 *
 * The surface is each column's top few blocks, at any distance. The body's space is the cave, tunnel or room around
 * it, followed through air and water for a number of steps; that space and its walls are known, and stay known, and
 * so is the drop under its far edge. The body's size and where it faces don't matter. Ore shows only where the body's space touches it, even at the surface.
 */
final class GroundSight {
    // How far the body's space is followed, and the most cells of it looked at. Open ground takes about 30,000 cells and
    // 2 ms to follow the whole way; a tunnel or cave is usually a tenth of that.
    private static final int STEPS = 32, CELLS = 48_000, SIDE = 2 * STEPS + 1;
    // How many blocks under a column's top show without being reached.
    private static final int SURFACE = 6;
    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    // Known cells by chunk section, 4096 bits each.
    private final Long2ObjectOpenHashMap<BitSet> known = new Long2ObjectOpenHashMap<>();
    private final BitSet visited = new BitSet(SIDE * SIDE * SIDE);
    private final int[] queue = new int[CELLS];
    private final byte[] steps = new byte[CELLS];
    private BlockPos lookedFrom;
    private boolean changed = true;
    private int lookedAt = -100;

    static boolean ore(BlockState state) { return state.is(Tags.Blocks.ORES) || state.is(Blocks.ANCIENT_DEBRIS); }

    /** The rock unknown ground is taken for at this height. */
    static BlockState ground(Level level, int y) {
        return (level.dimension() == Level.NETHER ? Blocks.NETHERRACK : level.dimension() == Level.END ? Blocks.END_STONE
            : y < 0 ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState();
    }

    /** The lowest height of a column that shows from above: a little under its ground or sea bed, whichever is lower. Leaves don't count as ground. */
    static int surface(LevelChunk chunk, int x, int z) {
        return Math.min(chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x & 15, z & 15), chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15)) - SURFACE;
    }

    /** The known cells of a chunk section, bit x + 16 z + 256 y, or null when none are. */
    BitSet known(int sectionX, int sectionY, int sectionZ) { return known.get(SectionPos.asLong(sectionX, sectionY, sectionZ)); }

    private boolean knows(BlockPos pos) {
        var bits = known(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
        return bits != null && bits.get(bit(pos));
    }

    private static int bit(BlockPos pos) { return pos.getX() & 15 | (pos.getZ() & 15) << 4 | (pos.getY() & 15) << 8; }

    /** What the body takes this block for. */
    BlockState shown(LevelChunk chunk, BlockPos pos, BlockState state) {
        return (ore(state) ? knows(pos) : pos.getY() >= surface(chunk, pos.getX(), pos.getZ()) || knows(pos)) ? state : ground(chunk.getLevel(), pos.getY());
    }

    /** A block changed somewhere: digging opens the way. */
    void changed() { changed = true; }

    /** Blocks the body's space has just reached that aren't the rock they were taken for. Looks four times a second at most, and only once the body has moved or blocks have changed. Server thread. */
    List<BlockPos> look(ServerLevel level, Mob body) {
        var from = BlockPos.containing(body.getEyePosition());
        if (body.tickCount - lookedAt < 5 || !changed && from.equals(lookedFrom)) return List.of();
        lookedFrom = from;
        lookedAt = body.tickCount;
        changed = false;
        var found = new ArrayList<BlockPos>();
        visited.clear();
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
                if (chunk == null || chunk.getPos().x != pos.getX() >> 4 || chunk.getPos().z != pos.getZ() >> 4)
                    chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (chunk == null) continue;
                var state = chunk.getBlockState(pos);
                learn(chunk, pos, state, found);
                if (state.isSolidRender(level, pos)) continue;
                if (step < STEPS && tail < CELLS) { queue[tail] = next; steps[tail++] = (byte) (step + 1); }
                // Where the following stops, the drop below is still looked down: open space the body knows never
                // has a floor it only supposes.
                else if (pos.getY() < surface(chunk, pos.getX(), pos.getZ())) while (pos.getY() > level.getMinBuildHeight()) {
                    var below = chunk.getBlockState(pos.move(0, -1, 0));
                    learn(chunk, pos, below, found);
                    if (below.isSolidRender(level, pos)) break;
                }
            }
        }
        return found;
    }

    /** The body's space or a wall of it. Only what wouldn't show anyway is kept. */
    private void learn(LevelChunk chunk, BlockPos pos, BlockState state, List<BlockPos> found) {
        if (!ore(state) && pos.getY() >= surface(chunk, pos.getX(), pos.getZ())) return;
        var bits = known.computeIfAbsent(SectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4), key -> new BitSet(4096));
        int bit = bit(pos);
        if (bits.get(bit)) return;
        bits.set(bit);
        if (state != ground(chunk.getLevel(), pos.getY())) found.add(pos.immutable());
    }

    /** A cell of the box around the eyes, by its offset from them, or -1 outside it. */
    private static int cell(int x, int y, int z) {
        return Math.abs(x) > STEPS || Math.abs(y) > STEPS || Math.abs(z) > STEPS ? -1 : x + STEPS + (y + STEPS) * SIDE + (z + STEPS) * SIDE * SIDE;
    }
}
