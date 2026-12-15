package toomanyagents;

import com.google.gson.JsonObject;
import java.util.ArrayList;
//? if <1.21.5
//import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.bus.api.IEventBus;
//? if >=1.21.5 {
import net.minecraft.core.registries.Registries;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
//?}

/**
 * Temporary, shared simulation tickets. All access is on the owning server thread. Each need belongs to a player (blank: the
 * host); when the limit is reached, a player within their fair share takes room from players over theirs.
 */
public final class RemoteChunks {
    //? if >=1.21.5 {
    private static final DeferredRegister<TicketType> TICKETS = DeferredRegister.create(Registries.TICKET_TYPE, "too_many_agents");
    // Loads and ticks its chunks, and their natural spawning, as a player nearby would; it never expires and isn't saved.
    private static final DeferredHolder<TicketType, TicketType> TICKET = TICKETS.register("remote",
        () -> new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION, true));
    //?} else
    //private static final TicketType<ChunkPos> TICKET = TicketType.create("too_many_agents_remote", Comparator.comparingLong(ChunkPos::toLong));
    private static final Map<MinecraftServer, RemoteChunks> instances = new HashMap<>();
    private static final int MAX_CHUNKS = 1024, STARTS_PER_TICK = 2, MAX_LOADING = 8;
    private static final long GRACE_NANOS = 10_000_000_000L, PREPARE_NANOS = 20_000_000_000L, IDLE_RETRY_NANOS = 1_000_000_000L;
    private record Chunk(ServerLevel level, ChunkPos pos) {
        boolean ready() { return level.areEntitiesLoaded(Compat.key(pos)) && level.isPositionEntityTicking(pos.getWorldPosition()); }
    }
    /** Which chunks an area covers, and the chunk it loads outward from. */
    private record Bounds(ServerLevel level, int x0, int z0, int x1, int z1, ChunkPos middle) {}
    /**
     * bounds: the area as retain was given it, so an unchanged one is only refreshed; null for a prepared area. idle: an
     * idle body's, which any other need takes the room of.
     */
    private record Need(String player, Set<Chunk> chunks, Bounds bounds, long until, boolean idle) {}
    private record Preparation(String owner, String player, Set<Chunk> chunks, BooleanSupplier valid,
                               long deadline, CompletableFuture<Void> result) {}
    private final Map<String, Need> needs = new LinkedHashMap<>();
    /** Idle bodies that found no room, and when they may next try. */
    private final Map<String, Long> idleRefused = new HashMap<>();
    private final Set<Chunk> tickets = new LinkedHashSet<>();
    /**
     * Every need's chunks, in order, and the sets they came from. A need's set never changes once made, so this is built
     * again only when the needs hold other sets.
     */
    private final Set<Chunk> wanted = new LinkedHashSet<>();
    private List<Set<Chunk>> wantedFrom;
    /** The levels tickets are in, in ticket order, worked out again after tickets change. */
    private List<ServerLevel> ticketLevels = List.of();
    private boolean ticketsChanged;
    private final ArrayList<Preparation> preparations = new ArrayList<>();

    private RemoteChunks() {}

    static void register(IEventBus modBus) {
        //? if >=1.21.5
        TICKETS.register(modBus);
        Contained.listen(ServerTickEvent.Pre.class, event -> get(event.getServer()).tick());
        Contained.listen(ServerStoppingEvent.class, event -> {
            var chunks = instances.remove(event.getServer());
            if (chunks != null) chunks.close();
        });
    }

    public static RemoteChunks get(MinecraftServer server) {
        return instances.computeIfAbsent(server, ignored -> new RemoteChunks());
    }

    /** Refresh an area's demand. Minecraft shares actual chunks with player tickets and other owners. */
    public void retain(String owner, String player, ServerLevel level, BlockPos center, int radius) {
        var bounds = bounds(level, center, radius);
        var previous = needs.get(owner);
        // All needs together always fit the limit, each checked as it was added, so the same area still does.
        if (previous != null && bounds.equals(previous.bounds)) {
            needs.put(owner, new Need(player, previous.chunks, bounds, GameAccess.activeNanos() + GRACE_NANOS, false));
            return;
        }
        retain(owner, player, area(bounds), bounds);
    }

    private void retain(String owner, String player, Set<Chunk> area, Bounds bounds) {
        if (!fits(owner, player, area)) {
            var previous = needs.get(owner);
            if (previous != null) needs.put(owner, new Need(previous.player, previous.chunks, previous.bounds, GameAccess.activeNanos() + GRACE_NANOS, false));
            throw new IllegalStateException("remote_chunk_limit: wait for another area to be released");
        }
        needs.put(owner, new Need(player, area, bounds, GameAccess.activeNanos() + GRACE_NANOS, false));
    }

    /** As retain, for an idle body: its area is held only while there is room, and given up to any other need. */
    public void retainIdle(String owner, String player, ServerLevel level, BlockPos center, int radius) {
        long now = GameAccess.activeNanos();
        var bounds = bounds(level, center, radius);
        var previous = needs.get(owner);
        if (previous != null && bounds.equals(previous.bounds)) {
            needs.put(owner, new Need(player, previous.chunks, bounds, now + GRACE_NANOS, true));
            return;
        }
        // Finding room is the costly part, so a body refused waits before asking again.
        if (idleRefused.getOrDefault(owner, Long.MIN_VALUE) > now) return;
        var area = area(bounds);
        if (total(owner, area) > MAX_CHUNKS) {
            idleRefused.put(owner, now + IDLE_RETRY_NANOS);
            return;
        }
        idleRefused.remove(owner);
        needs.put(owner, new Need(player, area, bounds, now + GRACE_NANOS, true));
    }

    /** Whether area fits under the limit, after taking room from players over their share when this player is within theirs. */
    private boolean fits(String owner, String player, Set<Chunk> area) {
        if (total(owner, area) <= MAX_CHUNKS) return true;
        // Idle bodies give their room up first.
        if (needs.entrySet().removeIf(entry -> entry.getValue().idle && !entry.getKey().equals(owner)) && total(owner, area) <= MAX_CHUNKS) return true;
        var held = new HashMap<String, Set<Chunk>>();
        needs.forEach((id, need) -> { if (!id.equals(owner)) held.computeIfAbsent(need.player, p -> new HashSet<>()).addAll(need.chunks); });
        held.computeIfAbsent(player, p -> new HashSet<>()).addAll(area);
        int share = MAX_CHUNKS / held.size();
        if (held.get(player).size() > share) return false;
        needs.values().removeIf(need -> !need.player.equals(player) && held.get(need.player).size() > share);
        return total(owner, area) <= MAX_CHUNKS;
    }

    private int total(String owner, Set<Chunk> area) {
        var total = new HashSet<>(area);
        needs.forEach((id, need) -> { if (!id.equals(owner)) total.addAll(need.chunks); });
        return total.size();
    }

    public void release(String owner) { needs.remove(owner); }

    /** Prepare before a mutation; never replay the mutation or block the server while generating terrain. */
    public CompletableFuture<Void> prepare(ServerLevel level, BlockPos center, int radius, String player, BooleanSupplier valid) {
        return prepare(area(bounds(level, center, radius)), player, valid);
    }

    public CompletableFuture<Void> prepareBox(ServerLevel level, BlockPos min, BlockPos max, String player, BooleanSupplier valid) {
        int x0 = min.getX() >> 4, x1 = max.getX() >> 4, z0 = min.getZ() >> 4, z1 = max.getZ() >> 4;
        if (x0 > x1 || z0 > z1 || (long) (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_CHUNKS
            || !level.getWorldBorder().isWithinBounds(min) || !level.getWorldBorder().isWithinBounds(max))
            throw new IllegalArgumentException("remote_area_limit_or_outside_world");
        var area = new LinkedHashSet<Chunk>();
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) area.add(new Chunk(level, new ChunkPos(x, z)));
        return prepare(area, player, valid);
    }

    private CompletableFuture<Void> prepare(Set<Chunk> area, String player, BooleanSupplier valid) {
        if (!valid.getAsBoolean()) return CompletableFuture.failedFuture(new IllegalStateException("world_request_cancelled"));
        String owner = "prepare:" + UUID.randomUUID();
        retain(owner, player, area, null);
        if (area.stream().allMatch(Chunk::ready)) return CompletableFuture.completedFuture(null);
        var result = new CompletableFuture<Void>();
        preparations.add(new Preparation(owner, player, area, valid, GameAccess.activeNanos() + PREPARE_NANOS, result));
        return result;
    }

    private static Bounds bounds(ServerLevel level, BlockPos center, int radius) {
        if (level == null || radius < 0 || radius > 128 || !level.getWorldBorder().isWithinBounds(center))
            throw new IllegalArgumentException("invalid_remote_area");
        return new Bounds(level, Math.floorDiv(center.getX() - radius, 16), Math.floorDiv(center.getZ() - radius, 16),
            Math.floorDiv(center.getX() + radius, 16), Math.floorDiv(center.getZ() + radius, 16), Compat.chunk(center));
    }

    private static Set<Chunk> area(Bounds bounds) {
        var result = new LinkedHashSet<Chunk>();
        var middle = bounds.middle;
        // Load the center first, then work outward to the farthest corner.
        int rings = Math.max(middle.getChessboardDistance(bounds.x0, bounds.z0), middle.getChessboardDistance(bounds.x1, bounds.z1));
        for (int ring = 0; ring <= rings; ring++)
            for (int x = bounds.x0; x <= bounds.x1; x++) for (int z = bounds.z0; z <= bounds.z1; z++)
                if (middle.getChessboardDistance(x, z) == ring)
                    result.add(new Chunk(bounds.level, new ChunkPos(x, z)));
        return result;
    }

    private void tick() {
        long now = GameAccess.activeNanos();
        // Complete outside iteration: callbacks may request another area.
        var finished = new ArrayList<Runnable>();
        preparations.removeIf(request -> {
            String failure = request.result.isCancelled() || !request.valid.getAsBoolean() ? "world_request_cancelled"
                : now >= request.deadline ? "remote_terrain_timeout"
                : !needs.containsKey(request.owner) ? "remote_chunk_limit: other players need the room; try a smaller area" : null;
            if (failure != null) {
                needs.remove(request.owner);
                finished.add(() -> request.result.completeExceptionally(new IllegalStateException(failure)));
                return true;
            }
            needs.put(request.owner, new Need(request.player, request.chunks, null, now + GRACE_NANOS, false));
            if (!request.chunks.stream().allMatch(Chunk::ready)) return false;
            finished.add(() -> request.result.complete(null));
            return true;
        });
        needs.values().removeIf(need -> now >= need.until);
        idleRefused.values().removeIf(until -> now >= until);
        // Tickets end each tick within wanted, so only a changed wanted has tickets to let go.
        if (!wantedFromNeeds()) {
            wantedFrom = null;
            wanted.clear();
            var from = new ArrayList<Set<Chunk>>();
            for (var need : needs.values()) { wanted.addAll(need.chunks); from.add(need.chunks); }
            tickets.removeIf(chunk -> {
                if (wanted.contains(chunk)) return false;
                ticketsChanged = true;
                removeTicket(chunk);
                return true;
            });
            wantedFrom = from;
        }
        // Only when some wanted chunk has no ticket yet.
        if (tickets.size() < wanted.size()) {
            int loading = (int) tickets.stream().filter(chunk -> !chunk.ready()).count(), started = 0;
            for (var chunk : wanted) {
                if (tickets.contains(chunk)) continue;
                if (!chunk.ready() && (loading >= MAX_LOADING || started >= STARTS_PER_TICK)) continue;
                //? if >=1.21.5 {
                chunk.level.getChunkSource().addTicketWithRadius(TICKET.get(), chunk.pos, 2);
                //?} else
                //chunk.level.getChunkSource().addRegionTicket(TICKET, chunk.pos, 2, chunk.pos, true);
                ticketsChanged = true;
                tickets.add(chunk);
                if (!chunk.ready()) { loading++; started++; }
            }
        }
        if (ticketsChanged) {
            ticketLevels = tickets.stream().map(Chunk::level).distinct().toList();
            ticketsChanged = false;
        }
        // A dimension with no human players must not put its ticketed entities to sleep after 300 ticks.
        ticketLevels.forEach(ServerLevel::resetEmptyTime);
        finished.forEach(Runnable::run);
    }

    /** Whether wanted was built from the sets the needs hold now, in their order. */
    private boolean wantedFromNeeds() {
        if (wantedFrom == null || wantedFrom.size() != needs.size()) return false;
        int i = 0;
        for (var need : needs.values()) if (need.chunks != wantedFrom.get(i++)) return false;
        return true;
    }

    public JsonObject snapshot() {
        var result = new JsonObject();
        result.addProperty("owners", needs.size());
        result.addProperty("ticketedChunks", tickets.size());
        result.addProperty("loadingChunks", tickets.stream().filter(chunk -> !chunk.ready()).count());
        result.addProperty("preparing", preparations.size());
        result.addProperty("chunkLimit", MAX_CHUNKS);
        return result;
    }

    private static void removeTicket(Chunk chunk) {
        //? if >=1.21.5 {
        chunk.level.getChunkSource().removeTicketWithRadius(TICKET.get(), chunk.pos, 2);
        //?} else
        //chunk.level.getChunkSource().removeRegionTicket(TICKET, chunk.pos, 2, chunk.pos, true);
    }

    private void close() {
        tickets.forEach(RemoteChunks::removeTicket);
        tickets.clear();
        ticketLevels = List.of();
        needs.clear();
        wanted.clear();
        wantedFrom = null;
        idleRefused.clear();
        var waiting = new ArrayList<>(preparations);
        preparations.clear();
        waiting.forEach(request -> request.result.completeExceptionally(new IllegalStateException("world_session_changed")));
    }
}
