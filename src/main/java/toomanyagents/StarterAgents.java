package toomanyagents;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/** Random names and bodies for new agents when none is chosen. */
public final class StarterAgents {
    private StarterAgents() {}

    public static final List<String> NAMES = List.of(
        "Amy", "Anna", "Ash", "Bart", "Bjork", "Boris", "Dale", "Doug", "Enzo", "Garth",
        "Gary", "Grimes", "Ham", "Heathcliff", "Holly", "Ivy", "Jess", "Kale", "Kanye", "Leonard",
        "Liz", "Ludwig", "Lyle", "Margot", "Michael", "Naomi", "Nelson", "Norm", "Rick", "Salem",
        "Sophie", "Soren", "Spud", "Thom", "Turbo", "Wade", "Walter", "Wayne", "Yorke", "Zoey");

    // Picked from by default: our own bodies, the plainest humanoids, and animals small enough for a door.
    public static final List<String> BODIES = List.of(
        "too_many_agents:claude", "too_many_agents:haiku", "too_many_agents:codex", "too_many_agents:clawd",
        "minecraft:villager", "minecraft:piglin", "minecraft:zombie", "minecraft:skeleton",
        "minecraft:fox", "minecraft:wolf", "minecraft:cat", "minecraft:ocelot", "minecraft:pig", "minecraft:cow",
        "minecraft:sheep", "minecraft:goat", "minecraft:llama", "minecraft:chicken", "minecraft:rabbit", "minecraft:frog",
        "minecraft:armadillo", "minecraft:axolotl", "minecraft:allay", "minecraft:bee", "minecraft:parrot");

    // These work as well, but are only picked when chosen.
    private static final List<String> MORE_BODIES = List.of(
        "minecraft:husk", "minecraft:drowned", "minecraft:zombie_villager", "minecraft:stray", "minecraft:bogged",
        "minecraft:piglin_brute", "minecraft:zombified_piglin", "minecraft:wandering_trader", "minecraft:witch",
        "minecraft:pillager", "minecraft:vindicator", "minecraft:evoker", "minecraft:illusioner", "minecraft:breeze",
        "minecraft:mooshroom", "minecraft:trader_llama", "minecraft:creeper", "minecraft:cave_spider");

    /** A body's place in a list: the defaults, then the others that work well, then the quirky rest. */
    public static int rank(String body) {
        int at = BODIES.indexOf(body);
        if (at >= 0) return at;
        at = MORE_BODIES.indexOf(body);
        return at >= 0 ? BODIES.size() + at : Integer.MAX_VALUE;
    }

    /** Any body we haven't found to work well: too big for doors, hurt by weather, bound to water, or another mod's. */
    public static boolean quirky(String body) { return rank(body) == Integer.MAX_VALUE; }

    /** One of these names not already in use, when one remains. */
    public static String name(List<String> names, Set<String> taken) {
        var free = names.stream().filter(name -> !taken.contains(name)).toList();
        var choices = free.isEmpty() ? names : free;
        return choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
    }

    public static String body() { return BODIES.get(ThreadLocalRandom.current().nextInt(BODIES.size())); }

    /** One of these bodies, or a friendly one when there are none. */
    public static String body(List<String> choices) {
        return choices.isEmpty() ? body() : choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
    }

    /** A provider's own bodies; one we don't know gets one friendly mob, the same each time. */
    public static List<String> bodies(String providerId) {
        if (providerId.startsWith("claude")) return List.of("too_many_agents:clawd", "too_many_agents:claude", "too_many_agents:haiku");
        if (providerId.startsWith("codex")) return List.of("too_many_agents:codex");
        return List.of(switch (providerId) {
            case "acp-cursor" -> "minecraft:parrot";
            case "acp-grok" -> "minecraft:fox";
            case "acp-hermes-agent" -> "minecraft:allay";
            case "pi" -> "minecraft:pig";
            case "acp-opencode" -> "minecraft:armadillo";
            case "acp-omp" -> "minecraft:axolotl";
            default -> {
                var animals = BODIES.stream().filter(body -> body.startsWith("minecraft:")).toList();
                yield animals.get(Math.floorMod(providerId.hashCode(), animals.size()));
            }
        });
    }
}
