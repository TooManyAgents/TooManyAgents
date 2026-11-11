package toomanyagents;

import java.util.HashMap;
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
    /** owner: the guest whose body it is, as on the body; blank for the host's. */
    record Location(String agent, String world, String dimension, ChunkPos chunk, String owner) {
        BlockPos center() { return chunk.getMiddleBlockPosition(0); }
    }
    final Map<UUID, Location> entries = new HashMap<>();
    /** Bodies destroyed while their owner was away, who is told when they return. */
    final java.util.Set<UUID> untold = new java.util.HashSet<>();
    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    static AgentLocations get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(AgentLocations::new, AgentLocations::load), "too_many_agents_locations");
    }

    void observe(Mob mob) {
        var data = mob.getPersistentData();
        var location = new Location(data.getString("too_many_agents_agent"), data.getString("too_many_agents_world"),
            mob.level().dimension().location().toString(), mob.chunkPosition(), data.getString("too_many_agents_owner"));
        if (!location.equals(entries.put(mob.getUUID(), location))) setDirty();
    }

    // Signs the stored bodies guests keep, so only what this world saved comes back into it. Never leaves the host.
    private byte[] key = new byte[0];

    byte[] key() {
        if (key.length == 0) { key = new byte[32]; new java.security.SecureRandom().nextBytes(key); setDirty(); }
        return key;
    }

    void remove(UUID id) { if (entries.remove(id) != null) setDirty(); }

    void untold(UUID id, boolean waiting) { if (waiting ? untold.add(id) : untold.remove(id)) setDirty(); }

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
        var lost = new ListTag();
        for (var id : untold) lost.add(net.minecraft.nbt.NbtUtils.createUUID(id));
        tag.put("untold", lost);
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
        return result;
    }
}
