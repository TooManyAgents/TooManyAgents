package toomanyagents;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.rabbit.Rabbit;
import toomanyagents.mobs.Wisp;

/** How fast a body moves on land and in the air, in blocks per second. Server thread only. */
final class Gait {
    private Gait() {}

    /** A sprinting player. Only effects and gear move a body faster. */
    static final double SPRINT = 5.6;

    // A walking player's movement speed attribute.
    private static final double PLAYER_WALK = 0.1;

    // A mob's speed is both how fast it may go and how hard it pushes, so its pace goes with the square of it:
    // pace = 20 ticks * speed * speed / (1 - kept), where kept is the share of its motion a mob keeps each tick.
    // A body, having no AI, keeps 2% less than the mob would.
    private static final double GROUND = 0.6 * 0.91, AIR = 0.91, NO_AI = 0.98;

    // A mob's own AI wanders at a share of its base speed. These are the shares that aren't all of it,
    // as each mob's goals have them.
    private static final Map<String, Double> STROLL_SHARE = new HashMap<>();
    static {
        share(2.0, "camel" /*? if >=26.3 {*/, "camel_husk" /*?}*/);
        share(0.8, "cat", "ocelot", "spider", "cave_spider", "creeper");
        share(0.7, "horse", "donkey", "mule", "skeleton_horse", "zombie_horse", "llama", "trader_llama");
        share(0.6, "iron_golem", "piglin", "piglin_brute", "pillager", "vindicator", "evoker", "illusioner", "breeze", "rabbit");
        share(0.5, "villager", "warden");
        share(0.4, "hoglin", "zoglin", "ravager");
        share(0.35, "wandering_trader");
        //? if >=26.3 {
        share(0.3, "creaking");
        //?}
        // These base speeds are for swimming or flying; the shares give a pace on land or in the air to suit the animal.
        share(2.25, "allay");
        share(0.8, "bee");
        share(0.5, "turtle");
        share(0.15, "axolotl", "frog");
    }

    private static void share(double share, String... mobs) {
        for (var mob : mobs) STROLL_SHARE.put("minecraft:" + mob, share);
    }

    private static double strollShare(Mob mob) {
        return STROLL_SHARE.getOrDefault(species(mob), 1.0);
    }

    /** The mob it moves as, by id: itself, but wisps fly as an allay does. */
    private static String species(Mob mob) {
        return mob instanceof Wisp ? "minecraft:allay" : EntityType.getKey(mob.getType()).toString();
    }

    /** Wandering about, as the mob's own AI would. */
    static double stroll(Mob mob) {
        double speed = mob.getAttributeBaseValue(Attributes.MOVEMENT_SPEED) * strollShare(mob);
        return Math.clamp(20 * speed * speed / (1 - GROUND), 0.5, 4);
    }

    /** Going somewhere: midway between its stroll and a sprint, so a slow animal hurries without looking unnatural. */
    static double travel(Mob mob) { return Math.sqrt(stroll(mob) * SPRINT); }

    static boolean flies(Mob mob) { return mob.getNavigation() instanceof FlyingPathNavigation; }

    /**
     * How a flying species flies somewhere. An allay goes as it does fetching an item, a bee as it does chasing,
     * and a parrot, slow in vanilla, at the pace a slow animal hurries at. Up or down is a little slower.
     */
    static FlightRoute.Pace flight(Mob mob) {
        double pace = switch (species(mob)) {
            case "minecraft:allay" -> SPRINT;
            case "minecraft:bee" -> 2.9;
            default -> travel(mob);
        };
        pace = Math.min(pace, SPRINT) * boost(mob);
        return new FlightRoute.Pace(pace / 20, pace * 0.7 / 20, false);
    }

    /** The speed that carries this body at a pace, on the ground or through the air. */
    static float speed(Mob mob, double pace) {
        double kept = (mob.onGround() ? GROUND : AIR) * NO_AI;
        pace = Math.min(pace, SPRINT) * boost(mob);
        // A rabbit stops dead between hops, so it needs more speed to hold a pace over them.
        if (mob instanceof Rabbit) pace /= 0.55;
        return (float) Math.sqrt(pace * (1 - kept) / 20);
    }

    /**
     * How much effects and gear speed the body up or slow it down (Speed, Slowness, Soul Speed...), as they would a
     * player. Sprinting's own boost is left out, since a sprint's pace already has it.
     */
    private static double boost(Mob mob) {
        var speed = mob.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed == null || speed.getBaseValue() <= 0) return 1;
        return speed.getValue() / speed.getBaseValue() / (mob.isSprinting() ? 1.3 : 1);
    }

    /** A mount flat out under a body: as fast as a player rides a horse, donkey or mule, and never slower than a sprint. */
    static double gallop(Mob mount) {
        double ridden = mount instanceof AbstractHorse ? 20 * mount.getAttributeBaseValue(Attributes.MOVEMENT_SPEED) / (1 - GROUND) : 0;
        return Math.max(SPRINT, ridden);
    }

    /** What a mount's own controls are told to carry its rider at a pace. Unlike a body it has AI, so it keeps all of its motion. */
    static double riding(Mob mount, double pace) {
        double base = mount.getAttributeBaseValue(Attributes.MOVEMENT_SPEED);
        if (base <= 0) return 1;
        return Math.sqrt(pace * (1 - GROUND) / 20) / base;
    }

    /**
     * What a mob's own controls are told for a pace, relative to its stroll. They still set its speed in water,
     * and how a rabbit hops: small hops, hops with a rest between, or one after another.
     */
    static double modifier(Mob mob, double pace) { return strollShare(mob) * pace / stroll(mob); }

    /**
     * Make the step a body's controls have just planned go at a pace. Their own speeds slow a turtle, frog,
     * axolotl or cold strider to a crawl on land. Swimming keeps the mob's own speed, but a walking body is never
     * weaker in water than a walking player.
     */
    static void set(Mob mob, double pace) {
        if (mob.zza == 0) return;
        if (mob.isInWater()) {
            if (mob.getNavigation() instanceof GroundPathNavigation) wade(mob);
            return;
        }
        float speed = speed(mob, pace), climb = Math.signum(mob.yya);
        mob.setSpeed(speed);
        mob.setYya(climb * speed);
    }

    // In water a walker pushes with its input times 0.02, raised toward its speed by Depth Strider. A mob's input is
    // its speed, far under a player's 0.98, so a current would hold it still. Its input rises to push as a player does.
    private static void wade(Mob mob) {
        double strider = mob.getAttributeValue(Attributes.WATER_MOVEMENT_EFFICIENCY) * (mob.onGround() ? 1 : 0.5);
        double player = (0.02 + (PLAYER_WALK - 0.02) * strider) * 0.98, push = 0.02 + (mob.getSpeed() - 0.02) * strider;
        mob.setZza((float) Math.min(1, Math.max(mob.zza, player / push)));
    }
}
