package toomanyagents.screens;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import toomanyagents.stations.StationIndex;
import toomanyagents.stations.Stations;

/**
 * The agents' screen tools on the server thread: which screen a call means among its owner's, whether the agent may use
 * it, and its lease, from the world's screen and station indexes. The call is carried out on the owner's client
 * (ScreenCalls). Nothing here reaches client code.
 */
public final class ScreenTools {
    /** The longest any call takes, below the bridge's own wait. */
    public static final long CALL_SECONDS = 40;
    private static final int LIST_DEFAULT = 20, LIST_LIMIT = 50;

    /** The calling agent, and every agent's thread for naming who sits at each station. body is null when absent. */
    public record Caller(String agentId, String threadId, String name, String projectId, UUID body, Map<String, String> threads) {}

    /** A failure the agent reads as a result, with any details it needs to choose again. */
    static final class ScreenError extends RuntimeException {
        final String code;
        final JsonObject details;

        ScreenError(String code, String message) { this(code, message, new JsonObject()); }

        ScreenError(String code, String message, JsonObject details) {
            super(message, null, false, false);
            this.code = code;
            this.details = details;
        }
    }

    private ScreenTools() {}

    public static void activeThreads(MinecraftServer server, Set<String> threads) { ScreenIndex.get(server).active(threads); }

    /** Server thread: ends early the leases and uses of the threads that match. */
    public static void release(MinecraftServer server, java.util.function.Predicate<String> threads) {
        ScreenIndex.get(server).releaseThreads(server, threads);
    }

    /** A call resolved on the server: the screen it acts on, or what it lists, and how its part in the screen's lease ends. */
    record Resolved(ScreenIndex.Entry entry, Listing listing, Runnable end) {}

    /** screen_list's rows as the server describes them. The client adds what only it knows. */
    record Listing(JsonObject you, List<Listed> rows, int truncated) {
        JsonObject json() {
            var rows = new JsonArray();
            for (var row : this.rows) rows.add(object("entity", row.entity().toString(), "row", row.json()));
            var json = object("you", you, "rows", rows);
            json.addProperty("truncated", truncated);
            return json;
        }
    }

    record Listed(UUID entity, JsonObject json) {}

    /**
     * Server thread: chooses the call's screen among those player placed, then takes the screen's lease and use, so a call
     * that can't go ahead holds nothing. Its owner's client checked the rest of its arguments already (ScreenCalls.check).
     */
    static Resolved resolve(MinecraftServer server, UUID player, Caller caller, String tool, JsonObject args) {
        var index = ScreenIndex.get(server);
        var layout = new Layout(server, player, caller, index);
        if (tool.equals("screen_list")) {
            int limit = limit(args);
            var rows = layout.rows;
            var shown = rows.subList(0, Math.min(rows.size(), limit)).stream().map(row -> new Listed(row.entry.entity(), layout.json(row))).toList();
            return new Resolved(null, new Listing(layout.you(), shown, rows.size() - shown.size()), () -> {});
        }
        var entry = layout.choose(args.get("screen")).entry;
        String id = entry.screen().id();
        switch (tool) {
            case "screen_open" -> { if (args.has("name")) index.requireName(name(args), id); }
            case "screen_cdp", "screen_close", "screen_screenshot" -> {}
            default -> throw invalid("Unknown screen tool " + tool + ".");
        }
        if (tool.equals("screen_screenshot")) {
            var use = index.use(server, id, caller.threadId());
            return new Resolved(entry, null, () -> {
                if (server.isRunning()) server.execute(() -> index.endedUse(server, id, caller.threadId(), use));
            });
        }

        // Page changes need a lease, but no simulated terrain: the saved index owns the screen.
        var lease = index.lease(id);
        if (lease != null && !lease.thread.equals(caller.threadId())) {
            var leased = new JsonObject();
            leased.addProperty("thread", lease.thread);
            leased.addProperty("secondsLeft", lease.secondsLeft());
            leased.addProperty("url", entry.screen().url());
            throw new ScreenError("leased", "Another thread is using screen " + id + ". Wait for its lease to end, or use another screen.",
                object("leased", leased));
        }
        var taken = index.take(server, id, caller.threadId(), caller.name());
        var use = index.use(server, id, caller.threadId());
        return new Resolved(entry, null, () -> {
            if (server.isRunning()) server.execute(() -> {
                index.ended(server, id, taken);
                index.endedUse(server, id, caller.threadId(), use);
            });
        });
    }

    // Where screens are, and who may use them. Server thread.

    private static final class Row {
        final ScreenIndex.Entry entry;
        /** The station the screen is linked to, or null. */
        final StationIndex.Entry station;
        final Double user, you;

        Row(ScreenIndex.Entry entry, StationIndex.Entry station, Double user, Double you) {
            this.entry = entry;
            this.station = station;
            this.user = user;
            this.you = you;
        }

        /** The nearer of the user and the caller, or null when both are elsewhere. */
        Double nearest() { return user == null ? you : you == null ? user : Math.min(user, you); }
    }

    private static final class Layout {
        final Caller caller;
        final ScreenIndex index;
        /** The caller's station, or null. */
        final StationIndex.Entry station;
        /** Screens the caller may use: its station's first, then unlinked ones nearest the user or the caller. */
        final List<Row> rows = new ArrayList<>();
        /** Screens linked to another station. Never listed; naming one fails with no_access. */
        final List<Row> foreign = new ArrayList<>();
        /** Other players' screens. Never listed; naming one fails with no_access. */
        final List<ScreenIndex.Entry> others = new ArrayList<>();
        final MinecraftServer server;

        /** playerId is whose agent calls: only that player's screens are its own. */
        Layout(MinecraftServer server, UUID playerId, Caller caller, ScreenIndex index) {
            this.server = server;
            this.caller = caller;
            this.index = index;
            var linked = linkedStations(server);
            station = caller.agentId().isBlank() ? null : StationIndex.get(server).occupiedBy(caller.agentId());
            var player = playerId == null ? null : server.getPlayerList().getPlayer(playerId);
            Entity body = null;
            if (caller.body() != null) for (var level : server.getAllLevels()) if ((body = level.getEntity(caller.body())) != null) break;
            for (var entry : index.entries()) {
                if (!Stations.owns(server, playerId, entry.owner())) {
                    others.add(entry);
                    continue;
                }
                var center = panel(entry).getCenter();
                var row = new Row(entry, linked.get(entry.screen().id()), distance(player, entry, center), distance(body, entry, center));
                // A linked screen is its station's occupant's alone; a free station's screens are no one's.
                if (row.station == null || row.station == station) rows.add(row);
                else foreign.add(row);
            }
            rows.sort(Comparator.<Row>comparingInt(row -> row.station != null ? 0 : 1)
                .thenComparingDouble(row -> row.nearest() == null ? Double.MAX_VALUE : row.nearest())
                .thenComparing(row -> row.entry.screen().name(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(row -> row.entry.screen().id()));
        }

        /** The screen a call names, or the caller's only station screen when it names none. */
        Row choose(JsonElement argument) {
            if (argument == null || argument.isJsonNull()) {
                if (station == null)
                    throw choose("You have no station, so pass `screen`: a UUID or unique name. screen_list shows the screens you can use.", List.of());
                var mine = rows.stream().filter(row -> row.station != null).toList();
                if (mine.size() == 1) return mine.getFirst();
                throw choose(mine.isEmpty() ? "Your station has no screen. Pass `screen`; screen_list shows the screens you can use."
                    : "Your station has several screens. Pass `screen` to choose one.", mine);
            }
            if (!argument.isJsonPrimitive() || !argument.getAsJsonPrimitive().isString()) throw invalid("screen must be an id or a name.");
            String wanted = argument.getAsString().strip();
            boolean uuid = wanted.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
            String id = uuid ? UUID.fromString(wanted).toString() : null;
            java.util.function.Predicate<Row> named = row -> uuid ? row.entry.screen().id().equals(id) : row.entry.screen().name().equalsIgnoreCase(wanted);
            for (var row : rows) if (named.test(row)) return row;
            for (var row : foreign) {
                if (!named.test(row)) continue;
                var owner = row.station.station();
                throw new ScreenError("no_access", "Screen " + wanted + " is linked to station " + owner.name()
                    + (owner.occupied() ? ", which belongs to another agent." : ", which has no agent yet, so no agent can use it."),
                    object("station", station(row.station, true)));
            }
            for (var other : others) {
                var record = other.screen();
                if (uuid ? record.id().equals(id) : record.name().equalsIgnoreCase(wanted))
                    throw new ScreenError("no_access", "Screen " + wanted + " is " + Stations.ownerName(server, other.owner()) + "'s. Only their agents can use it.");
            }
            throw new ScreenError("not_found", uuid ? "There is no screen " + wanted + "." : "No screen is called \"" + wanted + "\".");
        }

        private ScreenError choose(String message, List<Row> candidates) {
            var list = new JsonArray();
            candidates.stream().limit(LIST_LIMIT).forEach(row -> list.add(json(row)));
            return new ScreenError("choose_screen", message, object("candidates", list));
        }

        JsonObject you() {
            var you = new JsonObject();
            you.add("station", station == null ? JsonNull.INSTANCE : station(station, false));
            you.addProperty("project", caller.projectId());
            return you;
        }

        /** A screen as agents see it. title and available are filled in on the client. */
        JsonObject json(Row row) {
            var record = row.entry.screen();
            var json = object("id", record.id(), "name", record.name(), "url", record.url(), "title", "");
            var viewport = new JsonArray();
            for (int pixels : ScreenEntity.viewport(row.entry.width(), row.entry.height())) viewport.add(pixels);
            json.add("viewport", viewport);
            json.add("station", row.station == null ? JsonNull.INSTANCE : station(row.station, false));
            json.addProperty("yours", row.station != null);
            json.addProperty("openedByYou", !record.openedBy().isBlank() && record.openedBy().equals(caller.threadId()));
            json.addProperty("available", false);
            var lease = index.lease(record.id());
            if (lease == null) json.add("lease", JsonNull.INSTANCE);
            else {
                var held = new JsonObject();
                held.addProperty("thread", lease.thread);
                held.addProperty("secondsLeft", lease.secondsLeft());
                json.add("lease", held);
            }
            var distance = new JsonObject();
            distance.add("user", row.user == null ? JsonNull.INSTANCE : new JsonPrimitive(Math.round(row.user)));
            distance.add("you", row.you == null ? JsonNull.INSTANCE : new JsonPrimitive(Math.round(row.you)));
            json.add("distance", distance);
            return json;
        }

        /** A station by id and name; with its occupant's thread when naming someone else's. */
        private JsonObject station(StationIndex.Entry entry, boolean occupant) {
            var json = object("id", entry.station().id(), "name", entry.station().name());
            if (occupant) {
                String thread = caller.threads().get(entry.station().agentId());
                json.add("thread", thread == null || thread.isBlank() ? JsonNull.INSTANCE : new JsonPrimitive(thread));
            }
            return json;
        }
    }

    /** A screen linked to a station, and who placed it as recorded (Stations.owner). Its page is its owner's alone. */
    public record Link(String screenId, String screenName, String stationId, UUID owner) {}

    /** Server thread: every linked screen, by the same rule the tools use. Unlinked screens are left out. */
    public static List<Link> links(MinecraftServer server) { return linking(server).links; }

    /** Server thread: each linked screen's station, by screen id. */
    static Map<String, StationIndex.Entry> linkedStations(MinecraftServer server) { return linking(server).stations; }

    /** Which station each screen links to, worked out from the stations and screens as they were published. */
    private record Linking(MinecraftServer server, long version, Map<UUID, ScreenIndex.Entry> screens,
                           Map<String, StationIndex.Entry> stations, List<Link> links) {}
    // Server thread: worked out again only when a station or a screen changes.
    private static Linking linking;

    /** The server stopped: the screens keep nothing of it. */
    public static void stopped() {
        linking = null;
        ScreenIndex.stopped();
    }

    private static Linking linking(MinecraftServer server) {
        var stations = StationIndex.get(server);
        var index = ScreenIndex.get(server);
        long version = StationIndex.version();
        var screens = ScreenIndex.visibleRecords(server);
        var known = linking;
        if (known != null && known.server == server && known.version == version && known.screens.equals(screens)) return known;
        var linked = new java.util.HashMap<String, StationIndex.Entry>();
        var links = new ArrayList<Link>();
        for (var entry : index.entries()) {
            var station = linked(server, stations, entry);
            if (station == null) continue;
            linked.put(entry.screen().id(), station);
            links.add(new Link(entry.screen().id(), entry.screen().name(), station.station().id(), entry.owner()));
        }
        linking = new Linking(server, version, screens, Map.copyOf(linked), List.copyOf(links));
        return linking;
    }

    /**
     * Server thread: archiving closes only built-in pages linked to this station, including unloaded panels. Only the
     * host's pages are here; a guest's client closes its own.
     */
    public static void closeStationBuiltins(MinecraftServer server, String stationId) {
        var index = ScreenIndex.get(server);
        var stations = StationIndex.get(server);
        for (var entry : List.copyOf(index.entries())) {
            if (entry.screen().url().isEmpty() || !Screen.builtin(entry.screen().url())) continue;
            var station = linked(server, stations, entry);
            if (station == null || !station.station().id().equals(stationId)) continue;
            index.edit(server, entry.screen().id(), record -> new Screen(record.id(), record.name(), "", ""));
            index.release(server, entry.screen().id());
            index.releaseUse(server, entry.screen().id());
        }
    }

    /** The screen's owner's station whose area holds any part of the panel, nearest its center, ties going to the lower id. */
    static StationIndex.Entry linked(MinecraftServer server, StationIndex stations, ScreenIndex.Entry entry) {
        return linked(server, stations, entry.dimension(), panel(entry), entry.owner());
    }

    static StationIndex.Entry linked(MinecraftServer server, StationIndex stations, String dimension, AABB panel, UUID owner) {
        var center = panel.getCenter();
        StationIndex.Entry linked = null;
        double nearest = Double.MAX_VALUE;
        for (var candidate : stations.entries()) {
            // Another player's station never takes a screen, even one in its area.
            if (!candidate.dimension().equals(dimension) || !Stations.owns(server, Stations.owner(server, owner), stations.owner(candidate.station().id()))) continue;
            var pos = candidate.pos();
            var area = AABB.encapsulatingFullBlocks(candidate.station().min(pos), candidate.station().max(pos));
            if (!area.intersects(panel)) continue;
            double d = Vec3.atCenterOf(pos).distanceTo(center);
            if (d < nearest || d == nearest && candidate.station().id().compareTo(linked.station().id()) < 0) {
                nearest = d;
                linked = candidate;
            }
        }
        return linked;
    }

    /** The screen's panel: the thin slab against its support, as ScreenEntity's bounding box. */
    static AABB panel(ScreenIndex.Entry entry) {
        var facing = Direction.byName(entry.facing());
        if (facing == null) facing = Direction.NORTH;
        var up = Direction.byName(entry.up());
        if (up == null || up.getAxis() == facing.getAxis()) up = facing.getAxis().isHorizontal() ? Direction.UP : Direction.NORTH;
        return ScreenEntity.bounds(entry.pos(), facing, up, entry.width(), entry.height());
    }

    /** How far an entity is from a screen, or null when it's absent or in another dimension. */
    private static Double distance(Entity entity, ScreenIndex.Entry entry, Vec3 center) {
        if (entity == null || !entity.level().dimension().location().toString().equals(entry.dimension())) return null;
        return entity.position().distanceTo(center);
    }

    // Arguments and results, both sides.

    /** Explicit names must be nonblank. Uniqueness is checked on the server before changing the page. */
    static String name(JsonObject args) {
        String name = string(args, "name");
        if (name == null) throw invalid("name must be text.");
        return ScreenIndex.validName(name);
    }

    private static int limit(JsonObject args) {
        var value = args.get("limit");
        if (value == null || value.isJsonNull()) return LIST_DEFAULT;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || value.getAsDouble() != Math.rint(value.getAsDouble())
            || value.getAsDouble() < 1 || value.getAsDouble() > LIST_LIMIT)
            throw invalid("limit must be a whole number from 1 to " + LIST_LIMIT + ".");
        return value.getAsInt();
    }

    static String string(JsonObject args, String key) {
        var value = args.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
    }

    static String text(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }

    /** A screen error as the agent reads it: its code, message and details. Also how a guest's client gets it. */
    static JsonObject describe(ScreenError error) {
        var body = object("code", error.code, "message", error.getMessage());
        error.details.entrySet().forEach(entry -> body.add(entry.getKey(), entry.getValue()));
        return body;
    }

    /** The other side of describe(). */
    static ScreenError failure(JsonObject body) {
        var details = body.deepCopy();
        details.remove("code");
        details.remove("message");
        return new ScreenError(text(body, "code"), text(body, "message"), details);
    }

    static ScreenError invalid(String message) { return new ScreenError("invalid_request", message); }

    static JsonObject object(Object... pairs) {
        var json = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) {
            var value = pairs[i + 1];
            if (value instanceof JsonElement element) json.add((String) pairs[i], element);
            else json.addProperty((String) pairs[i], (String) value);
        }
        return json;
    }
}