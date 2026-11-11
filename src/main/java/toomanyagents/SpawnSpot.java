package toomanyagents;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** Where a new body stands. The server places bodies with it and the client's spawn ghost previews the same spot. */
public final class SpawnSpot {
    private SpawnSpot() {}

    /** For the client's ghost: a new body near the player, outside any station. */
    public static boolean find(Level level, Entity anchor, BlockPos target, Mob mob) { return find(level, anchor, target, mob, null); }

    /** For the client's ghost at a station: the spot the server would choose inside the area of this station row. */
    public static boolean find(Level level, BlockPos target, Mob mob, com.google.gson.JsonObject station) {
        return find(level, null, target, mob, BodyBox.of(station));
    }

    /**
     * Moves the mob to the first clear spot, or returns false when there is none. Searches outward from target when
     * given, otherwise from a few blocks in front of the anchor, never touching it.
     */
    static boolean find(Level level, Entity anchor, BlockPos target, Mob mob, BodyBox confined) {
        // A spot in sight first, then any. Without a point to see from, as in a station's area, the first search is the only one.
        boolean sighted = confined == null && (anchor != null && anchor != mob || target != null);
        return find(level, anchor, target, mob, confined, true) || sighted && find(level, anchor, target, mob, confined, false);
    }

    /**
     * In sight only: a spot seen from the anchor's eyes, or from the target when there is no anchor, so a body never
     * appears behind a wall. A station's own area needs no sight.
     */
    static boolean find(Level level, Entity anchor, BlockPos target, Mob mob, BodyBox confined, boolean inSight) {
        var eyes = confined != null || !inSight ? null : anchor != null && anchor != mob ? anchor.getEyePosition() : target != null ? Vec3.atCenterOf(target) : null;
        // Inside a box, search outward from the box point nearest the start; a 1x1 station has one spot.
        var start = target != null ? target : BlockPos.containing(anchor.position().add(Vec3.directionFromRotation(0, anchor.getYRot()).scale(3)));
        var origin = confined == null ? start : confined.clamp(start);
        // Leave a block of room around whoever it appears beside, so it never fills their view.
        var anchorRoom = anchor == null || anchor == mob ? null : anchor.getBoundingBox().inflate(1, 0, 1);
        for (int radius = 0; radius <= 12; radius++) {
            for (int dy : new int[]{0, 1, -1, 2, -2, 3, -3, 4, -4, 5, -5, 6, -6}) {
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                        var pos = origin.offset(dx, dy, dz);
                        if (confined != null && !confined.holdsFeet(pos)) continue;
                        mob.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, anchor == null ? 0 : anchor.getYRot(), 0);
                        var box = mob.getBoundingBox();
                        if (box.minY < level.getMinBuildHeight() || box.maxY > level.getMaxBuildHeight()) continue;
                        if (anchorRoom != null && box.intersects(anchorRoom)) continue;
                        if (!level.hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))
                            || !level.getWorldBorder().isWithinBounds(box)) continue;
                        if (!level.getBlockState(pos.below()).isCollisionShapeFullBlock(level, pos.below())) continue;
                        if (!level.noCollision(mob) || level.containsAnyLiquid(box)) continue;
                        if (!level.getEntities(mob, box, Entity::isAlive).isEmpty()) continue;
                        if (eyes != null && level.clip(new net.minecraft.world.level.ClipContext(eyes, box.getCenter(),
                            net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, mob))
                            .getType() != net.minecraft.world.phys.HitResult.Type.MISS) continue;
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
