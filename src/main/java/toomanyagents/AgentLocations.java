package toomanyagents;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * This world's record of agent bodies: where each last was and whose, which are lost, away with their owner, archived or
 * gone, and the bodies kept whole while they are out of the world. Last known chunks let a dormant body wake without
 * scanning terrain or creating a replacement. Server thread only.
 */
final class AgentLocations extends SavedData {
    /** owner: the player whose body it is, as its tag says (Stations.owner), or null for no one's. */
    record Location(String agent, String world, String dimension, ChunkPos chunk, UUID owner) {
        BlockPos center() { return chunk.getMiddleBlockPosition(0); }

        /** Whether it is player's body. */
        boolean ownedBy(UUID player) { return toomanyagents.stations.Stations.owns(player, owner); }
    }
    // Oldest first, so what a player has too many of goes oldest first.
    final Map<UUID, Location> entries = new LinkedHashMap<>();
    /** Bodies destroyed, until they exist again; their owners are told while their agents name them. */
    final java.util.Set<UUID> lost = new java.util.LinkedHashSet<>();
    /** The most lost bodies one player's agents keep recorded here; past this, and the archived bodies rule, the oldest are forgotten. */
    static final int MAX_LOST = 64;
    /** Bodies taken out of the world while their owner is away, saved whole, to come back into it as they were. */
    final Map<UUID, CompoundTag> away = new LinkedHashMap<>();
    /** Archived bodies, saved whole and oldest first, to come back into the world when their agents are restored. */
    final Map<UUID, CompoundTag> archived = new LinkedHashMap<>();
    /** Bodies whose agents were removed while they were unloaded; they go, entry and all, when they next load. */
    final java.util.Set<UUID> gone = new java.util.HashSet<>();
    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    /** Whether a newer version saved this: nothing changed here is kept, so no body may be taken out of the world. */
    boolean newer() { return newer != null; }

    private MinecraftServer server;

    static AgentLocations get(MinecraftServer server) {
        var locations = server.overworld().getDataStorage().computeIfAbsent(new Factory<>(AgentLocations::new, (tag, registries) -> load(tag)), "too_many_agents_locations");
        locations.server = server;
        return locations;
    }

    void observe(Mob mob) {
        var data = mob.getPersistentData();
        var location = new Location(data.getString("too_many_agents_agent"), data.getString("too_many_agents_world"),
            mob.level().dimension().identifier().toString(), mob.chunkPosition(), AgentHands.owner(mob));
        if (!location.equals(entries.put(mob.getUUID(), location))) setDirty();
    }

    // Proves to each guest that this is the world they joined before (WorldServer.hello). Never leaves the host.
    private byte[] key = new byte[0];

    byte[] key() {
        if (key.length == 0) { key = new byte[32]; new java.security.SecureRandom().nextBytes(key); setDirty(); }
        return key;
    }

    void remove(UUID id) { if (entries.remove(id) != null) setDirty(); }

    void keep(UUID id, Location location) { if (!location.equals(entries.put(id, location))) setDirty(); }

    /**
     * Forgets every body recorded for an owner's agent, which is gone. A body still out in an unloaded part of the
     * world keeps its entry until it loads, so it is still known as an agent's and can be removed then.
     */
    void forget(String agent, UUID owner) {
        for (var id : java.util.List.copyOf(entries.keySet())) {
            var location = entries.get(id);
            if (!location.agent.equals(agent) || !location.ownedBy(owner)) continue;
            if (lost.remove(id) | archived.remove(id) != null) entries.remove(id);
            else gone.add(id);
            setDirty();
        }
    }

    /** A removed agent's body was dealt with. */
    void forgotten(UUID id) { if (gone.remove(id) | entries.remove(id) != null) setDirty(); }

    /** An owner's bodies in this world: not lost, archived or gone. */
    int bodies(UUID owner, String world) {
        int count = 0;
        for (var entry : entries.entrySet())
            if (entry.getValue().ownedBy(owner) && entry.getValue().world.equals(world)
                && !lost.contains(entry.getKey()) && !archived.containsKey(entry.getKey()) && !gone.contains(entry.getKey())) count++;
        return count;
    }

    /** The owner's agent's body in this world, if it has one: not lost, archived or gone. */
    UUID body(String agent, UUID owner) {
        for (var entry : entries.entrySet())
            if (entry.getValue().agent.equals(agent) && entry.getValue().ownedBy(owner)
                && !lost.contains(entry.getKey()) && !archived.containsKey(entry.getKey()) && !gone.contains(entry.getKey())) return entry.getKey();
        return null;
    }

    /** A body was lost, or exists again. */
    void lost(UUID id, boolean waiting) {
        if (!(waiting ? lost.add(id) : lost.remove(id))) return;
        setDirty();
        if (waiting) limit(lost, id, MAX_LOST);
    }

    /** A body was archived, whole. Past the archived bodies rule, its owner's oldest is forgotten. */
    void archive(UUID id, CompoundTag body) {
        archived.put(id, body);
        setDirty();
        limit(archived.keySet(), id, AgentRules.limit(server, AgentRules.ARCHIVED_BODIES));
    }

    /** An archived body is back in the world. */
    void unarchive(UUID id) { if (archived.remove(id) != null) setDirty(); }

    /**
     * Past max of one owner's bodies among ids, forgets their oldest, which then can't come back as it was: its agent gets
     * a fresh body. The same for every player.
     */
    private void limit(java.util.Collection<UUID> ids, UUID id, int max) {
        var location = entries.get(id);
        if (location == null) return;
        var owned = ids.stream().filter(other -> entries.get(other) instanceof Location kept && java.util.Objects.equals(kept.owner, location.owner)).toList();
        // Oldest first; a rule lowered since forgets as many as it must.
        for (var old : owned.subList(0, Math.max(0, owned.size() - max))) {
            ids.remove(old);
            entries.remove(old);
        }
    }

    /** A body was taken out of the world while its owner is away. */
    void putAway(UUID id, CompoundTag body) { away.put(id, body); setDirty(); }

    /** A body put away, which goes back into the world now. */
    CompoundTag giveBack(UUID id) {
        var body = away.remove(id);
        if (body != null) setDirty();
        return body;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        if (newer != null) return newer.copy();
        var rows = new ListTag();
        entries.forEach((id, location) -> {
            var row = new CompoundTag();
            row.putUUID("id", id);
            row.putString("agent", location.agent);
            row.putString("world", location.world);
            row.putString("dimension", location.dimension);
            row.putLong("chunk", location.chunk.toLong());
            if (location.owner != null) row.putString("owner", location.owner.toString());
            rows.add(row);
        });
        tag.put("bodies", rows);
        tag.put("lost", ids(lost));
        tag.put("away", bodies(away));
        tag.put("archived", bodies(archived));
        tag.put("gone", ids(gone));
        if (key.length != 0) tag.putByteArray("key", key);
        tag.putInt("format", TooManyAgents.SAVE_FORMAT);
        return tag;
    }

    private static AgentLocations load(CompoundTag tag) {
        var result = new AgentLocations();
        if (TooManyAgents.newer(tag)) result.newer = tag.copy();
        for (var value : tag.getList("bodies", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) value;
            if (row.hasUUID("id")) result.entries.put(row.getUUID("id"), new Location(row.getString("agent"),
                row.getString("world"), row.getString("dimension"), new ChunkPos(row.getLong("chunk")), toomanyagents.stations.Stations.owner(row.getString("owner"))));
        }
        result.key = tag.getByteArray("key");
        // A malformed id is skipped: a throw here would replace the whole record with an empty one.
        for (var value : tag.getList("lost", Tag.TAG_INT_ARRAY)) if (((IntArrayTag) value).size() == 4) result.lost.add(net.minecraft.nbt.NbtUtils.loadUUID(value));
        loadBodies(tag.getList("away", Tag.TAG_COMPOUND), result.away);
        loadBodies(tag.getList("archived", Tag.TAG_COMPOUND), result.archived);
        for (var value : tag.getList("gone", Tag.TAG_INT_ARRAY)) if (((IntArrayTag) value).size() == 4) result.gone.add(net.minecraft.nbt.NbtUtils.loadUUID(value));
        return result;
    }

    private static ListTag bodies(Map<UUID, CompoundTag> bodies) {
        var rows = new ListTag();
        bodies.forEach((id, body) -> {
            var row = new CompoundTag();
            row.putUUID("id", id);
            row.put("body", body);
            rows.add(row);
        });
        return rows;
    }

    private static void loadBodies(ListTag rows, Map<UUID, CompoundTag> bodies) {
        for (var value : rows) {
            var row = (CompoundTag) value;
            if (row.hasUUID("id")) bodies.put(row.getUUID("id"), row.getCompound("body"));
        }
    }

    private static ListTag ids(java.util.Set<UUID> ids) {
        var list = new ListTag();
        for (var id : ids) list.add(net.minecraft.nbt.NbtUtils.createUUID(id));
        return list;
    }
}
