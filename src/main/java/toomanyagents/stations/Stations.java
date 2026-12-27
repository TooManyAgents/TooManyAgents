package toomanyagents.stations;

import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.bus.api.IEventBus;
import net.minecraft.world.InteractionResult;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import toomanyagents.wards.GuardianWardBlock;

/**
 * Station and project blocks, their items, the summoning bow, and the rules for changing them: anyone breaks any of
 * them, an occupied station leaving its agent without one; only its placer configures a station or project block.
 */
public final class Stations {
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("too_many_agents");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("too_many_agents");
    private static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, "too_many_agents");
    private static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(Registries.ENTITY_TYPE, "too_many_agents");
    private static final DeferredRegister.DataComponents COMPONENTS = DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, "too_many_agents");

    public static final DeferredBlock<StationBlock> STATION = BLOCKS.registerBlock("station", StationBlock::new, /*? if >=1.21.2 {*/ () -> /*?}*/ BlockBehaviour.Properties.of()
        .noOcclusion().lightLevel(state -> state.getValue(StationBlock.STATUS) == StationBlock.Status.OCCUPIED ? 7 : 0)
        .mapColor(MapColor.STONE).requiresCorrectToolForDrops().strength(3.0F, 3_600_000F).sound(BlockSoundSets.STONE)
        .pushReaction(PushReaction.IMMOVEABLE));
    public static final DeferredBlock<ProjectBlock> PROJECT = BLOCKS.registerBlock("project_block", ProjectBlock::new, /*? if >=1.21.2 {*/ () -> /*?}*/ BlockBehaviour.Properties.of()
        .noOcclusion().lightLevel(state -> state.getValue(ProjectBlock.LINKED) ? 7 : 0)
        .mapColor(MapColor.STONE).requiresCorrectToolForDrops().strength(3.0F, 6.0F).sound(BlockSoundSets.STONE));
    //? if >=1.21.2 {
    public static final DeferredItem<StationItem> STATION_ITEM = ITEMS.registerItem("station", properties -> new StationItem(STATION.get(), properties), Item.Properties::useBlockDescriptionPrefix);
    //?} else
    //public static final DeferredItem<StationItem> STATION_ITEM = ITEMS.register("station", () -> new StationItem(STATION.get(), new Item.Properties()));
    public static final DeferredItem<BlockItem> PROJECT_ITEM = ITEMS.registerSimpleBlockItem(PROJECT);
    public static final DeferredItem<SummoningBow> SUMMONING_BOW = ITEMS.registerItem("summoning_bow", properties -> new SummoningBow(properties, true), /*? if >=1.21.2 {*/ () -> /*?}*/ new Item.Properties().stacksTo(1));
    public static final DeferredItem<SummoningBow> SPAWN_BOW = ITEMS.registerItem("spawn_bow", properties -> new SummoningBow(properties, false), /*? if >=1.21.2 {*/ () -> /*?}*/ new Item.Properties().stacksTo(1));
    public static final List<DeferredItem<SummoningBow>> BOWS = List.of(SUMMONING_BOW, SPAWN_BOW);
    private static final DeferredRegister<ParticleType<?>> PARTICLES = DeferredRegister.create(Registries.PARTICLE_TYPE, "too_many_agents");
    /** Crackles where a new agent will stand, in its project's color; see the client's SpawnStar. */
    public static final DeferredHolder<ParticleType<?>, ParticleType<ColorParticleOption>> SPAWN_SPARK = colored("spawn_spark");
    /** Drifts up from a ghost's feet, in its project's color. */
    public static final DeferredHolder<ParticleType<?>, ParticleType<ColorParticleOption>> SPAWN_STAR = colored("spawn_star");
    /** A mote of light off a Wisp's hand; see the client's WispMote. */
    public static final DeferredHolder<ParticleType<?>, ParticleType<ColorParticleOption>> WISP_MOTE = colored("wisp_mote");
    public static final DeferredHolder<EntityType<?>, EntityType<SummoningOrb>> SUMMONING_ORB = ENTITIES.register("summoning_orb",
        () -> EntityType.Builder.<SummoningOrb>of(SummoningOrb::new, MobCategory.MISC).sized(0.25F, 0.25F)
            .clientTrackingRange(4).updateInterval(10).noSave().noSummon().build(toomanyagents.Compat.entityId("summoning_orb")));
    //? if >=1.21.2 {
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<StationBlockEntity>> STATION_ENTITY = BLOCK_ENTITIES.register("station",
        () -> new BlockEntityType<>(StationBlockEntity::new, STATION.get()));
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ProjectBlockEntity>> PROJECT_ENTITY = BLOCK_ENTITIES.register("project_block",
        () -> new BlockEntityType<>(ProjectBlockEntity::new, PROJECT.get()));
    //?} else {
    /*public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<StationBlockEntity>> STATION_ENTITY = BLOCK_ENTITIES.register("station",
        () -> BlockEntityType.Builder.of(StationBlockEntity::new, STATION.get()).build(null));
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ProjectBlockEntity>> PROJECT_ENTITY = BLOCK_ENTITIES.register("project_block",
        () -> BlockEntityType.Builder.of(ProjectBlockEntity::new, PROJECT.get()).build(null));
    *///?}
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<Station>> STATION_DATA = COMPONENTS.registerComponentType("station",
        builder -> builder.persistent(Station.CODEC).networkSynchronized(Station.STREAM_CODEC));
    /** Whose a station item's settings are: anyone else who holds it keeps only what every player sees of the station. */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<UUID>> STATION_OWNER = COMPONENTS.registerComponentType("station_owner",
        builder -> builder.persistent(net.minecraft.core.UUIDUtil.CODEC).networkSynchronized(net.minecraft.core.UUIDUtil.STREAM_CODEC));
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<SummoningBow.Settings>> BOW_DATA = COMPONENTS.registerComponentType("summoning_bow",
        builder -> builder.persistent(SummoningBow.Settings.CODEC).networkSynchronized(SummoningBow.Settings.STREAM_CODEC));

    private static final DeferredRegister<net.minecraft.world.inventory.MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, "too_many_agents");
    public static final DeferredHolder<net.minecraft.world.inventory.MenuType<?>, net.minecraft.world.inventory.MenuType<StationItemMenu>> ITEM_MENU =
        MENUS.register("station_item", () -> net.neoforged.neoforge.common.extensions.IMenuTypeExtension.create((id, inventory, opened) -> new StationItemMenu(Stations.ITEM_MENU.get(), id, inventory, opened)));
    public static final DeferredHolder<net.minecraft.world.inventory.MenuType<?>, net.minecraft.world.inventory.MenuType<StationItemMenu>> PROJECT_MENU =
        MENUS.register("project_block", () -> net.neoforged.neoforge.common.extensions.IMenuTypeExtension.create((id, inventory, opened) -> new StationItemMenu(Stations.PROJECT_MENU.get(), id, inventory, opened)));

    private Stations() {}

    private static DeferredHolder<ParticleType<?>, ParticleType<ColorParticleOption>> colored(String name) {
        return PARTICLES.register(name, () -> new ParticleType<ColorParticleOption>(false) {
            @Override public com.mojang.serialization.MapCodec<ColorParticleOption> codec() { return ColorParticleOption.codec(this); }
            @Override public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, ColorParticleOption> streamCodec() {
                return ColorParticleOption.streamCodec(this);
            }
        });
    }

    public static void register(IEventBus modBus) {
        MENUS.register(modBus);
        BLOCKS.register(modBus);
        // The summoning rod became the bow: rods already in worlds load as bows.
        ITEMS.addAlias(Identifier.fromNamespaceAndPath("too_many_agents", "summoning_rod"), SUMMONING_BOW.getId());
        COMPONENTS.addAlias(Identifier.fromNamespaceAndPath("too_many_agents", "summoning_rod"), BOW_DATA.getId());
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        ENTITIES.register(modBus);
        COMPONENTS.register(modBus);
        PARTICLES.register(modBus);
        modBus.addListener((BuildCreativeModeTabContentsEvent event) -> {
            if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) BOWS.forEach(event::accept);
            if (event.getTabKey() != CreativeModeTabs.FUNCTIONAL_BLOCKS) return;
            event.accept(STATION_ITEM);
            event.accept(PROJECT_ITEM);
        });
        // Using one opens its screen on the player's client, never the block's vanilla use.
        toomanyagents.Contained.listen(PlayerInteractEvent.RightClickBlock.class, event -> {
            if (event.getLevel().isClientSide() || !opensScreen(event)) return;
            event.setCancellationResult(InteractionResult.SUCCESS);
            event.setCanceled(true);
        });
        // Each player places only so many stations, as the world's rules say.
        toomanyagents.Contained.listen(BlockEvent.EntityPlaceEvent.class, event -> {
            if (!(event.getLevel() instanceof ServerLevel level) || event.getEntity() == null || machine(event.getEntity())) return;
            String refusal = placeRefusal(level, event.getPos(), event.getPlacedBlock().getBlock(), actor(event.getEntity()));
            if (refusal == null) return;
            event.setCanceled(true);
            if (!(event.getEntity() instanceof ServerPlayer player)) return;
            toomanyagents.Compat.tell(player, Component.literal(refusal), true);
            // The client already took the station from its hand; the server's count never changed, so send it again.
            player.containerMenu.sendAllDataToRemote();
        });
        // Only chunks that hold a station: players exploring load many.
        toomanyagents.Contained.listen(ChunkEvent.Load.class, event -> {
            if (event.getLevel() instanceof ServerLevel level && StationIndex.mayHold(level, event.getChunk().getPos()))
                level.getServer().execute(() -> StationIndex.get(level.getServer()).chunkLoaded(level, event.getChunk().getPos()));
        });
    }

    /** Whether the click opens a station, project block or ward's screen: not when sneaking, nor dipping a bow into a project block. */
    public static boolean opensScreen(PlayerInteractEvent.RightClickBlock event) {
        var block = event.getLevel().getBlockState(event.getPos()).getBlock();
        if (!(block instanceof StationBlock || block instanceof ProjectBlock || block instanceof GuardianWardBlock)) return false;
        // A ward's buttons switch it rather than opening its screen.
        if (GuardianWardBlock.onButton(event.getLevel().getBlockState(event.getPos()), event.getPos(), event.getHitVec())) return false;
        return !event.getEntity().isShiftKeyDown() && !(block instanceof ProjectBlock && event.getItemStack().getItem() instanceof SummoningBow);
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
        String dimension = level.dimension().identifier().toString();
        var index = StationIndex.get(server);
        long placed = index.entries().stream().filter(entry -> !(entry.pos().equals(pos) && entry.dimension().equals(dimension))
            && player.equals(entry.owner())).count();
        int most = toomanyagents.AgentRules.limit(server, toomanyagents.AgentRules.STATIONS);
        return placed < most ? null : limitReached(most, most == 1 ? "station" : "stations", "agentStationsPerPlayer");
    }

    /** "This world allows 64 stations per player.", short enough for the action bar. The rule is logged. */
    public static String limitReached(int most, String things, String rule) {
        com.mojang.logging.LogUtils.getLogger().info("Refused: at most {} {} per player (gamerule {})", most, things, rule);
        return "This world allows " + most + " " + things + " per player.";
    }

    // The player whose own client runs this game, and so hosts any world it opens. Never set on a dedicated server.
    private static volatile GameProfile hostPlayer;

    /** Called once by the client: its own player hosts the worlds it opens. */
    public static void hostedBy(GameProfile player) { hostPlayer = player; }

    /** The player hosting the server from their client, or null for a dedicated server, which has no host player. */
    public static UUID host(MinecraftServer server) {
        var player = hostPlayer;
        return player == null || server != null && server.isDedicatedServer() ? null : /*? if >=1.21.9 {*/ player.id() /*?} else {*/ /*player.getId()*//*?}*/;
    }

    public static boolean isHost(MinecraftServer server, UUID player) {
        return player != null && player.equals(host(server));
    }

    /** Whose a body is, from the player id saved as text with it: blank is no one's (null), as is text that isn't a player id. */
    public static UUID owner(String saved) {
        if (saved.isBlank()) return null;
        try { return UUID.fromString(saved); } catch (IllegalArgumentException invalid) { return new UUID(0, 0); }
    }

    /** Whether player is owner, as owner() gives it. No player owns what is no one's. */
    public static boolean owns(UUID player, UUID owner) { return player != null && player.equals(owner); }

    /**
     * Configuring something owner placed, here a station, project block or screen, named name or blank: null when player
     * placed it, else why not, "Desk is beta's station.". Only its placer configures it, since
     * its project lives in their BB.
     */
    public static String refusal(MinecraftServer server, UUID player, UUID owner, String thing, String name) {
        if (owns(player, owner)) return null;
        String who = ownerName(server, owner);
        String what = name.isBlank() ? "This " + thing : name;
        if (owner == null) return what + " has no owner. Break it and place your own.";
        return name.isBlank() ? what + " is " + who + "'s." : what + " is " + who + "'s " + thing + ".";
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
        if (isHost(server, owner)) return hostName();
        var online = server.getPlayerList().getPlayer(owner);
        if (online != null) return online.getScoreboardName();
        //? if >=1.21.9 {
        var cached = server.services().nameToIdCache().get(owner).orElse(null);
        return cached != null ? cached.name() : "another player";
        //?} else {
        /*var cached = server.getProfileCache() == null ? null : server.getProfileCache().get(owner).orElse(null);
        return cached != null ? cached.getName() : "another player";
        *///?}
    }

    /** The host player's name, or blank on a dedicated server. */
    public static String hostName(MinecraftServer server) {
        return host(server) == null ? "" : hostName();
    }

    private static String hostName() {
        //? if >=1.21.9 {
        return hostPlayer.name();
        //?} else
        //return hostPlayer.getName();
    }
}
