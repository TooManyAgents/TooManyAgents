package toomanyagents;

import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

/**
 * The world side, on any server: the mod's blocks, items, bodies and rules, and the world its players' agents reach.
 * A dedicated server is only this; a client adds the player's own half (TooManyAgentsClient).
 */
@Mod("too_many_agents")
public final class TooManyAgents {
    /**
     * The format of everything this mod saves, in worlds and on this computer. Raise it only when a saved shape
     * changes in a way older versions can't read, and upgrade older records when loading them.
     */
    public static final int SAVE_FORMAT = 2;
    /** A record saved by a newer version. It is written back as it was, so a downgrade can't strip what it doesn't know. */
    public static boolean newer(net.minecraft.nbt.CompoundTag tag) { return Nbt.integer(tag, "format", 0) > SAVE_FORMAT; }
    public static final String NEWER_FORMAT = "A newer version of Too Many Agents saved this world's agents. Update the mod to use them here.";

    /** The mod's GitHub repository, such as "owner/name". It is set once, in bb-plugin/package.json. */
    public static String repository() {
        var info = net.neoforged.fml.ModList.get().getModContainerById("too_many_agents").orElseThrow().getModInfo();
        return String.valueOf(info.getModProperties().get("repository"));
    }

    /** A page of the mod's GitHub repository, such as "issues", or the repository itself when blank. */
    public static java.net.URI github(String page) {
        return java.net.URI.create("https://github.com/" + repository() + (page.isEmpty() ? "" : "/" + page));
    }

    /** Where to support the mod, on Ko-fi. */
    public static final java.net.URI SUPPORT = java.net.URI.create("https://ko-fi.com/spudfield");

    /** Decodes a saved record whose bad fields fall back to their defaults, with a warning, instead of losing the whole record. */
    public static <A> Codec<A> tolerant(Codec<A> codec) {
        return Codec.of(codec, new Decoder<A>() {
            @Override public <T> DataResult<Pair<A, T>> decode(DynamicOps<T> ops, T input) {
                var result = codec.decode(ops, input);
                var partial = result.isError() ? result.resultOrPartial() : Optional.<Pair<A, T>>empty();
                if (partial.isEmpty()) return result;
                LOG.warn("Reset unreadable saved fields to their defaults: {}", result.error().orElseThrow().message());
                return DataResult.success(partial.get());
            }
        });
    }
    private static final Logger LOG = LogUtils.getLogger();
    private record WorldSession(MinecraftServer server, String id) {}
    private static final AtomicReference<WorldSession> session = new AtomicReference<>();
    /** The world as this game's server runs it, and as guests reach it over the link. */
    static final GameAccess game = new GameAccess(TooManyAgents::server, TooManyAgents::session, () -> TooManyAgents.paused);
    static final WorldServer worldServer = new WorldServer(game, TooManyAgents::server, TooManyAgents::session);
    /** Whether the hosting client has paused the game; a dedicated server never pauses. Until a client says, it is. */
    static volatile boolean paused = !FMLEnvironment.getDist().isDedicatedServer();
    /** Told each world session that ends, on the server thread: the hosting client's agents leave it. */
    static volatile java.util.function.Consumer<String> worldClosed = session -> {};

    /** The server running a world session now, or null. */
    static MinecraftServer server() {
        var current = session.get();
        return current == null ? null : current.server();
    }

    /** The running server's world session, or null. */
    static String session() {
        var current = session.get();
        return current == null ? null : current.id();
    }

    public TooManyAgents(IEventBus modBus, ModContainer container) {
        // A server has no screen: the camera's labels must not start the desktop toolkit, whose threads can keep it from exiting.
        if (FMLEnvironment.getDist().isDedicatedServer()) System.setProperty("java.awt.headless", "true");
        AgentRules.register(modBus);
        AgentInventoryMenu.MENUS.register(modBus);
        BodyFishingHook.ENTITIES.register(modBus);
        toomanyagents.mobs.Mobs.register(modBus);
        toomanyagents.screens.Screens.register(modBus);
        toomanyagents.stations.Stations.register(modBus);
        toomanyagents.wards.Wards.register(modBus);
        Link.register(modBus, container.getModInfo().getVersion().toString());
        VoiceRelay.register(modBus, container.getModInfo().getVersion().toString());
        toomanyagents.screens.ScreenStream.register(modBus, container.getModInfo().getVersion().toString());
        if (FMLEnvironment.getDist().isDedicatedServer()) {
            ClientAssets.register(container);
            toomanyagents.screens.ScreenStream.relays = ClientAssets::relayLiveScreens;
        }
        Contained.listen(net.neoforged.neoforge.event.level.ExplosionEvent.Detonate.class, AgentEdits::explosion);
        RemoteChunks.register(modBus);
        // Once a server has stopped, nothing of it is kept; and a server that crashed never said it was stopping.
        Contained.listen(net.neoforged.neoforge.event.server.ServerStoppedEvent.class, event -> forgetServer());
        Contained.listen(net.neoforged.neoforge.event.server.ServerAboutToStartEvent.class, event -> forgetServer());
        Contained.listen(ServerStartedEvent.class, TooManyAgents::serverStarted);
        Contained.listen(ServerStoppingEvent.class, TooManyAgents::serverStopping);
        Contained.listen(ServerTickEvent.Post.class, TooManyAgents::serverTick);
        Contained.listen(net.neoforged.bus.api.EventPriority.LOWEST, false, net.neoforged.neoforge.event.ServerChatEvent.class, event -> {
                if (!event.isCanceled()) game.publicChat(event.getPlayer(), event.getMessage());
            });
        // A dead body drops what its agent carried, as a player does, not its species' loot.
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingDropsEvent.class, event -> {
            if (AgentRules.isAgent(event.getEntity())) event.setCanceled(true);
        });
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingExperienceDropEvent.class, event -> {
            if (AgentRules.isAgent(event.getEntity())) event.setCanceled(true);
        });
        // A body stays the species it was made as: lightning, drowning or growing up never turns it into another mob.
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingConversionEvent.Pre.class, event -> {
            if (AgentRules.isAgent(event.getEntity())) event.setCanceled(true);
        });
        // A world anyone joins from another client is shared from then on.
        Contained.listen(net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent.class, event -> {
            var server = event.getEntity().level().getServer();
            if (server != null && !toomanyagents.stations.Stations.isHost(server, event.getEntity().getUUID())) WorldState.joined(server);
        });
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingEvent.LivingJumpEvent.class, event -> {
            if (!event.getEntity().level().isClientSide()) game.bodyJumped(event.getEntity());
        });
        // Last, so an attack another listener cancels (the summoning bow's) doesn't push.
        Contained.listen(net.neoforged.bus.api.EventPriority.LOWEST, false, net.neoforged.neoforge.event.entity.player.AttackEntityEvent.class, event -> {
            if (!event.getEntity().level().isClientSide()) game.punched(event.getEntity(), event.getTarget());
        });
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent.class, event -> {
            if (!event.getEntity().level().isClientSide()) game.shieldBlocked(event);
        });
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingUseTotemEvent.class, event -> game.useTotem(event));
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent.class, event -> game.changeTarget(event));
        Contained.listen(ScriptForcedMoveEvent.class, event -> game.forcedMoveAttempt(event));
        Contained.listen(ScriptBlockEvent.class, event -> game.blockEvent(event));
        Contained.listen(ScriptChunkChangeEvent.class, event -> game.chunkChange(event));
        Contained.listen(ScriptContainerOpenersEvent.class, event -> game.containerOpeners(event));
        Contained.listen(ScriptParticleEvent.class, event -> game.particleEvent(event));
        Contained.listen(ScriptEntitySignalEvent.class, event -> game.entitySignal(event));
        Contained.listen(ScriptCollectionEvent.class, event -> game.collectionEvent(event));
        // Last, so a script hears a sound as it is finally played, and none another mod silenced.
        Contained.listen(net.neoforged.bus.api.EventPriority.LOWEST, false, net.neoforged.neoforge.event.PlayLevelSoundEvent.class, event -> game.soundEvent(event));
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post.class, event -> {
            if (event.getEntity().level().isClientSide()) return;
            game.bodyHurt(event);
            game.entityEvent("entityHurt", event.getEntity(), event.getSource().getEntity(), null);
        });
        // Last, so a death another mod cancels never reaches the body's drops and respawn.
        Contained.listen(net.neoforged.bus.api.EventPriority.LOWEST, true, net.neoforged.neoforge.event.entity.living.LivingDeathEvent.class, event -> game.deathEvent(event));
        Contained.listen(net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent.Post.class, event ->
            game.entityEvent("playerCollect", event.getPlayer(), event.getItemEntity(), event.getOriginalStack()));
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent.Finish.class, event -> {
            if (!event.getEntity().level().isClientSide()) game.nativeUseFinished(event);
        });
        Contained.listen(net.neoforged.neoforge.entity.XpOrbTargetingEvent.class, AgentPresence::orbTargeting);
        Contained.listen(net.neoforged.neoforge.event.entity.living.LivingConversionEvent.Post.class, AgentHands::cured);
        Contained.listen(EntityJoinLevelEvent.class, TooManyAgents::entityJoined);
        Contained.listen(EntityLeaveLevelEvent.class, TooManyAgents::entityLeft);
        Contained.listen(EntityTravelToDimensionEvent.class, TooManyAgents::entityChangingDimension);
        Contained.listen(MobDespawnEvent.class, TooManyAgents::despawn);
        Contained.listen(LivingIncomingDamageEvent.class, TooManyAgents::incomingDamage);
    }

    private static void despawn(MobDespawnEvent event) {
        if (AgentRules.isAgent(event.getEntity())) {
            event.setResult(MobDespawnEvent.Result.DENY);
        }
    }

    private static void incomingDamage(LivingIncomingDamageEvent event) {
        if (!AgentRules.isAgent(event.getEntity())) return;
        game.incomingDamage(event);
    }

    private static void entityJoined(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (event.getEntity() instanceof net.minecraft.world.entity.item.ItemEntity item && !event.loadedFromDisk() && copiedFromBody(item)) {
            event.setCanceled(true);
            return;
        }
        game.restoreBody(event.getEntity());
    }

    /**
     * A body only shows what its agent holds and wears; the items stay in the agent's hands, which drop them. So an item
     * the body throws itself, or one made of the very stack it shows, as some mobs spit out what they hold when hit, is a copy.
     */
    private static boolean copiedFromBody(net.minecraft.world.entity.item.ItemEntity item) {
        if (item.getOwner() instanceof net.minecraft.world.entity.LivingEntity owner && AgentRules.isAgent(owner)) return true;
        var stack = item.getItem();
        for (var body : item.level().getEntitiesOfClass(net.minecraft.world.entity.Mob.class, item.getBoundingBox().inflate(4), AgentRules::isAgent))
            for (var slot : net.minecraft.world.entity.EquipmentSlot.values()) if (body.getItemBySlot(slot) == stack) return true;
        return false;
    }

    private static void entityLeft(EntityLeaveLevelEvent event) {
        game.bodyLeft(event.getEntity());
    }

    private static void entityChangingDimension(EntityTravelToDimensionEvent event) {
        game.changingDimension(event.getEntity(), event.getDimension());
    }

    private static void serverStarted(ServerStartedEvent event) {
        session.set(new WorldSession(event.getServer(), UUID.randomUUID().toString()));
        if (ClientAssets.off()) LOG.warn(ClientAssets.OFF);
        else CameraCapture.prepare(event.getServer().overworld());
    }

    /** Drops everything the mod keeps of a server outside it, so a stopped one isn't held until the next. */
    private static void forgetServer() {
        AgentHands.stopped();
        ScriptChunkChangeEvent.stopped();
        toomanyagents.stations.StationIndex.stopped();
        toomanyagents.screens.ScreenTools.stopped();
        toomanyagents.wards.Wards.stopped();
        worldServer.stopped();
        AgentPresence.stopped();
        VoiceRelay.stopped();
    }

    private static void serverStopping(ServerStoppingEvent event) {
        var current = session.get();
        if (current != null && current.server() == event.getServer()) {
            session.compareAndSet(current, null);
            game.stopped(event.getServer());
            forgetServer();
            worldClosed.accept(current.id());
        }
        LocalState.flush();
    }

    private static void serverTick(ServerTickEvent.Post event) {
        game.tick(event.getServer());
        worldServer.tick(event.getServer());
        VoiceRelay.tick(event.getServer());
        if (DevelopmentWorld.ENABLED) DevelopmentChecks.tick(event.getServer());
    }
}
