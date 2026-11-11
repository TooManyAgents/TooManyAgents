package toomanyagents;

import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.Sensor;
import net.minecraft.world.level.GameRules;

/** Per-world rules for agents' survival, kept with the world's own game rules. */
public final class AgentRules {
    public static final GameRules.Key<GameRules.BooleanValue> KEEP_INVENTORY =
        GameRules.register("agentKeepInventory", GameRules.Category.PLAYER, GameRules.BooleanValue.create(false));
    /** Off: agents respawn next to the player, ignoring beds. On: at their bed or the world spawn, like players. */
    public static final GameRules.Key<GameRules.BooleanValue> RESPAWN_LIKE_PLAYERS =
        GameRules.register("agentRespawnLikePlayers", GameRules.Category.PLAYER, GameRules.BooleanValue.create(false));
    public static final GameRules.Key<GameRules.BooleanValue> HOSTILES_HUNT =
        GameRules.register("hostilesHuntAgents", GameRules.Category.MOBS, GameRules.BooleanValue.create(true));

    /**
     * Whether an entity is an agent's body. On the server, only one this world made counts: its record names the same agent
     * and owner its tags do, so tags put on another mob by a command or a placed spawn egg are ignored.
     */
    public static boolean isAgent(LivingEntity entity) {
        if (!(entity instanceof Mob)) return false;
        var data = entity.getPersistentData();
        String agent = data.getString("too_many_agents_agent");
        if (agent.isBlank()) return false;
        if (!(entity.level() instanceof ServerLevel level)) return true;
        var location = AgentLocations.get(level.getServer()).entries.get(entity.getUUID());
        return location != null && location.agent().equals(agent) && location.owner().equals(data.getString("too_many_agents_owner"));
    }

    /** For brain mobs: the player they'd hunt, or a nearer agent they can see and attack. */
    public static Optional<? extends LivingEntity> hunt(Mob mob, Optional<? extends LivingEntity> player, Predicate<LivingEntity> also) {
        if (!(mob.level() instanceof ServerLevel level) || !level.getGameRules().getBoolean(HOSTILES_HUNT)) return player;
        var agent = mob.getBrain().getMemory(MemoryModuleType.NEAREST_VISIBLE_LIVING_ENTITIES)
            .flatMap(seen -> seen.findClosest(entity -> isAgent(entity) && Sensor.isEntityAttackable(mob, entity) && also.test(entity)));
        if (agent.isEmpty() || player.isPresent() && mob.distanceToSqr(player.get()) <= mob.distanceToSqr(agent.get())) return player;
        return agent;
    }

    /** Registers the rules; call once while the mod loads. */
    static void register() {}

    private AgentRules() {}
}
