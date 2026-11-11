package toomanyagents;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * The world's identity and owner, in its world.json. Accessed on the server thread; only serialized snapshots leave that
 * thread. A host's computer also remembers where each world is, so a moved or copied world asks which it is.
 */
public final class WorldState {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final Map<MinecraftServer,WorldState> OPEN = new WeakHashMap<>();
    private final Path folder, file;
    // Volatile for resolvedId, the one reader off the server thread.
    private volatile JsonObject data;
    private String previousPath = "";
    private volatile boolean needsDecision;
    // Decided once as the world opens: resolving a copy keeps the owner.
    private final UUID owner;
    private boolean locationUnreadable, newerFormat;

    boolean needsDecision() { return needsDecision; }

    private WorldState(MinecraftServer server) throws IOException {
        folder = server.getWorldPath(LevelResource.ROOT).toRealPath();
        file = folder.resolve("too-many-agents/world.json");
        var record = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonObject()
            : JsonState.object("id",UUID.randomUUID().toString());
        // Every version rewrites both records on opening, so they carry the newest format that used this world.
        newerFormat = JsonState.newer(record);
        data = JsonState.object("id",JsonState.text(record,"id"));
        UUID.fromString(id());
        // The first player to host the world owns what carries no owner: see Stations.owner.
        String recorded = JsonState.text(record,"owner");
        var host = toomanyagents.stations.Stations.host(server);
        var first = !recorded.isBlank() ? UUID.fromString(recorded) : host;
        // Hosted by someone else, and no other player owns anything in it: the same player on another account or name,
        // or a world given to them. It is theirs now. Otherwise its owner may be a friend who hosted it, and keeps theirs.
        if (host != null && first != null && !first.equals(host) && !othersOwn(server, host)) {
            LOG.info("This world's owner was another player, who owns nothing else here: it is now this host's.");
            first = host;
        }
        owner = first;
        if (owner != null) data.addProperty("owner",owner.toString());
        if (JsonState.flag(record,"shared")) data.addProperty("shared",true);
        // A dedicated server's world.json is its identity: no one's local records follow it from folder to folder.
        if (server.isDedicatedServer()) { if (!newerFormat) JsonState.write(file,data); return; }
        var location = LocalState.world(id()).resolve("location.json");
        if (!Files.notExists(location)) {
            // This record protects ownership. Never treat corrupt data as a first visit to this computer.
            try {
                var saved = JsonParser.parseString(Files.readString(location)).getAsJsonObject();
                newerFormat |= JsonState.newer(saved);
                var directory = saved.get("directory");
                if (directory == null || !directory.isJsonPrimitive() || !directory.getAsJsonPrimitive().isString()
                    || directory.getAsString().isBlank() || !Path.of(directory.getAsString()).isAbsolute())
                    throw new IllegalArgumentException("Invalid saved world directory");
                previousPath = directory.getAsString();
            } catch (IOException | RuntimeException failure) {
                locationUnreadable = true;
            }
        }
        if (newerFormat || locationUnreadable || !previousPath.isBlank() && !previousPath.equals(folder.toString())) {
            // A different path might be a moved original or a separate copy. Never guess conversation ownership.
            // A newer version's records stay untouched until that version opens the world again.
            needsDecision = true;
        } else register();
    }
    /** Whether a player other than this one is recorded as owning a body, station, ward or screen in the world. */
    private static boolean othersOwn(MinecraftServer server, UUID player) {
        String self = player.toString();
        for (var location : AgentLocations.get(server).entries.values())
            if (!location.owner().isEmpty() && !location.owner().equals(self)) return true;
        var placers = new ArrayList<UUID>(toomanyagents.stations.StationIndex.placers(server));
        placers.addAll(toomanyagents.wards.Wards.placers(server));
        placers.addAll(toomanyagents.screens.ScreenServer.placers(server));
        return placers.stream().anyMatch(placer -> !placer.equals(player));
    }

    /** Server thread: a player joined from another client. The world stays known as shared, for its agents' instructions. */
    static synchronized void joined(MinecraftServer server) {
        var state = get(server);
        if (JsonState.flag(state.data,"shared")) return;
        var next = state.data.deepCopy();
        next.addProperty("shared",true);
        state.data = next;
        // A world waiting for its move-or-copy decision is written when it's decided.
        if (state.needsDecision) return;
        try { JsonState.write(state.file,next); }
        catch (IOException failure) { LOG.warn("Could not record that this world is shared", failure); }
    }

    /** Server thread: whether anyone has ever joined the world from another client. */
    static boolean shared(MinecraftServer server) { return JsonState.flag(get(server).data,"shared"); }

    static synchronized WorldState get(MinecraftServer server) {
        return OPEN.computeIfAbsent(server,key -> {
            try { return new WorldState(key); }
            catch (IOException failure) { throw new IllegalStateException("Could not load world identity; saved files were preserved.",failure); }
        });
    }
    /** Any thread: the opened world's ID, or null before it opens or while it waits for a decision. */
    static synchronized String resolvedId(MinecraftServer server) {
        var state = OPEN.get(server);
        return state == null || state.needsDecision ? null : state.id();
    }
    String id() { return JsonState.text(data,"id"); }

    /** The player whose things carry no owner, or null when no one has hosted the world from their client. */
    public static UUID owner(MinecraftServer server) {
        return server == null ? null : get(server).owner;
    }
    String activeId() { return needsDecision ? "unresolved:" + folder : id(); }
    JsonObject snapshot() {
        var result = data.deepCopy();
        result.addProperty("directory",folder.toString());
        result.addProperty("name",folder.getFileName().toString());
        result.addProperty("needsDecision",needsDecision);
        result.addProperty("locationUnreadable",locationUnreadable);
        result.addProperty("newerFormat",newerFormat);
        result.addProperty("previousDirectory",previousPath);
        return result;
    }
    private void register() throws IOException {
        JsonState.write(file,data);
        LocalState.write(LocalState.world(id()).resolve("location.json"), JsonState.object("directory",folder.toString()));
    }
    JsonObject resolve(String choice) throws IOException {
        if (!needsDecision) return snapshot();
        if (newerFormat) throw new IllegalArgumentException(TooManyAgents.NEWER_FORMAT);
        if (choice.equals("move")) {
            if (locationUnreadable) throw new IllegalArgumentException("Restore the local location.json record and reopen the world before reconnecting it as the original. You can still open it as a separate copy.");
            Path previousMarker = Path.of(previousPath).resolve("too-many-agents/world.json");
            boolean originalExists = Files.exists(previousMarker)
                ? id().equals(JsonState.text(JsonParser.parseString(Files.readString(previousMarker)).getAsJsonObject(),"id"))
                : Files.exists(Path.of(previousPath));
            if (originalExists) throw new IllegalArgumentException("The original world still exists. Choose a separate copy.");
        } else if (choice.equals("copy")) {
            var copy = JsonState.object("id",UUID.randomUUID().toString());
            if (data.has("owner")) copy.add("owner",data.get("owner"));
            if (data.has("shared")) copy.add("shared",data.get("shared"));
            data = copy;
        } else throw new IllegalArgumentException("Choose move or copy for this relocated world.");
        register(); needsDecision = false; locationUnreadable = false;
        return snapshot();
    }
}
