package toomanyagents;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import java.util.*;
import java.util.function.Predicate;

/**
 * A flight route for one body: an A* search through the free space around it, straightened into the fewest legs
 * that are clear for its exact hitbox. Free space is searched as aligned cubes of 16, 8, 4, 2 or 1 blocks the body
 * fits anywhere in, so open sky or a hall's nave is a few cubes rather than thousands of points. The search runs a
 * slice per tick, so a long detour never stalls the server. Server thread only.
 */
final class FlightRoute {
    /** Horizontal and vertical blocks per tick, and whether the flight may pass through water. */
    record Pace(double across, double updown, boolean water) {
        // Ticks to fly a displacement, moving across and up at once.
        double time(Vec3 delta) { return time(delta.x, delta.y, delta.z); }
        double time(double dx, double dy, double dz) { return Math.max(Math.sqrt(dx * dx + dz * dz) / across, Math.abs(dy) / updown); }
    }
    // A player's creative flight, not sprinting.
    static final Pace CREATIVE = new Pace(0.545, 0.375, true);

    static final int RANGE = 128;
    // Cubes searched before giving up: far more than a flood of the whole range around most terrain needs.
    private static final int BUDGET = 300_000;
    // Above 1 trades a slightly longer route for a much smaller search around big obstacles.
    private static final double GREED = 2;
    // Bodies planning at once share this much of a tick between them, so many can't stall the server.
    private static final long TICK_NANOS = 10_000_000;
    // How many planned last tick, which is how many share this one; and the count for this tick so far.
    private static int planners = 1, planning, planningTick = -1;

    /** Where a flight may end: exactly at the target, anywhere the box holds the target point, or the nearest point with room. */
    enum Arrival { EXACT, CELL, NEAR }

    /** Why a route wasn't found: the goal has no room for the box, no point near it passes the test, nothing leads there, or the search gave up first. */
    enum Failure { NO_ROOM, NO_SPOT, NO_WAY, GAVE_UP }

    /** Waypoints ending at the goal, or else at the closest point reached; end is the start when there are none. */
    record Plan(List<Vec3> waypoints, Failure failure, Vec3 end) {
        boolean reached() { return failure == null; }
    }

    private final Mob mob;
    private final ServerLevel level;
    private final Pace pace;
    private final CollisionContext context;
    private final Vec3 from;
    // Where the flight was asked to go, and where it goes: the nearest point with room for the body.
    private final Vec3 target;
    private Vec3 goal;
    // Whether a route continues from its last point to the goal, or ends on that point itself.
    private boolean toGoal = true;

    // The search puts the body at the centre of a cell. Its room is a column: rows cells it fills, and a further
    // one it reaches top of the way into. A body wider than a block also needs the columns reach cells around it.
    // A body narrower than a block can stand beside what keeps to a cell's sides, such as an open door or a ladder,
    // off the cell's centre if it must, and only crossing into those sides meets it. Only the legs it flies are
    // checked against its exact hitbox.
    private final int rows, reach;
    private final double top, half;
    private final Long2ObjectOpenHashMap<Cells> sections = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Room> rooms = new Long2ObjectOpenHashMap<>();
    private long lastRoomKey = Long.MIN_VALUE;
    private Room lastRoom;
    // Exact collision shapes, for the legs.
    private final Long2ObjectOpenHashMap<VoxelShape> shapes = new Long2ObjectOpenHashMap<>();
    // Cells the body already overlaps (after a push or a teleport); it may fly out of them.
    private final LongSet inside = new LongOpenHashSet();

    /**
     * A cube the search has reached, keyed by its lowest corner: the cheapest way found to it so far, the point the
     * route enters it at, the point in the cube before it that the route leaves from, that cube, and its place in the
     * open heap (-1 while not in it).
     */
    private static final class Node {
        final long cube;
        final int size;
        double cost = Double.MAX_VALUE, estimate;
        long entry, exit;
        Node parent;
        boolean searched;
        int slot = -1;
        Node(long cube, int size) { this.cube = cube; this.size = size; }
    }
    private final Long2ObjectOpenHashMap<Node> nodes = new Long2ObjectOpenHashMap<>();
    private Node[] heap = new Node[256];
    private int open;
    // Cubes holding a point the route may end at, and that point.
    private final Long2LongOpenHashMap goals = new Long2LongOpenHashMap();
    private final boolean[] covered = new boolean[256];
    private final int[] origin = new int[3], entered = new int[3], across = new int[3], corner = new int[3], leave = new int[3];
    // A flood out from the goal, a cube for every four searched, until it meets the search. Running out of cubes
    // first means the goal is closed off, such as in a room with its door shut, which a search from outside could
    // only learn by searching everywhere else in range.
    private final LongOpenHashSet pocket = new LongOpenHashSet();
    private final LongArrayFIFOQueue pocketOpen = new LongArrayFIFOQueue();
    private boolean met;
    private int expanded;
    private Node closest;
    private long closestPoint;
    private double closestLeft;
    private Plan plan;

    FlightRoute(Mob mob, Vec3 target, Pace pace, Arrival arrival) {
        this(mob, target, pace);
        if (from.distanceTo(target) > RANGE)
            throw new IllegalStateException("target_outside_flight_radius_" + RANGE + ": a flight goes at most " + RANGE + " blocks, so go there in legs of up to " + RANGE + " blocks each");
        this.goal = arrival == Arrival.EXACT || fits(box(target)) ? target : onTop(target, arrival == Arrival.CELL);
        if (!fits(box(goal))) { plan = new Plan(List.of(), Failure.NO_ROOM, from); return; }
        closestLeft = from.distanceTo(goal);   // a partial route must end closer than the start
        if (clear(from, goal)) { plan = new Plan(List.of(goal), null, goal); return; }
        for (int reach = 1; reach <= 2 && goals.isEmpty(); reach++)
            for (var point : near(goal, reach)) if (room(point) > 0 && clear(stand(point), goal)) addGoal(point);
        if (goals.isEmpty()) { plan = new Plan(List.of(), Failure.NO_WAY, from); return; }
        seed();
    }

    /** A route to the nearest point within this radius of the target that the test accepts, such as one with a block in reach. */
    FlightRoute(Mob mob, Vec3 target, int radius, Predicate<Vec3> accepts, Pace pace) {
        this(mob, target, pace);
        this.goal = target;
        this.toGoal = false;
        var centre = BlockPos.containing(target);
        int below = radius + rows;
        for (var point : BlockPos.betweenClosed(centre.offset(-radius, -below, -radius), centre.offset(radius, radius, radius)))
            if (room(point) > 0 && accepts.test(at(point))) addGoal(point.immutable());
        closestLeft = from.distanceTo(goal);
        if (goals.isEmpty()) plan = new Plan(List.of(), Failure.NO_SPOT, from);
        else seed();
    }

    private FlightRoute(Mob mob, Vec3 target, Pace pace) {
        this.mob = mob;
        this.level = (ServerLevel) mob.level();
        this.pace = pace;
        this.context = CollisionContext.of(mob);
        this.from = mob.position();
        this.target = target;
        double height = Math.max(1, mob.getBbHeight());
        this.rows = (int) height;
        this.top = height - rows < 1e-6 ? 0 : height - rows;
        this.half = mob.getBbWidth() / 2;
        this.reach = (int) Math.ceil(Math.max(0, half - 0.5));
        var start = box(from);
        for (var cell : BlockPos.betweenClosed(BlockPos.containing(start.minX, start.minY - 1, start.minZ), BlockPos.containing(start.maxX, start.maxY, start.maxZ)))
            if (blocks(cell.getX(), cell.getY(), cell.getZ(), start)) inside.add(cell.asLong());
    }

    private void addGoal(BlockPos point) {
        long cube = cube(point.getX(), point.getY(), point.getZ(), room(point));
        long kept = goals.getOrDefault(cube, Long.MIN_VALUE);
        if (kept == Long.MIN_VALUE || at(point).distanceToSqr(goal) < at(BlockPos.of(kept)).distanceToSqr(goal)) goals.put(cube, point.asLong());
    }

    private void seed() {
        for (long cube : goals.keySet()) if (pocket.add(cube)) pocketOpen.enqueue(cube);
        for (int reach = 1; reach <= 2 && open == 0; reach++)
            for (var point : near(from, reach)) {
                int size = room(point);
                if (size == 0 || !clear(from, stand(point))) continue;
                var node = node(cube(point.getX(), point.getY(), point.getZ(), size), size);
                double g = pace.time(stand(point).subtract(from));
                if (g >= node.cost) continue;
                node.cost = g;
                node.entry = point.asLong();
                offer(node, g + GREED * pace.time(goal.subtract(at(point))));
            }
    }

    private Node node(long cube, int size) {
        var node = nodes.get(cube);
        if (node == null) nodes.put(cube, node = new Node(cube, size));
        return node;
    }

    // The open cubes, a binary heap on their estimates, each cube in it once. A cheaper way in can still raise a
    // cube's estimate, as it enters further from the goal.
    private void offer(Node node, double estimate) {
        boolean rose = node.slot >= 0 && estimate > node.estimate;
        node.estimate = estimate;
        if (node.slot < 0) {
            if (open == heap.length) heap = Arrays.copyOf(heap, open * 2);
            place(node, open++);
        }
        if (rose) down(node.slot);
        else up(node.slot);
    }

    private Node poll() {
        var first = heap[0];
        first.slot = -1;
        var last = heap[--open];
        heap[open] = null;
        if (open > 0) {
            place(last, 0);
            down(0);
        }
        return first;
    }

    private void up(int i) {
        var node = heap[i];
        while (i > 0) {
            int parent = (i - 1) >>> 1;
            if (heap[parent].estimate <= node.estimate) break;
            place(heap[parent], i);
            i = parent;
        }
        place(node, i);
    }

    private void down(int i) {
        var node = heap[i];
        while (true) {
            int child = 2 * i + 1;
            if (child >= open) break;
            if (child + 1 < open && heap[child + 1].estimate < heap[child].estimate) child++;
            if (heap[child].estimate >= node.estimate) break;
            place(heap[child], i);
            i = child;
        }
        place(node, i);
    }

    private void place(Node node, int i) {
        heap[i] = node;
        node.slot = i;
    }

    Vec3 goal() { return goal; }

    Vec3 target() { return target; }

    /** How many cubes the search has searched from. */
    int searched() { return expanded; }

    /** The route to the closest point reached so far. */
    Plan unfinished() { return unfinished(Failure.GAVE_UP); }

    private Plan unfinished(Failure failure) {
        if (closest == null) return new Plan(List.of(), failure, from);
        var points = route(closest, closestPoint);
        return new Plan(straighten(standOff(points)), failure, points.get(points.size() - 1));
    }

    /** Searches for this body's share of the tick's flight search time, at most 4 ms; null while unfinished. */
    Plan slice() {
        int tick = level.getServer().getTickCount();
        if (tick != planningTick) { planners = Math.max(1, planning); planning = 0; planningTick = tick; }
        planning++;
        return search(Math.min(4_000_000, TICK_NANOS / planners));
    }

    /** Searches for up to this many more nanoseconds, and always a little; null while unfinished. */
    Plan search(long nanos) {
        long deadline = nanos == Long.MAX_VALUE ? Long.MAX_VALUE : System.nanoTime() + nanos;
        for (int n = 0; plan == null; n++) {
            if (n > 0 && (n & 7) == 0 && System.nanoTime() > deadline) break;
            if (open == 0) return plan = unfinished(Failure.NO_WAY);
            if (expanded >= BUDGET) return plan = unfinished(Failure.GAVE_UP);
            if (!met && (expanded & 3) == 0 && !flood()) return plan = unfinished(Failure.NO_WAY);
            var node = poll();
            node.searched = true;
            expanded++;
            long cube = node.cube;
            int size = node.size, ox = BlockPos.getX(cube), oy = BlockPos.getY(cube), oz = BlockPos.getZ(cube);
            // The point in this cube nearest the goal.
            int cx = Math.clamp(Mth.floor(goal.x), ox, ox + size - 1), cy = Math.clamp(Mth.floor(goal.y), oy, oy + size - 1),
                cz = Math.clamp(Mth.floor(goal.z), oz, oz + size - 1);
            double left = at(cx, cy, cz).distanceTo(goal);
            if (left < closestLeft) { closestLeft = left; closest = node; closestPoint = BlockPos.asLong(cx, cy, cz); }
            long end = goals.getOrDefault(cube, Long.MIN_VALUE);
            if (end != Long.MIN_VALUE) {
                var points = route(node, end);
                if (toGoal) points.add(goal);
                return plan = new Plan(straighten(standOff(points)), null, points.get(points.size() - 1));
            }
            origin[0] = ox; origin[1] = oy; origin[2] = oz;
            entered[0] = BlockPos.getX(node.entry); entered[1] = BlockPos.getY(node.entry); entered[2] = BlockPos.getZ(node.entry);
            for (int axis = 0; axis < 3; axis++)
                for (int sign = -1; sign <= 1; sign += 2) neighbours(node, size, axis, sign);
        }
        return plan;
    }

    // Floods one more cube out from the goal; false once there are none left without having met the search.
    private boolean flood() {
        if (pocketOpen.isEmpty()) return false;
        long cube = pocketOpen.dequeueLong();
        if (nodes.containsKey(cube)) { met = true; return true; }
        origin[0] = BlockPos.getX(cube); origin[1] = BlockPos.getY(cube); origin[2] = BlockPos.getZ(cube);
        int size = room(origin[0], origin[1], origin[2]);
        for (int axis = 0; axis < 3 && !met; axis++)
            for (int sign = -1; sign <= 1 && !met; sign += 2) neighbours(null, size, axis, sign);
        return true;
    }

    // Every cube across one face of the one at origin: for the search, entered from the point on the face nearest
    // where this cube was entered; for the flood, (a null node) added to it. Something at a point's side keeps the
    // body from crossing that way, and such a point is always a cube of its own.
    private void neighbours(Node node, int size, int axis, int sign) {
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        int out = side(axis, sign), in = side(axis, -sign);
        if (size == 1 && (sides(origin[0], origin[1], origin[2]) & out) != 0) return;
        across[axis] = sign > 0 ? origin[axis] + size : origin[axis] - 1;
        Arrays.fill(covered, 0, size * size, false);
        for (int i = 0; i < size; i++)
            for (int j = 0; j < size; j++) {
                if (covered[i * size + j]) continue;
                across[u] = origin[u] + i;
                across[v] = origin[v] + j;
                int other = room(across[0], across[1], across[2]);
                if (other == 0) { covered[i * size + j] = true; continue; }
                for (int k = 0; k < 3; k++) corner[k] = across[k] & -other;
                // The part of the face the two cubes share.
                int ulo = Math.max(origin[u], corner[u]), uhi = Math.min(origin[u] + size, corner[u] + other) - 1;
                int vlo = Math.max(origin[v], corner[v]), vhi = Math.min(origin[v] + size, corner[v] + other) - 1;
                for (int a = ulo; a <= uhi; a++) for (int b = vlo; b <= vhi; b++) covered[(a - origin[u]) * size + (b - origin[v])] = true;
                if (outOfRange(corner, other) || other == 1 && (sides(across[0], across[1], across[2]) & in) != 0) continue;
                long key = BlockPos.asLong(corner[0], corner[1], corner[2]);
                if (node == null) {
                    if (nodes.containsKey(key)) { met = true; return; }
                    if (pocket.add(key)) pocketOpen.enqueue(key);
                    continue;
                }
                var next = node(key, other);
                if (next.searched) continue;
                leave[axis] = sign > 0 ? origin[axis] + size - 1 : origin[axis];
                leave[u] = Math.clamp(entered[u], ulo, uhi);
                leave[v] = Math.clamp(entered[v], vlo, vhi);
                double cost = node.cost + pace.time(leave[0] - entered[0], leave[1] - entered[1], leave[2] - entered[2]) + pace.time(axis == 0 ? sign : 0, axis == 1 ? sign : 0, axis == 2 ? sign : 0);
                if (cost >= next.cost) continue;
                int ex = leave[0] + (axis == 0 ? sign : 0), ey = leave[1] + (axis == 1 ? sign : 0), ez = leave[2] + (axis == 2 ? sign : 0);
                next.cost = cost;
                next.entry = BlockPos.asLong(ex, ey, ez);
                next.exit = BlockPos.asLong(leave[0], leave[1], leave[2]);
                next.parent = node;
                offer(next, cost + GREED * pace.time(ex + 0.5 - goal.x, ey - goal.y, ez + 0.5 - goal.z));
            }
    }

    // A cube wholly further than RANGE from the start, across or up, is out of the search.
    private boolean outOfRange(int[] corner, int size) {
        return corner[0] > from.x + RANGE || corner[0] + size < from.x - RANGE || corner[1] > from.y + RANGE || corner[1] + size < from.y - RANGE
            || corner[2] > from.z + RANGE || corner[2] + size < from.z - RANGE;
    }

    // The points the route passes, from its first point to end in the last cube. Each pair is joined by a straight
    // line inside one cube or by a step across a face, so the body fits all along it.
    private List<Vec3> route(Node last, long end) {
        var points = new ArrayList<Vec3>();
        points.add(at(BlockPos.of(end)));
        for (var node = last; ; node = node.parent) {
            points.add(at(BlockPos.of(node.entry)));
            if (node.parent == null) break;
            points.add(at(BlockPos.of(node.exit)));
        }
        Collections.reverse(points);
        return points;
    }

    // Moves each run of points beside a door, ladder or the like off their cells' centres as far as the body needs,
    // with the point on each side of the run, so the body passes it in a straight line. Every other cell lets the body
    // stand that far off its centre.
    private List<Vec3> standOff(List<Vec3> points) {
        var moved = new ArrayList<Vec3>();
        for (int i = 0; i < points.size(); ) {
            var room = standing(points.get(i));
            if (room == null) { moved.add(points.get(i++)); continue; }
            int j = i + 1;
            for (double[] next; j < points.size() && (next = standing(points.get(j))) != null; j++) {
                room[0] = Math.max(room[0], next[0]); room[1] = Math.min(room[1], next[1]);
                room[2] = Math.max(room[2], next[2]); room[3] = Math.min(room[3], next[3]);
            }
            var shift = new Vec3(offset(room[0], room[1]), 0, offset(room[2], room[3]));
            var before = moved.isEmpty() ? from : moved.get(moved.size() - 1);
            if (shift.lengthSqr() > 0 && !beside(before)) moved.add(before.add(shift));
            for (int k = i; k < j; k++) moved.add(points.get(k).add(shift));
            if (j < points.size() && shift.lengthSqr() > 0 && !beside(points.get(j))) moved.add(points.get(j).add(shift));
            i = j;
        }
        return moved;
    }

    // Where the body stands at a point: its cell's centre, or as near it as a door, ladder or the like beside it allows.
    private Vec3 stand(BlockPos point) {
        var centre = at(point);
        var room = standing(centre);
        return room == null ? centre : centre.add(offset(room[0], room[1]), 0, offset(room[2], room[3]));
    }

    // Whether a position is in a cell beside a door, ladder or the like, where the body already stands as it must.
    private boolean beside(Vec3 position) { return sides(Mth.floor(position.x), Mth.floor(position.y), Mth.floor(position.z)) != 0; }

    // The least move off centre within the room there is, or halfway if two sides leave none.
    private static double offset(double low, double high) { return low > high ? (low + high) / 2 : Math.clamp(0, low, high); }

    // How far off its cell's centre the body may stand at a route point beside a door, ladder or the like, as
    // {least x, most x, least z, most z}; null for any other point.
    private double[] standing(Vec3 point) {
        int x = Mth.floor(point.x), y = Mth.floor(point.y), z = Mth.floor(point.z);
        if (point.x != x + 0.5 || point.y != y || point.z != z + 0.5 || sides(x, y, z) == 0) return null;
        double play = 0.5 - half;
        var room = new double[] {-play, play, -play, play};
        for (int k = 0; k < rows || k == rows && top > 0; k++) {
            var shape = shape(x, y + k, z);
            if ((kind(shape) & WALLED) != 0) sidesOf(shape, room);
        }
        return room;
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
        var ignored = a == from ? inside : LongSets.EMPTY_SET;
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

    private boolean fits(AABB box) { return fits(box, LongSets.EMPTY_SET); }

    // Block collision only, from cached cell shapes; Entity.move still collides with everything while flying.
    // A fence or wall below reaches up into the box.
    private boolean fits(AABB box, LongSet ignored) {
        if (!level.getWorldBorder().isWithinBounds(box)) return false;
        for (int x = Mth.floor(box.minX); x < Mth.ceil(box.maxX); x++)
            for (int y = Mth.floor(box.minY) - 1; y < Mth.ceil(box.maxY); y++)
                for (int z = Mth.floor(box.minZ); z < Mth.ceil(box.maxZ); z++) {
                    if (blocks(x, y, z, box) && (ignored.isEmpty() || !ignored.contains(BlockPos.asLong(x, y, z)))) return false;
                }
        return true;
    }

    private boolean blocks(int x, int y, int z, AABB box) {
        var shape = shape(x, y, z);
        if (shape.isEmpty()) return false;
        for (var part : shape.toAabbs()) if (part.move(x, y, z).intersects(box)) return true;
        return false;
    }

    // Unloaded cells and those outside build height count as solid, and so do those a flight keeps out of.
    private VoxelShape shape(int x, int y, int z) {
        long key = BlockPos.asLong(x, y, z);
        var shape = shapes.get(key);
        if (shape != null) return shape;
        var pos = new BlockPos(x, y, z);
        if (y < level.getMinY() || y >= level.getMinY() + level.getHeight() || !level.hasChunkAt(pos)) shape = Shapes.block();
        else {
            var state = level.getBlockState(pos);
            shape = avoided(state) ? Shapes.block() : state.getCollisionShape(level, pos, context);
        }
        shapes.put(key, shape);
        return shape;
    }

    // What a flight keeps out of though it could pass: what burns, hurts, holds or carries off a body, and water
    // unless it may swim.
    private boolean avoided(BlockState state) {
        var fluid = state.getFluidState();
        if (!fluid.isEmpty()) return fluid.is(FluidTags.LAVA) || !pace.water() && fluid.is(FluidTags.WATER);
        return state.is(BlockTags.FIRE) || state.is(BlockTags.PORTALS) || state.is(Blocks.COBWEB) || state.is(Blocks.SWEET_BERRY_BUSH)
            || state.is(Blocks.WITHER_ROSE) || state.is(Blocks.POWDER_SNOW);
    }

    private AABB box(Vec3 feet) { return mob.getDimensions(mob.getPose()).makeBoundingBox(feet); }

    private static Vec3 at(BlockPos point) { return at(point.getX(), point.getY(), point.getZ()); }

    private static Vec3 at(int x, int y, int z) { return new Vec3(x + 0.5, y, z + 0.5); }

    private static long cube(int x, int y, int z, int size) { return BlockPos.asLong(x & -size, y & -size, z & -size); }

    // The points around a position, nearest first.
    private List<BlockPos> near(Vec3 pos, int reach) {
        var centre = BlockPos.containing(pos.x, pos.y + 0.5, pos.z);
        var points = new ArrayList<BlockPos>();
        for (var point : BlockPos.betweenClosed(centre.offset(-reach, -reach, -reach), centre.offset(reach, reach, reach))) points.add(point.immutable());
        points.sort(Comparator.comparingDouble(point -> at(point).distanceToSqr(pos)));
        return points;
    }

    // On top of what fills the bottom of the target's cell, such as a path, slab or carpet, beside a ladder or door
    // in it, or else room near it.
    private Vec3 onTop(Vec3 target, boolean holding) {
        var cell = BlockPos.containing(target);
        var shape = shape(cell.getX(), cell.getY(), cell.getZ());
        double surface = shape.isEmpty() ? 1 : shape.max(Direction.Axis.Y);
        var standing = new Vec3(target.x, cell.getY() + surface, target.z);
        if (surface < 1 && fits(box(standing))) return standing;
        // Beside a ladder or an open door, as far off the cell's centre as it must.
        var beside = stand(cell);
        return room(cell) > 0 && fits(box(beside)) ? beside : roomNear(target, holding);
    }

    // The nearest point the search can reach with room for the box, or the target itself if there is none.
    // Holding the target keeps only points whose box contains it, so the body really is in the requested cell.
    private Vec3 roomNear(Vec3 target, boolean holding) {
        int depth = (int) Math.ceil(mob.getBbHeight());
        var centre = BlockPos.containing(target);
        var held = target.add(0, 0.01, 0);
        Vec3 best = target;
        for (var point : BlockPos.betweenClosed(centre.offset(-2, -depth, -2), centre.offset(2, 2, 2))) {
            var feet = at(point);
            if (holding && !box(feet).contains(held)) continue;
            if ((best == target || feet.distanceToSqr(target) < best.distanceToSqr(target)) && room(point) > 0 && fits(box(feet))) best = feet;
        }
        return best;
    }

    // ----- Room: which points the body fits at, and the free cubes they make.

    /** The size of the free cube holding this point, 0 if the body doesn't fit there. */
    private int room(BlockPos point) { return room(point.getX(), point.getY(), point.getZ()); }

    private int room(int x, int y, int z) {
        var room = room(SectionPos.asLong(x >> 4, y >> 4, z >> 4));
        int lx = x & 15, ly = y & 15, lz = z & 15;
        if (room.free16) return 16;
        if ((room.free8 >>> ((lx >> 3) | (lz >> 3) << 1 | (ly >> 3) << 2) & 1) != 0) return 8;
        if ((room.free4 >>> ((lx >> 2) | (lz >> 2) << 2 | (ly >> 2) << 4) & 1) != 0) return 4;
        int two = (lx >> 1) | (lz >> 1) << 3 | (ly >> 1) << 6;
        if ((room.free2[two >>> 6] >>> (two & 63) & 1) != 0) return 2;
        return (row(room.fit, ly, lz) >>> lx & 1) != 0 ? 1 : 0;
    }

    private Room room(long key) {
        if (key == lastRoomKey) return lastRoom;
        var room = rooms.get(key);
        if (room == null) rooms.put(key, room = new Room(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key)));
        lastRoomKey = key;
        return lastRoom = room;
    }

    /** One section's worth of points: where the body fits, those with something at their side, and which of the aligned cubes there it fits all of. */
    private final class Room {
        final long[] fit, walls = new long[64];
        final long[] free2 = new long[8];   // 512 cubes of 2
        long free4;                         // 64 cubes of 4
        int free8;                          // 8 cubes of 8
        boolean free16;

        Room(int sx, int sy, int sz) {
            fit = reach == 0 ? columns(sx, sy, sz, walls) : widened(sx, sy, sz);
            var border = level.getWorldBorder();
            if (!border.isWithinBounds(new AABB(sx * 16, sy * 16, sz * 16, sx * 16 + 16, sy * 16 + 16, sz * 16 + 16)))
                for (int i = 0; i < 4096; i++) {
                    int x = sx * 16 + (i & 15), z = sz * 16 + (i >>> 4 & 15);
                    if (!border.isWithinBounds(new AABB(x, 0, z, x + 1, 1, z + 1))) fit[i >>> 6] &= ~(1L << (i & 63));
                }
            for (int c = 0; c < 512; c++) {
                int x = (c & 7) << 1, z = (c >>> 3 & 7) << 1, y = (c >>> 6) << 1, mask = 3 << x;
                if ((open(y, z) & open(y, z + 1) & open(y + 1, z) & open(y + 1, z + 1) & mask) == mask)
                    free2[c >>> 6] |= 1L << (c & 63);
            }
            for (int c = 0; c < 64; c++) {
                int x = (c & 3) << 1, z = (c >>> 2 & 3) << 1, y = (c >>> 4) << 1;
                boolean all = true;
                for (int d = 0; d < 8 && all; d++) {
                    int two = (x + (d & 1)) | (z + (d >>> 1 & 1)) << 3 | (y + (d >>> 2)) << 6;
                    all = (free2[two >>> 6] >>> (two & 63) & 1) != 0;
                }
                if (all) free4 |= 1L << c;
            }
            for (int c = 0; c < 8; c++) {
                int x = (c & 1) << 1, z = (c >>> 1 & 1) << 1, y = (c >>> 2) << 1;
                boolean all = true;
                for (int d = 0; d < 8 && all; d++) all = (free4 >>> ((x + (d & 1)) | (z + (d >>> 1 & 1)) << 2 | (y + (d >>> 2)) << 4) & 1) != 0;
                if (all) free8 |= 1 << c;
            }
            free16 = free8 == 0xFF;
        }

        // Points that can join a bigger cube: the body fits, with nothing at their sides.
        private int open(int y, int z) { return row(fit, y, z) & ~row(walls, y, z); }
    }

    // Where a column of cells has room for the body, and (when given walls) where something is at its side.
    private long[] columns(int sx, int sy, int sz, long[] walls) {
        var fit = new long[64];
        var here = cells(sx, sy, sz);
        if (here == SOLID) return fit;
        var below = cells(sx, sy - 1, sz);
        var above = cells(sx, sy + 1, sz);
        for (int y = 0; y < 16; y++)
            for (int z = 0; z < 16; z++) {
                int blocked = y > 0 ? row(here.tall, y - 1, z) : row(below.tall, 15, z), walled = 0;
                for (int k = 0; k < rows; k++) {
                    var cells = y + k < 16 ? here : above;
                    blocked |= row(cells.solid, (y + k) & 15, z);
                    walled |= row(cells.walled, (y + k) & 15, z);
                }
                if (top > 0) {
                    var cells = y + rows < 16 ? here : above;
                    blocked |= row(cells.low, (y + rows) & 15, z);
                    walled |= row(cells.walled, (y + rows) & 15, z);
                }
                setRow(fit, y, z, ~blocked & 0xFFFF);
                if (walls != null) setRow(walls, y, z, walled & ~blocked);
            }
        return fit;
    }

    // A body wider than a block fits where every column within reach of its own has room.
    private final Long2ObjectOpenHashMap<long[]> narrow = new Long2ObjectOpenHashMap<>();

    private long[] widened(int sx, int sy, int sz) {
        var fit = new long[64];
        for (int y = 0; y < 16; y++)
            for (int z = 0; z < 16; z++) {
                int row = 0xFFFF;
                for (int dz = -reach; dz <= reach && row != 0; dz++) {
                    int tz = sz + ((z + dz) >> 4), lz = (z + dz) & 15;
                    long wide = row(narrow(sx - 1, sy, tz), y, lz) | (long) row(narrow(sx, sy, tz), y, lz) << 16
                        | (long) row(narrow(sx + 1, sy, tz), y, lz) << 32;
                    for (int dx = -reach; dx <= reach; dx++) row &= (int) (wide >>> (16 + dx)) & 0xFFFF;
                }
                setRow(fit, y, z, row);
            }
        return fit;
    }

    private long[] narrow(int sx, int sy, int sz) {
        long key = SectionPos.asLong(sx, sy, sz);
        var fit = narrow.get(key);
        if (fit == null) narrow.put(key, fit = columns(sx, sy, sz, null));
        return fit;
    }

    // The sides of a point the body can't cross out of, for what is beside it in its column.
    private int sides(int x, int y, int z) {
        var room = room(SectionPos.asLong(x >> 4, y >> 4, z >> 4));
        if ((row(room.walls, y & 15, z & 15) >>> (x & 15) & 1) == 0) return 0;
        int sides = 0;
        for (int k = 0; k < rows || k == rows && top > 0; k++) sides |= kind(shape(x, y + k, z));
        return sides & (WEST | EAST | NORTH | SOUTH);
    }

    private static int side(int axis, int sign) { return axis == 1 ? 0 : axis == 0 ? (sign < 0 ? WEST : EAST) : (sign < 0 ? NORTH : SOUTH); }

    // A row of 16 cells or points along x, at a y and z within a section. Bit i is i | z << 4 | y << 8.
    private static int row(long[] bits, int y, int z) { return (int) (bits[y << 2 | z >>> 2] >>> ((z & 3) << 4)) & 0xFFFF; }

    private static void setRow(long[] bits, int y, int z, int row) {
        int word = y << 2 | z >>> 2, shift = (z & 3) << 4;
        bits[word] = bits[word] & ~(0xFFFFL << shift) | (long) row << shift;
    }

    // ----- Cells: what each block in a section does to the box.

    /** A section's cells: those the body can't be in, those whose shape starts low enough to meet the box's top, those that reach up into the cell above, and those with something only at their sides. */
    private record Cells(long[] solid, long[] low, long[] tall, long[] walled) {}
    private static final Cells AIR = new Cells(new long[64], new long[64], new long[64], new long[64]);
    private static final Cells SOLID = new Cells(filled(), filled(), new long[64], new long[64]);

    private static long[] filled() { var bits = new long[64]; Arrays.fill(bits, -1L); return bits; }

    // Unloaded sections and those outside build height are solid.
    private Cells cells(int sx, int sy, int sz) {
        long key = SectionPos.asLong(sx, sy, sz);
        var cells = sections.get(key);
        if (cells == null) sections.put(key, cells = load(sx, sy, sz));
        return cells;
    }

    private Cells load(int sx, int sy, int sz) {
        if (sy < level.getMinSectionY() || sy >= level.getMinSectionY() + level.getSectionsCount()) return SOLID;
        var chunk = level.getChunkSource().getChunkNow(sx, sz);
        if (chunk == null) return SOLID;
        var section = chunk.getSection(level.getSectionIndexFromSectionY(sy));
        // The section's palette often settles it: nothing there collides, or everything is a plain solid block.
        int full = SOLID_CELL | (top > 0 ? LOW_CELL : 0);
        if (section.hasOnlyAir() || !section.maybeHas(state -> kind(state) != 0)) return AIR;
        if (!section.maybeHas(state -> kind(state) != full)) return SOLID;
        var cells = new Cells(new long[64], new long[64], new long[64], new long[64]);
        var pos = new BlockPos.MutableBlockPos();
        BlockState last = null;
        int lastKind = 0;
        for (int i = 0; i < 4096; i++) {
            var state = section.getBlockState(i & 15, i >>> 8, i >>> 4 & 15);
            if (state != last) { last = state; lastKind = kind(state); }
            int kind = lastKind;
            if (kind == 0) continue;
            if (kind == PLACED) kind = kind(state.getCollisionShape(level, pos.set(sx * 16 + (i & 15), sy * 16 + (i >>> 8), sz * 16 + (i >>> 4 & 15)), context));
            long bit = 1L << (i & 63);
            int word = i >>> 6;
            if ((kind & SOLID_CELL) != 0) cells.solid[word] |= bit;
            if ((kind & LOW_CELL) != 0) cells.low[word] |= bit;
            if ((kind & TALL_CELL) != 0) cells.tall[word] |= bit;
            if ((kind & WALLED) != 0) cells.walled[word] |= bit;
        }
        return cells;
    }

    // How far a body keeps from a door, ladder or the like it stands beside.
    private static final double GAP = 0.01;
    // What a block state does to the box, worked out once per state: SOLID_CELL, LOW_CELL, TALL_CELL and WALLED as
    // in Cells, with the sides it is at, or PLACED for one whose shape depends on where it is or what touches it.
    private static final int SOLID_CELL = 1, LOW_CELL = 2, TALL_CELL = 4, PLACED = 8, WALLED = 16,
        WEST = 32, EAST = 64, NORTH = 128, SOUTH = 256;
    private final Reference2IntOpenHashMap<BlockState> kinds = new Reference2IntOpenHashMap<>();

    private int kind(BlockState state) {
        int kind = kinds.getOrDefault(state, -1);
        if (kind < 0) {
            if (state.isAir()) kind = 0;
            else if (avoided(state)) kind = SOLID_CELL | LOW_CELL;
            else if (state.getBlock().hasDynamicShape() || state.hasOffsetFunction() || state.getBlock() instanceof ScaffoldingBlock) kind = PLACED;
            else kind = kind(state.getCollisionShape(level, BlockPos.ZERO, context));
            kinds.put(state, kind);
        }
        return kind;
    }

    private int kind(VoxelShape shape) {
        if (shape.isEmpty()) return 0;
        int tall = shape.max(Direction.Axis.Y) > 1 ? TALL_CELL : 0;
        double play = 0.5 - half;
        int sides = play > 0 ? sidesOf(shape, new double[] {-play, play, -play, play}) : -1;
        if (sides > 0) return WALLED | sides | tall;
        return SOLID_CELL | (shape.min(Direction.Axis.Y) < top ? LOW_CELL : 0) | tall;
    }

    // The sides a shape keeps to, each part flat against one or two of the cell's faces, such as an open door or a
    // ladder; or -1 if it doesn't, or leaves the body no room beside it. Narrows room, how far off the cell's centre
    // the body may stand, as {least x, most x, least z, most z}.
    private int sidesOf(VoxelShape shape, double[] room) {
        int sides = 0;
        for (var box : shape.toAabbs()) {
            boolean west = box.minX < 1e-6 && box.maxX <= 0.5, east = box.maxX > 1 - 1e-6 && box.minX >= 0.5;
            boolean north = box.minZ < 1e-6 && box.maxZ <= 0.5, south = box.maxZ > 1 - 1e-6 && box.minZ >= 0.5;
            if (!(west || east || north || south)) return -1;
            if (west) { sides |= WEST; room[0] = Math.max(room[0], box.maxX - 0.5 + half + GAP); }
            if (east) { sides |= EAST; room[1] = Math.min(room[1], box.minX - 0.5 - half - GAP); }
            if (north) { sides |= NORTH; room[2] = Math.max(room[2], box.maxZ - 0.5 + half + GAP); }
            if (south) { sides |= SOUTH; room[3] = Math.min(room[3], box.minZ - 0.5 - half - GAP); }
        }
        return room[0] <= room[1] && room[2] <= room[3] ? sides : -1;
    }
}
