package toomanyagents;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/** Accessed on the server thread; only serialized snapshots leave that thread. */
final class WorldState {
    private static final Map<MinecraftServer,WorldState> OPEN = new WeakHashMap<>();
    private final Path folder, file;
    private JsonObject data, projects;
    private String previousPath = "";
    private boolean needsDecision, locationUnreadable;

    JsonObject project(String instanceId,String projectId) throws IOException {
        if (needsDecision) throw new IllegalStateException("Resolve the relocated world before creating its project.");
        if (instanceId.isBlank()) throw new IllegalArgumentException("A BB instance is required.");
        var path = LocalState.world(id()).resolve("projects.json");
        projects.addProperty(instanceId, projectId);
        LocalState.write(path, projects);
        return snapshot();
    }

    boolean needsDecision() { return needsDecision; }

    private WorldState(MinecraftServer server) throws IOException {
        folder = server.getWorldPath(LevelResource.ROOT).toRealPath();
        file = folder.resolve("too-many-agents/world.json");
        data = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonObject()
            : JsonState.object("id",UUID.randomUUID().toString());
        UUID.fromString(id());
        projects = LocalState.read(LocalState.world(id()).resolve("projects.json"));
        var location = LocalState.world(id()).resolve("location.json");
        if (!Files.notExists(location)) {
            // This record protects ownership. Never treat corrupt data as a first visit to this computer.
            try {
                var saved = JsonParser.parseString(Files.readString(location)).getAsJsonObject();
                var directory = saved.get("directory");
                if (directory == null || !directory.isJsonPrimitive() || !directory.getAsJsonPrimitive().isString()
                    || directory.getAsString().isBlank() || !Path.of(directory.getAsString()).isAbsolute())
                    throw new IllegalArgumentException("Invalid saved world directory");
                previousPath = directory.getAsString();
            } catch (IOException | RuntimeException failure) {
                locationUnreadable = true;
            }
        }
        if (locationUnreadable || !previousPath.isBlank() && !previousPath.equals(folder.toString())) {
            // A different path might be a moved original or a separate copy. Never guess conversation ownership.
            needsDecision = true;
        } else register();
    }
    static synchronized WorldState get(MinecraftServer server) {
        return OPEN.computeIfAbsent(server,key -> {
            try { return new WorldState(key); }
            catch (IOException failure) { throw new IllegalStateException("Could not load world identity; saved files were preserved.",failure); }
        });
    }
    String id() { return JsonState.text(data,"id"); }
    String activeId() { return needsDecision ? "unresolved:" + folder : id(); }
    JsonObject snapshot() {
        var result = data.deepCopy();
        result.add("bbProjects", needsDecision ? new JsonObject() : projects.deepCopy());
        result.addProperty("directory",folder.toString());
        result.addProperty("name",folder.getFileName().toString());
        result.addProperty("needsDecision",needsDecision);
        result.addProperty("locationUnreadable",locationUnreadable);
        result.addProperty("previousDirectory",previousPath);
        return result;
    }
    private void register() throws IOException {
        JsonState.write(file,data);
        LocalState.write(LocalState.world(id()).resolve("location.json"), JsonState.object("directory",folder.toString()));
    }
    JsonObject resolve(String choice) throws IOException {
        if (!needsDecision) return snapshot();
        if (choice.equals("move")) {
            if (locationUnreadable) throw new IllegalArgumentException("Restore the local location.json record and reopen the world before reconnecting it as the original. You can still open it as a separate copy.");
            Path previousMarker = Path.of(previousPath).resolve("too-many-agents/world.json");
            boolean originalExists = Files.exists(previousMarker)
                ? id().equals(JsonState.text(JsonParser.parseString(Files.readString(previousMarker)).getAsJsonObject(),"id"))
                : Files.exists(Path.of(previousPath));
            if (originalExists) throw new IllegalArgumentException("The original world still exists. Choose a separate copy.");
        } else if (choice.equals("copy")) {
            data = JsonState.object("id",UUID.randomUUID().toString());
            projects = new JsonObject();
        } else throw new IllegalArgumentException("Choose move or copy for this relocated world.");
        register(); needsDecision = false; locationUnreadable = false;
        return snapshot();
    }
}
