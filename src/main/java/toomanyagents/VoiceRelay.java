package toomanyagents;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.HandlerThread;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Voices between the players of a world, over the game's own connection. Each client sends the world's host what its
 * player says, and what the agent they are talking with says; the host passes it to the players near enough to hear it.
 * This is the message and the host's end. The clients' end is {@link Nearby}.
 */
final class VoiceRelay {
    /** 20 ms of a voice, as Opus, and whose: a player, or an agent's body. */
    record Frame(UUID who, byte[] opus) implements CustomPacketPayload {
        static final Type<Frame> TYPE = new Type<>(Identifier.fromNamespaceAndPath("too_many_agents", "speech"));
        static final StreamCodec<RegistryFriendlyByteBuf, Frame> CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, Frame::who, ByteBufCodecs.byteArray(MOST_BYTES), Frame::opus, Frame::new);
        @Override public Type<Frame> type() { return TYPE; }
    }

    /** Where a voice comes from or is heard, as of the last tick. owner: the player it belongs to, their own for a player. */
    private record Place(UUID owner, ServerPlayer player, ResourceKey<Level> dimension, Vec3 at) {}

    /** How many frames a client may send: a burst, then this many a second, enough for its player and their agent at once. */
    private static final class Allowance {
        private static final double BURST = 100, RATE = 110;
        private double left = BURST;
        private long refilled = System.nanoTime();

        synchronized boolean take() {
            long now = System.nanoTime();
            left = Math.min(BURST, left + (now - refilled) / 1e9 * RATE);
            refilled = now;
            if (left < 1) return false;
            left--;
            return true;
        }
    }

    static final int MOST_BYTES = 400;
    // How far away a voice is passed on: a little past where it has faded to nothing, as places are a tick old.
    private static volatile double reach;
    /** Takes each voice the host sends, on a client. */
    static volatile Consumer<Frame> fromHost = frame -> {};
    // Read on the network threads.
    private static volatile Map<UUID, Place> places = Map.of();

    /** The world closed. */
    static void stopped() { places = Map.of(); }
    private static final Map<UUID, Allowance> allowances = new ConcurrentHashMap<>();

    private VoiceRelay() {}

    static void register(IEventBus modBus, String version) {
        modBus.addListener((RegisterPayloadHandlersEvent event) -> event.registrar(version).optional().executesOn(HandlerThread.NETWORK)
            //? if >=26.3 {
            .playBidirectional(Frame.TYPE, Frame.CODEC, VoiceRelay::receive, VoiceRelay::receive));
            //?} else
            //.playBidirectional(Frame.TYPE, Frame.CODEC, VoiceRelay::receive));
        Contained.listen(PlayerEvent.PlayerLoggedOutEvent.class, event -> allowances.remove(event.getEntity().getUUID()));
    }

    /** Server thread: notes where everyone stands, while there is more than one player to hear anything. */
    static void tick(MinecraftServer server) {
        var players = server.getPlayerList().getPlayers();
        if (players.size() < 2) { places = Map.of(); return; }
        reach = AgentRules.voiceReach(AgentRules.limit(server, AgentRules.VOICE_DISTANCE)) + 4;
        var now = new HashMap<UUID, Place>();
        for (var player : players) now.put(player.getUUID(), place(player.getUUID(), player, player));
        for (var id : AgentLocations.get(server).entries.keySet()) for (var level : server.getAllLevels())
            if (level.getEntity(id) instanceof Entity body && TooManyAgents.game.ownerId(body) instanceof UUID owner) now.put(id, place(owner, null, body));
        places = now;
    }

    private static Place place(UUID owner, ServerPlayer player, Entity entity) { return new Place(owner, player, entity.level().dimension(), entity.position()); }

    private static void receive(Frame frame, IPayloadContext context) {
        if (context.flow() == PacketFlow.CLIENTBOUND) { fromHost.accept(frame); return; }
        if (!(context.player() instanceof ServerPlayer from)) return;
        if (!allowances.computeIfAbsent(from.getUUID(), id -> new Allowance()).take()) return;
        var places = VoiceRelay.places;
        double reach = VoiceRelay.reach;
        boolean everywhere = Double.isInfinite(reach);
        // Their own voice, or that of an agent of theirs.
        var source = places.get(frame.who());
        if (source == null || !source.owner().equals(from.getUUID())) return;
        for (var ear : places.values()) {
            if (ear.player() == null || ear.player() == from || !ear.player().connection.hasChannel(Frame.TYPE)) continue;
            if (!everywhere && (!ear.dimension().equals(source.dimension()) || ear.at().distanceToSqr(source.at()) > reach * reach)) continue;
            // An agent's voice reaches those its player shares its speech with, as its chat does.
            if (source.player() == null && !TooManyAgents.game.hears(source.owner(), ear.owner())) continue;
            PacketDistributor.sendToPlayer(ear.player(), frame);
        }
    }
}
