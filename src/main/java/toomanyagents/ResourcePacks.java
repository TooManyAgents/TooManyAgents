package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;

/**
 * An agent's resource packs and the game's assets, in its own player's game: the call comes to the game that agent's
 * player runs, host or guest alike, and never reaches the world. Packs go in the game's resource pack folder and are
 * turned on and off with the game's own pack list, options and reload, as the Resource Packs screen does; only folders
 * whose pack.mcmeta has this mod's mark are ever replaced, enabled or disabled.
 */
final class ResourcePacks {
    private ResourcePacks() {}

    private static final Logger LOG = LogUtils.getLogger();
    // A part read back holds about this much, as the plugin's parts sent do.
    private static final int PART_BYTES = 1_500_000, PART_FILES = 200;
    // What a resource pack's pack.mcmeta needs in this game.
    //? if >=26.3 {
    private static final String META = "a " + net.minecraft.SharedConstants.getCurrentVersion().name() + " resource pack has pack.mcmeta {\"pack\": {"
        + formats() + ", \"description\": \"...\"}} with assets/<namespace>/... beside it";

    /** This game's resource pack formats as pack.mcmeta's "pack" gives them, without the braces. */
    private static String formats() {
        var type = net.minecraft.server.packs.PackType.CLIENT_RESOURCES;
        String range = net.minecraft.server.packs.metadata.pack.PackFormat.packCodec(type).codec().encodeStart(com.mojang.serialization.JsonOps.INSTANCE,
            new net.minecraft.util.InclusiveRange<>(net.minecraft.SharedConstants.getCurrentVersion().packVersion(type))).getOrThrow().toString();
        return range.substring(1, range.length() - 1);
    }
    //?} else {
    /*private static final String META = "a 1.21.1 resource pack has pack.mcmeta {\"pack\": {\"pack_format\": 34, \"description\": \"...\"}} with assets/<namespace>/... beside it";
    *///?}
    // Files and uploads, one thing at a time and never on the client thread.
    private static final ExecutorService DISK = Executors.newSingleThreadExecutor(work -> {
        var thread = new Thread(work, "too_many_agents-resourcepacks");
        thread.setDaemon(true);
        return thread;
    });

    /** A pack on its way in, staged as <name>.new until its apply; it lasts while the script sending it runs. */
    private static final class Upload {
        final String id = UUID.randomUUID().toString();
        final BooleanSupplier alive;
        final Set<String> paths = new HashSet<>();
        String last;
        boolean applying;

        Upload(BooleanSupplier alive) { this.alive = alive; }
    }

    // DISK thread only.
    private static final Map<String, Upload> uploads = new HashMap<>();
    // A pack change waiting on its reload. Set on the client thread; cleared wherever the change ends.
    private static volatile boolean changing;

    /** A script's resource pack or asset call, from the script alive says still runs. */
    static CompletableFuture<JsonObject> run(JsonObject args, String agent, BooleanSupplier alive) {
        String action = JsonState.text(args, "action");
        return switch (action) {
            case "assets" -> disk(() -> {
                var ids = new JsonArray();
                matching(JsonState.text(args, "pattern")).forEach(id -> ids.add(id.toString()));
                return JsonState.object("ids", ids);
            });
            case "assetFiles" -> disk(() -> assetFiles(JsonState.text(args, "pattern"), JsonState.obj(args, "next")));
            case "put" -> disk(() -> {
                String name = Packs.name(args);
                if (!args.has("upload")) sweep();
                return put(name, args, alive);
            });
            case "apply" -> apply(Packs.name(args), agent, JsonState.text(args, "upload"));
            case "list" -> disk(ResourcePacks::sweep).thenCompose(swept -> client(ResourcePacks::list));
            case "enable", "disable" -> {
                String name = Packs.name(args);
                yield disk(ResourcePacks::sweep).thenCompose(swept -> client(() -> {
                    var mc = Minecraft.getInstance();
                    var folder = mc.getResourcePackDirectory().resolve(name);
                    if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) throw error("resourcepack_not_found: there is no resource pack " + name + ".");
                    if (!Packs.ours(folder)) throw notOurs(name);
                    var repo = mc.getResourcePackRepository();
                    repo.reload();
                    if (!repo.isAvailable(Packs.id(name))) throw error("resourcepack_invalid: the game doesn't list " + name + " as a resource pack; " + META + ".");
                    return null;
                })).thenCompose(ignored -> change(name, action.equals("enable")));
            }
            default -> CompletableFuture.failedFuture(error("unknown_resourcepack_action: " + action));
        };
    }

    // ---- Assets

    /**
     * The game's assets as it has them now (vanilla, mods, KubeJS and enabled packs, the top one of each), whose ids
     * match a pattern: namespace:path, where * matches within a folder name and ** across folders.
     */
    private static List<Identifier> matching(String pattern) {
        int colon = pattern.indexOf(':');
        String namespace = colon < 0 ? "minecraft" : pattern.substring(0, colon), path = pattern.substring(colon + 1);
        var manager = Minecraft.getInstance().getResourceManager();
        if (!wild(namespace) && !wild(path)) {
            var id = Identifier.tryBuild(namespace, path);
            return id != null && manager.getResource(id).isPresent() ? List.of(id) : List.of();
        }
        // The game lists a named folder and everything in it.
        var folders = new ArrayList<String>();
        for (var segment : path.split("/", -1)) { if (wild(segment)) break; folders.add(segment); }
        if (folders.isEmpty() || folders.size() == path.split("/", -1).length)
            throw error("invalid_asset_pattern: name the first folder, as in minecraft:textures/block/*.png or *:sounds/**; a file at a namespace's top, like minecraft:sounds.json, goes by its exact id.");
        var regex = Pattern.compile(glob(namespace) + ":" + glob(path));
        var found = new TreeSet<Identifier>(java.util.Comparator.comparing(Identifier::toString));
        for (var id : manager.listResources(String.join("/", folders), any -> true).keySet()) {
            if (regex.matcher(id.toString()).matches()) found.add(id);
            // The game leaves .mcmeta files (animations) out of its lists.
            var meta = id.withSuffix(".mcmeta");
            if (regex.matcher(meta.toString()).matches() && manager.getResource(meta).isPresent()) found.add(meta);
        }
        return new ArrayList<>(found);
    }

    private static boolean wild(String text) { return text.contains("*") || text.contains("?"); }

    private static String glob(String glob) {
        var regex = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*' && i + 1 < glob.length() && glob.charAt(i + 1) == '*') { regex.append(".*"); i++; }
            else if (c == '*') regex.append("[^/]*");
            else if (c == '?') regex.append("[^/]");
            else regex.append(Pattern.quote(String.valueOf(c)));
        }
        return regex.toString();
    }

    /** One part of the matching assets' bytes, each at <namespace>/<path>, from next; next is absent after the last. */
    private static JsonObject assetFiles(String pattern, JsonObject next) {
        var manager = Minecraft.getInstance().getResourceManager();
        String from = JsonState.text(next, "path");
        long offset = next.has("offset") ? next.get("offset").getAsLong() : 0;
        var pieces = new JsonArray();
        long room = PART_BYTES;
        for (var id : matching(pattern)) {
            String path = id.getNamespace() + "/" + id.getPath();
            if (path.compareTo(from) < 0) continue;
            long start = path.equals(from) ? offset : 0;
            if (room <= 0 || pieces.size() >= PART_FILES) return JsonState.object("files", pieces, "next", JsonState.object("path", path, "offset", start));
            var resource = manager.getResource(id).orElseThrow(() -> error("assets_changed: the game reloaded its resources while they were saved; save again."));
            byte[] bytes;
            boolean more;
            try (var in = resource.open()) {
                in.skipNBytes(start);
                bytes = in.readNBytes((int) room);
                more = in.read() >= 0;
            } catch (IOException failure) {
                throw error("assets_changed: the game reloaded its resources while they were saved; save again (" + PackChecks.message(failure) + ").");
            }
            room -= bytes.length;
            pieces.add(JsonState.object("path", path, "base64", Base64.getEncoder().encodeToString(bytes)));
            if (more) return JsonState.object("files", pieces, "next", JsonState.object("path", path, "offset", start + bytes.length));
        }
        return JsonState.object("files", pieces);
    }

    // ---- Packs

    private static JsonObject list() {
        var repo = Minecraft.getInstance().getResourcePackRepository();
        repo.reload();
        var packs = new JsonArray();
        var folder = Minecraft.getInstance().getResourcePackDirectory();
        for (var pack : repo.getAvailablePacks()) {
            if (pack.isHidden()) continue;
            String id = pack.getId(), name = id.startsWith("file/") ? id.substring("file/".length()) : id;
            boolean ours = id.startsWith("file/") && Packs.validName(name) && Packs.ours(folder.resolve(name));
            packs.add(JsonState.object("name", name, "enabled", repo.getSelectedIds().contains(id), "ours", ours));
        }
        return JsonState.object("packs", packs);
    }

    /**
     * Writes a part into the pack's staging folder: {path, text} or {path, base64}, a piece with the path of the one
     * before continuing that file. Without an upload this starts one, whose id the reply gives.
     */
    private static JsonObject put(String name, JsonObject args, BooleanSupplier alive) {
        if (!(args.get("files") instanceof JsonArray pieces)) throw error("invalid_pack_files: files must be a list of {path, text} or {path, base64}.");
        var folder = staging().resolve(name + ".new");
        var upload = uploads.get(name);
        if (!args.has("upload")) {
            if (upload != null && (upload.applying || upload.alive.getAsBoolean()))
                throw error("resourcepack_busy: " + name + " is already being sent or applied - try again when that has finished.");
            upload = new Upload(alive);
            uploads.put(name, upload);
            try { Packs.delete(folder); Files.createDirectories(folder); }
            catch (IOException failure) { throw end(name, folder, failure); }
        } else if (upload == null || upload.applying || !upload.id.equals(JsonState.text(args, "upload")) || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
            throw error("pack_upload_lost: this upload of " + name + " isn't under way any more, so nothing of it was kept - apply the pack again.");
        try {
            for (var value : pieces) write(folder, upload, value);
        } catch (IOException | RuntimeException failure) {
            throw end(name, folder, failure);
        }
        return JsonState.object("upload", upload.id);
    }

    /**
     * What abandoned uploads, and a game that stopped mid-apply, left in staging: a previous version goes back if its
     * pack's folder is empty, and the rest goes. Uploads under way stay.
     */
    private static Void sweep() {
        uploads.values().removeIf(upload -> !upload.applying && !upload.alive.getAsBoolean());
        var staging = staging();
        if (!Files.isDirectory(staging, LinkOption.NOFOLLOW_LINKS)) return null;
        try (var entries = Files.list(staging)) {
            for (var entry : entries.toList()) {
                String file = entry.getFileName().toString();
                String name = file.contains(".") ? file.substring(0, file.lastIndexOf('.')) : "";
                if (uploads.containsKey(name)) continue;
                var target = Minecraft.getInstance().getResourcePackDirectory().resolve(name);
                if (file.endsWith(".old") && Packs.validName(name) && !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) Files.move(entry, target, StandardCopyOption.ATOMIC_MOVE);
                else Packs.discard(entry);
            }
        } catch (IOException failure) {
            LOG.warn("Couldn't clear {}", staging, failure);
        }
        removeIfEmpty(staging);
        return null;
    }

    /** Ends a failed upload, leaving nothing of it. */
    private static IllegalStateException end(String name, Path folder, Exception failure) {
        uploads.remove(name);
        Packs.discard(folder);
        return failure instanceof IllegalStateException refused ? refused : error("pack_write_failed: couldn't write the resource pack: " + PackChecks.message(failure));
    }

    private static void write(Path folder, Upload upload, JsonElement value) throws IOException {
        if (!(value instanceof JsonObject piece) || !(piece.get("path") instanceof JsonPrimitive) || piece.has("text") == piece.has("base64"))
            throw error("invalid_pack_files: each file is {path, text} or {path, base64}.");
        String path = JsonState.text(piece, "path");
        byte[] bytes;
        if (piece.has("text")) bytes = JsonState.text(piece, "text").getBytes(StandardCharsets.UTF_8);
        else {
            try { bytes = Base64.getDecoder().decode(JsonState.text(piece, "base64")); }
            catch (IllegalArgumentException invalid) { throw error("invalid_pack_files: " + path + " is not valid base64."); }
        }
        boolean more = path.equals(upload.last);
        if (!more) {
            String problem = Packs.pathProblem(path);
            if (problem != null) throw error("invalid_pack_files: " + path + ": " + problem);
            if (!upload.paths.add(path.toLowerCase(java.util.Locale.ROOT))) throw error("invalid_pack_files: " + path + " is in the pack twice.");
            upload.last = path;
        }
        var target = folder.resolve(path).normalize();
        if (!target.startsWith(folder) || target.equals(folder)) throw error("invalid_pack_files: " + path + " is outside the pack.");
        Files.createDirectories(target.getParent());
        if (more) Files.write(target, bytes, StandardOpenOption.APPEND);
        else Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    /**
     * Installs what this upload sent as the game's resource pack <name>, on top of the player's own, and reloads. The
     * previous version waits aside until the reload has taken; if the game won't list the pack or can't reload with it,
     * the previous version is back and off, and the player's own packs are as they were.
     */
    private static CompletableFuture<JsonObject> apply(String name, String agent, String id) {
        var fresh = staging().resolve(name + ".new");
        var old = staging().resolve(name + ".old");
        return disk(() -> {
            var upload = uploads.get(name);
            if (upload == null || upload.applying || !upload.id.equals(id) || !Files.isDirectory(fresh, LinkOption.NOFOLLOW_LINKS))
                throw error("pack_upload_lost: this upload of " + name + " isn't under way any more, so nothing of it was kept - apply the pack again.");
            upload.applying = true;
            try { mark(fresh.resolve("pack.mcmeta"), agent); }
            catch (IOException | RuntimeException failure) { throw end(name, fresh, failure); }
            return null;
        }).thenCompose(ignored -> client(() -> {
            var mc = Minecraft.getInstance();
            var target = mc.getResourcePackDirectory().resolve(name);
            if (changing) throw error("resourcepack_busy: another resource pack change is still loading - try again when it has finished.");
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !Packs.ours(target)) throw notOurs(name);
            boolean replacing = Files.exists(target, LinkOption.NOFOLLOW_LINKS), aside = false;
            try {
                Packs.delete(old);
                if (replacing) { Files.move(target, old, StandardCopyOption.ATOMIC_MOVE); aside = true; }
                Files.move(fresh, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException failure) {
                // Until the installed version has moved aside it is still the one in place, and putting back would remove it.
                if (aside) putBack(target, old, true);
                throw error("pack_write_failed: couldn't put the resource pack in place: " + PackChecks.message(failure));
            }
            var repo = mc.getResourcePackRepository();
            repo.reload();
            if (!repo.isAvailable(Packs.id(name))) {
                putBack(target, old, replacing);
                repo.reload();
                throw error("resourcepack_invalid: the game doesn't list it as a resource pack, so nothing was installed: its pack.mcmeta isn't one the game reads; " + META + ".");
            }
            return replacing;
        })).thenCompose(replacing -> change(name, true).handle((result, failure) -> {
            var target = Minecraft.getInstance().getResourcePackDirectory().resolve(name);
            if (failure == null) Packs.discard(old);
            else putBack(target, old, replacing);
            return failure == null ? result : rethrow(failure);
        })).whenCompleteAsync((result, failure) -> {
            uploads.remove(name);
            Packs.discard(fresh);
            removeIfEmpty(staging());
        }, DISK);
    }

    /** The agent's pack.mcmeta with this mod's mark added; the game judges the rest. */
    private static void mark(Path meta, String agent) throws IOException {
        if (!Files.isRegularFile(meta, LinkOption.NOFOLLOW_LINKS)) throw error("resourcepack_invalid: the folder has no pack.mcmeta, so nothing was installed; " + META + ".");
        JsonElement parsed;
        try { parsed = JsonParser.parseString(Files.readString(meta)); }
        catch (RuntimeException failure) { throw error("resourcepack_invalid: its pack.mcmeta isn't JSON, so nothing was installed (" + PackChecks.message(failure) + "); " + META + "."); }
        if (!(parsed instanceof JsonObject object)) throw error("resourcepack_invalid: its pack.mcmeta isn't a JSON object, so nothing was installed; " + META + ".");
        object.add(Packs.MARK, JsonState.object("note", "Installed by an agent in Too Many Agents.", "agent", agent));
        Files.writeString(meta, object.toString());
    }

    /** Takes the new version out and puts the previous one, if any, back in its place. */
    private static void putBack(Path target, Path old, boolean replacing) {
        try {
            Packs.delete(target);
            if (replacing && Files.exists(old, LinkOption.NOFOLLOW_LINKS)) Files.move(old, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            LOG.error("Couldn't put resource pack {} back as it was", target.getFileName(), failure);
        }
    }

    /**
     * Turns our pack on (on top) or off with the game's pack list and options, as the Resource Packs screen does, and
     * waits for the reload. A reload that fails turns off every pack the player had (vanilla's recovery): then theirs
     * come back without ours, and the agent is told.
     */
    private static CompletableFuture<JsonObject> change(String name, boolean on) {
        String id = Packs.id(name);
        var mc = Minecraft.getInstance();
        var claimed = new boolean[1];
        return client(() -> {
            if (changing) throw error("resourcepack_busy: another resource pack change is still loading - try again when it has finished.");
            changing = claimed[0] = true;
            var repo = mc.getResourcePackRepository();
            var before = new ArrayList<>(repo.getSelectedIds());
            var without = new ArrayList<>(before);
            without.remove(id);
            var wanted = new ArrayList<>(without);
            if (on) wanted.add(id);
            return List.of(select(wanted), without);
        }).thenCompose(lists -> settled().thenCompose(ignored -> client(() -> {
            var repo = mc.getResourcePackRepository();
            // The reload may reorder the game's own packs; vanilla's recovery takes the player's out.
            if (Set.copyOf(repo.getSelectedIds()).equals(Set.copyOf(lists.get(0)))) return CompletableFuture.completedFuture(true);
            // Vanilla's recovery cleared the player's packs: theirs come back, ours stays off.
            select(lists.get(1));
            return settled().thenApply(done -> false);
        })).thenCompose(took -> took)).handle((took, failure) -> {
            if (claimed[0]) changing = false;
            if (failure != null) return rethrow(failure);
            if (!took) throw error("resourcepack_reload_failed: the game couldn't reload its resources with " + name + " on, so it is off and the player's"
                + " other packs are back. Usually a core shader that doesn't compile, or textures too large for an atlas; the game's log has the details.");
            return JsonState.object("name", name, "enabled", on);
        });
    }

    /** Client thread: selects these packs, saves the options and starts the reload; what the game made of the list. */
    private static List<String> select(List<String> ids) {
        var mc = Minecraft.getInstance();
        var repo = mc.getResourcePackRepository();
        repo.setSelected(ids);
        var selected = List.copyOf(repo.getSelectedIds());
        // Reloads only when the options' list changed; a pack replaced in place needs one anyway.
        mc.options.updateResourcePacks(repo);
        if (!(mc.gui.overlay() instanceof LoadingOverlay)) mc.reloadResourcePacks();
        return selected;
    }

    /** When the game's resource reload, and any recovery after it, has finished: at most five minutes. */
    private static CompletableFuture<Void> settled() {
        var mc = Minecraft.getInstance();
        var done = new CompletableFuture<Void>();
        var check = new Runnable() {
            @Override
            public void run() {
                if (done.isDone()) return;
                if (!(mc.gui.overlay() instanceof LoadingOverlay)) done.complete(null);
                else CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS, mc).execute(this);
            }
        };
        mc.execute(check);
        // Timed apart from the game's task queue, which leaving a world empties along with any check waiting in it.
        CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES).execute(() ->
            done.completeExceptionally(error("resourcepack_reload_timeout: the game's resource reload didn't finish within five minutes.")));
        return done;
    }

    private static Path staging() {
        // Next to the packs, so a version moves into place in one rename; the game skips a folder without pack.mcmeta.
        return Minecraft.getInstance().getResourcePackDirectory().resolve(".too_many_agents").toAbsolutePath().normalize();
    }

    private static void removeIfEmpty(Path folder) {
        try (var entries = Files.list(folder)) { if (entries.findAny().isEmpty()) Files.delete(folder); }
        catch (IOException ignored) { /* Left for next time. */ }
    }

    private static IllegalStateException notOurs(String name) {
        return error("pack_not_ours: " + name + " is a resource pack this mod didn't install, so agents leave it alone. Choose another name.");
    }

    private static <T> CompletableFuture<T> disk(Supplier<T> work) { return CompletableFuture.supplyAsync(work, DISK); }

    private static <T> CompletableFuture<T> client(Supplier<T> work) { return Minecraft.getInstance().submit(work); }

    private static <T> T rethrow(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        if (failure instanceof RuntimeException runtime) throw runtime;
        throw new IllegalStateException(failure);
    }

    private static IllegalStateException error(String message) { return new IllegalStateException(message); }
}
