package toomanyagents.stations;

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
import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import toomanyagents.ProjectColor;
import toomanyagents.wards.WardBlock;
import toomanyagents.wards.Wards;

/**
 * Station and project blocks, their items, the summoning rod, and the rules for changing them: an occupied station
 * can't be broken. Whoever placed a station, project block or ward, the host or an operator may break it; only its
 * placer configures a station or project block.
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
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterMenuScreensEvent event) ->
            { event.register(ITEM_MENU.get(), toomanyagents.ui.BlockScreen::new); event.register(PROJECT_MENU.get(), toomanyagents.ui.BlockScreen::new); });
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
        modBus.addListener((RegisterColorHandlersEvent.Block event) -> {
            event.register((state, level, pos, tint) -> tint == 0 && state.getValue(ProjectBlock.LINKED)
                && level != null && pos != null && level.getBlockEntity(pos) instanceof ProjectBlockEntity block && !block.color().isEmpty()
                    ? ProjectColor.worldRgb(block.color()) : 0x3C3F45, PROJECT.get());
            event.register((state, level, pos, tint) -> tint == 0 && level != null && pos != null
                && level.getBlockEntity(pos) instanceof StationBlockEntity block
                    ? ProjectColor.worldRgb(block.projectColor()) : 0xFFFFFF, STATION.get());
        });
        modBus.addListener((RegisterColorHandlersEvent.Item event) -> {
            event.register((stack, tint) -> tint == 0 ? 0x3C3F45 : 0xFFFFFF, PROJECT_ITEM.get());
            event.register(SummoningRod::tint, SUMMONING_ROD.get());
        });
        // Players and agents alike break blocks through this event, in every game mode.
        NeoForge.EVENT_BUS.addListener((BlockEvent.BreakEvent event) -> {
            String refusal = event.getLevel() instanceof ServerLevel level ? breakRefusal(level, event.getPos(), actor(event.getPlayer())) : null;
            if (refusal == null && StationBlock.occupied(event.getLevel(), event.getPos())) refusal = "Archive this station's agent before breaking it.";
            if (refusal == null) return;
            event.setCanceled(true);
            // A creative client already predicted the break; resend the block and its occupant.
            if (event.getLevel() instanceof Level level) level.sendBlockUpdated(event.getPos(), event.getState(), event.getState(), Block.UPDATE_CLIENTS);
            event.getPlayer().displayClientMessage(Component.literal(refusal), true);
        });
        NeoForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
            if (event.getLevel() instanceof ServerLevel level) level.getServer().execute(() -> StationIndex.get(level.getServer()).chunkLoaded(level, event.getChunk().getPos()));
        });
    }

    /** Who acts for an entity: a player, or an agent's owner. Null is the host. */
    public static UUID actor(Entity entity) {
        return entity instanceof toomanyagents.AgentHands hands ? hands.owner() : entity instanceof Player player ? player.getUUID() : null;
    }

    public static boolean isHost(MinecraftServer server, UUID player) {
        var host = server.getSingleplayerProfile();
        return player == null || host != null && player.equals(host.getId());
    }

    /**
     * Configuring: null when player placed it, else whose it is, such as "beta's station". Only its placer configures a
     * station or project block, since its project lives in their BB. A null player or placer is the host.
     */
    public static String refusal(MinecraftServer server, UUID player, UUID placer, String thing) {
        return owns(server, player, placer) ? null : ownerName(server, placer) + "'s " + thing;
    }

    /** Whether player placed it. A null player or placer is the host. */
    public static boolean owns(MinecraftServer server, UUID player, UUID placer) {
        return isHost(server, player) ? isHost(server, placer) : player.equals(placer);
    }

    /** Breaking something placer placed: as for a station, its placer, the host or an operator. */
    public static String breakRefusal(MinecraftServer server, UUID player, UUID placer, String thing) {
        return operates(server, player) ? null : refusal(server, player, placer, thing);
    }

    /** The host, whose world it is, or an operator. */
    private static boolean operates(MinecraftServer server, UUID player) {
        if (isHost(server, player)) return true;
        var online = server.getPlayerList().getPlayer(player);
        return online != null && online.hasPermissions(2);
    }

    /**
     * Configuring the station, project block or ward at pos, or null for any other block. A ward has no project, so the
     * host or an operator may configure it too, as when breaking.
     */
    public static String refusal(ServerLevel level, BlockPos pos, UUID player) {
        return level.getBlockState(pos).getBlock() instanceof WardBlock ? breakRefusal(level, pos, player) : placerRefusal(level, pos, player);
    }

    /** Breaking the station, project block or ward at pos: its placer, the host (it is their world) or an operator. Null for any other block. */
    public static String breakRefusal(ServerLevel level, BlockPos pos, UUID player) {
        return operates(level.getServer(), player) ? null : placerRefusal(level, pos, player);
    }

    /** Null when player placed the station, project block or ward at pos, or it is any other block; else whose it is. */
    private static String placerRefusal(ServerLevel level, BlockPos pos, UUID player) {
        var server = level.getServer();
        var block = level.getBlockEntity(pos);
        if (block instanceof StationBlockEntity station) return refusal(server, player, StationIndex.get(server).owner(station.station().id()), "station");
        if (block instanceof ProjectBlockEntity project) return refusal(server, player, project.owner(), "project block");
        if (level.getBlockState(pos).getBlock() instanceof WardBlock) return refusal(server, player, Wards.get(server).owner(level, pos), "ward");
        return null;
    }

    /** Whose a thing is, by name: the host's, an online player's, or one the server has seen. */
    public static String ownerName(MinecraftServer server, UUID owner) {
        if (isHost(server, owner)) return server.getSingleplayerProfile() != null ? server.getSingleplayerProfile().getName() : "The host";
        var online = server.getPlayerList().getPlayer(owner);
        if (online != null) return online.getGameProfile().getName();
        var cached = server.getProfileCache() == null ? null : server.getProfileCache().get(owner).orElse(null);
        return cached != null ? cached.getName() : "Another player";
    }
}
