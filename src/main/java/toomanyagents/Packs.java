package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.server.MinecraftServer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.storage.LevelResource;
//? if >=26.3 {
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Stream;
import net.minecraft.ReportedException;
import net.minecraft.server.packs.metadata.pack.PackFormat;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.NoiseRouterData;
//?} else {
/*import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.neoforged.neoforge.registries.DataPackRegistriesHooks;
*///?}
import toomanyagents.PackChecks.Effect;
import toomanyagents.PackChecks.Findings;
import toomanyagents.PackChecks.PackFile;

/**
 * Datapacks a Gamemaster agent installs into the open world, as ordinary folder packs in <world>/datapacks/<name>/,
 * so /datapack and the world's own pack list work on them. A pack is checked whole and installed only if every file
 * passes; one the world could not reopen with is never installed. Server thread: a reload blocks it, as /reload does.
 */
final class Packs {
    private Packs() {}

    // A part of a pack read back holds about this much, as the plugin's parts of one sent do: each reply stays small,
    // and so does the server thread's time on it.
    private static final int PART_BYTES = 1_500_000, PART_FILES = 200;
    /** The key in pack.mcmeta marking a pack installed here; others' packs are never touched. */
    static final String MARK = "too_many_agents";
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    // The plugin's packName checks the same.
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");
    // Names Windows reserves, with any extension.
    private static final Pattern DEVICE = Pattern.compile("(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?");
    // Sent as text, else as base64; the plugin's PACK_TEXT is the same list.
    private static final List<String> TEXT = List.of(".json", ".mcfunction", ".mcmeta", ".js", ".txt", ".lang", ".md", ".snbt", ".toml", ".cfg", ".properties", ".yml", ".yaml", ".csv");
    // A reload runs queued server work while it blocks, which may include another script call.
    private static boolean busy;

    /**
     * A pack on its way in: its parts go into staging as <name>.new, then apply checks and installs that folder. It
     * lasts while the script sending it holds its body; one at a time per pack.
     */
    private static final class Upload {
        final String id = UUID.randomUUID().toString();
        final BooleanSupplier alive;
        // What the paths sent already show, reported with the apply.
        final Findings findings = new Findings();
        final Set<String> paths = new HashSet<>();
        String last;
        boolean writing, applying;

        Upload(BooleanSupplier alive) { this.alive = alive; }
    }

    // By staging folder, which names the world and the pack. Server thread, and a world's own as it opens.
    private static final Map<Path, Upload> uploads = new ConcurrentHashMap<>();

    /**
     * A script's "pack" operation, from the script whose body alive says it still holds. The mode check here is the
     * only gate on changing the game.
     */
    static JsonObject run(MinecraftServer server, BodySettings.Mode mode, String agent, JsonObject args, BooleanSupplier alive) {
        if (!mode.game) throw error("gamemaster_required");
        String action = JsonState.text(args, "action");
        // A part only writes into its own staging folder, so parts go on while another pack loads.
        if (action.equals("put")) {
            String name = name(args);
            if (!busy) recover(server);
            return put(server, name, args, alive);
        }
        if (busy) throw error("pack_busy: another pack change is still loading - try again when it has finished.");
        busy = true;
        try {
            recover(server);
            return switch (action) {
                case "list" -> list(server);
                case "read" -> read(server, name(args), args);
                case "apply" -> apply(server, name(args), agent, JsonState.text(args, "upload"));
                case "enable" -> enable(server, name(args), agent);
                case "disable" -> disable(server, name(args));
                default -> throw error("unknown_pack_action: " + action + " is not put, apply, enable, disable, list or read.");
            };
        } catch (StackOverflowError deep) {
            // Each file's checks catch this; anything else nested too deeply is still the pack's, never the game's.
            throw error("pack_check_failed: " + PackChecks.message(deep));
        } finally { busy = false; }
    }

    /** Whether a pack change is under way, which then sees to KubeJS itself. */
    static boolean busy() { return busy; }

    private static JsonObject list(MinecraftServer server) {
        var repository = server.getPackRepository();
        repository.reload();
        var packs = new JsonArray();
        for (var pack : repository.getAvailablePacks()) {
            if (pack.isHidden() || !pack.getId().startsWith("file/")) continue;
            String name = pack.getId().substring("file/".length());
            boolean ours = validName(name) && ours(folder(server, name));
            var entry = JsonState.object("name", name, "enabled", repository.getSelectedPacks().contains(pack), "ours", ours,
                "scripts", ours && Files.isDirectory(folder(server, name).resolve("kubejs"), LinkOption.NOFOLLOW_LINKS));
            var launchErrors = new JsonArray();
            if (ours) launchErrors.addAll(KubePacks.launchErrors(server, name));
            if (ours) launchErrors.addAll(PackGuard.errors(server, name));
            if (!launchErrors.isEmpty()) entry.add("launchErrors", launchErrors);
            packs.add(entry);
        }
        return JsonState.object("packs", packs);
    }

    /**
     * One part of an installed pack, in path order from next (where the last part stopped), else from the start: whole
     * files and pieces of one, a piece continuing the file before it. next is absent after the last part.
     */
    private static JsonObject read(MinecraftServer server, String name, JsonObject args) {
        var folder = requireOurs(server, name);
        try {
            String version = version(folder), from = "";
            long offset = 0;
            if (args.get("next") instanceof JsonObject next) {
                if (!JsonState.text(next, "version").equals(version))
                    throw error("pack_changed: " + name + " was applied again while it was being read; pull it again.");
                from = JsonState.text(next, "path");
                offset = next.get("offset").getAsLong();
            }
            var pieces = new JsonArray();
            long room = PART_BYTES;
            for (var file : readPack(folder)) {
                if (file.path().compareTo(from) < 0) continue;
                long start = file.path().equals(from) ? offset : 0, size = Files.size(file.source());
                if (room <= 0 || pieces.size() >= PART_FILES)
                    return JsonState.object("files", pieces, "next", JsonState.object("path", file.path(), "offset", start, "version", version));
                byte[] bytes = range(file.source(), start, (int) Math.max(0, Math.min(size - start, room)));
                room -= bytes.length;
                String text = start == 0 && bytes.length == size && TEXT.stream().anyMatch(file.path().toLowerCase(java.util.Locale.ROOT)::endsWith)
                    ? new String(bytes, StandardCharsets.UTF_8) : null;
                // Text that isn't valid UTF-8 would be damaged as a string.
                pieces.add(text != null && Arrays.equals(text.getBytes(StandardCharsets.UTF_8), bytes) ? JsonState.object("path", file.path(), "text", text)
                    : JsonState.object("path", file.path(), "base64", Base64.getEncoder().encodeToString(bytes)));
                if (start + bytes.length < size)
                    return JsonState.object("files", pieces, "next", JsonState.object("path", file.path(), "offset", start + bytes.length, "version", version));
            }
            return JsonState.object("files", pieces);
        } catch (IOException failure) {
            throw error("pack_read_failed: couldn't read the pack: " + PackChecks.message(failure));
        }
    }

    /** Which copy of a pack's folder this is: each apply puts a new folder in place. */
    private static String version(Path folder) throws IOException {
        var attributes = Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return attributes.fileKey() + "@" + attributes.creationTime();
    }

    private static byte[] range(Path file, long start, int length) throws IOException {
        var bytes = java.nio.ByteBuffer.allocate(length);
        try (var channel = java.nio.channels.FileChannel.open(file)) {
            channel.position(start);
            while (bytes.hasRemaining() && channel.read(bytes) >= 0) {}
        }
        return bytes.hasRemaining() ? Arrays.copyOf(bytes.array(), bytes.position()) : bytes.array();
    }

    /**
     * Writes a part of a pack into its staging folder: {path, text} or {path, base64}, where a piece with the path of
     * the one before continues that file. Without an upload this starts one, whose id the reply gives for the parts
     * after it and the apply. Paths are checked as they come; a bad one is reported by the apply, and never written.
     */
    private static JsonObject put(MinecraftServer server, String name, JsonObject args, BooleanSupplier alive) {
        if (!(args.get("files") instanceof JsonArray pieces)) throw error("invalid_pack_files: files must be a list of {path, text} or {path, base64}.");
        Path folder;
        try { folder = staging(server).resolve(name + ".new"); }
        catch (IOException failure) { throw error("pack_write_failed: couldn't write the pack into the world folder: " + PackChecks.message(failure)); }
        var upload = uploads.get(folder);
        if (!args.has("upload")) {
            if (upload != null && (upload.applying || upload.alive.getAsBoolean()))
                throw error("pack_busy: " + name + " is already being sent or applied - try again when that has finished.");
            upload = new Upload(alive);
            try { delete(folder); Files.createDirectories(folder); }
            catch (IOException failure) { throw error("pack_write_failed: couldn't write the pack into the world folder: " + PackChecks.message(failure)); }
            uploads.put(folder, upload);
        } else if (upload == null || upload.applying || !upload.id.equals(JsonState.text(args, "upload")) || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
            throw error("pack_upload_lost: this upload of " + name + " isn't under way any more, so nothing of it was kept - apply the pack again.");
        try {
            for (var value : pieces) write(folder, upload, value);
        } catch (IOException | RuntimeException failure) {
            // A failed part ends its upload.
            uploads.remove(folder);
            discard(folder);
            if (failure instanceof IllegalStateException refused) throw refused;
            throw error("pack_write_failed: couldn't write the pack into the world folder: " + PackChecks.message(failure));
        }
        return JsonState.object("upload", upload.id);
    }

    private static void write(Path folder, Upload upload, JsonElement value) throws IOException {
        if (!(value instanceof JsonObject piece) || !(piece.get("path") instanceof com.google.gson.JsonPrimitive) || piece.has("text") == piece.has("base64"))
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
            upload.last = path;
            upload.writing = false;
            String problem = pathProblem(path);
            if (problem != null) upload.findings.error(path, problem);
            else if (!packPath(path)) upload.findings.warn(path, "Left out: a pack holds only data/, kubejs/, pack.mcmeta and pack.png.");
            else if (!upload.paths.add(path.toLowerCase(java.util.Locale.ROOT))) upload.findings.error(path, "This path is in the pack twice.");
            else upload.writing = true;
        }
        if (!upload.writing) return;
        var target = folder.resolve(path).normalize();
        if (!target.startsWith(folder) || target.equals(folder)) throw new IOException("path escapes the pack: " + path);
        Files.createDirectories(target.getParent());
        if (more) Files.write(target, bytes, StandardOpenOption.APPEND);
        else Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    /** Installs what this upload sent; its staging folder is gone afterwards, installed or not. */
    private static JsonObject apply(MinecraftServer server, String name, String agent, String id) {
        Path fresh;
        try { fresh = staging(server).resolve(name + ".new"); }
        catch (IOException failure) { throw error("pack_write_failed: couldn't write the pack into the world folder: " + PackChecks.message(failure)); }
        var upload = uploads.get(fresh);
        if (upload == null || upload.applying || !upload.id.equals(id) || !Files.isDirectory(fresh, LinkOption.NOFOLLOW_LINKS))
            throw error("pack_upload_lost: this upload of " + name + " isn't under way any more, so nothing of it was kept - apply the pack again.");
        upload.applying = true;
        try { return apply(server, name, agent, fresh, upload.findings); }
        finally {
            uploads.remove(fresh);
            discard(fresh);
        }
    }

    private static JsonObject apply(MinecraftServer server, String name, String agent, Path fresh, Findings findings) {
        var target = folder(server, name);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !ours(target)) throw notOurs(name);
        var files = new ArrayList<PackFile>();
        PackFile sentMeta = null;
        for (var file : readPack(fresh)) {
            if (file.path().equals("pack.mcmeta")) sentMeta = file;
            else files.add(file);
        }
        try {
            byte[] meta = meta(name, agent, sentMeta, findings);
            Files.write(fresh.resolve("pack.mcmeta"), meta);
            files.add(new PackFile("pack.mcmeta", fresh.resolve("pack.mcmeta")));
        } catch (StackOverflowError deep) {
            findings.error("pack.mcmeta", PackChecks.message(deep));
            return result(name, false, findings, server);
        } catch (IOException failure) {
            throw error("pack_write_failed: couldn't write the pack into the world folder: " + PackChecks.message(failure));
        }
        var checked = PackChecks.check(server, files);
        findings.errors.addAll(checked.errors);
        findings.warnings.addAll(checked.warnings);
        findings.effects.putAll(checked.effects);
        findings.loaded.putAll(checked.loaded);
        findings.registryData = checked.registryData;
        if (findings.failed()) return result(name, false, findings, server);

        String id = id(name);
        Path previous = fresh.resolveSibling(name + ".old");
        // Packs that refer to what this one replaces matter too, so the dry run runs when either version has registry data.
        boolean before = Files.exists(target) && PackChecks.registryData(readPack(target).stream().map(PackFile::path).toList());
        if (findings.registryData || before) {
            String closed = opens(server, selection(server, id, true), id, fresh);
            if (closed != null) {
                PackChecks.registryErrors(server, files, findings, closed);
                discard(fresh);
                return result(name, false, findings, server);
            }
        }
        // KubeJS's startup and client scripts are checked as they go in, before the world's data changes.
        KubePacks.Change kube;
        try { kube = KubePacks.install(server, name, agent, files, findings); }
        catch (IOException failure) {
            discard(fresh);
            throw error("pack_write_failed: couldn't change the game's kubejs folder: " + PackChecks.message(failure));
        }
        if (findings.failed()) {
            kube.undo();
            discard(fresh);
            return result(name, false, findings, server);
        }
        // Swap the new folder in, keeping the old one in staging until the reload has taken; a crash before then puts it back (recover).
        boolean replacing = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
        boolean wasOn = server.getPackRepository().getSelectedIds().contains(id);
        String failure;
        try {
            Files.createDirectories(target.getParent());
            if (replacing) move(target, previous);
            move(fresh, target);
            failure = reload(server, id, true);
        } catch (IOException | RuntimeException swap) {
            kube.undo();
            String back = putBack(target, previous, fresh, replacing);
            server.getPackRepository().reload();
            throw error("pack_write_failed: couldn't write the pack into the world folder: " + PackChecks.message(swap) + (back == null ? "" : " " + back));
        }
        if (failure == null) kube.serverFindings(findings);
        if (failure != null || findings.failed()) {
            String stuck = putBack(target, previous, fresh, replacing);
            kube.undo();
            // A failed reload kept the game's data as it was; after one that took, or with KubeJS scripts changed, reload what is back.
            String back = failure == null || kube.serverChanged() ? reload(server, id, replacing && wasOn, true) : null;
            server.getPackRepository().reload();
            if (failure != null) findings.error("", "The game could not reload with this pack, so nothing changed: " + failure);
            if (stuck != null) findings.error("", stuck);
            if (back != null) findings.error("", "The game could not reload the previous version: " + back);
            return result(name, false, findings, server);
        }
        // It took. The old version is marked done before it goes, so a crash now never puts it back.
        if (replacing) {
            var done = previous.resolveSibling(name + ".done");
            try { Files.move(previous, done, StandardCopyOption.ATOMIC_MOVE); }
            catch (IOException unmarked) { done = previous; }
            discard(done);
        }
        kube.finish();
        return result(name, true, findings, server);
    }

    /**
     * Puts the previous version back in place of the new one, or takes a new pack out: the new one goes back to staging
     * before the old one moves in, so one whole copy is always in place or in staging. Null when done, else why not; the
     * old version then waits in staging for recover.
     */
    private static String putBack(Path target, Path previous, Path fresh, boolean replacing) {
        try {
            boolean back = Files.exists(previous, LinkOption.NOFOLLOW_LINKS);
            if ((back || !replacing) && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                delete(fresh);
                move(target, fresh);
            }
            if (back) move(previous, target);
        } catch (IOException failure) {
            LOG.error("Couldn't put pack {} back as it was", target.getFileName(), failure);
            return "The previous version couldn't be put back yet (" + PackChecks.message(failure) + "); it goes back at the next pack change, or when the world next opens.";
        }
        discard(fresh);
        return null;
    }

    /**
     * What a crash or failure left in the world's staging folder: an old version still there goes back in place, as the
     * change that moved it out never took; new and replaced versions go. Before every pack change and world open.
     */
    static void recover(Path world) {
        var staging = world.resolve(STAGING).toAbsolutePath().normalize();
        // No upload is under way as a world opens.
        uploads.keySet().removeIf(folder -> folder.startsWith(staging));
        recover(world, Set.of());
    }

    /** As recover, before a pack operation: uploads still under way stay, and one whose script has ended goes. */
    private static void recover(MinecraftServer server) {
        var world = server.getWorldPath(LevelResource.ROOT);
        var staging = world.resolve(STAGING).toAbsolutePath().normalize();
        // Another world's never resume: only one is open at a time.
        uploads.keySet().removeIf(folder -> !folder.startsWith(staging));
        uploads.values().removeIf(upload -> !upload.applying && !upload.alive.getAsBoolean());
        recover(world, uploads.keySet());
    }

    private static void recover(Path world, Set<Path> uploading) {
        var staging = world.resolve(STAGING).toAbsolutePath().normalize();
        if (!Files.isDirectory(staging, LinkOption.NOFOLLOW_LINKS)) return;
        try (var entries = Files.list(staging)) {
            for (var entry : entries.toList()) {
                String file = entry.getFileName().toString();
                int dot = file.lastIndexOf('.');
                if (dot < 0 || !validName(file.substring(0, dot))) continue;
                String name = file.substring(0, dot);
                switch (file.substring(dot + 1)) {
                    case "old" -> {
                        if (putBack(world.resolve(LevelResource.DATAPACK_DIR.id()).resolve(name), entry, staging.resolve(name + ".new"), true) == null)
                            LOG.warn("Put pack {} back as it was before a change that didn't finish", name);
                    }
                    case "new", "done" -> { if (!uploading.contains(entry)) discard(entry); }
                    default -> {}
                }
            }
        } catch (IOException failure) {
            LOG.warn("Couldn't look in {} for unfinished pack changes", staging, failure);
        }
    }

    private static JsonObject enable(MinecraftServer server, String name, String agent) {
        var files = readPack(requireOurs(server, name));
        var findings = PackChecks.check(server, files);
        if (findings.failed()) return result(name, false, findings, server);
        String id = id(name);
        server.getPackRepository().reload();
        String closed = findings.registryData ? opens(server, selection(server, id, true), id, null) : null;
        if (closed != null) {
            PackChecks.registryErrors(server, files, findings, closed);
            return result(name, false, findings, server);
        }
        var kube = kube(() -> KubePacks.install(server, name, agent, files, findings));
        if (findings.failed()) {
            kube.undo();
            return result(name, false, findings, server);
        }
        boolean wasOn = server.getPackRepository().getSelectedIds().contains(id);
        String failure = reload(server, id, true);
        if (failure == null) kube.serverFindings(findings);
        if (failure != null || findings.failed()) {
            kube.undo();
            String back = failure == null || kube.serverChanged() ? reload(server, id, wasOn, true) : null;
            if (failure != null) findings.error("", "The game could not reload with this pack, so nothing changed: " + failure);
            if (back != null) findings.error("", "The game could not reload as it was before: " + back);
            return result(name, false, findings, server);
        }
        kube.finish();
        return result(name, true, findings, server);
    }

    private static JsonObject disable(MinecraftServer server, String name) {
        var files = readPack(requireOurs(server, name));
        var findings = new Findings();
        String id = id(name);
        server.getPackRepository().reload();
        // What this pack adds that the world reads as it opens stays until then, and goes for good when it does.
        for (var file : files) if (PackChecks.registryData(List.of(file.path()))) findings.effects.put(file.path(), Effect.REOPEN);
        if (!findings.effects.isEmpty()) {
            // Other packs may name what this one adds; the world must still open without it.
            String closed = opens(server, selection(server, id, false), id, null);
            if (closed != null) {
                findings.error("", "The world would not open without this pack, as other enabled packs need what it adds: " + closed);
                return result(name, false, findings, server);
            }
            findings.warn("", "What the reopen files add stays until the world next opens, then goes for good: items lose its enchantments, places with its biomes"
                + " become plains, and a dimension of its closes unless all it names is still in the game, putting anyone in it in the overworld at the same coordinates.");
        }
        var kube = kube(() -> KubePacks.remove(server, name, findings));
        String failure = reload(server, id, false, kube.serverChanged());
        if (failure != null) {
            kube.undo();
            findings.error("", "The game could not reload without this pack, so nothing changed: " + failure);
        } else kube.finish();
        return result(name, failure == null, findings, server);
    }

    private interface KubeWork { KubePacks.Change run() throws IOException; }

    private static KubePacks.Change kube(KubeWork work) {
        try { return work.run(); }
        catch (IOException failure) { throw error("pack_write_failed: couldn't change the game's kubejs folder: " + PackChecks.message(failure)); }
    }

    /** The result of apply, enable or disable; after one that took, files the game didn't load are warnings rather than live. */
    private static JsonObject result(String name, boolean applied, Findings findings, MinecraftServer server) {
        PackGuard.report(server, name, applied, findings);
        var live = new JsonArray();
        var reopen = new JsonArray();
        var restart = new JsonArray();
        if (applied) {
            findings.effects.forEach((path, effect) -> {
                var loaded = findings.loaded.get(path);
                if (effect == Effect.LIVE && loaded != null && !loaded(loaded, server))
                    findings.warn(path, "Installed, but the game did not load it; the game log says why.");
                else (effect == Effect.LIVE ? live : effect == Effect.REOPEN ? reopen : restart).add(path);
            });
        }
        return JsonState.object("name", name, "applied", applied, "live", live, "reopen", reopen, "restart", restart,
            "errors", findings.errors, "warnings", findings.warnings);
    }

    private static boolean loaded(java.util.function.Predicate<MinecraftServer> loaded, MinecraftServer server) {
        try { return loaded.test(server); } catch (RuntimeException unknown) { return false; }
    }

    /**
     * Reloads the game's data with the pack on or off, as /reload and /datapack do; null when it took, else why not.
     * The game saves the choice with the world itself.
     */
    private static String reload(MinecraftServer server, String id, boolean on) { return reload(server, id, on, false); }

    /** As above; force reloads even when the pack is off already, for KubeJS scripts that changed. */
    private static String reload(MinecraftServer server, String id, boolean on, boolean force) {
        var repository = server.getPackRepository();
        repository.reload();
        if (on && !repository.isAvailable(id)) return "the game didn't find the pack in the world's datapacks folder.";
        if (!on && !force && !repository.getSelectedIds().contains(id)) return null;
        try {
            server.reloadResources(selection(server, id, on)).join();
            return null;
        } catch (RuntimeException failure) {
            return PackChecks.message(failure);
        }
    }

    /** The packs selected now, with this one added last (on top) or taken out. */
    static List<String> selection(MinecraftServer server, String id, boolean on) {
        var ids = new ArrayList<>(server.getPackRepository().getSelectedIds());
        if (!on) ids.remove(id);
        else if (!ids.contains(id)) ids.add(id);
        return ids;
    }

    /**
     * Null when the world would open with these packs selected, else why not: the game's own registry loading over the
     * packs' files, then each dimension's generator built as opening the world builds it. With a folder, our pack is
     * read from there instead.
     */
    static String opens(MinecraftServer server, List<String> ids, String id, Path folder) {
        var packs = new ArrayList<>(server.getPackRepository().rebuildSelected(ids));
        if (folder != null) {
            var info = new PackLocationInfo(id, Component.literal(id), PackSource.WORLD, Optional.empty());
            var ours = Pack.readMetaAndCreate(info, new PathPackResources.PathResourcesSupplier(folder), PackType.SERVER_DATA,
                new PackSelectionConfig(false, Pack.Position.TOP, false));
            if (ours == null) return "the game could not read the pack's pack.mcmeta.";
            // In the place the old version has, else on top.
            int at = packs.stream().map(Pack::getId).toList().indexOf(id);
            if (at >= 0) packs.set(at, ours);
            else packs.add(ours);
        }
        var opened = new ArrayList<PackResources>();
        try {
            for (var pack : packs) /*? if >=26.3 {*/ pack.open().forEach(opened::add) /*?} else {*/ /*opened.add(pack.open())*//*?}*/;
            try (var manager = new MultiPackResourceManager(PackType.SERVER_DATA, opened)) {
                opened.clear();
                var layers = RegistryLayer.createRegistryAccess();
                //? if >=26.3 {
                // As the world loader does, on this thread: static tags first, then the world's registries, then its dimensions.
                var tags = TagLoader.loadTagsForExistingRegistries(manager, layers.getLayer(RegistryLayer.STATIC));
                var context = TagLoader.buildUpdatedLookups(layers.getAccessForLoading(RegistryLayer.WORLD), tags);
                var world = loaded(RegistryDataLoader.load(manager, context, RegistryDataLoader.WORLD_REGISTRIES, Runnable::run, tags));
                var dimensions = loaded(RegistryDataLoader.load(manager, Stream.concat(context.stream(), world.listRegistries()).toList(),
                    RegistryDataLoader.DIMENSION_REGISTRIES, Runnable::run, tags));
                var layered = layers.replaceFrom(RegistryLayer.WORLD, world, dimensions);
                // Advancements, recipes and loot, which load as registries too: an error in one also stops the world opening.
                loaded(RegistryDataLoader.load(manager, TagLoader.buildUpdatedLookups(layered.getAccessForLoading(RegistryLayer.RELOADABLE), tags),
                    RegistryDataLoader.RELOADABLE_REGISTRIES, Runnable::run, tags));
                var registries = layered.compositeAccess();
                // The world's dimensions as its saved settings keep them, read back against these registries as opening reads them.
                var settings = server.getWorldGenSettings();
                var options = settings.options();
                var encoded = WorldGenSettings.CODEC.encodeStart(RegistryOps.create(NbtOps.INSTANCE, server.registryAccess()), settings);
                //?} else {
                /*var worldgen = RegistryDataLoader.load(manager, layers.getAccessForLoading(RegistryLayer.WORLDGEN), DataPackRegistriesHooks.getDataPackRegistries());
                layers = layers.replaceFrom(RegistryLayer.WORLDGEN, worldgen);
                var dimensions = RegistryDataLoader.load(manager, layers.getAccessForLoading(RegistryLayer.DIMENSIONS), RegistryDataLoader.DIMENSION_REGISTRIES);
                var registries = layers.replaceFrom(RegistryLayer.DIMENSIONS, dimensions).compositeAccess();
                // The world's dimensions as level.dat keeps them (the overworld is only there), read back against these registries as opening reads them.
                // Saving keeps what encodes, leaving out a dimension that doesn't.
                var options = server.getWorldData().worldGenOptions();
                var encoded = WorldGenSettings.encode(RegistryOps.create(NbtOps.INSTANCE, server.registryAccess()), options, server.registryAccess());
                *///?}
                var saved = encoded.resultOrPartial().orElseThrow(() -> new IllegalStateException("the world's dimensions couldn't be saved: " + encoded.error().get().message()));
                var stems = WorldGenSettings.CODEC.parse(RegistryOps.create(NbtOps.INSTANCE, registries), saved).getOrThrow()
                    .dimensions().bake(registries./*? if >=1.21.2 {*/lookupOrThrow/*?} else {*//*registryOrThrow*//*?}*/(Registries.LEVEL_STEM)).dimensions();
                return build(registries, stems.entrySet(), options.seed());
            }
        } catch (Exception | StackOverflowError failure) {
            return PackChecks.message(failure);
        } finally {
            for (var resources : opened) resources.close();
        }
    }

    //? if >=26.3 {
    /** What a registry load made; one that failed throws its reason. */
    private static RegistryAccess.Frozen loaded(CompletableFuture<RegistryAccess.Frozen> load) {
        try { return load.join(); }
        catch (CompletionException failure) {
            throw failure.getCause() instanceof ReportedException reported && reported.getCause() instanceof RuntimeException cause ? cause : failure;
        }
    }
    //?}

    /**
     * Null when each dimension's generator builds as opening the world builds it: checked, then each level's chunk map
     * builds its noise and structure placement. Else why not.
     */
    static String build(RegistryAccess registries, Iterable<Map.Entry<ResourceKey<LevelStem>, LevelStem>> stems, long seed) {
        for (var stem : stems) {
            try {
                var generator = stem.getValue().generator();
                generator.validate();
                //? if >=26.4 {
                var type = stem.getValue().type().value();
                var random = RandomState.createForGenerator(registries.lookupOrThrow(Registries.NOISE), seed, generator,
                    net.minecraft.world.level.LevelHeightAccessor.create(type.minY(), type.height()));
                generator.createState(registries.lookupOrThrow(Registries.STRUCTURE_SET), random, seed);
                //?} else if >=26.3 {
                /*var noises = registries.lookupOrThrow(Registries.NOISE);
                var random = generator instanceof NoiseBasedChunkGenerator noise ? RandomState.create(noises, seed, noise.generatorSettings().value())
                    : RandomState.create(noises, seed, false, Blocks.STONE.defaultBlockState(), 63, NoiseRouterData.none());
                generator.createState(registries.lookupOrThrow(Registries.STRUCTURE_SET), random, seed);
                *///?} else {
                /*var settings = generator instanceof NoiseBasedChunkGenerator noise ? noise.generatorSettings().value() : NoiseGeneratorSettings.dummy();
                generator.createState(registries.lookupOrThrow(Registries.STRUCTURE_SET), RandomState.create(settings, registries.lookupOrThrow(Registries.NOISE), seed), seed);
                *///?}
            } catch (Exception | StackOverflowError failure) {
                // A density function that refers to itself overflows the stack.
                String why = failure instanceof StackOverflowError ? "its noise refers to itself in a loop." : PackChecks.message(failure)
                    .replaceAll("=net\\.minecraft\\S*\\}", "}");
                if (why.startsWith("Feature order cycle"))
                    why += " Every biome in a dimension must list the features it shares with the others in the same order, step by step.";
                return "the dimension " + stem.getKey().identifier() + " could not be built: " + why;
            }
        }
        return null;
    }

    /**
     * pack.mcmeta as written: the agent's if sent, checked, with the pack format this game reads and our mark; else a
     * new one. Problems go in findings.
     */
    private static byte[] meta(String name, String agent, PackFile sent, Findings findings) {
        var format = SharedConstants.getCurrentVersion()./*? if >=26.3 {*/packVersion/*?} else {*//*getPackVersion*//*?}*/(PackType.SERVER_DATA);
        var meta = new JsonObject();
        if (sent != null) {
            try {
                var parsed = JsonParser.parseString(sent.text());
                if (!parsed.isJsonObject()) findings.error("pack.mcmeta", "pack.mcmeta must be a JSON object.");
                else meta = parsed.getAsJsonObject();
            } catch (IOException | RuntimeException failure) { findings.error("pack.mcmeta", PackChecks.message(failure)); }
        }
        var pack = meta.get("pack") instanceof JsonObject given ? given : new JsonObject();
        if (meta.has("pack") && !meta.get("pack").isJsonObject()) findings.error("pack.mcmeta", "\"pack\" must be an object.");
        JsonElement description = pack.has("description") ? pack.get("description") : new com.google.gson.JsonPrimitive(name);
        var parsed = ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, description);
        if (parsed.error().isPresent()) findings.error("pack.mcmeta", "\"description\" is not text the game can show: " + parsed.error().get().message());
        //? if >=26.3 {
        if (pack.has("pack_format") || pack.has("min_format") || pack.has("max_format") || pack.has("supported_formats")) {
            var declared = PackFormat.packCodec(PackType.SERVER_DATA).codec().parse(JsonOps.INSTANCE, pack).result();
            if (declared.isEmpty() || !declared.get().isValueInRange(format))
                findings.warn("pack.mcmeta", "Its formats were for another Minecraft version; it is now " + format + ", the format of this one. Files written for older versions may not load.");
        }
        //?} else {
        /*if (pack.has("pack_format") && !pack.get("pack_format").toString().equals(Integer.toString(format)))
            findings.warn("pack.mcmeta", "pack_format was " + pack.get("pack_format") + "; it is now " + format + ", the format of this Minecraft version. Files written for older versions may not load.");
        *///?}
        if (meta.has("filter"))
            findings.error("pack.mcmeta", "A pack here can't have \"filter\": it hides other packs' files, even the game's own the world needs to open. Remove it.");
        if (meta.has("features")) findings.error("pack.mcmeta", "A pack can't turn on feature flags in a world that is already made: remove \"features\".");
        if (meta.has("overlays") || meta.has("neoforge:overlays")) findings.error("pack.mcmeta", "Overlays aren't supported here: put the files in data/ directly.");
        var written = new JsonObject();
        written.add("description", description);
        //? if >=26.3 {
        written.add("min_format", PackFormat.BOTTOM_CODEC.encodeStart(JsonOps.INSTANCE, format).getOrThrow());
        written.add("max_format", PackFormat.TOP_CODEC.encodeStart(JsonOps.INSTANCE, format).getOrThrow());
        //?} else
        //written.addProperty("pack_format", format);
        meta.add("pack", written);
        meta.add(MARK, JsonState.object("note", "Installed by a Gamemaster agent in Too Many Agents.", "agent", agent));
        return meta.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Why a pack-relative path can't be in a pack, or null. */
    static String pathProblem(String path) {
        if (path.isEmpty() || path.length() > 256) return "A path is 1-256 characters.";
        if (path.startsWith("/") || path.contains("\\") || path.contains(":")) return "Paths are relative to the pack, with forward slashes.";
        for (var segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return "Paths may not have empty, . or .. parts.";
            if (segment.endsWith(".") || segment.endsWith(" ")) return "No part of a path may end in . or a space.";
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c > 0x7e || "*?\"<>|".indexOf(c) >= 0) return "Paths may only use printable ASCII without * ? \" < > |.";
        }
        return null;
    }

    /** Whether the game reads this path of a pack; others, like a README, are left out. */
    private static boolean packPath(String path) {
        return path.equals("pack.mcmeta") || path.equals("pack.png") || path.startsWith("data/") || path.startsWith("kubejs/");
    }

    /** A pack's files on disk in path order, symbolic links skipped; each is read only when something needs it. */
    static List<PackFile> readPack(Path root) {
        var files = new ArrayList<PackFile>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (attributes.isRegularFile()) files.add(new PackFile(root.relativize(file).toString().replace(java.io.File.separatorChar, '/'), file));
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException failure) {
            throw error("pack_read_failed: couldn't read the pack: " + PackChecks.message(failure));
        }
        files.sort(java.util.Comparator.comparing(PackFile::path));
        return files;
    }

    static String name(JsonObject args) {
        String name = JsonState.text(args, "name");
        if (!validName(name))
            throw error("invalid_pack_name: a pack's name is 1-64 of a-z 0-9 _ - ., starts with a letter or digit, doesn't end in . or .zip"
                + " and isn't a name Windows keeps for itself, like con or nul.");
        return name;
    }

    /** Whether a pack may have this name: as a folder on every system, and never a zip the game would read instead. */
    static boolean validName(String name) {
        return NAME.matcher(name).matches() && !name.endsWith(".") && !name.endsWith(".zip") && !DEVICE.matcher(name).matches();
    }

    static String id(String name) { return "file/" + name; }

    static Path folder(MinecraftServer server, String name) {
        return server.getWorldPath(LevelResource.DATAPACK_DIR).resolve(name);
    }

    /** Where packs are written before they go in; outside datapacks/, so a half-written one is never found as a pack. */
    static final String STAGING = "too_many_agents_packs";

    private static Path staging(MinecraftServer server) throws IOException {
        var staging = server.getWorldPath(LevelResource.ROOT).resolve(STAGING).toAbsolutePath().normalize();
        Files.createDirectories(staging);
        return staging;
    }

    private static Path requireOurs(MinecraftServer server, String name) {
        var folder = folder(server, name);
        if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) throw error("pack_not_found: there is no pack " + name + " in this world.");
        if (!ours(folder)) throw notOurs(name);
        return folder;
    }

    /** Whether folder is a pack installed here: a real folder whose pack.mcmeta has our mark. */
    static boolean ours(Path folder) {
        var meta = folder.resolve("pack.mcmeta");
        try {
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(meta, LinkOption.NOFOLLOW_LINKS)) return false;
            return JsonParser.parseString(Files.readString(meta)) instanceof JsonObject parsed && parsed.get(MARK) instanceof JsonObject;
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
    }

    private static IllegalStateException notOurs(String name) {
        return error("pack_not_ours: " + name + " is a datapack this mod didn't install, so agents leave it alone. Choose another name.");
    }

    /** A folder and everything in it; links are removed, never followed. */
    static void delete(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * Moves a pack's folder to another name. Windows refuses while anything in the folder is open, such as a virus
     * scanner's brief look, a folder window showing part of it or a sound the game streams from it, so there a refusal
     * is tried again for a moment and one that lasts says why. Callers hold the game's own threads, so the wait stays
     * under half a second.
     */
    static void move(Path from, Path to) throws IOException {
        for (int wait = 25; ; wait *= 2) {
            try { Files.move(from, to, StandardCopyOption.ATOMIC_MOVE); return; }
            catch (java.nio.file.FileSystemException refused) {
                // A missing folder or a taken name won't change by waiting, and elsewhere a refusal is about permissions.
                if (java.io.File.separatorChar != '\\' || Files.exists(to, LinkOption.NOFOLLOW_LINKS)
                    || !(refused instanceof java.nio.file.AccessDeniedException || refused.getClass() == java.nio.file.FileSystemException.class)) throw refused;
                if (wait > 200) throw new IOException("a file in this pack is open in another program, such as a folder window showing it."
                    + " Close that, then apply the pack again.", refused);
                try { Thread.sleep(wait); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw refused; }
            }
        }
    }

    /** Deletes what is left over, logging when it can't: what remains is cleared at the next pack change. */
    static void discard(Path root) {
        try { delete(root); }
        catch (IOException failure) { LOG.warn("Couldn't remove {}", root, failure); }
    }

    /** The agent that applied the pack in this folder, from its pack.mcmeta; blank when unknown. */
    static String agent(Path folder) {
        try {
            var meta = JsonParser.parseString(Files.readString(folder.resolve("pack.mcmeta")));
            return meta instanceof JsonObject parsed ? JsonState.text(JsonState.obj(parsed, MARK), "agent") : "";
        } catch (IOException | RuntimeException unreadable) {
            return "";
        }
    }

    private static IllegalStateException error(String message) { return new IllegalStateException(message); }
}
