package toomanyagents;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.logging.LogUtils;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
//? if >=1.21.6 {
import com.mojang.serialization.MapCodec;
import net.minecraft.nbt.NbtOps;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
//?}
//? if >=26.2 {
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
//?} else
//import java.util.function.Function;

/** Reads and writes saved tags the same way on every version: a missing or mistyped value reads as its fallback. */
public final class Nbt {
    private static final Logger LOG = LogUtils.getLogger();

    private Nbt() {}

    /** The string at k, or "" when there is none. */
    public static String string(CompoundTag t, String k) {
        //? if >=1.21.5 {
        return t.getStringOr(k, "");
        //?} else
        //return t.getString(k);
    }

    public static int integer(CompoundTag t, String k, int fallback) {
        //? if >=1.21.5 {
        return t.getIntOr(k, fallback);
        //?} else
        //return t.contains(k, Tag.TAG_ANY_NUMERIC) ? t.getInt(k) : fallback;
    }

    public static long longValue(CompoundTag t, String k, long fallback) {
        //? if >=1.21.5 {
        return t.getLongOr(k, fallback);
        //?} else
        //return t.contains(k, Tag.TAG_ANY_NUMERIC) ? t.getLong(k) : fallback;
    }

    public static float floatValue(CompoundTag t, String k, float fallback) {
        //? if >=1.21.5 {
        return t.getFloatOr(k, fallback);
        //?} else
        //return t.contains(k, Tag.TAG_ANY_NUMERIC) ? t.getFloat(k) : fallback;
    }

    public static double doubleValue(CompoundTag t, String k, double fallback) {
        //? if >=1.21.5 {
        return t.getDoubleOr(k, fallback);
        //?} else
        //return t.contains(k, Tag.TAG_ANY_NUMERIC) ? t.getDouble(k) : fallback;
    }

    /** A boolean saved as a byte: any nonzero number is true. */
    public static boolean flag(CompoundTag t, String k, boolean fallback) {
        //? if >=1.21.5 {
        return t.getBooleanOr(k, fallback);
        //?} else
        //return t.contains(k, Tag.TAG_ANY_NUMERIC) ? t.getBoolean(k) : fallback;
    }

    /** The compound at k, or a new empty one that isn't attached to t. */
    public static CompoundTag compound(CompoundTag t, String k) {
        return t.get(k) instanceof CompoundTag c ? c : new CompoundTag();
    }

    /** The list at k, or a new empty one. Its elements may be of any type, so filter them by type. */
    public static ListTag list(CompoundTag t, String k) {
        return t.get(k) instanceof ListTag l ? l : new ListTag();
    }

    /** The compounds in the list at k. */
    public static Stream<CompoundTag> compounds(CompoundTag t, String k) {
        return list(t, k).stream().filter(CompoundTag.class::isInstance).map(CompoundTag.class::cast);
    }

    public static Set<String> keys(CompoundTag t) {
        //? if >=1.21.5 {
        return t.keySet();
        //?} else
        //return t.getAllKeys();
    }

    /** The int array at k, or an empty one. */
    public static int[] ints(CompoundTag t, String k) {
        return t.get(k) instanceof IntArrayTag a ? a.getAsIntArray() : new int[0];
    }

    public static byte[] bytes(CompoundTag t, String k) {
        return t.get(k) instanceof ByteArrayTag a ? a.getAsByteArray() : new byte[0];
    }

    public static long[] longs(CompoundTag t, String k) {
        return t.get(k) instanceof LongArrayTag a ? a.getAsLongArray() : new long[0];
    }

    /** A UUID as four ints, the format vanilla uses. */
    public static Tag uuid(UUID id) {
        return new IntArrayTag(UUIDUtil.uuidToIntArray(id));
    }

    public static @Nullable UUID uuid(@Nullable Tag tag) {
        return tag instanceof IntArrayTag ints && ints.size() == 4 ? UUIDUtil.uuidFromIntArray(ints.getAsIntArray()) : null;
    }

    public static void putUuid(CompoundTag t, String k, UUID id) {
        t.put(k, uuid(id));
    }

    public static @Nullable UUID uuid(CompoundTag t, String k) {
        return uuid(t.get(k));
    }

    /** A block position as three ints, the format vanilla uses. */
    public static Tag pos(BlockPos p) {
        return new IntArrayTag(new int[] {p.getX(), p.getY(), p.getZ()});
    }

    public static Optional<BlockPos> pos(CompoundTag t, String k) {
        return t.get(k) instanceof IntArrayTag ints && ints.size() == 3
            ? Optional.of(new BlockPos(ints.getAsIntArray()[0], ints.getAsIntArray()[1], ints.getAsIntArray()[2])) : Optional.empty();
    }

    /** An item stack, an empty one as an empty compound. */
    public static Tag item(HolderLookup.Provider r, ItemStack s) {
        //? if >=1.21.6 {
        return ItemStack.OPTIONAL_CODEC.encodeStart(r.createSerializationContext(NbtOps.INSTANCE), s).getOrThrow();
        //?} else
        //return s.saveOptional(r);
    }

    /** The item stack in t, or an empty one when t is missing or unreadable. */
    public static ItemStack item(HolderLookup.Provider r, @Nullable Tag t) {
        if (!(t instanceof CompoundTag c)) return ItemStack.EMPTY;
        //? if >=1.21.6 {
        if (c.isEmpty()) return ItemStack.EMPTY;
        return ItemStack.CODEC.parse(r.createSerializationContext(NbtOps.INSTANCE), c)
            .resultOrPartial(error -> LOG.error("Tried to load invalid item: '{}'", error)).orElse(ItemStack.EMPTY);
        //?} else
        //return ItemStack.parseOptional(r, c);
    }

    /** Everything the entity saves of itself, without its id or passengers. */
    public static CompoundTag save(Entity e) {
        //? if >=1.21.6 {
        var out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, e.registryAccess());
        e.saveWithoutId(out);
        return out.buildResult();
        //?} else
        //return e.saveWithoutId(new CompoundTag());
    }

    /** Loads the entity from what save gave, as changed since. */
    public static void load(Entity e, CompoundTag t) {
        //? if >=1.21.6 {
        e.load(TagValueInput.create(ProblemReporter.DISCARDING, e.registryAccess(), t));
        //?} else
        //e.load(t);
    }

    /** The tag a text writes, as a tag's toString does; empty when the text isn't one. */
    public static CompoundTag parse(String text) {
        try { return TagParser./*? if >=1.21.5 {*/parseCompoundFully/*?} else {*//*parseTag*//*?}*/(text); }
        catch (CommandSyntaxException notATag) { return new CompoundTag(); }
    }

    /** The entity with its id and passengers, as chunks save it, or null when it isn't saved (a passenger, or removed). */
    public static @Nullable CompoundTag saveEntity(Entity e) {
        //? if >=1.21.6 {
        var out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, e.registryAccess());
        return e.save(out) ? out.buildResult() : null;
        //?} else {
        /*var tag = new CompoundTag();
        return e.save(tag) ? tag : null;
        *///?}
    }

    /**
     * The entity saved in t, with its passengers, not yet added to the level; null when its type is unknown or not
     * enabled. Unlike loading a chunk on 26.3, a monster loads in peaceful too.
     */
    public static @Nullable Entity loadEntity(CompoundTag t, ServerLevel l) {
        //? if >=26.2 {
        return EntityType.loadEntityRecursive(t, l, new EntitySpawnRequest(EntitySpawnReason.LOAD, true),
            e -> e.getType().isEnabled(l.enabledFeatures()) ? e : null);
        //?} else
        //return EntityType.loadEntityRecursive(t, l, Function.identity());
    }

    //? if >=1.21.6 {
    private static final MapCodec<CompoundTag> WHOLE = MapCodec.assumeMapUnsafe(CompoundTag.CODEC);

    /** Everything in, as one tag, for loading written for tags (a block entity's loadAdditional). */
    public static CompoundTag read(ValueInput in) {
        return in.read(WHOLE).orElseGet(CompoundTag::new);
    }

    /** Writes each entry of tag into out, for saving written for tags (a block entity's saveAdditional). */
    public static void write(ValueOutput out, CompoundTag tag) {
        out.store(WHOLE, tag);
    }
    //?}
}
