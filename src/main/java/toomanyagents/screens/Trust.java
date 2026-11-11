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
 * only while it is open. A world joined from a friend is trusted apart from your own copy of it, if you have one.
 */
final class Trust {
    private static final Path FILE = LocalState.root().resolve("screen-trust.json");
    private static Set<String> worlds;
    private static final Set<MinecraftServer> undecided = Collections.newSetFromMap(new WeakHashMap<>());
    private static MinecraftServer checkedServer;
    private static String checkedWorld;
    private static boolean checked, checkedAllowed;

    private static boolean allowed(MinecraftServer server, String world) {
        if (server == null) return world != null && load().contains(world);
        return world == null ? undecided.contains(server) : load().contains(world);
    }

    /** This client's world: the integrated server's when hosting, else the joined one's, which the host can't name for you. */
    private static String world(MinecraftServer server) {
        if (server != null) return LocalState.openWorldId(server);
        String joined = GuestScreens.hostedWorld();
        return joined == null ? null : "joined:" + joined;
    }

    /** The player allows pages in the world they are in. */
    static synchronized void allowHere() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        String world = world(server);
        checked = false;
        if (world == null) {
            if (server != null) undecided.add(server);
            return;
        }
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
        String world = world(server);
        if (!checked || server != checkedServer || !Objects.equals(world, checkedWorld)) {
            checked = true;
            checkedServer = server;
            checkedWorld = world;
            checkedAllowed = allowed(server, world);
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
