package toomanyagents;

import com.google.gson.JsonObject;
import java.util.List;
import net.minecraft.world.level.GameType;

/** Minecraft settings saved separately from BB execution and conversation settings. */
public final class BodySettings {
    public static JsonObject copy(JsonObject settings) {
        var result = new JsonObject();
        if (settings == null) return result;
        for (String key : List.of("name", "mob", "mode", "behavior", "reflex", "swim", "behaviors", "idleScript", "keepGoing"))
            if (settings.has(key)) result.add(key, settings.get(key).deepCopy());
        return result;
    }

    /** Keep the two kinds of agent settings separate; access itself is never saved here. */
    public static void forProject(JsonObject settings, boolean world) {
        if (world) settings.remove("behaviors");
        else { settings.remove("mode"); settings.remove("behavior"); settings.remove("reflex"); settings.remove("swim"); settings.remove("idleScript"); settings.remove("keepGoing"); }
    }

    public static final List<String> WORLD_BEHAVIORS = List.of("stand", "wander", "follow");

    public static String behavior(String value) {
        if (!WORLD_BEHAVIORS.contains(value)) throw new IllegalArgumentException("Invalid world behavior: " + value);
        return value;
    }

    /** The attacked reflex, saved as reflex: what a mortal world body does about a creature after it while no script drives it. */
    public static final List<String> REFLEXES = List.of("flee", "fight", "none");
    /** The swim reflex: whether it swims up in deep water while no script drives it. */
    public static final List<String> SWIM = List.of("on", "off");
    /** Both reflexes while its player has reflexes off: it doesn't react, swim up or have a working script stopped by itself. Never saved. */
    public static final String REFLEXES_OFF = "off";

    /** A world agent's idle script: a .js file in its working folder, or "" for none. */
    public static String idleScript(String value) {
        if (!value.isEmpty() && (!value.endsWith(".js") || value.length() > 200 || value.startsWith("/") || value.contains("..")))
            throw new IllegalArgumentException("An idle script is a .js file in your working folder: " + value);
        return value;
    }

    /** Ordered by what each allows; an agent cannot give another more than its own. */
    public enum Mode {
        // Vanilla Adventure: holds, eats and fights, but places and breaks only what a block's can_place_on and can_break allow.
        ADVENTURE("adventure", "Adventure", false, false, true),
        SURVIVAL("survival", "Survival", false, false, true),
        SURVIVAL_INVULNERABLE("survival_invulnerable", "Survival (invulnerable)", false, false, false),
        CREATIVE("creative", "Creative", true, false, false),
        CREATIVE_COMMANDS("creative_commands", "Creative + commands", true, true, false),
        // Creative + commands, and it may change the game itself by installing datapacks into the world.
        GAMEMASTER("gamemaster", "Gamemaster", true, true, false, true);

        public final String id, label;
        public final boolean creative, commands;
        /** Mortal bodies take damage and get hungry, as players do. */
        public final boolean mortal;
        /** May change the game itself: datapacks installed into the open world. */
        public final boolean game;

        Mode(String id, String label, boolean creative, boolean commands, boolean mortal) {
            this(id, label, creative, commands, mortal, false);
        }

        Mode(String id, String label, boolean creative, boolean commands, boolean mortal, boolean game) {
            this.id = id; this.label = label; this.creative = creative; this.commands = commands; this.mortal = mortal; this.game = game;
        }

        /** Whether this is more than cap allows; a null cap is not yet known and limits nothing. */
        public boolean above(Mode cap) { return cap != null && ordinal() > cap.ordinal(); }

        /** This mode, lowered to cap. */
        public Mode atMost(Mode cap) { return above(cap) ? cap : this; }

        /** The player game mode this acts as. */
        public GameType gameType() { return creative ? GameType.CREATIVE : this == ADVENTURE ? GameType.ADVENTURE : GameType.SURVIVAL; }
    }

    /**
     * The most an owner's agents get: no more than the owner's own game mode, unless the owner is an operator. An
     * operator's agents can have any mode, but Gamemaster only if the operator is host: the player whose own game runs this world.
     */
    public static Mode cap(GameType own, GameType before, boolean operator, boolean host) {
        if (operator) return host ? Mode.GAMEMASTER : Mode.CREATIVE_COMMANDS;
        // Spectating passes, after a death or a look around: agents keep what their player had before it.
        if (own == GameType.SPECTATOR && before != null) own = before;
        return switch (own) {
            case ADVENTURE, SPECTATOR -> Mode.ADVENTURE;
            case SURVIVAL -> Mode.SURVIVAL;
            case CREATIVE -> Mode.CREATIVE;
        };
    }

    /** Why a game mode is greyed out: it's above cap, the player's own game mode. */
    public static String aboveOwnMode(Mode cap) {
        return "Higher than your own game mode" + (cap == null ? "" : " (" + cap.label + ")") + ". Operators can choose any.";
    }

    /** The modes a picker offers: those above cap greyed out, but Gamemaster, the host's alone, only to whoever may choose it. */
    public static List<Mode> pickable(Mode cap) {
        return java.util.Arrays.stream(Mode.values()).filter(mode -> !mode.game || cap != null && !mode.above(cap)).toList();
    }

    /** Why a mode above cap is refused, naming the highest allowed. */
    public static String aboveCap(Mode cap) {
        // Only Gamemaster is above an operator's cap.
        if (cap == Mode.CREATIVE_COMMANDS)
            return "Only the player whose own game runs this world can make an agent " + Mode.GAMEMASTER.label + ".";
        return "An agent can have at most " + cap.label + " here: no higher than its player's own game mode, unless they're an operator.";
    }

    /** A record's game mode; project agents have none and act in Survival. */
    public static Mode mode(JsonObject settings) {
        return settings.has("mode") ? mode(settings.get("mode").getAsString()) : Mode.SURVIVAL;
    }

    public static Mode mode(String id) {
        for (var mode : Mode.values()) if (mode.id.equals(id)) return mode;
        throw new IllegalArgumentException("invalid_agent_mode: " + id);
    }

    /** The mode a player starts with in this world: its game mode, and commands if it allows cheats. Never Gamemaster. */
    public static Mode forWorld(net.minecraft.server.MinecraftServer server) {
        if (server == null) return Mode.SURVIVAL;
        return switch (server.getDefaultGameType()) {
            case ADVENTURE, SPECTATOR -> Mode.ADVENTURE;
            case SURVIVAL -> Mode.SURVIVAL;
            case CREATIVE -> server.getWorldData().isAllowCommands() ? Mode.CREATIVE_COMMANDS : Mode.CREATIVE;
        };
    }

    private BodySettings() {}
}
