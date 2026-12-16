package toomanyagents;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.Vec3;

/** A body's ambient behavior while it has no physical action. Server thread only. */
final class AmbientBehavior {
    private final Mob mob;
    private String running = "";
    private int lastTick = -2, wait, walking, returning;
    private Vec3 home;
    private LivingEntity threat;
    private int looked, replan;
    boolean failed;
    // A flyer following its player: the flight under way, and how long it waits after finding no way.
    private final Flight flight;
    private int flightRest;

    AmbientBehavior(Mob mob) { this.mob = mob; this.flight = new Flight(mob); }

    /** Run one tick of the behavior; it restarts whenever it was interrupted or changed. */
    void tick(BodyBox box, JsonElement behavior, ServerPlayer player) {
        var settings = behavior != null && behavior.isJsonObject() ? behavior.getAsJsonObject() : new JsonObject();
        String type = settings.has("type") ? settings.get("type").getAsString() : "stand";
        int now = mob.level().getServer().getTickCount();
        if (now != lastTick + 1 || !settings.toString().equals(running)) {
            GameAccess.stopFollowingMotion(mob);
            flight.reset();
            if (!settings.toString().equals(running)) home = mob.position();
            running = settings.toString();
            wait = 20 + mob.getRandom().nextInt(40);
            if (type.equals("jump")) wait = Math.round(wait / 1.5f);
            walking = 0;
        }
        lastTick = now;
        if (type.equals("follow")) {
            if (Gait.flies(mob)) flyAfter(player);
            else GameAccess.follow(mob, player);
            return;
        }
        // A one-block box has nowhere to wander, so the body stands.
        if (type.equals("wander") && (box == null || box.min().getX() != box.max().getX() || box.min().getZ() != box.max().getZ())) wander(box);
        else {
            GameAccess.rest(mob);
            // Motion stopped when the behavior started; what remains are pushes, so others can nudge it aside.
            var target = type.equals("look") && player != null && player.level() == mob.level() ? player.getEyePosition() : null;
            if (target != null) mob.getLookControl().setLookAt(target.x, target.y, target.z, 10, 40);
            mob.getLookControl().tick();
            if (type.equals("jump") && mob.onGround() && --wait <= 0) {
                mob.jumpFromGround();
                wait = Math.round((40 + mob.getRandom().nextInt(60)) / 1.5f);
            }
            if (type.equals("spin")) {
                float next = mob.getYRot() + 9;
                float yaw = net.minecraft.util.Mth.wrapDegrees(next);
                // Keep the previous angles in the same revolution for render interpolation.
                float wrap = yaw - next;
                mob.yRotO += wrap;
                mob.yHeadRotO += wrap;
                mob.yBodyRotO += wrap;
                mob.setYRot(yaw);
                mob.setYHeadRot(yaw);
                mob.setYBodyRot(yaw);
            }
        }
        GameAccess.travelFollowingBody(mob, box);
    }

    /**
     * A mortal body no script is driving, or whose script only waits (closeOnly), looks after itself: it runs from a creature that is after it, or fights it.
     * A body that flees but has nowhere to run fights back, and one that fights runs once under a third of its health.
     * True while the reflex has the body.
     */
    boolean react(String reflex, AgentHands hands, boolean closeOnly) {
        if (reflex.equals("none") || reflex.equals(BodySettings.REFLEXES_OFF) || mob.isPassenger() || mob.isSleeping()) return false;
        if (stepOutOfFire()) { GameAccess.travelFollowingBody(mob, null); return true; }
        if (--looked <= 0) { looked = 5; threat = threat(); }
        if (threat == null || !threat.isAlive() || threat.distanceToSqr(mob) > 24 * 24) { threat = null; return stopReacting(); }
        // A waiting script is left where it is until the creature is on top of it or has hurt it, and given its body back
        // once clear of it, rather than run on from everything that notices it.
        if (closeOnly && threat.distanceToSqr(mob) > (reacting ? 10 * 10 : 6 * 6) && mob.tickCount - mob.getLastHurtByMobTimestamp() > 100) return stopReacting();
        if (!reacting) {
            reacting = true;
            // A chase that breaks off and starts again is still the one its report is waiting on.
            if (calmSince < 0) { from = mob.blockPosition(); hurt = mob.getHealth(); foe = threat.getName().getString().toLowerCase(java.util.Locale.ROOT); fled = fought = armed = false; }
        }
        // The behavior starts over once the threat is gone.
        lastTick = -2;
        boolean flees = reflex.equals("flee") || mob.getHealth() < mob.getMaxHealth() / 3;
        if (flees && runFrom(threat)) fled = true;
        else { if (!armed) armed = draw(hands); fought = true; fight(threat, hands); }
        GameAccess.travelFollowingBody(mob, null);
        return true;
    }

    // Whether the body was last kept jumping to hold its head above deep water (GameAccess).
    boolean swamUp;
    private int buried;
    /** Buried by falling gravel or sand, a body clears the block at its head as a player would, in the half second that takes by hand. */
    void unbury() {
        var head = BlockPos.containing(mob.getEyePosition());
        if (!mob.isInWall() || !(mob.level().getBlockState(head).getBlock() instanceof net.minecraft.world.level.block.FallingBlock)) { buried = 0; return; }
        if (++buried < 12) return;
        buried = 0;
        mob.level().destroyBlock(head, true, mob);
    }

    private boolean reacting, fled, fought, armed;
    private BlockPos from;
    private float hurt;
    private String foe;
    // The tick the reflex last let go, while what it did waits to be told; -1 with nothing to tell.
    private int calmSince = -1;
    private boolean stopReacting() {
        if (!reacting) return false;
        reacting = false;
        mob.getNavigation().stop();
        GameAccess.stopFollowingMotion(mob);
        calmSince = mob.tickCount;
        return false;
    }

    /**
     * What the reflex did, or what the body ate by itself, for the body's agent to be told once: it would otherwise find
     * itself elsewhere, hurt or short of food, with no idea why. A reflex is told once the creature has left it alone for
     * two seconds, so a long chase is one report however often it broke off.
     */
    String takeReport() {
        if (ate != null) {
            var told = "Between your scripts your character ate 1 " + ate + " from your inventory by itself, because it was " + (hungry ? "too hungry to heal." : "hungry and hurt.");
            ate = null;
            return told;
        }
        if (calmSince < 0 || reacting || mob.tickCount - calmSince < 40) return null;
        calmSince = -1;
        var at = mob.blockPosition();
        return String.format("Your reflex acted: a %s came after you, and your character %s. Your character was at %d,%d,%d and is now at %d,%d,%d, health %.0f of %.0f (was %.0f).",
            foe, fled && fought ? "ran, then fought back" : fought ? "fought it" : "ran from it",
            from.getX(), from.getY(), from.getZ(), at.getX(), at.getY(), at.getZ(), mob.getHealth(), mob.getMaxHealth(), hurt);
    }

    /** Takes the hardest-hitting thing it carries in hand, as digging takes the best tool. */
    private boolean draw(AgentHands hands) {
        int best = -1;
        double most = damage(hands.getMainHandItem());
        for (int slot = 0; slot < 36; slot++) {
            double hits = damage(hands.getInventory().getItem(slot));
            if (hits > most) { most = hits; best = slot; }
        }
        // Busy hands keep what they hold, and try again.
        try { if (best >= 0) hands.equip(best, "mainhand"); return true; } catch (RuntimeException busy) { return false; }
    }

    private static double damage(net.minecraft.world.item.ItemStack stack) {
        double[] sum = {0};
        stack.forEachModifier(net.minecraft.world.entity.EquipmentSlot.MAINHAND, (attribute, modifier) -> {
            if (attribute.is(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)) sum[0] += modifier.amount();
        });
        return sum[0];
    }

    private boolean eating, hungry;
    private int swapped = -1;
    // What it is eating, and what it ate, for its agent to be told once: it may have been keeping that food.
    private String meal, ate;
    /**
     * Keeps itself fed while nothing else has its hands: too hungry to heal, or hungry and hurt, it eats the most
     * filling plain food it carries, then takes back what it held. True while eating.
     */
    boolean eat(AgentHands hands) {
        try {
            if (eating) {
                if (hands.consumptionStatus().equals("using")) return true;
                stopEating(hands);
                return false;
            }
            int food = hands.getFoodData().getFoodLevel();
            if (food > 14 && !(food < 18 && mob.getHealth() < mob.getMaxHealth())) return false;
            int best = -1, most = 0;
            for (int slot = 0; slot < 36; slot++) {
                var item = hands.getInventory().getItem(slot);
                var properties = /*? if >=26.3 {*/ item.get(net.minecraft.core.component.DataComponents.FOOD) /*?} else {*/ /*item.getFoodProperties(hands)*//*?}*/;
                // Nothing that poisons or sickens.
                //? if >=26.3 {
                var consumable = item.get(net.minecraft.core.component.DataComponents.CONSUMABLE);
                boolean effects = consumable != null && consumable.onConsumeEffects().stream()
                    .anyMatch(effect -> effect instanceof net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect);
                //?} else
                //boolean effects = properties != null && !properties.effects().isEmpty();
                if (properties == null || effects || properties.nutrition() <= most) continue;
                most = properties.nutrition();
                best = slot;
            }
            if (best < 0) return false;
            hungry = food <= 14;
            meal = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(hands.getInventory().getItem(best).getItem()).getPath();
            if (best != Compat.selectedSlot(hands.getInventory())) { hands.equip(best, "mainhand"); swapped = best; }
            hands.beginConsume();
            return eating = true;
        } catch (RuntimeException busy) { eating = false; return false; }
    }

    /** Hands a script the body's hands back: a meal under way is dropped, and what was held returns to hand. */
    void stopEating(AgentHands hands) {
        if (!eating && swapped < 0) return;
        try {
            if (eating && hands.consumptionStatus().equals("completed")) ate = meal;
            if (eating && hands.consumptionStatus().equals("using")) hands.cancelUse();
            if (swapped >= 0) hands.equip(swapped, "mainhand");
        } catch (RuntimeException busy) { }
        eating = false;
        swapped = -1;
    }

    /** The nearest creature within 16 blocks that targets this body, or hurt it in the last five seconds. Never a player or an agent. */
    private LivingEntity threat() {
        LivingEntity nearest = null;
        var hunters = mob.level().getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(16), other -> other.isAlive() && other.getTarget() == mob);
        for (var hunter : hunters) if (nearest == null || hunter.distanceToSqr(mob) < nearest.distanceToSqr(mob)) nearest = hunter;
        if (nearest != null) return nearest;
        return mob.getLastHurtByMob() instanceof Mob attacker && attacker.isAlive() && mob.tickCount - mob.getLastHurtByMobTimestamp() < 100
            && attacker.distanceToSqr(mob) < 16 * 16 && !attacker.getPersistentData().contains("too_many_agents_agent") ? attacker : null;
    }

    /** Standing in fire, it steps out to the nearest ground that isn't burning before anything else, as a player would. */
    private boolean stepOutOfFire() {
        if (!mob.level().getBlockStatesIfLoaded(mob.getBoundingBox().deflate(1e-3)).anyMatch(WalkNodeEvaluator::isBurningBlock)) return false;
        var at = mob.blockPosition();
        BlockPos out = null;
        boolean safe = false;
        for (var cell : BlockPos.betweenClosed(at.offset(-2, -1, -2), at.offset(2, 1, 2))) {
            var type = WalkNodeEvaluator.getPathTypeStatic(mob, cell);
            boolean walkable = type == PathType.WALKABLE;
            if (!walkable && type != PathType.FIRE_IN_NEIGHBOR) continue;
            // Ground clear of fire beats ground beside it, and nearer beats farther.
            if (out == null || walkable && !safe || walkable == safe && cell.distSqr(at) < out.distSqr(at)) { out = cell.immutable(); safe = walkable; }
        }
        if (out == null) return false;
        var navigation = mob.getNavigation();
        if (navigation.isDone() || !out.equals(navigation.getTargetPos())) navigation.moveTo(out.getX() + 0.5, out.getY(), out.getZ() + 0.5, 1.0);
        GameAccess.steer(mob, Gait.SPRINT);
        return true;
    }

    /** Sprints to somewhere farther from the threat, planning again as both move. False when there is nowhere to run. */
    private boolean runFrom(LivingEntity threat) {
        var navigation = mob.getNavigation();
        if (--replan <= 0 || navigation.isDone()) {
            replan = 10;
            var away = mob.position().subtract(threat.position()).multiply(1, 0, 1);
            away = away.lengthSqr() < 1e-4 ? new Vec3(1, 0, 0) : away.normalize();
            double from = Math.sqrt(threat.distanceToSqr(mob));
            for (int turn : new int[] {0, 45, -45, 90, -90}) {
                var spot = standNear(BlockPos.containing(mob.position().add(away.yRot((float) Math.toRadians(turn)).scale(12))));
                var path = spot == null ? null : navigation.createPath(spot, 1);
                var end = path == null ? null : path.getEndNode();
                // A route that stops short still helps, as long as it ends farther from the threat than here.
                if (end != null && Math.sqrt(threat.distanceToSqr(end.x + 0.5, end.y, end.z + 0.5)) > from + 3 && navigation.moveTo(path, 1.0)) break;
            }
            if (navigation.isDone()) return false;
        }
        GameAccess.steer(mob, Gait.SPRINT);
        return true;
    }

    /** Closes with the threat and hits it as often as the held item allows. */
    private void fight(LivingEntity threat, AgentHands hands) {
        mob.getLookControl().setLookAt(threat, 30, 30);
        if (hands.canReach(threat)) {
            GameAccess.stopFollowingMotion(mob);
            mob.getLookControl().tick();
            // Busy hands, as while eating, simply don't swing this tick.
            try { if (hands.attackTarget(threat, false).get("damaged").getAsBoolean()) Compat.swing(mob, net.minecraft.world.InteractionHand.MAIN_HAND); }
            catch (RuntimeException busy) { }
            return;
        }
        if (--replan <= 0 || mob.getNavigation().isDone()) { replan = 10; mob.getNavigation().moveTo(threat, 1.0); }
        GameAccess.steer(mob, Gait.travel(mob));
    }

    /** Somewhere to stand at or near a column: its highest walkable cell within six blocks of the body's height. */
    private BlockPos standNear(BlockPos column) {
        if (!mob.level().hasChunkAt(column)) return null;
        for (int y = mob.blockPosition().getY() + 6; y >= mob.blockPosition().getY() - 6; y--) {
            var pos = new BlockPos(column.getX(), y, column.getZ());
            if (WalkNodeEvaluator.getPathTypeStatic(mob, pos) == PathType.WALKABLE) return Gait.flies(mob) ? pos.above() : pos;
        }
        return null;
    }

    /** Starts over on the next tick, wandering around wherever the body is now. */
    void restart() { running = ""; flight.reset(); }

    /**
     * A flyer follows its player through the air to a little way off at head height, planning again as they move.
     * Far behind, it catches up as pets do.
     */
    private void flyAfter(ServerPlayer owner) {
        if (owner == null || !owner.isAlive() || owner.isSpectator() || owner.level() != mob.level() || mob.isPassenger() || mob.isLeashed()) {
            settle(null);
            return;
        }
        double behind = mob.position().distanceTo(owner.position());
        if (behind >= 32 && mob.tickCount % 10 == 0 && GameAccess.teleportNear(mob, owner.blockPosition())) { flight.reset(); return; }
        // Close enough, or too far to plan a way: it waits where it is.
        if (behind > 64 || flight.target() == null && behind <= 4 || flightRest > 0) {
            if (flightRest > 0) flightRest--;
            settle(owner);
            return;
        }
        var away = mob.position().subtract(owner.position()).multiply(1, 0, 1);
        var goal = owner.position().add(away.lengthSqr() < 1e-4 ? Vec3.ZERO : away.normalize().scale(2.5)).add(0, 1, 0);
        flight.chase(goal, 3);
        var pace = Gait.flight(mob);
        try {
            if (flight.tick(() -> new FlightRoute(mob, goal, pace, FlightRoute.Arrival.NEAR), pace)) flight.reset();
        } catch (IllegalStateException noWay) {
            flight.reset();
            flightRest = 40;
        }
    }

    private void settle(ServerPlayer owner) {
        flight.reset();
        GameAccess.rest(mob);
        if (owner != null) mob.getLookControl().setLookAt(owner, 30, 30);
        mob.getLookControl().tick();
        GameAccess.travelFollowingBody(mob, null);
    }

    /** Walk a displaced body back inside its box, or teleport it if it cannot walk. True while outside. */
    boolean returnInside(BodyBox box) {
        if (box == null || box.holds(mob.position())) {
            if (returning != 0) GameAccess.stopFollowingMotion(mob);
            returning = 0;
            return false;
        }
        lastTick = -2;
        var navigation = mob.getNavigation();
        if (returning < 0) { returning++; GameAccess.travelFollowingBody(mob, box); } // waiting after a failed teleport
        else if (!mob.onGround() && !Gait.flies(mob)) GameAccess.travelFollowingBody(mob, box); // a walker lands first
        else if (returning++ == 0) {
            var path = navigation.createPath(box.clamp(mob.blockPosition()), 1);
            if (path == null || !path.canReach() || !GameAccess.staysInside(path, box) || !navigation.moveTo(path, 1.0)) teleportInside(box);
        } else if (navigation.isDone() || returning > 20 * 30) teleportInside(box); // Allow 30 seconds to walk back.
        else {
            GameAccess.steer(mob, Gait.travel(mob));
            GameAccess.travelFollowingBody(mob, box);
        }
        return true;
    }

    private void teleportInside(BodyBox box) {
        GameAccess.stopFollowingMotion(mob);
        var from = mob.position();
        float yaw = mob.getYRot(), pitch = mob.getXRot();
        try {
            GameAccess.placeNear((ServerLevel) mob.level(), mob, mob.blockPosition(), mob, box);
            mob.setDeltaMovement(Vec3.ZERO);
            mob.fallDistance = 0;
            returning = 0;
        } catch (IllegalStateException noSpace) {
            mob.snapTo(from.x, from.y, from.z, yaw, pitch);
            returning = -200;
        }
    }

    private void wander(BodyBox box) {
        var navigation = mob.getNavigation();
        if (walking > 0) {
            if (navigation.isDone() || --walking == 0) {
                GameAccess.stopFollowingMotion(mob);
                walking = 0;
                wait = 60 + mob.getRandom().nextInt(140);
            } else {
                var path = navigation.getPath();
                if (path != null && !path.isDone() && !mob.level().hasChunkAt(path.getNextNodePos())) { walking = 1; return; }
                GameAccess.steer(mob, Gait.stroll(mob));
            }
            return;
        }
        GameAccess.rest(mob);
        mob.getLookControl().tick();
        if (--wait > 0) return;
        wait = 20;
        var spot = randomSpot(box);
        if (spot == null) return;
        var path = navigation.createPath(spot, 0);
        if (path != null && path.canReach() && GameAccess.staysInside(path, box) && navigation.moveTo(path, 1.0)) walking = 200;
    }

    /** A random spot near the body, inside its box, or near where wandering began: to stand on, or for a flyer just above one. */
    private BlockPos randomSpot(BodyBox box) {
        var random = mob.getRandom();
        var center = box == null ? BlockPos.containing(home) : mob.blockPosition();
        int range = box == null ? 5 : 6;
        int minX = center.getX() - range, maxX = center.getX() + range, minZ = center.getZ() - range, maxZ = center.getZ() + range;
        int top = center.getY() + 3, bottom = center.getY() - 3;
        if (box != null) {
            minX = Math.max(minX, box.min().getX()); maxX = Math.min(maxX, box.max().getX());
            minZ = Math.max(minZ, box.min().getZ()); maxZ = Math.min(maxZ, box.max().getZ());
            top = Math.min(top, box.max().getY() + 1); bottom = Math.max(bottom, box.min().getY());
            if (minX > maxX || minZ > maxZ) return null;
        }
        for (int attempt = 0; attempt < 10; attempt++) {
            int x = random.nextIntBetweenInclusive(minX, maxX), z = random.nextIntBetweenInclusive(minZ, maxZ);
            for (int y = top; y >= bottom; y--) {
                var pos = new BlockPos(x, y, z);
                if (!mob.level().hasChunkAt(pos)) break;
                if (pos.equals(mob.blockPosition())) continue;
                if (WalkNodeEvaluator.getPathTypeStatic(mob, pos) == PathType.WALKABLE)
                    return Gait.flies(mob) ? pos.above(1 + random.nextInt(2)) : pos;
            }
        }
        return null;
    }
}
