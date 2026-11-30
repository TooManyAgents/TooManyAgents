package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.*;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.level.ServerLevel;

/** The native synchronized registry elements, in actual numeric ID order. */
final class ScriptRegistryData {
    private static final int MAX_ENTRIES = 16_384;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_NODES = 262_144;
    private static final int MAX_DEPTH = 64;

    private ScriptRegistryData() {}

    /** Called once at script begin, on the owning server thread. */
    static JsonArray snapshot(ServerLevel level) {
        var result = new JsonArray();
        var budget = new Budget();
        var ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        for (var key : java.util.List.of(Registries.BIOME)) {
            var descriptors = RegistryDataLoader.SYNCHRONIZED_REGISTRIES.stream()
                .filter(data -> data.key().equals(key)).toList();
            if (descriptors.size() != 1)
                throw new IllegalStateException("script_registry_codec_missing_or_ambiguous: " + key.identifier());
            result.add(encode(level, descriptors.getFirst(), ops, budget));
        }
        return result;
    }

    /**
     * Blocks beyond vanilla's with their native state IDs, properties and per-state collision boxes. Guests decode a state as
     * minStateId plus a mixed-radix index over the properties, last property fastest, so check that it holds.
     */
    static JsonArray ownBlocks(ServerLevel level) {
        var result = new JsonArray();
        // Ours, and other mods' such as those KubeJS scripts add. One that can't be described is left out: scripts see unknown blocks there.
        for (var block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            var key = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
            if (key.getNamespace().equals("minecraft")) continue;
            try { result.add(ownBlock(level, block)); }
            catch (RuntimeException | LinkageError | StackOverflowError failure) {
                if (SKIPPED.add(key)) LOG.warn("Scripts can't see the block {}: {}", key, PackChecks.message(failure));
            }
        }
        return result;
    }

    private static final java.util.Set<net.minecraft.resources.Identifier> SKIPPED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();

    private static JsonObject ownBlock(ServerLevel level, net.minecraft.world.level.block.Block block) {
        var properties = block.getStateDefinition().getProperties();
        var states = new JsonArray();
        for (var property : properties) {
            var descriptor = new JsonObject();
            descriptor.addProperty("name", property.getName());
            descriptor.addProperty("num_values", property.getPossibleValues().size());
            if (property instanceof net.minecraft.world.level.block.state.properties.BooleanProperty) {
                descriptor.addProperty("type", "bool");
            } else {
                descriptor.addProperty("type", "enum");
                var values = new JsonArray();
                for (var value : property.getPossibleValues()) values.add(valueName(property, value));
                descriptor.add("values", values);
            }
            states.add(descriptor);
        }
        var possible = block.getStateDefinition().getPossibleStates();
        int min = net.minecraft.world.level.block.Block.getId(possible.getFirst());
        var shapes = new JsonArray[possible.size()];
        for (var state : possible) {
            int index = 0;
            for (var property : properties)
                index = index * property.getPossibleValues().size() + java.util.List.copyOf(property.getPossibleValues()).indexOf(state.getValue(property));
            if (net.minecraft.world.level.block.Block.getId(state) != min + index)
                throw new IllegalStateException("block_state_ids_not_contiguous: " + state);
            var boxes = new JsonArray();
            for (var box : state.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO).toAabbs()) {
                var row = new JsonArray();
                for (double value : new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ}) row.add(value);
                boxes.add(row);
            }
            shapes[index] = boxes;
        }
        return JsonState.object("id",net.minecraft.core.registries.BuiltInRegistries.BLOCK.getId(block),
            "name",net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).toString(),
            "displayName",block.getName().getString(),
            "minStateId",min, "maxStateId",min + possible.size() - 1,
            "defaultState",net.minecraft.world.level.block.Block.getId(block.defaultBlockState()),
            "states",states, "shapes",java.util.List.of(shapes),
            "hardness",block.defaultBlockState().getDestroySpeed(level,net.minecraft.core.BlockPos.ZERO));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String valueName(net.minecraft.world.level.block.state.properties.Property property, Object value) {
        return property.getName((Comparable) value);
    }

    private static <T> JsonObject encode(ServerLevel level, RegistryDataLoader.RegistryData<T> data,
                                         DynamicOps<Tag> ops, Budget budget) {
        //? if >=1.21.2 {
        var registry = level.registryAccess().lookupOrThrow(data.key());
        //?} else
        /*var registry = level.registryAccess().registryOrThrow(data.key());*/
        if (registry.size() > MAX_ENTRIES - budget.entries)
            throw new IllegalStateException("script_registry_entry_limit");
        budget.entries += registry.size();
        var entries = new JsonArray();
        for (int id = 0; id < registry.size(); id++) {
            var value = registry.byId(id);
            if (value == null || registry.getId(value) != id || registry.getKey(value) == null)
                throw new IllegalStateException("script_registry_id_hole: " + data.key().identifier() + "/" + id);
            var key = registry.getKey(value);
            var tag = data.elementCodec().encodeStart(ops, value).getOrThrow(error ->
                new IllegalStateException("script_registry_encode_failed: " + key + ": " + error));
            if (!(tag instanceof CompoundTag))
                throw new IllegalStateException("script_registry_expected_compound: " + key);
            budget.visit(tag, 0);
            try {
                NbtIo.writeAnyTag(tag, budget.output);
            } catch (IOException error) {
                throw new IllegalStateException("script_registry_nbt_encode_failed: " + key, error);
            }
            var entry = new JsonObject();
            entry.addProperty("key", key.toString());
            entry.add("value", ScriptNbt.typed(tag));
            entries.add(entry);
        }
        var result = new JsonObject();
        result.addProperty("id", data.key().identifier().toString());
        result.add("entries", entries);
        return result;
    }

    private static final class Budget extends OutputStream {
        private int entries, bytes, nodes;
        private final DataOutputStream output = new DataOutputStream(this);

        private void visit(Tag tag, int depth) {
            if (depth > MAX_DEPTH) throw new IllegalStateException("script_registry_nbt_depth_limit");
            countNodes(1);
            if (tag instanceof CompoundTag compound) {
                for (var key : Nbt.keys(compound)) visit(compound.get(key), depth + 1);
            } else if (tag instanceof ListTag list) {
                for (var child : list) visit(child, depth + 1);
            } else if (tag instanceof ByteArrayTag array) countNodes(array.size());
            else if (tag instanceof IntArrayTag array) countNodes(array.size());
            else if (tag instanceof LongArrayTag array) countNodes(array.size());
        }

        private void countNodes(int count) {
            if (count > MAX_NODES - nodes) throw new IllegalStateException("script_registry_nbt_node_limit");
            nodes += count;
        }

        @Override public void write(int value) { countBytes(1); }
        @Override public void write(byte[] value, int offset, int length) { countBytes(length); }

        private void countBytes(int count) {
            if (count > MAX_BYTES - bytes) throw new IllegalStateException("script_registry_nbt_byte_limit");
            bytes += count;
        }
    }
}
