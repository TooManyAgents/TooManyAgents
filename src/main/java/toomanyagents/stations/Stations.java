package toomanyagents.stations;

import com.mojang.authlib.GameProfile;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.bus.api.IEventBus;
import net.minecraft.world.InteractionResult;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import toomanyagents.wards.WardBlock;
import toomanyagents.wards.Wards;

/**
 * Station and project blocks, their items, the summoning rod, and the rules for changing them: an occupied station
 * can't be broken, unless its owner is away and the host or an operator breaks it. Whoever placed a station, project
 * block or ward, the host or an operator may break it; only its placer configures a station or project block.
 */
public final class Stations {
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("too_many_agents");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("too_many_agents");
    private static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, "too_many_agents");
    private static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(Registries.ENTITY_TYPE, "too_many_agents");
    private static final DeferredRegister.DataComponents COMPONENTS = DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, "too_many_agents");

    public static final DeferredBlock<StationBlock> STATION = BLOCKS.register("station", () -> new StationBlock(BlockBehaviour.Properties.of()
        .noOcclusion().lightLevel(state -> state.getValue(StationBlock.STATUS) == StationBlock.Status.OCCUPIED ? 7 : 0)
        .mapColor(MapColor.STONE).requiresCorrectToolForDrops().strength(3.0F, 3_600_000F).sound(SoundType.STONE).pushReaction(PushReaction.BLOCK)));
    public static final DeferredBlock<ProjectBlock> PROJECT = BLOCKS.register("project_block", () -> new ProjectBlock(BlockBehaviour.Properties.of()
        .noOcclusion().lightLevel(state -> state.getValue(ProjectBlock.LINKED) ? 7 : 0)
        .mapColor(MapColor.STONE).requiresCorrectToolForDrops().strength(3.0F, 6.0F).sound(SoundType.STONE)));
    public static final DeferredItem<StationItem> STATION_ITEM = ITEMS.register("station", () -> new StationItem(STATION.get(), new Item.Properties()));
    public static final DeferredItem<BlockItem> PROJECT_ITEM = ITEMS.registerSimpleBlockItem(PROJECT);
    public static final DeferredItem<SummoningRod> SUMMONING_ROD = ITEMS.register("summoning_rod", () -> new SummoningRod(new Item.Properties().stacksTo(1)));
    public static final DeferredHolder<EntityType<?>, EntityType<SummoningOrb>> SUMMONING_ORB = ENTITIES.register("summoning_orb",
        () -> EntityType.Builder.<SummoningOrb>of(SummoningOrb::new, MobCategory.MISC).sized(0.25F, 0.25F)
            .clientTrackingRange(4).updateInterval(10).noSave().noSummon().build("too_many_agents:summoning_orb"));
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<StationBlockEntity>> STATION_ENTITY = BLOCK_ENTITIES.register("station",
        () -> BlockEntityType.Builder.of(StationBlockEntity::new, STATION.get()).build(null));
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ProjectBlockEntity>> PROJECT_ENTITY = BLOCK_ENTITIES.register("project_block",
        () -> BlockEntityType.Builder.of(ProjectBlockEntity::new, PROJECT.get()).build(null));
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<Station>> STATION_DATA = COMPONENTS.registerComponentType("station",
        builder -> builder.persistent(Station.CODEC).networkSynchronized(Station.STREAM_CODEC));
    /** Whose a station item's settings are: anyone else who holds it keeps only what every player sees of the station. */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<UUID>> STATION_OWNER = COMPONENTS.registerComponentType("station_owner",
        builder -> builder.persistent(net.minecraft.core.UUIDUtil.CODEC).networkSynchronized(net.minecraft.core.UUIDUtil.STREAM_CODEC));
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<SummoningRod.Settings>> ROD_DATA = COMPONENTS.registerComponentType("summoning_rod",
        builder -> builder.persistent(SummoningRod.Settings.CODEC).networkSynchronized(SummoningRod.Settings.STREAM_CODEC));

    private static final DeferredRegister<net.minecraft.world.inventory.MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, "too_many_agents");
    public static final DeferredHolder<net.minecraft.world.inventory.MenuType<?>, net.minecraft.world.inventory.MenuType<StationItemMenu>> ITEM_MENU =
        MENUS.register("station_item", () -> new net.minecraft.world.inventory.MenuType<>((id, inventory) -> new StationItemMenu(Stations.ITEM_MENU.get(), id, inventory), net.minecraft.world.flag.FeatureFlags.VANILLA_SET));
    public static final DeferredHolder<net.minecraft.world.inventory.MenuType<?>, net.minecraft.world.inventory.MenuType<StationItemMenu>> PROJECT_MENU =
        MENUS.register("project_block", () -> new net.minecraft.world.inventory.MenuType<>((id, inventory) -> new StationItemMenu(Stations.PROJECT_MENU.get(), id, inventory), net.minecraft.world.flag.FeatureFlags.VANILLA_SET));

    private Stations() {}

    public static void register(IEventBus modBus) {
        MENUS.register(modBus);
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        ENTITIES.register(modBus);
        COMPONENTS.register(modBus);
        modBus.addListener((BuildCreativeModeTabContentsEvent event) -> {
            if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) event.accept(SUMMONING_ROD);
            if (event.getTabKey() != CreativeModeTabs.FUNCTIONAL_BLOCKS) return;
            event.accept(STATION_ITEM);
            event.accept(PROJECT_ITEM);
        });
        // Using one opens its screen on the player's client, never the block's vanilla use.
        NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickBlock event) -> {
            if (event.getLevel().isClientSide || !opensScreen(event)) return;
            event.setCancellationResult(InteractionResult.SUCCESS);
            event.setCanceled(true);
        });
        // Players and agents alike break blocks through this event, in every game mode.
        NeoForge.EVENT_BUS.addListener((BlockEvent.BreakEvent event) -> {
            String refusal = null;
            if (event.getLevel() instanceof ServerLevel level) {
                var actor = actor(event.getPlayer());
                // Another mod's machine breaks what anyone may, as before stations had owners; never an occupied station.
                if (!machine(event.getPlayer())) refusal = breakRefusal(level, event.getPos(), actor);
                if (refusal == null) refusal = occupiedRefusal(level, event.getPos(), actor);
            }
            if (refusal == null) return;
            event.setCanceled(true);
            // A creative client already predicted the break; resend the block and its occupant.
            if (event.getLevel() instanceof Level level) level.sendBlockUpdated(event.getPos(), event.getState(), event.getState(), Block.UPDATE_CLIENTS);
            event.getPlayer().displayClientMessage(Component.literal(refusal), true);
        });
        // Last, so a break any listener refuses is never news.
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST, (BlockEvent.BreakEvent event) -> {
            if (event.getLevel() instanceof ServerLevel level) brokenWhileAway(level, event.getPos(), actor(event.getPlayer()));
        });
        // A player who may not break one is told at the first hit, and it never cracks (mayMine).
        NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.LeftClickBlock event) -> {
            if (!(event.getLevel() instanceof ServerLevel level) || event.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START
                || !(event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) || machine(player) || player.isCreative()) return;
            String refusal = breakRefusal(level, event.getPos(), player.getUUID());
            if (refusal == null) refusal = occupiedRefusal(level, event.getPos(), player.getUUID());
            if (refusal == null) return;
            long now = System.nanoTime();
            Long before = told.get(player.getUUID());
            if (before != null && now - before < TELL_AGAIN_NANOS) return;
            told.values().removeIf(at -> now - at >= TELL_AGAIN_NANOS);
            told.put(player.getUUID(), now);
            player.displayClientMessage(Component.literal(refusal), true);
        });
        // A guest places only so many stations and wards: every player's are walked for the world's info.
        NeoForge.EVENT_BUS.addListener((BlockEvent.EntityPlaceEvent event) -> {
            if (!(event.getLevel() instanceof ServerLevel level) || event.getEntity() == null || machine(event.getEntity())) return;
            String refusal = placeRefusal(level.getServer(), event.getPlacedBlock().getBlock(), actor(event.getEntity()));
            if (refusal == null) return;
            event.setCanceled(true);
            if (event.getEntity() instanceof Player player) player.displayClientMessage(Component.literal(refusal), true);
        });
        // Only chunks that hold a station: players exploring load many.
        NeoForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
            if (event.getLevel() instanceof ServerLevel level && StationIndex.mayHold(level, event.getChunk().getPos()))
                level.getServer().execute(() -> StationIndex.get(level.getServer()).chunkLoaded(level, event.getChunk().getPos()));
        });
    }

    /** Whether the click opens a station, project block or ward's screen: not when sneaking, nor dipping a rod into a project block. */
    public static boolean opensScreen(PlayerInteractEvent.RightClickBlock event) {
        var block = event.getLevel().getBlockState(event.getPos()).getBlock();
        if (!(block instanceof StationBlock || block instanceof ProjectBlock || block instanceof WardBlock)) return false;
        return !event.getEntity().isShiftKeyDown() && !(block instanceof ProjectBlock && event.getItemStack().getItem() instanceof SummoningRod);
    }

    /** Who acts for an entity: a player, or an agent's owner. Null is nobody, as for another mod's machine. */
    public static UUID actor(Entity entity) {
        return entity instanceof toomanyagents.AgentHands hands ? hands.owner() : machine(entity) ? null : entity instanceof Player player ? player.getUUID() : null;
    }

    /** Another mod's fake player, such as a block breaker or deployer: it acts for no player. */
    public static boolean machine(Entity entity) {
        return entity instanceof net.neoforged.neoforge.common.util.FakePlayer && !(entity instanceof toomanyagents.AgentHands);
    }

    // When each player was last told they may not break something, so holding attack doesn't repeat it. In real time,
    // which goes on from one world to the next as game time doesn't. Server thread.
    private static final java.util.Map<UUID, Long> told = new java.util.HashMap<>();
    private static final long TELL_AGAIN_NANOS = 3_000_000_000L;

    /** The most stations and wards each a player who isn't the host or an operator may have placed in a world. */
    public static final int MAX_PLACED = 64;

    /** Null when player may place another of block, else why not. */
    private static String placeRefusal(MinecraftServer server, Block block, UUID player) {
        if (player == null || operates(server, player)) return null;
        long placed;
        String things;
        if (block instanceof StationBlock) {
            var index = StationIndex.get(server);
            placed = index.entries().stream().filter(entry -> owns(server, player, index.owner(entry.station().id()))).count();
            things = "stations";
        } else if (block instanceof WardBlock) {
            placed = Wards.all(server).stream().filter(ward -> owns(server, player, ward.owner())).count();
            things = "wards";
        } else return null;
        return placed < MAX_PLACED ? null : "You have " + MAX_PLACED + " " + things + " in this world already. Break one of yours first.";
    }

    /**
     * Whether the player may mine the station, project block or ward at pos, as the host rules: when not, it doesn't crack.
     * Another mod's machine and an agent's hands mine as before; the host still refuses the break itself (BreakEvent).
     */
    public static boolean mayMine(Player player, net.minecraft.world.level.BlockGetter level, BlockPos pos) {
        if (player instanceof net.neoforged.neoforge.common.util.FakePlayer) return true;
        if (level instanceof ServerLevel server) return breakRefusal(server, pos, player.getUUID()) == null;
        return !player.level().isClientSide || clientMayMine.test(player, pos);
    }

    /** On a player's own client: what it knows of who may break the block at pos. Set by the client; the host decides. */
    public static volatile java.util.function.BiPredicate<Player, BlockPos> clientMayMine = (player, pos) -> true;

    /** Server thread: a guest's station broken by someone else while they were away is told to them, and its agent, when they return. */
    private static void brokenWhileAway(ServerLevel level, BlockPos pos, UUID by) {
        if (!(level.getBlockEntity(pos) instanceof StationBlockEntity block)) return;
        var server = level.getServer();
        var index = StationIndex.get(server);
        UUID owner = owner(server, index.owner(block.station().id()));
        if (owner == null || owner.equals(by) || server.getPlayerList().getPlayer(owner) != null) return;
        var station = block.station();
        // No one acts for a machine: another mod's block breaker.
        String who = by == null ? "a machine" : ownerName(server, by), occupant = occupantName(level, block);
        String name = station.name().isBlank() ? "your station" : "your station " + station.name();
        index.tell(owner, new StationIndex.News("", atStart(who) + " broke " + name + " while you were away"
            + (station.occupied() ? " - " + (occupant.isEmpty() ? "its agent" : occupant) + " no longer has a station." : "."), ""));
        if (station.occupied()) index.tell(owner, new StationIndex.News(station.agentId(), "",
            "While your player was away, " + who + " broke " + name + ". You no longer have a station."));
    }

    // The player whose own client runs this game, and so hosts any world it opens. Never set on a dedicated server.
    private static volatile GameProfile hostPlayer;

    /** Called once by the client: its own player hosts the worlds it opens. */
    public static void hostedBy(GameProfile player) { hostPlayer = player; }

    /** The player hosting the server from their client, or null for a dedicated server, which has no host player. */
    public static UUID host(MinecraftServer server) {
        var player = hostPlayer;
        return player == null || server != null && server.isDedicatedServer() ? null : player.getId();
    }

    public static boolean isHost(MinecraftServer server, UUID player) {
        return player != null && player.equals(host(server));
    }

    /**
     * Whose a recorded owner is. What the world's owner made carries no owner (as did everything from before owners):
     * it is theirs, as world.json records them, or no one's when nothing is recorded.
     */
    public static UUID owner(MinecraftServer server, UUID recorded) {
        return recorded != null ? recorded : toomanyagents.WorldState.owner(server);
    }

    /** How player is recorded as an owner: not at all for the world's owner, as before owners, else their id. */
    public static UUID recorded(MinecraftServer server, UUID player) {
        return player != null && player.equals(toomanyagents.WorldState.owner(server)) ? null : player;
    }

    /**
     * Configuring something placer placed, here a station, project block or screen, named name or blank: null when player
     * placed it, else why not, "desk is beta's station - only beta can change it.". Only its placer configures it, since
     * its project lives in their BB. placer is as recorded: null is the world's owner.
     */
    public static String refusal(MinecraftServer server, UUID player, UUID placer, String thing, String name) {
        if (owns(server, player, placer)) return null;
        if (owner(server, placer) == null) return whose(server, placer, thing, name) + " - an operator can break it.";
        return whose(server, placer, thing, name) + " - only " + ownerName(server, placer) + " can change it.";
    }

    /** Whether player placed it. placer is as recorded: null is the world's owner. */
    public static boolean owns(MinecraftServer server, UUID player, UUID placer) {
        return player != null && player.equals(owner(server, placer));
    }

    /**
     * Breaking something placer placed: its placer, the host or an operator. Null when player may, else why not,
     * "desk is beta's station - only beta, alpha or an operator can break it.".
     */
    public static String breakRefusal(MinecraftServer server, UUID player, UUID placer, String thing, String name) {
        return operates(server, player) || owns(server, player, placer) ? null : operatorsOnly(server, placer, thing, name, "break");
    }

    /** "... - only beta, alpha or an operator can <verb> it.", naming the host once, when there is one. */
    private static String operatorsOnly(MinecraftServer server, UUID placer, String thing, String name, String verb) {
        var owner = owner(server, placer);
        var host = host(server);
        var who = new java.util.ArrayList<String>();
        if (owner != null) who.add(ownerName(server, owner));
        if (host != null && !host.equals(owner)) who.add(ownerName(server, host));
        String names = who.isEmpty() ? "an operator" : String.join(", ", who) + " or an operator";
        return whose(server, placer, thing, name) + " - only " + names + " can " + verb + " it.";
    }

    /** "desk is beta's station", or "This ward is beta's" for something without a name; no one's without an owner. */
    private static String whose(MinecraftServer server, UUID placer, String thing, String name) {
        String owner = owner(server, placer) == null ? "no one" : ownerName(server, placer);
        return name.isBlank() ? "This " + thing + " is " + owner + "'s" : name + " is " + owner + "'s " + thing;
    }

    /** The host, whose world it is, or an operator. A dedicated server has only operators. */
    public static boolean operates(MinecraftServer server, UUID player) {
        if (player == null) return false;
        if (isHost(server, player)) return true;
        var online = server.getPlayerList().getPlayer(player);
        return online != null && online.hasPermissions(2);
    }

    /**
     * Configuring the station, project block or ward at pos, or null for any other block. A ward has no project, so the
     * host or an operator may configure it too, as when breaking.
     */
    public static String refusal(ServerLevel level, BlockPos pos, UUID player) {
        return placerRefusal(level, pos, player, false);
    }

    /** Breaking the station, project block or ward at pos: its placer, the host (it is their world) or an operator. Null for any other block. */
    public static String breakRefusal(ServerLevel level, BlockPos pos, UUID player) {
        return placerRefusal(level, pos, player, true);
    }

    /** Null when player may change or break the station, project block or ward at pos, or it is any other block; else why not. */
    private static String placerRefusal(ServerLevel level, BlockPos pos, UUID player, boolean breaking) {
        var server = level.getServer();
        var block = level.getBlockEntity(pos);
        UUID placer;
        String thing, name = "";
        if (block instanceof StationBlockEntity station) { placer = StationIndex.get(server).owner(station.station().id()); thing = "station"; name = station.station().name(); }
        else if (block instanceof ProjectBlockEntity project) { placer = project.owner(); thing = "project block"; }
        else if (level.getBlockState(pos).getBlock() instanceof WardBlock) { placer = Wards.get(server).owner(level, pos); thing = "ward"; }
        else return null;
        if (owns(server, player, placer)) return null;
        if (!breaking && !thing.equals("ward")) return refusal(server, player, placer, thing, name);
        if (operates(server, player)) return null;
        return operatorsOnly(server, placer, thing, name, breaking ? "break" : "change");
    }
    /**
     * Breaking an occupied station: its agent must be archived first. The host or an operator may break one whose owner is
     * away, which releases its agent; that agent is simply without a station when its owner returns.
     */
    static String occupiedRefusal(ServerLevel level, BlockPos pos, UUID player) {
        if (!(level.getBlockEntity(pos) instanceof StationBlockEntity block) || !block.station().occupied()) return null;
        var server = level.getServer();
        UUID owner = owner(server, StationIndex.get(server).owner(block.station().id()));
        if (owns(server, player, owner)) return "Archive this station's agent before breaking it.";
        if (operates(server, player) && !isHost(server, owner) && (owner == null || server.getPlayerList().getPlayer(owner) == null)) return null;
        String name = ownerName(server, owner), occupant = occupantName(level, block);
        return atStart(name) + "'s agent" + (occupant.isEmpty() ? "" : " " + occupant) + " works here; " + name + " must archive it first.";
    }

    /** The occupant's name from its body when it is loaded nearby, else blank. */
    private static String occupantName(ServerLevel level, StationBlockEntity block) {
        String agent = block.station().agentId();
        var area = new net.minecraft.world.phys.AABB(block.getBlockPos()).inflate(64);
        for (var mob : level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, area,
                mob -> toomanyagents.AgentRules.isAgent(mob) && agent.equals(mob.getPersistentData().getString("too_many_agents_agent"))))
            return mob.getName().getString();
        return "";
    }

    /**
     * A name that starts a sentence. A player's keeps its case; the words used for none, such as "no one", "another
     * player" or "an operator", get a capital. No player's name has a space.
     */
    public static String atStart(String name) {
        return name.indexOf(' ') < 0 ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * Whose a thing is, by name: the host's, an online player's, or one the server has seen; else "another player", or
     * "no one". Those two are lowercase, for the middle of a sentence. placer is as recorded.
     */
    public static String ownerName(MinecraftServer server, UUID placer) {
        var owner = owner(server, placer);
        if (owner == null) return "no one";
        if (isHost(server, owner)) return hostPlayer.getName();
        var online = server.getPlayerList().getPlayer(owner);
        if (online != null) return online.getGameProfile().getName();
        var cached = server.getProfileCache() == null ? null : server.getProfileCache().get(owner).orElse(null);
        return cached != null ? cached.getName() : "another player";
    }

    /** The host player's name, or blank on a dedicated server. */
    public static String hostName(MinecraftServer server) {
        return host(server) == null ? "" : hostPlayer.getName();
    }
}
