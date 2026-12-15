package toomanyagents;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.Nullable;

/**
 * Where Minecraft looks for players near something, a world agent's body counts as one: for spawning, despawning and
 * random ticks, trial spawners and vaults, patrols, phantoms, raids, the dragon and animals that follow held food.
 * GameAccess reports the bodies each tick; the next tick's checks see them. Where Minecraft needs a player object, it
 * gets the body's stand-in.
 */
public final class AgentPresence {
    /**
     * A fake player where a body stands, in its agent's game mode and with its time since rest, which only those checks
     * see. It has the hands' id, so what Minecraft records of a player, such as a vault's reward, is the agent's either way.
     */
    public static final class StandIn extends FakePlayer {
        public final Mob body;
        private boolean mortal;

        private StandIn(Mob body) {
            super((ServerLevel) body.level(), AgentHands.profile(body));
            this.body = body;
        }

        /** Patrols and phantoms come only for agents that can be hurt: the rest would bring them to the players nearby. */
        public boolean mortal() { return mortal; }
    }

    /** How far, in chunks, a player makes chunks spawn mobs, and so raises the mob cap. */
    private static final int SPAWN_CHUNKS = 8;
    private static final String SINCE_REST = "too_many_agents_since_rest";
    /** When a level's spawning chunks haven't been counted since its bodies last moved. */
    private static final long NEVER = Long.MIN_VALUE;

    /** A level's bodies, and the chunks near them, rebuilt only when one moves to another chunk. */
    private static final class Present {
        final List<StandIn> standIns = new ArrayList<>();
        final LongArrayList at = new LongArrayList();
        long[] nearFrom = new long[0];
        final LongOpenHashSet near = new LongOpenHashSet();
        long countedAt = NEVER;
        int spawnChunks;
    }

    private static final Map<ServerLevel, Present> levels = new HashMap<>();
    // Kept from tick to tick while the body is seen: a fake player is a whole server player.
    private static Map<Mob, StandIn> standIns = new HashMap<>(), last = new HashMap<>();

    private AgentPresence() {}

    static void begin() {
        last = standIns;
        standIns = new HashMap<>();
        levels.values().forEach(level -> { level.standIns.clear(); level.at.clear(); });
    }

    /** A world agent's body, this tick. */
    static void observe(Mob body, GameAccess.AgentState state) {
        if (!state.minecraftAccess() || !(body.level() instanceof ServerLevel level)) return;
        var data = body.getPersistentData();
        int sinceRest = body.isSleeping() ? 0 : Math.min(Integer.MAX_VALUE - 1, Nbt.integer(data, SINCE_REST, 0)) + 1;
        data.putInt(SINCE_REST, sinceRest);
        var standIn = last.get(body);
        if (standIn == null) standIn = new StandIn(body);
        standIns.put(body, standIn);
        standIn.setPos(body.getX(), body.getY(), body.getZ());
        // What the body holds, for the animals that follow held food.
        var holding = standIn.getInventory();
        holding.setItem(Compat.selectedSlot(holding), body.getMainHandItem());
        holding.setItem(net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND, body.getOffhandItem());
        var mode = state.mode().gameType();
        if (standIn.gameMode.getGameModeForPlayer() != mode) standIn.gameMode.changeGameModeForPlayer(mode);
        standIn.mortal = state.mode().mortal;
        standIn.getStats().setValue(standIn, Stats.CUSTOM.get(Stats.TIME_SINCE_REST), sinceRest);
        var present = levels.computeIfAbsent(level, ignored -> new Present());
        present.standIns.add(standIn);
        present.at.add(Compat.key(standIn.chunkPosition()));
    }

    static void finish() {
        levels.values().removeIf(level -> level.standIns.isEmpty());
        for (var level : levels.values()) {
            var at = level.at.toLongArray();
            Arrays.sort(at);
            if (Arrays.equals(at, level.nearFrom)) continue;
            level.nearFrom = at;
            level.near.clear();
            for (long chunk : at) {
                int cx = ChunkPos.getX(chunk), cz = ChunkPos.getZ(chunk);
                for (int x = cx - SPAWN_CHUNKS; x <= cx + SPAWN_CHUNKS; x++)
                    for (int z = cz - SPAWN_CHUNKS; z <= cz + SPAWN_CHUNKS; z++) level.near.add(ChunkPos.pack(x, z));
            }
            level.countedAt = NEVER;
        }
    }

    /** Vanilla resets a player's time since rest when they die. */
    static void died(Mob body) { body.getPersistentData().remove(SINCE_REST); }

    static void stopped() {
        levels.clear();
        standIns = new HashMap<>();
        last = new HashMap<>();
    }

    public static List<StandIn> standIns(ServerLevel level) {
        var present = levels.get(level);
        return present == null ? List.of() : present.standIns;
    }

    @Nullable public static StandIn standIn(Mob body) { return standIns.get(body); }

    /** These players and the stand-ins in their level that pass the test. */
    public static List<ServerPlayer> with(List<ServerPlayer> players, ServerLevel level, Predicate<? super StandIn> test) {
        List<ServerPlayer> all = players;
        var bodies = standIns(level);
        for (int i = 0; i < bodies.size(); i++) if (test.test(bodies.get(i))) {
            if (all == players) all = new ArrayList<>(players);
            all.add(bodies.get(i));
        }
        return all;
    }

    /** Whether a body passes this test, as the dragon fight asks of players in its arena. */
    public static boolean any(ServerLevel level, Predicate<? super Mob> test) {
        var bodies = standIns(level);
        for (int i = 0; i < bodies.size(); i++) if (test.test(bodies.get(i).body)) return true;
        return false;
    }

    /** Whether a body is within range of a point, as a spawner asks of players; a negative range is anywhere, as in vanilla. */
    public static boolean near(ServerLevel level, double x, double y, double z, double range) {
        var bodies = standIns(level);
        for (int i = 0; i < bodies.size(); i++) if (range < 0 || bodies.get(i).distanceToSqr(x, y, z) < range * range) return true;
        return false;
    }

    /** Whether a body is close enough to a chunk for it to spawn mobs and random tick. */
    public static boolean near(ServerLevel level, ChunkPos chunk) {
        var present = levels.get(level);
        return present != null && present.near.contains(Compat.key(chunk));
    }

    //? if >=26.3 {
    /** The chunks near a level's bodies. */
    public static it.unimi.dsi.fastutil.longs.LongSet nearChunks(ServerLevel level) {
        var present = levels.get(level);
        return present == null ? it.unimi.dsi.fastutil.longs.LongSets.EMPTY_SET : present.near;
    }
    //?}

    /** The stand-ins near a chunk, so each body has its own local mob cap, as a player does. */
    public static List<ServerPlayer> with(List<ServerPlayer> players, ServerLevel level, ChunkPos chunk) {
        if (!near(level, chunk)) return players;
        return with(players, level, standIn -> standIn.chunkPosition().getChessboardDistance(chunk) <= SPAWN_CHUNKS);
    }

    /**
     * The chunks near bodies that can spawn mobs and that players don't already count, which raise the level's mob cap as
     * a player's do, counted once a second. Only ticking chunks count: a body keeps fewer loaded than a player, and its
     * cap stays as dense.
     */
    public static int spawnChunks(ServerLevel level, LongPredicate counted) {
        var present = levels.get(level);
        if (present == null) return 0;
        long now = level.getGameTime();
        if (present.countedAt != NEVER && now - present.countedAt < 20) return present.spawnChunks;
        int count = 0;
        for (long chunk : present.near)
            if (!counted.test(chunk) && level./*? if >=26.3 {*/ canSpawnEntitiesInChunk /*?} else {*/ /*isNaturalSpawningAllowed*//*?}*/(Compat.chunk(chunk))) count++;
        present.countedAt = now;
        present.spawnChunks = count;
        return count;
    }

    /** Experience orbs drift to a world agent's body when it's nearer than any player, for its hands to take them on touch. */
    static void orbTargeting(net.neoforged.neoforge.entity.XpOrbTargetingEvent event) {
        var orb = event.getXpOrb();
        if (!(orb.level() instanceof ServerLevel level) || standIns(level).isEmpty()) return;
        var player = level.getNearestPlayer(orb, event.getScanDistance());
        var nearest = nearest(level, player, orb.getX(), orb.getY(), orb.getZ());
        if (nearest != player && nearest.distanceToSqr(orb) <= event.getScanDistance() * event.getScanDistance()) event.setFollowingPlayer(nearest);
    }

    /** The nearer of this player and the nearest body, a body as its stand-in. */
    @Nullable
    public static Player nearest(ServerLevel level, @Nullable Player player, double x, double y, double z) {
        return nearest(level, player, x, y, z, body -> true);
    }

    /** The nearer of this player and the nearest body that passes the test, a body as its stand-in. */
    @Nullable
    public static Player nearest(ServerLevel level, @Nullable Player player, double x, double y, double z, Predicate<? super Mob> test) {
        Player nearest = player;
        double best = player == null ? Double.MAX_VALUE : player.distanceToSqr(x, y, z);
        // Indexed, with no iterator, as vanilla asks this for every mob many times a tick.
        var bodies = standIns(level);
        for (int i = 0; i < bodies.size(); i++) {
            var standIn = bodies.get(i);
            double distance = standIn.distanceToSqr(x, y, z);
            if (distance < best && test.test(standIn.body)) { best = distance; nearest = standIn; }
        }
        return nearest;
    }
}
