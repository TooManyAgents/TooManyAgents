package toomanyagents;

import java.util.ArrayList;
import java.util.Comparator;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.DismountHelper;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Where a new body stands. The server places bodies with it and the client's spawn ghost previews the same spot. */
public final class SpawnSpot {
    // How far around the start a body may stand, and how far down a column it looks for a floor.
    private static final int RADIUS = 12, DROP = 6;
    // Each column's x and z from the origin, nearest first, and equally near ones in the order of a scan by x then z.
    private static final int[][] OFFSETS = offsets();

    private SpawnSpot() {}

    private static int[][] offsets() {
        var offsets = new ArrayList<int[]>();
        for (int dx = -RADIUS; dx <= RADIUS; dx++) for (int dz = -RADIUS; dz <= RADIUS; dz++) offsets.add(new int[]{dx, dz});
        offsets.sort(Comparator.comparingInt(SpawnSpot::ring));
        return offsets.toArray(int[][]::new);
    }

    private static int ring(int[] offset) { return offset[0] * offset[0] + offset[1] * offset[1]; }

    /** For the client's ghost: a new body near the player, outside any station, only where they can see it stand. */
    public static boolean find(Level level, Entity anchor, BlockPos target, Mob mob) { return find(level, anchor, target, mob, null) && sees(level, anchor, mob); }

    /** For the client's ghost at a station: the spot the server would choose inside the area of this station row. */
    public static boolean find(Level level, BlockPos target, Mob mob, com.google.gson.JsonObject station) {
        return find(level, null, target, mob, BodyBox.of(station));
    }

    /**
     * Moves the mob to the nearest clear spot, or returns false when there is none. Searches outward from target when
     * given, otherwise from a few blocks in front of the anchor, column by column, nearest first and then nearest the
     * anchor. A column has one spot, on the first floor at or below the start's height, or a step up onto what fills
     * the start, so a body never drops through a floor or climbs onto a roof. It stands on whatever floor is there, a
     * slab, carpet or stair as well as a full block, as a player getting off a horse would. Beside a player, a spot
     * they can see wins over a nearer one behind a wall, and when nothing stands where they look, it stands in front of them.
     */
    static boolean find(Level level, Entity anchor, BlockPos target, Mob mob, BodyBox confined) {
        if (search(level, anchor, target, mob, confined)) return true;
        return target != null && confined == null && anchor instanceof Player && search(level, anchor, null, mob, null);
    }

    private static boolean search(Level level, Entity anchor, BlockPos target, Mob mob, BodyBox confined) {
        // Inside a box, search outward from the box point nearest the start; a 1x1 station has one spot.
        var start = target != null ? target : BlockPos.containing(anchor.position().add(Vec3.directionFromRotation(0, anchor.getYRot()).scale(3)));
        var origin = confined == null ? start : confined.clamp(start);
        Vec3 unseen = null;
        // A ring of columns equally near the origin at a time, those nearest the anchor first.
        for (int from = 0, to; from < OFFSETS.length; from = to) {
            int ring = ring(OFFSETS[from]);
            for (to = from + 1; to < OFFSETS.length && ring(OFFSETS[to]) == ring; to++) {}
            var columns = new ArrayList<BlockPos>(to - from);
            for (int i = from; i < to; i++) {
                var column = origin.offset(OFFSETS[i][0], 0, OFFSETS[i][1]);
                if (confined == null || confined.over(column)) columns.add(column);
            }
            if (anchor != null) columns.sort(Comparator.comparingDouble(column -> anchor.distanceToSqr(Vec3.atBottomCenterOf(column))));
            for (var column : columns) {
                if (!stand(level, anchor, mob, column, confined)) continue;
                if (!(anchor instanceof Player) || sees(level, anchor, mob)) return true;
                if (unseen == null) unseen = mob.position();
            }
        }
        if (unseen == null) return false;
        mob.snapTo(unseen.x, unseen.y, unseen.z, anchor.getYRot(), 0);
        return true;
    }

    private static boolean sees(Level level, Entity anchor, Mob mob) {
        var sight = new ClipContext(anchor.getEyePosition(), mob.getBoundingBox().getCenter(), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, anchor);
        return level.clip(sight).getType() == HitResult.Type.MISS;
    }

    /** Moves the mob to this column's spot when it's clear. */
    private static boolean stand(Level level, Entity anchor, Mob mob, BlockPos column, BodyBox confined) {
        // Never load a chunk to look.
        if (!level.isLoaded(column)) return false;
        var feet = floor(level, column);
        if (feet == null || confined != null && !confined.holds(feet)) return false;
        mob.snapTo(feet.x, feet.y, feet.z, anchor == null ? 0 : anchor.getYRot(), 0);
        var box = mob.getBoundingBox();
        // Never so near the player it stands beside that its head reaches into their eyes.
        if (anchor instanceof Player && box.inflate(1).contains(anchor.getEyePosition())) return false;
        if (box.minY < level.getMinY() || box.maxY > level.getMinY() + level.getHeight()) return false;
        if (!level.hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))
            || !level.getWorldBorder().isWithinBounds(box)) return false;
        if (!level.noCollision(mob) || level.containsAnyLiquid(box)) return false;
        // Nothing that burns or pricks it, such as fire, magma or a berry bush, where it stands or, on a whole block, under it.
        var at = BlockPos.containing(feet);
        if (mob.getType().isBlockDangerous(level.getBlockState(at))
            || feet.y == at.getY() && mob.getType().isBlockDangerous(level.getBlockState(at.below()))) return false;
        // Dropped items and experience lie underfoot, so they never block it.
        return level.getEntities(mob, box, entity -> entity.isAlive() && !(entity instanceof ItemEntity || entity instanceof ExperienceOrb)).isEmpty();
    }

    /**
     * Where feet stand in this column: on the first floor at or below the cell, or one step up onto what fills it, such
     * as the upper half of a slab. Ladders, vines and open trapdoors are no floor. Null when there is none in reach.
     */
    private static Vec3 floor(Level level, BlockPos cell) {
        double height = height(level, cell);
        if (height >= 1) {
            cell = cell.above();
            height = height(level, cell);
        } else for (int down = 0; down < DROP && !Double.isFinite(height); down++) {
            cell = cell.below();
            height = height(level, cell);
        }
        return DismountHelper.isBlockFloorValid(height) ? Vec3.atBottomCenterOf(cell).add(0, height, 0) : null;
    }

    /** How high above the cell's bottom a floor is: in it, or on the block below it; infinitely low when neither has one. */
    private static double height(Level level, BlockPos cell) {
        return level.getBlockFloorHeight(DismountHelper.nonClimbableShape(level, cell), () -> DismountHelper.nonClimbableShape(level, cell.below()));
    }
}
