package toomanyagents.screens;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;
import toomanyagents.GuestLink;
import toomanyagents.LocalState;

/**
 * A guest's own screens in the world it joined. Where each is, its name and its lease come from the host; what it shows
 * is kept here, in the same file as when this player hosts the world, and never sent to anyone. Any thread.
 */
public final class GuestScreens {
    /** How long a screen stays awake here after this guest's call on it ends, until the host's own list says so. */
    private static final long AWAKE_AFTER_MILLIS = 2_000;
    private static final long RENAME_MILLIS = 10_000;

    /** The joined world's id, or null while not in one with screens. */
    private static String world;
    /** The folder of this player's records for the world as this host's (LocalState.joined). */
    private static String hosted;
    private static Path file;
    /** Screens gone from the host's list since the last save. */
    private static final Set<String> broken = new HashSet<>();
    /** Pages as saved: screen id -> {url, openedBy}. */
    private static JsonObject saved = new JsonObject();
    /** Each screen by id, with its page. */
    private static final Map<String, ScreenIndex.Entry> entries = new LinkedHashMap<>();
    /** Each screen's linked station, and that station's agent, by screen id. */
    private static final Map<String, String> stations = new HashMap<>(), agents = new HashMap<>();
    private static Set<UUID> awake = Set.of();
    private static final Map<UUID, Integer> running = new HashMap<>();
    private static final Map<UUID, Long> lingering = new HashMap<>();
    private static final Map<String, Long> viewEdits = new HashMap<>();
    private static volatile Map<UUID, ScreenIndex.Entry> published = Map.of();

    private GuestScreens() {}

    /** The host's latest list of this guest's screens. A screen missing from it was broken, and its page is forgotten. */
    public static synchronized void pushed(JsonObject data) {
        String next = text(data, "world");
        if (next.isEmpty()) {
            clear();
            return;
        }
        if (!next.equals(world)) {
            clear();
            // Pages are in the world's one file, which hosting it uses too. Trust is this host's, apart from any other's.
            try {
                hosted = LocalState.joined(next, toomanyagents.TooManyAgentsClient.hostSecret()).getFileName().toString();
                file = LocalState.world(next).resolve("screens.json");
            } catch (java.io.IOException | RuntimeException unavailable) { return; }
            world = next;
            saved = LocalState.read(file).get("screens") instanceof JsonObject screens ? screens : new JsonObject();
        }
        var rows = new LinkedHashMap<String, ScreenIndex.Entry>();
        var linked = new HashMap<String, String>();
        var occupants = new HashMap<String, String>();
        var nowAwake = new HashSet<UUID>();
        for (var value : data.getAsJsonArray("screens")) {
            var row = value.getAsJsonObject();
            var entry = ScreenIndex.Entry.of(row);
            String id = entry.screen().id();
            rows.put(id, withPage(entry));
            linked.put(id, text(row, "station"));
            occupants.put(id, text(row, "agent"));
            if (row.get("awake").getAsBoolean()) nowAwake.add(entry.entity());
        }
        for (String id : entries.keySet()) if (!rows.containsKey(id)) broken.add(id);
        entries.clear();
        entries.putAll(rows);
        stations.clear();
        stations.putAll(linked);
        agents.clear();
        agents.putAll(occupants);
        awake = Set.copyOf(nowAwake);
        changed();
    }

    /** Left the world. Its pages stay saved for next time. */
    public static synchronized void clear() {
        world = hosted = null;
        file = null;
        broken.clear();
        saved = new JsonObject();
        entries.clear();
        stations.clear();
        agents.clear();
        awake = Set.of();
        running.clear();
        lingering.clear();
        published = Map.of();
    }

    /** The joined world's id, or null. */
    static synchronized String world() { return world; }

    /** The joined world as this host's: another host claiming the same world id is another world to trust. */
    static synchronized String hostedWorld() { return world == null ? null : hosted; }

    /** Every screen of this guest's, with its page, by entity. */
    static Map<UUID, ScreenIndex.Entry> records() { return published; }

    /** Whether an agent has used the screen lately, so its page stays open even out of sight. */
    static synchronized boolean awake(UUID screen) {
        return awake.contains(screen) || running.getOrDefault(screen, 0) > 0 || lingering.getOrDefault(screen, 0L) > System.currentTimeMillis();
    }

    /** The agent at the station the screen is linked to, or blank. */
    static synchronized String agent(String id) { return agents.getOrDefault(id, ""); }

    /** One of this guest's calls on the screen began. It is awake from now, and known even before the host's next list. */
    static synchronized void begun(ScreenIndex.Entry entry) {
        running.merge(entry.entity(), 1, Integer::sum);
        if (world != null && !entries.containsKey(entry.screen().id())) {
            entries.put(entry.screen().id(), withPage(entry));
            changed();
        }
    }

    static synchronized void ended(ScreenIndex.Entry entry) {
        running.computeIfPresent(entry.entity(), (id, count) -> count > 1 ? count - 1 : null);
        lingering.put(entry.entity(), System.currentTimeMillis() + AWAKE_AFTER_MILLIS);
    }

    /**
     * Changes a screen's page here, by the same rules as ScreenIndex.edit on the host. A new name goes to the host,
     * which checks it: the returned future fails with its screen error. A page that goes idle ends the screen's lease.
     */
    static CompletableFuture<Void> edit(String id, String editor, UnaryOperator<Screen> change) {
        String name;
        boolean closed;
        synchronized (GuestScreens.class) {
            var entry = entries.get(id);
            if (entry == null) throw new ScreenTools.ScreenError("not_found", "The screen was removed.");
            var record = entry.screen().edited(editor, change, viewEdits);
            if (record == null) return CompletableFuture.completedFuture(null);
            name = record.name().equals(entry.screen().name()) ? null : record.name();
            closed = !entry.screen().url().isEmpty() && record.url().isEmpty();
            entries.put(id, entry.with(new Screen(id, entry.screen().name(), record.url(), record.openedBy(), record.revision(), record.editor())));
            changed();
        }
        if (closed) release(id);
        return name == null ? CompletableFuture.completedFuture(null) : rename(id, name);
    }

    /** Asks the host to rename one of this guest's screens. Fails with the host's screen error. */
    static CompletableFuture<Void> rename(String id, String name) {
        var request = new JsonObject();
        request.addProperty("screen", id);
        request.addProperty("name", name);
        return GuestLink.request("screen.rename", request, RENAME_MILLIS).handle((reply, failure) -> {
            if (failure != null) throw new ScreenTools.ScreenError("unavailable", toomanyagents.ui.Players.hostsWorld(true) + " didn't answer, so the screen keeps its name.");
            if (reply instanceof JsonObject answer && answer.get("error") instanceof JsonObject error) throw ScreenTools.failure(error);
            return null;
        });
    }

    /** Ends the screen's lease and use on the host: its page was closed here. */
    static void release(String id) {
        var data = new JsonObject();
        data.addProperty("screen", id);
        GuestLink.publish("screen.release", data);
    }

    /** Archiving an agent closes the built-in pages on this guest's screens linked to its station, as the host does its own. */
    public static void closeStationBuiltins(String stationId) {
        java.util.List<String> ids;
        synchronized (GuestScreens.class) {
            ids = entries.values().stream().map(entry -> entry.screen())
                .filter(page -> stationId.equals(stations.get(page.id())) && !page.url().isEmpty() && Screen.builtin(page.url()))
                .map(Screen::id).toList();
        }
        for (var id : ids) edit(id, "", record -> new Screen(record.id(), record.name(), "", ""));
    }

    /** The entry with the page this guest has for it: the one it shows, else the one saved for it. */
    private static ScreenIndex.Entry withPage(ScreenIndex.Entry entry) {
        String id = entry.screen().id();
        var known = entries.get(id);
        Screen page;
        if (known != null) page = known.screen();
        else if (saved.get(id) instanceof JsonObject row) page = new Screen(id, "", text(row, "url"), text(row, "openedBy"), 1, "");
        else page = Screen.BLANK;
        return entry.with(new Screen(id, entry.screen().name(), page.url(), page.openedBy(), page.revision(), page.editor()));
    }

    /** Saves the pages of this guest's screens here, keeping any saved for screens not in this copy, and publishes the records. */
    private static void changed() {
        var byEntity = new HashMap<UUID, ScreenIndex.Entry>();
        var next = saved.deepCopy();
        broken.forEach(next::remove);
        broken.clear();
        for (var entry : entries.values()) {
            byEntity.put(entry.entity(), entry);
            var page = entry.screen();
            if (page.url().isEmpty()) { next.remove(page.id()); continue; }
            var row = new JsonObject();
            row.addProperty("url", page.url());
            row.addProperty("openedBy", page.openedBy());
            next.add(page.id(), row);
        }
        published = Map.copyOf(byEntity);
        if (file == null || next.equals(saved)) return;
        saved = next;
        var data = new JsonObject();
        data.add("screens", next);
        LocalState.writeLater(file, data);
    }

    private static String text(JsonObject row, String key) {
        return row.get(key) != null && row.get(key).isJsonPrimitive() ? row.get(key).getAsString() : "";
    }
}
