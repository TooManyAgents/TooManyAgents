package toomanyagents;

import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Clearable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import toomanyagents.wards.GuardianWardBlock;
import toomanyagents.wards.Wards;

/**
 * Blocks an agent changes while its own code runs on the server thread. Inside an active ward the change is refused;
 * otherwise a creative agent's is kept in memory, a turn at a time, so the user can undo it. Only creative agents': their
 * breaking drops nothing, so putting a block back never copies an item. Only changing one block into another counts:
 * opening a door or flipping a lever changes a block's state, not the block. Later effects, such as water flowing or fire
 * spreading, belong to no agent. Server thread only, except where noted.
 */
public final class AgentEdits {
    /** Most changes kept for one agent; its oldest turns go first, and a turn bigger than this alone isn't kept. */
    private static final int LIMIT = 100_000;

    private record Change(ResourceKey<Level> dimension, BlockPos pos, BlockState before, BlockState after, CompoundTag data) {}
    /** One turn's changes, oldest first. */
    private record Turn(int number, List<Change> changes) {}
    /** A change under way, from Level.setBlock's start to its end. Calls nest when a change knocks on to its neighbors. */
    private record Pending(ServerLevel level, BlockPos pos, BlockState before, CompoundTag data) {}
    private static final Pending UNKEPT = new Pending(null, null, null, null);

    private static String agent;
    private static boolean creative;
    private static int turn;
    /** Per agent: its latest turn's number, counted each time it starts working, and whether it is working now. */
    private static final Map<String, Integer> turns = new java.util.HashMap<>();
    private static final Map<String, Boolean> working = new java.util.HashMap<>();
    /** Per agent: how many changes it keeps, and a turn too big to keep, so the rest of it isn't kept either. */
    private static final Map<String, Integer> sizes = new java.util.HashMap<>(), dropped = new java.util.HashMap<>();
    /** Changes refused because a ward locks the block, counted so a command can say why it changed less. */
    private static int warded;
    /** Set when history changes; the chat's counts follow once a tick. */
    private static volatile boolean dirty;
    private static final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private static final Map<String, ArrayDeque<Turn>> history = new ConcurrentHashMap<>();
    /** Agent id to the size of its latest turn, for the chat on any thread. */
    private static volatile Map<String, Integer> undoable = Map.of();

    private AgentEdits() {}

    /** Runs an agent's work so the block changes it makes are its own, in its current turn. */
    static <T> T as(AgentHands hands, boolean active, Supplier<T> work) {
        String agentId = hands.agentId();
        if (active && !working.getOrDefault(agentId, false)) turns.merge(agentId, 1, Integer::sum);
        working.put(agentId, active);
        String outer = agent;
        boolean outerCreative = creative;
        int outerTurn = turn;
        agent = agentId.isBlank() ? null : agentId;
        creative = hands.mode().creative;
        turn = turns.getOrDefault(agentId, 0);
        try { return work.get(); }
        finally {
            agent = outer;
            creative = outerCreative;
            turn = outerTurn;
            if (agent == null) pending.clear();
        }
    }

    static int warded() { return warded; }

    static void as(AgentHands hands, boolean active, Runnable work) { as(hands, active, () -> { work.run(); return null; }); }

    /** Called as Level.setBlock starts. False refuses the change. */
    public static boolean before(Level level, BlockPos pos, BlockState next) {
        if (!(level instanceof ServerLevel server) || agent == null) return true;
        var now = level.getBlockState(pos);
        // No agent switches, breaks or places a ward.
        if (now.getBlock() instanceof GuardianWardBlock) { warded++; return false; }
        if (now.getBlock() == next.getBlock()) { pending.push(UNKEPT); return true; }
        if (next.getBlock() instanceof GuardianWardBlock) return false;
        if (Wards.locked(server, pos)) { warded++; return false; }
        if (!creative || !keeping(server.getServer()) || dropped.getOrDefault(agent, -1) == turn) { pending.push(UNKEPT); return true; }
        // A container spills what it holds as it goes, so it comes back empty rather than holding a second copy.
        var entity = now.hasBlockEntity() && !(level.getBlockEntity(pos) instanceof Clearable) ? level.getBlockEntity(pos) : null;
        pending.push(new Pending(server, pos.immutable(), now, entity == null ? null : entity.saveWithFullMetadata(level.registryAccess())));
        return true;
    }

    /** Called as Level.setBlock returns, whether or not it changed anything. */
    public static void after(Level level, boolean changed) {
        if (!(level instanceof ServerLevel) || agent == null || pending.isEmpty()) return;
        var change = pending.pop();
        if (!changed || change == UNKEPT) return;
        var after = change.level().getBlockState(change.pos());
        if (after.getBlock() == change.before().getBlock()) return;
        var kept = history.computeIfAbsent(agent, id -> new ArrayDeque<>());
        if (kept.isEmpty()) sizes.put(agent, 0);
        if (kept.isEmpty() || kept.peekLast().number() != turn) kept.addLast(new Turn(turn, new ArrayList<>()));
        kept.peekLast().changes().add(new Change(change.level().dimension(), change.pos(), change.before(), after, change.data()));
        int total = sizes.merge(agent, 1, Integer::sum);
        while (total > LIMIT && kept.size() > 1) total -= kept.removeFirst().changes().size();
        if (total > LIMIT) {
            kept.clear();
            dropped.put(agent, turn);
            total = 0;
        }
        sizes.put(agent, total);
        dirty = true;
    }

    /** Explosions an agent set off leave warded blocks standing. */
    static void explosion(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        String owner = owner(event.getExplosion().getIndirectSourceEntity());
        if (owner != null) event.getAffectedBlocks().removeIf(pos -> Wards.locked(level, pos));
    }

    private static String owner(Entity entity) {
        if (entity instanceof AgentHands hands) return hands.agentId();
        String id = entity instanceof Mob mob && AgentRules.isAgent(mob) ? Nbt.string(mob.getPersistentData(), "too_many_agents_agent") : "";
        return id.isBlank() ? null : id;
    }

    /** Puts back what the agent changed in its latest turn, newest first, with their contents. A block changed again since is left as it is. */
    static JsonObject undo(MinecraftServer server, String agentId) {
        var kept = history.get(agentId);
        var latest = kept == null ? null : kept.pollLast();
        if (latest == null) throw new IllegalStateException("Nothing to undo.");
        int undone = 0, back = 0, left = 0;
        var unloaded = new ArrayDeque<Change>();
        var restored = new ArrayList<Change>();
        for (int i = latest.changes().size() - 1; i >= 0; i--) {
            var change = latest.changes().get(i);
            var level = server.getLevel(change.dimension());
            if (level == null) { left++; continue; }
            // Loading chunks here would stall the server, so those wait for an undo once they're loaded again.
            if (!level.hasChunkAt(change.pos())) { unloaded.addFirst(change); continue; }
            var now = level.getBlockState(change.pos());
            // Already back, as when a player broke a block the agent placed.
            if (now.getBlock() == change.before().getBlock()) { back++; continue; }
            // Changed since, or inside a ward placed since: a ward keeps agents' changes out, undoing included.
            if (now.getBlock() != change.after().getBlock() || Wards.locked(level, change.pos())) { left++; continue; }
            // Without telling the neighbors yet, so taking one half of a door away doesn't pop the other half as an item before its own turn.
            level.setBlock(change.pos(), change.before(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            restored.add(change);
            var entity = change.data() == null ? null : level.getBlockEntity(change.pos());
            //? if >=1.21.6 {
            if (entity != null) { entity.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, level.registryAccess(), change.data())); entity.setChanged(); }
            //?} else
            //if (entity != null) { entity.loadWithComponents(change.data(), level.registryAccess()); entity.setChanged(); }
            undone++;
        }
        // Then the neighbors, as /fill does after setting its blocks, and anything left hanging goes without dropping an item.
        for (var change : restored) {
            var level = server.getLevel(change.dimension());
            var state = level.getBlockState(change.pos());
            int quiet = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS;
            change.after().updateIndirectNeighbourShapes(level, change.pos(), quiet);
            state.updateNeighbourShapes(level, change.pos(), quiet);
            state.updateIndirectNeighbourShapes(level, change.pos(), quiet);
            //? if >=1.21.5 {
            level.updateNeighboursOnBlockSet(change.pos(), change.after());
            //?} else {
            /*level.updateNeighborsAt(change.pos(), change.after().getBlock());
            if (state.hasAnalogOutputSignal()) level.updateNeighbourForOutputSignal(change.pos(), state.getBlock());
            *///?}
        }
        sizes.merge(agentId, unloaded.size() - latest.changes().size(), Integer::sum);
        if (!unloaded.isEmpty()) kept.addLast(new Turn(latest.number(), new ArrayList<>(unloaded)));
        if (kept.isEmpty()) history.remove(agentId);
        publish();
        return JsonState.object("undone", undone, "back", back, "left", left, "waiting", unloaded.size());
    }

    /** Any thread: how many changes the agent's latest turn made, if it can be undone. */
    public static int undoable(String agentId) { return undoable.getOrDefault(agentId, 0); }

    /** Any thread: forgets an agent's changes, as when it's archived. */
    static void forget(String agentId) {
        if (history.remove(agentId) != null) dirty = true;
    }

    /** Server thread: forgets every agent's changes, as when the world closes or undo is turned off. */
    static void clear() {
        history.clear();
        turns.clear();
        working.clear();
        sizes.clear();
        dropped.clear();
        publish();
    }

    /** Server thread, each tick: lets go of everything once undo is turned off, and publishes what changed. */
    static void tick(MinecraftServer current) {
        if (!keeping(current) && !history.isEmpty()) clear();
        if (dirty) publish();
    }

    static boolean keeping(MinecraftServer server) { return AgentRules.UNDO.on(server); }

    /** Server thread. */
    private static void publish() {
        dirty = false;
        var latest = new java.util.HashMap<String, Integer>();
        history.forEach((id, kept) -> { var turn = kept.peekLast(); if (turn != null) latest.put(id, turn.changes().size()); });
        undoable = Map.copyOf(latest);
    }
}
