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

/**
 * Station and project blocks, their items, the summoning rod, and the rules for changing them: anyone breaks any of
 * them, but its owner archives an occupied station's agent first; only its placer configures a station or project block.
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
            if (!(event.getLevel() instanceof ServerLevel level) || !keepsOccupant(level, event.getPos(), actor(event.getPlayer()))) return;
            event.setCanceled(true);
            // A creative client already predicted the break; resend the block and its occupant.
            level.sendBlockUpdated(event.getPos(), event.getState(), event.getState(), Block.UPDATE_CLIENTS);
            event.getPlayer().displayClientMessage(Component.literal("Archive this station's agent before breaking it."), true);
        });
        // Each player places only so many stations, as the world's rules say.
        NeoForge.EVENT_BUS.addListener((BlockEvent.EntityPlaceEvent event) -> {
            if (!(event.getLevel() instanceof ServerLevel level) || event.getEntity() == null || machine(event.getEntity())) return;
            String refusal = placeRefusal(level, event.getPos(), event.getPlacedBlock().getBlock(), actor(event.getEntity()));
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

    /**
     * Null when player may place block at pos, else why not, naming the rule's current value. The event comes after the
     * station joined the index, so it doesn't count itself.
     */
    private static String placeRefusal(ServerLevel level, BlockPos pos, Block block, UUID player) {
        if (player == null || !(block instanceof StationBlock)) return null;
        var server = level.getServer();
        String dimension = level.dimension().location().toString();
        var index = StationIndex.get(server);
        long placed = index.entries().stream().filter(entry -> !(entry.pos().equals(pos) && entry.dimension().equals(dimension))
            && player.equals(entry.owner())).count();
        int most = toomanyagents.AgentRules.limit(server, toomanyagents.AgentRules.STATIONS);
        return placed < most ? null : limitReached(most, most == 1 ? "station" : "stations", "agentStationsPerPlayer");
    }

    /** "Each player may have only 64 stations in this world (gamerule agentStationsPerPlayer). Break one of yours first." */
    public static String limitReached(int most, String things, String rule) {
        return "Each player may have only " + most + " " + things + " in this world (gamerule " + rule + "). Break one of yours first.";
    }

    /**
     * Whether the station at pos keeps its occupant from breaker: its owner, or their agent, archives it first, as a
     * machine can't. Anyone else breaks it like any block, and its agent is left without a station.
     */
    static boolean keepsOccupant(ServerLevel level, BlockPos pos, UUID breaker) {
        if (!(level.getBlockEntity(pos) instanceof StationBlockEntity block) || !block.station().occupied()) return false;
        return breaker == null || breaker.equals(block.owner());
    }

    /** On a player's own client: whether an agent is one of theirs. Set by the client; the host decides. */
    public static volatile java.util.function.Predicate<String> ownAgent = id -> false;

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
     * Whose a body, station, project block, screen or station item is, from the player id saved with it. Everything new
     * saves one. A blank was saved before multiplayer: it is the world's owner's, or no one's (null) when the world has
     * none. Nothing else reads what was saved.
     */
    public static UUID owner(MinecraftServer server, UUID saved) {
        return saved != null ? saved : toomanyagents.WorldState.owner(server);
    }

    /** owner, for an id saved as text. Text that isn't a player id is no one's, never the world's owner's. */
    public static UUID owner(MinecraftServer server, String saved) {
        if (saved.isBlank()) return owner(server, (UUID) null);
        try { return UUID.fromString(saved); } catch (IllegalArgumentException invalid) { return new UUID(0, 0); }
    }

    /** Whether player is owner, as owner() gives it. No player owns what is no one's. */
    public static boolean owns(UUID player, UUID owner) { return player != null && player.equals(owner); }

    /**
     * Configuring something owner placed, here a station, project block or screen, named name or blank: null when player
     * placed it, else why not, "desk is beta's station - only beta can change it.". Only its placer configures it, since
     * its project lives in their BB.
     */
    public static String refusal(MinecraftServer server, UUID player, UUID owner, String thing, String name) {
        if (owns(player, owner)) return null;
        String who = ownerName(server, owner);
        String whose = name.isBlank() ? "This " + thing + " is " + who + "'s" : name + " is " + who + "'s " + thing;
        return whose + (owner == null ? " - break it and place your own." : " - only " + who + " can change it.");
    }

    /** Configuring the station or project block at pos: only its placer, as above. Null for any other block, a ward too. */
    public static String refusal(ServerLevel level, BlockPos pos, UUID player) {
        var block = level.getBlockEntity(pos);
        if (block instanceof StationBlockEntity station) return refusal(level.getServer(), player, station.owner(), "station", station.station().name());
        if (block instanceof ProjectBlockEntity project) return refusal(level.getServer(), player, project.owner(), "project block", "");
        return null;
    }

    /**
     * A name that starts a sentence. A player's keeps its case; the words used for none, such as "no one", "another
     * player" or "an operator", get a capital. No player's name has a space.
     */
    public static String atStart(String name) {
        return name.indexOf(' ') < 0 ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * An owner's name: the host's, an online player's, or one the server has seen; else "another player", or "no one" for
     * null. Those two are lowercase, for the middle of a sentence.
     */
    public static String ownerName(MinecraftServer server, UUID owner) {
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
