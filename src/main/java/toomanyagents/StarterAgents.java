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

    // Small, friendly mobs that read well as companions.
    public static final List<String> BODIES = List.of(
        "minecraft:villager", "minecraft:wandering_trader", "minecraft:fox", "minecraft:cat", "minecraft:wolf",
        "minecraft:pig", "minecraft:cow", "minecraft:sheep", "minecraft:chicken", "minecraft:rabbit",
        "minecraft:panda", "minecraft:llama", "minecraft:goat", "minecraft:frog", "minecraft:axolotl",
        "minecraft:allay", "minecraft:snow_golem", "minecraft:iron_golem", "minecraft:armadillo", "minecraft:turtle");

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
            case "acp-cursor" -> "minecraft:bat";
            case "acp-grok" -> "minecraft:panda";
            case "acp-hermes-agent" -> "minecraft:allay";
            case "pi" -> "minecraft:pig";
            case "acp-opencode" -> "minecraft:armadillo";
            case "acp-omp" -> "minecraft:axolotl";
            default -> BODIES.get(Math.floorMod(providerId.hashCode(), BODIES.size()));
        });
    }
}
