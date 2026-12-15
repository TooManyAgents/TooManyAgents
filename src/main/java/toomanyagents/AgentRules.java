package toomanyagents;

import java.util.Optional;
import java.util.function.IntUnaryOperator;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.Sensor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.InteractionResult;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
//? if >=1.21.11 {
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.logging.LogUtils;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.serialization.Codec;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.level.gamerules.GameRuleType;
import net.minecraft.world.level.gamerules.GameRuleTypeVisitor;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.event.level.GameRuleChangedEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
//?}

/** Per-world rules for agents, kept with the world's own game rules. */
public final class AgentRules {
    /** A game rule that is on or off, named by the key the world reports it under to guests and agents. */
    public record Flag(String name, /*? if >=1.21.11 {*/ GameRule<Boolean> /*?} else {*/ /*GameRules.Key<GameRules.BooleanValue>*//*?}*/ rule, boolean fallback) {
        public boolean on(MinecraftServer server) {
            //? if >=1.21.11 {
            return server.getGameRules().get(rule);
            //?} else
            //return server.getGameRules().getBoolean(rule);
        }

        public void set(MinecraftServer server, boolean value) {
            //? if >=1.21.11 {
            server.getGameRules().set(rule, value, server);
            //?} else
            //server.getGameRules().getRule(rule).set(value, server);
        }
    }

    /** A whole-number game rule, named as a Flag, whose value is read through limit() so it stays in its range. */
    public record Number(String name, /*? if >=1.21.11 {*/ GameRule<Integer> /*?} else {*/ /*GameRules.Key<GameRules.IntegerValue>*//*?}*/ rule, int fallback, IntUnaryOperator range) {
        public void set(MinecraftServer server, int value) {
            //? if >=1.21.11 {
            server.getGameRules().set(rule, value, server);
            //?} else
            //server.getGameRules().getRule(rule).set(value, server);
        }
    }

    //? if >=1.21.11 {
    private static final DeferredRegister<GameRule<?>> RULES = DeferredRegister.create(Registries.GAME_RULE, "too_many_agents");
    private static final List<Flag> FLAGS = new ArrayList<>();
    private static final List<Number> NUMBERS = new ArrayList<>();
    private static final GameRuleCategory PLAYER = GameRuleCategory.PLAYER, MOBS = GameRuleCategory.MOBS, MISC = GameRuleCategory.MISC;
    //?} else
    //private static final GameRules.Category PLAYER = GameRules.Category.PLAYER, MOBS = GameRules.Category.MOBS, MISC = GameRules.Category.MISC;

    public static final Flag KEEP_INVENTORY = flag("agentKeepInventory", PLAYER, true);
    /** On: agents respawn at their bed or the world spawn, like players. Off: next to the player, ignoring beds. */
    public static final Flag RESPAWN_LIKE_PLAYERS = flag("agentRespawnLikePlayers", PLAYER, true);
    /** On: hostile mobs hunt world agents as they hunt players. Bodies that can't be hurt, such as project agents', are never a target. */
    public static final Flag HOSTILES_HUNT = flag("hostilesHuntAgents", MOBS, true);
    /** On: Survival and Adventure agents know the surface and the caves they are in, as players do; the rest of the ground is rock to them. Off: they see all of it. */
    public static final Flag PREVENT_XRAY = flag("preventAgentXray", PLAYER, true);
    /** How far around them, in blocks, agents keep the world loaded, see and act: 16 to 96, in whole chunks. */
    public static final Number WORKING_DISTANCE = number("agentWorkingDistance", 48, blocks -> Math.clamp(blocks / 16 * 16, 16, 96));
    /** Whether the blocks creative agents change are kept in memory, so a turn can be undone. */
    public static final Flag UNDO = flag("undoAgentEdits", MISC, true);

    /** The most of each of these one player may have in this world, the same for every player: 1 to 1024. */
    private static final IntUnaryOperator PER_PLAYER = most -> Math.clamp(most, 1, 1024);
    public static final Number BODIES = number("agentBodiesPerPlayer", 64, PER_PLAYER);
    public static final Number STATIONS = number("agentStationsPerPlayer", 64, PER_PLAYER);
    public static final Number SCREENS = number("agentScreensPerPlayer", 64, PER_PLAYER);
    /** Archived agents' bodies kept per player; past this the oldest is forgotten, and its agent gets a fresh body. */
    public static final Number ARCHIVED_BODIES = number("agentArchivedBodiesPerPlayer", 128, PER_PLAYER);

    // Vanilla rules the mod reads, all on by default.
    //? if >=1.21.11 {
    public static final Flag NATURAL_REGENERATION = new Flag("naturalRegeneration", GameRules.NATURAL_HEALTH_REGENERATION, true);
    public static final Flag DROWNING_DAMAGE = new Flag("drowningDamage", GameRules.DROWNING_DAMAGE, true);
    public static final Flag FALL_DAMAGE = new Flag("fallDamage", GameRules.FALL_DAMAGE, true);
    public static final Flag FIRE_DAMAGE = new Flag("fireDamage", GameRules.FIRE_DAMAGE, true);
    public static final Flag FREEZE_DAMAGE = new Flag("freezeDamage", GameRules.FREEZE_DAMAGE, true);
    public static final Flag DAYLIGHT = new Flag("doDaylightCycle", GameRules.ADVANCE_TIME, true);
    public static final Flag SHOW_DEATH_MESSAGES = new Flag("showDeathMessages", GameRules.SHOW_DEATH_MESSAGES, true);
    public static final Flag BLOCK_DROPS = new Flag("doTileDrops", GameRules.BLOCK_DROPS, true);
    public static final Flag ENTITY_DROPS = new Flag("doEntityDrops", GameRules.ENTITY_DROPS, true);
    //?} else {
    /*public static final Flag NATURAL_REGENERATION = new Flag("naturalRegeneration", GameRules.RULE_NATURAL_REGENERATION, true);
    public static final Flag DROWNING_DAMAGE = new Flag("drowningDamage", GameRules.RULE_DROWNING_DAMAGE, true);
    public static final Flag FALL_DAMAGE = new Flag("fallDamage", GameRules.RULE_FALL_DAMAGE, true);
    public static final Flag FIRE_DAMAGE = new Flag("fireDamage", GameRules.RULE_FIRE_DAMAGE, true);
    public static final Flag FREEZE_DAMAGE = new Flag("freezeDamage", GameRules.RULE_FREEZE_DAMAGE, true);
    public static final Flag DAYLIGHT = new Flag("doDaylightCycle", GameRules.RULE_DAYLIGHT, true);
    public static final Flag SHOW_DEATH_MESSAGES = new Flag("showDeathMessages", GameRules.RULE_SHOWDEATHMESSAGES, true);
    public static final Flag BLOCK_DROPS = new Flag("doTileDrops", GameRules.RULE_DOBLOCKDROPS, true);
    public static final Flag ENTITY_DROPS = new Flag("doEntityDrops", GameRules.RULE_DOENTITYDROPS, true);
    *///?}

    private static Flag flag(String name, /*? if >=1.21.11 {*/ GameRuleCategory /*?} else {*/ /*GameRules.Category*//*?}*/ category, boolean fallback) {
        //? if >=1.21.11 {
        var rule = new GameRule<>(category, GameRuleType.BOOL,
            /*? if >=26.4 {*/net.minecraft.commands.arguments.BooleanArgument.INSTANCE/*?} else {*//*BoolArgumentType.bool()*//*?}*/, GameRuleTypeVisitor::visitBoolean, Codec.BOOL,
            on -> on ? 1 : 0, fallback, FeatureFlagSet.of());
        RULES.register(id(name), () -> rule);
        var flag = new Flag(name, rule, fallback);
        FLAGS.add(flag);
        return flag;
        //?} else
        //return new Flag(name, GameRules.register(name, category, GameRules.BooleanValue.create(fallback)), fallback);
    }

    /** A number rule that takes the nearest value in its range when set to one outside it, so /gamerule shows what holds. */
    private static Number number(String name, int value, IntUnaryOperator range) {
        //? if >=1.21.11 {
        var rule = new GameRule<>(MISC, GameRuleType.INT,
            /*? if >=26.4 {*/new net.minecraft.commands.arguments.IntegerArgument(net.minecraft.advancements.predicates.MinMaxBounds.Bounds.any())/*?} else {*//*IntegerArgumentType.integer()*//*?}*/,
            GameRuleTypeVisitor::visitInteger, Codec.INT,
            number -> number, value, FeatureFlagSet.of());
        RULES.register(id(name), () -> rule);
        var number = new Number(name, rule, value, range);
        NUMBERS.add(number);
        return number;
        //?} else {
        /*var key = GameRules.register(name, GameRules.Category.MISC, GameRules.IntegerValue.create(value, (server, rule) -> {
            int kept = range.applyAsInt(rule.get());
            if (kept != rule.get()) rule.set(kept, server);
        }));
        return new Number(name, key, value, range);
        *///?}
    }

    //? if >=1.21.11 {
    /** A rule's registry id, under too_many_agents: its name in snake case. */
    private static String id(String name) {
        return name.replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT);
    }

    /**
     * Takes the values a world saved before game rules had registry ids. Its upgrade keeps them in the game rules file
     * under their names, unread, until the game next saves the rules.
     */
    private static void upgrade(MinecraftServer server) {
        var file = server.getWorldPath(LevelResource.DATA).resolve("minecraft/game_rules.dat");
        if (!Files.exists(file)) return;
        CompoundTag saved;
        try {
            saved = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).getCompoundOrEmpty("data");
        } catch (java.io.IOException failure) {
            LogUtils.getLogger().warn("Could not read the game rules a world saved before its upgrade", failure);
            return;
        }
        var rules = server.getGameRules();
        for (var flag : FLAGS) saved.getString(flag.name()).ifPresent(value -> rules.set(flag.rule(), Boolean.parseBoolean(value), null));
        for (var number : NUMBERS) saved.getString(number.name()).ifPresent(value -> {
            try { rules.set(number.rule(), Integer.parseInt(value), null); } catch (NumberFormatException ignored) {}
        });
    }
    //?}

    /**
     * A number rule's value, in its range. The game sets rules at world creation and from saved worlds without telling
     * number() above, so a value outside the range can be saved.
     */
    public static int limit(MinecraftServer server, Number rule) {
        //? if >=1.21.11 {
        return rule.range().applyAsInt(server.getGameRules().get(rule.rule()));
        //?} else
        //return rule.range().applyAsInt(server.getGameRules().getInt(rule.rule()));
    }

    public static int workingDistance(MinecraftServer server) { return limit(server, WORKING_DISTANCE); }

    /**
     * Whether an entity is an agent's body. On the server, only one this world made counts: its record names the same agent
     * and owner its tags do, so tags put on another mob by a command or a placed spawn egg are ignored.
     */
    public static boolean isAgent(LivingEntity entity) {
        if (!(entity instanceof Mob)) return false;
        var data = entity.getPersistentData();
        String agent = Nbt.string(data, "too_many_agents_agent");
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

    /** Whether this body's walk is opening or shutting a door, gate or hatch on its way, which its path was planned through. */
    public static boolean usesDoorway(Mob mob) { return Doorways.using == mob; }

    /**
     * Whether an active ward keeps an agent's body from opening the door, gate or hatch here (Doorways), so its walk goes
     * round. The walk being planned keeps the first, to say why when it finds no way.
     */
    public static boolean warded(Mob mob, BlockPos pos) {
        if (!(mob.level() instanceof ServerLevel level) || !toomanyagents.wards.Wards.locked(level, pos)) return false;
        var planner = AgentActions.planning;
        if (planner != null && planner.mob == mob && planner.warded == null) planner.warded = pos.immutable();
        return true;
    }

    /** Whether an agent's walk is being planned, for any body. */
    public static boolean plansWalk() { return AgentActions.planning != null; }

    /** A way the agent's walk being planned keeps to a cell is this long; one past the length a walk goes is left out. */
    public static void walked(float length) {
        if (length >= AgentActions.WALK_LENGTH) AgentActions.planning.planTooLong = true;
    }

    /**
     * What a step costs an agent's walk being planned beyond its length: a drop that hurts costs four blocks of walking for
     * each point of damage, so the walk climbs down or goes round when that is not far. A berry bush, which scratches and
     * holds the body, costs as much again as the ground beside it, so the walk goes round one when it can.
     */
    public static float stepCost(net.minecraft.world.level.pathfinder.Node from, net.minecraft.world.level.pathfinder.Node to) {
        var planner = AgentActions.planning;
        if (planner == null) return 0;
        if (to.type == net.minecraft.world.level.pathfinder.PathType.STICKY
            && planner.mob.level().getBlockState(to.asBlockPos()).is(net.minecraft.world.level.block.Blocks.SWEET_BERRY_BUSH)) return 8;
        // Most steps down are a block or two, which never hurt.
        if (from.y - to.y <= planner.mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.SAFE_FALL_DISTANCE)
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
        if (!(mob.level() instanceof ServerLevel level) || !HOSTILES_HUNT.on(level.getServer())) return player;
        var agent = mob.getBrain().getMemory(MemoryModuleType.NEAREST_VISIBLE_LIVING_ENTITIES)
            .flatMap(seen -> seen.findClosest(entity -> isAgent(entity)
                && /*? if >=1.21.2 {*/ Sensor.isEntityAttackable(level, mob, entity) /*?} else {*/ /*Sensor.isEntityAttackable(mob, entity)*//*?}*/
                && also.test(entity)));
        if (agent.isEmpty() || player.isPresent() && mob.distanceToSqr(player.get()) <= mob.distanceToSqr(agent.get())) return player;
        return agent;
    }

    /** Whether this is an agent that hostile mobs go for, by the world's rule. */
    public static boolean hunted(LivingEntity entity) {
        return entity.level() instanceof ServerLevel level && HOSTILES_HUNT.on(level.getServer()) && isAgent(entity);
    }

    /** Whether an entity is any player's agent. */
    public static boolean agentBody(net.minecraft.world.entity.Entity entity) {
        return entity instanceof LivingEntity living && isAgent(living);
    }

    /**
     * Registers the rules; call once while the mod loads. On the server, no player's click on any agent's body does what it
     * would to a mob: no trading, riding, leashing, naming or opening it, and a summoning bow never hurts one. Only a click that
     * changes how it looks does (restyles). Each player's client does its own part, such as opening the agent's chat.
     */
    static void register(IEventBus modBus) {
        var bus = net.neoforged.neoforge.common.NeoForge.EVENT_BUS;
        //? if >=1.21.11 {
        RULES.register(modBus);
        // A number rule set outside its range takes the nearest value in it.
        bus.addListener((GameRuleChangedEvent event) -> NUMBERS.forEach(number -> event.runIfMatching(number.rule(), value -> {
            int kept = number.range().applyAsInt(value);
            if (kept != value) number.set(event.getServer(), kept);
        })));
        bus.addListener((ServerAboutToStartEvent event) -> upgrade(event.getServer()));
        //?}
        //? if <26.1 {
        /*bus.addListener((PlayerInteractEvent.EntityInteractSpecific event) -> {
            if (event.getLevel().isClientSide() || !agentBody(event.getTarget())) return;
            event.setCancellationResult(InteractionResult.SUCCESS);
            event.setCanceled(true);
            restyle(event, event.getTarget());
        });
        *///?}
        bus.addListener((PlayerInteractEvent.EntityInteract event) -> {
            if (event.getLevel().isClientSide() || !agentBody(event.getTarget())) return;
            event.setCancellationResult(InteractionResult.SUCCESS);
            event.setCanceled(true);
            restyle(event, event.getTarget());
        });
        bus.addListener((AttackEntityEvent event) -> {
            if (!event.getEntity().level().isClientSide() && event.getEntity().getMainHandItem().getItem() instanceof toomanyagents.stations.SummoningBow
                && agentBody(event.getTarget())) event.setCanceled(true);
        });
    }

    /**
     * Whether the click changes how a body looks rather than opening its agent: a dye on a sheep, which dyes it as it would
     * any sheep, or a villager's workstation on a villager, which takes up its trade.
     */
    public static boolean restyles(PlayerInteractEvent event, net.minecraft.world.entity.Entity target) {
        var held = event.getItemStack();
        return target instanceof Sheep && held.getItem() instanceof DyeItem || target instanceof Villager && trade(held) != null;
    }

    /** The trade whose workstation the item is, or null. */
    private static VillagerProfession trade(ItemStack held) {
        if (!(held.getItem() instanceof BlockItem block)) return null;
        var site = PoiTypes.forState(block.getBlock().defaultBlockState()).orElse(null);
        var trades = BuiltInRegistries.VILLAGER_PROFESSION;
        // A villager without a trade holds any workstation, which is how it takes one up.
        return site == null ? null : trades.stream().filter(trade -> !trades.getDefaultKey().equals(trades.getKey(trade)) && trade.heldJobSite().test(site))
            .findFirst().orElse(null);
    }

    private static void restyle(PlayerInteractEvent event, net.minecraft.world.entity.Entity target) {
        if (!restyles(event, target)) return;
        var held = event.getItemStack();
        int count = held.getCount();
        if (target instanceof Sheep sheep) held.interactLivingEntity(event.getEntity(), sheep, event.getHand());
        else if (target instanceof Villager villager) {
            var trade = trade(held);
            var data = villager.getVillagerData();
            //? if >=1.21.5 {
            if (data.profession().value() == trade) return;
            villager.setVillagerData(data.withProfession(BuiltInRegistries.VILLAGER_PROFESSION.wrapAsHolder(trade)));
            //?} else {
            /*if (data.getProfession() == trade) return;
            villager.setVillagerData(data.setProfession(trade));
            *///?}
            if (trade.workSound() != null) villager.level().playSound(null, villager, trade.workSound(), SoundSource.NEUTRAL, 1, 1);
            held.shrink(1);
        }
        if (event.getEntity().hasInfiniteMaterials()) held.setCount(count);
        GameAccess.remember((Mob) target);
    }

    private AgentRules() {}
}
