package toomanyagents.stations;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Path;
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
import toomanyagents.LocalState;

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

    /** Where a placed station is, as last seen on the server. */
    public record Entry(Station station, String dimension, BlockPos pos) {
        public JsonObject json() {
            var row = station.json();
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
    /** Station id -> the player who placed it. A station without one is the world's owner's (Stations.owner). */
    private final Map<String, UUID> owners = new java.util.HashMap<>();
    /**
     * Portable project references resolve only through this computer's BB attachments. Each binding is its owner's, blank
     * for the world's owner's: no player's reference resolves, or is removed, through another's.
     */
    private JsonObject attachments = new JsonObject();
    private static final int MAX_BINDINGS = 256;
    private Path attachmentFile;
    private MinecraftServer server;
    /** A BB's identity and the projects stations may name there, with their colors. */
    public record Catalog(String instanceId, Map<String, String> colors) {
        public static final Catalog NONE = new Catalog("", Map.of());
    }
    /** Each connected owner's BB. A station or project block resolves through its owner's; a change checks the acting player's. */
    private Map<UUID, Catalog> catalogs = Map.of();
    /** The last BB of each player who left this world session, so their stations and project blocks look as they did. */
    private final Map<UUID, Catalog> departed = new java.util.HashMap<>();
    private final Set<StationBlockEntity> residentStationBlocks = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<ProjectBlockEntity> loadedProjectBlocks = Collections.newSetFromMap(new WeakHashMap<>());
    /**
     * What happened to a player's stations and agents while they were away, told when they return: line for them, notice
     * for the agent agentId, either may be blank. A few at most, newest last.
     */
    public record News(String agentId, String line, String notice) {}
    private final Map<UUID, java.util.List<News>> news = new java.util.HashMap<>();
    private static final int MAX_NEWS = 16;

    /** Keeps the newest MAX_NEWS lines for the player, and as many notices for agents, so many notices never push out a line. */
    public void tell(UUID player, News item) {
        var told = news.computeIfAbsent(player, id -> new java.util.ArrayList<>());
        told.add(item);
        boolean line = !item.line().isEmpty();
        if (told.stream().filter(old -> !old.line().isEmpty() == line).count() > MAX_NEWS)
            told.remove(told.stream().filter(old -> !old.line().isEmpty() == line).findFirst().orElseThrow());
        setDirty();
    }

    /** What a returning player is told, once, as their client takes it: agentId, line and notice in each row. */
    public JsonArray takeNews(UUID player) {
        var rows = new JsonArray();
        var told = news.remove(player);
        if (told == null) return rows;
        setDirty();
        for (var item : told) {
            var row = new JsonObject();
            row.addProperty("agentId", item.agentId());
            row.addProperty("line", item.line());
            row.addProperty("notice", item.notice());
            rows.add(row);
        }
        return rows;
    }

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
        index.server = server;
        if (index.loadAttachments()) index.refreshBindings();
        if (published == null || published.server != server) index.publish(server);
        return index;
    }

    private static StationIndex saved(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(StationIndex::new, StationIndex::load), FILE);
    }

    /** Server thread: the players recorded as placing stations, read without publishing, as the world's owner is decided. */
    public static Collection<UUID> placers(MinecraftServer server) { return java.util.List.copyOf(saved(server).owners.values()); }

    /** The latest snapshot for this server, safe to read from any thread. */
    public static JsonObject snapshot(MinecraftServer server) {
        var current = published;
        return current != null && current.server == server ? current.snapshot.deepCopy() : null;
    }

    public static long version() { return version; }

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
        return named.stream().filter(row -> server != null && Stations.owns(server, player, owners.get(row.station.id()))).findFirst().orElse(named.isEmpty() ? null : named.get(0));
    }

    /**
     * A station block joined the level: placed, loaded with its chunk, or made by a command. A block the index
     * already knows at this spot keeps its id, name and the index's occupant. Anything else is a new station with a
     * fresh id, unless its saved id is free (the index lost it). A copy of a known station never takes its occupant.
     */
    void added(StationBlockEntity block) {
        residentStationBlocks.add(block);
        var station = block.station();
        station = resolve(station);
        String dimension = block.dimension();
        var existing = station.id().isEmpty() ? null : entries.get(station.id());
        Station normalized;
        if (existing != null && existing.dimension.equals(dimension) && existing.pos.equals(block.getBlockPos())) {
            normalized = station.withName(existing.station.name()).withIdentity(station.id(), existing.station.agentId());
        } else {
            boolean keep = !station.id().isEmpty() && existing == null;
            String id = keep ? station.id() : UUID.randomUUID().toString();
            normalized = station.withIdentity(id, keep ? station.agentId() : "");
            normalized = normalized.withName(availableName(normalized.name(), id));
        }
        block.adopt(normalized);
        put(new Entry(normalized, dimension, block.getBlockPos()));
        changed(block.server());
    }

    /** A player placed the block: it joins the index, as theirs. Like a body, the world's owner's is unmarked, so it stays theirs wherever the world goes. */
    void placed(StationBlockEntity block, UUID owner) {
        added(block);
        var recorded = Stations.recorded(block.server(), owner);
        if (recorded != null) owners.put(block.station().id(), recorded);
        // Its project resolves through its owner's BB, now that it has one.
        block.adopt(resolve(block.station()));
        update(block);
    }

    /** The player who placed a station, as recorded: null is the world's owner (Stations.owner). */
    public UUID owner(String stationId) { return owners.get(stationId); }

    /** The block's record changed. */
    void update(StationBlockEntity block) {
        var station = block.station();
        var existing = entries.get(station.id());
        if (station.id().isEmpty() || existing != null && !existing.pos.equals(block.getBlockPos())) return;
        put(new Entry(station, block.dimension(), block.getBlockPos()));
        changed(block.server());
    }

    /** The block is gone: broken, replaced, or removed by a command. Unloading keeps it listed. */
    void removed(StationBlockEntity block) {
        residentStationBlocks.remove(block);
        var existing = entries.get(block.station().id());
        if (existing == null || !existing.pos.equals(block.getBlockPos()) || !existing.dimension.equals(block.dimension())) return;
        drop(block.station().id());
        owners.remove(block.station().id());
        changed(block.server());
    }

    /** Forgets stations in a loaded chunk whose block is gone, e.g. removed by an external world edit. */
    void chunkLoaded(ServerLevel level, ChunkPos chunk) {
        String dimension = level.dimension().location().toString();
        var gone = entries.values().stream().filter(entry -> entry.dimension.equals(dimension) && new ChunkPos(entry.pos).equals(chunk)
            && level.isLoaded(entry.pos) && !level.getBlockState(entry.pos).is(Stations.STATION.get())).toList();
        if (gone.isEmpty()) return;
        gone.forEach(entry -> { drop(entry.station.id()); owners.remove(entry.station.id()); });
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
        var updated = new Entry(entry.station.withIdentity(id, agentId), entry.dimension, entry.pos);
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
            if (Stations.owns(server, owner, owners.get(entry.station.id())) && entry.station.occupied()
                && !bodies.contains(entry.station.agentId())) setOccupant(server, entry.station.id(), "");
    }

    /** A player's BB, or none while it isn't connected. A player who left keeps their last until they return. owner is as recorded. */
    private Catalog catalog(UUID owner) {
        if (server == null || (owner = Stations.owner(server, owner)) == null) return Catalog.NONE;
        var connected = catalogs.get(owner);
        return connected != null ? connected : departed.getOrDefault(owner, Catalog.NONE);
    }

    /** Blank, or a project from the player's connected BB. Never a world project. Bindings only change while BB is connected. */
    String requireProject(UUID player, String projectId) {
        loadAttachments();
        if (attachmentFile == null) throw new IllegalArgumentException("Resolve this world's location before attaching a project.");
        var catalog = catalog(player);
        if (catalog.instanceId().isEmpty()) throw new IllegalArgumentException("BB is not connected, so the project can't be changed.");
        if (projectId.isEmpty() || catalog.colors().containsKey(projectId)) return projectId;
        throw new IllegalArgumentException("Choose one of BB's projects. A world's own project can't be used here.");
    }

    /** A project's color in the owner's BB. */
    public String color(UUID owner, String projectId) { return catalog(owner).colors().getOrDefault(projectId, ""); }

    public String color(Station station) { return color(owner(station.id()), station.projectId()); }

    /** A portable reference lets station items copy a project without carrying a BB ID. Each of a player's projects has one. */
    String attach(UUID player, String projectId) {
        requireProject(player, projectId);
        if (projectId.isEmpty()) return "";
        var catalog = catalog(player);
        String owner = ownerKey(player);
        int owned = 0;
        for (var entry : attachments.entrySet()) {
            if (!owner.equals(bindingOwner(entry.getValue()))) continue;
            if (bound(entry.getValue(), catalog, projectId)) return entry.getKey();
            owned++;
        }
        // A guest's grow the host's file, so they're bounded; the host's own aren't, as in singleplayer.
        if (owned >= MAX_BINDINGS && !Stations.isHost(server, player)) throw new IllegalArgumentException("Too many projects are linked to stations here. Remove some projects in BB first.");
        String reference = UUID.randomUUID().toString();
        var binding = new JsonObject();
        binding.addProperty("instanceId", catalog.instanceId());
        binding.addProperty("projectId", projectId);
        if (!owner.isEmpty()) binding.addProperty("owner", owner);
        attachments.add(reference, binding);
        saveAttachments();
        return reference;
    }

    /** Whether a saved binding names this project in the catalog's BB. */
    private static boolean bound(com.google.gson.JsonElement binding, Catalog catalog, String projectId) {
        return binding instanceof JsonObject row && catalog.instanceId().equals(text(row, "instanceId")) && projectId.equals(text(row, "projectId"));
    }

    /** Whose a binding is: a player's id, or blank for the world's owner's. */
    private static String bindingOwner(com.google.gson.JsonElement binding) {
        return binding instanceof JsonObject row ? text(row, "owner") : "";
    }

    private String ownerKey(UUID player) {
        var recorded = server == null ? null : Stations.recorded(server, Stations.owner(server, player));
        return recorded == null ? "" : recorded.toString();
    }

    Station resolve(Station station) { return station.withProject(project(owner(station.id()), station.projectRef())); }

    /** The project a portable reference names in the owner's BB, or blank. */
    public String project(UUID owner, String reference) {
        loadAttachments();
        var catalog = catalog(owner);
        if (attachmentFile == null || catalog.instanceId().isEmpty() || !(attachments.get(reference) instanceof JsonObject binding)
            || !ownerKey(owner).equals(bindingOwner(binding))) return "";
        String project = text(binding, "projectId");
        return bound(binding, catalog, project) && catalog.colors().containsKey(project) ? project : "";
    }

    private boolean loadAttachments() {
        // A world's local folder never changes once it is resolved, so the file is found once per server.
        if (server == null || attachmentFile != null) return false;
        var directory = LocalState.world(server);
        Path file = directory == null ? null : directory.resolve("stations.json");
        if (java.util.Objects.equals(file, attachmentFile)) return false;
        var saved = file == null ? new JsonObject() : LocalState.read(file);
        attachments = saved.get("projects") instanceof JsonObject projects ? projects : new JsonObject();
        attachmentFile = file;
        return true;
    }

    private void saveAttachments() {
        var data = new JsonObject();
        data.add("projects", attachments);
        LocalState.writeLater(attachmentFile, data);
    }

    private static String text(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }

    private void refreshBindings() {
        if (server == null) return;
        for (var entry : java.util.List.copyOf(entries.values())) {
            var station = resolve(entry.station);
            if (station.projectId().equals(entry.station.projectId())) continue;
            put(new Entry(station, entry.dimension, entry.pos));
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

    /** Removal from the player's BB detaches local bindings; the station and project block keep all their portable settings. */
    public void projectRemoved(MinecraftServer server, UUID player, String projectId) {
        loadAttachments();
        var catalog = catalog(player);
        if (projectId.isEmpty() || catalog.instanceId().isEmpty() || attachmentFile == null) return;
        String owner = ownerKey(player);
        var removed = attachments.entrySet().stream().filter(entry -> owner.equals(bindingOwner(entry.getValue())) && bound(entry.getValue(), catalog, projectId))
            .map(Map.Entry::getKey).toList();
        removed.forEach(attachments::remove);
        if (!removed.isEmpty()) saveAttachments();
        var allowed = new java.util.HashMap<>(catalog.colors());
        allowed.remove(projectId);
        var remaining = new Catalog(catalog.instanceId(), Map.copyOf(allowed));
        var connected = new java.util.HashMap<>(catalogs);
        connected.put(player, remaining);
        catalogs = Map.copyOf(connected);
        refreshBindings();
    }

    /** Publish each owner's BB identity and projects together, so IDs never resolve against another BB's listing. */
    public void catalogs(MinecraftServer server, Map<UUID, Catalog> players) {
        boolean reloaded = loadAttachments();
        if (!reloaded && catalogs.equals(players)) return;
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
            // Who placed it; blank is the host.
            var owner = owners.get(entry.station.id());
            row.addProperty("owner", owner == null ? "" : owner.toString());
            // Everyone sees a station's color, even where its project is hidden.
            row.addProperty("color", color(entry.station));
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
            var owner = owners.get(entry.station.id());
            if (owner != null) row.putUUID("owner", owner);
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
            away.add(row);
        });
        tag.put("departed", away);
        var told = new ListTag();
        news.forEach((player, items) -> items.forEach(item -> {
            var row = new CompoundTag();
            row.putUUID("player", player);
            row.putString("agentId", item.agentId());
            row.putString("line", item.line());
            row.putString("notice", item.notice());
            told.add(row);
        }));
        tag.put("news", told);
        tag.putInt("format", toomanyagents.TooManyAgents.SAVE_FORMAT);
        return tag;
    }

    private static StationIndex load(CompoundTag tag, HolderLookup.Provider registries) {
        var index = new StationIndex();
        if (toomanyagents.TooManyAgents.newer(tag)) index.newer = tag.copy();
        for (var item : tag.getList("stations", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) item;
            var station = Station.CODEC.parse(NbtOps.INSTANCE, row.get("station")).result().orElse(null);
            var pos = NbtUtils.readBlockPos(row, "pos").orElse(null);
            if (station == null || pos == null || station.id().isEmpty()) continue;
            index.put(new Entry(station, row.getString("dimension"), pos));
            if (row.hasUUID("owner")) index.owners.put(station.id(), row.getUUID("owner"));
        }
        for (var item : tag.getList("departed", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) item;
            if (!row.hasUUID("owner")) continue;
            var colors = new java.util.HashMap<String, String>();
            var saved = row.getCompound("colors");
            for (var key : saved.getAllKeys()) colors.put(key, saved.getString(key));
            index.departed.put(row.getUUID("owner"), new Catalog(row.getString("instanceId"), Map.copyOf(colors)));
        }
        for (var item : tag.getList("news", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) item;
            if (row.hasUUID("player")) index.news.computeIfAbsent(row.getUUID("player"), id -> new java.util.ArrayList<>())
                .add(new News(row.getString("agentId"), row.getString("line"), row.getString("notice")));
        }
        return index;
    }
}
