package toomanyagents;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/** Random names and mobs for new agents when none is chosen. */
public final class StarterAgents {
    private StarterAgents() {}

    public static final List<String> NAMES = List.of(
        "Amy", "Anna", "Ash", "Bart", "Bjork", "Boris", "Dale", "Doug", "Enzo", "Garth",
        "Gary", "Grimes", "Ham", "Heathcliff", "Holly", "Ivy", "Jess", "Kale", "Kanye", "Leonard",
        "Liz", "Ludwig", "Lyle", "Margot", "Michael", "Naomi", "Nelson", "Norm", "Rick", "Salem",
        "Sophie", "Soren", "Spud", "Thom", "Turbo", "Wade", "Walter", "Wayne", "Yorke", "Zoey");

    // Picked from by default: our own mobs, the plainest humanoids, and animals small enough for a door.
    public static final List<String> MOBS = List.of(
        "too_many_agents:claude", "too_many_agents:small_claude", "too_many_agents:codex", "too_many_agents:clawd",
        "minecraft:villager", "minecraft:piglin", "minecraft:zombie", "minecraft:skeleton",
        "minecraft:fox", "minecraft:wolf", "minecraft:cat", "minecraft:ocelot", "minecraft:pig", "minecraft:cow",
        "minecraft:sheep", "minecraft:goat", "minecraft:llama", "minecraft:chicken", "minecraft:rabbit", "minecraft:frog",
        "minecraft:armadillo", "minecraft:axolotl", "minecraft:allay", "minecraft:bee", "minecraft:parrot");

    // These work as well, but are only picked when chosen.
    private static final List<String> MORE_MOBS = List.of(
        "minecraft:husk", "minecraft:drowned", "minecraft:zombie_villager", "minecraft:stray", "minecraft:bogged",
        //? if >=1.21.11
        "minecraft:parched",
        "minecraft:piglin_brute", "minecraft:zombified_piglin", "minecraft:wandering_trader", "minecraft:witch",
        "minecraft:pillager", "minecraft:vindicator", "minecraft:evoker", "minecraft:illusioner", "minecraft:breeze",
        //? if >=1.21.9
        "minecraft:copper_golem",
        "minecraft:mooshroom", "minecraft:trader_llama", "minecraft:creeper", "minecraft:cave_spider");

    /** A mob's place in a list: the defaults, then the others that work well, then the quirky rest. */
    public static int rank(String mob) {
        int at = MOBS.indexOf(mob);
        if (at >= 0) return at;
        at = MORE_MOBS.indexOf(mob);
        return at >= 0 ? MOBS.size() + at : Integer.MAX_VALUE;
    }

    /** Any mob we haven't found to work well: too big for doors, hurt by weather, bound to water, or another mod's. */
    public static boolean quirky(String mob) { return rank(mob) == Integer.MAX_VALUE; }

    /** One of these names, or the built-in ones when there are none, not already in use when one remains. */
    public static String name(List<String> names, Set<String> taken) {
        if (names.isEmpty()) names = NAMES;
        var free = names.stream().filter(name -> !taken.contains(name)).toList();
        var choices = free.isEmpty() ? names : free;
        return choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
    }

    public static String mob() { return MOBS.get(ThreadLocalRandom.current().nextInt(MOBS.size())); }

    /** One of these mobs, or a friendly one when there are none. */
    public static String mob(List<String> choices) {
        return choices.isEmpty() ? mob() : choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
    }

    /** A provider's own mobs; one we don't know gets one friendly mob, the same each time. */
    public static List<String> mobs(String providerId) {
        if (providerId.startsWith("claude")) return List.of("too_many_agents:clawd", "too_many_agents:claude", "too_many_agents:small_claude");
        if (providerId.startsWith("codex")) return List.of("too_many_agents:codex");
        return List.of(switch (providerId) {
            case "acp-cursor" -> "minecraft:parrot";
            case "acp-grok" -> "minecraft:fox";
            case "acp-hermes-agent" -> "minecraft:allay";
            case "pi" -> "minecraft:pig";
            case "acp-opencode" -> "minecraft:armadillo";
            case "acp-omp" -> "minecraft:axolotl";
            default -> {
                var animals = MOBS.stream().filter(mob -> mob.startsWith("minecraft:")).toList();
                yield animals.get(Math.floorMod(providerId.hashCode(), animals.size()));
            }
        });
    }
}
