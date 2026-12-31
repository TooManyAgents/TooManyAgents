package toomanyagents;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

/** Random names and mobs for new agents when none is chosen. */
public final class StarterAgents {
    private StarterAgents() {}

    public static final List<String> NAMES = List.of(
        "Amy", "Anna", "Ash", "Bart", "Bjork", "Boris", "Dale", "Doug", "Enzo", "Garth",
        "Gary", "Grimes", "Ham", "Heathcliff", "Holly", "Ivy", "Jess", "Kale", "Leonard", "Liz",
        "Ludwig", "Lyle", "Margot", "Michael", "Naomi", "Nelson", "Norm", "Rick", "Salem", "Sophie",
        "Soren", "Spud", "Thom", "Turbo", "Wade", "Wallace", "Walter", "Wayne", "Yorke", "Zoey");

    /** Picked from by default. */
    public static final List<String> DEFAULT_MOBS = List.of(
        "too_many_agents:claude", "too_many_agents:codex", "too_many_agents:clawd",
        "too_many_agents:clanker", "too_many_agents:clinker", "too_many_agents:wisp", "too_many_agents:elder_wisp",
        "minecraft:fox", "minecraft:cat", "minecraft:axolotl", "minecraft:allay");

    // These work as well, but aren't picked at random unless added.
    private static final List<String> MORE_MOBS = List.of(
        "minecraft:villager", "minecraft:wolf", "minecraft:ocelot", "minecraft:pig", "minecraft:cow", "minecraft:sheep",
        "minecraft:goat", "minecraft:llama", "minecraft:chicken", "minecraft:rabbit", "minecraft:frog",
        "minecraft:armadillo", "minecraft:bee", "minecraft:parrot",
        //? if >=1.21.9
        "minecraft:copper_golem",
        "minecraft:mooshroom", "minecraft:trader_llama", "minecraft:wandering_trader",
        "minecraft:piglin", "minecraft:zombie", "minecraft:skeleton",
        "minecraft:husk", "minecraft:drowned", "minecraft:zombie_villager", "minecraft:stray", "minecraft:bogged",
        //? if >=1.21.11
        "minecraft:parched",
        "minecraft:piglin_brute", "minecraft:zombified_piglin", "minecraft:witch",
        "minecraft:pillager", "minecraft:vindicator", "minecraft:evoker", "minecraft:illusioner", "minecraft:breeze",
        "minecraft:creeper", "minecraft:cave_spider");

    /** Every mob that works well, the default ones first. */
    public static final List<String> GOOD_MOBS = Stream.concat(DEFAULT_MOBS.stream(), MORE_MOBS.stream()).toList();

    /** A mob's place in a list: the default mobs, then the others that work well, then the quirky rest. */
    public static int rank(String mob) {
        int at = GOOD_MOBS.indexOf(mob);
        return at >= 0 ? at : Integer.MAX_VALUE;
    }

    /** Any mob we haven't found to work well: too big for doors, hurt by weather, bound to water, or another mod's. */
    public static boolean quirky(String mob) { return rank(mob) == Integer.MAX_VALUE; }

    /** Another mod's mob: neither the game's own nor ours. */
    public static boolean modded(String mob) { return !mob.isBlank() && !mob.startsWith("minecraft:") && !mob.startsWith("too_many_agents:"); }

    /** One of these names, or the built-in ones when there are none, not already in use when one remains. */
    public static String name(List<String> names, Set<String> taken) {
        if (names.isEmpty()) names = NAMES;
        var free = names.stream().filter(name -> !taken.contains(name)).toList();
        var choices = free.isEmpty() ? names : free;
        return choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
    }

    /** One of these mobs, or any that works well when there are none. */
    public static String mob(List<String> choices) {
        if (choices.isEmpty()) choices = GOOD_MOBS;
        return choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
    }

    /** A provider's own mobs, or those of ours that belong to no provider. */
    public static List<String> mobs(String providerId) {
        if (providerId.startsWith("claude")) return List.of("too_many_agents:clawd", "too_many_agents:claude");
        if (providerId.startsWith("codex")) return List.of("too_many_agents:codex");
        return switch (providerId) {
            case "acp-cursor" -> List.of("minecraft:parrot");
            case "acp-grok" -> List.of("minecraft:fox");
            case "acp-hermes-agent" -> List.of("minecraft:allay");
            case "pi" -> List.of("minecraft:pig");
            case "acp-opencode" -> List.of("minecraft:armadillo");
            case "acp-omp" -> List.of("minecraft:axolotl");
            case "acp-muse-code" -> List.of("minecraft:llama");
            default -> List.of("too_many_agents:clanker", "too_many_agents:clinker", "too_many_agents:wisp", "too_many_agents:elder_wisp");
        };
    }
}
