package toomanyagents;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.advancements.Advancement;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.functions.CommandFunction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagFile;
import net.minecraft.tags.TagKey;
import net.minecraft.util.GsonHelper;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.storage.loot.LootDataType;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.registries.DataMapLoader;
import net.neoforged.neoforge.registries.DataPackRegistriesHooks;
import net.neoforged.neoforge.registries.RegistryManager;
import net.neoforged.neoforge.registries.datamaps.DataMapFile;
//? if >=26.3 {
import net.minecraft.nbt.NbtUtils;
import net.minecraft.util.StrictJsonParser;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.ValidationContextSource;
//?}
//? if <26.3 {
/*import com.mojang.serialization.Lifecycle;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.world.level.storage.loot.ValidationContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
*///?}

/**
 * Checks a datapack's files the way the game will load them: each with its own loader's parser or codec, as tolerant
 * as the real reload (tags that don't exist yet are empty, NeoForge conditions apply). An error means the game would
 * refuse or drop the file; a warning, that it loads but does less than the agent likely meant. Server thread.
 */
final class PackChecks {
    private PackChecks() {}

    /** A pack-relative file, its path with forward slashes, and where it is on disk: read only when a check needs it. */
    record PackFile(String path, Path source) {
        // Bad UTF-8 is replaced, as the game's readers do.
        String text() throws IOException { return new String(Files.readAllBytes(source), StandardCharsets.UTF_8); }
    }

    enum Effect { LIVE, REOPEN, RESTART }

    /** What checking found: errors and warnings by file, where each file takes effect, and how to tell it loaded. */
    static final class Findings {
        final JsonArray errors = new JsonArray(), warnings = new JsonArray();
        final Map<String, Effect> effects = new LinkedHashMap<>();
        /** For files the game reloads: whether it holds the file's content after a reload. */
        final Map<String, Predicate<MinecraftServer>> loaded = new HashMap<>();
        /** Whether any file is registry data, which the game reads only as the world opens. */
        boolean registryData;

        void error(String file, String message) { errors.add(JsonState.object("file", file, "message", message)); }
        void warn(String file, String message) { warnings.add(JsonState.object("file", file, "message", message)); }
        boolean failed() { return !errors.isEmpty(); }
    }

    private static final Gson GSON = new GsonBuilder().create();
    private static final String SKIPPED = "Skipped while its neoforge:conditions are false; the game loads it at a later reload or world open where they hold.";
    private static final String LOOT_MODIFIER_LIST = "data/neoforge/loot_modifiers/global_loot_modifiers.json";
    // 1.20-style names the game no longer reads, and what they are now.
    private static final Map<String, String> RENAMED = Map.ofEntries(
        Map.entry("recipes", "recipe"), Map.entry("loot_tables", "loot_table"), Map.entry("predicates", "predicate"),
        Map.entry("item_modifiers", "item_modifier"), Map.entry("advancements", "advancement"), Map.entry("functions", "function"),
        Map.entry("structures", "structure"), Map.entry("tags/items", "tags/item"), Map.entry("tags/blocks", "tags/block"),
        Map.entry("tags/entity_types", "tags/entity_type"), Map.entry("tags/fluids", "tags/fluid"),
        Map.entry("tags/game_events", "tags/game_event"), Map.entry("tags/functions", "tags/function"));
    private static final Map<String, LootDataType<?>> LOOT = Map.of(
        "loot_table", LootDataType.TABLE, "predicate", LootDataType.PREDICATE, "item_modifier", LootDataType.MODIFIER/*? if >=26.3 {*/,
        "slot_source", LootDataType.SLOT_SOURCE, "context_float_provider", LootDataType.FLOAT_PROVIDER, "context_int_provider", LootDataType.INT_PROVIDER/*?}*/);

    private enum Type { RECIPE, LOOT, ADVANCEMENT, FUNCTION, STRUCTURE, TAG, FUNCTION_TAG, DATA_MAP, LOOT_MODIFIER, LOOT_MODIFIER_LIST, REGISTRY }

    /** One file under data/, what the game reads it as and the id it reads it under. */
    private record Data(PackFile file, Type type, String dir, ResourceKey<? extends Registry<?>> registry, Identifier id) {}

    /** Every file of a pack; pack.mcmeta and pack.png are Packs' to check. */
    static Findings check(MinecraftServer server, List<PackFile> files) {
        var findings = new Findings();
        var data = new ArrayList<Data>();
        var scripts = new ArrayList<PackFile>();
        for (var file : files) {
            if (file.path().startsWith("kubejs/")) scripts.add(file);
            else if (file.path().startsWith("data/")) {
                var found = classify(server, file, findings);
                if (found != null) data.add(found);
            }
        }
        new Checker(server, data, findings).run();
        kubejs(scripts, findings);
        return findings;
    }

    /** Files under kubejs/ are scripts and assets for KubeJS, an optional mod; KubePacks installs them. */
    static void kubejs(List<PackFile> scripts, Findings findings) {
        for (var file : scripts) {
            String problem = KubePacks.problem(file.path());
            if (problem != null) findings.error(file.path(), problem);
            else findings.effects.put(file.path(), KubePacks.effect(file.path()));
        }
    }

    /** Whether any of these paths is registry data, read only as the world opens. */
    static boolean registryData(Collection<String> paths) {
        for (var path : paths) {
            var parts = dataPath(path);
            if (parts != null && path.endsWith(".json") && registryDir(parts[1]) != null) return true;
        }
        return false;
    }

    /** {namespace, path under it} for data/<namespace>/<path>, else null. */
    private static String[] dataPath(String path) {
        if (!path.startsWith("data/")) return null;
        int slash = path.indexOf('/', 5);
        return slash < 0 ? null : new String[] { path.substring(5, slash), path.substring(slash + 1) };
    }

    private static Data classify(MinecraftServer server, PackFile file, Findings findings) {
        String path = file.path();
        var parts = dataPath(path);
        if (parts == null) { findings.warn(path, "The game ignores files directly in data/: they go in data/<namespace>/<kind>/."); return null; }
        String namespace = parts[0], rest = parts[1];
        if (!Identifier.isValidNamespace(namespace) || !Identifier.isValidPath(rest)) {
            findings.warn(path, "The game ignores this file: names in data/ may only use a-z 0-9 _ - . and /.");
            return null;
        }
        //? if <26.3
        //if (path.equals(LOOT_MODIFIER_LIST)) return new Data(file, Type.LOOT_MODIFIER_LIST, "loot_modifiers", null, null);
        int slash = rest.indexOf('/');
        String first = slash < 0 ? "" : rest.substring(0, slash);
        Type type = null; String dir = first, extension = ".json";
        ResourceKey<? extends Registry<?>> registry = null;
        switch (first) {
            case "recipe" -> type = Type.RECIPE;
            case "loot_table", "predicate", "item_modifier" -> type = Type.LOOT;
            //? if >=26.3
            case "slot_source", "context_float_provider", "context_int_provider" -> type = Type.LOOT;
            case "advancement" -> type = Type.ADVANCEMENT;
            case "function" -> { type = Type.FUNCTION; extension = ".mcfunction"; }
            case "structure" -> { type = Type.STRUCTURE; extension = ".nbt"; }
            case "loot_modifiers" -> type = Type.LOOT_MODIFIER;
            case "tags" -> {
                if (rest.startsWith("tags/function/")) { type = Type.FUNCTION_TAG; dir = "tags/function"; }
                else for (var entry : server.reloadableRegistries()./*? if >=26.3 {*/lookup().listRegistries()/*?} else {*//*get().registries()*//*?}*/.toList()) {
                    String tags = Registries.tagsDirPath(entry.key());
                    if (rest.startsWith(tags + "/") && tags.length() > dir.length()) { type = Type.TAG; dir = tags; registry = entry.key(); }
                }
            }
            case "data_maps" -> {
                for (var entry : server.reloadableRegistries()./*? if >=26.3 {*/lookup().listRegistries()/*?} else {*//*get().registries()*//*?}*/.toList()) {
                    String maps = DataMapLoader.PATH + "/" + DataMapLoader.getFolderLocation(entry.key().identifier());
                    if (rest.startsWith(maps + "/") && maps.length() > dir.length()) { type = Type.DATA_MAP; dir = maps; registry = entry.key(); }
                }
            }
            default -> {}
        }
        if (type == null) {
            var registryData = registryDir(rest);
            if (registryData != null) { type = Type.REGISTRY; dir = Registries.elementsDirPath(registryData.key()); registry = registryData.key(); }
        }
        if (type == null) {
            findings.warn(path, "The game ignores this file: it reads nothing from data/" + namespace + "/" + (slash < 0 ? rest : first + "/") + "." + renamed(rest));
            return null;
        }
        if (!rest.endsWith(extension) || rest.length() == dir.length() + 1 + extension.length()) {
            findings.warn(path, "The game ignores this file: it reads only " + extension + " files in " + dir + "/.");
            return null;
        }
        var id = Identifier.fromNamespaceAndPath(namespace, rest.substring(dir.length() + 1, rest.length() - extension.length()));
        return new Data(file, type, dir, registry, id);
    }

    /** A hint when rest starts with a directory's old name, or "". */
    private static String renamed(String rest) {
        for (var entry : RENAMED.entrySet())
            if (rest.startsWith(entry.getKey() + "/")) return " Since 1.21 it is " + entry.getValue() + "/, not " + entry.getKey() + "/.";
        return "";
    }

    /** The registry whose world-open data lives under this path, or null. */
    private static RegistryDataLoader.RegistryData<?> registryDir(String rest) {
        RegistryDataLoader.RegistryData<?> found = null;
        int longest = 0;
        for (var data : registryData().toList()) {
            String dir = Registries.elementsDirPath(data.key());
            if (rest.startsWith(dir + "/") && dir.length() > longest) { found = data; longest = dir.length(); }
        }
        return found;
    }

    private static Stream<RegistryDataLoader.RegistryData<?>> registryData() {
        //? if >=26.3 {
        return DataPackRegistriesHooks.getWorldRegistriesWithDimensions();
        //?} else
        //return Stream.concat(DataPackRegistriesHooks.getDataPackRegistries().stream(), RegistryDataLoader.DIMENSION_REGISTRIES.stream());
    }

    /** The checks themselves, sharing what the pack defines so files can refer to each other. */
    private static final class Checker {
        final MinecraftServer server;
        final List<Data> data;
        final Findings findings;
        final /*? if >=26.3 {*/ HolderLookup.Provider /*?} else {*/ /*RegistryAccess*//*?}*/ registries;
        final ICondition.IContext conditions;
        final RegistryOps<JsonElement> ops;
        // What this pack defines: element ids by registry, function ids, and tag ids by tag directory.
        final Map<ResourceKey<?>, Set<Identifier>> defined = new HashMap<>();
        final Set<Identifier> functions = new HashSet<>(), lootIds = new HashSet<>(), advancements = new HashSet<>();
        final Map<String, Set<Identifier>> tags = new HashMap<>();
        Set<Identifier> listedModifiers;
        //? if >=26.4 {
        net.minecraft.commands.ParseBox dispatcher;
        //?} else
        //com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher;

        Checker(MinecraftServer server, List<Data> data, Findings findings) {
            this.server = server; this.data = data; this.findings = findings;
            registries = server.reloadableRegistries()./*? if >=26.3 {*/lookup()/*?} else {*//*get()*//*?}*/;
            conditions = server.getServerResources().managers().getConditionContext();
            ops = new ConditionalOps<>(tolerant(registries).createSerializationContext(JsonOps.INSTANCE), conditions);
            for (var file : data) {
                switch (file.type()) {
                    case REGISTRY -> defined.computeIfAbsent(file.registry(), key -> new HashSet<>()).add(file.id());
                    case LOOT -> { lootIds.add(file.id()); defined.computeIfAbsent(LOOT.get(file.dir()).registryKey(), key -> new HashSet<>()).add(file.id()); }
                    case FUNCTION -> functions.add(file.id());
                    case ADVANCEMENT -> advancements.add(file.id());
                    case TAG, FUNCTION_TAG -> tags.computeIfAbsent(file.dir(), key -> new HashSet<>()).add(file.id());
                    default -> {}
                }
            }
        }

        void run() {
            for (var file : data) {
                try { check(file); }
                catch (Exception | StackOverflowError failure) { findings.error(file.file().path(), message(failure)); }
            }
        }

        void check(Data file) throws Exception {
            String path = file.file().path();
            var id = file.id();
            switch (file.type()) {
                case RECIPE -> {
                    //? if >=26.3 {
                    var parsed = ConditionalOps.createConditionalCodec(Recipe.DIRECT_CODEC).parse(ops, strict(file));
                    var key = ResourceKey.create(Registries.RECIPE, id);
                    if (parsed.error().isPresent()) { findings.error(path, parsed.error().get().message()); return; }
                    if (parsed.getOrThrow().isPresent()) live(path, server -> server.getRecipeManager().byKey(key).isPresent());
                    //?} else {
                    /*if (id.getPath().startsWith("_")) { findings.warn(path, "The game skips recipes whose name starts with _."); return; }
                    var parsed = Recipe.CONDITIONAL_CODEC.parse(ops, strict(file));
                    if (parsed.error().isPresent()) { findings.error(path, parsed.error().get().message()); return; }
                    if (parsed.getOrThrow().isPresent()) live(path, server -> server.getRecipeManager().byKey(id).isPresent());
                    *///?}
                    else findings.warn(path, SKIPPED);
                }
                case LOOT -> loot(file, LOOT.get(file.dir()));
                case ADVANCEMENT -> {
                    //? if >=26.3 {
                    var parsed = ConditionalOps.createConditionalCodec(Advancement.CODEC).parse(ops, strict(file));
                    if (parsed.error().isPresent()) { findings.error(path, parsed.error().get().message()); return; }
                    var advancement = parsed.getOrThrow();
                    if (advancement.isEmpty()) return;
                    var reporter = new ProblemReporter.Collector();
                    advancement.get().validate(reporter/*? if <26.4 {*//*, server.reloadableRegistries().lookup()*//*?}*/);
                    if (/*? if >=26.4 {*/reporter.hasAnyProblems()/*?} else {*//*!reporter.isEmpty()*//*?}*/) findings.warn(path, reporter.getReport());
                    var parent = advancement.get().parent();
                    //?} else {
                    /*var parsed = Advancement.CONDITIONAL_CODEC.parse(ops, strict(file));
                    // The game keeps what it could read of an advancement.
                    if (parsed.error().isPresent()) {
                        if (parsed.resultOrPartial().isEmpty()) { findings.error(path, parsed.error().get().message()); return; }
                        findings.warn(path, parsed.error().get().message());
                    }
                    var advancement = parsed.resultOrPartial().get();
                    if (advancement.isEmpty()) return;
                    var reporter = new ProblemReporter.Collector();
                    advancement.get().carrier().validate(reporter, server.reloadableRegistries().lookup());
                    reporter.getReport().ifPresent(report -> findings.warn(path, report));
                    var parent = advancement.get().carrier().parent();
                    *///?}
                    if (parent.isPresent() && !advancements.contains(parent.get()) && server.getAdvancements().get(parent.get()) == null)
                        findings.warn(path, "Its parent " + parent.get() + " doesn't exist, so the game drops this advancement.");
                    live(path, server -> server.getAdvancements().get(id) != null);
                }
                case FUNCTION -> {
                    //? if >=26.4 {
                    // As the reload compiles a function: its arguments are checked once it has parsed.
                    var features = server.getWorldData().enabledFeatures();
                    var checks = new net.minecraft.commands.arguments.ValidationWrapper.Provider.Collecting();
                    var context = new net.minecraft.commands.ParseContext.Simple(server.getFunctionCompilationPermissions(),
                        tolerant(registries).filterFeatures(features), features, checks);
                    CommandFunction.fromLines(id, function -> input -> dispatcher().parse(input, context).unpack(), file.file().text().lines().toList());
                    var problems = new ProblemReporter.Collector();
                    checks.validateAll(problems);
                    if (problems.hasErrors()) { findings.error(path, problems.getReport()); return; }
                    //?} else if >=26.3 {
                    /*var source = Commands.createCompilationContext(server.getFunctionCompilationPermissions());
                    *///?} else {
                    /*var source = new CommandSourceStack(CommandSource.NULL, Vec3.ZERO, Vec2.ZERO, null, server.getFunctionCompilationLevel(), "",
                        CommonComponents.EMPTY, null, null);
                    *///?}
                    //? if <26.4 {
                    /*CommandFunction.fromLines(id, dispatcher(), source, file.file().text().lines().toList());
                    *///?}
                    live(path, server -> server.getFunctions().get(id).isPresent());
                }
                case STRUCTURE -> {
                    // As the game reads structures, unbounded.
                    var tag = NbtIo.readCompressed(file.file().source(), NbtAccounter.unlimitedHeap());
                    //? if >=26.3 {
                    new StructureTemplate().load(server.registryAccess().lookupOrThrow(Registries.BLOCK),
                        DataFixTypes.STRUCTURE.updateToCurrentVersion(server.getFixerUpper(), tag, NbtUtils.getDataVersion(tag, 500)));
                    live(path, server -> server.getStructureTemplateManager().get(id).isPresent());
                    //?} else {
                    /*server.getStructureManager().readStructure(tag);
                    live(path, server -> server.getStructureManager().get(id).isPresent());
                    *///?}
                }
                case TAG, FUNCTION_TAG -> tag(file);
                case DATA_MAP -> dataMap(file);
                case LOOT_MODIFIER -> {
                    //? if >=26.3 {
                    // Every file in loot_modifiers/ is a modifier; one that doesn't read is dropped.
                    var parsed = ConditionalOps.createConditionalCodec(IGlobalLootModifier.DIRECT_CODEC).parse(ops, strict(file));
                    if (parsed.error().isPresent()) {
                        findings.error(path, parsed.error().get().message() + (path.equals(LOOT_MODIFIER_LIST)
                            ? " The game reads every file in loot_modifiers/ as a loot modifier and keeps no list of them." : ""));
                        return;
                    }
                    //?} else {
                    /*var parsed = IGlobalLootModifier.CONDITIONAL_CODEC.parse(ops, strict(file));
                    // The game keeps what it could read of a modifier.
                    if (parsed.error().isPresent()) {
                        if (parsed.resultOrPartial().isEmpty()) { findings.error(path, parsed.error().get().message()); return; }
                        findings.warn(path, parsed.error().get().message());
                    }
                    if (!listedModifiers().contains(id))
                        findings.warn(path, "Not listed in " + LOOT_MODIFIER_LIST + ", so the game doesn't use it unless another pack lists it.");
                    *///?}
                    findings.effects.put(path, Effect.LIVE);
                }
                case LOOT_MODIFIER_LIST -> {
                    listedModifiers();
                    findings.effects.put(path, Effect.LIVE);
                }
                case REGISTRY -> {
                    findings.registryData = true;
                    // Syntax only here: the world-open dry run decides the rest, as these may name each other.
                    /*? if >=26.3 {*/ strict(file) /*?} else {*/ /*JsonParser.parseString(file.file().text())*//*?}*/;
                    findings.effects.put(path, Effect.REOPEN);
                }
            }
        }

        <T extends /*? if >=26.3 {*/ net.minecraft.world.level.storage.loot.Validatable /*?} else {*/ /*Object*//*?}*/> void loot(Data file, LootDataType<T> type) {
            String path = file.file().path();
            //? if >=26.3 {
            var parsed = ConditionalOps.createConditionalCodec(reloadableCodec(type.registryKey())).parse(ops, strict(file));
            //?} else
            //var parsed = type.conditionalCodec().parse(ops, strict(file));
            if (parsed.error().isPresent()) { findings.error(path, parsed.error().get().message()); return; }
            var value = parsed.getOrThrow();
            if (value.isEmpty()) { findings.warn(path, SKIPPED); return; }
            var reporter = new ProblemReporter.Collector();
            var key = ResourceKey.create(type.registryKey(), file.id());
            //? if >=26.3 {
            // As the reload does: a fatal problem fails it, others are only logged and the element still loads.
            type.runValidation(new ValidationContextSource(reporter/*? if <26.4 {*//*, server.reloadableRegistries().lookup()*//*?}*/), key, value.get());
            boolean[] fatal = {false};
            reporter.forEach((where, problem) -> {
                if (problem./*? if >=26.4 {*/isError/*?} else {*//*isFatal*//*?}*/()) { findings.error(path, where + ": " + problem.description()); fatal[0] = true; }
                else if (lootIds.stream().noneMatch(own -> problem.description().contains(own.toString()))) findings.warn(path, where + ": " + problem.description());
            });
            if (fatal[0]) return;
            live(path, server -> exists(server.reloadableRegistries().lookup(), type.registryKey(), file.id()));
            //?} else {
            /*// As the reload does: problems are only logged, and the element still loads.
            type.runValidation(new ValidationContext(reporter, LootContextParamSets.ALL_PARAMS, server.reloadableRegistries().lookup()), key, value.get());
            reporter.get().forEach((where, problem) -> {
                if (lootIds.stream().noneMatch(own -> problem.contains(own.toString()))) findings.warn(path, where + ": " + problem);
            });
            var registry = type.registryKey();
            live(path, server -> server.reloadableRegistries().get().registry(registry).map(loaded -> loaded.containsKey(file.id())).orElse(false));
            *///?}
        }

        void tag(Data file) {
            String path = file.file().path();
            var parsed = TagFile.CODEC.parse(JsonOps.INSTANCE, /*? if >=26.3 {*/ strict(file) /*?} else {*/ /*lenient(file)*//*?}*/);
            if (parsed.error().isPresent()) { findings.error(path, parsed.error().get().message()); return; }
            var registry = file.registry();
            var worldOpen = registry != null && registryData().anyMatch(data -> data.key().equals(registry));
            var missing = new ArrayList<String>();
            boolean opening = false;
            // A required entry that doesn't resolve fails the whole tag, every pack's entries with it. Removals are never required.
            for (var entry : parsed.getOrThrow().entries()) {
                if (!entry.isRequired()) continue;
                var id = entry.getId();
                if (entry.isTag()) {
                    if (!tagExists(file, id)) missing.add("#" + id);
                } else if (!elementExists(file, id)) {
                    if (worldOpen && defined.getOrDefault(registry, Set.of()).contains(id)) opening = true;
                    missing.add(id.toString());
                }
            }
            if (!missing.isEmpty()) {
                findings.error(path, "These don't exist" + (opening ? " yet: the game adds this pack's new entries when the world is next opened, and" : ", and") +
                    " one missing entry makes the game drop the whole tag, everyone's entries with it: " + String.join(", ", missing) +
                    ". Write each as {\"id\": \"" + missing.getFirst() + "\", \"required\": false} to have it count only once it exists.");
                return;
            }
            var id = file.id();
            if (file.type() == Type.FUNCTION_TAG) live(path, server -> contains(server.getFunctions().getTagNames(), id));
            //? if >=26.3 {
            else live(path, server -> server.getServerResources().managers().getConditionContext().isTagLoaded(TagKey.create(registryCast(registry), id)));
            //?} else
            //else live(path, server -> server.getServerResources().managers().getConditionContext().getAllTags(registryCast(registry)).containsKey(id));
        }

        boolean tagExists(Data file, Identifier id) {
            if (tags.getOrDefault(file.dir(), Set.of()).contains(id)) return true;
            if (file.type() == Type.FUNCTION_TAG) return contains(server.getFunctions().getTagNames(), id);
            //? if >=26.3 {
            return conditions.isTagLoaded(TagKey.create(registryCast(file.registry()), id));
            //?} else
            //return conditions.getAllTags(registryCast(file.registry())).containsKey(id);
        }

        boolean elementExists(Data file, Identifier id) {
            if (file.type() == Type.FUNCTION_TAG) return functions.contains(id) || server.getFunctions().get(id).isPresent();
            var registry = file.registry();
            if (registryData().noneMatch(data -> data.key().equals(registry)) && defined.getOrDefault(registry, Set.of()).contains(id)) return true;
            //? if >=26.3 {
            return exists(registries, registry, id);
            //?} else
            //return registries.registry(registry).map(live -> live.containsKey(id)).orElse(false);
        }

        void dataMap(Data file) {
            String path = file.file().path();
            var registry = registryCast(file.registry());
            var type = RegistryManager.getDataMap(registry, file.id());
            if (type == null) {
                findings.warn(path, "The game ignores this file: there is no data map " + file.id() + " for " + file.registry().identifier() + ".");
                return;
            }
            var parsed = DataMapFile.codec(registry, type).parse(ops, lenient(file));
            if (parsed.error().isPresent()) { findings.error(path, parsed.error().get().message()); return; }
            var live = registries./*? if >=26.3 {*/lookup/*?} else {*//*registry*//*?}*/(registry).orElse(null);
            for (var target : parsed.getOrThrow().values().keySet()) {
                var key = target.right().orElse(null);
                if (key != null && live != null && !/*? if >=26.3 {*/ live.get(key).isPresent() /*?} else {*/ /*live.containsKey(key)*//*?}*/)
                    findings.warn(path, key.identifier() + " doesn't exist, so the game skips its entry.");
            }
            findings.effects.put(path, Effect.LIVE);
        }

        Set<Identifier> listedModifiers() {
            if (listedModifiers != null) return listedModifiers;
            listedModifiers = new HashSet<>();
            for (var file : data) {
                if (file.type() != Type.LOOT_MODIFIER_LIST) continue;
                try {
                    var list = GsonHelper.convertToJsonObject(strict(file), "global loot modifier list");
                    var entries = GsonHelper.getAsJsonArray(list, "entries");
                    GsonHelper.getAsBoolean(list, "replace", false);
                    for (int i = 0; i < entries.size(); i++)
                        listedModifiers.add(Identifier.parse(GsonHelper.convertToString(entries.get(i), "entries[" + i + "]")));
                } catch (Exception | StackOverflowError failure) { findings.error(file.file().path(), message(failure)); }
            }
            return listedModifiers;
        }

        /** The commands as a reload compiles functions with, where a tag that doesn't exist yet is empty. */
        //? if >=26.4 {
        net.minecraft.commands.ParseBox dispatcher() {
        //?} else
        //com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher() {
            if (dispatcher == null) {
                var selection = server.isDedicatedServer() ? Commands.CommandSelection.DEDICATED : Commands.CommandSelection.INTEGRATED;
                //? if >=26.4 {
                // Since 26.4 the registries come with each parse.
                dispatcher = Commands.createVanilla(selection, CommandBuildContext.simple(server.getWorldData().enabledFeatures())).parseBox();
                //?} else
                //dispatcher = new Commands(selection, CommandBuildContext.simple(tolerant(registries), server.getWorldData().enabledFeatures())).getDispatcher();
            }
            return dispatcher;
        }

        void live(String path, Predicate<MinecraftServer> loaded) {
            findings.effects.put(path, Effect.LIVE);
            findings.loaded.put(path, loaded);
        }
    }

    /**
     * Per-file reasons a set of registry data would stop the world opening, for when the dry run has failed: each file
     * decoded on its own, with the elements it names looked up in the open world or this pack. why, the dry run's
     * own reason, stands when no one file explains it.
     */
    static void registryErrors(MinecraftServer server, List<PackFile> files, Findings findings, String why) {
        int before = findings.errors.size();
        var defined = new HashMap<ResourceKey<?>, Set<Identifier>>();
        record Parsed(PackFile file, RegistryDataLoader.RegistryData<?> data) {}
        var parsed = new ArrayList<Parsed>();
        for (var file : files) {
            var parts = dataPath(file.path());
            if (parts == null || !file.path().endsWith(".json") || !Identifier.isValidNamespace(parts[0]) || !Identifier.isValidPath(parts[1])) continue;
            var data = registryDir(parts[1]);
            //? if >=26.3 {
            // Advancements, recipes and loot load as registries too, and an error in one stops the world opening.
            if (data == null) data = RegistryDataLoader.RELOADABLE_REGISTRIES.stream()
                .filter(each -> parts[1].startsWith(Registries.elementsDirPath(each.key()) + "/")).findFirst().orElse(null);
            //?}
            if (data == null) continue;
            String dir = Registries.elementsDirPath(data.key());
            var id = Identifier.fromNamespaceAndPath(parts[0], parts[1].substring(dir.length() + 1, parts[1].length() - ".json".length()));
            defined.computeIfAbsent(data.key(), key -> new HashSet<>()).add(id);
            parsed.add(new Parsed(file, data));
        }
        for (var entry : parsed) {
            var file = entry.file();
            var data = entry.data();
            var missing = new HashSet<ResourceKey<?>>();
            try {
                var ops = new ConditionalOps<>(RegistryOps.create(JsonOps.INSTANCE, lenientLookup(server.registryAccess(), missing)), ICondition.IContext.TAGS_INVALID);
                var json = /*? if >=26.3 {*/ StrictJsonParser.parse(file.text()) /*?} else {*/ /*JsonParser.parseString(file.text())*//*?}*/;
                DataResult<?> result = ConditionalOps.createConditionalCodec(data.elementCodec()).parse(ops, json);
                if (result.error().isPresent()) { findings.error(file.path(), "The world would not open: " + result.error().get().message()); continue; }
            } catch (Exception failure) {
                // Decoding alone can trip over what only the real loader resolves; the dry run has the final say.
                continue;
            } catch (StackOverflowError deep) {
                findings.error(file.path(), "The world would not open: " + message(deep));
                continue;
            }
            var unknown = missing.stream()
                .filter(key -> !defined.getOrDefault(ResourceKey.createRegistryKey(key.registry()), Set.of()).contains(key.identifier()))
                .map(key -> key.identifier() + " (" + key.registry() + ")").sorted().toList();
            if (!unknown.isEmpty()) findings.error(file.path(), "The world would not open: it names what doesn't exist: " + String.join(", ", unknown) + ".");
        }
        if (findings.errors.size() == before)
            findings.error("", "The world would not open with this pack: " + why);
    }

    /** Lookups over the open world's registries where an element that isn't there is recorded, not refused. */
    //? if >=26.3 {
    private static /*? if >=26.4 {*/HolderGetter.Provider/*?} else {*//*RegistryOps.RegistryInfoLookup*//*?}*/ lenientLookup(HolderLookup.Provider access, Set<ResourceKey<?>> missing) {
        return new /*? if >=26.4 {*/HolderGetter.Provider/*?} else {*//*RegistryOps.RegistryInfoLookup*//*?}*/() {
            @Override
            public <T> Optional<HolderGetter<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                return access.lookup(key).map(registry -> lenientGetter(registry, missing));
            }
        };
    }

    private static <T> HolderGetter<T> lenientGetter(HolderLookup.RegistryLookup<T> registry, Set<ResourceKey<?>> missing) {
        return new HolderGetter<>() {
            @Override
            public Optional<Holder.Reference<T>> get(ResourceKey<T> key) {
                var found = registry.get(key);
                if (found.isEmpty()) missing.add(key);
                return Optional.of(found.orElseGet(() -> Holder.Reference.createStandAlone(registry, key)));
            }

            @Override
            public Optional<HolderSet.Named<T>> get(TagKey<T> key) {
                return Optional.of(registry.get(key).orElseGet(() -> HolderSet.emptyNamed(registry, key)));
            }
        };
    }
    //?} else {
    /*private static RegistryOps.RegistryInfoLookup lenientLookup(RegistryAccess access, Set<ResourceKey<?>> missing) {
        return new RegistryOps.RegistryInfoLookup() {
            @Override
            public <T> Optional<RegistryOps.RegistryInfo<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                return access.registry(key).map(registry -> lenientInfo(registryOf(registry), missing));
            }
        };
    }

    private static <T> RegistryOps.RegistryInfo<T> lenientInfo(Registry<T> registry, Set<ResourceKey<?>> missing) {
        var owner = registry.asLookup();
        var scratch = new MappedRegistry<T>(registry.key(), Lifecycle.stable());
        HolderGetter<T> getter = new HolderGetter<>() {
            @Override
            public Optional<Holder.Reference<T>> get(ResourceKey<T> key) {
                var found = registry.getHolder(key);
                if (found.isEmpty()) missing.add(key);
                return Optional.of(found.orElseGet(() -> Holder.Reference.createStandAlone(owner, key)));
            }

            @Override
            public Optional<HolderSet.Named<T>> get(TagKey<T> key) {
                return Optional.of(registry.getTag(key).orElseGet(() -> scratch.getOrCreateTag(key)));
            }
        };
        return new RegistryOps.RegistryInfo<>(owner, getter, registry.registryLifecycle());
    }
    *///?}

    /**
     * Registry lookups where a tag that doesn't exist is empty, as a reload reads data. Unlike the reload's own, a new
     * tag leaves the live registries as they are.
     */
    //? if >=26.3 {
    private static HolderLookup.Provider tolerant(HolderLookup.Provider access) {
        return new HolderLookup.Provider() {
            @Override
            public Stream<ResourceKey<? extends Registry<?>>> listRegistryKeys() { return access.listRegistryKeys(); }

            @Override
            public <T> Optional<HolderLookup.RegistryLookup<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                return access.lookup(key).map(PackChecks::tolerantLookup);
            }
        };
    }

    private static <T> HolderLookup.RegistryLookup<T> tolerantLookup(HolderLookup.RegistryLookup<T> parent) {
        return new HolderLookup.RegistryLookup.Delegate<>() {
            @Override
            public HolderLookup.RegistryLookup<T> parent() { return parent; }

            @Override
            public Optional<HolderSet.Named<T>> get(TagKey<T> key) {
                return Optional.of(parent.get(key).orElseGet(() -> HolderSet.emptyNamed(parent, key)));
            }
        };
    }
    //?} else {
    /*private static HolderLookup.Provider tolerant(RegistryAccess access) {
        return new HolderLookup.Provider() {
            @Override
            public Stream<ResourceKey<? extends Registry<?>>> listRegistries() { return access.listRegistries(); }

            @Override
            public <T> Optional<HolderLookup.RegistryLookup<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                return access.registry(key).map(registry -> tolerantLookup(registryOf(registry)));
            }
        };
    }

    private static <T> HolderLookup.RegistryLookup<T> tolerantLookup(Registry<T> registry) {
        var parent = registry.asLookup();
        var scratch = new MappedRegistry<T>(registry.key(), Lifecycle.stable());
        return new HolderLookup.RegistryLookup.Delegate<>() {
            @Override
            public HolderLookup.RegistryLookup<T> parent() { return parent; }

            @Override
            public Optional<HolderSet.Named<T>> get(TagKey<T> key) {
                return Optional.of(parent.get(key).orElseGet(() -> scratch.getOrCreateTag(key)));
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> Registry<T> registryOf(Registry<? extends T> registry) { return (Registry<T>) registry; }
    *///?}

    //? if >=26.3 {
    /** Whether the registry holds the element id. */
    private static boolean exists(HolderLookup.Provider registries, ResourceKey<? extends Registry<?>> registry, Identifier id) {
        ResourceKey<Registry<Object>> key = registryCast(registry);
        return registries.lookup(key).flatMap(live -> live.get(ResourceKey.create(key, id))).isPresent();
    }

    /** The codec the reload reads a reloadable registry's elements with. */
    @SuppressWarnings("unchecked")
    private static <T> com.mojang.serialization.Codec<T> reloadableCodec(ResourceKey<Registry<T>> registry) {
        return (com.mojang.serialization.Codec<T>) RegistryDataLoader.RELOADABLE_REGISTRIES.stream()
            .filter(data -> data.key().equals(registry)).findFirst().orElseThrow().elementCodec();
    }
    //?}

    @SuppressWarnings("unchecked")
    private static <T> ResourceKey<Registry<T>> registryCast(ResourceKey<? extends Registry<?>> key) { return (ResourceKey<Registry<T>>) key; }

    private static boolean contains(Iterable<Identifier> ids, Identifier id) {
        for (var each : ids) if (each.equals(id)) return true;
        return false;
    }

    /** JSON as the game's strict loaders read it. */
    private static JsonElement strict(Data file) {
        //? if >=26.3 {
        return StrictJsonParser.parse(read(file));
        //?} else
        //return GsonHelper.fromJson(GSON, read(file), JsonElement.class, false);
    }

    /** JSON as the game's lenient loaders read it. */
    private static JsonElement lenient(Data file) { return JsonParser.parseString(read(file)); }

    private static String read(Data file) {
        try { return file.file().text(); }
        catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    static String message(Throwable failure) {
        if (failure instanceof StackOverflowError) return "It is nested too deeply for the game to read.";
        while ((failure instanceof java.util.concurrent.CompletionException || failure.getMessage() == null) && failure.getCause() != null)
            failure = failure.getCause();
        String text = failure.getMessage();
        // Gson's messages end with a pointer to its troubleshooting page.
        if (text != null) text = text.replaceAll("\\s*See https://github\\.com/google/gson/\\S*", "");
        return text == null || text.isBlank() ? failure.getClass().getSimpleName() : text;
    }
}
