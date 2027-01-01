package toomanyagents.screens;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import toomanyagents.ui.Errors;

/** Bounded background file work. URLs describe a page; only a native grant authorizes its data. */
final class FilePages {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    /** Short shared work. Threads are added as needed, so a call stuck in the filesystem holds only its own. */
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS,
        new SynchronousQueue<>(), task -> { var thread = new Thread(task, "screen-files"); thread.setDaemon(true); return thread; });
    private static final Map<ScreenView.Access, Set<CompletableFuture<?>>> requests = new ConcurrentHashMap<>();
    private static final Map<ScreenView.Access, Session> sessions = new ConcurrentHashMap<>();
    private static final ScheduledExecutorService CLEANUP = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "screen-files-cleanup"); thread.setDaemon(true); return thread;
    });
    static { CLEANUP.scheduleWithFixedDelay(() -> sessions.values().forEach(session -> session.run(session.data::expire)), 15, 15, TimeUnit.SECONDS); }

    /**
     * A view's file data, used only on its own thread. A native filesystem call can block forever and can't be
     * interrupted, so it stalls only the view that made it.
     */
    private record Session(FileData data, ThreadPoolExecutor lane) {
        Session(ConfinedFiles.Root root) {
            this(new FileData(root), new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                task -> { var thread = new Thread(task, "screen-files-view"); thread.setDaemon(true); return thread; }));
            lane.allowCoreThreadTimeOut(true);
        }
        void run(Runnable work) {
            try { lane.execute(work); } catch (RejectedExecutionException closed) { /* The view is gone. */ }
        }
    }
    /** A local grant has a root; a grant on another machine has a remote root instead. */
    record Opened(ConfinedFiles.Root root, String url, RemoteFiles.Root remote) {
        Opened(ConfinedFiles.Root root, String url) { this(root, url, null); }
    }

    private FilePages() {}

    /** What the player reads about a failed file or terminal request. Anything unexpected is logged and read as fallback. */
    static String reason(Throwable failure, String fallback) {
        var cause = Errors.cause(failure);
        if (cause instanceof ConfinedFiles.OutsideRoot) return "Outside this folder.";
        if (cause instanceof java.nio.file.NotDirectoryException) return "Not a folder.";
        // Reading a folder, as through a link to one: said, not logged, since every refresh asks again.
        if (cause instanceof java.nio.file.FileSystemException e && "not a file".equals(e.getReason())) return "Not a file.";
        if (cause instanceof TimeoutException) return "Timed out.";
        if (cause instanceof ConfinedGitObjects.ObjectLimit) return "Too large to show.";
        if (cause instanceof CancellationException || cause instanceof java.io.InterruptedIOException) return fallback;
        // Other limits' messages are Git details, not sentences.
        String reason = cause instanceof ConfinedGitObjects.Limit ? "" : Errors.reasonOr(cause, "");
        if (!reason.isEmpty()) return reason;
        LOG.warn("{}", fallback, failure);
        return fallback;
    }

    static <T> CompletableFuture<T> submit(Callable<T> work) { return submit(WORK, work); }

    private static <T> CompletableFuture<T> submit(ThreadPoolExecutor executor, Callable<T> work) {
        var result = new CompletableFuture<T>();
        var task = new FutureTask<Void>(() -> {
            try { result.complete(work.call()); }
            catch (Exception failure) { result.completeExceptionally(failure); }
            return null;
        });
        result.orTimeout(15, TimeUnit.SECONDS).whenComplete((value, failure) -> {
            if (failure != null) task.cancel(true);
            executor.remove(task);
        });
        try { executor.execute(task); }
        catch (RejectedExecutionException failure) { result.completeExceptionally(new Errors.Told("Files are busy.")); }
        return result;
    }

    static boolean location(String url) {
        if (!Screen.builtin(url)) return false;
        try { var uri = URI.create(url); return "tma".equalsIgnoreCase(uri.getScheme()) && "files".equalsIgnoreCase(uri.getHost()) && !uri.getPath().startsWith("/_app/") && !uri.getPath().startsWith("/_api/"); }
        catch (IllegalArgumentException | NullPointerException ignored) { return false; }
    }

    static boolean picker(String url) {
        if (!location(url)) return false;
        try { return query(URI.create(url)).containsKey("pick"); }
        catch (RuntimeException invalid) { return false; }
    }

    static boolean sameRoot(ScreenView.Access access, String url) {
        try {
            if (access.remote() != null) return access.remote().machine().equals(RemoteFiles.machine(url)) && path(url).toString().equals(access.remote().path());
            return access.root() == null || RemoteFiles.machine(url).isEmpty() && path(url).toString().equals(access.root().path());
        }
        catch (RuntimeException invalid) { return false; }
    }

    /** The address's path on this computer. Throws IllegalArgumentException when this computer can't represent it. */
    static Path path(String url) {
        String path = URI.create(url).getPath();
        if (System.getProperty("os.name").startsWith("Windows") && path.matches("^/[a-zA-Z]:/.*")) path = path.substring(1);
        // Said in words, without the cause whose message a player would otherwise read.
        try { return Path.of(path).toAbsolutePath().normalize(); }
        catch (java.nio.file.InvalidPathException invalid) { throw new IllegalArgumentException("This name can't be opened from this computer."); }
    }

    /** Typed or pasted text without one pair of surrounding quotes, as Explorer's Copy as path gives it. */
    static String unquoted(String value) {
        String text = value.strip();
        char first = text.isEmpty() ? 0 : text.charAt(0);
        if (text.length() >= 2 && (first == '"' || first == '\'') && text.charAt(text.length() - 1) == first) text = text.substring(1, text.length() - 1).strip();
        return text;
    }

    static String typedPath(String value) {
        String text = unquoted(value);
        if (text.equals("~") || text.startsWith("~/") || text.startsWith("~\\"))
            text = System.getProperty("user.home") + text.substring(1);
        if (text.startsWith("\\\\")) return "";
        try { return Path.of(text).isAbsolute() ? Builtin.files(Path.of(text).normalize()) : ""; }
        catch (RuntimeException ignored) { return ""; }
    }

    /** Called only for native human intent, or a human-owned saved location after world trust. */
    static Opened grant(String url) throws IOException { return grant(url, null); }

    /**
     * With an environment, everything resolves inside it: links within it work, others are outside, and a file's
     * repository root is used only when it lies within the environment, which is otherwise the root.
     */
    static Opened grant(String url, ConfinedFiles.Root environment) throws IOException {
        if (!location(url)) throw new IOException("This is not a files location.");
        if (!RemoteFiles.machine(url).isEmpty()) {
            if (environment != null) throw new ConfinedFiles.OutsideRoot(path(url).toString());
            return RemoteFiles.grant(url);
        }
        Path wanted = path(url);
        var query = query(URI.create(url));
        if (environment != null) query.remove("pick");
        ConfinedFiles.Root root;
        String selected = query.getOrDefault("open", "");
        try { root = environment == null ? ConfinedFiles.grant(wanted) : folder(environment, wanted); }
        catch (IOException notFolder) {
            if (wanted.getParent() == null) throw notFolder;
            var scope = environment != null ? environment : ConfinedFiles.grant(wanted.getParent());
            var file = ConfinedFiles.info(scope, wanted.toString());
            if (file.kind() != ConfinedFiles.Kind.FILE) throw notFolder;
            root = ConfinedFiles.grantExact(Path.of(file.path()).getParent());
            try {
                var repository = FileRepository.discover(root);
                if (repository != null) {
                    Path top = Path.of(repository.repositoryRoot());
                    root = environment == null || top.startsWith(environment.path()) ? ConfinedFiles.grantExact(top) : environment;
                }
            } catch (IOException unavailable) {
                LOG.info("Git is unavailable for {}", root.path(), unavailable);
            }
            selected = ConfinedFiles.info(root, file.path()).relative();
            query.remove("pick");
        }
        // A selection this computer can't name opens the folder without it.
        try { Path.of(selected); } catch (java.nio.file.InvalidPathException invalid) { selected = ""; }
        if (!selected.isEmpty()) {
            Path relative = Path.of(selected).normalize();
            // A selection outside the folder is dropped, and the folder opens without it.
            if (relative.isAbsolute() || relative.startsWith("..")) selected = "";
            else try { selected = ConfinedFiles.info(root, relative.toString()).relative(); }
            // A deleted file, or one another program holds or that is protected, still opens its folder: the file says why.
            catch (java.nio.file.NoSuchFileException | java.nio.file.AccessDeniedException unreadable) {
                selected = java.io.File.separatorChar == '\\' ? relative.toString().replace('\\', '/') : relative.toString();
            }
        }
        String normalized = Builtin.files(Path.of(root.path()));
        var params = new java.util.ArrayList<String>();
        if (query.containsKey("pick")) params.add("pick");
        // Presentation only: the picker's hidden-files choice, kept while browsing.
        if (query.containsKey("pick") && query.containsKey("hidden")) params.add("hidden");
        if (!selected.isEmpty()) params.add("open=" + encode(selected));
        for (String key : new String[] {"mode", "base"}) if (query.containsKey(key)) params.add(key + "=" + encode(query.get(key)));
        if (!params.isEmpty()) normalized += "?" + String.join("&", params);
        if (URI.create(url).getRawFragment() != null) normalized += "#" + URI.create(url).getRawFragment();
        return new Opened(root, normalized);
    }

    /** A folder inside the environment, pinned at the real path it resolves to there. */
    private static ConfinedFiles.Root folder(ConfinedFiles.Root environment, Path path) throws IOException {
        var info = ConfinedFiles.info(environment, path.toString());
        if (info.kind() != ConfinedFiles.Kind.DIRECTORY) throw new java.nio.file.NotDirectoryException(path.toString());
        return ConfinedFiles.grantExact(Path.of(info.path()));
    }

    static String encode(String value) { return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20"); }

    static Map<String, String> query(URI uri) {
        var result = new HashMap<String, String>();
        if (uri.getRawQuery() != null) for (String pair : uri.getRawQuery().split("&")) {
            var parts = pair.split("=", 2);
            result.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), parts.length == 1 ? "" : URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return result;
    }

    static boolean current(ScreenView view, ScreenView.Access access) {
        return view.access == access && view.browser == access.browser() && view.generation == access.generation();
    }

    static void cancel(ScreenView.Access access) {
        if (access == null) return;
        FileWatches.cancel(access);
        RemoteFiles.cancel(access);
        HtmlPages.forget(access);
        var session = sessions.remove(access);
        if (session != null) session.data.invalidate();
        var pending = requests.remove(access);
        if (pending != null) for (var request : pending) request.cancel(true);
        if (session != null) { session.run(session.data::close); session.lane.shutdown(); }
    }

    static CompletableFuture<String> request(ScreenView view, ScreenView.Access access, String url) {
        if (!current(view, access)) return CompletableFuture.failedFuture(new IOException("The page changed."));
        if (access.remote() != null) {
            var pending = requests.computeIfAbsent(access, ignored -> ConcurrentHashMap.newKeySet());
            var result = submit(() -> {
                if (!current(view, access)) throw new IOException("The page changed.");
                var value = RemoteFiles.data(access, URI.create(url));
                if (URI.create(url).getPath().equals("/_api/state")) {
                    value.addProperty("document", access.document());
                    value.addProperty("human", access.provenance() == ScreenView.Provenance.HUMAN);
                }
                return value.toString();
            });
            pending.add(result);
            result.whenComplete((value, failure) -> pending.remove(result));
            return result;
        }
        if (access.root() == null)
            return CompletableFuture.failedFuture(new Errors.Told("No folder access."));
        var session = sessions.computeIfAbsent(access, ignored -> new Session(access.root()));
        var pending = requests.computeIfAbsent(access, ignored -> ConcurrentHashMap.newKeySet());
        var result = submit(session.lane, () -> {
            if (!current(view, access)) throw new IOException("The page changed.");
            JsonObject value = session.data.data(URI.create(url));
            if (URI.create(url).getPath().equals("/_api/state")) {
                value.addProperty("document", access.document());
                value.addProperty("human", access.provenance() == ScreenView.Provenance.HUMAN);
            }
            FileWatches.inputs(view, access, session.data.watchInputs(), session.data.watchInputsLimited());
            if (!current(view, access)) throw new IOException("The page changed.");
            return value.toString();
        });
        pending.add(result);
        result.whenComplete((value, failure) -> { pending.remove(result); });
        if (!current(view, access)) {
            result.cancel(true);
            cancel(access);
        }
        return result;
    }

    /** Invalidation retains the subscription and grant, but discards Git state before the page refetches. */
    static CompletableFuture<Void> changed(ScreenView view, ScreenView.Access access, boolean git, boolean rules) {
        if (!current(view, access)) { cancel(access); return CompletableFuture.failedFuture(new IOException("The page changed.")); }
        var session = sessions.get(access);
        if (session == null || !git && !rules) return CompletableFuture.completedFuture(null);
        var pending = requests.computeIfAbsent(access, ignored -> ConcurrentHashMap.newKeySet());
        CompletableFuture<Void> result = submit(session.lane, () -> {
            if (!current(view, access)) throw new IOException("The page changed.");
            session.data.changed(git, rules);
            if (!current(view, access)) throw new IOException("The page changed.");
            return null;
        });
        pending.add(result);
        result.whenComplete((ignored, failure) -> pending.remove(result));
        if (!current(view, access)) { result.cancel(true); cancel(access); }
        return result;
    }

    static void sleeping(ScreenView.Access access) {
        if (access == null) return;
        var pending = requests.get(access);
        if (pending != null) for (var request : pending) request.cancel(true);
    }
}
