package toomanyagents;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.Tags;

/**
 * The ore a Survival body knows of: only what it has seen, as a player would. Its scripts are sent ore as the rock it
 * lies in until a face of it is open, in range, and in a clear line from the body's eyes. Seen once, it stays known.
 */
final class OreSight {
    private static final int RANGE = 24;
    private final LongOpenHashSet seen = new LongOpenHashSet();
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

    /** A block changed somewhere: digging opens faces. */
    void changed() { changed = true; }

    /** Ore that has just come into view. Looks four times a second at most, and only once the body has moved or blocks have changed. Server thread. */
    List<BlockPos> look(ServerLevel level, Mob body) {
        var eyes = body.getEyePosition();
        var from = BlockPos.containing(eyes);
        if (body.tickCount - lookedAt < 5 || !changed && from.equals(lookedFrom)) return List.of();
        lookedFrom = from;
        lookedAt = body.tickCount;
        changed = false;
        var found = new ArrayList<BlockPos>();
        int minY = Math.max(level.getMinBuildHeight(), from.getY() - RANGE), maxY = Math.min(level.getMaxBuildHeight() - 1, from.getY() + RANGE);
        var pos = new BlockPos.MutableBlockPos();
        for (int cx = (from.getX() - RANGE) >> 4; cx <= (from.getX() + RANGE) >> 4; cx++) for (int cz = (from.getZ() - RANGE) >> 4; cz <= (from.getZ() + RANGE) >> 4; cz++) {
            // getChunkNow never starts a load.
            var chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) continue;
            for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
                var section = chunk.getSection(level.getSectionIndexFromSectionY(sy));
                if (section.hasOnlyAir() || !section.maybeHas(OreSight::hides)) continue;
                for (int y = Math.max(minY, sy << 4); y <= Math.min(maxY, (sy << 4) + 15); y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    if (!hides(section.getBlockState(x, y & 15, z))) continue;
                    pos.set((cx << 4) + x, y, (cz << 4) + z);
                    if (seen.contains(pos.asLong()) || pos.distSqr(from) > RANGE * RANGE || !inView(level, body, eyes, pos)) continue;
                    seen.add(pos.asLong());
                    found.add(pos.immutable());
                }
            }
        }
        return found;
    }

    /** Whether some open face of the block, turned toward the eyes, has nothing between it and them. */
    private static boolean inView(ServerLevel level, Mob body, Vec3 eyes, BlockPos pos) {
        var centre = Vec3.atCenterOf(pos);
        for (var side : Direction.values()) {
            var beside = pos.relative(side);
            if (level.getBlockState(beside).isSolidRender(level, beside)) continue;
            var out = Vec3.atLowerCornerOf(side.getNormal());
            var face = centre.add(out.scale(0.5));
            if (eyes.subtract(face).dot(out) <= 0) continue;
            // The middle of the face and a point toward each of its edges: an ore half hidden by a corner still shows.
            for (var across : Direction.values()) {
                if (across.getAxis() == side.getAxis() && across != side) continue;
                var point = across == side ? face : face.add(Vec3.atLowerCornerOf(across.getNormal()).scale(0.35));
                var hit = level.clip(new ClipContext(eyes, point, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, body));
                if (hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(pos)) return true;
            }
        }
        return false;
    }
}
