package toomanyagents;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.common.Tags;

/**
 * The ore a Survival body knows of: only what borders the open space it is in, as a player finds it. Its scripts are
 * sent ore as the rock it lies in until the body's space reaches it: the cave, tunnel or stretch of surface around it,
 * followed through air and water for a number of steps. A cave sealed off next door or below stays unknown, and the
 * body's size and where it faces don't matter. Seen once, ore stays known.
 */
final class OreSight {
    // How far the body's space is followed, and the most cells of it looked at. Open ground takes about 30,000 cells and
    // 2 ms to follow the whole way.
    private static final int STEPS = 32, CELLS = 48_000, SIDE = 2 * STEPS + 1;
    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    private final LongOpenHashSet seen = new LongOpenHashSet();
    private final BitSet visited = new BitSet(SIDE * SIDE * SIDE);
    private final int[] queue = new int[CELLS];
    private final byte[] steps = new byte[CELLS];
    private BlockPos lookedFrom;
    private boolean changed = true;
    private int lookedAt = -100;

    static boolean hides(BlockState state) { return state.is(Tags.Blocks.ORES) || state.is(Blocks.ANCIENT_DEBRIS); }

    /** The rock an unseen ore is taken for. */
    static BlockState rock(BlockState ore) {
        return (ore.is(Tags.Blocks.ORES_IN_GROUND_DEEPSLATE) ? Blocks.DEEPSLATE
            : ore.is(Tags.Blocks.ORES_IN_GROUND_NETHERRACK) || ore.is(Blocks.ANCIENT_DEBRIS) ? Blocks.NETHERRACK : Blocks.STONE).defaultBlockState();
    }

    /** What the body takes this block for. */
    BlockState shown(BlockPos pos, BlockState state) { return hides(state) && !seen.contains(pos.asLong()) ? rock(state) : state; }

    /** A block changed somewhere: digging opens the way. */
    void changed() { changed = true; }

    /** Ore the body's space has just reached. Looks four times a second at most, and only once the body has moved or blocks have changed. Server thread. */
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
            if (cell < 0 || visited.get(cell)) continue;
            visited.set(cell);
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
                if (!state.isSolidRender(level, pos)) {
                    if (step < STEPS && tail < CELLS) { queue[tail] = next; steps[tail++] = (byte) (step + 1); }
                } else if (hides(state) && seen.add(pos.asLong())) found.add(pos.immutable());
            }
        }
        return found;
    }

    /** A cell of the box around the eyes, by its offset from them, or -1 outside it. */
    private static int cell(int x, int y, int z) {
        return Math.abs(x) > STEPS || Math.abs(y) > STEPS || Math.abs(z) > STEPS ? -1 : x + STEPS + (y + STEPS) * SIDE + (z + STEPS) * SIDE * SIDE;
    }
}
