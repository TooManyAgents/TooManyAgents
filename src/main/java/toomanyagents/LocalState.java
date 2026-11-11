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

    public static Path world(String id) {
        return root().resolve("worlds").resolve(UUID.fromString(id).toString());
    }

    /**
     * A joined world's records. A friend may host a copy of a world of your own, which has the same id, and any host may
     * claim a world's id: the folder is pinned to the secret of the first host that proved itself, and a host with another
     * secret gets a folder of its own, so it never sees or changes these records.
     */
    public static Path joined(String id, String secret) throws IOException {
        if (!secret.matches("[0-9a-f]{64}")) throw new IOException("The host hasn't said which world it is yet.");
        var base = root().resolve("joined");
        String name = UUID.fromString(id).toString();
        String pin;
        try { pin = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        var folder = base.resolve(name);
        if (!pinned(folder, pin)) folder = base.resolve(name + "~" + pin.substring(0, 12));
        if (!pinned(folder, pin)) throw new IOException("This world's records are kept for another host.");
        return folder;
    }

    /** Whether folder belongs to pin: pins an unpinned folder to it. */
    private static boolean pinned(Path folder, String pin) throws IOException {
        var file = folder.resolve("host.pin");
        if (Files.exists(file)) return Files.readString(file).strip().equals(pin);
        Files.createDirectories(folder);
        Files.writeString(file, pin);
        return true;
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
