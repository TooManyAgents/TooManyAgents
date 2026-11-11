package toomanyagents;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import java.util.*;

/**
 * A flight route for one body's hitbox: a search over a one-block lattice, checked against the box swept
 * between neighbours, then straightened into the fewest clear legs. The search runs a slice per tick so a
 * long detour never stalls the server. Server thread only.
 */
final class FlightRoute {
    /** Horizontal and vertical blocks per tick. */
    record Pace(double across, double updown) {
        // Ticks to fly a displacement, moving across and up at once.
        double time(Vec3 delta) { return Math.max(delta.horizontalDistance() / across, Math.abs(delta.y) / updown); }
    }
    // A player's creative flight, not sprinting.
    static final Pace CREATIVE = new Pace(0.545, 0.375);

    /** Species that fly without a pathfinder of their own, at about their vanilla speed; null for the rest. */
    static Pace nativePace(Mob mob) {
        var type = mob.getType();
        if (type == EntityType.GHAST) return new Pace(0.28, 0.28);
        if (type == EntityType.VEX || type == EntityType.BAT) return new Pace(0.5, 0.5);
        if (type == EntityType.PHANTOM) return new Pace(0.5, 0.4);
        if (type == EntityType.BLAZE) return new Pace(0.2, 0.2);
        if (type == EntityType.ENDER_DRAGON) return new Pace(0.8, 0.6);
        return null;
    }

    static final int RANGE = 128;
    private static final int BUDGET = 100_000;
    // Above 1 trades a slightly longer route for a much smaller search around big obstacles.
    private static final double GREED = 3;
    private static final int[][] STEPS = steps();
    // All bodies' searches share this much of a tick, so many planning at once can't stall the server.
    private static final long TICK_NANOS = 10_000_000;
    private static int searchedTick = -1;
    private static long searched;

    /** Where a flight may end: exactly at the target, anywhere the box holds the target point, or the nearest point with room. */
    enum Arrival { EXACT, CELL, NEAR }

    /** Waypoints ending at the goal, or else at the closest point reached; end is the start when there are none. */
    record Plan(List<Vec3> waypoints, boolean reached, Vec3 end) {}
    private record Entry(double estimate, long node, double cost) {}

    private final Mob mob;
    private final ServerLevel level;
    private final Pace pace;
    private final Vec3 from;
    private Vec3 goal;
    // Whether a route continues from its last lattice point to the goal, or ends on the lattice point itself.
    private boolean toGoal = true;
    // Lattice points sit where the box fills whole cells: cell centres for odd widths, corners for even.
    private final double offset;
    private final Long2ObjectOpenHashMap<VoxelShape> shapes = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Boolean> open = new Long2ObjectOpenHashMap<>();
    private final Long2DoubleOpenHashMap cost = new Long2DoubleOpenHashMap();
    private final Long2LongOpenHashMap parent = new Long2LongOpenHashMap();
    private final LongOpenHashSet goals = new LongOpenHashSet();
    // Cells the body already overlaps (after a push or a teleport); it may fly out of them.
    private final LongOpenHashSet inside = new LongOpenHashSet();
    private final PriorityQueue<Entry> queue = new PriorityQueue<>(Comparator.comparingDouble(Entry::estimate));
    private int expanded;
    private long closest = Long.MIN_VALUE;
    private double closestLeft;
    private Plan plan;

    FlightRoute(Mob mob, Vec3 target, Pace pace, Arrival arrival) {
        this(mob, pace);
        if (from.distanceTo(target) > RANGE) throw new IllegalStateException("target_outside_flight_radius_" + RANGE);
        this.goal = arrival == Arrival.EXACT || fits(box(target)) ? target : roomNear(target, arrival == Arrival.CELL);
        if (!fits(box(goal))) { plan = new Plan(List.of(), false, from); return; }
        closestLeft = from.distanceTo(goal);   // a partial route must end closer than the start
        if (clear(from, goal)) { plan = new Plan(List.of(goal), true, goal); return; }
        for (var node : near(goal)) if (clear(at(node), goal)) goals.add(node.asLong());
        seed();
    }

    /** A route to the nearest lattice point within this radius of the target that the test accepts, such as one with a block in reach. */
    FlightRoute(Mob mob, Vec3 target, int radius, java.util.function.Predicate<Vec3> accepts, Pace pace) {
        this(mob, pace);
        this.goal = target;
        this.toGoal = false;
        var centre = BlockPos.containing(target.x - offset + 0.5, target.y, target.z - offset + 0.5);
        int below = radius + (int) Math.ceil(mob.getBbHeight());
        for (var node : BlockPos.betweenClosed(centre.offset(-radius, -below, -radius), centre.offset(radius, radius, radius)))
            if (fits(node) && accepts.test(at(node))) goals.add(node.asLong());
        closestLeft = from.distanceTo(goal);
        if (goals.isEmpty()) plan = new Plan(List.of(), false, from);
        else seed();
    }

    private FlightRoute(Mob mob, Pace pace) {
        this.mob = mob;
        this.level = (ServerLevel) mob.level();
        this.pace = pace;
        this.from = mob.position();
        this.offset = Math.ceil(mob.getBbWidth() - 1e-6) % 2 == 0 ? 0 : 0.5;
        cost.defaultReturnValue(Double.MAX_VALUE);
        var start = box(from);
        for (var cell : BlockPos.betweenClosed(BlockPos.containing(start.minX, start.minY, start.minZ), BlockPos.containing(start.maxX, start.maxY, start.maxZ)))
            if (blocks(cell.getX(), cell.getY(), cell.getZ(), start)) inside.add(cell.asLong());
    }

    private void seed() {
        for (var node : near(from)) {
            if (!clear(from, at(node))) continue;
            double g = pace.time(at(node).subtract(from));
            cost.put(node.asLong(), g);
            queue.add(new Entry(g + GREED * pace.time(goal.subtract(at(node))), node.asLong(), g));
        }
    }

    Vec3 goal() { return goal; }

    /** The route to the closest point reached so far. */
    Plan unfinished() {
        if (closest == Long.MIN_VALUE) return new Plan(List.of(), false, from);
        return new Plan(straighten(route(closest)), false, at(BlockPos.of(closest)));
    }

    /** Searches for this body's share of the tick's flight search time, at most 4 ms; null while unfinished. */
    Plan slice() { return search(Math.min(4_000_000, TICK_NANOS - searchedThisTick())); }

    /** Searches for up to this many more nanoseconds, and always a little; null while unfinished. */
    Plan search(long nanos) {
        long started = System.nanoTime();
        try { return searchUntil(nanos == Long.MAX_VALUE ? Long.MAX_VALUE : started + nanos); }
        finally { searched = searchedThisTick() + System.nanoTime() - started; }
    }

    private long searchedThisTick() {
        int tick = level.getServer().getTickCount();
        if (tick != searchedTick) { searchedTick = tick; searched = 0; }
        return searched;
    }

    private Plan searchUntil(long deadline) {
        for (int n = 0; plan == null; n++) {
            if (n > 0 && (n & 63) == 0 && System.nanoTime() > deadline) break;
            var entry = queue.poll();
            if (entry == null || ++expanded > BUDGET) return plan = unfinished();
            long key = entry.node();
            double g = entry.cost();
            if (g > cost.get(key)) continue;   // a cheaper way here was queued since
            var node = BlockPos.of(key);
            double left = at(node).distanceTo(goal);
            if (left < closestLeft) { closestLeft = left; closest = key; }
            if (goals.contains(key)) {
                var points = route(key);
                if (toGoal) points.add(goal);
                return plan = new Plan(straighten(points), true, points.get(points.size() - 1));
            }
            for (var step : STEPS) {
                var next = node.offset(step[0], step[1], step[2]);
                long nextKey = next.asLong();
                double nextCost = g + pace.time(at(next).subtract(at(node)));
                if (nextCost >= cost.get(nextKey) || !fits(next)) continue;
                // A face step sweeps only the two boxes when the box spans a full block along it; others check the sweep.
                boolean face = Math.abs(step[0]) + Math.abs(step[1]) + Math.abs(step[2]) == 1
                    && (step[1] != 0 ? mob.getBbHeight() : mob.getBbWidth()) >= 1;
                if (!face && !fits(box(at(node)).minmax(box(at(next))))) continue;
                cost.put(nextKey, nextCost);
                parent.put(nextKey, key);
                queue.add(new Entry(nextCost + GREED * pace.time(goal.subtract(at(next))), nextKey, nextCost));
            }
        }
        return plan;
    }

    private List<Vec3> route(long end) {
        var points = new ArrayList<Vec3>();
        for (long key = end; ; key = parent.get(key)) {
            points.add(at(BlockPos.of(key)));
            if (!parent.containsKey(key)) break;
        }
        Collections.reverse(points);
        return points;
    }

    // Keep only the points where a straight leg from the last kept point would hit something.
    private List<Vec3> straighten(List<Vec3> points) {
        var kept = new ArrayList<Vec3>();
        var anchor = from;
        for (int i = 0; i < points.size() - 1; i++) {
            if (clear(anchor, points.get(i + 1))) continue;
            anchor = points.get(i);
            kept.add(anchor);
        }
        kept.add(points.get(points.size() - 1));
        return kept;
    }

    // Whether the box can travel the straight line from a to b.
    private boolean clear(Vec3 a, Vec3 b) {
        var ignored = a == from ? inside : Set.<Long>of();
        int steps = (int) Math.ceil(a.distanceTo(b) / 0.5);
        var last = box(a);
        if (!fits(last, ignored)) return false;
        for (int i = 1; i <= steps; i++) {
            var next = box(a.lerp(b, (double) i / steps));
            if (!fits(last.minmax(next), ignored)) return false;
            last = next;
        }
        return true;
    }

    private boolean fits(BlockPos node) {
        return open.computeIfAbsent(node.asLong(), key -> fits(box(at(node))));
    }

    private boolean fits(AABB box) { return fits(box, Set.of()); }

    // Block collision only, from cached cell shapes; Entity.move still collides with everything while flying.
    private boolean fits(AABB box, Set<Long> ignored) {
        if (!level.getWorldBorder().isWithinBounds(box)) return false;
        for (int x = Mth.floor(box.minX); x < Mth.ceil(box.maxX); x++)
            for (int y = Mth.floor(box.minY); y < Mth.ceil(box.maxY); y++)
                for (int z = Mth.floor(box.minZ); z < Mth.ceil(box.maxZ); z++) {
                    if (blocks(x, y, z, box) && (ignored.isEmpty() || !ignored.contains(BlockPos.asLong(x, y, z)))) return false;
                }
        return true;
    }

    private boolean blocks(int x, int y, int z, AABB box) {
        var shape = shape(x, y, z);
        if (shape.isEmpty()) return false;
        if (shape == Shapes.block()) return true;
        for (var part : shape.toAabbs()) if (part.move(x, y, z).intersects(box)) return true;
        return false;
    }

    // Unloaded cells and those outside build height count as solid.
    private VoxelShape shape(int x, int y, int z) {
        long key = BlockPos.asLong(x, y, z);
        var shape = shapes.get(key);
        if (shape != null) return shape;
        var pos = new BlockPos(x, y, z);
        shape = y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight() || !level.hasChunkAt(pos) ? Shapes.block()
            : level.getBlockState(pos).getCollisionShape(level, pos, CollisionContext.of(mob));
        shapes.put(key, shape);
        return shape;
    }

    private AABB box(Vec3 feet) { return mob.getDimensions(mob.getPose()).makeBoundingBox(feet); }

    private Vec3 at(BlockPos node) { return new Vec3(node.getX() + offset, node.getY(), node.getZ() + offset); }

    // The lattice points around a position, nearest first.
    private List<BlockPos> near(Vec3 pos) {
        var centre = BlockPos.containing(pos.x - offset + 0.5, pos.y + 0.5, pos.z - offset + 0.5);
        var nodes = new ArrayList<BlockPos>();
        for (var node : BlockPos.betweenClosed(centre.offset(-1, -1, -1), centre.offset(1, 1, 1))) nodes.add(node.immutable());
        nodes.sort(Comparator.comparingDouble(node -> at(node).distanceToSqr(pos)));
        return nodes;
    }

    // The nearest lattice point with room for the box, or the target itself if there is none.
    // Holding the target keeps only points whose box contains it, so the body really is in the requested cell.
    private Vec3 roomNear(Vec3 target, boolean holding) {
        int reach = (int) Math.ceil(mob.getBbWidth()) + 1, depth = (int) Math.ceil(mob.getBbHeight());
        var centre = BlockPos.containing(target.x - offset + 0.5, target.y, target.z - offset + 0.5);
        var inside = target.add(0, 0.01, 0);
        Vec3 best = target;
        for (var node : BlockPos.betweenClosed(centre.offset(-reach, -depth, -reach), centre.offset(reach, reach, reach))) {
            var point = at(node);
            if (holding && !box(point).contains(inside)) continue;
            if ((best == target || point.distanceToSqr(target) < best.distanceToSqr(target)) && fits(node)) best = point;
        }
        return best;
    }

    private static int[][] steps() {
        var steps = new ArrayList<int[]>();
        for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++)
            if (x != 0 || y != 0 || z != 0) steps.add(new int[] {x, y, z});
        return steps.toArray(int[][]::new);
    }
}
