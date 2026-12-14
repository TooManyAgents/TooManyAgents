package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.DynamicOps;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Rotations;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.ResourceKey;
//? if >=1.21.11 {
import net.minecraft.world.entity.npc.villager.VillagerData;
//?} else
//import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaternionfc;
import org.joml.Vector3fc;
import net.minecraft.network.syncher.EntityDataSerializer;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

/** An entity's synchronized values as scripts get them, without consuming vanilla's dirty tracking. */
final class ScriptMetadata {
    private ScriptMetadata() {}

    /**
     * The values as [key, serializer name, value] triples, the value by its Java type, and the keys not at their
     * defaults. Numbers, text and flags as themselves (a long as a string), text components and NBT as typed NBT, stacks
     * as ScriptItems writes them, block states by id, enums by ordinal, registry entries as {id, name}, and the rest by
     * their codec as typed NBT. Another mod's go by the name it registered, and only those scripts read as they are:
     * flags, numbers, text, ids, enums and registry entries.
     */
    static void write(Entity entity, JsonObject result, ScriptItems items) {
        if (!(entity.level() instanceof ServerLevel level) || !level.getServer().isSameThread())
            throw new IllegalStateException("script_metadata_requires_server_thread");
        var entries = entity.getEntityData().itemsById;
        if (entries.length > 255) throw new IllegalStateException("script_metadata_entry_limit");
        var ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        var values = new JsonArray();
        var nonDefaults = new JsonArray();
        int bytes = 0;
        for (var entry : entries) {
            if (entry == null) continue;
            var value = entry.value();
            String type = NAMES.get(value.serializer());
            if (type == null) {
                var key = net.neoforged.neoforge.registries.NeoForgeRegistries.ENTITY_DATA_SERIALIZERS.getKey(value.serializer());
                if (key == null || !plain(value.value())) continue;
                type = key.toString();
            }
            if (!entry.isSetToDefault()) nonDefaults.add(value.id());
            var triple = new JsonArray();
            triple.add(value.id());
            triple.add(type);
            var written = value(value.value(), level, ops, items);
            triple.add(written);
            values.add(triple);
            // The values' bytes; stacks count with the items.
            if (!(value.value() instanceof ItemStack))
                bytes += written.isJsonPrimitive() || written.isJsonNull() ? written.toString().length() : JsonState.wire(written).length();
        }
        items.accountMetadataBytes(bytes);
        result.add("metadata", values);
        result.add("metadataNonDefaults", nonDefaults);
    }

    private static JsonElement value(Object value, ServerLevel level, DynamicOps<Tag> ops, ScriptItems items) {
        if (value instanceof Optional<?> optional) return optional.isPresent() ? value(optional.get(), level, ops, items) : JsonNull.INSTANCE;
        if (value instanceof OptionalInt number) return number.isPresent() ? new JsonPrimitive(number.getAsInt()) : JsonNull.INSTANCE;
        if (value instanceof Boolean flag) return new JsonPrimitive(flag);
        if (value instanceof Long number) return new JsonPrimitive(Long.toString(number));
        if (value instanceof Number number) return new JsonPrimitive(number);
        if (value instanceof String text) return new JsonPrimitive(text);
        if (value instanceof UUID id) return new JsonPrimitive(id.toString());
        if (value instanceof Component text) return ScriptNbt.typed(ComponentSerialization.CODEC.encodeStart(ops, text).getOrThrow());
        if (value instanceof Tag tag) return ScriptNbt.typed(tag);
        if (value instanceof ItemStack stack) return items.stack(stack);
        if (value instanceof BlockState state) return new JsonPrimitive(Block.getId(state));
        if (value instanceof BlockPos pos) return JsonState.object("x", pos.getX(), "y", pos.getY(), "z", pos.getZ());
        if (value instanceof GlobalPos pos) return JsonState.object("dimension", pos.dimension().identifier().toString(), "position", value(pos.pos(), level, ops, items));
        //? if >=26.3 {
        if (value instanceof Rotations rotations) return JsonState.object("pitch", rotations.x(), "yaw", rotations.y(), "roll", rotations.z());
        if (value instanceof net.minecraft.world.entity.EntityReference<?> reference) return new JsonPrimitive(reference.getUUID().toString());
        if (value instanceof net.minecraft.world.item.component.ResolvableProfile profile)
            return ScriptNbt.typed(net.minecraft.world.item.component.ResolvableProfile.CODEC.encodeStart(ops, profile).getOrThrow());
        //?} else
        //if (value instanceof Rotations rotations) return JsonState.object("pitch", rotations.getX(), "yaw", rotations.getY(), "roll", rotations.getZ());
        if (value instanceof Vector3fc vector) return JsonState.object("x", vector.x(), "y", vector.y(), "z", vector.z());
        if (value instanceof Quaternionfc rotation) return JsonState.object("x", rotation.x(), "y", rotation.y(), "z", rotation.z(), "w", rotation.w());
        if (value instanceof Enum<?> constant) return new JsonPrimitive(constant.ordinal());
        if (value instanceof Holder<?> holder) {
            var key = holder.unwrapKey().orElse(null);
            if (key == null) return JsonNull.INSTANCE;
            var registry = level.registryAccess()./*? if >=1.21.2 {*/lookupOrThrow/*?} else {*//*registryOrThrow*//*?}*/(ResourceKey.<Object>createRegistryKey(key.registry()));
            return JsonState.object("id", registry.getId(holder.value()), "name", key.identifier().toString());
        }
        if (value instanceof ParticleOptions particle) {
            var tag = ParticleTypes.CODEC.encodeStart(ops, particle).getOrThrow();
            // A block particle's state by id, as block states are here.
            if (particle instanceof BlockParticleOption block && tag instanceof CompoundTag compound) compound.putInt("block_state", Block.getId(block.getState()));
            return ScriptNbt.typed(tag);
        }
        if (value instanceof VillagerData villager) return ScriptNbt.typed(VillagerData.CODEC.encodeStart(ops, villager).getOrThrow());
        if (value instanceof List<?> list) {
            var result = new JsonArray();
            for (var entry : list) result.add(value(entry, level, ops, items));
            return result;
        }
        throw new IllegalStateException("script_metadata_unknown_value: " + value.getClass().getSimpleName());
    }

    // Serializers by the names of their EntityDataSerializers fields, lowercased: ITEM_STACK is item_stack.
    private static final java.util.Map<EntityDataSerializer<?>, String> NAMES = new java.util.IdentityHashMap<>();
    static {
        for (var field : EntityDataSerializers.class.getFields())
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) && EntityDataSerializer.class.isAssignableFrom(field.getType())) {
                try { NAMES.put((EntityDataSerializer<?>) field.get(null), field.getName().toLowerCase(java.util.Locale.ROOT)); }
                catch (IllegalAccessException ignored) {}
            }
    }

    /** Whether scripts read a value as written, whatever serializer it comes from; a long is written as text, so it isn't. */
    private static boolean plain(Object value) {
        return value instanceof Boolean || value instanceof Number && !(value instanceof Long) || value instanceof String
            || value instanceof UUID || value instanceof Enum<?> || value instanceof Holder<?>;
    }
}
