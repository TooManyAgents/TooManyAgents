package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * The git repositories BB finds on this computer that aren't projects yet, and importing the ticked ones. Render thread only.
 */
final class ProjectImport {
    record Repo(String path, String name, long activeAt) {}
    // As BB's setup guide does: the few used this week start ticked, or else the latest.
    private static final int TICKED = 5;
    private static final long WEEK_MS = 7 * 86_400_000L;

    private final AgentUiAccess access;
    private final Runnable changed;
    private final Set<String> ticked = new HashSet<>();
    private final Map<String, String> failures = new HashMap<>();
    private final List<String> imported = new ArrayList<>();
    private List<Repo> repos = List.of();
    private boolean busy, lookFailed, done;
    private String note = "";

    /** Starts looking. changed runs when there is something new to show. */
    ProjectImport(AgentUiAccess access, Runnable changed) {
        this.access = access;
        this.changed = changed;
        look();
    }

    List<Repo> repos() { return repos; }
    boolean ticked(Repo repo) { return ticked.contains(repo.path()); }
    void toggle(Repo repo) { if (!busy && !ticked.remove(repo.path())) ticked.add(repo.path()); }
    /** Why this one could not be imported last time; blank when it could, or was not tried. */
    String failure(Repo repo) { return failures.getOrDefault(repo.path(), ""); }
    boolean busy() { return busy; }
    /** Whether every ticked project is in. */
    boolean done() { return done; }
    /** The projects it made. */
    List<String> imported() { return imported; }
    /** Whether looking failed or missed folders and found nothing, so it can be tried again. */
    boolean lookFailed() { return lookFailed; }
    /** What it is doing, or what went wrong; blank while there is only the list to show. */
    String note() { return note; }
    /** What importing does; blank with nothing ticked. */
    String action() { return ticked.isEmpty() ? "" : "Import " + ticked.size() + (ticked.size() == 1 ? " project" : " projects"); }

    void look() {
        if (busy) return;
        lookFailed = false;
        run("Looking for projects… Your computer may ask to allow it.", "look for projects", ProjectScreen.request("discover"), found -> {
            repos = AgentModels.array(found, "repos").asList().stream().map(item -> item.getAsJsonObject())
                .map(row -> new Repo(AgentModels.text(row, "path"), AgentModels.text(row, "name"), AgentModels.number(row, "lastActivityAt"))).toList();
            long week = System.currentTimeMillis() - WEEK_MS;
            var recent = repos.stream().filter(repo -> repo.activeAt() >= week).limit(TICKED).toList();
            for (var repo : recent.isEmpty() ? repos.stream().limit(1).toList() : recent) ticked.add(repo.path());
            if (!repos.isEmpty()) return;
            lookFailed = found.get("incomplete").getAsBoolean();
            note = lookFailed ? "Found nothing, but some folders couldn't be read. Allow access to them in your computer's settings, then try again."
                : "Nothing to import. This finds the ten git repositories used most recently, within 30 days.";
        });
    }

    void add() {
        if (busy || ticked.isEmpty()) return;
        var rows = new JsonArray();
        for (var repo : repos) if (ticked(repo)) rows.add(repo.path());
        var request = ProjectScreen.request("import");
        request.add("repos", rows);
        run("Importing…", "import the projects", request, result -> {
            failures.clear();
            for (var item : AgentModels.array(result, "failed"))
                failures.put(AgentModels.text(item.getAsJsonObject(), "path"), Errors.reasonOr(AgentModels.text(item.getAsJsonObject(), "reason"), "BB could not do that."));
            // Those that failed stay ticked, to try again.
            repos = repos.stream().filter(repo -> !ticked(repo) || failures.containsKey(repo.path())).toList();
            ticked.retainAll(failures.keySet());
            for (var id : AgentModels.array(result, "imported")) {
                imported.add(id.getAsString());
                TooManyAgentsClientSettings.get().useProject(id.getAsString());
            }
            done = failures.isEmpty();
            if (!done) note = "Could not import " + failures.size() + (failures.size() == 1 ? " project." : " projects.");
        });
    }

    private void run(String doing, String action, JsonObject request, Consumer<JsonObject> received) {
        busy = true;
        note = doing;
        access.projectCommand(request).whenComplete((result, failure) -> Minecraft.getInstance().execute(() -> {
            busy = false;
            note = failure == null ? "" : Errors.couldNot(action, failure);
            if (failure == null) received.accept(result);
            else lookFailed = repos.isEmpty();
            changed.run();
        }));
    }
}
