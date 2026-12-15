package toomanyagents;

import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
//? if >=26.1 {
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
//?} else {
/*import net.minecraft.core.HolderLookup;
*///?}

/** A world's record kept as one compound tag in the world's data folder, written the same on every version. */
public abstract class SavedTag extends SavedData {
    //? if >=26.1 {
    private static final Logger LOG = LogUtils.getLogger();
    /** Each record's type, made once: a world's data storage knows a record by its type's name alone. */
    private static final Map<String, SavedDataType<?>> TYPES = new ConcurrentHashMap<>();
    //?}

    /** Writes this record into tag and returns it, or returns another tag to save instead. */
    protected abstract CompoundTag write(CompoundTag tag);

    //? if <26.1 {
    /*@Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) { return write(tag); }
    *///?}

    /**
     * The world's record called name, loaded from its file, or created when it has none. A world upgraded from 1.21.1
     * reads that version's file once, its tag then carrying the file's DataVersion, so game data in it can be upgraded.
     */
    public static <T extends SavedTag> T get(MinecraftServer server, String name, Supplier<T> create, Function<CompoundTag, T> load) {
        //? if >=26.1 {
        @SuppressWarnings("unchecked")
        var type = (SavedDataType<T>) TYPES.computeIfAbsent(name, ignored -> new SavedDataType<T>(Identifier.fromNamespaceAndPath("too_many_agents", name),
            create, CompoundTag.CODEC.xmap(load, data -> data.write(new CompoundTag()))));
        // As computeIfAbsent does, but a new record is made from this server's 1.21.1 file when it has one.
        var storage = server.getDataStorage();
        T data = storage.get(type);
        if (data == null) storage.set(type, data = legacy(server, name) instanceof CompoundTag tag ? load.apply(tag) : create.get());
        return data;
        //?} else
        //return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(create, (tag, registries) -> load.apply(tag)), "too_many_agents_" + name);
    }

    //? if >=26.1 {
    /** The record 1.21.1 saved as data/too_many_agents_name.dat, or null when there is none. */
    private static @Nullable CompoundTag legacy(MinecraftServer server, String name) {
        var file = server.getWorldPath(LevelResource.DATA).resolve("too_many_agents_" + name + ".dat");
        if (!Files.exists(file)) return null;
        try {
            var root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            var data = root.getCompoundOrEmpty("data");
            if (root.get("DataVersion") instanceof Tag version) data.put("DataVersion", version.copy());
            return data;
        } catch (IOException e) {
            LOG.error("Could not read {}", file, e);
            return null;
        }
    }
    //?}
}
