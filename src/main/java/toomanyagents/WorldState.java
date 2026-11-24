package toomanyagents;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * The world's identity, in its world.json. Accessed on the server thread; only serialized snapshots leave that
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
    private boolean locationUnreadable, newerFormat;
    // Why world.json can't be read. It stays as it is until the host opens the world as a separate copy.
    private Exception unreadable;

    boolean needsDecision() { return needsDecision; }

    private WorldState(MinecraftServer server) throws IOException {
        folder = server.getWorldPath(LevelResource.ROOT).toRealPath();
        file = folder.resolve("too-many-agents/world.json");
        JsonObject record;
        try {
            record = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonObject()
                : JsonState.object("id",UUID.randomUUID().toString());
            UUID.fromString(JsonState.text(record,"id"));
        } catch (IOException | RuntimeException failure) {
            // Never take a damaged identity for a new world: its agents' records would be left behind.
            unreadable = failure;
            record = JsonState.object("id",UUID.randomUUID().toString());
        }
        // Every version rewrites both records on opening, so they carry the newest format that used this world.
        newerFormat = JsonState.newer(record);
        data = JsonState.object("id",JsonState.text(record,"id"));
        if (record.get("shared") instanceof JsonPrimitive shared && shared.isBoolean() && shared.getAsBoolean()) data.addProperty("shared",true);
        // A dedicated server's world.json is its identity: no one's local records follow it from folder to folder.
        // No one there can choose, so an unreadable one is set aside for a new identity.
        if (server.isDedicatedServer()) {
            try {
                if (unreadable instanceof IOException failure && !LocalState.damaged(failure)) throw failure;
                if (unreadable != null) LocalState.setAside(file,unreadable);
                if (!newerFormat) JsonState.write(file,data);
            } catch (IOException | RuntimeException failure) { LOG.warn("Could not save world identity {}",file,failure); }
            return;
        }
        if (unreadable != null) LOG.warn("Could not read world identity {}, kept until the host chooses how to open the world",file,unreadable);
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
        if (newerFormat || unreadable != null || locationUnreadable || !previousPath.isBlank() && !previousPath.equals(folder.toString())) {
            // A different path might be a moved original or a separate copy. Never guess conversation ownership.
            // A newer version's records stay untouched until that version opens the world again.
            needsDecision = true;
        } else {
            // A world whose records can't be written still opens, and tries again next time.
            try { register(); }
            catch (IOException | RuntimeException failure) { LOG.warn("Could not save world identity {}",file,failure); }
        }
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

    String activeId() { return needsDecision ? "unresolved:" + folder : id(); }
    JsonObject snapshot() {
        var result = data.deepCopy();
        result.addProperty("directory",folder.toString());
        result.addProperty("name",folder.getFileName().toString());
        result.addProperty("needsDecision",needsDecision);
        result.addProperty("locationUnreadable",locationUnreadable || unreadable != null);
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
            if (unreadable != null) throw new IllegalArgumentException("This world's too-many-agents/world.json can't be read. Restore it and reopen the world before reconnecting it as the original. You can still open it as a separate copy.");
            if (locationUnreadable) throw new IllegalArgumentException("Restore the local location.json record and reopen the world before reconnecting it as the original. You can still open it as a separate copy.");
            Path previousMarker = Path.of(previousPath).resolve("too-many-agents/world.json");
            boolean originalExists = Files.exists(previousMarker)
                ? id().equals(JsonState.text(JsonParser.parseString(Files.readString(previousMarker)).getAsJsonObject(),"id"))
                : Files.exists(Path.of(previousPath));
            if (originalExists) throw new IllegalArgumentException("The original world still exists. Choose a separate copy.");
        } else if (choice.equals("copy")) {
            if (unreadable != null) { LocalState.setAside(file,unreadable); unreadable = null; }
            var copy = JsonState.object("id",UUID.randomUUID().toString());
            if (data.has("shared")) copy.add("shared",data.get("shared"));
            data = copy;
        } else throw new IllegalArgumentException("Choose move or copy for this relocated world.");
        register(); needsDecision = false; locationUnreadable = false;
        return snapshot();
    }
}
