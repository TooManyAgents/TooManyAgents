package toomanyagents;

import com.google.gson.*;
import net.minecraft.nbt.*;

/** Minecraft NBT as prismarine-nbt's typed JSON, without losing 64-bit integers. */
final class ScriptNbt {
    private static final String[] TYPES = {
        "end", "byte", "short", "int", "long", "float", "double",
        "byteArray", "string", "list", "compound", "intArray", "longArray"
    };

    private ScriptNbt() {}

    /** Shared by all block-entity projections in one local view or column refresh. */
    static final class Budget {
        private int nodes, bytes;
        private boolean taken;

        Budget(int nodes, int bytes) {
            if (nodes < 1 || bytes < 1) throw new IllegalArgumentException("Invalid NBT budget");
            this.nodes = nodes;
            this.bytes = bytes;
        }

        private void visit(int depth) {
            if (depth > 64 || --nodes < 0) throw new Spent();
        }

        private void charge(int count) {
            if (count > bytes) throw new Spent();
            bytes -= count;
        }

        /** Takes what the tag costs, or nothing and false when it doesn't fit what is left. */
        boolean take(Tag tag) {
            int nodesBefore = nodes, bytesBefore = bytes;
            try { measure(tag, 1, true); return taken = true; }
            catch (Spent spent) { nodes = nodesBefore; bytes = bytesBefore; return false; }
        }

        /** Whether nothing has been taken yet: a tag that doesn't fit now never will. */
        boolean untouched() { return !taken; }

        private static final class Spent extends RuntimeException {
            Spent() { super(null, null, false, false); }
        }

        // Count compact UTF-8 JSON, allowing Gson's HTML-safe escaping too.
        private void string(String text) {
            charge(2);
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '"' || c == '\\' || c == '\b' || c == '\f' || c == '\n' || c == '\r' || c == '\t') charge(2);
                else if (c < 32 || c == '<' || c == '>' || c == '&' || c == '=' || c == '\'' || c == '\u2028' || c == '\u2029') charge(6);
                else if (c < 128) charge(1);
                else if (c < 2048) charge(2);
                else if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                    charge(4); i++;
                } else charge(3); // Conservative for an unpaired surrogate.
            }
        }

        private void longNumber(long number) {
            charge(3 + Integer.toString((int) (number >> 32)).length() + Integer.toString((int) number).length());
        }

        private void measure(Tag tag, int depth, boolean typed) {
            visit(depth);
            if (typed) charge(20 + TYPES[tag.getId()].length()); // {"type":"…","value":…}
            if (tag instanceof CompoundTag compound) {
                charge(2);
                boolean first = true;
                for (var key : Nbt.keys(compound)) {
                    charge(first ? 1 : 2); first = false; // Colon, and comma after the first key.
                    string(key);
                    measure(compound.get(key), depth + 1, true);
                }
            } else if (tag instanceof ListTag list) {
                byte type = elementType(list);
                charge(22 + TYPES[type].length()); // Typed element list and array brackets.
                boolean first = true;
                for (var entry : elements(list, type)) {
                    if (!first) charge(1);
                    first = false;
                    measure(entry, depth + 1, false);
                }
            } else if (tag instanceof LongTag number) longNumber(longOf(number));
            else if (tag instanceof NumericTag number) charge(numberOf(number).toString().length());
            else if (tag instanceof StringTag text) string(textOf(text));
            else if (tag instanceof EndTag) charge(4);
            else {
                charge(2);
                int index = 0;
                if (tag instanceof ByteArrayTag array) for (byte number : array.getAsByteArray()) {
                    visit(depth + 1);
                    charge((index++ == 0 ? 0 : 1) + Integer.toString(number).length());
                }
                else if (tag instanceof IntArrayTag array) for (int number : array.getAsIntArray()) {
                    visit(depth + 1);
                    charge((index++ == 0 ? 0 : 1) + Integer.toString(number).length());
                }
                else if (tag instanceof LongArrayTag array) for (long number : array.getAsLongArray()) {
                    visit(depth + 1);
                    if (index++ != 0) charge(1);
                    longNumber(number);
                }
                else throw new IllegalArgumentException("Unsupported NBT tag " + tag.getId());
            }
        }
    }

    /** The tag as typed, or null when it doesn't fit what is left of the budget. */
    static JsonObject typedWithin(Tag tag, Budget budget) {
        // Native tags stay on the owning server thread between preflight and projection.
        // No JSON descendant or expanded string/array is allocated until the tag fits.
        return budget.take(tag) ? typed(tag) : null;
    }

    static JsonObject typed(Tag tag) {
        var result = new JsonObject();
        result.addProperty("type", TYPES[tag.getId()]);
        result.add("value", value(tag));
        return result;
    }

    /** Typed JSON back to NBT: the inverse of typed(). */
    static Tag tag(JsonElement node) { return tag(node, 0); }

    private static Tag tag(JsonElement node, int depth) {
        var object = node.getAsJsonObject();
        return tag(object.get("type").getAsString(), object.get("value"), depth);
    }

    private static Tag tag(String type, JsonElement value, int depth) {
        if (depth > 128) throw new IllegalStateException("nbt_depth_limit");
        switch (type) {
            case "byte": return ByteTag.valueOf(value.getAsByte());
            case "short": return ShortTag.valueOf(value.getAsShort());
            case "int": return IntTag.valueOf(value.getAsInt());
            case "long": return LongTag.valueOf(longOf(value));
            case "float": return FloatTag.valueOf(value.getAsFloat());
            case "double": return DoubleTag.valueOf(value.getAsDouble());
            case "string": return StringTag.valueOf(value.getAsString());
            case "byteArray": {
                var values = value.getAsJsonArray();
                var bytes = new byte[values.size()];
                for (int i = 0; i < bytes.length; i++) bytes[i] = values.get(i).getAsByte();
                return new ByteArrayTag(bytes);
            }
            case "intArray": {
                var values = value.getAsJsonArray();
                var ints = new int[values.size()];
                for (int i = 0; i < ints.length; i++) ints[i] = values.get(i).getAsInt();
                return new IntArrayTag(ints);
            }
            case "longArray": {
                var values = value.getAsJsonArray();
                var longs = new long[values.size()];
                for (int i = 0; i < longs.length; i++) longs[i] = longOf(values.get(i));
                return new LongArrayTag(longs);
            }
            case "list": {
                var list = new ListTag();
                var element = value.getAsJsonObject().get("type").getAsString();
                // A list mixing types comes as compounds, each other value under "", as typed() writes it.
                //? if >=1.21.5 {
                for (var entry : value.getAsJsonObject().getAsJsonArray("value")) list.addAndUnwrap(tag(element, entry, depth + 1));
                //?} else
                //for (var entry : value.getAsJsonObject().getAsJsonArray("value")) list.add(tag(element, entry, depth + 1));
                return list;
            }
            case "compound": {
                var compound = new CompoundTag();
                for (var entry : value.getAsJsonObject().entrySet()) compound.put(entry.getKey(), tag(entry.getValue(), depth + 1));
                return compound;
            }
            default: throw new IllegalStateException("unknown_nbt_type");
        }
    }

    private static long longOf(JsonElement value) {
        var words = value.getAsJsonArray();
        return ((long) words.get(0).getAsInt() << 32) | (words.get(1).getAsInt() & 0xffffffffL);
    }

    private static JsonElement value(Tag tag) {
        if (tag instanceof CompoundTag compound) {
            var result = new JsonObject();
            for (var key : Nbt.keys(compound)) result.add(key, typed(compound.get(key)));
            return result;
        }
        if (tag instanceof ListTag list) {
            var result = new JsonObject();
            byte type = elementType(list);
            result.addProperty("type", TYPES[type]);
            var values = new JsonArray();
            for (var entry : elements(list, type)) values.add(value(entry));
            result.add("value", values);
            return result;
        }
        if (tag instanceof LongTag number) return longValue(longOf(number));
        if (tag instanceof NumericTag number) return new JsonPrimitive(numberOf(number));
        if (tag instanceof StringTag string) return new JsonPrimitive(textOf(string));
        var values = new JsonArray();
        if (tag instanceof ByteArrayTag array) for (var number : array.getAsByteArray()) values.add(number);
        else if (tag instanceof IntArrayTag array) for (var number : array.getAsIntArray()) values.add(number);
        else if (tag instanceof LongArrayTag array) for (var number : array.getAsLongArray()) values.add(longValue(number));
        else if (tag instanceof EndTag) return JsonNull.INSTANCE;
        else throw new IllegalArgumentException("Unsupported NBT tag " + tag.getId());
        return values;
    }

    /** A list's element type as the game writes it: a list mixing types is written as a list of compounds. */
    private static byte elementType(ListTag list) {
        //? if >=1.21.5 {
        byte type = Tag.TAG_END;
        for (var entry : list) {
            if (type == Tag.TAG_END) type = entry.getId();
            else if (type != entry.getId()) return Tag.TAG_COMPOUND;
        }
        return type;
        //?} else
        //return list.getElementType();
    }

    /** A list's elements as the game writes them: in a list of compounds, each element that isn't one goes in one under "". */
    private static Iterable<Tag> elements(ListTag list, byte type) {
        //? if >=1.21.5 {
        if (type != Tag.TAG_COMPOUND) return list;
        var written = new java.util.ArrayList<Tag>(list.size());
        for (var entry : list) {
            if (entry instanceof CompoundTag compound && !(compound.size() == 1 && compound.contains(""))) written.add(compound);
            else { var wrapper = new CompoundTag(); wrapper.put("", entry); written.add(wrapper); }
        }
        return written;
        //?} else
        //return list;
    }

    private static long longOf(LongTag tag) {
        //? if >=1.21.5 {
        return tag.longValue();
        //?} else
        //return tag.getAsLong();
    }

    private static Number numberOf(NumericTag tag) {
        //? if >=1.21.5 {
        return tag.box();
        //?} else
        //return tag.getAsNumber();
    }

    private static String textOf(StringTag tag) {
        //? if >=1.21.5 {
        return tag.value();
        //?} else
        //return tag.getAsString();
    }

    private static JsonArray longValue(long value) {
        var result = new JsonArray();
        result.add((int) (value >> 32));
        result.add((int) value);
        return result;
    }
}
