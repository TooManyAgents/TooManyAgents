package toomanyagents.stations;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ExtraCodecs;

/**
 * A station's portable settings and its resolved local projectId. Items omit id and agentId; saves omit projectId.
 * Blank execution fields and mob inherit BB's and the game's defaults. The area reaches radius blocks out from the block's column, and
 * up and down blocks from its layer. These are always in range here; configure() rejects out-of-range requests instead of clamping them.
 */
public record Station(String id, String name, String projectId, String projectRef, String machine, boolean worktree, String providerId, String model, String reasoningLevel,
    String serviceTier, String permissionMode, JsonObject sessionOptions, String instructions, JsonObject behaviors, int radius, int up, int down,
    String mob, String agentId) {
    public static final int MAX_NAME = 32, MAX_RADIUS = 49, MAX_HEIGHT = 99, MAX_INSTRUCTIONS = 64_000;
    private static final int MAX_FIELD = 200;
    // NBT can't write a string over 65,535 bytes, so a longer one would fail every save of the station's chunk.
    private static final int MAX_INSTRUCTION_BYTES = 65_535;
    static final Station BLANK = new Station("", "", "", "", "", false, "", "", "", "", "", new JsonObject(), "", new JsonObject(), 1, 2, 0, "", "");

    public Station {
        try { behaviors = behaviors == null ? new JsonObject() : validBehaviors(behaviors); }
        catch (IllegalArgumentException obsolete) { behaviors = new JsonObject(); }
        try { sessionOptions = sessionOptions == null ? new JsonObject() : validOptions(sessionOptions); }
        catch (IllegalArgumentException obsolete) { sessionOptions = new JsonObject(); }
        radius = Math.clamp(radius, 0, MAX_RADIUS);
        up = Math.clamp(up, 0, MAX_HEIGHT);
        down = Math.clamp(down, 0, MAX_HEIGHT);
        instructions = fitted(instructions);
    }

    /** Text cut to what NBT can save: 1 byte for most ASCII, 2 or 3 for other characters and 6 for an emoji. */
    private static String fitted(String text) {
        int bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            bytes += c != 0 && c < 0x80 ? 1 : c < 0x800 ? 2 : 3;
            // Never between the halves of an emoji.
            if (bytes > MAX_INSTRUCTION_BYTES) return text.substring(0, Character.isLowSurrogate(c) ? i - 1 : i);
        }
        return text;
    }

    /** The area's corners, block-inclusive, for a station at this block. */
    public BlockPos min(BlockPos at) { return at.offset(-radius, -down, -radius); }
    public BlockPos max(BlockPos at) { return at.offset(radius, up, radius); }

    @Override public JsonObject behaviors() { return behaviors.deepCopy(); }
    @Override public JsonObject sessionOptions() { return sessionOptions.deepCopy(); }

    private static final Codec<JsonObject> BEHAVIORS = ExtraCodecs.JSON.xmap(
        json -> json.isJsonObject() ? json.getAsJsonObject() : new JsonObject(), json -> json);

    // NBT has no booleans, so through JSON an option's true would come back as the number 1. Each value keeps its kind here.
    private static final Codec<JsonObject> OPTIONS = Codec.unboundedMap(Codec.STRING, Codec.either(Codec.BOOL, Codec.STRING)).xmap(
        map -> {
            var json = new JsonObject();
            map.forEach((id, value) -> json.add(id, value.map(JsonPrimitive::new, JsonPrimitive::new)));
            return json;
        },
        json -> {
            var map = new java.util.LinkedHashMap<String, Either<Boolean, String>>();
            for (var entry : json.entrySet()) {
                var value = entry.getValue().getAsJsonPrimitive();
                map.put(entry.getKey(), value.isBoolean() ? Either.left(value.getAsBoolean()) : Either.right(value.getAsString()));
            }
            return map;
        });

    // A codec takes at most 16 fields, so the area's are one group.
    private record Area(int radius, int up, int down) {}

    private static final MapCodec<Area> AREA = RecordCodecBuilder.mapCodec(instance -> instance.group(
        Codec.INT.optionalFieldOf("radius", BLANK.radius).forGetter(Area::radius),
        Codec.INT.optionalFieldOf("up", BLANK.up).forGetter(Area::up),
        Codec.INT.optionalFieldOf("down", BLANK.down).forGetter(Area::down)
    ).apply(instance, Area::new));

    static final Codec<Station> CODEC = toomanyagents.TooManyAgents.tolerant(RecordCodecBuilder.create(instance -> instance.group(
        Codec.STRING.optionalFieldOf("id", "").forGetter(Station::id),
        Codec.STRING.optionalFieldOf("name", "").forGetter(Station::name),
        Codec.STRING.optionalFieldOf("projectRef", "").forGetter(Station::projectRef),
        Codec.STRING.optionalFieldOf("machine", "").forGetter(Station::machine),
        Codec.BOOL.optionalFieldOf("worktree", false).forGetter(Station::worktree),
        Codec.STRING.optionalFieldOf("providerId", "").forGetter(Station::providerId),
        Codec.STRING.optionalFieldOf("model", "").forGetter(Station::model),
        Codec.STRING.optionalFieldOf("reasoningLevel", "").forGetter(Station::reasoningLevel),
        Codec.STRING.optionalFieldOf("serviceTier", "").forGetter(Station::serviceTier),
        Codec.STRING.optionalFieldOf("permissionMode", "").forGetter(Station::permissionMode),
        OPTIONS.optionalFieldOf("sessionOptions", new JsonObject()).forGetter(Station::sessionOptions),
        Codec.STRING.optionalFieldOf("instructions", "").forGetter(Station::instructions),
        BEHAVIORS.optionalFieldOf("behaviors", new JsonObject()).forGetter(Station::behaviors),
        AREA.forGetter(station -> new Area(station.radius, station.up, station.down)),
        Codec.STRING.optionalFieldOf("mob", "").forGetter(Station::mob),
        Codec.STRING.optionalFieldOf("agentId", "").forGetter(Station::agentId)
    ).apply(instance, (id, name, projectRef, machine, worktree, providerId, model, reasoningLevel, serviceTier, permissionMode, sessionOptions,
            instructions, behaviors, area, mob, agentId) -> new Station(id, name, "", projectRef, machine, worktree, providerId, model,
                reasoningLevel, serviceTier, permissionMode, sessionOptions, instructions, behaviors, area.radius(), area.up(), area.down(), mob, agentId))));

    // Project IDs are synchronized for native UI, but never saved in world or item data.
    private static final Codec<Station> NETWORK_CODEC = RecordCodecBuilder.create(instance -> instance.group(
        CODEC.fieldOf("settings").forGetter(station -> station),
        Codec.STRING.optionalFieldOf("projectId", "").forGetter(Station::projectId)
    ).apply(instance, Station::withProject));
    static final StreamCodec<ByteBuf, Station> STREAM_CODEC = ByteBufCodecs.fromCodec(NETWORK_CODEC, () -> net.minecraft.nbt.NbtAccounter.create(2_097_152));

    /** What an item carries: never an id or an occupant. */
    Station settings() { return withIdentity("", ""); }

    Station withIdentity(String id, String agentId) {
        return new Station(id, name, projectId, projectRef, machine, worktree, providerId, model, reasoningLevel, serviceTier, permissionMode, sessionOptions, instructions,
            behaviors, radius, up, down, mob, agentId);
    }

    Station withProject(String projectId) {
        return new Station(id, name, projectId, projectRef, machine, worktree, providerId, model, reasoningLevel, serviceTier, permissionMode, sessionOptions, instructions,
            behaviors, radius, up, down, mob, agentId);
    }

    Station withProjectRef(String projectRef) {
        return new Station(id, name, projectId, projectRef, machine, worktree, providerId, model, reasoningLevel, serviceTier, permissionMode, sessionOptions, instructions,
            behaviors, radius, up, down, mob, agentId);
    }

    Station withName(String name) {
        return new Station(id, name, projectId, projectRef, machine, worktree, providerId, model, reasoningLevel, serviceTier, permissionMode, sessionOptions, instructions,
            behaviors, radius, up, down, mob, agentId);
    }

    public boolean occupied() { return !agentId.isEmpty(); }

    /** What every player sees of a station: its name, area, mob and occupant. Its settings, instructions and project are its owner's. */
    Station shown() { return new Station(id, name, "", "", "", false, "", "", "", "", "", new JsonObject(), "", new JsonObject(), radius, up, down, mob, agentId); }

    /** Removes from a station's row what only its owner sees, as shown() does. */
    public static void hide(JsonObject row) { PRIVATE.forEach(row::remove); }

    private static final Set<String> PRIVATE = Set.of("projectId", "projectRef", "projectMissing", "machine", "worktree", "providerId", "model",
        "reasoningLevel", "serviceTier", "permissionMode", "sessionOptions", "instructions", "behaviors");

    /**
     * This station with a request's fields applied. Every field is optional. Names are only checked for shape here;
     * the index checks they are unique. A world project is rejected by the caller, which knows the world's projects.
     */
    Station configure(JsonObject request) {
        for (var key : request.keySet())
            if (!SETTINGS.contains(key)) throw new IllegalArgumentException("Unknown station setting: " + key + ".");
        String projectId = text(request, "projectId", this.projectId, MAX_FIELD);
        if (occupied() && !this.projectId.isEmpty() && !projectId.equals(this.projectId))
            throw new IllegalArgumentException("An occupied station's project can't change.");
        var behaviors = request.has("behaviors") ? validBehaviors(request.get("behaviors")) : this.behaviors;
        String mob = text(request, "mob", this.mob, MAX_FIELD);
        // Only a changed mob is checked: the one it has, maybe from a mod since removed, never stops the station saving.
        if (!mob.isEmpty() && !mob.equals(this.mob)) {
            var type = Identifier.tryParse(mob);
            if (type == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(type))
                throw new IllegalArgumentException("Unknown mob type: " + mob + ".");
        }
        return new Station(id, request.has("name") ? validName(text(request, "name", "", MAX_FIELD)) : name, projectId, projectRef,
            // A machine belongs to its project's setup, so a new project starts on its default.
            text(request, "machine", projectId.equals(this.projectId) ? machine : "", MAX_FIELD),
            flag(request, "worktree", projectId.equals(this.projectId) && worktree),
            text(request, "providerId", providerId, MAX_FIELD), text(request, "model", model, MAX_FIELD),
            text(request, "reasoningLevel", reasoningLevel, MAX_FIELD), text(request, "serviceTier", serviceTier, MAX_FIELD),
            text(request, "permissionMode", permissionMode, MAX_FIELD),
            request.has("sessionOptions") ? validOptions(request.get("sessionOptions")) : sessionOptions,
            text(request, "instructions", instructions, MAX_INSTRUCTIONS), behaviors,
            number(request, "radius", radius, 0, MAX_RADIUS), number(request, "up", up, 0, MAX_HEIGHT),
            number(request, "down", down, 0, MAX_HEIGHT), mob, agentId);
    }

    private static final Set<String> SETTINGS = Set.of("name", "projectId", "machine", "worktree", "providerId", "model", "reasoningLevel",
        "serviceTier", "permissionMode", "sessionOptions", "instructions", "behaviors", "radius", "up", "down", "mob");

    /**
     * Whether a character can't be in a name others read: control characters, the game's formatting sign, and the
     * invisible ones that reorder or hide text. The zero-width joiner stays: many emoji, such as
     * the astronaut, are made with it.
     */
    public static boolean unprintable(int c) {
        int type = Character.getType(c);
        return Character.isISOControl(c) || c == '§' || type == Character.FORMAT && c != 0x200D
            || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }

    /** Text without its unprintable characters (line breaks kept when asked), cut to at most max characters. */
    public static String printable(String text, int max, boolean lineBreaks) {
        if (text == null) return "";
        return text.codePoints().filter(c -> !unprintable(c) || lineBreaks && c == '\n').limit(max)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    static String validName(String name) {
        name = name.strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > MAX_NAME || name.codePoints().anyMatch(Station::unprintable))
            throw new IllegalArgumentException("Station names are 1 to " + MAX_NAME + " plain characters.");
        return name;
    }

    /** The agent's own options it pins, such as Antigravity's Mode: option ids to a value or true or false. One left out is the player's last choice. */
    static JsonObject validOptions(JsonElement value) {
        if (!value.isJsonObject() || value.getAsJsonObject().size() > 16)
            throw new IllegalArgumentException("Station sessionOptions must be an object of at most 16 options.");
        var result = new JsonObject();
        for (var entry : value.getAsJsonObject().entrySet()) {
            var option = entry.getValue();
            boolean valid = option.isJsonPrimitive() && (option.getAsJsonPrimitive().isBoolean()
                || option.getAsJsonPrimitive().isString() && !option.getAsString().isEmpty() && option.getAsString().length() <= MAX_FIELD);
            if (entry.getKey().isEmpty() || entry.getKey().length() > MAX_FIELD || !valid)
                throw new IllegalArgumentException("Station option " + entry.getKey() + " must be a value or true or false.");
            result.add(entry.getKey(), option.deepCopy());
        }
        return result;
    }

    /** Per status, one of stand, wander, follow, jump, spin, or look at the player. Returns them as knownBehaviors keeps them. */
    static JsonObject validBehaviors(JsonElement value) {
        if (!value.isJsonObject()) throw new IllegalArgumentException("Behaviors must be an object keyed by status.");
        for (var entry : value.getAsJsonObject().entrySet()) {
            if (!Set.of("working", "wants_you", "idle").contains(entry.getKey()))
                throw new IllegalArgumentException("Unknown behavior status: " + entry.getKey() + ".");
            if (behavior(entry.getValue()) == null) throw new IllegalArgumentException("Invalid " + entry.getKey()
                + " behavior: use stand, wander, follow, jump, spin, or look at your player.");
        }
        return knownBehaviors(value);
    }

    /** Only the valid behaviors of known statuses, each with only its type and target: what another player sent, made safe to keep. */
    public static JsonObject knownBehaviors(JsonElement value) {
        var result = new JsonObject();
        if (value == null || !value.isJsonObject()) return result;
        for (var status : java.util.List.of("working", "wants_you", "idle")) {
            var behavior = behavior(value.getAsJsonObject().get(status));
            if (behavior != null) result.add(status, behavior);
        }
        return result;
    }

    /** A behavior's type and target, or null when it isn't one. */
    private static JsonObject behavior(JsonElement value) {
        if (value == null || !value.isJsonObject()) return null;
        var row = value.getAsJsonObject();
        String type = stringOr(row.get("type"));
        boolean valid = switch (type) {
            case "stand", "wander", "follow", "jump", "spin" -> !row.has("target");
            case "look" -> !row.has("target") || "player".equals(stringOr(row.get("target")));
            default -> false;
        };
        if (!valid) return null;
        var result = new JsonObject();
        result.addProperty("type", type);
        if (row.has("target")) result.addProperty("target", "player");
        return result;
    }

    private static String stringOr(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    private static String text(JsonObject request, String key, String fallback, int max) {
        if (!request.has(key)) return fallback;
        var value = request.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Station " + key + " must be a string.");
        String text = value.getAsString().strip();
        boolean multiline = key.equals("instructions");
        if (text.codePointCount(0, text.length()) > max
            || text.codePoints().anyMatch(c -> Character.isISOControl(c) && !(multiline && (c == '\n' || c == '\t'))))
            throw new IllegalArgumentException("Station " + key + " must be at most " + max + " characters, with no control or formatting characters.");
        if (multiline && fitted(text).length() < text.length())
            throw new IllegalArgumentException("Station instructions are too long to save. Emoji and most non-English characters take up more room, so shorten them.");
        return text;
    }

    private static boolean flag(JsonObject request, String key, boolean fallback) {
        if (!request.has(key)) return fallback;
        var value = request.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw new IllegalArgumentException("Station " + key + " must be true or false.");
        return value.getAsBoolean();
    }

    private static int number(JsonObject request, String key, int fallback, int min, int max) {
        if (!request.has(key)) return fallback;
        var value = request.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || value.getAsDouble() != Math.rint(value.getAsDouble())
            || value.getAsDouble() < min || value.getAsDouble() > max)
            throw new IllegalArgumentException("Station " + key + " must be a whole number from " + min + " to " + max + ".");
        return value.getAsInt();
    }

    /** Every field, as tools and diagnostics show it. */
    public JsonObject json() {
        var result = new JsonObject();
        result.addProperty("id", id);
        result.addProperty("name", name);
        result.addProperty("projectId", projectId);
        result.addProperty("projectRef", projectRef);
        result.addProperty("projectMissing", !projectRef.isEmpty() && projectId.isEmpty());
        result.addProperty("machine", machine);
        result.addProperty("worktree", worktree);
        result.addProperty("providerId", providerId);
        result.addProperty("model", model);
        result.addProperty("reasoningLevel", reasoningLevel);
        result.addProperty("serviceTier", serviceTier);
        result.addProperty("permissionMode", permissionMode);
        result.add("sessionOptions", sessionOptions());
        result.addProperty("instructions", instructions);
        result.add("behaviors", behaviors());
        result.addProperty("radius", radius);
        result.addProperty("up", up);
        result.addProperty("down", down);
        result.addProperty("mob", mob);
        result.addProperty("agentId", agentId);
        return result;
    }
}
