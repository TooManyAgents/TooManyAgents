package toomanyagents.screens;

import static toomanyagents.screens.ScreenTools.invalid;
import static toomanyagents.screens.ScreenTools.object;
import static toomanyagents.screens.ScreenTools.string;
import static toomanyagents.screens.ScreenTools.text;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import toomanyagents.screens.ScreenTools.Caller;
import toomanyagents.screens.ScreenTools.Listed;
import toomanyagents.screens.ScreenTools.Listing;
import toomanyagents.screens.ScreenTools.Resolved;
import toomanyagents.screens.ScreenTools.ScreenError;
import toomanyagents.ui.Errors;

/**
 * The agents' screen calls, carried out on the client of the screen's owner, where its page lives, once the server has
 * resolved and leased them (ScreenTools). Each settles on a thread of its own, so whoever waits on it never runs on
 * either game thread. Nothing here retries.
 */
public final class ScreenCalls {
    private static final long CLIENT_START_NANOS = 2_000_000_000L, OPEN_SECONDS = 15, CDP_SECONDS = 30;
    private static final int CDP_LIMIT = 64 * 1024, PNG_LIMIT = 5 * 1024 * 1024;

    /** Where calls settle. */
    private static final Executor SETTLE = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "too-many-agents-screens");
        thread.setDaemon(true);
        return thread;
    });

    /** A call resolved on the server, ready to carry out. */
    public static final class Call {
        private final Supplier<CompletableFuture<JsonObject>> work;
        private final Runnable end;
        /** What the call waits for on the page; let go when it ends, so a page that never answers keeps nothing. */
        private final Set<CompletableFuture<?>> waiters;
        private final AtomicBoolean finished = new AtomicBoolean();

        private Call(Supplier<CompletableFuture<JsonObject>> work, Runnable end, Set<CompletableFuture<?>> waiters) {
            this.work = work;
            this.end = end;
            this.waiters = waiters;
        }

        public CompletableFuture<JsonObject> run() { return work.get(); }

        /** Ends the call's waits and its part in its lease, once, however the call ended. Any thread. */
        public void finish() {
            if (!finished.compareAndSet(false, true)) return;
            var ended = new ScreenError("cancelled", "The call ended.");
            for (var waiter : waiters) waiter.completeExceptionally(ended);
            end.run();
        }
    }

    private ScreenCalls() {}

    /**
     * Server thread: a call of the host's own agents, resolved against the screen and station indexes. player is the
     * host's player; live says whether the call may still go ahead, checked again at each later step.
     */
    public static Call begin(MinecraftServer server, UUID player, Caller caller, String tool, JsonObject args, BooleanSupplier live) {
        check(tool, args);
        return call(ScreenTools.resolve(server, player, caller, tool, args), caller, tool, args, live, hostRecords(server, live));
    }

    /** Checks the arguments the server doesn't, before it resolves the call, so a call that can't go ahead holds nothing. */
    public static void check(String tool, JsonObject args) {
        switch (tool) {
            case "screen_open" -> Open.of(args);
            case "screen_cdp" -> Cdp.of(args);
            default -> {}
        }
    }

    /**
     * A guest's call, as the host resolved it (ScreenServer.begin), carried out here on its client, where its pages are.
     * end tells the host the call ended. Any thread.
     */
    public static Call remote(JsonObject resolved, Caller caller, String tool, JsonObject args, BooleanSupplier live, Runnable end) {
        if (resolved.get("error") instanceof JsonObject error) {
            end.run();
            throw ScreenTools.failure(error);
        }
        Resolved call;
        if (resolved.get("listing") instanceof JsonObject listing) {
            var rows = new ArrayList<Listed>();
            for (var row : listing.getAsJsonArray("rows"))
                rows.add(new Listed(UUID.fromString(row.getAsJsonObject().get("entity").getAsString()), row.getAsJsonObject().getAsJsonObject("row")));
            call = new Resolved(null, new Listing(listing.getAsJsonObject("you"), rows, listing.get("truncated").getAsInt()), end);
        } else {
            var entry = ScreenIndex.Entry.of(resolved.getAsJsonObject("entry"));
            GuestScreens.begun(entry);
            call = new Resolved(entry, null, () -> {
                GuestScreens.ended(entry);
                end.run();
            });
        }
        try { return call(call, caller, tool, args, live, guestRecords(live)); }
        catch (RuntimeException failure) {
            call.end().run();
            throw failure;
        }
    }

    /** The call's steps, which run on the client of the screen's owner. records keeps what they change of the screen. */
    private static Call call(Resolved resolved, Caller caller, String tool, JsonObject args, BooleanSupplier live, Records records) {
        Set<CompletableFuture<?>> waiters = ConcurrentHashMap.newKeySet();
        if (resolved.listing() != null) return new Call(list(resolved.listing(), caller, live), resolved.end(), waiters);
        var entry = resolved.entry();
        String id = entry.screen().id();
        Supplier<CompletableFuture<JsonObject>> work = switch (tool) {
            case "screen_open" -> open(entry, caller, Open.of(args), live, waiters, records);
            case "screen_cdp" -> cdp(entry, Cdp.of(args), live, waiters);
            case "screen_close" -> () -> onClient(live, () -> {
                var view = ScreenViews.existing(entry.entity());
                if (view == null) return "";
                ScreenInput.closing(view);
                view.shutDown();
                return view.urlEdit();
            // Idle in the screen's record too, and free for anyone, before the call reports success.
            }).thenCompose(editor -> records.close(id, editor)).thenApply(closed -> result(object("screen", id)));
            // Only a page that is showing can have a drawing, so this wakes nothing.
            case "screen_erase" -> () -> onClient(live, () -> {
                var view = ScreenViews.existing(entry.entity());
                var erased = object("screen", id);
                erased.addProperty("erased", view == null ? 0 : ScreenDrawing.erase(view));
                return result(erased);
            });
            case "screen_screenshot" -> () -> onPage(entry, live, waiters, view -> {
                return wait(waiters, view.nextFrame(), 5, "The screen did not paint a fresh frame.")
                    .thenCompose(ignored -> onClient(live, () -> screenshot(entry, view))).thenCompose(shot -> shot);
            });
            default -> throw invalid("Unknown screen tool " + tool + ".");
        };
        return new Call(work, resolved.end(), waiters);
    }

    /** Where a call keeps what it changes of its screen: the host's index, or a guest's own client and the host. */
    interface Records {
        /** Fails, as a ScreenError, when another screen has the name. */
        CompletableFuture<Void> rename(String id, String name);
        /** A change to the page that editor's view has made already. */
        CompletableFuture<Void> page(String id, String editor, UnaryOperator<Screen> change);
        /** The page was closed: the screen goes idle, and its lease and use end. */
        CompletableFuture<Void> close(String id, String editor);
    }

    /** The host's screens: all in the index, on the server thread. */
    private static Records hostRecords(MinecraftServer server, BooleanSupplier live) {
        var index = ScreenIndex.get(server);
        return new Records() {
            @Override public CompletableFuture<Void> rename(String id, String name) {
                return onServer(server, live, () -> {
                    index.edit(server, id, "", record -> new Screen(record.id(), name, record.url(), record.openedBy()));
                    return null;
                });
            }

            @Override public CompletableFuture<Void> page(String id, String editor, UnaryOperator<Screen> change) {
                return onServer(server, live, () -> {
                    index.edit(server, id, editor, change);
                    return null;
                });
            }

            @Override public CompletableFuture<Void> close(String id, String editor) {
                return onServer(server, live, () -> {
                    index.close(server, id, editor);
                    return null;
                });
            }
        };
    }

    /** A guest's screens: the page kept here, the name, lease and use on the host. */
    private static Records guestRecords(BooleanSupplier live) {
        return new Records() {
            @Override public CompletableFuture<Void> rename(String id, String name) {
                return onClient(live, () -> GuestScreens.rename(id, name)).thenCompose(renamed -> renamed);
            }

            @Override public CompletableFuture<Void> page(String id, String editor, UnaryOperator<Screen> change) {
                return onClient(live, () -> {
                    GuestScreens.edit(id, editor, change);
                    return null;
                });
            }

            @Override public CompletableFuture<Void> close(String id, String editor) {
                return onClient(live, () -> {
                    GuestScreens.edit(id, editor, record -> new Screen(record.id(), record.name(), "", ""));
                    GuestScreens.release(id);
                    return null;
                });
            }
        };
    }

    /** Runs a call once resolved, bounded overall. Once its result is in, ended runs, then the call's waits and lease end. */
    public static CompletableFuture<JsonObject> run(CompletableFuture<Call> resolved, Runnable ended) {
        var run = resolved.thenCompose(Call::run).orTimeout(ScreenTools.CALL_SECONDS, TimeUnit.SECONDS);
        resolved.thenAccept(call -> run.whenComplete((done, failure) -> {
            ended.run();
            call.finish();
        }));
        return run;
    }

    /** Turns a finished call into the tool's result, on the settling thread. A ScreenError becomes an error result. */
    public static CompletableFuture<JsonObject> settle(CompletableFuture<JsonObject> call) {
        return call.handleAsync((value, failure) -> {
            if (failure == null) return value;
            var cause = failure;
            while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof ScreenError error) return error(error);
            if (cause instanceof TimeoutException) return error(new ScreenError("timeout",
                "The call didn't finish in " + ScreenTools.CALL_SECONDS + "s. The outcome is unknown; check the screen before acting again."));
            if (cause instanceof IllegalStateException && cause.getMessage() != null) {
                var lifecycle = lifecycle(cause.getMessage());
                if (lifecycle != null) return error(lifecycle);
            }
            throw cause instanceof RuntimeException runtime ? runtime : new CompletionException(cause);
        }, SETTLE);
    }

    /** The game's own reasons a call stopped, as screen errors. Anything else stays a failure. */
    private static ScreenError lifecycle(String reason) {
        var details = object("reason", reason);
        return switch (reason) {
            case "game_paused" -> new ScreenError("paused",
                "The game is paused, so its screens are frozen. Nothing ran; try again once the user unpauses.", details);
            case "expired_before_execution" -> new ScreenError("timeout",
                "Minecraft didn't get to the call in time. Part of it may have run; check the screen before acting again.", details);
            case "world_session_changed", "world_closed", "minecraft_closed", "bb_changed", "bb_disconnected" ->
                new ScreenError("unavailable", "Minecraft isn't running this world right now.", details);
            case "conversation_unavailable", "thread_not_active", "thread_archived", "agent_archived", "agent_restored", "agent_removed", "interrupted" ->
                new ScreenError("unavailable", "This thread is no longer an active agent conversation.", details);
            case "tool_cancelled", "turn_closed", "character_lost", "character_removed", "mob_changed", "character_dimension_changed", "character_reloaded", "character_unloaded" ->
                new ScreenError("unavailable", "The call was cancelled. Part of it may have run; check the screen before acting again.", details);
            default -> null;
        };
    }

    // The tools.

    /** The server described the screens; their pages, titles and whether they can show are known only on the owner's client. */
    private static Supplier<CompletableFuture<JsonObject>> list(Listing listing, Caller caller, BooleanSupplier live) {
        return () -> onClient(live, () -> {
            var records = ScreenViews.records();
            var screens = new JsonArray();
            for (var row : listing.rows()) {
                var json = row.json().deepCopy();
                var record = records.get(row.entity());
                var page = record == null ? Screen.BLANK : record.screen();
                json.addProperty("url", page.url());
                json.addProperty("openedByYou", !page.openedBy().isBlank() && page.openedBy().equals(caller.threadId()));
                var view = ScreenViews.existing(row.entity());
                json.addProperty("title", view != null && !view.url.isBlank() ? view.title : "");
                json.addProperty("awake", view != null && view.awake());
                drawn(json, view);
                screens.add(json);
            }
            var result = new JsonObject();
            result.add("you", listing.you());
            result.add("screens", screens);
            result.addProperty("truncated", listing.truncated());
            return result(result);
        });
    }

    private static CompletableFuture<JsonObject> onPage(ScreenIndex.Entry entry, BooleanSupplier live,
            Set<CompletableFuture<?>> waiters, Function<ScreenView, CompletableFuture<JsonObject>> work) {
        return onClient(live, () -> {
            var view = view(entry);
            return wait(waiters, view.readyPage(), OPEN_SECONDS, "The screen did not wake in time.")
                .thenCompose(ignored -> onClient(live, () -> work.apply(view))).thenCompose(answer -> answer);
        }).thenCompose(answer -> answer);
    }

    /** screen_open's arguments, checked. web is the address of a web page or terminal; files locations are made later. */
    private record Open(String kind, String target, String base, String web, String name) {
        static Open of(JsonObject args) {
            String kind = string(args, "kind"), target = string(args, "target");
            if (kind == null || target == null) throw invalid("screen_open needs kind and target.");
            String base = args.has("base") ? string(args, "base") : null;
            if (args.has("base") && (!kind.equals("changes") || base == null || base.isBlank() || base.length() > 1024
                || base.chars().anyMatch(Character::isISOControl)))
                throw invalid("base must be a nonblank Git ref of at most 1024 characters, for kind changes.");
            if (!Set.of("url", "file", "page", "changes", "terminal").contains(kind)) throw invalid("kind must be url, file, page, changes or terminal.");
            if (kind.equals("page")) target = pageTarget(target);
            String web = kind.equals("url") ? webAddress(target.strip()) : kind.equals("terminal") ? TerminalPages.address(target) : null;
            return new Open(kind, target, base, web, args.has("name") ? ScreenTools.name(args) : null);
        }
    }

    private static Supplier<CompletableFuture<JsonObject>> open(ScreenIndex.Entry entry, Caller caller, Open args,
                                                                BooleanSupplier live, Set<CompletableFuture<?>> waiters, Records records) {
        String kind = args.kind(), web = args.web(), name = args.name();
        String id = entry.screen().id(), thread = caller.threadId();
        // Files are granted inside the agent's environment before the screen changes, so a refusal leaves it as it was.
        return () -> (kind.equals("terminal") ? terminalAccess(web, thread, waiters)
                : files(thread, web == null ? environment -> fileAddress(args.target(), environment, kind.equals("changes"), args.base()) : null, waiters)
                    .thenApply(files -> kind.equals("page") ? page(files) : files))
            // Reserve the name before navigating, so a conflicting rename cannot change the page.
            .thenCompose(files -> name == null ? CompletableFuture.completedFuture(files) : records.rename(id, name).thenApply(renamed -> files))
            .thenCompose(files -> onClient(live, () -> {
                var view = view(entry);
                if (Chromium.retryable())
                    throw new ScreenError("unavailable", "The browser that screens need could not be downloaded. The player can try again in the mod's Screens settings, or by clicking a screen showing an address.");
                if (Chromium.phase() == Chromium.Phase.FAILED) throw new ScreenError("unavailable", "The browser failed to start.");
                Chromium.start();
                if (Chromium.phase() == Chromium.Phase.UPDATE_MOD)
                    throw new ScreenError("unavailable", Chromium.progress());
                if (Chromium.phase() == Chromium.Phase.WAITING)
                    throw new ScreenError("unavailable", "The player hasn't downloaded the browser screens need. They can download it in the mod's Screens settings, or by clicking a screen showing an address.");
                if (Chromium.installing())
                    throw new ScreenError("unavailable", "The browser screens need is still downloading (" + Chromium.progress() + "). Try again in a minute.");
                // A screen showing the native picker has no browser yet; replacing it needs one.
                if (view.browser == null && !ScreenViews.canOpen())
                    throw new ScreenError("resource_limit", "All screen browsers are in use. Release a screen before opening another.");
                String destination = files == null ? web : files.url();
                var loaded = wait(waiters, view.open(destination, thread, files), OPEN_SECONDS,
                    "The page didn't finish loading in " + OPEN_SECONDS + "s. It may still load; check the screen before acting again.");
                return new Opened(view, view.generation, destination, view.urlEdit(), loaded);
            })).thenCompose(opened -> records.page(id, opened.editor, record -> new Screen(record.id(), record.name(), opened.url, thread))
                .thenApply(saved -> opened))
            .thenCompose(opened -> opened.loaded.thenCompose(ignored -> onClient(live, () -> result(page(opened.view, opened.generation, id)))));
    }

    private record Opened(ScreenView view, long generation, String url, String editor, CompletableFuture<Void> loaded) {}

    private static CompletableFuture<FilePages.Opened> terminalAccess(String target, String owner, Set<CompletableFuture<?>> waiters) {
        var granted = TerminalPages.authorize(target, owner);
        if (granted == null) throw new ScreenError("unavailable", Errors.NOT_CONNECTED);
        var checked = granted.handle((session, failure) -> {
            if (failure != null) throw new ScreenError("no_access", reason(failure));
            return session;
        });
        return wait(waiters, checked, OPEN_SECONDS, "Checking terminal access timed out.").thenApply(session -> null);
    }

    private static CompletableFuture<FilePages.Opened> files(String thread, Function<Path, String> address, Set<CompletableFuture<?>> waiters) {
        if (address == null) return CompletableFuture.completedFuture(null);
        var granted = agentFiles(thread, address);
        if (granted == null) throw new ScreenError("unavailable", Errors.NOT_CONNECTED);
        return wait(waiters, granted, OPEN_SECONDS, "Opening the files didn't finish in " + OPEN_SECONDS + "s.");
    }

    /**
     * Asks the game's agent service for an agent thread's environment folder and extra folders, {path, folders, hostId,
     * machine} with hostId blank on this computer; null until it can answer.
     */
    private static volatile Function<String, CompletableFuture<JsonObject>> environments = thread -> null;

    public static void environments(Function<String, CompletableFuture<JsonObject>> resolver) { environments = resolver; }

    private static volatile Function<String, CompletableFuture<JsonObject>> screenFolders = screen -> null;
    public static void screenFolders(Function<String, CompletableFuture<JsonObject>> resolver) { screenFolders = resolver; }

    /** A folder on this computer, or on the machine hostId names. */
    record Folder(Path path, String hostId, String machine) {}

    /** Start in the workstation agent's environment, its empty station's project, or home, on that machine. */
    static CompletableFuture<Folder> startFolder(String screen) {
        var home = new Folder(Path.of(System.getProperty("user.home")), "", "");
        var request = screenFolders.apply(screen);
        if (request == null) return CompletableFuture.completedFuture(home);
        return request.handle((folder, failure) -> {
            if (failure != null || folder == null) return home;
            try {
                var path = Path.of(text(folder, "path"));
                return path.isAbsolute() ? new Folder(path, text(folder, "hostId"), text(folder, "machine")) : home;
            } catch (RuntimeException invalid) { return home; }
        }).completeOnTimeout(home, 5, TimeUnit.SECONDS);
    }

    @FunctionalInterface
    public interface TerminalRpc {
        CompletableFuture<JsonObject> call(String op, JsonObject args, String owner);
    }
    static volatile TerminalRpc terminalRpc = (op, args, owner) -> CompletableFuture.failedFuture(new Errors.Told(Errors.NOT_CONNECTED));
    /** Whether BB is connected, so other machines' screens can be restored. */
    static volatile BooleanSupplier bbConnected = () -> false;
    public static void terminals(TerminalRpc rpc, BooleanSupplier connected) { terminalRpc = rpc; bbConnected = connected; }

    /**
     * Grants an agent's files location inside its environment folder or one of its extra folders, freshly reported by its
     * plugin. address builds the location from the environment folder, which relative paths resolve against. Null until
     * the agent service can answer.
     */
    static CompletableFuture<FilePages.Opened> agentFiles(String thread, Function<Path, String> address) {
        var folder = environments.apply(thread);
        if (folder == null) return null;
        return folder.handle((environment, failure) -> {
            if (failure != null || environment == null || text(environment, "path").isBlank())
                throw new ScreenError("no_environment", failure == null ? "This thread has no environment folder." : reason(failure));
            return environment;
        }).thenCompose(environment -> {
            String path = text(environment, "path"), hostId = text(environment, "hostId"), machine = text(environment, "machine");
            var folders = new ArrayList<String>(List.of(path));
            if (environment.has("folders")) for (var extra : environment.getAsJsonArray("folders")) folders.add(extra.getAsString());
            String url = address.apply(Path.of(path));
            return FilePages.submit(() -> hostId.isEmpty() ? agentGrant(url, folders) : remoteGrant(url, hostId, machine, folders));
        }).handle((opened, failure) -> {
            if (failure == null) return opened;
            var cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
            throw cause instanceof ScreenError error ? error : new ScreenError("unavailable", reason(cause));
        });
    }

    /** Grants the location in the first of the agent's folders that holds it; the first is its environment folder. */
    private static FilePages.Opened agentGrant(String url, List<String> folders) throws IOException {
        var unavailable = new ArrayList<String>();
        for (String folder : folders) {
            ConfinedFiles.Root root;
            try {
                // Its ancestors may be aliases, such as /tmp, but the folder itself must be real, not a link elsewhere.
                Path lexical = Path.of(folder).normalize(), parent = lexical.getParent();
                root = parent == null ? ConfinedFiles.grantExact(lexical)
                    : ConfinedFiles.grantExact(Path.of(ConfinedFiles.grant(parent).path()).resolve(lexical.getFileName()));
            } catch (IOException | RuntimeException missing) {
                if (folder.equals(folders.getFirst())) throw new ScreenError("no_environment", "Your environment folder " + folder + " isn't available.");
                unavailable.add(folder);
                continue;
            }
            try { return FilePages.grant(url, root); }
            catch (ConfinedFiles.OutsideRoot outside) { continue; }
            catch (java.nio.file.NoSuchFileException missing) {
                throw new ScreenError("not_found", "Nothing exists at " + FilePages.path(url) + ".");
            } catch (IOException failure) {
                throw new ScreenError("unavailable", failure.getMessage() == null ? "Could not open this location." : failure.getMessage());
            }
        }
        throw outside(folders, unavailable, "");
    }

    /** An agent on another machine sees files there, confined to its folders by path. */
    private static FilePages.Opened remoteGrant(String url, String hostId, String machine, List<String> folders) throws IOException {
        var uri = URI.create(url);
        try { return RemoteFiles.grant(hostId, FilePages.path(url).toString(), FilePages.query(uri), uri.getRawFragment(), folders); }
        catch (ConfinedFiles.OutsideRoot outside) { throw outside(folders, List.of(), machine); }
        catch (IOException failure) {
            throw new ScreenError("unavailable", failure.getMessage() == null ? "Could not open this location." : failure.getMessage());
        }
    }

    /** Names the agent's folders, on machine when it isn't this computer, and any that couldn't be opened. */
    private static ScreenError outside(List<String> folders, List<String> unavailable, String machine) {
        var extra = folders.subList(1, folders.size());
        return new ScreenError("outside_environment", "That location is outside your environment folder " + folders.getFirst()
            + (extra.isEmpty() ? "" : " and your extra folders " + String.join(", ", extra))
            + (machine.isEmpty() ? "" : " on " + machine) + "."
            + (unavailable.isEmpty() ? "" : unavailable.size() == 1 ? " Your extra folder " + unavailable.getFirst() + " isn't available."
                : " Your extra folders " + String.join(", ", unavailable) + " aren't available."));
    }

    private static String reason(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    /** screen_cdp's arguments, checked: the method and its parameters as JSON text. */
    private record Cdp(String method, String parameters) {
        static Cdp of(JsonObject args) {
            String method = string(args, "method");
            if (method == null || method.isBlank()) throw invalid("screen_cdp needs a method, e.g. Runtime.evaluate.");
            var params = args.get("params");
            if (params != null && !params.isJsonNull() && !params.isJsonObject()) throw invalid("params must be an object.");
            return new Cdp(method, params == null || params.isJsonNull() ? "{}" : params.toString());
        }
    }

    private static Supplier<CompletableFuture<JsonObject>> cdp(ScreenIndex.Entry entry, Cdp args, BooleanSupplier live, Set<CompletableFuture<?>> waiters) {
        String method = args.method(), parameters = args.parameters();
        String id = entry.screen().id();
        return () -> onPage(entry, live, waiters, view -> {
            long generation = view.generation;
            return wait(waiters, view.devTools(method, parameters), CDP_SECONDS,
                    "DevTools didn't answer in " + CDP_SECONDS + "s. The outcome is unknown; check the page before acting again.")
                .handle((text, failure) -> {
                    if (failure != null) {
                        var cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
                        if (cause instanceof ScreenError error) throw error;
                        throw new ScreenError("cdp_error", String.valueOf(cause.getMessage()));
                    }
                    // Measured by length first: a large answer isn't copied only to be refused.
                    if (text.length() > CDP_LIMIT || text.getBytes(StandardCharsets.UTF_8).length > CDP_LIMIT)
                        throw new ScreenError("too_large", "The result is over " + CDP_LIMIT / 1024 + " KB."
                            + (method.equals("Page.captureScreenshot") ? " Use screen_screenshot for images." : " Ask for less, e.g. return only the fields you need."));
                    return text.isEmpty() ? (JsonElement) new JsonObject() : JsonParser.parseString(text);
                })
                .thenCompose(value -> onClient(live, () -> {
                    var result = page(view, generation, id);
                    result.add("result", value);
                    return result(result);
                }));
        });
    }

    /** The frame already painted for the page, at its exact size. */
    private static CompletableFuture<JsonObject> screenshot(ScreenIndex.Entry entry, ScreenView view) {
        String id = entry.screen().id();
        if (!view.awake()) throw idle(id);
        if (!view.painted()) throw new ScreenError("unavailable", "Screen " + id + " hasn't painted its page yet.");
        var frame = view.frame();
        var metadata = page(view, view.generation, id);
        metadata.addProperty("capturedAtMs", System.currentTimeMillis());
        return frame.thenApplyAsync(image -> {
            byte[] png;
            //? if >=26.3 {
            var bytes = new java.io.ByteArrayOutputStream();
            try (image; var channel = java.nio.channels.Channels.newChannel(bytes)) {
                if (!image.writeToChannel(channel)) throw new IOException("Could not write the screenshot as a PNG.");
            } catch (IOException e) { throw new UncheckedIOException(e); }
            png = bytes.toByteArray();
            //?} else
            //try (image) { png = image.asByteArray(); } catch (IOException e) { throw new UncheckedIOException(e); }
            if (png.length > PNG_LIMIT) throw new ScreenError("too_large", "The screenshot is over " + PNG_LIMIT / (1024 * 1024) + " MB as a PNG.");
            var content = new JsonArray();
            content.add(object("type", "text", "text", metadata.toString()));
            var picture = object("type", "image", "mimeType", "image/png");
            picture.addProperty("data", Base64.getEncoder().encodeToString(png));
            content.add(picture);
            var result = new JsonObject();
            result.add("content", content);
            return result;
        }, SETTLE);
    }

    // On the client. Render thread.

    /**
     * Runs a step on the client if it starts soon and the call is still live. It runs as a task of its own: a step
     * that follows a DevTools answer or a painted frame would otherwise run inside Chromium's callback on macOS.
     */
    private static <T> CompletableFuture<T> onClient(BooleanSupplier live, Supplier<T> work) {
        var result = new CompletableFuture<T>();
        long deadline = System.nanoTime() + CLIENT_START_NANOS;
        Minecraft.getInstance().schedule(() -> step(result, deadline, live, work));
        return result;
    }

    /** Runs a step on the server, on the same terms. The server keeps taking these while the game is paused. */
    private static <T> CompletableFuture<T> onServer(MinecraftServer server, BooleanSupplier live, Supplier<T> work) {
        var result = new CompletableFuture<T>();
        long deadline = System.nanoTime() + CLIENT_START_NANOS;
        try {
            server.execute(() -> step(result, deadline, live, work));
        } catch (RuntimeException failure) {
            result.completeExceptionally(failure);
        }
        return result;
    }

    private static <T> void step(CompletableFuture<T> result, long deadline, BooleanSupplier live, Supplier<T> work) {
        try {
            if (System.nanoTime() > deadline) throw new IllegalStateException("expired_before_execution");
            if (!live.getAsBoolean()) throw new IllegalStateException("world_session_changed");
            result.complete(work.get());
        } catch (RuntimeException failure) {
            result.completeExceptionally(failure);
        }
    }

    /** The screen's view on its owner's client, which must be able to show pages. */
    private static ScreenView view(ScreenIndex.Entry entry) {
        var mc = Minecraft.getInstance();
        String id = entry.screen().id();
        if (mc.level == null) throw notLoaded(id);
        return ScreenViews.view(entry);
    }

    /** The page a call acted on, unless another page has replaced it since. */
    private static JsonObject page(ScreenView view, long generation, String id) {
        if (view.generation != generation) throw new ScreenError("unavailable", "Screen " + id + "'s page changed before the call finished.");
        var result = drawn(object("screen", id, "url", view.url, "title", view.title), view);
        // Files the page saved since an agent last heard: where each went, or why it didn't.
        if (!view.downloads.isEmpty()) {
            var downloads = new JsonArray();
            view.downloads.forEach(downloads::add);
            view.downloads.clear();
            result.add("downloads", downloads);
        }
        return result;
    }

    /** Adds the player's drawing on the view's page, when it has one, so an agent using the screen learns of it. */
    private static JsonObject drawn(JsonObject json, ScreenView view) {
        var drawing = view == null ? null : ScreenDrawing.json(view);
        if (drawing != null) json.add("drawing", drawing);
        return json;
    }

    /**
     * Gives up waiting on the page after this long. The page's own work isn't undone, only no longer awaited. A page
     * frozen by a pause that began meanwhile answers nothing until the game resumes.
     */
    private static <T> CompletableFuture<T> wait(Set<CompletableFuture<?>> waiters, CompletableFuture<T> waiter, long seconds, String message) {
        waiters.add(waiter);
        CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS).execute(() -> waiter.completeExceptionally(Minecraft.getInstance().isPaused()
            ? new ScreenError("paused", "The game was paused while this ran, so the page is frozen. The outcome is unknown; check the screen once the user unpauses, before acting again.")
            : new ScreenError("timeout", message)));
        return waiter;
    }

    // Arguments.

    /** A page is an .html or .htm file in the environment, given as a path or its tma://page address. */
    private static String pageTarget(String target) {
        String path = target.strip();
        if (HtmlPages.location(path)) path = FilePages.path(path).toString();
        else if (path.matches("(?i)^[a-z][a-z0-9+.-]*:.*") && !path.matches("(?i)^[a-z]:[\\\\/].*"))
            throw invalid("target must be a path to an .html or .htm file. Use kind url for a web address.");
        if (!path.matches("(?i).+\\.html?")) throw invalid("kind page shows .html and .htm files. Use kind file to view other files.");
        return path;
    }

    private static FilePages.Opened page(FilePages.Opened files) {
        try { return HtmlPages.page(files); }
        catch (IOException failure) { throw new ScreenError("invalid_request", failure.getMessage()); }
    }

    private static String webAddress(String target) {
        try {
            var uri = new URI(target);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            if ((scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null || target.equals("about:blank")) return target;
        } catch (Exception ignored) {}
        throw invalid("target must be an http or https URL. Use kind file for a file.");
    }

    private static String fileAddress(String target, Path environment, boolean changes, String baseOverride) {
        // Only explicit URLs carry query/fragment syntax. Raw filenames keep literal ? and #.
        boolean location = target.matches("(?i)^[a-z][a-z0-9+.-]*:.*") && !target.matches("(?i)^[a-z]:[\\\\/].*");
        Path path;
        var params = new java.util.LinkedHashMap<String, String>();
        String fragment = "";
        try {
            if (location) {
                var uri = new URI(target);
                if (!"tma".equalsIgnoreCase(uri.getScheme()) || !"files".equalsIgnoreCase(uri.getRawAuthority())
                    || uri.getPath() == null || !uri.getPath().startsWith("/") || uri.getPath().startsWith("//"))
                    throw invalid("Use a tma://files location with an absolute root, without a username or port.");
                path = FilePages.path(target);
                var query = FilePages.query(uri);
                if (!Set.of("open", "mode", "base").containsAll(query.keySet()))
                    throw invalid("Files locations accept only open, mode and base; agents cannot open the picker.");
                String open = query.get("open");
                if (open != null && !open.isEmpty()) {
                    var selected = Path.of(open);
                    if (open.length() > 4096 || selected.isAbsolute() || open.startsWith("\\") || open.matches("(?i)^[a-z]:.*")
                        || open.chars().anyMatch(Character::isISOControl)) throw invalid("open must be a relative file path inside the root.");
                    for (var part : selected) if (part.toString().equals("..")) throw invalid("open must stay inside the root.");
                    params.put("open", selected.normalize().toString().replace(java.io.File.separatorChar, '/'));
                }
                String mode = query.get("mode");
                if (mode != null) {
                    if (!Set.of("files", "changes").contains(mode)) throw invalid("mode must be files or changes.");
                    params.put("mode", mode);
                }
                String base = query.get("base");
                if (base != null) {
                    if (base.isBlank() || base.length() > 1024 || base.chars().anyMatch(Character::isISOControl))
                        throw invalid("base must be a nonblank Git ref of at most 1024 characters.");
                    params.put("base", base);
                }
                if (uri.getFragment() != null && !uri.getFragment().isEmpty()) {
                    var lines = java.util.regex.Pattern.compile("L([0-9]{1,7})(?:-L?([0-9]{1,7}))?").matcher(uri.getFragment());
                    if (!lines.matches()) throw invalid("Use a line fragment such as #L20 or #L20-L40.");
                    int start = Integer.parseInt(lines.group(1));
                    int end = lines.group(2) == null ? start : Integer.parseInt(lines.group(2));
                    if (start < 1 || end < start || end > 2_097_153) throw invalid("The line range is outside the preview limit.");
                    fragment = "#L" + start + (end == start ? "" : "-L" + end);
                }
            } else path = environment.resolve(target);
        } catch (ScreenError error) { throw error; }
        catch (Exception error) { throw invalid("target isn't a valid file path or tma://files location."); }
        // Checked as text only: the server thread doesn't wait on the filesystem or grant access.
        if (!path.isAbsolute()) throw invalid("Use an absolute file path.");
        String address = Builtin.files(path.normalize());
        String root = URI.create(address).getPath();
        if (root.equals("/_app") || root.startsWith("/_app/") || root.equals("/_api") || root.startsWith("/_api/"))
            throw invalid("Internal files resources are not screen locations.");
        if (changes) params.put("mode", "changes");
        if (baseOverride != null) params.put("base", baseOverride);
        var query = new ArrayList<String>();
        params.forEach((key, value) -> query.add(key + "=" + FilePages.encode(value)));
        return address + (query.isEmpty() ? "" : "?" + String.join("&", query)) + fragment;
    }

    /** DevTools domains that act within the page. The rest reach the browser, other pages or the computer's files. */
    private static final Set<String> CDP_DOMAINS = Set.of("Accessibility", "Animation", "Audits", "CSS", "CacheStorage", "Console", "DOM",
        "DOMDebugger", "DOMSnapshot", "DOMStorage", "Debugger", "DeviceOrientation", "Emulation", "EventBreakpoints", "Fetch", "HeapProfiler",
        "IO", "IndexedDB", "Input", "Inspector", "LayerTree", "Log", "Media", "Network", "Overlay", "Page", "Performance",
        "PerformanceTimeline", "Profiler", "Runtime", "Schema", "Storage", "WebAudio");
    /**
     * Methods in those domains that read or write local files, close the browser out from under the screen, or change
     * what freezing a paused game's page depends on.
     */
    private static final Set<String> CDP_REFUSED = Set.of("DOM.setFileInputFiles", "Page.handleFileChooser", "Page.setDownloadBehavior",
        "Page.close", "Network.loadNetworkResource", "Page.setWebLifecycleState", "Emulation.setFocusEmulationEnabled");

    /**
     * Methods that read or change cookies, storage or cache for every site at once. Screens share the player's sign-ins,
     * so an agent reaches only those of the site its page is on.
     */
    private static final Set<String> CDP_EVERY_SITE = Set.of("Network.getAllCookies", "Page.getCookies", "Page.deleteCookie", "Network.clearBrowserCookies",
        "Network.clearBrowserCache", "Network.setCookieControls", "Storage.getCookies", "Storage.setCookies", "Storage.clearCookies",
        "Storage.runBounceTrackingMitigations", "Storage.getTrustTokens", "Storage.getRelatedWebsiteSets",
        "Storage.sendPendingAttributionReports", "Storage.setAttributionReportingLocalTestingMode", "Storage.setProtectedAudienceKAnonymity");
    /** Domains whose methods name the site whose data they reach. */
    private static final Set<String> CDP_SITE_DATA = Set.of("Storage", "IndexedDB", "CacheStorage", "DOMStorage");

    /**
     * The parameters to send, checked on the client after view_only, so a built-in page always answers view_only.
     * page is the address the page is on now.
     */
    static JsonElement checked(String method, JsonElement params, double deviceScale, String page) {
        int dot = method.indexOf('.');
        boolean files = method.equals("Input.dispatchDragEvent") && params != null && params.isJsonObject()
            && params.getAsJsonObject().get("data") instanceof JsonObject data && data.get("files") instanceof JsonArray list && !list.isEmpty();
        if (dot < 0 || !CDP_DOMAINS.contains(method.substring(0, dot)) || CDP_REFUSED.contains(method) || files)
            throw new ScreenError("refused", method + " isn't available on screens: it reaches beyond the page.");
        if (CDP_EVERY_SITE.contains(method))
            throw new ScreenError("refused", method + " reaches every site's data. Screens reach only the page's own site"
                + (method.endsWith(".getAllCookies") || method.equals("Page.getCookies") ? ": use Network.getCookies." : "."));
        if (!(params instanceof JsonObject object)) return params;
        refuseOversized(method, object, deviceScale);
        return ownSite(method, object, page);
    }

    /** Keeps a call that reaches cookies or site data to the page's own site, asking for the page's cookies where none are named. */
    private static JsonObject ownSite(String method, JsonObject params, String page) {
        String site = site(page);
        switch (method) {
            case "Network.getCookies" -> {
                if (!(params.get("urls") instanceof JsonArray urls) || urls.isEmpty()) {
                    var scoped = params.deepCopy();
                    var own = new JsonArray();
                    own.add(page);
                    scoped.add("urls", own);
                    return scoped;
                }
                for (var url : urls) sameSite(method, site, url.isJsonPrimitive() ? site(url.getAsString()) : null);
            }
            case "Network.setCookie", "Network.deleteCookies" -> {
                var scoped = params.deepCopy();
                cookie(method, site, scoped, page);
                return scoped;
            }
            case "Network.setCookies" -> {
                var scoped = params.deepCopy();
                if (scoped.get("cookies") instanceof JsonArray cookies)
                    for (var cookie : cookies) if (cookie instanceof JsonObject each) cookie(method, site, each, page);
                return scoped;
            }
            default -> {
                if (CDP_SITE_DATA.contains(method.substring(0, method.indexOf('.')))) siteData(method, site, params);
            }
        }
        return params;
    }

    /** A cookie names its site by url or domain; one naming neither is the page's. */
    private static void cookie(String method, String site, JsonObject cookie, String page) {
        boolean named = false;
        if (cookie.get("url") instanceof JsonPrimitive url) { sameSite(method, site, site(url.getAsString())); named = true; }
        if (cookie.get("domain") instanceof JsonPrimitive domain) { sameSite(method, site, host(domain.getAsString())); named = true; }
        if (!named) cookie.addProperty("url", page);
    }

    /** Every origin or storage key the call names, at any depth, must be the page's site. */
    private static void siteData(String method, String site, JsonObject params) {
        for (var entry : params.entrySet()) {
            var value = entry.getValue();
            if (value instanceof JsonObject nested) siteData(method, site, nested);
            else if (value instanceof JsonPrimitive text && text.isString()) switch (entry.getKey()) {
                case "origin", "securityOrigin", "ownerOrigin", "issuerOrigin" -> sameSite(method, site, site(text.getAsString()));
                // A storage key is its origin, then ^ and any partition; a cache's id starts with its storage key.
                case "storageKey", "cacheId" -> sameSite(method, site, site(text.getAsString().split("[\\^|]", 2)[0]));
                default -> {}
            }
        }
    }

    private static void sameSite(String method, String site, String named) {
        if (site == null || !site.equals(named))
            throw new ScreenError("refused", method + " can reach only the page's own site" + (site == null ? "." : ", " + site + "."));
    }

    /** The site an address is on: its registrable domain, or its host where it has none, as for localhost. Null without a host. */
    static String site(String address) {
        try {
            String host = URI.create(address).getHost();
            return host == null ? null : host(host);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String host(String name) {
        String host = name.toLowerCase(java.util.Locale.ROOT).replaceAll("^\\.+|\\.+$", "").replaceAll("^\\[|]$", "");
        if (!com.google.common.net.InternetDomainName.isValid(host)) return host;
        var domain = com.google.common.net.InternetDomainName.from(host);
        return domain.isUnderPublicSuffix() ? domain.topPrivateDomain().toString() : host;
    }

    /**
     * Chromium runs inside the game, so an image or view too big for it to allocate ends the whole game. A screen's own
     * page is at most 4,064 pixels a side and 1920 by 1080 in all, painted at up to 1.5 times that.
     */
    private static final double MAX_SIDE = 16384, MAX_PIXELS = 8192 * 4096, MAX_SCALE = 4, MAX_DEVICE_SCALE = 3, MAX_PAPER_INCHES = 100;

    /** Sizes are CSS pixels; Chromium paints them at the page's device scale, the most a call has emulated on it. */
    private static void refuseOversized(String method, JsonObject params, double deviceScale) {
        switch (method) {
            case "Page.captureScreenshot" -> {
                if (new JsonPrimitive(true).equals(params.get("captureBeyondViewport")))
                    throw new ScreenError("refused", "Screens can't capture beyond the viewport. Capture what it shows, or a clip of it.");
                // Chromium refuses parameters of the wrong type itself.
                if (params.get("clip") instanceof JsonObject clip) size(method + "'s clip", clip, "width", "height", number(clip, "scale", 1), deviceScale);
            }
            case "Emulation.setDeviceMetricsOverride", "Page.setDeviceMetricsOverride" -> {
                double device = number(params, "deviceScaleFactor", 0);
                if (device > MAX_DEVICE_SCALE) throw new ScreenError("too_large", "deviceScaleFactor can be at most " + (int) MAX_DEVICE_SCALE + " on screens.");
                // 0 keeps the screen's own scale.
                size(method, params, "width", "height", number(params, "scale", 1), device == 0 ? Chromium.HIGH_SCALE : device);
                if (params.get("viewport") instanceof JsonObject viewport)
                    size(method + "'s viewport", viewport, "width", "height", number(viewport, "scale", 1), MAX_DEVICE_SCALE);
            }
            case "Emulation.setVisibleSize" -> size(method, params, "width", "height", 1, MAX_DEVICE_SCALE);
            case "Page.startScreencast" -> size(method, params, "maxWidth", "maxHeight", 1, 1);
            case "Page.printToPDF" -> {
                if (number(params, "paperWidth", 0) > MAX_PAPER_INCHES || number(params, "paperHeight", 0) > MAX_PAPER_INCHES)
                    throw new ScreenError("too_large", "Paper can be at most " + (int) MAX_PAPER_INCHES + " inches a side on screens.");
            }
            default -> {}
        }
    }

    /** The most a page's device scale can be after this call: the screen's own, or more once a call emulates more. */
    static double deviceScale(String method, JsonElement params, double current) {
        boolean emulates = method.equals("Emulation.setDeviceMetricsOverride") || method.equals("Page.setDeviceMetricsOverride");
        return emulates && params instanceof JsonObject object ? Math.max(current, number(object, "deviceScaleFactor", 0)) : current;
    }

    /** Refuses a width and height that, times scale, are too big to paint at this device scale. */
    private static void size(String what, JsonObject params, String widthName, String heightName, double scale, double device) {
        double width = number(params, widthName, 0), height = number(params, heightName, 0);
        long most = (long) (MAX_PIXELS / (device * device));
        if (scale > MAX_SCALE || width * scale > MAX_SIDE || height * scale > MAX_SIDE || width * height * scale * scale > most)
            throw new ScreenError("too_large", what + " is too big for a screen's browser. Keep scale at most " + (int) MAX_SCALE + ", and "
                + widthName + " and " + heightName + " times scale at most " + (int) MAX_SIDE + " each and " + most + " pixels in all.");
    }

    /** A size given to Chromium: absent, or a number of at least 0. */
    private static double number(JsonObject params, String name, double absent) {
        var value = params.get(name);
        if (value == null || value.isJsonNull()) return absent;
        double number = value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsDouble() : Double.NaN;
        if (!Double.isFinite(number) || number < 0) throw invalid(name + " must be a number of at least 0.");
        return number;
    }

    // Results.

    private static JsonObject result(JsonObject value) {
        var content = new JsonArray();
        content.add(object("type", "text", "text", value.toString()));
        var result = new JsonObject();
        result.add("content", content);
        return result;
    }

    private static JsonObject error(ScreenError error) {
        var body = ScreenTools.describe(error);
        var content = new JsonArray();
        content.add(object("type", "text", "text", object("error", body).toString()));
        var result = new JsonObject();
        result.add("content", content);
        result.addProperty("isError", true);
        return result;
    }

    private static ScreenError idle(String id) { return new ScreenError("unavailable", "Screen " + id + " is idle. Open a page on it first."); }
    private static ScreenError notLoaded(String id) {
        return new ScreenError("unavailable", "Screen " + id + " can't be shown: your player isn't in a world.");
    }
}
