package toomanyagents.screens;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import org.cef.callback.CefCallback;
import org.cef.callback.CefResourceReadCallback;
import org.cef.handler.CefResourceHandlerAdapter;
import org.cef.misc.BoolRef;
import org.cef.misc.IntRef;
import org.cef.misc.StringRef;
import org.cef.network.CefRequest;
import org.cef.network.CefResponse;

/**
 * A local HTML file shown as a page at tma://page/ABSOLUTE/PATH. It is granted like a files view of that file, then
 * narrowed to the file's own folder: the page and its assets load only from there, never from hidden files or folders.
 * Its origin can't read other tma: content. It reloads when any file it loaded changes.
 */
final class HtmlPages {
    static final String HOST = "page";
    /** Only the last few files a page loaded are watched. */
    private static final int WATCHED = 64;
    private static final String POLICY = "frame-ancestors 'none'";
    private static final Map<ScreenView.Access, Map<Path, Long>> loaded = new ConcurrentHashMap<>();
    private static final Map<ScreenView.Access, Boolean> polling = new ConcurrentHashMap<>();

    private HtmlPages() {}

    static boolean location(String url) {
        try {
            var uri = URI.create(url);
            return Builtin.SCHEME.equalsIgnoreCase(uri.getScheme()) && HOST.equalsIgnoreCase(uri.getRawAuthority())
                && uri.getRawQuery() == null && uri.getPath() != null && uri.getPath().length() > 1;
        } catch (IllegalArgumentException | NullPointerException ignored) { return false; }
    }

    static String url(Path file) {
        String text = java.io.File.separatorChar == '\\' ? file.toString().replace('\\', '/') : file.toString();
        try {
            return new URI(Builtin.SCHEME, HOST, text.startsWith("/") ? text : "/" + text, null).toASCIIString();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /** The files location granting this page: the file itself, which grants its repository or folder. */
    static String files(String url) { return Builtin.files(FilePages.path(url)); }

    /** Turns a granted files view of an HTML file into its page, granted only the file's folder. */
    static FilePages.Opened page(FilePages.Opened files) throws IOException {
        String open = FilePages.query(URI.create(files.url())).getOrDefault("open", "");
        if (!open.matches("(?i).+\\.html?")) throw new IOException("Only .html and .htm files can be shown as pages.");
        if (hidden(open)) throw new IOException("Hidden files can't be shown as pages.");
        Path file = Path.of(files.root().path()).resolve(open);
        String fragment = URI.create(files.url()).getRawFragment();
        return new FilePages.Opened(ConfinedFiles.grantExact(file.getParent()), url(file) + (fragment == null ? "" : "#" + fragment), files.notice());
    }

    private static boolean hidden(String relative) {
        for (String part : relative.split("/")) if (part.startsWith(".")) return true;
        return false;
    }

    static void forget(ScreenView.Access access) {
        if (access == null) return;
        loaded.remove(access);
        polling.remove(access);
    }

    /** Client tick: reloads the current page once any file it loaded has changed. */
    static void poll(ScreenView view) {
        var access = view.access;
        var files = access == null ? null : loaded.get(access);
        if (files == null || files.isEmpty() || polling.putIfAbsent(access, true) != null) return;
        FilePages.submit(() -> files.entrySet().stream().anyMatch(file -> modified(file.getKey()) != file.getValue()))
            .whenComplete((changed, failure) -> {
                polling.remove(access);
                if (Boolean.TRUE.equals(changed)) Minecraft.getInstance().execute(() -> {
                    if (FilePages.current(view, access)) view.browser.reloadIgnoreCache();
                });
            });
    }

    private static long modified(Path file) {
        try { return Files.getLastModifiedTime(file).toMillis(); }
        catch (IOException missing) { return -1; }
    }

    /**
     * BB's inline visualization theme variables, in the screens' palette, ahead of the page's own styles. Pages
     * written for BB's chat look the same here, and any page can override them.
     */
    private static final String THEME = "<style id=\"tma-theme\">:root{color-scheme:dark;"
        + "--background:#0e1013;--foreground:#e6e8eb;--muted:#15171b;--muted-foreground:#9aa0a9;--subtle-foreground:#6b717b;"
        + "--card:#15171b;--card-foreground:#e6e8eb;--popover:#1c1f24;--popover-foreground:#e6e8eb;"
        + "--primary:#e6e8eb;--primary-foreground:#0e1013;--secondary:#24272d;--secondary-foreground:#e6e8eb;"
        + "--accent:#24272d;--accent-foreground:#e6e8eb;--border:#2a2e35;--input:#2a2e35;--ring:#35618f;"
        + "--surface-raised:#15171b;--surface-recessed:#08090b;--brand:#e2d4a7;"
        + "--destructive:#f87171;--destructive-foreground:#0e1013;--destructive-text:#fca5a5;--warning:#fbbf24;--warning-text:#fcd34d;"
        + "--success:#4ade80;--attention:#e8a27c;--diff-added:#4ade80;--diff-removed:#f87171;"
        + "--chart-1:#e2d4a7;--chart-2:#2dd4bf;--chart-3:#fbbf24;--chart-4:#c084fc;--chart-5:#fb7185;--chart-6:#a3e635;"
        + "--shadow-xs:0 1px 2px rgb(0 0 0/.3);--shadow-sm:0 1px 3px rgb(0 0 0/.35);--shadow-md:0 4px 8px rgb(0 0 0/.4);--shadow-lg:0 10px 24px rgb(0 0 0/.45);"
        + "--radius:8px;--font-sans:system-ui,-apple-system,'Segoe UI',sans-serif;--font-mono:ui-monospace,Menlo,Consolas,monospace}"
        + "html{background:var(--background);color:var(--foreground);font-family:var(--font-sans);font-size:14px;line-height:1.5;"
        + "-webkit-font-smoothing:antialiased}body{margin:0;padding:24px}code,kbd,pre,samp{font-family:var(--font-mono)}</style>";

    /** Inserts the theme first in the head, or before everything when the page has none. */
    private static byte[] themed(byte[] page) {
        String html = new String(page, StandardCharsets.UTF_8);
        var head = java.util.regex.Pattern.compile("<head(\\s[^>]*)?>", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(html);
        int at = head.find() ? head.end() : 0;
        if (at == 0) {
            var doctype = java.util.regex.Pattern.compile("^\\s*<!doctype[^>]*>", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(html);
            if (doctype.find()) at = doctype.end();
        }
        return (html.substring(0, at) + THEME + html.substring(at)).getBytes(StandardCharsets.UTF_8);
    }

    private static String type(String path) {
        String extension = path.substring(path.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
        return switch (extension) {
            case "html", "htm" -> "text/html";
            case "css" -> "text/css";
            case "js", "mjs" -> "text/javascript";
            case "json", "map" -> "application/json";
            case "svg" -> "image/svg+xml";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "ico" -> "image/x-icon";
            case "woff" -> "font/woff";
            case "woff2" -> "font/woff2";
            case "ttf" -> "font/ttf";
            case "otf" -> "font/otf";
            case "wasm" -> "application/wasm";
            case "txt", "md", "csv" -> "text/plain";
            default -> "application/octet-stream";
        };
    }

    /** One file under the current grant's root, read off Chromium's IO thread. */
    static final class Response extends CefResourceHandlerAdapter {
        private final ScreenView view;
        private final ScreenView.Access access;
        private final String url;
        private volatile byte[] bytes = new byte[0];
        private volatile int status = 200;
        private volatile String mime = "text/plain";
        private volatile CompletableFuture<byte[]> work;
        private volatile boolean cancelled;
        private int offset;

        Response(ScreenView view, ScreenView.Access access, String url) {
            this.view = view; this.access = access; this.url = url;
        }

        @Override public boolean open(CefRequest request, BoolRef handleRequest, CefCallback callback) {
            handleRequest.set(false);
            work = access.root() == null ? CompletableFuture.failedFuture(new IOException("This page has no file access."))
                : FilePages.submit(() -> {
                    var content = ConfinedFiles.read(access.root(), FilePages.path(url).toString());
                    if (hidden(content.info().relative())) throw new IOException("Hidden files aren't served.");
                    if (content.bytes() == null) throw new IOException("This file is too large to show.");
                    var real = Path.of(content.info().path());
                    var files = loaded.computeIfAbsent(access, ignored -> new java.util.LinkedHashMap<>());
                    synchronized (files) {
                        files.put(real, modified(real));
                        if (files.size() > WATCHED) files.remove(files.keySet().iterator().next());
                    }
                    mime = type(real.toString());
                    return mime.equals("text/html") ? themed(content.bytes()) : content.bytes();
                });
            work.whenComplete((value, failure) -> {
                if (cancelled) return;
                if (!FilePages.current(view, access)) { callback.cancel(); return; }
                if (failure != null) {
                    status = 404;
                    mime = "text/plain";
                    value = "Not found".getBytes(StandardCharsets.UTF_8);
                }
                bytes = value;
                callback.Continue();
            });
            if (cancelled) work.cancel(true);
            return true;
        }

        @Override public void getResponseHeaders(CefResponse response, IntRef length, StringRef redirect) {
            boolean current = FilePages.current(view, access);
            response.setStatus(current ? status : 403);
            response.setMimeType(mime);
            response.setHeaderByName("Content-Security-Policy", POLICY, true);
            response.setHeaderByName("X-Content-Type-Options", "nosniff", true);
            response.setHeaderByName("Referrer-Policy", "no-referrer", true);
            response.setHeaderByName("Cache-Control", "no-store", true);
            length.set(current ? bytes.length : 0);
        }

        @Override public boolean read(byte[] out, int wanted, IntRef read, CefResourceReadCallback callback) {
            if (cancelled || !FilePages.current(view, access)) { read.set(0); return false; }
            int count = Math.min(wanted, bytes.length - offset);
            read.set(Math.max(0, count));
            if (count <= 0) return false;
            System.arraycopy(bytes, offset, out, 0, count);
            offset += count;
            return true;
        }

        @Override public void cancel() {
            cancelled = true;
            if (work != null) work.cancel(true);
        }
    }
}
