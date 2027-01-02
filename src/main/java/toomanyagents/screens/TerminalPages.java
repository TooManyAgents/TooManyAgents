package toomanyagents.screens;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import org.cef.browser.CefFrame;
import org.cef.browser.ScreenBrowser;
import org.cef.callback.CefQueryCallback;
import toomanyagents.ui.Errors;

/** A terminal page can reach only the BB session granted to its current native browser. */
final class TerminalPages {
    static final String FAILED = "Could not open a terminal.";

    private TerminalPages() {}

    static boolean location(String value) {
        if (!Screen.builtin(value)) return false;
        try { return !id(value).isEmpty(); }
        catch (RuntimeException invalid) { return false; }
    }

    static String id(String value) {
        var uri = URI.create(value);
        String path = uri.getRawPath();
        if (!"tma".equals(uri.getScheme()) || !"terminal".equals(uri.getRawAuthority()) || uri.getRawQuery() != null
                || uri.getRawFragment() != null || path == null || !path.matches("/[A-Za-z0-9_-]{1,128}"))
            throw new IllegalArgumentException("Use a BB terminal ID or tma://terminal/<id>.");
        return path.substring(1);
    }

    static String url(String id) {
        if (!id.matches("[A-Za-z0-9_-]{1,128}")) throw new IllegalArgumentException("Invalid terminal ID.");
        return "tma://terminal/" + id;
    }

    static String address(String target) {
        try { return target.startsWith("tma:") ? url(id(target)) : url(target); }
        catch (RuntimeException invalid) { throw new ScreenTools.ScreenError("invalid_request", "Use a BB terminal ID or tma://terminal/<id>."); }
    }

    static CompletableFuture<JsonObject> authorize(String target, String owner) {
        var args = new JsonObject();
        args.addProperty("terminalId", id(target));
        return ScreenCalls.terminalRpc.call("terminal.access", args, owner);
    }

    static CompletableFuture<JsonObject> call(String op, JsonObject args, String owner) {
        var request = ScreenCalls.terminalRpc.call(op, args, owner);
        return request == null ? CompletableFuture.failedFuture(new Errors.Told(Errors.NOT_CONNECTED)) : request;
    }

    /** A shell in a folder on this computer, or on the machine hostId names. */
    static CompletableFuture<JsonObject> create(Path folder, String hostId) {
        var path = hostId.isEmpty() ? FilePages.submit(() -> ConfinedFiles.grant(folder).path()) : CompletableFuture.completedFuture(folder.toString());
        return path.thenCompose(cwd -> {
            var args = new JsonObject();
            args.addProperty("cwd", cwd);
            if (!hostId.isEmpty()) args.addProperty("hostId", hostId);
            args.addProperty("cols", 80);
            args.addProperty("rows", 24);
            return call("terminal.create", args, "");
        });
    }

    /** Capture authority at query time; neither the page nor its request chooses a terminal or an agent. */
    static void query(ScreenView view, ScreenBrowser source, CefFrame frame, String request, CefQueryCallback callback) {
        var access = view == null ? null : view.access;
        if (access == null || source != access.browser() || !source.builtin || frame == null || !frame.isMain() || !FilePages.current(view, access)
                || access.terminal().isEmpty() || !url(access.terminal()).equals(frame.getURL())) {
            callback.failure(1, "Only the current terminal page can use this session.");
            return;
        }
        if (request.length() > 100_000) { callback.failure(1, "Terminal request is too large."); return; }
        Minecraft.getInstance().execute(() -> {
            if (!FilePages.current(view, access)) { callback.failure(1, "The terminal page changed."); return; }
            if (view.terminalPending >= 8) { callback.failure(1, "The terminal is busy."); return; }
            try {
                var data = JsonParser.parseString(request).getAsJsonObject();
                String op = data.get("op").getAsString();
                var args = new JsonObject();
                args.addProperty("terminalId", access.terminal());
                String owner = "";
                switch (op) {
                    case "state" -> { op = "access"; owner = access.owner(); }
                    case "output" -> { if (data.has("sinceSeq")) args.add("sinceSeq", data.get("sinceSeq")); }
                    case "resize" -> { args.add("cols", data.get("cols")); args.add("rows", data.get("rows")); }
                    case "input" -> {
                        if (!view.recentInput()) throw new IllegalStateException("Terminal input needs your player's keyboard or paste.");
                        args.add("dataBase64", data.get("dataBase64"));
                    }
                    // The terminal's answer to a program, not typing: only two numbers ever reach the shell.
                    case "cursor" -> {
                        op = "input";
                        String answer = "\u001b[" + data.get("row").getAsInt() + ";" + data.get("column").getAsInt() + "R";
                        args.addProperty("dataBase64", java.util.Base64.getEncoder().encodeToString(answer.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
                    }
                    default -> throw new IllegalArgumentException("Unknown terminal operation.");
                }
                view.terminalPending++;
                call("terminal." + op, args, owner).whenComplete((answer, failure) -> Minecraft.getInstance().execute(() -> {
                    view.terminalPending--;
                    if (!FilePages.current(view, access)) { callback.failure(1, "The terminal page changed."); return; }
                    if (failure != null) callback.failure(1, message(failure));
                    else callback.success(answer.toString());
                }));
            } catch (RuntimeException failure) { callback.failure(1, message(failure)); }
        });
    }

    private static String message(Throwable failure) {
        while (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null) failure = failure.getCause();
        return failure.getMessage() == null ? "Could not reach the terminal." : failure.getMessage();
    }
}
