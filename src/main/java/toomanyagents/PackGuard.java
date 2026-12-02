package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Dynamic;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.slf4j.Logger;
import toomanyagents.PackChecks.Findings;
import toomanyagents.PackChecks.PackFile;

/**
 * Keeps a world opening when a pack of ours stops it, as KubePacks does for scripts at launch: a pack change that has
 * never opened cleanly goes back to what last did. Each time a world opens, every enabled pack of ours is kept as its
 * last clean version. When a world then fails to open, our enabled packs that changed since go back to that version,
 * or off when they have none, and the world opens without a screen; the agent that applied each and the player are
 * told in the world. Only a client opening its own world does this; a dedicated server keeps vanilla's behaviour.
 */
public final class PackGuard {
    private PackGuard() {}

    private static final Logger LOG = LogUtils.getLogger();

    /** Vanilla's load of a world's data and registries, from level.dat's data. */
    public interface Load { WorldStem load(Dynamic<?> data) throws Exception; }

    /** A pack put back to its last clean version, or turned off when it has none. */
    private record Revert(String name, boolean off) {}

    /**
     * Opening a world, on the client thread before its server starts: vanilla's load, and when that fails, again with
     * the fewest of our changed packs reverted that lets it open. When nothing of ours helps, every pack is left as it
     * was and vanilla's failure is thrown, for its screen.
     */
    public static WorldStem open(Path world, Dynamic<?> data, PackRepository repository, Load load) throws Exception {
        world = world.normalize();
        Packs.recover(world);
        recover(world);
        Exception failure;
        try { return checked(load.load(data), world, repository); }
        catch (Exception failed) { failure = failed; }
        var changed = changed(world, repository.getSelectedIds());
        if (changed.isEmpty()) throw failure;
        LOG.warn("The world couldn't open; trying it without the changes to agents' packs {}", changed);
        // Each pack alone first, so that packs not to blame stay as they are; then all of them.
        var tries = new ArrayList<List<String>>();
        if (changed.size() > 1) for (var name : changed) tries.add(List.of(name));
        tries.add(changed);
        for (var names : tries) {
            var reverted = new ArrayList<Revert>();
            try {
                for (var name : names) reverted.add(revert(world, name));
                var off = reverted.stream().filter(Revert::off).map(revert -> Packs.id(revert.name())).toList();
                var stem = checked(load.load(off.isEmpty() ? data : turnedOff(data, off)), world, repository);
                remember(world, reverted, failure);
                return stem;
            } catch (Exception still) {
                LOG.warn("The world still couldn't open without the changes to {}: {}", names, PackChecks.message(still));
                try {
                    for (var revert : reverted.reversed()) if (!revert.off()) undo(world, revert.name());
                } catch (IOException stuck) {
                    // Changed versions still aside go back as the world next opens.
                    LOG.error("Couldn't put agents' packs back as they were", stuck);
                    break;
                }
            }
        }
        throw failure;
    }

    /**
     * The loaded world, checked as opening checks it. With packs of ours changed since they last opened, its dimensions
     * are built too, as the server builds them as it starts: a failure there would crash the game.
     */
    private static WorldStem checked(WorldStem stem, Path world, PackRepository repository) throws Exception {
        try {
            var registries = stem.registries().compositeAccess();
            var stems = registries./*? if >=1.21.2 {*/lookupOrThrow/*?} else {*//*registryOrThrow*//*?}*/(Registries.LEVEL_STEM);
            if (changed(world, repository.getSelectedIds()).isEmpty()) {
                for (var each : stems) each.generator().validate();
            } else {
                String why = Packs.build(registries, stems.entrySet(), stem./*? if >=26.3 {*/worldDataAndGenSettings().genSettings().options()/*?} else {*//*worldData().worldGenOptions()*//*?}*/.seed());
                if (why != null) throw new IllegalStateException(why);
            }
            return stem;
        } catch (Exception | Error failure) {
            stem.close();
            throw failure;
        }
    }

    /** Our enabled packs whose files differ from their last clean version, or that have none. */
    private static List<String> changed(Path world, Collection<String> selected) {
        var changed = new ArrayList<String>();
        for (var id : selected) {
            if (!id.startsWith("file/") || !Packs.validName(id.substring("file/".length()))) continue;
            String name = id.substring("file/".length());
            var folder = datapacks(world).resolve(name);
            try {
                if (Packs.ours(folder) && !same(folder, clean(world, name))) changed.add(name);
            } catch (RuntimeException unreadable) {
                LOG.warn("Couldn't compare pack {} with its last clean version: {}", name, PackChecks.message(unreadable));
            }
        }
        return changed;
    }

    /**
     * Puts the pack's last clean version in its place, keeping the changed one aside in trying/; else, without a clean
     * version or when the changed one can't be moved, it is to be turned off. The clean version is copied next to it
     * first, so each step is a rename and an open that stops midway leaves the changed version in trying/, where recover
     * finds it.
     */
    private static Revert revert(Path world, String name) throws IOException {
        var clean = clean(world, name);
        if (!Files.isDirectory(clean, LinkOption.NOFOLLOW_LINKS)) return new Revert(name, true);
        var pack = datapacks(world).resolve(name);
        var aside = aside(world, name);
        if (Files.exists(aside, LinkOption.NOFOLLOW_LINKS)) throw new IOException("a changed version of " + name + " is still in " + aside.getParent());
        var copy = copying(world, name);
        Packs.delete(copy);
        try { copy(clean, copy); }
        catch (IOException | RuntimeException failure) { Packs.discard(copy); throw failure; }
        Files.createDirectories(aside.getParent());
        try { Packs.move(pack, aside); }
        catch (IOException held) {
            // The changed version is still in place as it was, and turning it off opens the world without it all the same.
            Packs.discard(copy);
            LOG.warn("Couldn't move pack {} aside to put its last clean version back, so it is turned off instead: {}", name, PackChecks.message(held));
            return new Revert(name, true);
        }
        try { Packs.move(copy, pack); }
        catch (IOException failure) { Packs.move(aside, pack); throw failure; }
        return new Revert(name, false);
    }

    /** Puts the changed version aside in trying/ back in place: the clean copy there moves out of the way first, then goes. */
    private static void undo(Path world, String name) throws IOException {
        var pack = datapacks(world).resolve(name);
        var aside = aside(world, name);
        var copy = copying(world, name);
        if (Files.exists(pack, LinkOption.NOFOLLOW_LINKS)) {
            Packs.delete(copy);
            Files.createDirectories(copy.getParent());
            Packs.move(pack, copy);
        }
        Packs.move(aside, pack);
        Packs.discard(copy);
    }

    /**
     * What an open or a keeping of clean versions that stopped midway left: changed versions still aside go back in
     * place, as their world never opened with the clean ones; a clean version moved out for a newer one goes back if
     * the newer one never arrived; half-made copies go.
     */
    private static void recover(Path world) {
        try {
            var trying = guard(world).resolve("trying");
            for (var entry : list(trying)) {
                String name = entry.getFileName().toString();
                if (!Packs.validName(name)) continue;
                undo(world, name);
                LOG.warn("Put pack {} back as it was before an open that didn't finish", name);
            }
            removeIfEmpty(trying);
            var replaced = guard(world).resolve("clean-old");
            for (var entry : list(replaced)) {
                String name = entry.getFileName().toString();
                if (Packs.validName(name) && !Files.exists(clean(world, name), LinkOption.NOFOLLOW_LINKS)) Files.move(entry, clean(world, name), StandardCopyOption.ATOMIC_MOVE);
                else Packs.delete(entry);
            }
            removeIfEmpty(replaced);
            Packs.delete(guard(world).resolve("copying"));
        } catch (IOException | RuntimeException failure) {
            LOG.error("Couldn't finish what an earlier world open left in {}", guard(world), failure);
        }
    }

    private static List<Path> list(Path folder) throws IOException {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var entries = Files.list(folder)) { return entries.toList(); }
    }

    private static void removeIfEmpty(Path folder) {
        try { if (list(folder).isEmpty()) Files.deleteIfExists(folder); }
        catch (IOException ignored) { /* Left for next time. */ }
    }

    /** level.dat's data with these packs turned off, as /datapack disable leaves them. */
    private static <T> Dynamic<T> turnedOff(Dynamic<T> data, List<String> ids) {
        var packs = LevelStorageSource.readDataConfig(data).dataPacks();
        var enabled = new ArrayList<>(packs.getEnabled());
        enabled.removeAll(ids);
        var disabled = new ArrayList<>(packs.getDisabled());
        for (var id : ids) if (!disabled.contains(id)) disabled.add(id);
        var written = DataPackConfig.CODEC.encodeStart(data.getOps(), new DataPackConfig(enabled, disabled)).getOrThrow();
        return data.set("DataPacks", new Dynamic<>(data.getOps(), written));
    }

    /** Records what was reverted, for the agents and the player once the world is open; a failed version is kept. */
    private static synchronized void remember(Path world, List<Revert> reverted, Exception failure) {
        try {
            var record = record(world);
            for (var revert : reverted) {
                String name = revert.name();
                var version = revert.off() ? datapacks(world).resolve(name) : failed(world, name);
                if (!revert.off()) {
                    Packs.delete(version);
                    Files.createDirectories(version.getParent());
                    Files.move(aside(world, name), version, StandardCopyOption.ATOMIC_MOVE);
                }
                var errors = new JsonArray();
                var cause = failure instanceof java.util.concurrent.ExecutionException && failure.getCause() != null ? failure.getCause() : failure;
                errors.add(JsonState.object("file", "", "message", PackChecks.message(cause)));
                // A pack put back gets its version's KubeJS part back too, once the world is open (opened).
                packs(record).add(name, JsonState.object("agent", Packs.agent(version), "off", revert.off(), "errors", errors, "told", false,
                    "scripts", !revert.off()));
                LOG.error("Pack {} stopped the world opening, so it was {}", name, revert.off() ? "turned off" : "put back to its last version that opened");
            }
            removeIfEmpty(guard(world).resolve("trying"));
            JsonState.write(recordFile(world), record);
        } catch (IOException | RuntimeException unwritten) {
            LOG.error("Couldn't record the packs that stopped the world opening", unwritten);
        }
    }

    /**
     * Once a world has opened: each enabled pack of ours, as it is now, becomes its last clean version, copied first
     * and then swapped in by renames. Returns the packs put back as the world opened, whose KubeJS part must follow.
     */
    static synchronized List<String> opened(MinecraftServer server) {
        var world = world(server);
        for (var id : server.getPackRepository().getSelectedIds()) {
            if (!id.startsWith("file/") || !Packs.validName(id.substring("file/".length()))) continue;
            String name = id.substring("file/".length());
            var folder = datapacks(world).resolve(name);
            try {
                var clean = clean(world, name);
                if (!Packs.ours(folder) || same(folder, clean)) continue;
                var fresh = copying(world, name);
                var old = guard(world).resolve("clean-old").resolve(name);
                Packs.delete(fresh);
                copy(folder, fresh);
                if (Files.exists(clean, LinkOption.NOFOLLOW_LINKS)) {
                    Packs.delete(old);
                    Files.createDirectories(old.getParent());
                    Files.move(clean, old, StandardCopyOption.ATOMIC_MOVE);
                }
                Files.createDirectories(clean.getParent());
                Files.move(fresh, clean, StandardCopyOption.ATOMIC_MOVE);
                Packs.discard(old);
                LOG.info("Kept pack {} as its last version that opened cleanly", name);
            } catch (IOException | RuntimeException failure) {
                LOG.warn("Couldn't keep pack {}'s last clean version: {}", name, PackChecks.message(failure));
            }
        }
        removeIfEmpty(guard(world).resolve("copying"));
        removeIfEmpty(guard(world).resolve("clean-old"));
        var rolledBack = new ArrayList<String>();
        var record = record(world);
        for (var name : packs(record).keySet())
            if (JsonState.flag(packs(record).getAsJsonObject(name), "scripts")) { rolledBack.add(name); packs(record).getAsJsonObject(name).remove("scripts"); }
        if (!rolledBack.isEmpty()) {
            try { JsonState.write(recordFile(world), record); }
            catch (IOException failure) { LOG.warn("Couldn't record that packs' KubeJS parts followed them back", failure); }
        }
        return rolledBack;
    }

    /**
     * What stopped this world opening, not yet told: for the agent that applied each pack, and the player. Each
     * pack's reasons by file come from the dry run apply uses, now that the world is open. Server thread.
     */
    static synchronized List<KubePacks.Told> untold(MinecraftServer server) {
        var told = new ArrayList<KubePacks.Told>();
        var world = world(server);
        try {
            var record = record(world);
            for (var name : packs(record).keySet()) {
                var entry = packs(record).getAsJsonObject(name);
                if (JsonState.flag(entry, "told")) continue;
                boolean off = JsonState.flag(entry, "off");
                var found = reasons(server, world, name, off);
                if (!found.isEmpty()) entry.add("errors", found);
                entry.addProperty("told", true);
                var lines = new ArrayList<String>();
                for (var error : JsonState.array(entry, "errors")) if (error instanceof JsonObject failed)
                    lines.add("- " + (JsonState.text(failed, "file").isEmpty() ? "" : JsonState.text(failed, "file") + ": ") + JsonState.text(failed, "message"));
                String agent = JsonState.text(entry, "agent");
                told.add(new KubePacks.Told(agent,
                    "Your pack " + name + ", as it was in the world's datapacks folder, stopped the world opening, so the game "
                        + (off ? "turned the pack off" : "put back the pack's last version that opened") + " and opened the world:\n"
                        + String.join("\n", lines) + "\nFix it and apply the pack again.",
                    "Pack " + name + " stopped the world opening, so " + (off ? "it was turned off." : "its last working version is back.")
                        + (agent.isBlank() ? "" : " Its agent was told.")));
            }
            if (!told.isEmpty()) JsonState.write(recordFile(world), record);
        } catch (IOException | RuntimeException failure) {
            LOG.error("Couldn't read the packs that stopped the world opening", failure);
        }
        return told;
    }

    /** Why the pack's failed version would stop the world opening, by file; empty when the dry run finds nothing now. */
    private static JsonArray reasons(MinecraftServer server, Path world, String name, boolean off) {
        var version = off ? datapacks(world).resolve(name) : failed(world, name);
        if (!Files.isDirectory(version, LinkOption.NOFOLLOW_LINKS)) return new JsonArray();
        try {
            String id = Packs.id(name);
            String why = Packs.opens(server, Packs.selection(server, id, true), id, off ? null : version);
            if (why == null) return new JsonArray();
            var findings = new Findings();
            PackChecks.registryErrors(server, Packs.readPack(version), findings, why);
            for (var error : findings.errors) if (error instanceof JsonObject failed)
                failed.addProperty("message", JsonState.text(failed, "message").replaceFirst("^The world would not open(?: with this pack)?: ", ""));
            return findings.errors;
        } catch (RuntimeException | StackOverflowError failure) {
            LOG.warn("Couldn't find why pack {} stopped the world opening: {}", name, PackChecks.message(failure));
            return new JsonArray();
        }
    }

    /** For list, apply, enable and disable: what last stopped the world opening in this pack, explained. */
    static synchronized JsonArray errors(MinecraftServer server, String name) {
        var explained = new JsonArray();
        if (!(packs(record(world(server))).get(name) instanceof JsonObject entry)) return explained;
        String how = JsonState.flag(entry, "off") ? "When the world last opened, this stopped it, so the pack was turned off: "
            : "When the world last opened, this stopped it, so the pack went back to its last version that opened: ";
        for (var error : JsonState.array(entry, "errors")) if (error instanceof JsonObject failed)
            explained.add(JsonState.object("file", JsonState.text(failed, "file"), "message", how + JsonState.text(failed, "message")));
        return explained;
    }

    /** Reports the pack's recorded failure as warnings; a change that took replaces it. */
    static synchronized void report(MinecraftServer server, String name, boolean applied, Findings findings) {
        var errors = errors(server, name);
        for (var error : errors) if (error instanceof JsonObject failed) findings.warn(JsonState.text(failed, "file"), JsonState.text(failed, "message"));
        if (!applied || errors.isEmpty()) return;
        var world = world(server);
        var record = record(world);
        packs(record).remove(name);
        try { JsonState.write(recordFile(world), record); }
        catch (IOException failure) { LOG.warn("Couldn't forget pack {}'s failure to open", name, failure); }
    }

    private static Path world(MinecraftServer server) { return server.getWorldPath(LevelResource.ROOT).normalize(); }

    private static Path datapacks(Path world) { return world.resolve(LevelResource.DATAPACK_DIR.id()); }

    /** This mod's folder in the world, next to datapacks/. */
    private static Path guard(Path world) { return world.resolve(Packs.STAGING); }

    //? if >=26.3 {
    // Each Minecraft version keeps its own: a pack that opened on the version a world was upgraded from may stop it opening on this one.
    private static Path clean(Path world, String name) { return guard(world).resolve("clean-" + net.minecraft.SharedConstants.getCurrentVersion().name()).resolve(name); }
    //?} else {
    /*private static Path clean(Path world, String name) { return guard(world).resolve("clean").resolve(name); }
    *///?}

    private static Path failed(Path world, String name) { return guard(world).resolve("failed").resolve(name); }

    /** Where a pack's changed version waits while the world tries opening without it. */
    private static Path aside(Path world, String name) { return guard(world).resolve("trying").resolve(name); }

    /** Where a copy is made before a rename puts it in place. */
    private static Path copying(Path world, String name) { return guard(world).resolve("copying").resolve(name); }

    private static Path recordFile(Path world) { return guard(world).resolve("failed.json"); }

    private static JsonObject record(Path world) {
        var file = recordFile(world);
        try {
            if (Files.isRegularFile(file) && JsonParser.parseString(Files.readString(file)) instanceof JsonObject record && record.get("packs") instanceof JsonObject packs) {
                // Names become paths; a record is never trusted with others.
                packs.keySet().removeIf(name -> !Packs.validName(name) || !(packs.get(name) instanceof JsonObject));
                // A flag edited to anything but true or false is unset.
                for (var name : packs.keySet()) packs.getAsJsonObject(name).entrySet().removeIf(field ->
                    List.of("off", "told", "scripts").contains(field.getKey()) && !(field.getValue() instanceof JsonPrimitive flag && flag.isBoolean()));
                return record;
            }
        } catch (IOException | RuntimeException unreadable) {
            LOG.warn("Couldn't read {}", file, unreadable);
        }
        return JsonState.object("packs", new JsonObject());
    }

    private static JsonObject packs(JsonObject record) { return record.getAsJsonObject("packs"); }

    private static boolean same(Path folder, Path other) {
        if (!Files.isDirectory(other, LinkOption.NOFOLLOW_LINKS)) return false;
        var mine = Packs.readPack(folder);
        var theirs = Packs.readPack(other);
        if (!mine.stream().map(PackFile::path).toList().equals(theirs.stream().map(PackFile::path).toList())) return false;
        try {
            for (int i = 0; i < mine.size(); i++) if (Files.mismatch(mine.get(i).source(), theirs.get(i).source()) != -1) return false;
        } catch (IOException unreadable) {
            throw new java.io.UncheckedIOException(unreadable);
        }
        return true;
    }

    private static void copy(Path from, Path to) throws IOException {
        for (PackFile file : Packs.readPack(from)) {
            var target = to.resolve(file.path());
            Files.createDirectories(target.getParent());
            Files.copy(file.source(), target);
        }
    }
}
