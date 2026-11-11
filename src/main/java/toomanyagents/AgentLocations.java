package toomanyagents;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

/** Last known chunks let a dormant body wake without scanning terrain or creating a replacement. Server thread only. */
final class AgentLocations extends SavedData {
    /** owner: the player whose body it is, as on the body; blank for the world's owner's (Stations.owner). */
    record Location(String agent, String world, String dimension, ChunkPos chunk, String owner) {
        BlockPos center() { return chunk.getMiddleBlockPosition(0); }

        /** Whether it is player's body. The world's owner's are blank, or carry their id when made before they owned the world. */
        boolean ownedBy(MinecraftServer server, UUID player) {
            return player != null && player.equals(player(server));
        }

        /** The player whose body it is, or null for no one's. */
        UUID player(MinecraftServer server) {
            if (owner.isEmpty()) return WorldState.owner(server);
            try { return UUID.fromString(owner); } catch (IllegalArgumentException invalid) { return null; }
        }
    }
    // Oldest first, so what a guest has too many of goes oldest first.
    final Map<UUID, Location> entries = new LinkedHashMap<>();
    /** Bodies destroyed, until they exist again; their owners are told while their agents name them. */
    final java.util.Set<UUID> untold = new java.util.LinkedHashSet<>();
    /** Bodies a player keeps on their computer, which may come back into this world once. */
    final java.util.Set<UUID> stored = new java.util.LinkedHashSet<>();
    /** The most lost and stored bodies one player's agents keep recorded here; past these the oldest are forgotten. */
    static final int MAX_LOST = 64, MAX_STORED = 128;
    /** Bodies taken out of the world while their owner is away, saved whole, to come back into it as they were. */
    final Map<UUID, CompoundTag> away = new LinkedHashMap<>();
    /** Bodies whose agents were removed while they were unloaded; they go, entry and all, when they next load. */
    final java.util.Set<UUID> gone = new java.util.HashSet<>();
    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    private MinecraftServer server;

    static AgentLocations get(MinecraftServer server) {
        var locations = server.overworld().getDataStorage().computeIfAbsent(new Factory<>(AgentLocations::new, AgentLocations::load), "too_many_agents_locations");
        locations.server = server;
        return locations;
    }

    void observe(Mob mob) {
        var data = mob.getPersistentData();
        var location = new Location(data.getString("too_many_agents_agent"), data.getString("too_many_agents_world"),
            mob.level().dimension().location().toString(), mob.chunkPosition(), data.getString("too_many_agents_owner"));
        if (!location.equals(entries.put(mob.getUUID(), location))) setDirty();
        // A body in the world isn't kept on its owner's computer.
        if (stored.remove(mob.getUUID())) setDirty();
    }

    // Signs the stored bodies guests keep, so only what this world saved comes back into it. Never leaves the host.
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
            if (!location.agent.equals(agent) || !location.ownedBy(server, owner)) continue;
            if (untold.remove(id) | stored.remove(id)) entries.remove(id);
            else gone.add(id);
            setDirty();
        }
    }

    /** A removed agent's body was dealt with. */
    void forgotten(UUID id) { if (gone.remove(id) | entries.remove(id) != null) setDirty(); }

    /** An owner's bodies in this world: not lost, and not kept on their computer. */
    int bodies(UUID owner, String world) {
        int count = 0;
        for (var entry : entries.entrySet())
            if (entry.getValue().ownedBy(server, owner) && entry.getValue().world.equals(world)
                && !untold.contains(entry.getKey()) && !stored.contains(entry.getKey()) && !gone.contains(entry.getKey())) count++;
        return count;
    }

    /** The owner's agent's body in this world, if it has one: not lost, stored or gone. */
    UUID body(String agent, UUID owner) {
        for (var entry : entries.entrySet())
            if (entry.getValue().agent.equals(agent) && entry.getValue().ownedBy(server, owner)
                && !untold.contains(entry.getKey()) && !stored.contains(entry.getKey()) && !gone.contains(entry.getKey())) return entry.getKey();
        return null;
    }

    /** A body was lost, or exists again. */
    void untold(UUID id, boolean waiting) {
        if (!(waiting ? untold.add(id) : untold.remove(id))) return;
        setDirty();
        if (waiting) limit(untold, id, MAX_LOST);
    }

    /** A body went to its owner's computer, or came back. */
    void stored(UUID id, boolean away) {
        if (!(away ? stored.add(id) : stored.remove(id))) return;
        setDirty();
        if (away) limit(stored, id, MAX_STORED);
    }

    /**
     * Past max of one owner's bodies among ids, forgets their oldest, which then can't come back as it was: its agent gets
     * a body again under a fresh id, or under the old one for the world's owner hosting it (GameAccess.reusable). The same
     * for every player, the host's own included.
     */
    private void limit(java.util.Set<UUID> ids, UUID id, int max) {
        var location = entries.get(id);
        if (location == null) return;
        int count = 0;
        for (var other : ids) if (entries.get(other) instanceof Location kept && kept.owner.equals(location.owner)) count++;
        if (count <= max) return;
        for (var old : java.util.List.copyOf(ids))
            if (entries.get(old) instanceof Location kept && kept.owner.equals(location.owner)) {
                ids.remove(old);
                entries.remove(old);
                return;
            }
    }

    /** A body was taken out of the world while its owner is away. */
    void putAway(UUID id, CompoundTag body) { away.put(id, body); setDirty(); }

    /** A body put away, which goes back into the world now. */
    CompoundTag takeBack(UUID id) {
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
            if (!location.owner.isBlank()) row.putString("owner", location.owner);
            rows.add(row);
        });
        tag.put("bodies", rows);
        tag.put("untold", ids(untold));
        tag.put("stored", ids(stored));
        var bodies = new ListTag();
        away.forEach((id, body) -> {
            var row = new CompoundTag();
            row.putUUID("id", id);
            row.put("body", body);
            bodies.add(row);
        });
        tag.put("away", bodies);
        tag.put("gone", ids(gone));
        if (key.length != 0) tag.putByteArray("key", key);
        tag.putInt("format", TooManyAgents.SAVE_FORMAT);
        return tag;
    }

    private static AgentLocations load(CompoundTag tag, HolderLookup.Provider registries) {
        var result = new AgentLocations();
        if (TooManyAgents.newer(tag)) result.newer = tag.copy();
        for (var value : tag.getList("bodies", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) value;
            if (row.hasUUID("id")) result.entries.put(row.getUUID("id"), new Location(row.getString("agent"),
                row.getString("world"), row.getString("dimension"), new ChunkPos(row.getLong("chunk")), row.getString("owner")));
        }
        result.key = tag.getByteArray("key");
        for (var value : tag.getList("untold", Tag.TAG_INT_ARRAY)) result.untold.add(net.minecraft.nbt.NbtUtils.loadUUID(value));
        for (var value : tag.getList("stored", Tag.TAG_INT_ARRAY)) result.stored.add(net.minecraft.nbt.NbtUtils.loadUUID(value));
        // Saved before stored bodies were kept: any body may be stored until it is seen in the world.
        if (tag.getInt("format") < 2) result.stored.addAll(result.entries.keySet());
        for (var value : tag.getList("away", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) value;
            if (row.hasUUID("id")) result.away.put(row.getUUID("id"), row.getCompound("body"));
        }
        for (var value : tag.getList("gone", Tag.TAG_INT_ARRAY)) result.gone.add(net.minecraft.nbt.NbtUtils.loadUUID(value));
        return result;
    }

    private static ListTag ids(java.util.Set<UUID> ids) {
        var list = new ListTag();
        for (var id : ids) list.add(net.minecraft.nbt.NbtUtils.createUUID(id));
        return list;
    }
}
