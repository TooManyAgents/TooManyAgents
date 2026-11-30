package toomanyagents;

import com.google.gson.*;
import java.net.http.*;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.*;
import toomanyagents.ui.Errors;

/** Calls to this mod's BB plugin. Requests with unknown outcomes are never retried. */
final class BbClient implements AutoCloseable {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final String NOT_ANSWERING = "BB isn't answering.";
    private static final Set<String> QUICK = Set.of("backend.status");
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();

    CompletableFuture<JsonElement> call(JsonObject request) {
        try {
            var connection=BbSetup.get().connection();
            String expected=JsonState.text(request,"bbInstanceId");
            if(!expected.isBlank() && !expected.equals(connection.instanceId())) return CompletableFuture.failedFuture(new IllegalStateException("That belongs to another BB, not the one this game runs."));
            request = request.deepCopy();
            request.addProperty("modVersion", BbSetup.version());
            request.addProperty("bbInstanceId",connection.instanceId());
            if(!connection.developmentFingerprint().isBlank()) request.addProperty("developmentFingerprint",connection.developmentFingerprint());
            String op=JsonState.text(request,"op");
            var message=HttpRequest.newBuilder(connection.address().resolve("/api/v1/plugins/"+connection.pluginId()+"/http/v1/rpc"))
                .timeout(Duration.ofSeconds(QUICK.contains(op)?5:op.equals("dev.tool")?300:110)).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build();
            return http.sendAsync(message,HttpResponse.BodyHandlers.ofString()).handle((reply, failure) -> {
                if(failure!=null) {
                    // Refused, timed out or dropped: one sentence for all, the cause in the log.
                    LOG.warn("BB request {} failed", op, failure);
                    throw new CompletionException(new IllegalStateException(NOT_ANSWERING));
                }
                if(!BbSetup.get().isCurrent(connection.instanceId())) throw new CompletionException(new IllegalStateException(Errors.BB_RESTARTED));
                JsonObject body;
                try { body=JsonParser.parseString(reply.body()).getAsJsonObject(); }
                catch(RuntimeException malformed) {
                    LOG.warn("BB answered HTTP {} with an unreadable body", reply.statusCode());
                    throw new CompletionException(new IllegalStateException("BB's answer was unreadable, so that may not have happened."));
                }
                if(!JsonState.flag(body,"ok")) {
                    String detail=JsonState.text(JsonState.obj(body,"error"),"message");
                    if(detail.isBlank()) LOG.warn("BB answered HTTP {} without a message", reply.statusCode());
                    throw new CompletionException(new IllegalStateException(detail.isBlank()?"BB could not do that.":detail));
                }
                return body.has("result")?body.get("result"):JsonNull.INSTANCE;
            });
        } catch(IllegalStateException notConnected) {
            // BbSetup says what's wrong in a sentence.
            return CompletableFuture.failedFuture(notConnected);
        } catch(Exception failure) {
            LOG.warn("Could not reach BB", failure);
            return CompletableFuture.failedFuture(new IllegalStateException(NOT_ANSWERING));
        }
    }

    @Override public void close() { http.close(); }
}
