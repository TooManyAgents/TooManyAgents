package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

/** Computer-local data; managed test clients never share it with the personal game. */
public final class LocalState {
    private static final Logger LOG = LogUtils.getLogger();
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "too-many-agents-local-state");
        thread.setDaemon(true);
        return thread;
    });
    private static final Map<Path, Pending> PENDING = new HashMap<>();

    private static final class Pending {
        JsonObject data;
        final CompletableFuture<Void> done = new CompletableFuture<>();
    }

    private LocalState() {}

    /** A person's own folder; a dedicated server's account isn't a person's, so it keeps its records with the server. */
    public static Path root() {
        return !Boolean.getBoolean("too_many_agents.devWorld") && !net.neoforged.fml.loading.FMLEnvironment.dist.isDedicatedServer()
            ? Path.of(System.getProperty("user.home"), ".too-many-agents")
            : FMLPaths.GAMEDIR.get().resolve("too-many-agents/local").toAbsolutePath();
    }

    /**
     * Everything this player keeps about a world, the same whether they host it or join it: agent records and the listen
     * setting, screen pages, the hosts they accepted. A friend's copy of the world has the same id, so the same folder.
     */
    public static Path world(String id) {
        return root().resolve("worlds").resolve(UUID.fromString(id).toString());
    }

    /**
     * This world's agent records. Earlier versions kept a joined world's records apart, in joined/<id>; they are taken in
     * the first time. Where both have agents, both are kept, and an agent in both keeps the record made here, as does the
     * listen setting. The old file stays beside, renamed as adopted.
     */
    public static Path agentRecords(String id) {
        String name = UUID.fromString(id).toString();
        var records = world(id).resolve("agents.json");
        var oldRecords = root().resolve("joined").resolve(name).resolve("agents.json");
        if (!Files.exists(oldRecords)) return records;
        var kept = read(records);
        var adopted = read(oldRecords);
        try {
            // Records with no agents are only what opening the world made, and so is an empty workspace: the joined ones are this world's.
            if (!(kept.get("agents") instanceof JsonArray agents) || agents.isEmpty()) {
                kept = adopted;
                var unused = root().resolve("workspaces").resolve(name);
                if (Files.isDirectory(unused) && Files.isDirectory(root().resolve("joined-workspaces").resolve(name)))
                    try (var files = Files.list(unused)) { if (files.findAny().isEmpty()) Files.delete(unused); }
            } else if (adopted.get("agents") instanceof JsonArray more) {
                var ids = new java.util.HashSet<String>();
                for (var row : agents) if (row.isJsonObject()) ids.add(JsonState.text(row.getAsJsonObject(), "id"));
                for (var row : more) if (!row.isJsonObject() || !ids.contains(JsonState.text(row.getAsJsonObject(), "id"))) agents.add(row);
            }
            if (kept.size() > 0) write(records, kept);
            Files.move(oldRecords, oldRecords.resolveSibling("agents.json.adopted"));
        } catch (IOException failure) { throw new IllegalStateException("Could not take in earlier records: " + oldRecords, failure); }
        LOG.info("Took in the records kept for joining world {}", id);
        return records;
    }

    /**
     * The folder of this player's project for a world, hosted or joined. One an earlier version made for a joined world,
     * in joined-workspaces, stays where its BB project points, unless this world has one here already.
     */
    public static Path workspace(String id) throws IOException {
        String name = UUID.fromString(id).toString();
        var folder = root().resolve("workspaces").resolve(name);
        var old = root().resolve("joined-workspaces").resolve(name);
        return !Files.exists(folder) && Files.isDirectory(old) ? old : Files.createDirectories(folder);
    }

    /** Only use on the server thread. Unresolved copies must not read the original's attachments. */
    public static Path world(MinecraftServer server) {
        var state = WorldState.get(server);
        return state.needsDecision() ? null : world(state.id());
    }

    /** Any thread: this world's ID once it is open and resolved, otherwise null. */
    public static String openWorldId(MinecraftServer server) {
        return WorldState.resolvedId(server);
    }

    /** A missing file is empty. An unreadable one is set aside, never overwritten, and also reads as empty. */
    public static JsonObject read(Path file) {
        flush();
        String text;
        try { text = Files.readString(file); }
        catch (NoSuchFileException missing) { return new JsonObject(); }
        catch (IOException failure) { throw new IllegalStateException("Could not read local state: " + file, failure); }
        try { return JsonParser.parseString(text).getAsJsonObject(); }
        catch (RuntimeException unreadable) {
            setAside(file, unreadable);
            return new JsonObject();
        }
    }

    /** Keeps the bytes beside the original for manual recovery. */
    public static void setAside(Path file, Exception reason) {
        var aside = file.resolveSibling(file.getFileName() + ".unreadable-" + System.currentTimeMillis());
        try { Files.move(file, aside); }
        catch (IOException failure) { throw new IllegalStateException("Could not set aside unreadable local state: " + file, failure); }
        LOG.warn("Set aside unreadable local state {} as {}", file, aside.getFileName(), reason);
    }

    /** Keeps records that failed to load beside the file, which then saves without them. */
    public static void setAside(Path file, JsonArray rows, Exception reason) {
        var aside = file.resolveSibling(file.getFileName() + ".unreadable-" + System.currentTimeMillis());
        var data = new JsonObject();
        data.add("records", rows);
        write(aside, data);
        LOG.warn("Set aside {} unreadable records from local state {} as {}", rows.size(), file, aside.getFileName(), reason);
    }

    public static void write(Path file, JsonObject data) {
        try { JsonState.write(file, data); }
        catch (Exception failure) { throw new IllegalStateException("Could not save local state: " + file, failure); }
    }

    /** All local files are written in order on one thread. Only the latest data for each file is written. */
    public static CompletableFuture<Void> writeLater(Path file, JsonObject data) {
        Pending pending;
        synchronized (PENDING) {
            pending = PENDING.get(file);
            if (pending != null) {
                pending.data = data.deepCopy();
                return pending.done;
            }
            pending = new Pending();
            pending.data = data.deepCopy();
            PENDING.put(file, pending);
        }
        var queued = pending;
        WRITER.execute(() -> {
            JsonObject latest;
            synchronized (PENDING) {
                PENDING.remove(file);
                latest = queued.data;
            }
            try {
                JsonState.write(file, latest);
                queued.done.complete(null);
            } catch (Exception failure) {
                LOG.warn("Could not save local state {}", file, failure);
                queued.done.completeExceptionally(new IllegalStateException("Could not save local state: " + file, failure));
            }
        });
        return pending.done;
    }

    /** Waits for earlier writeLater calls, so a closing world's data reaches disk and reads see the latest data. */
    public static void flush() {
        try { WRITER.submit(() -> {}).get(); }
        catch (Exception failure) { LOG.warn("Could not finish saving local state", failure); }
    }
}
