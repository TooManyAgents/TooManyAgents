package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.DynamicOps;
import io.netty.buffer.Unpooled;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.WrittenBookContent;
import net.neoforged.neoforge.network.connection.ConnectionType;

/** Items as scripts get and give them: the game's own components, each by its codec. */
final class ScriptItems {
    private final ServerLevel level;
    private final Map<ItemStack, JsonObject> stacks = new IdentityHashMap<>();
    private int bytesUsed, metadataBytesUsed;

    ScriptItems(ServerLevel level) { this.level = level; }

    /**
     * A stack as scripts get it: its item, count and component patch in the patch's order. Each component is its own
     * codec's NBT, except that text is the text codec's NBT and stacks inside are stacks like this one; one without a
     * codec is its ordinal if an enum, else null.
     */
    JsonObject stack(ItemStack stack) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("script_item_requires_server_thread");
        var known = stacks.get(stack);
        if (known != null) return known;
        var result = write(stack, level.registryAccess().createSerializationContext(NbtOps.INSTANCE), 0);
        var written = JsonState.wire(result);
        int bytes = written.length();
        if (bytes > 1024 * 1024) throw new IllegalStateException("script_item_exceeds_1_MiB");
        bytesUsed += bytes;
        if (bytesUsed > 2 * 1024 * 1024) throw new IllegalStateException("script_inventory_exceeds_2_MiB");
        // The stack's identity, for an action that must find it unchanged, such as editing a book. The plugin keys every empty stack alike.
        if (!stack.isEmpty()) result.addProperty("key", com.google.common.hash.Hashing.sha256().hashString(written, java.nio.charset.StandardCharsets.UTF_8).toString());
        stacks.put(stack, result);
        return result;
    }

    private static JsonObject write(ItemStack stack, DynamicOps<Tag> ops, int depth) {
        if (stack.isEmpty()) return JsonState.object("count", 0);
        if (depth > 16) throw new IllegalStateException("script_item_nesting_limit");
        var components = new JsonObject();
        var removed = new JsonArray();
        var patch = stack.getComponentsPatch();
        //? if >=26.3 {
        for (var type : patch.keySet()) {
            Object value = patch.getPatch(type);
        //?} else {
        /*for (var entry : patch.entrySet()) {
            var type = entry.getKey();
            Object value = entry.getValue().orElse(null);
        *///?}
            var name = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type).toString();
            if (value == null) removed.add(name);
            else components.add(name, component(type, value, ops, depth));
        }
        return JsonState.object("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), "count", stack.getCount(),
            "components", components, "removed", removed);
    }

    @SuppressWarnings("unchecked")
    private static <T> JsonElement component(DataComponentType<T> type, Object value, DynamicOps<Tag> ops, int depth) {
        var contents = contents(value);
        if (contents != null) {
            var result = new JsonArray();
            contents.forEach(stack -> result.add(write(stack, ops, depth + 1)));
            return result;
        }
        Tag tag;
        if (value instanceof Component text) tag = ComponentSerialization.CODEC.encodeStart(ops, text).getOrThrow();
        else if (value instanceof ItemLore lore) tag = ComponentSerialization.CODEC.listOf().encodeStart(ops, lore.lines()).getOrThrow();
        else if (type.codec() == null) return value instanceof Enum<?> constant ? new JsonPrimitive(constant.ordinal()) : JsonNull.INSTANCE;
        else {
            tag = type.codec().encodeStart(ops, (T) value).getOrThrow();
            if (value instanceof WrittenBookContent book && tag instanceof CompoundTag compound)
                compound.put("pages", WrittenBookContent.pagesCodec(ComponentSerialization.CODEC).encodeStart(ops, book.pages()).getOrThrow());
        }
        return ScriptNbt.typed(tag);
    }

    /** A stack written by stack(), back as the game's: each component through the codec it was written with. */
    ItemStack read(JsonObject stack) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("script_item_requires_server_thread");
        if (stack == null) throw new IllegalStateException("invalid_item_components");
        if (JsonState.wire(stack).length() > 1024 * 1024) throw new IllegalStateException("script_item_exceeds_1_MiB");
        try { return read(stack, level.registryAccess().createSerializationContext(NbtOps.INSTANCE), 0); }
        catch (RuntimeException invalid) { throw new IllegalStateException("invalid_item_components"); }
    }

    @SuppressWarnings("unchecked")
    private static ItemStack read(JsonObject stack, DynamicOps<Tag> ops, int depth) {
        if (depth > 16) throw new IllegalStateException("script_item_nesting_limit");
        int count = stack.get("count").getAsInt();
        if (count == 0) return ItemStack.EMPTY;
        var result = new ItemStack(BuiltInRegistries.ITEM.getOptional(Identifier.parse(stack.get("item").getAsString())).orElseThrow(), count);
        for (var entry : stack.getAsJsonObject("components").entrySet()) {
            DataComponentType<?> kind = BuiltInRegistries.DATA_COMPONENT_TYPE.getOptional(Identifier.parse(entry.getKey())).orElseThrow();
            // One the game never saves, a mod's or its own, isn't set back either.
            if (kind.codec() == null) continue;
            var type = (DataComponentType<Object>) kind;
            var value = entry.getValue();
            if (value.isJsonArray()) {
                // Stacks inside, as the component's own codec saves them: a container's by slot.
                var saved = new net.minecraft.nbt.ListTag();
                int slot = 0;
                for (var inner : value.getAsJsonArray()) {
                    var item = read(inner.getAsJsonObject(), ops, depth + 1);
                    if (!item.isEmpty()) {
                        var tag = ItemStack.CODEC.encodeStart(ops, item).getOrThrow();
                        if (kind == DataComponents.CONTAINER) { var wrapped = new CompoundTag(); wrapped.putInt("slot", slot); wrapped.put("item", tag); tag = wrapped; }
                        saved.add(tag);
                    }
                    slot++;
                }
                result.set(type, type.codec().parse(ops, saved).getOrThrow());
            } else if (value.isJsonObject()) {
                var tag = ScriptNbt.tag(value);
                if (kind == DataComponents.CUSTOM_NAME || kind == DataComponents.ITEM_NAME) result.set(type, ComponentSerialization.CODEC.parse(ops, tag).getOrThrow());
                else if (kind == DataComponents.LORE) result.set(type, new ItemLore(ComponentSerialization.CODEC.listOf().parse(ops, tag).getOrThrow()));
                else if (kind == DataComponents.WRITTEN_BOOK_CONTENT && tag instanceof CompoundTag compound) {
                    var pages = WrittenBookContent.pagesCodec(ComponentSerialization.CODEC).parse(ops, compound.get("pages")).getOrThrow();
                    var rest = compound.copy();
                    rest.remove("pages");
                    var book = WrittenBookContent.CODEC.parse(ops, rest).getOrThrow();
                    result.set(type, new WrittenBookContent(book.title(), book.author(), book.generation(), pages, book.resolved()));
                } else result.set(type, type.codec().parse(ops, tag).getOrThrow());
            } else throw new IllegalStateException("component_not_settable");
        }
        for (var removed : stack.getAsJsonArray("removed"))
            result.remove(BuiltInRegistries.DATA_COMPONENT_TYPE.getOptional(Identifier.parse(removed.getAsString())).orElseThrow());
        return result;
    }

    /** The stacks a container, bundle or loaded crossbow holds, every slot of a container included. */
    private static java.util.stream.Stream<ItemStack> contents(Object value) {
        //? if >=26.3 {
        return value instanceof net.minecraft.world.item.component.ContainerComponent<?> container ? container.itemCopies() : null;
        //?} else {
        /*if (value instanceof net.minecraft.world.item.component.ItemContainerContents container) return container.stream();
        if (value instanceof net.minecraft.world.item.component.BundleContents bundle) return bundle.itemCopyStream();
        if (value instanceof net.minecraft.world.item.component.ChargedProjectiles projectiles) return projectiles.getItems().stream();
        return null;
        *///?}
    }

    void accountMetadataBytes(int count) {
        metadataBytesUsed += count;
        if (metadataBytesUsed > 2 * 1024 * 1024) throw new IllegalStateException("script_metadata_exceeds_2_MiB");
    }

    /** The bytes a stack takes in a packet, which must stay well under what disconnects a player. */
    int networkBytes(ItemStack stack) {
        var raw = Unpooled.buffer();
        try {
            ItemStack.OPTIONAL_STREAM_CODEC.encode(new RegistryFriendlyByteBuf(raw, level.registryAccess(), ConnectionType.OTHER), stack);
            return raw.readableBytes();
        } finally { raw.release(); }
    }

    static JsonObject registries(ServerLevel level) {
        var result = new JsonObject();
        result.add("items", names(BuiltInRegistries.ITEM));
        var references = new JsonObject();
        var needed = Set.of("enchantment", "potion", "mob_effect", "attribute", "block", "sound_event",
            "instrument", "trim_material", "trim_pattern", "armor_material", "banner_pattern", "jukebox_song", "worldgen/biome",
            "cat_variant", "wolf_variant", "frog_variant", "painting_variant", "villager_type", "villager_profession");
        level.registryAccess().registries().forEach(entry -> {
            if (entry.key().identifier().getNamespace().equals("minecraft") && needed.contains(entry.key().identifier().getPath()))
                references.add(entry.key().identifier().toString(), names(entry.value()));
        });
        result.add("references", references);
        return result;
    }

    private static <T> JsonArray names(Registry<T> registry) {
        var result = new JsonArray();
        for (int id = 0; id < registry.size(); id++) {
            var value = registry.byId(id);
            result.add(value == null ? null : registry.getKey(value).toString());
        }
        return result;
    }
}
