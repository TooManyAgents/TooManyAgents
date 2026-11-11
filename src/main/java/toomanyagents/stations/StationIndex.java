package toomanyagents.stations;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Every placed station, including unloaded chunks, so listing, names and occupancy work anywhere. Occupancy can change
 * while a station's chunk is unloaded, so the index wins over the block's saved occupant when the chunk loads again.
 * Server thread only; readers on other threads use the published snapshot.
 */
public final class StationIndex extends SavedData {
    private static final String FILE = "too_many_agents_stations";
    private static final String[] ADJECTIVES = {"oak", "birch", "maple", "cedar", "amber", "slate", "copper", "ivory",
        "quiet", "sunny", "cozy", "tidy", "bright", "mossy", "misty", "golden",
        "walnut", "cherry", "pine", "elm", "spruce", "willow", "hazel", "linen",
        "velvet", "brass", "bronze", "iron", "pewter", "marble", "granite", "flint",
        "chalk", "clay", "sandy", "dusty", "smoky", "shady", "breezy", "airy",
        "snug", "warm", "cool", "calm", "still", "hushed", "sleepy", "mellow",
        "rustic", "humble", "little", "hidden", "sunlit", "moonlit", "starry", "rainy",
        "snowy", "frosty", "dewy", "leafy", "mint", "plum", "coral", "russet"};
    private static final String[] PLACES = {"desk", "bench", "nook", "loft", "booth", "studio", "corner", "alcove",
        "table", "workshop", "den", "perch", "bay", "porch", "attic", "atelier",
        "annex", "arbor", "archive", "balcony", "barn", "cabin", "cellar", "chamber",
        "closet", "cottage", "counter", "court", "cove", "cubby", "deck", "depot",
        "dock", "forge", "foundry", "gallery", "garden", "garret", "gazebo", "hall",
        "hearth", "hut", "kiosk", "lab", "landing", "ledge", "library", "lodge",
        "mill", "office", "outpost", "parlor", "pantry", "patio", "pavilion", "pier",
        "roost", "shed", "shop", "stall", "study", "terrace", "tower", "vault"};

    /** Where a placed station is, as last seen on the server, and whose its block says it is (Stations.owner): null is no one's. */
    public record Entry(Station station, String dimension, BlockPos pos, UUID owner) {
        public JsonObject json() {
            var row = station.json();
            row.addProperty("owner", owner == null ? "" : owner.toString());
            row.addProperty("dimension", dimension);
            row.add("pos", xyz(pos));
            // The area as a block-inclusive box, for outlines and screen linking.
            row.add("min", xyz(station.min(pos)));
            row.add("max", xyz(station.max(pos)));
            return row;
        }

        private static JsonArray xyz(BlockPos pos) {
            var xyz = new JsonArray();
            xyz.add(pos.getX()); xyz.add(pos.getY()); xyz.add(pos.getZ());
            return xyz;
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private MinecraftServer server;
    /**
     * A BB's identity, the projects stations may name there with their colors, and its owner's portable reference to each
     * (reference -> project), which stations, project blocks and items save instead of BB's ids. Owners keep their
     * references with their records for the world and send them with their projects, so they resolve whoever hosts.
     */
    public record Catalog(String instanceId, Map<String, String> colors, Map<String, String> refs) {
        public static final Catalog NONE = new Catalog("", Map.of(), Map.of());
    }
    /** Each connected owner's BB. A station or project block resolves through its owner's; a change checks the acting player's. */
    private Map<UUID, Catalog> catalogs = Map.of();
    /** The last BB of each player who left this world session, so their stations and project blocks look as they did. */
    private final Map<UUID, Catalog> departed = new java.util.HashMap<>();
    private final Set<StationBlockEntity> residentStationBlocks = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<ProjectBlockEntity> loadedProjectBlocks = Collections.newSetFromMap(new WeakHashMap<>());
    /** Owners whose orphaned stations were freed this world session. */
    private final Set<UUID> orphansReleased = new java.util.HashSet<>();
    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    /** Agent id -> the station it occupies, the first in entries; built from entries, and dropped whenever they change. */
    private Map<String, Entry> occupants;

    /** What is published: the snapshot, and the chunks holding stations by dimension, for the chunk-load listener on any thread. */
    private record Published(MinecraftServer server, JsonObject snapshot, Map<String, Set<Long>> chunks) {}
    private static volatile Published published;
    /** Bumped with every publish, so what is built from the stations is built again only when they changed. */
    private static volatile long version;

    public static StationIndex get(MinecraftServer server) {
        var index = saved(server);
        // Stations resolve at once through the last BB of each player who left, until their owners return.
        if (index.server == null) { index.server = server; index.refreshBindings(); }
        if (published == null || published.server != server) index.publish(server);
        return index;
    }

    private static StationIndex saved(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(StationIndex::new, (tag, registries) -> load(tag, server)), FILE);
    }

    /** The latest snapshot for this server, safe to read from any thread. */
    public static JsonObject snapshot(MinecraftServer server) {
        var current = published;
        return current != null && current.server == server ? current.snapshot.deepCopy() : null;
    }

    public static long version() { return version; }

    /** The server stopped: its snapshot goes with it. */
    public static void stopped() { published = null; }

    /** Any thread: whether a station may be in this chunk; true before this server's stations are published. */
    static boolean mayHold(ServerLevel level, ChunkPos chunk) {
        var current = published;
        if (current == null || current.server != level.getServer()) return true;
        var chunks = current.chunks.get(level.dimension().location().toString());
        return chunks != null && chunks.contains(chunk.toLong());
    }

    public Collection<Entry> entries() { return entries.values(); }

    private void put(Entry entry) { entries.put(entry.station.id(), entry); occupants = null; }

    private void drop(String id) { entries.remove(id); occupants = null; }

    /** A station by UUID, or by name ignoring capitalization. */
    public Entry find(String idOrName) { return find(idOrName, null); }

    /** By id, else by name: that player's station first, since two players may use one name. */
    public Entry find(String idOrName, UUID player) {
        var entry = entries.get(idOrName);
        if (entry != null) return entry;
        var named = entries.values().stream().filter(row -> row.station.name().equalsIgnoreCase(idOrName.strip())).toList();
        return named.stream().filter(row -> Stations.owns(player, row.owner)).findFirst().orElse(named.isEmpty() ? null : named.get(0));
    }

    /**
     * A station block joined the level: placed, loaded with its chunk, or made by a command. A block the index
     * already knows at this spot keeps its id, name and the index's occupant. Anything else is a new station with a
     * fresh id, unless its saved id is free (the index lost it, or an undo put it back). A copy of a known station never
     * takes its occupant. Its owner is the block's.
     */
    void added(StationBlockEntity block) {
        residentStationBlocks.add(block);
        var station = block.station();
        String dimension = block.dimension();
        var existing = station.id().isEmpty() ? null : entries.get(station.id());
        Station normalized;
        if (existing != null && existing.dimension.equals(dimension) && existing.pos.equals(block.getBlockPos())) {
            normalized = station.withName(existing.station.name()).withIdentity(station.id(), existing.station.agentId());
            block.inherit(existing.owner);
        } else {
            boolean keep = !station.id().isEmpty() && existing == null;
            String id = keep ? station.id() : UUID.randomUUID().toString();
            normalized = station.withIdentity(id, keep ? station.agentId() : "");
            normalized = normalized.withName(availableName(normalized.name(), id));
        }
        normalized = resolve(normalized, block.owner());
        block.adopt(normalized);
        put(new Entry(normalized, dimension, block.getBlockPos(), block.owner()));
        changed(block.server());
    }

    /**
     * A player, their agent or a machine placed the block, with these settings: a new station, owner's. Never one with an
     * id or occupant from its item, which a creative pick of an occupied station could carry.
     */
    void placed(StationBlockEntity block, Station settings, UUID owner) {
        block.adopt(settings.settings());
        block.ownedBy(owner);
        added(block);
    }

    /** The block's record changed. */
    void update(StationBlockEntity block) {
        var station = block.station();
        var existing = entries.get(station.id());
        if (station.id().isEmpty() || existing != null && !existing.pos.equals(block.getBlockPos())) return;
        put(new Entry(station, block.dimension(), block.getBlockPos(), block.owner()));
        changed(block.server());
    }

    /** The block is gone: broken, replaced, or removed by a command. Unloading keeps it listed. */
    void removed(StationBlockEntity block) {
        residentStationBlocks.remove(block);
        var existing = entries.get(block.station().id());
        if (existing == null || !existing.pos.equals(block.getBlockPos()) || !existing.dimension.equals(block.dimension())) return;
        drop(block.station().id());
        changed(block.server());
    }

    /** Forgets stations in a loaded chunk whose block is gone, e.g. removed by an external world edit. */
    void chunkLoaded(ServerLevel level, ChunkPos chunk) {
        String dimension = level.dimension().location().toString();
        var gone = entries.values().stream().filter(entry -> entry.dimension.equals(dimension) && new ChunkPos(entry.pos).equals(chunk)
            && level.isLoaded(entry.pos) && !level.getBlockState(entry.pos).is(Stations.STATION.get())).toList();
        if (gone.isEmpty()) return;
        gone.forEach(entry -> drop(entry.station.id()));
        changed(level.getServer());
    }

    /**
     * Sets or clears a station's occupant, loaded or not. One station per agent and one agent per station.
     * Returns the updated entry.
     */
    public Entry setOccupant(MinecraftServer server, String id, String agentId) {
        var entry = entries.get(id);
        if (entry == null) throw new IllegalArgumentException("Unknown station.");
        if (!agentId.isEmpty()) {
            if (entry.station.occupied() && !entry.station.agentId().equals(agentId))
                throw new IllegalArgumentException("That station is occupied.");
            if (entries.values().stream().anyMatch(row -> row != entry && row.station.agentId().equals(agentId)))
                throw new IllegalArgumentException("That agent already has a station.");
        }
        var updated = new Entry(entry.station.withIdentity(id, agentId), entry.dimension, entry.pos, entry.owner);
        put(updated);
        var level = level(server, entry);
        if (level != null && level.isLoaded(entry.pos) && level.getBlockEntity(entry.pos) instanceof StationBlockEntity block
            && block.station().id().equals(id)) block.adopt(updated.station);
        // Losing FULL tickets does not immediately discard the block entity. If unloading is
        // canceled, that same object returns without onLoad, so keep its occupant current too.
        for (var block : residentStationBlocks) {
            if (!block.isRemoved() && block.station().id().equals(id) && block.dimension().equals(entry.dimension)
                && block.getBlockPos().equals(entry.pos) && !block.station().equals(updated.station)) block.adopt(updated.station);
        }
        changed(server);
        return updated;
    }

    /** The station an agent occupies, or null. */
    public Entry occupiedBy(String agentId) {
        if (agentId.isEmpty()) return null;
        if (occupants == null) {
            occupants = new java.util.HashMap<>();
            for (var entry : entries.values()) if (entry.station.occupied()) occupants.putIfAbsent(entry.station.agentId(), entry);
        }
        return occupants.get(agentId);
    }

    /**
     * Gives a free station in the agent's project to the agent, whose body will spawn there. The station's chunk
     * must be loaded, so its block and area are real.
     */
    public Entry claim(MinecraftServer server, String idOrName, UUID owner, String agentId, String projectId) {
        var entry = find(idOrName, owner);
        if (entry == null) throw new IllegalArgumentException("Unknown station: " + idOrName + ".");
        if (entry.station.projectId().isEmpty()) throw new IllegalArgumentException("Station " + entry.station.name() + " has no project yet.");
        if (!entry.station.projectId().equals(projectId))
            throw new IllegalArgumentException("Station " + entry.station.name() + " belongs to another project.");
        var level = level(server, entry);
        if (level == null || !level.isLoaded(entry.pos) || !(level.getBlockEntity(entry.pos) instanceof StationBlockEntity block)
            || !block.station().id().equals(entry.station.id()))
            throw new IllegalArgumentException("Station " + entry.station.name() + " is in an unloaded area. Go near it first.");
        return setOccupant(server, entry.station.id(), agentId);
    }

    /** Frees the agent's station, if it has one. */
    public void release(MinecraftServer server, String agentId) {
        var entry = occupiedBy(agentId);
        if (entry != null) setOccupant(server, entry.station.id(), "");
    }

    /**
     * Once per owner and world session, after that owner's agent records load: frees the owner's stations whose occupant
     * has no body, e.g. a spawn interrupted before its body was saved. Later occupants are only ever set with a body.
     */
    public void releaseOrphans(MinecraftServer server, UUID owner, Set<String> bodies) {
        if (!orphansReleased.add(owner)) return;
        for (var entry : java.util.List.copyOf(entries.values()))
            if (Stations.owns(owner, entry.owner) && entry.station.occupied()
                && !bodies.contains(entry.station.agentId())) setOccupant(server, entry.station.id(), "");
    }

    /** A player's BB, or none while it isn't connected. A player who left keeps their last until they return. */
    private Catalog catalog(UUID owner) {
        if (owner == null) return Catalog.NONE;
        var connected = catalogs.get(owner);
        return connected != null ? connected : departed.getOrDefault(owner, Catalog.NONE);
    }

    /** Blank, or a project from the player's connected BB. Never a world project. Bindings only change while BB is connected. */
    String requireProject(UUID player, String projectId) {
        var catalog = catalog(player);
        if (catalog.instanceId().isEmpty()) throw new IllegalArgumentException("BB is not connected, so the project can't be changed.");
        if (projectId.isEmpty() || catalog.colors().containsKey(projectId)) return projectId;
        throw new IllegalArgumentException("Choose one of BB's projects. A world's own project can't be used here.");
    }

    /** A project's color in the owner's BB. */
    public String color(UUID owner, String projectId) { return catalog(owner).colors().getOrDefault(projectId, ""); }

    public String color(Entry entry) { return color(entry.owner, entry.station.projectId()); }

    /** The player's portable reference to one of their BB's projects, or blank for none. */
    String attach(UUID player, String projectId) {
        if (requireProject(player, projectId).isEmpty()) return "";
        return catalog(player).refs().entrySet().stream().filter(ref -> ref.getValue().equals(projectId)).map(Map.Entry::getKey)
            .findFirst().orElseThrow(() -> new IllegalArgumentException("BB is not connected, so the project can't be changed."));
    }

    private Station resolve(Station station, UUID owner) { return station.withProject(project(owner, station.projectRef())); }

    /** The project a portable reference names in the owner's BB, or blank. */
    public String project(UUID owner, String reference) {
        var catalog = catalog(owner);
        String project = catalog.refs().getOrDefault(reference, "");
        return catalog.colors().containsKey(project) ? project : "";
    }

    private void refreshBindings() {
        for (var entry : java.util.List.copyOf(entries.values())) {
            var station = resolve(entry.station, entry.owner);
            if (station.projectId().equals(entry.station.projectId())) continue;
            put(new Entry(station, entry.dimension, entry.pos, entry.owner));
            for (var block : residentStationBlocks)
                if (!block.isRemoved() && block.station().id().equals(station.id())) block.adopt(station);
        }
        for (var block : java.util.List.copyOf(residentStationBlocks))
            if (!block.isRemoved()) block.refreshAppearance();
        for (var block : java.util.List.copyOf(loadedProjectBlocks)) if (!block.isRemoved()) resolve(block);
        // Colors may have changed with the projects.
        publish(server);
    }

    void resolve(ProjectBlockEntity block) {
        var colors = catalog(block.owner()).colors();
        String projectId = project(block.owner(), block.projectRef());
        block.binding(projectId, colors.containsKey(projectId) ? colors.get(projectId) : block.color());
    }

    /** Removal from the player's BB unlinks its stations and project blocks at once; they keep all their portable settings. */
    public void projectRemoved(MinecraftServer server, UUID player, String projectId) {
        var catalog = catalog(player);
        if (projectId.isEmpty() || catalog.instanceId().isEmpty()) return;
        var allowed = new java.util.HashMap<>(catalog.colors());
        allowed.remove(projectId);
        var remaining = new Catalog(catalog.instanceId(), Map.copyOf(allowed), catalog.refs());
        var connected = new java.util.HashMap<>(catalogs);
        connected.put(player, remaining);
        catalogs = Map.copyOf(connected);
        refreshBindings();
    }

    /** Publish each owner's BB identity and projects together, so IDs never resolve against another BB's listing. */
    public void catalogs(MinecraftServer server, Map<UUID, Catalog> players) {
        if (catalogs.equals(players)) return;
        for (var player : catalogs.entrySet()) if (!players.containsKey(player.getKey())) departed.put(player.getKey(), player.getValue());
        players.keySet().forEach(departed::remove);
        setDirty();
        catalogs = Map.copyOf(players);
        refreshBindings();
    }

    void projectBlockLoaded(ProjectBlockEntity block) {
        loadedProjectBlocks.add(block);
        block.identify();
        resolve(block);
    }

    void projectBlockUnloaded(ProjectBlockEntity block) { loadedProjectBlocks.remove(block); }

    /** The station's level, or null when its dimension is gone. */
    public static ServerLevel level(MinecraftServer server, Entry entry) {
        var dimension = ResourceLocation.tryParse(entry.dimension);
        return dimension == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
    }

    /** A valid name no other station uses, ignoring capitalization. */
    String requireName(String name, String id) {
        name = Station.validName(name);
        if (nameTaken(name, id)) throw new IllegalArgumentException("That station name is already in use. Choose another name.");
        return name;
    }

    private boolean nameTaken(String name, String id) {
        return entries.values().stream().anyMatch(entry -> !entry.station.id().equals(id) && entry.station.name().equalsIgnoreCase(name));
    }

    /** Placed items keep their name when possible. Blank ones get a readable pair; collisions get a suffix. */
    private String availableName(String preferred, String id) {
        String base;
        try { base = Station.validName(preferred); }
        catch (IllegalArgumentException ignored) {
            int hash = id.hashCode();
            base = ADJECTIVES[Math.floorMod(hash, ADJECTIVES.length)] + "-" + PLACES[Math.floorMod(hash / ADJECTIVES.length, PLACES.length)];
        }
        String name = base;
        for (int suffix = 2; nameTaken(name, id); suffix++) {
            String tail = "-" + suffix;
            int length = Math.min(base.codePointCount(0, base.length()), Station.MAX_NAME - tail.length());
            name = base.substring(0, base.offsetByCodePoints(0, length)) + tail;
        }
        return name;
    }

    private void changed(MinecraftServer server) {
        setDirty();
        publish(server);
    }

    private void publish(MinecraftServer server) {
        var stations = new JsonArray();
        var chunks = new java.util.HashMap<String, Set<Long>>();
        for (var entry : entries.values()) {
            chunks.computeIfAbsent(entry.dimension, dimension -> new java.util.HashSet<>()).add(ChunkPos.asLong(entry.pos));
            var row = entry.json();
            // Everyone sees a station's color, even where its project is hidden.
            row.addProperty("color", color(entry));
            stations.add(row);
        }
        var result = new JsonObject();
        result.add("stations", stations);
        published = new Published(server, result, chunks);
        version++;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        if (newer != null) return newer.copy();
        var list = new ListTag();
        for (var entry : entries.values()) {
            var row = new CompoundTag();
            Station.CODEC.encodeStart(NbtOps.INSTANCE, entry.station).ifSuccess(value -> row.put("station", value));
            row.putString("dimension", entry.dimension);
            row.put("pos", NbtUtils.writeBlockPos(entry.pos));
            if (entry.owner != null) row.putUUID("owner", entry.owner);
            list.add(row);
        }
        tag.put("stations", list);
        // Guests who left keep their BB's projects here, across restarts, until they return.
        var away = new ListTag();
        departed.forEach((owner, catalog) -> {
            var row = new CompoundTag();
            row.putUUID("owner", owner);
            row.putString("instanceId", catalog.instanceId());
            var colors = new CompoundTag();
            catalog.colors().forEach(colors::putString);
            row.put("colors", colors);
            var refs = new CompoundTag();
            catalog.refs().forEach(refs::putString);
            row.put("refs", refs);
            away.add(row);
        });
        tag.put("departed", away);
        tag.putInt("format", toomanyagents.TooManyAgents.SAVE_FORMAT);
        return tag;
    }

    private static StationIndex load(CompoundTag tag, MinecraftServer server) {
        var index = new StationIndex();
        if (toomanyagents.TooManyAgents.newer(tag)) index.newer = tag.copy();
        for (var item : tag.getList("stations", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) item;
            var station = Station.CODEC.parse(NbtOps.INSTANCE, row.get("station")).result().orElse(null);
            var pos = NbtUtils.readBlockPos(row, "pos").orElse(null);
            if (station == null || pos == null || station.id().isEmpty()) continue;
            index.put(new Entry(station, row.getString("dimension"), pos, Stations.owner(server, row.hasUUID("owner") ? row.getUUID("owner") : null)));
        }
        for (var item : tag.getList("departed", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) item;
            if (!row.hasUUID("owner")) continue;
            index.departed.put(row.getUUID("owner"), new Catalog(row.getString("instanceId"), strings(row.getCompound("colors")), strings(row.getCompound("refs"))));
        }
        return index;
    }

    private static Map<String, String> strings(CompoundTag tag) {
        var values = new java.util.HashMap<String, String>();
        for (var key : tag.getAllKeys()) values.put(key, tag.getString(key));
        return Map.copyOf(values);
    }
}
