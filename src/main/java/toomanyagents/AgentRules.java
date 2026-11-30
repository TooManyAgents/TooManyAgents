package toomanyagents;

import java.util.Optional;
import java.util.function.IntUnaryOperator;
import java.util.function.Predicate;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.Sensor;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.InteractionResult;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/** Per-world rules for agents, kept with the world's own game rules. */
public final class AgentRules {
    // Each number rule's range. Filled by number() below, so it comes first.
    private static final java.util.Map<GameRules.Key<GameRules.IntegerValue>, IntUnaryOperator> RANGES = new java.util.HashMap<>();
    public static final GameRules.Key<GameRules.BooleanValue> KEEP_INVENTORY =
        GameRules.register("agentKeepInventory", GameRules.Category.PLAYER, GameRules.BooleanValue.create(true));
    /** On: agents respawn at their bed or the world spawn, like players. Off: next to the player, ignoring beds. */
    public static final GameRules.Key<GameRules.BooleanValue> RESPAWN_LIKE_PLAYERS =
        GameRules.register("agentRespawnLikePlayers", GameRules.Category.PLAYER, GameRules.BooleanValue.create(true));
    /** On: hostile mobs hunt world agents as they hunt players. Bodies that can't be hurt, such as project agents', are never a target. */
    public static final GameRules.Key<GameRules.BooleanValue> HOSTILES_HUNT =
        GameRules.register("hostilesHuntAgents", GameRules.Category.MOBS, GameRules.BooleanValue.create(true));
    /** On: Survival and Adventure agents know the surface and the caves they are in, as players do; the rest of the ground is rock to them. Off: they see all of it. */
    public static final GameRules.Key<GameRules.BooleanValue> PREVENT_XRAY =
        GameRules.register("preventAgentXray", GameRules.Category.PLAYER, GameRules.BooleanValue.create(true));
    /** How far around them, in blocks, agents keep the world loaded, see and act: 16 to 96, in whole chunks. */
    public static final GameRules.Key<GameRules.IntegerValue> WORKING_DISTANCE =
        number("agentWorkingDistance", 48, blocks -> Math.clamp(blocks / 16 * 16, 16, 96));
    /** Whether the blocks creative agents change are kept in memory, so a turn can be undone. */
    public static final GameRules.Key<GameRules.BooleanValue> UNDO =
        GameRules.register("undoAgentEdits", GameRules.Category.MISC, GameRules.BooleanValue.create(true));

    /** The most of each of these one player may have in this world, the same for every player: 1 to 1024. */
    private static final IntUnaryOperator PER_PLAYER = most -> Math.clamp(most, 1, 1024);
    public static final GameRules.Key<GameRules.IntegerValue> BODIES = number("agentBodiesPerPlayer", 64, PER_PLAYER);
    public static final GameRules.Key<GameRules.IntegerValue> STATIONS = number("agentStationsPerPlayer", 64, PER_PLAYER);
    public static final GameRules.Key<GameRules.IntegerValue> SCREENS = number("agentScreensPerPlayer", 64, PER_PLAYER);
    /** Archived agents' bodies kept per player; past this the oldest is forgotten, and its agent gets a fresh body. */
    public static final GameRules.Key<GameRules.IntegerValue> ARCHIVED_BODIES = number("agentArchivedBodiesPerPlayer", 128, PER_PLAYER);

    /** A number rule that takes the nearest value in its range when set to one outside it, so /gamerule shows what holds. */
    private static GameRules.Key<GameRules.IntegerValue> number(String name, int value, IntUnaryOperator range) {
        var key = GameRules.register(name, GameRules.Category.MISC, GameRules.IntegerValue.create(value, (server, rule) -> {
            int kept = range.applyAsInt(rule.get());
            if (kept != rule.get()) rule.set(kept, server);
        }));
        RANGES.put(key, range);
        return key;
    }

    /**
     * A number rule's value, in its range. The game sets rules at world creation and from level.dat without telling
     * number() above, so a value outside the range can be saved.
     */
    public static int limit(MinecraftServer server, GameRules.Key<GameRules.IntegerValue> rule) {
        return RANGES.get(rule).applyAsInt(server.getGameRules().getInt(rule));
    }

    public static int workingDistance(MinecraftServer server) { return limit(server, WORKING_DISTANCE); }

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
        return location != null && location.agent().equals(agent) && java.util.Objects.equals(location.owner(), AgentHands.owner(entity));
    }

    /** Whether an agent's walk is being planned for this body. */
    public static boolean plansWalk(Mob mob) {
        var planner = AgentActions.planning;
        return planner != null && planner.mob == mob;
    }

    /**
     * What a step costs an agent's walk being planned beyond its length: a drop that hurts costs four blocks of walking for
     * each point of damage, so the walk climbs down or goes round when that is not far.
     */
    public static float dropCost(net.minecraft.world.level.pathfinder.Node from, net.minecraft.world.level.pathfinder.Node to) {
        var planner = AgentActions.planning;
        // Most steps down are a block or two, which never hurt.
        if (planner == null || from.y - to.y <= planner.mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.SAFE_FALL_DISTANCE)
            || to.type == net.minecraft.world.level.pathfinder.PathType.WATER) return 0;
        var level = planner.mob.level();
        var landing = to.asBlockPos();
        // A drop into a ladder, vines or scaffolding catches on it.
        if (level.getBlockState(landing).is(net.minecraft.tags.BlockTags.CLIMBABLE) && level.getBlockState(landing.below()).is(net.minecraft.tags.BlockTags.CLIMBABLE)) return 0;
        return 4 * planner.dropDamage(from.y - to.y, level.getBlockState(landing.below()));
    }

    /** Whether the agent's walk being planned takes a drop of this height onto this block, or into water. */
    public static boolean takesDrop(int height, net.minecraft.world.level.block.state.BlockState landing, boolean water) {
        return AgentActions.planning.takesDrop(height, landing, water);
    }

    /** For brain mobs: the player they'd hunt, or a nearer agent they can see and attack. */
    public static Optional<? extends LivingEntity> hunt(Mob mob, Optional<? extends LivingEntity> player, Predicate<LivingEntity> also) {
        if (!(mob.level() instanceof ServerLevel level) || !level.getGameRules().getBoolean(HOSTILES_HUNT)) return player;
        var agent = mob.getBrain().getMemory(MemoryModuleType.NEAREST_VISIBLE_LIVING_ENTITIES)
            .flatMap(seen -> seen.findClosest(entity -> isAgent(entity) && Sensor.isEntityAttackable(mob, entity) && also.test(entity)));
        if (agent.isEmpty() || player.isPresent() && mob.distanceToSqr(player.get()) <= mob.distanceToSqr(agent.get())) return player;
        return agent;
    }

    /** Whether this is an agent that hostile mobs go for, by the world's rule. */
    public static boolean hunted(LivingEntity entity) {
        return entity.level() instanceof ServerLevel level && level.getGameRules().getBoolean(HOSTILES_HUNT) && isAgent(entity);
    }

    /** Whether an entity is any player's agent. */
    public static boolean agentBody(net.minecraft.world.entity.Entity entity) {
        return entity instanceof LivingEntity living && isAgent(living);
    }

    /**
     * Registers the rules; call once while the mod loads. On the server, no player's click on any agent's body does what it
     * would to a mob: no trading, riding, leashing, naming or opening it, and a summoning bow never hurts one. Each
     * player's client does its own part, such as opening the agent's chat.
     */
    static void register() {
        var bus = net.neoforged.neoforge.common.NeoForge.EVENT_BUS;
        bus.addListener((PlayerInteractEvent.EntityInteractSpecific event) -> {
            if (event.getLevel().isClientSide() || !agentBody(event.getTarget())) return;
            event.setCancellationResult(InteractionResult.SUCCESS);
            event.setCanceled(true);
        });
        bus.addListener((PlayerInteractEvent.EntityInteract event) -> {
            if (event.getLevel().isClientSide() || !agentBody(event.getTarget())) return;
            event.setCancellationResult(InteractionResult.SUCCESS);
            event.setCanceled(true);
        });
        bus.addListener((AttackEntityEvent event) -> {
            if (!event.getEntity().level().isClientSide() && event.getEntity().getMainHandItem().getItem() instanceof toomanyagents.stations.SummoningBow
                && agentBody(event.getTarget())) event.setCanceled(true);
        });
    }

    private AgentRules() {}
}
