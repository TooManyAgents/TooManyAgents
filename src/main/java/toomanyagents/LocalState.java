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
    /** Files that could be neither read nor set aside. Nothing is saved over them, so what they hold is still there. */
    private static final java.util.Set<Path> KEPT = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final class Pending {
        JsonObject data;
        final CompletableFuture<Void> done = new CompletableFuture<>();
    }

    private LocalState() {}

    /** A person's own folder; a dedicated server's account isn't a person's, so it keeps its records with the server. */
    public static Path root() {
        return !Boolean.getBoolean("too_many_agents.devWorld") && !net.neoforged.fml.loading.FMLEnvironment.getDist().isDedicatedServer()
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

    /** Only use on the server thread. Unresolved copies must not read the original's attachments. */
    public static Path world(MinecraftServer server) {
        var state = WorldState.get(server);
        return state.needsDecision() ? null : world(state.id());
    }

    /** Any thread: this world's ID once it is open and resolved, otherwise null. */
    public static String openWorldId(MinecraftServer server) {
        return WorldState.resolvedId(server);
    }

    /**
     * A missing file is empty. One that can't be decoded or parsed as an object is set aside, never overwritten, and
     * also reads as empty. A caller that finds the wrong shape inside sets the file aside the same way. One that can't
     * be read just now, as while another program holds it, is left alone and fails the read.
     */
    public static JsonObject read(Path file) {
        flush();
        try { return JsonParser.parseString(Files.readString(file)).getAsJsonObject(); }
        catch (NoSuchFileException missing) { return new JsonObject(); }
        catch (IOException | RuntimeException failure) {
            if (!damaged(failure)) throw new IllegalStateException("Could not read local state: " + file, failure);
            setAside(file, failure);
            return new JsonObject();
        }
    }

    /** Whether a read failed on what the file holds, which reading again won't change. */
    static boolean damaged(Exception failure) {
        return failure instanceof RuntimeException || failure instanceof java.nio.charset.CharacterCodingException;
    }

    /** Keeps the bytes beside the original for manual recovery. One that can't be moved is left in place and never saved over. */
    public static void setAside(Path file, Exception reason) {
        var aside = file.resolveSibling(file.getFileName() + ".unreadable-" + System.currentTimeMillis());
        try {
            Files.move(file, aside);
            LOG.warn("Set aside unreadable local state {} as {}", file, aside.getFileName(), reason);
        } catch (IOException failure) {
            KEPT.add(file);
            reason.addSuppressed(failure);
            LOG.warn("Could not set aside unreadable local state {}, so it is left as it is and not saved again", file, reason);
        }
    }

    /** Keeps records that failed to load beside the file, which then saves without them. */
    public static void setAside(Path file, JsonArray rows, Exception reason) {
        var aside = file.resolveSibling(file.getFileName() + ".unreadable-" + System.currentTimeMillis());
        var data = new JsonObject();
        data.add("records", rows);
        write(aside, data);
        LOG.warn("Set aside {} unreadable records from local state {} as {}", rows.size(), file, aside.getFileName(), reason);
    }

    private static void save(Path file, JsonObject data) throws Exception {
        if (KEPT.contains(file)) throw new IOException("It could not be read earlier and is left as it is.");
        JsonState.write(file, data);
    }

    public static void write(Path file, JsonObject data) {
        try { save(file, data); }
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
                save(file, latest);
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
