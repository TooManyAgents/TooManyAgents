package toomanyagents;

import com.google.gson.*;
import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Small JSON helpers for Minecraft-owned records. */
final class JsonState {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    // Never put in a page, so it leaves = < > & ' as they are instead of six bytes each.
    private static final Gson WIRE = new GsonBuilder().disableHtmlEscaping().create();
    static String text(JsonObject row,String key) { var value=row.get(key); return value!=null && value.isJsonPrimitive()?value.getAsString():""; }
    /** A time in milliseconds, or 0 when missing. */
    static long time(JsonObject row,String key) { return row.get(key) instanceof com.google.gson.JsonPrimitive time && time.isNumber()?time.getAsLong():0; }
    /** A string, or null when missing or null. */
    static String string(JsonObject row,String key) { var value=row.get(key); return value==null || value.isJsonNull()?null:value.getAsString(); }
    static JsonObject obj(JsonObject row,String key) { return row.get(key) instanceof JsonObject value?value:new JsonObject(); }
    static JsonArray array(JsonObject row,String key) { return row.get(key) instanceof JsonArray value?value:new JsonArray(); }
    static boolean flag(JsonObject row,String key) { return row.get(key) instanceof JsonPrimitive value && value.getAsBoolean(); }
    static JsonObject object(Object... pairs) {
        var result=new JsonObject();
        for(int i=0;i<pairs.length;i+=2) result.add((String)pairs[i],json(pairs[i+1]));
        return result;
    }
    private static JsonElement json(Object value) {
        return switch(value) {
            case null -> JsonNull.INSTANCE;
            case String text -> new JsonPrimitive(text);
            case Boolean flag -> new JsonPrimitive(flag);
            case Number number -> nonFinite(number)?JsonNull.INSTANCE:new JsonPrimitive(number);
            // A JsonElement too, which copies it.
            default -> JSON.toJsonTree(value);
        };
    }
    /** Compact JSON for BB, whose JSON.parse rejects NaN and Infinity: any left in the tree go as null. */
    static void wire(JsonElement value,Writer out) {
        WIRE.toJson(value,new JsonWriter(out) {
            @Override public JsonWriter value(Number number) throws IOException { return nonFinite(number)?nullValue():super.value(number); }
        });
    }
    static String wire(JsonElement value) { var out=new java.io.StringWriter(); wire(value,out); return out.toString(); }
    // A world can hold NaN or Infinity (an attribute, a health) where JSON can't.
    private static boolean nonFinite(Object value) { return value instanceof Number number && !Double.isFinite(number.doubleValue()); }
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
