package toomanyagents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.loading.FMLPaths;

/** Computer-local data; managed test clients never share it with the personal game. */
public final class LocalState {
    private LocalState() {}

    public static Path root() {
        return !Boolean.getBoolean("too_many_agents.devWorld")
            ? Path.of(System.getProperty("user.home"), ".too-many-agents")
            : FMLPaths.GAMEDIR.get().resolve("too-many-agents/local").toAbsolutePath();
    }

    public static Path world(String id) {
        return root().resolve("worlds").resolve(UUID.fromString(id).toString());
    }

    /** Only use on the server thread. Unresolved copies must not read the original's attachments. */
    public static Path world(MinecraftServer server) {
        var state = WorldState.get(server);
        return state.needsDecision() ? null : world(state.id());
    }

    public static JsonObject read(Path file) {
        try { return JsonParser.parseString(Files.readString(file)).getAsJsonObject(); }
        catch (java.nio.file.NoSuchFileException missing) { return new JsonObject(); }
        catch (Exception failure) { throw new IllegalStateException("Could not read local state: " + file, failure); }
    }

    public static void write(Path file, JsonObject data) {
        try { JsonState.write(file, data); }
        catch (Exception failure) { throw new IllegalStateException("Could not save local state: " + file, failure); }
    }
}
