package toomanyagents;

import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;

/**
 * A body flying a planned route a tick at a time. It hangs still while the route is planned, eases into its pace and
 * slows into its last stop, and plans again if something moves into the way. Server thread only.
 */
final class Flight {
    private final Mob mob;
    // The cells in ground the body hasn't seen.
    private final Predicate<BlockPos> unseen;
    private FlightRoute search;
    private List<Vec3> route;
    // Where the route was asked to go.
    private Vec3 target;
    private int leg, replans, flown;

    Flight(Mob mob, Predicate<BlockPos> unseen) { this.mob = mob; this.unseen = unseen; }

    void reset() { search = null; route = null; target = null; leg = replans = flown = 0; }

    /** Plans again from here, keeping the pace it has. */
    void replan() { search = null; route = null; target = null; }

    /** Plans again once what it chases has strayed this far from where it was when planned. */
    void chase(Vec3 where, double slack) {
        var planned = target();
        if (planned != null && planned.distanceTo(where) > slack) replan();
    }

    boolean planning() { return route == null; }

    /** Whether this flight has begun planning or flying since it was reset. */
    boolean started() { return search != null || route != null || flown > 0; }

    /** Where the flight was asked to go, or null before it starts planning. */
    Vec3 target() { return search != null ? search.target() : target; }

    /** One tick of the flight; true on arriving. Throws when there is no route or the way keeps being blocked. */
    boolean tick(Supplier<FlightRoute> planner, FlightRoute.Pace pace) {
        if (route == null) {
            if (search == null) search = planner.get();
            var plan = search.slice();
            if (plan == null) return false;
            var destination = search.goal();
            target = search.target();
            search = null;
            if (!plan.reached()) throw new IllegalStateException(unreachable(plan, destination, unseen.test(BlockPos.containing(destination))));
            route = plan.waypoints();
            leg = 0;
        }
        var waypoint = route.get(leg);
        var delta = waypoint.subtract(mob.position());
        // The share of the way to the waypoint this tick covers: at pace once eased in over five ticks, and on the
        // last leg a third of what is left, until it is all but there.
        double share = Math.min(1, Math.min(1, ++flown / 5.0) / Math.max(pace.time(delta), 1e-9));
        if (leg == route.size() - 1) share = Math.min(share, Math.max(0.35, 0.05 / Math.max(delta.length(), 1e-9)));
        var step = delta.scale(share);
        if (delta.horizontalDistanceSqr() > 0.25) face(mob, waypoint.add(0, mob.getEyeHeight(), 0));
        var expected = mob.position().add(step);
        step(mob, step);
        // Cut short by a collision, not slowed by a cobweb or bush the body started in.
        if (mob.position().distanceToSqr(expected) > 1e-4 && (mob.horizontalCollision || mob.verticalCollision)) {
            if (++replans > 3) throw new IllegalStateException("flight_obstructed: something kept moving into your way");
            route = null;
        } else if (share >= 1) {
            // Land exactly on the waypoint so a push or rounding can't leave the box grazing a surface on the next leg.
            if (mob.level().noBlockCollision(mob, mob.getBoundingBox().move(waypoint.subtract(mob.position())))) mob.setPos(waypoint);
            replans = 0;
            return ++leg == route.size();
        }
        return false;
    }

    // Ordinary Entity.move owns collision and block callbacks; the flight leaves out gravity and ground travel.
    static void step(Mob mob, Vec3 delta) {
        var swept = mob.getBoundingBox().expandTowards(delta);
        var level = (ServerLevel) mob.level();
        if (swept.minY < level.getMinY() || swept.maxY > level.getMinY() + level.getHeight() || !level.getWorldBorder().isWithinBounds(swept)
            || !level.hasChunksAt(BlockPos.containing(swept.minX, swept.minY, swept.minZ), BlockPos.containing(swept.maxX, swept.maxY, swept.maxZ)))
            throw new IllegalStateException("flight_boundary: the way leaves the loaded world");
        mob.setJumping(false);
        mob.setDeltaMovement(Vec3.ZERO);
        mob.move(MoverType.SELF, delta);
        mob.fallDistance = 0;
    }

    static void face(Mob mob, Vec3 target) {
        var delta = target.subtract(mob.getEyePosition());
        float yaw = (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90);
        float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, Math.sqrt(delta.x * delta.x + delta.z * delta.z)));
        mob.setYRot(yaw); mob.setYHeadRot(yaw); mob.setYBodyRot(yaw); mob.setXRot(pitch);
    }

    private static String unreachable(FlightRoute.Plan plan, Vec3 to, boolean unseen) {
        var where = String.format(Locale.ROOT, "%.1f,%.1f,%.1f", to.x, to.y, to.z);
        // Any more would tell what is in ground it hasn't seen.
        if (unseen) return "unreachable: no way with room for you to " + where + " was found";
        var closest = String.format(Locale.ROOT, "The closest point reached is %.1f,%.1f,%.1f, %.1f blocks away",
            plan.end().x, plan.end().y, plan.end().z, plan.end().distanceTo(to));
        return switch (plan.failure()) {
            case NO_ROOM -> "unreachable: there is no room for you at " + where + ". Pick a point in open air";
            case NO_SPOT -> "unreachable: nowhere near " + where + " with room for you has it in reach and in view. Clear a way to it, or dig away what covers it";
            case NO_WAY -> "unreachable: there is no way through with room for you to " + where + ". " + closest + ". Clear a way, or open a door in the way, since flying doesn't open doors";
            case GAVE_UP -> "unreachable: the way to " + where + " is too roundabout to find in one go. " + closest
                + ". Fly part of the way first, out through the nearest opening";
        };
    }
}
