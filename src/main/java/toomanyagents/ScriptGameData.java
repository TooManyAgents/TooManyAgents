package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ambient.AmbientCreature;
import net.minecraft.world.entity.animal.Animal;
//? if >=26.1 {
import net.minecraft.world.entity.animal.fish.WaterAnimal;
//?} else
//import net.minecraft.world.entity.animal.WaterAnimal;
import net.minecraft.world.entity.ai.attributes.RangedAttribute;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.AirBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

/**
 * The game's static tables in minecraft-data's shapes, as scripts read them: blocks and their shapes, items, foods,
 * enchantments, effects, attributes, entities, particles, instruments, tool materials, biomes, language, and the
 * block and entity loot tables as the game has them (the plugin flattens those). Each field follows the rule
 * minecraft-data's generator uses, so the same game gives the same tables. Built once per server registry state.
 */
final class ScriptGameData {
    private ScriptGameData() {}

    /** Server thread. */
    static JsonObject build(ServerLevel level) {
        var en = english();
        var materials = materials();
        var stacks = new ArrayList<ItemStack>();
        for (var item : BuiltInRegistries.ITEM) stacks.add(item.getDefaultInstance());
        var blocks = new ArrayList<Block>();
        for (var block : BuiltInRegistries.BLOCK) if (contiguous(block)) blocks.add(block);
        var result = new JsonObject();
        result.add("blocksArray", blocks(level, en, materials, blocks, stacks));
        result.add("blockCollisionShapes", shapes(blocks));
        result.add("itemsArray", items(level, en, stacks));
        result.add("foodsArray", foods(en));
        result.add("enchantmentsArray", enchantments(level, en));
        result.add("effectsArray", effects(en));
        result.add("attributesArray", attributes());
        result.add("entitiesArray", entities(level, en));
        result.add("particlesArray", named(BuiltInRegistries.PARTICLE_TYPE));
        var instruments = new JsonArray();
        for (var instrument : NoteBlockInstrument.values()) instruments.add(JsonState.object("id", instrument.ordinal(), "name", instrument.getSerializedName()));
        result.add("instrumentsArray", instruments);
        result.add("materials", toolSpeeds());
        result.add("biomesArray", biomes(level, en));
        // As the file has them: the game's own loading turns %d into %s.
        var language = new JsonObject();
        try (var stream = Language.class.getResourceAsStream("/assets/minecraft/lang/en_us.json")) {
            if (stream != null) language = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (java.io.IOException | RuntimeException ignored) {}
        modEnglish(level.getServer(), language);
        result.add("language", language);
        result.add("blockLoot", loot(level, BuiltInRegistries.BLOCK, Block::getLootTable, "blocks/"));
        result.add("entityLoot", loot(level, BuiltInRegistries.ENTITY_TYPE, EntityType::getDefaultLootTable, "entities/"));
        return result;
    }

    /** Other mods' English, as their files have it, for keys vanilla's doesn't have, so their messages read as text. */
    private static void modEnglish(net.minecraft.server.MinecraftServer server, JsonObject language) {
        // Language files are client resources, which the server's own resource manager doesn't read; closing this one
        // would close the server's packs.
        var resources = new net.minecraft.server.packs.resources.MultiPackResourceManager(net.minecraft.server.packs.PackType.CLIENT_RESOURCES,
            server.getServerResources().resourceManager().listPacks().toList());
        var mods = new HashMap<String, String>();
        for (var namespace : resources.getNamespaces()) {
            if (namespace.equals("minecraft")) continue;
            // Lowest pack first, so a pack above a mod has the last word, as in the game.
            for (var file : resources.getResourceStack(Identifier.fromNamespaceAndPath(namespace, "lang/en_us.json"))) {
                // A file that can't be read leaves its mod's keys out, not the rest.
                try (var reader = file.openAsReader()) {
                    for (var entry : com.google.gson.JsonParser.parseReader(reader).getAsJsonObject().entrySet())
                        if (entry.getValue().isJsonPrimitive() && entry.getValue().getAsJsonPrimitive().isString()) mods.put(entry.getKey(), entry.getValue().getAsString());
                } catch (java.io.IOException | com.google.gson.JsonParseException | IllegalStateException unreadable) {}
            }
        }
        mods.forEach((key, text) -> { if (!language.has(key)) language.addProperty(key, text); });
    }

    // Vanilla's names in English, whatever language the player has chosen; other mods' as the game has them.
    private static final Map<String, String> VANILLA_ENGLISH = load("/assets/minecraft/lang/en_us.json");

    private static Map<String, String> load(String resource) {
        var map = new HashMap<String, String>();
        try (InputStream stream = Language.class.getResourceAsStream(resource)) {
            if (stream != null) Language.loadFromJson(stream, map::put);
        } catch (java.io.IOException | RuntimeException ignored) {}
        return map;
    }

    private static Map<String, String> english() {
        var en = new HashMap<>(VANILLA_ENGLISH);
        try (InputStream stream = ScriptGameData.class.getResourceAsStream("/assets/too_many_agents/lang/en_us.json")) {
            if (stream != null) Language.loadFromJson(stream, en::put);
        } catch (java.io.IOException | RuntimeException ignored) {}
        return en;
    }

    private static String translate(Map<String, String> en, String key) {
        return en.getOrDefault(key, Language.getInstance().getOrDefault(key));
    }

    /** minecraft names go by their path, as in minecraft-data; other mods' by their full id. */
    static String name(Identifier id) { return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString(); }

    private static <T> JsonArray named(Registry<T> registry) {
        var result = new JsonArray();
        for (var value : registry) result.add(JsonState.object("id", registry.getId(value), "name", name(registry.getKey(value))));
        return result;
    }

    private static <T> Registry<T> dynamic(ServerLevel level, ResourceKey<? extends Registry<T>> key) {
        //? if >=1.21.2 {
        return level.registryAccess().lookupOrThrow(key);
        //?} else
        //return level.registryAccess().registryOrThrow(key);
    }

    // Blocks

    private record Material(String name, Predicate<BlockState> test) {}

    // Tools are the items whose mining speed counts in a material.
    private static boolean tool(Item item) {
        //? if >=1.21.5 {
        return item.components().has(DataComponents.TOOL);
        //?} else
        //return item instanceof net.minecraft.world.item.DiggerItem;
    }

    private static boolean sword(Item item) {
        //? if >=1.21.5 {
        return tool(item) && BuiltInRegistries.ITEM.getKey(item).getPath().contains("sword");
        //?} else
        //return item instanceof net.minecraft.world.item.SwordItem;
    }

    /** The block tags a tool has rules for, each with its rule's speed, else the tool's tier speed. */
    private static Map<TagKey<Block>, Float> toolTags(Item item) {
        var tags = new LinkedHashMap<TagKey<Block>, Float>();
        var component = item.components().get(DataComponents.TOOL);
        if (component != null) for (var rule : component.rules())
            rule.blocks().unwrapKey().ifPresent(tag -> tags.putIfAbsent(tag, rule.speed().orElseGet(() -> tierSpeed(item))));
        return tags;
    }

    private static final List<List<String>> COMPOSITES = List.of(
        List.of("plant", "mineable/axe"), List.of("gourd", "mineable/axe"), List.of("sword_instantly_mines", "mineable/axe"),
        List.of("leaves", "mineable/hoe"), List.of("leaves", "mineable/axe", "mineable/hoe"), List.of("vine_or_glow_lichen", "plant", "mineable/axe"));

    /** The materials a block's default state may fall in, as minecraft-data's generator orders them: composites first. */
    private static List<Material> materials() {
        var result = new ArrayList<Material>();
        result.add(new Material("vine_or_glow_lichen", state -> state.is(Blocks.VINE) || state.is(Blocks.GLOW_LICHEN)));
        result.add(new Material("coweb", state -> state.is(Blocks.COBWEB)));
        result.add(new Material("leaves", state -> state.is(BlockTags.LEAVES)));
        result.add(new Material("wool", state -> state.is(BlockTags.WOOL)));
        result.add(new Material("gourd", state -> state.is(Blocks.MELON) || state.is(Blocks.PUMPKIN) || state.is(Blocks.JACK_O_LANTERN)));
        result.add(new Material("plant", state -> state.is(BlockTags.SWORD_EFFICIENT)));
        // Before 1.21.5's sword_instantly_mines tag, a sword cut bamboo at once by NeoForge's sword dig ability.
        //? if <1.21.5
        //result.add(new Material("sword_instantly_mines", state -> state.is(Blocks.BAMBOO) || state.is(Blocks.BAMBOO_SAPLING)));
        var seen = new java.util.HashSet<String>();
        for (var item : BuiltInRegistries.ITEM) {
            if (!tool(item)) continue;
            for (var tag : toolTags(item).keySet())
                if (seen.add(tag.location().getPath())) result.add(new Material(tag.location().getPath(), state -> state.is(tag)));
        }
        for (var names : COMPOSITES) {
            var parts = names.stream().map(name -> result.stream().filter(m -> m.name().equals(name)).findFirst().orElseThrow()).toList();
            result.addFirst(new Material(String.join(";", names), state -> parts.stream().allMatch(part -> part.test().test(state))));
        }
        return result;
    }

    private static String material(BlockState state, List<Material> materials) {
        return materials.stream().filter(material -> material.test().test(state)).findFirst().map(Material::name).orElse("default");
    }

    /** Each material's tools by item id with their speed, as minecraft-data has them, with shears and swords on their own. */
    private static JsonObject toolSpeeds() {
        var speeds = new LinkedHashMap<String, Map<Item, Float>>();
        speeds.put("default", new LinkedHashMap<>());
        var leaves = new LinkedHashMap<Item, Float>(); var coweb = new LinkedHashMap<Item, Float>();
        var plant = new LinkedHashMap<Item, Float>(); var gourd = new LinkedHashMap<Item, Float>();
        speeds.put("leaves", leaves); speeds.put("coweb", coweb); speeds.put("plant", plant); speeds.put("gourd", gourd);
        leaves.put(Items.SHEARS, 15f); coweb.put(Items.SHEARS, 15f);
        speeds.put("vine_or_glow_lichen", new LinkedHashMap<>(Map.of(Items.SHEARS, 2f)));
        speeds.put("wool", new LinkedHashMap<>(Map.of(Items.SHEARS, 5f)));
        for (var item : BuiltInRegistries.ITEM) {
            if (tool(item)) toolTags(item).forEach((tag, speed) ->
                speeds.computeIfAbsent(tag.location().getPath(), key -> new LinkedHashMap<>()).put(item, speed));
            if (sword(item)) {
                coweb.put(item, 15f); plant.put(item, 1.5f); leaves.put(item, 1.5f); gourd.put(item, 1.5f);
                //? if <1.21.5
                //speeds.computeIfAbsent("sword_instantly_mines", key -> new LinkedHashMap<>()).put(item, Float.MAX_VALUE);
            }
        }
        for (var names : COMPOSITES) {
            var combined = new LinkedHashMap<Item, Float>();
            for (var name : names) combined.putAll(speeds.getOrDefault(name, Map.of()));
            speeds.put(String.join(";", names), combined);
        }
        var result = new JsonObject();
        speeds.forEach((material, tools) -> {
            var row = new JsonObject();
            tools.forEach((item, speed) -> row.addProperty(Integer.toString(BuiltInRegistries.ITEM.getId(item)), speed));
            result.add(material, row);
        });
        return result;
    }

    private static final Map<String, Float> TIERS = Map.of("wooden", 2f, "stone", 4f, "iron", 6f, "diamond", 8f, "netherite", 9f, "golden", 12f, "copper", 5f);

    private static float tierSpeed(Item item) {
        var path = BuiltInRegistries.ITEM.getKey(item).getPath();
        for (var tier : TIERS.entrySet()) if (path.startsWith(tier.getKey())) return tier.getValue();
        return 1f;
    }

    /** stacks: each item's default stack, which nothing changes. */
    private static JsonArray blocks(ServerLevel level, Map<String, String> en, List<Material> materials, List<Block> blocks, List<ItemStack> stacks) {
        var result = new JsonArray();
        for (var block : blocks) {
            var states = block.getStateDefinition().getPossibleStates();
            var state = block.defaultBlockState();
            var tools = stacks.stream().filter(stack -> stack.isCorrectToolForDrops(state)).toList();
            var row = JsonState.object("id", BuiltInRegistries.BLOCK.getId(block), "name", name(BuiltInRegistries.BLOCK.getKey(block)),
                "displayName", translate(en, block.getDescriptionId()), "hardness", block.defaultDestroyTime(),
                "resistance", block.getExplosionResistance(), "stackSize", block.asItem().getDefaultMaxStackSize(),
                "diggable", block.defaultDestroyTime() != -1f && !(block instanceof AirBlock),
                "material", material(state, materials), "transparent", !state.canOcclude(), "emitLight", state.getLightEmission(),
                //? if >=1.21.2 {
                "filterLight", state.getLightDampening(),
                //?} else
                //"filterLight", state.getLightBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO),
                "defaultState", Block.getId(state), "minStateId", Block.getId(states.getFirst()), "maxStateId", Block.getId(states.getLast()));
            var properties = new JsonArray();
            for (var property : block.getStateDefinition().getProperties()) properties.add(property(property));
            row.add("states", properties);
            if (state.requiresCorrectToolForDrops()) {
                var harvest = new JsonObject();
                for (var tool : tools) harvest.addProperty(Integer.toString(BuiltInRegistries.ITEM.getId(tool.getItem())), true);
                row.add("harvestTools", harvest);
            }
            var drops = new JsonArray();
            for (var stack : drops(level, state, tools.isEmpty() ? ItemStack.EMPTY : tools.getFirst().copy()))
                drops.add(BuiltInRegistries.ITEM.getId(stack.getItem()));
            row.add("drops", drops);
            row.addProperty("boundingBox", state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() ? "empty" : "block");
            result.add(row);
        }
        return result;
    }

    /** Scripts read a state as minStateId plus a mixed-radix index over the properties, last property fastest: a block that breaks that is left out. */
    private static boolean contiguous(Block block) {
        var properties = List.copyOf(block.getStateDefinition().getProperties());
        var values = properties.stream().map(property -> List.<Object>copyOf(property.getPossibleValues())).toList();
        var states = block.getStateDefinition().getPossibleStates();
        int min = Block.getId(states.getFirst());
        for (var state : states) {
            int index = 0;
            for (int i = 0; i < properties.size(); i++)
                index = index * values.get(i).size() + values.get(i).indexOf(state.getValue(properties.get(i)));
            if (Block.getId(state) != min + index) return false;
        }
        return true;
    }

    private static <T extends Comparable<T>> JsonObject property(Property<T> property) {
        String type = property instanceof BooleanProperty ? "bool" : property instanceof IntegerProperty ? "int" : property instanceof EnumProperty<?> ? "enum"
            : com.google.common.base.CaseFormat.UPPER_CAMEL.to(com.google.common.base.CaseFormat.LOWER_UNDERSCORE, property.getClass().getSimpleName().replace("Property", ""));
        var row = JsonState.object("name", property.getName(), "type", type, "num_values", property.getPossibleValues().size());
        if (!(property instanceof BooleanProperty)) {
            var values = new JsonArray();
            for (var value : property.getPossibleValues()) values.add(property.getName(value));
            row.add("values", values);
        }
        return row;
    }

    /** What one roll of the block's loot table gives, mined with the tool. */
    private static List<ItemStack> drops(ServerLevel level, BlockState state, ItemStack tool) {
        try {
            var key = lootTable(state.getBlock().getLootTable());
            if (key == null) return List.of();
            var params = new LootParams.Builder(level).withParameter(LootContextParams.BLOCK_STATE, state)
                .withParameter(LootContextParams.ORIGIN, Vec3.ZERO).withParameter(LootContextParams.TOOL, tool).create(LootContextParamSets.BLOCK);
            return level.getServer().reloadableRegistries().getLootTable(key).getRandomItems(params, RandomSource.create(1));
        } catch (RuntimeException failure) { return List.of(); }
    }

    //? if >=1.21.2 {
    private static ResourceKey<LootTable> lootTable(Optional<ResourceKey<LootTable>> key) { return key.orElse(null); }
    //?} else
    //private static ResourceKey<LootTable> lootTable(ResourceKey<LootTable> key) { return key; }

    /** Each block's collision boxes per state, by shape: a block whose states share one names it alone. */
    private static JsonObject shapes(List<Block> contiguous) {
        var ids = new HashMap<String, Integer>();
        var shapes = new JsonObject();
        var blocks = new JsonObject();
        for (var block : contiguous) {
            var indices = new ArrayList<Integer>();
            for (var state : block.getStateDefinition().getPossibleStates()) {
                var boxes = new JsonArray();
                state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).forAllBoxes((x1, y1, z1, x2, y2, z2) -> {
                    var box = new JsonArray();
                    for (double value : new double[] {x1, y1, z1, x2, y2, z2}) box.add(value);
                    boxes.add(box);
                });
                var id = ids.computeIfAbsent(boxes.toString(), key -> { shapes.add(Integer.toString(ids.size()), boxes); return ids.size(); });
                indices.add(id);
            }
            var name = name(BuiltInRegistries.BLOCK.getKey(block));
            if (indices.stream().distinct().count() == 1) blocks.addProperty(name, indices.getFirst());
            else { var row = new JsonArray(); indices.forEach(row::add); blocks.add(name, row); }
        }
        return JsonState.object("blocks", blocks, "shapes", shapes);
    }

    // Items

    private static JsonArray items(ServerLevel level, Map<String, String> en, List<ItemStack> stacks) {
        var enchantments = dynamic(level, Registries.ENCHANTMENT);
        var result = new JsonArray();
        for (var stack : stacks) {
            var item = stack.getItem();
            var holder = BuiltInRegistries.ITEM.wrapAsHolder(item);
            var row = JsonState.object("id", BuiltInRegistries.ITEM.getId(item), "name", name(BuiltInRegistries.ITEM.getKey(item)),
                "displayName", translate(en, item.getDescriptionId()), "stackSize", item.getDefaultMaxStackSize());
            var categories = new JsonArray();
            for (var enchantment : enchantments) {
                var supported = enchantment.definition().supportedItems();
                if (supported.contains(holder)) {
                    var category = new JsonPrimitive(category(supported));
                    if (!categories.contains(category)) categories.add(category);
                }
            }
            if (!categories.isEmpty()) row.add("enchantCategories", categories);
            if (item.components().has(DataComponents.MAX_DAMAGE)) {
                var repairs = new JsonArray();
                for (var other : stacks) if (repairs(stack, other)) repairs.add(name(BuiltInRegistries.ITEM.getKey(other.getItem())));
                if (!repairs.isEmpty()) row.add("repairWith", repairs);
                row.addProperty("maxDurability", item.components().get(DataComponents.MAX_DAMAGE));
            }
            result.add(row);
        }
        return result;
    }

    private static boolean repairs(ItemStack stack, ItemStack with) {
        //? if >=1.21.2 {
        return stack.isValidRepairItem(with);
        //?} else
        //return stack.getItem().isValidRepairItem(stack, with);
    }

    private static String category(HolderSet<Item> items) {
        // enchantable/sword is sword; a datapack's tag may have no folder.
        return items.unwrapKey().map(tag -> tag.location().getPath().substring(tag.location().getPath().lastIndexOf('/') + 1)).orElse("");
    }

    private static JsonArray foods(Map<String, String> en) {
        var result = new JsonArray();
        for (var item : BuiltInRegistries.ITEM) {
            var food = item.components().get(DataComponents.FOOD);
            if (food == null) continue;
            float points = food.nutrition(), saturation = food.saturation();
            result.add(JsonState.object("id", BuiltInRegistries.ITEM.getId(item), "name", name(BuiltInRegistries.ITEM.getKey(item)),
                "stackSize", item.getDefaultMaxStackSize(), "displayName", translate(en, item.getDescriptionId()),
                "foodPoints", points, "saturation", saturation, "effectiveQuality", points + saturation, "saturationRatio", saturation / points));
        }
        return result;
    }

    private static JsonArray enchantments(ServerLevel level, Map<String, String> en) {
        var registry = dynamic(level, Registries.ENCHANTMENT);
        var result = new JsonArray();
        for (var enchantment : registry) {
            var holder = registry.wrapAsHolder(enchantment);
            var exclude = new JsonArray();
            for (var other : registry) if (other != enchantment && !Enchantment.areCompatible(holder, registry.wrapAsHolder(other))) exclude.add(name(registry.getKey(other)));
            var definition = enchantment.definition();
            result.add(JsonState.object("id", registry.getId(enchantment), "name", name(registry.getKey(enchantment)),
                "displayName", enchantment.description().getContents() instanceof TranslatableContents text ? translate(en, text.getKey()) : enchantment.description().getString(),
                "maxLevel", enchantment.getMaxLevel(), "minCost", cost(definition.minCost()), "maxCost", cost(definition.maxCost()),
                "treasureOnly", holder.is(EnchantmentTags.TREASURE), "curse", holder.is(EnchantmentTags.CURSE), "exclude", exclude,
                "category", category(definition.supportedItems()), "weight", definition.weight(),
                "tradeable", holder.is(EnchantmentTags.TRADEABLE), "discoverable", holder.is(EnchantmentTags.ON_RANDOM_LOOT)));
        }
        return result;
    }

    /** A cost is a * level + b. */
    private static JsonObject cost(Enchantment.Cost cost) {
        return JsonState.object("a", cost.perLevelAboveFirst(), "b", cost.base() - cost.perLevelAboveFirst());
    }

    private static JsonArray effects(Map<String, String> en) {
        var result = new JsonArray();
        for (MobEffect effect : BuiltInRegistries.MOB_EFFECT) {
            var key = BuiltInRegistries.MOB_EFFECT.getKey(effect);
            // Vanilla's as Mineflayer names them, Haste; another mod's by its id, so it can't take a vanilla name.
            var name = new StringBuilder();
            if (key.getNamespace().equals("minecraft")) {
                for (var word : key.getPath().split("_")) if (!word.isEmpty()) name.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
            } else name.append(key);
            result.add(JsonState.object("id", BuiltInRegistries.MOB_EFFECT.getId(effect), "name", name.toString(),
                "displayName", translate(en, effect.getDescriptionId()), "type", effect.isBeneficial() ? "good" : "bad"));
        }
        return result;
    }

    /**
     * Vanilla's, named in camel case without 1.21.1's generic prefix: generic.max_health is maxHealth, player.block_break_speed
     * playerBlockBreakSpeed. NeoForge's own are left out, as minecraft-data has them.
     */
    private static JsonArray attributes() {
        var result = new JsonArray();
        for (var attribute : BuiltInRegistries.ATTRIBUTE) {
            var id = BuiltInRegistries.ATTRIBUTE.getKey(attribute);
            if (!id.getNamespace().equals("minecraft")) continue;
            var words = id.getPath().replaceFirst("^generic\\.", "").replace('.', '_').split("_");
            var name = new StringBuilder(words[0]);
            for (int i = 1; i < words.length; i++) name.append(Character.toUpperCase(words[i].charAt(0))).append(words[i].substring(1));
            var row = JsonState.object("name", name.toString(), "resource", id.toString());
            if (attribute instanceof RangedAttribute ranged) { row.addProperty("min", ranged.getMinValue()); row.addProperty("max", ranged.getMaxValue()); }
            row.addProperty("default", attribute.getDefaultValue());
            result.add(row);
        }
        return result;
    }

    // Entities

    private static JsonArray entities(ServerLevel level, Map<String, String> en) {
        var result = new JsonArray();
        for (var type : BuiltInRegistries.ENTITY_TYPE) {
            int id = BuiltInRegistries.ENTITY_TYPE.getId(type);
            var name = name(BuiltInRegistries.ENTITY_TYPE.getKey(type));
            boolean player = name.equals("player");
            Entity entity = null;
            try { if (!player) entity = Compat.create(type, level); } catch (RuntimeException | LinkageError ignored) {}
            var row = JsonState.object("id", id, "internalId", id, "name", name,
                "displayName", translate(en, type.getDescriptionId()), "width", type.getDimensions().width(), "height", type.getDimensions().height(),
                "type", player ? "player" : entity == null ? "unknown" : kind(entity.getClass()),
                "category", player || entity == null ? "UNKNOWN" : CATEGORIES.getOrDefault(name, category(entity.getClass())));
            if (entity != null || player) row.add("metadataKeys", metadataKeys(player ? Player.class : entity.getClass()));
            if (entity != null) entity.discard();
            result.add(row);
        }
        return result;
    }

    private static String kind(Class<?> type) {
        if (WaterAnimal.class.isAssignableFrom(type)) return "water_creature";
        if (Animal.class.isAssignableFrom(type)) return "animal";
        if (Monster.class.isAssignableFrom(type)) return "hostile";
        if (AmbientCreature.class.isAssignableFrom(type)) return "ambient";
        if (Enemy.class.isAssignableFrom(type)) return "mob";
        if (AgeableMob.class.isAssignableFrom(type)) return "passive";
        if (Mob.class.isAssignableFrom(type)) return "mob";
        if (LivingEntity.class.isAssignableFrom(type)) return "living";
        if (Projectile.class.isAssignableFrom(type)) return "projectile";
        return "other";
    }

    // minecraft-data files entities by their class's package in Fabric's names, where these differ from the game's own.
    private static final Map<String, String> CATEGORIES = new HashMap<>();
    static {
        for (var name : List.of("bat", "glow_squid", "strider")) CATEGORIES.put(name, "Passive mobs");
        for (var name : List.of("skeleton_horse", "zombie_horse", "evoker_fangs")) CATEGORIES.put(name, "Hostile mobs");
        for (var name : List.of("end_crystal", "block_display", "item_display", "text_display", "interaction")) CATEGORIES.put(name, "Immobile");
        CATEGORIES.put("eye_of_ender", "UNKNOWN");
    }

    private static String category(Class<?> type) {
        var pkg = type.getPackageName().replaceFirst("^net\\.minecraft\\.world\\.entity\\.?", "");
        var top = pkg.split("\\.")[0];
        return switch (top) {
            case "decoration" -> "Immobile";
            case "boss", "monster" -> "Hostile mobs";
            case "projectile" -> "Projectiles";
            case "animal", "npc" -> "Passive mobs";
            case "vehicle" -> "Vehicles";
            default -> "UNKNOWN";
        };
    }

    // The names of a class's synchronized values in index order, from their fields: DATA_HEALTH_ID is health, ID_FLAGS
    // flags, DATA_TRUSTED_ID_0 trusted_0.
    private static JsonArray metadataKeys(Class<?> type) {
        var names = new TreeMap<Integer, String>();
        for (; type != null && Entity.class.isAssignableFrom(type); type = type.getSuperclass())
            for (var field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) || !EntityDataAccessor.class.isAssignableFrom(field.getType())) continue;
                try {
                    field.setAccessible(true);
                    var name = field.getName().replaceFirst("^DATA_", "").replaceFirst("^ID_", "").replaceFirst("_ID$", "").replace("_ID_", "_");
                    names.put(((EntityDataAccessor<?>) field.get(null)).id(), name.toLowerCase(java.util.Locale.ROOT));
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
        var result = new JsonArray();
        names.values().forEach(result::add);
        return result;
    }

    // Biomes: what the game's biome codec doesn't say, as minecraft-data has it.

    private static JsonArray biomes(ServerLevel level, Map<String, String> en) {
        var registry = dynamic(level, Registries.BIOME);
        var result = new JsonArray();
        for (Biome biome : registry) {
            var key = registry.getKey(biome);
            var holder = registry.wrapAsHolder(biome);
            var dimension = holder.is(BiomeTags.IS_NETHER) ? "nether" : holder.is(BiomeTags.IS_END) ? "end" : "overworld";
            result.add(JsonState.object("id", registry.getId(biome), "name", name(key), "category", biomeCategory(key.getPath(), dimension),
                "temperature", biome.getBaseTemperature(), "has_precipitation", biome.hasPrecipitation(), "dimension", dimension,
                "displayName", translate(en, "biome." + key.getNamespace() + "." + key.getPath()), "color", skyColor(biome)));
        }
        return result;
    }

    private static int skyColor(Biome biome) {
        //? if >=26.3 {
        var entry = biome.getAttributes().get(net.minecraft.world.attribute.EnvironmentAttributes.SKY_COLOR);
        return entry != null && entry.argument() instanceof org.joml.Vector3fc color ? net.minecraft.util.ARGB.colorFromVector3f(color) & 0xFFFFFF : 0;
        //?} else
        //return biome.getSkyColor();
    }

    private static String biomeCategory(String name, String dimension) {
        if (dimension.equals("nether")) return "nether";
        if (dimension.equals("end")) return "the_end";
        if (name.contains("hills")) return "extreme_hills";
        if (name.contains("ocean")) return "ocean";
        if (name.contains("plains")) return "plains";
        if (name.contains("ice") || name.contains("frozen")) return "ice";
        if (name.contains("jungle")) return "jungle";
        if (name.contains("desert")) return "desert";
        if (name.contains("forest") || name.contains("grove")) return "forest";
        if (name.contains("taiga")) return "taiga";
        if (name.contains("swamp")) return "swamp";
        if (name.contains("river")) return "river";
        if (name.equals("the_end")) return "the_end";
        if (name.contains("mushroom")) return "mushroom";
        if (name.contains("beach") || name.equals("stony_shore")) return "beach";
        if (name.contains("savanna")) return "savanna";
        if (name.contains("badlands")) return "mesa";
        if (name.contains("peaks") || name.equals("snowy_slopes") || name.equals("meadow")) return "mountain";
        if (name.equals("the_void")) return "none";
        if (name.contains("cave") || name.equals("deep_dark")) return "underground";
        return "none";
    }

    // Loot: each table named for its block or entity, as the game would write its JSON file, in 1.21.1's form.

    private interface LootKey<T> { Object of(T value); }

    @SuppressWarnings("unchecked")
    private static <T> JsonObject loot(ServerLevel level, Registry<T> registry, LootKey<T> key, String folder) {
        // Without the reloadable registries, a named predicate or item modifier is written out in full.
        var ops = level.getServer().registries().getAccessForLoading(RegistryLayer.RELOADABLE).createSerializationContext(JsonOps.INSTANCE);
        var result = new JsonObject();
        for (var value : registry) {
            var id = registry.getKey(value);
            var found = key.of(value);
            var table = found instanceof Optional<?> optional ? (ResourceKey<LootTable>) optional.orElse(null) : (ResourceKey<LootTable>) found;
            if (table == null || !table.identifier().equals(id.withPrefix(folder))) continue;
            try {
                var loot = level.getServer().reloadableRegistries().getLootTable(table);
                if (loot == LootTable.EMPTY) continue;
                var json = LootTable.DIRECT_CODEC.encodeStart(ops, loot);
                //? if >=26.3 {
                json.result().ifPresent(tree -> result.add(name(id), oldLoot(tree.getAsJsonObject())));
                //?} else
                //json.result().ifPresent(tree -> result.add(name(id), tree));
            } catch (RuntimeException ignored) {}
        }
        return result;
    }

    // 26.3 gives a table, pool, entry or function one condition, all_of its terms when there are several, and one
    // modifier, a list when there are several, each named by its type. 1.21.1, whose form the plugin reads, lists
    // conditions and functions, named by condition and function, and calls match_block block_state_property.
    private static JsonObject oldLoot(JsonObject value) {
        var result = new JsonObject();
        for (var field : value.entrySet()) {
            var name = field.getKey();
            switch (name) {
                case "condition" -> result.add("conditions", oldConditions(field.getValue()));
                case "modifier" -> result.add("functions", oldFunctions(field.getValue()));
                case "pools", "entries", "children" -> {
                    var list = new JsonArray();
                    for (var each : field.getValue().getAsJsonArray()) list.add(oldLoot(each.getAsJsonObject()));
                    result.add(name, list);
                }
                default -> result.add(name, field.getValue());
            }
        }
        return result;
    }

    private static JsonArray oldConditions(JsonElement value) {
        var result = new JsonArray();
        var condition = value.getAsJsonObject();
        if (condition.get("type").getAsString().equals("minecraft:all_of")) for (var term : listed(condition.get("terms"))) result.addAll(oldConditions(term));
        else result.add(oldCondition(condition));
        return result;
    }

    private static JsonObject oldCondition(JsonObject value) {
        var result = new JsonObject();
        var block = value.get("type").getAsString().equals("minecraft:match_block");
        for (var field : value.entrySet()) {
            var name = field.getKey();
            switch (name) {
                case "type" -> result.add("condition", block ? new JsonPrimitive("minecraft:block_state_property") : field.getValue());
                case "term" -> result.add(name, oldCondition(field.getValue().getAsJsonObject()));
                case "terms" -> {
                    var list = new JsonArray();
                    for (var term : listed(field.getValue())) list.add(oldCondition(term.getAsJsonObject()));
                    result.add(name, list);
                }
                default -> result.add(block && name.equals("blocks") ? "block" : block && name.equals("state") ? "properties" : name, field.getValue());
            }
        }
        return result;
    }

    // A sequence without conditions is a plain list.
    private static JsonArray oldFunctions(JsonElement value) {
        var result = new JsonArray();
        if (value.isJsonArray()) {
            for (var each : value.getAsJsonArray()) result.addAll(oldFunctions(each));
            return result;
        }
        var function = new JsonObject();
        for (var field : value.getAsJsonObject().entrySet()) {
            switch (field.getKey()) {
                case "type" -> function.add("function", field.getValue());
                case "condition" -> function.add("conditions", oldConditions(field.getValue()));
                case "functions" -> function.add("functions", oldFunctions(field.getValue()));
                default -> function.add(field.getKey(), field.getValue());
            }
        }
        result.add(function);
        return result;
    }

    // A set of one may be written as its one value.
    private static JsonArray listed(JsonElement value) {
        if (value.isJsonArray()) return value.getAsJsonArray();
        var list = new JsonArray();
        list.add(value);
        return list;
    }
}
