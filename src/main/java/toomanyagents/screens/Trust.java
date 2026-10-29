package toomanyagents.screens;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import toomanyagents.LocalState;

/**
 * Worlds whose screens may load pages, by world ID. A world you built a screen in, or allowed once, is trusted; a
 * downloaded world's screens wait for a click. Kept outside the save so a shared world can't carry its own consent. A
 * world in a new folder keeps its ID only once you confirm it is the moved original, so until then its trust lasts
 * only while it is open.
 */
final class Trust {
    private static final Path FILE = LocalState.root().resolve("screen-trust.json");
    private static Set<String> worlds;
    private static final Set<MinecraftServer> undecided = Collections.newSetFromMap(new WeakHashMap<>());
    private static MinecraftServer checkedServer;
    private static String checkedWorld;
    private static boolean checkedAllowed;

    static synchronized boolean allowed(MinecraftServer server) {
        if (server == null) return false;
        String world = LocalState.openWorldId(server);
        return world == null ? undecided.contains(server) : load().contains(world);
    }

    static synchronized void allow(MinecraftServer server) {
        if (server == null) return;
        checkedServer = null;
        String world = LocalState.openWorldId(server);
        if (world == null) { undecided.add(server); return; }
        if (!load().add(world)) return;
        var list = new JsonArray();
        worlds.forEach(list::add);
        var data = new JsonObject();
        data.add("trustedWorlds", list);
        LocalState.writeLater(FILE, data);
    }

    /** Checked every frame, so the answer is kept until the world, its ID or the list changes. */
    static synchronized boolean allowedHere() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        String world = server == null ? null : LocalState.openWorldId(server);
        if (server != checkedServer || !Objects.equals(world, checkedWorld)) {
            checkedServer = server;
            checkedWorld = world;
            checkedAllowed = allowed(server);
        }
        return checkedAllowed;
    }

    private static Set<String> load() {
        if (worlds != null) return worlds;
        worlds = new HashSet<>();
        var data = LocalState.read(FILE);
        if (data.get("trustedWorlds") instanceof JsonArray list)
            for (var world : list) worlds.add(world.getAsString());
        return worlds;
    }
}
