package toomanyagents;

import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Small JSON helpers for Minecraft-owned records. */
final class JsonState {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    static String text(JsonObject row,String key) { var value=row.get(key); return value!=null && value.isJsonPrimitive()?value.getAsString():""; }
    /** A time in milliseconds, or 0 when missing. */
    static long time(JsonObject row,String key) { return row.get(key) instanceof com.google.gson.JsonPrimitive time && time.isNumber()?time.getAsLong():0; }
    /** A string, or null when missing or null. */
    static String string(JsonObject row,String key) { var value=row.get(key); return value==null || value.isJsonNull()?null:value.getAsString(); }
    static JsonObject obj(JsonObject row,String key) { return row.get(key) instanceof JsonObject value?value:new JsonObject(); }
    static JsonArray array(JsonObject row,String key) { return row.get(key) instanceof JsonArray value?value:new JsonArray(); }
    static boolean flag(JsonObject row,String key) { return row.has(key) && !row.get(key).isJsonNull() && row.get(key).getAsBoolean(); }
    static JsonObject object(Object... pairs) {
        var result=new JsonObject();
        for(int i=0;i<pairs.length;i+=2) result.add((String)pairs[i],JSON.toJsonTree(pairs[i+1]));
        return result;
    }
    /** Whether a record was saved by a newer version of this mod. */
    static boolean newer(JsonObject row) {
        return row.get("format") instanceof JsonPrimitive format && format.isNumber() && format.getAsInt() > TooManyAgents.SAVE_FORMAT;
    }
    /** Writes atomically, stamped with the save format. */
    static void write(Path file,JsonObject data) throws IOException {
        data=data.deepCopy(); data.addProperty("format",TooManyAgents.SAVE_FORMAT);
        Files.createDirectories(file.getParent());
        var temp=Files.createTempFile(file.getParent(),"state-",".tmp");
        try {
            try(var channel=java.nio.channels.FileChannel.open(temp,StandardOpenOption.WRITE)) {
                var bytes=java.nio.ByteBuffer.wrap(JSON.toJson(data).getBytes(StandardCharsets.UTF_8));
                while(bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }
    private JsonState() {}
}
