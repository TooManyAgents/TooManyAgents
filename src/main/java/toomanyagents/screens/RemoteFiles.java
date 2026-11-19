package toomanyagents.screens;

import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import net.minecraft.client.Minecraft;
import org.cef.callback.CefQueryCallback;
import toomanyagents.ui.Errors;

/**
 * Files views of folders on BB's other machines. The grant pins a machine and a folder, as a local grant pins a folder;
 * every read goes through the plugin to BB, whose daemon on that machine does the work. Addresses name the machine
 * with ?machine=NAME and are only resolved again when a person or a saved screen opens them.
 */
final class RemoteFiles {
    record Root(String hostId, String machine, String path) {}
    private static final long POLL_SECONDS = 3;
    private static final ScheduledExecutorService POLL = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "screen-remote-files"); thread.setDaemon(true); return thread;
    });
    private static final Gson JSON = new Gson();
    /** The comparison each page last listed, which its file diffs must use. */
    private static final Map<ScreenView.Access, String> mergeBases = new ConcurrentHashMap<>();
    private static long revision;

    private RemoteFiles() {}

    static String machine(String url) {
        try { return FilePages.query(URI.create(url)).getOrDefault("machine", ""); }
        catch (RuntimeException invalid) { return ""; }
    }

    /** A files address on a machine; this computer's addresses carry no machine. */
    static String address(String machine, String path) {
        String address = Builtin.files(Path.of(path));
        return machine.isEmpty() ? address : address + "?machine=" + FilePages.encode(machine);
    }

    private static JsonObject call(String op, JsonObject args) throws IOException {
        try { return TerminalPages.call(op, args, "").get(15, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException(); }
        catch (TimeoutException slow) { throw new Errors.Told("Timed out."); }
        catch (ExecutionException failure) {
            var cause = Errors.cause(failure);
            throw cause instanceof IOException io ? io : new IOException(cause.getMessage(), cause);
        }
    }

    private static JsonObject args(Root root, String path) {
        var args = new JsonObject();
        args.addProperty("hostId", root.hostId());
        args.addProperty("root", root.path());
        if (path != null) args.addProperty("path", path);
        return args;
    }

    /** BB's machines, this computer first. */
    static JsonArray machines() throws IOException {
        var rows = array(call("machines", new JsonObject()), "machines");
        var sorted = new ArrayList<JsonElement>();
        rows.forEach(sorted::add);
        sorted.sort(Comparator.comparing((JsonElement row) -> !flag(row.getAsJsonObject(), "local")));
        var result = new JsonArray();
        sorted.forEach(result::add);
        return result;
    }

    /** The machine a person named, by name or id. */
    static JsonObject named(String machine) throws IOException {
        for (var row : machines()) {
            var item = row.getAsJsonObject();
            if (text(item, "name").equals(machine) || text(item, "id").equals(machine)) return item;
        }
        throw new Errors.Told("No machine named " + machine + ".");
    }

    /**
     * Opens a path on a machine: a folder as itself, a file in its folder. With an environment, the result must lie
     * within it. A blank path opens the machine's home folder.
     */
    static FilePages.Opened grant(String hostId, String path, Map<String, String> query, String fragment, Root environment) throws IOException {
        var args = new JsonObject();
        args.addProperty("hostId", hostId);
        if (!path.isEmpty()) args.addProperty("path", path);
        var opened = call("files.open", args);
        var root = new Root(hostId, text(opened, "machine"), text(opened, "root"));
        if (environment != null && !Path.of(root.path()).normalize().startsWith(Path.of(environment.path()).normalize()))
            throw new ConfinedFiles.OutsideRoot(path);
        String file = text(opened, "file");
        var params = new ArrayList<String>();
        params.add("machine=" + FilePages.encode(root.machine()));
        boolean pick = file.isEmpty() && environment == null && query.containsKey("pick");
        if (pick) params.add("pick");
        if (pick && query.containsKey("hidden")) params.add("hidden");
        String open = file.isEmpty() ? query.getOrDefault("open", "") : file;
        if (!open.isEmpty()) params.add("open=" + FilePages.encode(checked(open)));
        for (String key : new String[] {"mode", "base"}) if (query.containsKey(key)) params.add(key + "=" + FilePages.encode(query.get(key)));
        String url = Builtin.files(Path.of(root.path())) + "?" + String.join("&", params) + (fragment == null ? "" : "#" + fragment);
        return new FilePages.Opened(null, url, root);
    }

    /** A machine's home folder. */
    static String home(String hostId) throws IOException {
        var args = new JsonObject();
        args.addProperty("hostId", hostId);
        return text(call("files.open", args), "root");
    }

    /** A human's address: its machine, resolved by name now. */
    static FilePages.Opened grant(String url) throws IOException {
        var uri = URI.create(url);
        var machine = named(machine(url));
        // This computer's own address, typed with a machine, opens here.
        if (flag(machine, "local")) {
            var query = FilePages.query(uri);
            query.remove("machine");
            var params = new ArrayList<String>();
            query.forEach((key, value) -> params.add(value.isEmpty() ? FilePages.encode(key) : FilePages.encode(key) + "=" + FilePages.encode(value)));
            String local = Builtin.files(FilePages.path(url)) + (params.isEmpty() ? "" : "?" + String.join("&", params));
            return FilePages.grant(uri.getRawFragment() == null ? local : local + "#" + uri.getRawFragment());
        }
        if (!flag(machine, "connected"))
            throw new Errors.Told(text(machine, "name") + " is offline.");
        return grant(text(machine, "id"), FilePages.path(url).toString(), FilePages.query(uri), uri.getRawFragment(), null);
    }

    private static String checked(String path) throws IOException {
        if (path.length() > 4096) throw new IOException("File path or search is too long.");
        if (path.startsWith("/") || path.matches("(^|.*/)\\.\\.(/.*|$)")) throw new IOException("Use a path inside the viewed folder.");
        return path;
    }

    /** One folder's names, for the picker: folders first. */
    static List<FilePicker.Row> list(Root root, String path) throws IOException {
        var rows = new ArrayList<FilePicker.Row>();
        for (var entry : array(call("files.list", args(root, path)), "entries")) {
            var item = entry.getAsJsonObject();
            rows.add(new FilePicker.Row(text(item, "name"), text(item, "kind").equals("directory"), false));
        }
        rows.sort(Comparator.comparing((FilePicker.Row row) -> !row.directory()).thenComparing(FilePicker.Row::name, String.CASE_INSENSITIVE_ORDER));
        return rows;
    }

    /** The viewer's data requests, answered from the pinned machine and folder. */
    static JsonObject data(ScreenView.Access access, URI uri) throws IOException {
        var root = access.remote();
        var params = FilePages.query(uri);
        String path = checked(params.getOrDefault("path", ""));
        String operation = uri.getPath();
        var result = new JsonObject();
        result.addProperty("root", root.path());
        switch (operation) {
            case "/_api/state" -> {
                result.addProperty("home", "");
                result.addProperty("git", git(root));
            }
            case "/_api/tree" -> {
                String query = checked(params.getOrDefault("query", ""));
                var paths = new JsonArray();
                var directories = new JsonArray();
                var found = query.isEmpty() ? null : call("files.search", search(root, query));
                if (found != null && flag(found, "indexed")) {
                    paths = array(found, "paths");
                    directories = array(found, "directories");
                    result.addProperty("partial", flag(found, "partial"));
                } else {
                    // Without a repository index, the tree starts at the folder's own names and loads folders as they open.
                    for (var row : list(root, "")) {
                        if (!query.isEmpty() && !row.name().toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) continue;
                        (row.directory() ? directories : paths).add(row.name());
                    }
                    result.addProperty("partial", false);
                }
                result.add("paths", paths);
                result.add("directories", directories);
                result.add("ignored", new JsonArray());
                result.add("notices", new JsonArray());
            }
            case "/_api/list" -> {
                var entries = new JsonArray();
                for (var row : list(root, path)) {
                    var item = new JsonObject();
                    item.addProperty("name", row.name());
                    item.addProperty("kind", row.directory() ? "directory" : "file");
                    item.addProperty("hidden", false);
                    item.addProperty("ignored", false);
                    entries.add(item);
                }
                result.addProperty("path", path);
                result.add("entries", entries);
                result.addProperty("truncated", false);
            }
            case "/_api/file" -> {
                var file = call("files.read", args(root, path));
                result.addProperty("path", path);
                result.addProperty("deleted", flag(file, "deleted"));
                if (!flag(file, "deleted")) {
                    result.addProperty("size", file.has("size") ? file.get("size").getAsLong() : 0);
                    result.addProperty("tooLarge", flag(file, "tooLarge"));
                    String base64 = text(file, "base64");
                    if (!base64.isEmpty()) {
                        result.addProperty("base64", base64);
                        var image = FileImages.inspect(path, Base64.getDecoder().decode(base64));
                        if (image != null) result.add("image", JSON.toJsonTree(image));
                    }
                }
            }
            case "/_api/changes" -> {
                var args = args(root, null);
                args.addProperty("base", params.getOrDefault("base", "branch"));
                var changes = call("files.changes", args);
                if (!flag(changes, "git")) throw new IOException("Git is unavailable for this folder.");
                mergeBases.put(access, text(changes, "mergeBaseRef"));
                changes.remove("git");
                changes.remove("mergeBaseRef");
                return changes;
            }
            case "/_api/refs" -> {
                result = new JsonObject();
                result.add("names", new JsonArray());
                result.addProperty("partial", false);
            }
            case "/_api/diff" -> {
                var args = args(root, path);
                args.addProperty("base", params.getOrDefault("base", "branch"));
                args.addProperty("mergeBaseRef", mergeBases.getOrDefault(access, ""));
                var diff = call("files.diff", args);
                result.add("old", side(diff.get("old")));
                result.add("new", side(diff.get("new")));
            }
            default -> throw new IOException("Unknown files request.");
        }
        return result;
    }

    private static JsonObject search(Root root, String query) {
        var args = args(root, null);
        args.addProperty("query", query);
        return args;
    }

    /** Whether the folder is in a repository BB knows on that machine, so changes can be shown. */
    private static boolean git(Root root) {
        try {
            var args = args(root, null);
            args.addProperty("base", "uncommitted");
            return flag(call("files.changes", args), "git");
        } catch (IOException unavailable) { return false; }
    }

    private static JsonElement side(JsonElement value) {
        if (value == null || !value.isJsonObject()) return JsonNull.INSTANCE;
        var side = value.getAsJsonObject().deepCopy();
        if (!side.has("tooLarge")) side.addProperty("tooLarge", false);
        return side;
    }

    private static String text(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }

    private static boolean flag(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsBoolean();
    }

    private static JsonArray array(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonArray() ? object.getAsJsonArray(key) : new JsonArray();
    }

    static void cancel(ScreenView.Access access) { if (access != null) mergeBases.remove(access); }

    /** Remote folders can't be watched, so the page refreshes every few seconds while someone can see it. */
    static void watch(ScreenView view, ScreenView.Access access, CefQueryCallback callback) {
        POLL.schedule(() -> Minecraft.getInstance().execute(() -> {
            if (!FilePages.current(view, access)) { fail(callback); return; }
            if (!view.live()) { watch(view, access, callback); return; }
            var change = new JsonObject();
            change.addProperty("revision", ++revision);
            for (String key : new String[] {"content", "structure", "git", "reconcile"}) change.addProperty(key, true);
            change.addProperty("rules", false);
            change.add("paths", new JsonArray());
            try { callback.success(change.toString()); } catch (RuntimeException closed) { /* The page left. */ }
        }), POLL_SECONDS, TimeUnit.SECONDS);
    }

    private static void fail(CefQueryCallback callback) {
        try { callback.failure(1, "The files page changed."); } catch (RuntimeException closed) { /* Already ended. */ }
    }
}
