package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** A block-inclusive box in one dimension that confines a body's position. */
record BodyBox(BlockPos min, BlockPos max) {
    static BodyBox of(JsonObject row) {
        return new BodyBox(pos(row.getAsJsonArray("min")), pos(row.getAsJsonArray("max")));
    }
    static BodyBox of(toomanyagents.stations.StationIndex.Entry entry) {
        return new BodyBox(entry.station().min(entry.pos()), entry.station().max(entry.pos()));
    }
    private static BlockPos pos(JsonArray xyz) { return new BlockPos(xyz.get(0).getAsInt(), xyz.get(1).getAsInt(), xyz.get(2).getAsInt()); }

    /**
     * Whether a body whose feet are in this block is inside. Standing on the box's top layer counts,
     * so a box drawn over floor blocks holds bodies standing on that floor.
     */
    boolean holdsFeet(BlockPos feet) {
        return feet.getX() >= min.getX() && feet.getX() <= max.getX() && feet.getY() >= min.getY() && feet.getY() <= max.getY() + 1
            && feet.getZ() >= min.getZ() && feet.getZ() <= max.getZ();
    }
    boolean holds(Vec3 position) { return holdsFeet(BlockPos.containing(position)); }

    /** Whether this block's column passes through the box, whatever its height. */
    boolean over(BlockPos column) {
        return column.getX() >= min.getX() && column.getX() <= max.getX() && column.getZ() >= min.getZ() && column.getZ() <= max.getZ();
    }

    /** The nearest body position inside the box. */
    Vec3 clamp(Vec3 position) {
        return new Vec3(Math.clamp(position.x, min.getX(), max.getX() + 0.999),
            Math.clamp(position.y, min.getY(), max.getY() + 1.999),
            Math.clamp(position.z, min.getZ(), max.getZ() + 0.999));
    }
    BlockPos clamp(BlockPos feet) { return BlockPos.containing(clamp(Vec3.atCenterOf(feet))); }
}
