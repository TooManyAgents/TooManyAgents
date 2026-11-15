package toomanyagents;

/** The worlds a development launch may open; never a user's existing world. See DevelopmentClient. */
final class DevelopmentWorld {
    static final boolean ENABLED = Boolean.getBoolean("too_many_agents.devWorld");
    static final String NAME = "too-many-agents-development";
    static final String OTHER_NAME = "too-many-agents-development-other";
    /** Normal terrain from a chosen seed, without structures, for tools/eval. */
    static final String EVAL_NAME = "too-many-agents-eval";
    /** An ordinary survival world: normal terrain with structures, Normal difficulty, cheats on for whoever watches. */
    static final String SURVIVAL_NAME = "too-many-agents-survival";
    static boolean guarded(String name) {
        return NAME.equals(name) || OTHER_NAME.equals(name) || EVAL_NAME.equals(name) || SURVIVAL_NAME.equals(name);
    }
}
