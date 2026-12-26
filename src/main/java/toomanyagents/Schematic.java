package toomanyagents;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.datafixers.DataFixer;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.*;

/**
 * A build plan: a box of block states, some cells left as "don't care". Read from a vanilla structure (.nbt),
 * a Sponge schematic (.schem v1-3) or a Litematica schematic (.litematic), or from an agent's own block list.
 * Files go through vanilla's structure upgrader, so blocks from older versions come out as today's.
 */
final class Schematic {
    static final int MAX_CELLS = 1 << 20;
    private static final int UNKNOWN = -1;
    // An upgraded block state's name in NBT.
    private static final String STATE_NAME = /*? if >=26.3 {*/"id"/*?} else {*//*"Name"*//*?}*/;

    final int sizeX, sizeY, sizeZ;
    final List<BlockState> palette;
    // Palette index per cell, or -1 where the plan doesn't care. Index x + sizeX * (z + sizeZ * y).
    final int[] cells;
    final Map<Integer, CompoundTag> blockEntities;
    // Blocks in the file this game doesn't know (other versions or mods); their cells are left as "don't care".
    final Set<String> unknown;
    // How many cells of a capture are left as "don't care" because the body hasn't seen that ground.
    final int unseen;

    private Schematic(int sizeX, int sizeY, int sizeZ, List<BlockState> palette, int[] cells,
                      Map<Integer, CompoundTag> blockEntities, Set<String> unknown, int unseen) {
        this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
        this.palette = palette; this.cells = cells; this.blockEntities = blockEntities; this.unknown = unknown; this.unseen = unseen;
    }

    int index(int x, int y, int z) { return x + sizeX * (z + sizeZ * y); }

    /** About how much memory the plan takes: its cells and the block data it keeps. */
    long bytes() {
        long total = 4L * cells.length;
        for (var data : blockEntities.values()) total += data.sizeInBytes();
        return total;
    }

    /** The state wanted at a cell, or null where the plan doesn't care. */
    BlockState at(int index) { return cells[index] < 0 ? null : palette.get(cells[index]); }

    // Files

    /** limit: the most the file may unpack to, in bytes. It is read on the server thread, in the server's memory. */
    static Schematic read(byte[] bytes, HolderLookup<Block> blocks, DataFixer fixer, long limit) {
        CompoundTag root;
        try {
            var accounter = NbtAccounter.create(limit);
            root = bytes.length > 1 && bytes[0] == (byte) 0x1f && bytes[1] == (byte) 0x8b
                ? NbtIo.readCompressed(new ByteArrayInputStream(bytes), accounter)
                : NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes)), accounter);
        } catch (net.minecraft.nbt.NbtAccounterException large) {
            throw new IllegalStateException("schematic_too_large: it unpacks to more than " + limit / (1024 * 1024) + " MB");
        } catch (IOException | RuntimeException unreadable) {
            throw new IllegalStateException("schematic_unreadable: not an NBT file (.schem, .litematic or .nbt)");
        }
        if (root.get("Regions") instanceof CompoundTag) return litematic(root, blocks, fixer);
        if (root.get("Schematic") instanceof CompoundTag schematic) return sponge(schematic, blocks, fixer);
        if (root.get("Palette") instanceof CompoundTag) return sponge(root, blocks, fixer);
        if (root.get("size") instanceof ListTag && root.get("blocks") instanceof ListTag) return structure(root, blocks, fixer);
        if (root.contains("Materials")) throw new IllegalStateException(
            "schematic_legacy: this is an old MCEdit .schematic from before 1.13, which isn't supported; look for a .schem or .litematic version");
        throw new IllegalStateException("schematic_unknown_format: expected a .schem, .litematic or vanilla structure .nbt");
    }

    // Vanilla structure files, upgraded the way the game loads them.
    private static Schematic structure(CompoundTag root, HolderLookup<Block> blocks, DataFixer fixer) {
        nameBlockEntities(root);
        var tag = DataFixTypes.STRUCTURE.updateToCurrentVersion(fixer, root, NbtUtils.getDataVersion(root, 500));
        var size = list(tag, "size", Tag.TAG_INT);
        var box = new Builder(at(size, 0), at(size, 1), at(size, 2));
        var states = tag.get("palettes") instanceof ListTag ? list(tag, "palettes", Tag.TAG_LIST)./*? if >=1.21.5 {*/getListOrEmpty(0)/*?} else {*//*getList(0)*//*?}*/ : list(tag, "palette", Tag.TAG_COMPOUND);
        var palette = box.palette(states, blocks);
        for (var entry : list(tag, "blocks", Tag.TAG_COMPOUND)) {
            var block = (CompoundTag) entry;
            var pos = list(block, "pos", Tag.TAG_INT);
            int index = box.index(at(pos, 0), at(pos, 1), at(pos, 2)), state = Nbt.integer(block, "state", 0);
            box.cells[index] = state >= 0 && state < palette.length ? palette[state] : UNKNOWN;
            if (block.get("nbt") instanceof CompoundTag nbt) box.blockEntities.put(index, nbt);
        }
        return box.build();
    }

    // The upgrader upgrades what a block entity holds only by its id, which our captures left out before 26.3:
    // without it a chest's items stay as their version had them. A block entity missing one takes its block's.
    private static void nameBlockEntities(CompoundTag root) {
        var states = root.get("palettes") instanceof ListTag palettes && !palettes.isEmpty() && palettes.get(0) instanceof ListTag first
            ? first : list(root, "palette", Tag.TAG_COMPOUND);
        for (var entry : list(root, "blocks", Tag.TAG_COMPOUND)) {
            var block = (CompoundTag) entry;
            int state = Nbt.integer(block, "state", -1);
            if (!(block.get("nbt") instanceof CompoundTag nbt) || nbt.contains("id") || state < 0 || state >= states.size()
                || !(states.get(state) instanceof CompoundTag palette)) continue;
            // A block state is {Name, Properties} before data version 5006 and {id, properties} from it.
            var name = Identifier.tryParse(Nbt.string(palette, palette.contains("Name") ? "Name" : "id"));
            var found = name == null ? Optional.<Block>empty() : BuiltInRegistries.BLOCK.getOptional(name);
            if (found.isEmpty()) continue;
            var blockState = found.get().defaultBlockState();
            BuiltInRegistries.BLOCK_ENTITY_TYPE.stream().filter(type -> type.isValid(blockState)).findFirst()
                .ifPresent(type -> nbt.putString("id", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type).toString()));
        }
    }

    // Sponge .schem: v1 and v2 at the root, v3 nested with its blocks under "Blocks".
    private static Schematic sponge(CompoundTag tag, HolderLookup<Block> blocks, DataFixer fixer) {
        var box = new Builder(Nbt.integer(tag, "Width", 0) & 0xffff, Nbt.integer(tag, "Height", 0) & 0xffff, Nbt.integer(tag, "Length", 0) & 0xffff);
        var data = tag.get("Blocks") instanceof CompoundTag nested ? nested : tag;
        var names = Nbt.compound(data, "Palette");
        var states = new ListTag();
        var ids = new int[names.size()];
        int n = 0;
        for (var name : Nbt.keys(names)) {
            int id = Nbt.integer(names, name, 0);
            // The ids size an array below; a real palette numbers its entries from 0.
            if (id < 0 || id >= MAX_CELLS) throw new IllegalStateException("schematic_unreadable: its palette gives " + name + " the id " + id + ", far past its blocks");
            states.add(stateTag(name));
            ids[n++] = id;
        }
        var entities = new ListTag();
        for (var entry : list(data, data.contains("BlockEntities") ? "BlockEntities" : "TileEntities", Tag.TAG_COMPOUND)) {
            var source = (CompoundTag) entry;
            var pos = Nbt.ints(source, "Pos");
            var nbt = source.get("Data") instanceof CompoundTag inner ? inner.copy() : source.copy();
            nbt.remove("Pos"); nbt.remove("Id");
            nbt.putString("id", Nbt.string(source, "Id"));
            entities.add(blockEntity(pos[0], pos[1], pos[2], nbt));
        }
        var upgraded = upgrade(states, entities, tag.contains("DataVersion") ? Nbt.integer(tag, "DataVersion", 0) : -1, fixer);
        var byOrder = box.palette(list(upgraded, "palette", Tag.TAG_COMPOUND), blocks);
        var palette = new int[Arrays.stream(ids).max().orElse(-1) + 1];
        for (int i = 0; i < ids.length; i++) palette[ids[i]] = byOrder[i];
        var bytes = Nbt.bytes(data, data.contains("Data") ? "Data" : "BlockData");
        int at = 0;
        // Cells are varints in x, then z, then y order, the same order as ours.
        for (int index = 0; index < box.cells.length; index++) {
            int value = 0, shift = 0;
            byte b;
            do {
                if (at >= bytes.length) throw new IllegalStateException("schematic_truncated: block data ends early");
                b = bytes[at++];
                value |= (b & 0x7f) << shift;
                shift += 7;
            } while ((b & 0x80) != 0);
            box.cells[index] = value >= 0 && value < palette.length ? palette[value] : UNKNOWN;
        }
        box.addBlockEntities(upgraded);
        return box.build();
    }

    // Litematica: one or more regions, each with a palette and a bit-packed state array.
    private static Schematic litematic(CompoundTag root, HolderLookup<Block> blocks, DataFixer fixer) {
        var regions = Nbt.compound(root, "Regions");
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (var name : Nbt.keys(regions)) {
            var region = Nbt.compound(regions, name);
            var min = regionMin(region);
            var size = regionSize(region);
            minX = Math.min(minX, min.getX()); minY = Math.min(minY, min.getY()); minZ = Math.min(minZ, min.getZ());
            maxX = Math.max(maxX, min.getX() + size.getX()); maxY = Math.max(maxY, min.getY() + size.getY()); maxZ = Math.max(maxZ, min.getZ() + size.getZ());
        }
        if (minX == Integer.MAX_VALUE) throw new IllegalStateException("schematic_empty: the litematic has no regions");
        var box = new Builder(maxX - minX, maxY - minY, maxZ - minZ);
        int version = root.contains("MinecraftDataVersion") ? Nbt.integer(root, "MinecraftDataVersion", 0) : -1;
        for (var name : Nbt.keys(regions)) {
            var region = Nbt.compound(regions, name);
            var min = regionMin(region);
            var size = regionSize(region);
            int dx = min.getX() - minX, dy = min.getY() - minY, dz = min.getZ() - minZ;
            var entities = new ListTag();
            for (var entry : list(region, "TileEntities", Tag.TAG_COMPOUND)) {
                var nbt = ((CompoundTag) entry).copy();
                int x = Nbt.integer(nbt, "x", 0) + dx, y = Nbt.integer(nbt, "y", 0) + dy, z = Nbt.integer(nbt, "z", 0) + dz;
                nbt.remove("x"); nbt.remove("y"); nbt.remove("z");
                entities.add(blockEntity(x, y, z, nbt));
            }
            var upgraded = upgrade(list(region, "BlockStatePalette", Tag.TAG_COMPOUND), entities, version, fixer);
            var palette = box.palette(list(upgraded, "palette", Tag.TAG_COMPOUND), blocks);
            var longs = Nbt.longs(region, "BlockStates");
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(palette.length - 1));
            long mask = (1L << bits) - 1;
            for (int y = 0; y < size.getY(); y++) for (int z = 0; z < size.getZ(); z++) for (int x = 0; x < size.getX(); x++) {
                long i = ((long) y * size.getX() * size.getZ() + (long) z * size.getX() + x) * bits;
                int word = (int) (i >> 6), offset = (int) (i & 63);
                if (word >= longs.length || offset + bits > 64 && word + 1 >= longs.length) throw new IllegalStateException("schematic_truncated: block data ends early");
                long value = longs[word] >>> offset;
                if (offset + bits > 64) value |= longs[word + 1] << (64 - offset);
                int id = (int) (value & mask);
                box.cells[box.index(x + dx, y + dy, z + dz)] = id < palette.length ? palette[id] : UNKNOWN;
            }
            box.addBlockEntities(upgraded);
        }
        return box.build();
    }

    // A litematic region's position is one corner and its size may be negative; this is the min corner.
    private static BlockPos regionMin(CompoundTag region) {
        var pos = Nbt.compound(region, "Position");
        var size = Nbt.compound(region, "Size");
        return new BlockPos(number(pos, "x") + Math.min(0, number(size, "x") + 1),
            number(pos, "y") + Math.min(0, number(size, "y") + 1), number(pos, "z") + Math.min(0, number(size, "z") + 1));
    }

    private static BlockPos regionSize(CompoundTag region) {
        var size = Nbt.compound(region, "Size");
        return new BlockPos(Math.abs(number(size, "x")), Math.abs(number(size, "y")), Math.abs(number(size, "z")));
    }

    // A region's position or size, within the world's width so the sums of them can't overflow.
    private static int number(CompoundTag tag, String key) {
        int value = Nbt.integer(tag, key, 0);
        if (Math.abs((long) value) > 30_000_000) throw new IllegalStateException("schematic_too_large: a litematic region's " + key + " is " + value + ", wider than the world");
        return value;
    }

    // Runs a palette and block entities through the structure upgrader as a one-off structure.
    private static CompoundTag upgrade(ListTag palette, ListTag entities, int version, DataFixer fixer) {
        var tag = new CompoundTag();
        tag.put("palette", palette);
        tag.put("blocks", entities);
        tag.put("size", ints(1, 1, 1));
        tag.put("entities", new ListTag());
        int current = SharedConstants.WORLD_VERSION;
        //? if >=26.3 {
        // Block states have been {id, properties} since data version 5006, and {Name, Properties} as we build them before.
        if ((version < 0 ? current : version) >= 5006) for (var entry : palette) if (entry instanceof CompoundTag state) {
            if (state.remove("Name") instanceof Tag name) state.put("id", name);
            if (state.remove("Properties") instanceof Tag properties) state.put("properties", properties);
        }
        //?}
        return DataFixTypes.STRUCTURE.update(fixer, tag, version < 0 ? current : version, current);
    }

    // The list at key when its elements are all of type, else an empty one.
    private static ListTag list(CompoundTag tag, String key, int type) {
        var list = Nbt.list(tag, key);
        return list.stream().allMatch(element -> element.getId() == type) ? list : new ListTag();
    }

    // The int at i of a list of ints, or 0.
    private static int at(ListTag ints, int i) {
        //? if >=1.21.5 {
        return ints.getIntOr(i, 0);
        //?} else
        //return ints.getInt(i);
    }

    private static CompoundTag blockEntity(int x, int y, int z, CompoundTag nbt) {
        var entry = new CompoundTag();
        entry.put("pos", ints(x, y, z));
        entry.putInt("state", 0);
        entry.put("nbt", nbt);
        return entry;
    }

    private static ListTag ints(int... values) {
        var list = new ListTag();
        for (int value : values) list.add(IntTag.valueOf(value));
        return list;
    }

    // "minecraft:oak_stairs[facing=east]" as a structure palette entry, before the upgrader sees it.
    private static CompoundTag stateTag(String text) {
        var tag = new CompoundTag();
        int open = text.indexOf('[');
        tag.putString("Name", open < 0 ? text : text.substring(0, open));
        if (open >= 0 && text.endsWith("]")) {
            var properties = new CompoundTag();
            for (var pair : text.substring(open + 1, text.length() - 1).split(",")) {
                int eq = pair.indexOf('=');
                if (eq > 0) properties.put(pair.substring(0, eq).trim(), StringTag.valueOf(pair.substring(eq + 1).trim()));
            }
            tag.put("Properties", properties);
        }
        return tag;
    }

    // Agent block lists

    record Cell(int x, int y, int z, String state) {}

    /** Cells relative to the plan's min corner, which is moved to 0,0,0. Every block is checked, with suggestions. */
    static Schematic of(List<Cell> list, HolderLookup<Block> blocks) {
        if (list.isEmpty()) throw new IllegalStateException("schematic_empty: no blocks");
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (var cell : list) {
            minX = Math.min(minX, cell.x()); minY = Math.min(minY, cell.y()); minZ = Math.min(minZ, cell.z());
            maxX = Math.max(maxX, cell.x()); maxY = Math.max(maxY, cell.y()); maxZ = Math.max(maxZ, cell.z());
        }
        var box = new Builder((long) maxX - minX + 1, (long) maxY - minY + 1, (long) maxZ - minZ + 1);
        var ids = new HashMap<String, Integer>();
        var problems = new LinkedHashSet<String>();
        for (var cell : list) {
            Integer id = ids.get(cell.state());
            if (id == null) {
                try {
                    var parsed = BlockStateParser.parseForBlock(blocks, cell.state(), true);
                    id = box.add(parsed.blockState());
                } catch (CommandSyntaxException invalid) {
                    // Only the first few are reported, and each suggestion is a pass over every block.
                    if (problems.size() < 6) problems.add(problem(cell.state(), invalid, blocks));
                    id = UNKNOWN;
                }
                ids.put(cell.state(), id);
            }
            box.cells[box.index(cell.x() - minX, cell.y() - minY, cell.z() - minZ)] = id;
        }
        if (!problems.isEmpty()) throw new IllegalStateException("invalid_blocks: " + String.join("; ", problems));
        return box.build();
    }

    // The parser's complaint, with the closest block names or the block's valid properties.
    private static String problem(String text, CommandSyntaxException invalid, HolderLookup<Block> blocks) {
        int open = text.indexOf('[');
        var name = Identifier.tryParse((open < 0 ? text : text.substring(0, open)).split("\\{")[0].trim());
        var block = name == null ? Optional.<Block>empty() : BuiltInRegistries.BLOCK.getOptional(name);
        if (block.isEmpty()) {
            var asked = name == null ? text : name.getPath();
            // Block names are short, and a long one would slow every distance.
            var wanted = asked.substring(0, Math.min(asked.length(), 64));
            var close = BuiltInRegistries.BLOCK.keySet().stream().map(Identifier::getPath)
                .map(candidate -> Map.entry(distance(wanted, candidate), candidate)).sorted(Map.Entry.comparingByKey())
                .limit(3).map(Map.Entry::getValue).toList();
            return "unknown block '" + text + "' (did you mean " + String.join(", ", close) + "?)";
        }
        var properties = block.get().getStateDefinition().getProperties().stream().map(Schematic::values).toList();
        return "'" + text + "': " + invalid.getRawMessage().getString()
            + (properties.isEmpty() ? " (it has no properties)" : " (valid: " + String.join(", ", properties) + ")");
    }

    private static <T extends Comparable<T>> String values(net.minecraft.world.level.block.state.properties.Property<T> property) {
        return property.getName() + "=" + String.join("|", property.getPossibleValues().stream().map(property::getName).toList());
    }

    private static int distance(String a, String b) {
        var row = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) row[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int previous = row[0];
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int saved = row[j];
                row[j] = Math.min(Math.min(row[j] + 1, row[j - 1] + 1), previous + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                previous = saved;
            }
        }
        // Names containing what was asked for come first.
        return row[b.length()] - (b.contains(a) ? 100 : 0);
    }

    // Capturing and saving

    /** The blocks in a box of the world, with their block entities as saved, corner to corner. With sight, only as a body knows them. */
    static Schematic capture(net.minecraft.server.level.ServerLevel level, BlockPos a, BlockPos b, GroundSight sight) {
        var min = BlockPos.min(a, b);
        var max = BlockPos.max(a, b);
        var box = new Builder((long) max.getX() - min.getX() + 1, (long) max.getY() - min.getY() + 1, (long) max.getZ() - min.getZ() + 1);
        if (!level.hasChunksAt(min, max)) throw new IllegalStateException("box_unloaded: part of the box isn't loaded");
        var ground = new GroundSight.Reading(level, sight);
        for (var pos : BlockPos.betweenClosed(min, max)) {
            var state = ground.at(pos);
            if (state == null) { box.unseen++; continue; }
            int index = box.index(pos.getX() - min.getX(), pos.getY() - min.getY(), pos.getZ() - min.getZ());
            box.cells[index] = box.add(state);
            var entity = level.getBlockEntity(pos);
            if (entity != null) {
                // With its id, as a structure block saves it, so another version's upgrader can upgrade what it holds.
                var data = entity.saveWithoutMetadata(level.registryAccess());
                data.putString("id", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()).toString());
                box.blockEntities.put(index, data);
            }
        }
        return box.build();
    }

    /** The plan as a gzipped vanilla structure file, as a structure block saves it; "don't care" cells are left out. */
    byte[] write() {
        var states = new ListTag();
        for (var state : palette) states.add(NbtUtils.writeBlockState(state));
        var blocks = new ListTag();
        for (int y = 0; y < sizeY; y++) for (int z = 0; z < sizeZ; z++) for (int x = 0; x < sizeX; x++) {
            int index = index(x, y, z);
            if (cells[index] < 0) continue;
            var block = new CompoundTag();
            block.put("pos", ints(x, y, z));
            block.putInt("state", cells[index]);
            // Writing only reads the tag, so the plan's own goes in.
            if (blockEntities.containsKey(index)) block.put("nbt", blockEntities.get(index));
            blocks.add(block);
        }
        var root = new CompoundTag();
        root.put("size", ints(sizeX, sizeY, sizeZ));
        root.put("palette", states);
        root.put("blocks", blocks);
        root.put("entities", new ListTag());
        NbtUtils.addCurrentDataVersion(root);
        var out = new java.io.ByteArrayOutputStream();
        try {
            NbtIo.writeCompressed(root, out);
        } catch (IOException impossible) {
            throw new java.io.UncheckedIOException(impossible);
        }
        return out.toByteArray();
    }

    // Placing

    /** Where a plan lands: its min corner at origin after mirroring, then turning clockwise seen from above. */
    record Placement(BlockPos origin, Rotation rotation, Mirror mirror) {
        BlockPos size(Schematic plan) {
            var turned = StructureTemplate.transform(new BlockPos(plan.sizeX - 1, plan.sizeY - 1, plan.sizeZ - 1), mirror, rotation, BlockPos.ZERO);
            return new BlockPos(Math.abs(turned.getX()) + 1, plan.sizeY, Math.abs(turned.getZ()) + 1);
        }

        BlockPos world(Schematic plan, int x, int y, int z) {
            var far = StructureTemplate.transform(new BlockPos(plan.sizeX - 1, plan.sizeY - 1, plan.sizeZ - 1), mirror, rotation, BlockPos.ZERO);
            var turned = StructureTemplate.transform(new BlockPos(x, y, z), mirror, rotation, BlockPos.ZERO);
            return origin.offset(turned.getX() - Math.min(0, far.getX()), turned.getY(), turned.getZ() - Math.min(0, far.getZ()));
        }

        BlockState state(BlockState state) { return state.mirror(mirror).rotate(rotation); }
    }

    private static final class Builder {
        final int sizeX, sizeY, sizeZ;
        final int[] cells;
        final List<BlockState> palette = new ArrayList<>();
        final Map<BlockState, Integer> ids = new HashMap<>();
        final Map<Integer, CompoundTag> blockEntities = new HashMap<>();
        final Set<String> unknown = new TreeSet<>();
        int unseen;

        Builder(long x, long y, long z) {
            if (x < 1 || y < 1 || z < 1) throw new IllegalStateException("schematic_empty: no blocks");
            // Each side first, so the product can't overflow.
            if (x > MAX_CELLS || y > MAX_CELLS || z > MAX_CELLS || x * y * z > MAX_CELLS) throw new IllegalStateException("schematic_too_large: " + x + "x" + y + "x" + z
                + " is over " + MAX_CELLS + " cells; split it into parts");
            sizeX = (int) x; sizeY = (int) y; sizeZ = (int) z;
            cells = new int[sizeX * sizeY * sizeZ];
            Arrays.fill(cells, UNKNOWN);
        }

        int index(int x, int y, int z) {
            if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ) throw new IllegalStateException("schematic_block_outside_size");
            return x + sizeX * (z + sizeZ * y);
        }

        int add(BlockState state) {
            if (state.is(Blocks.STRUCTURE_VOID)) return UNKNOWN;
            return ids.computeIfAbsent(state, key -> { palette.add(key); return palette.size() - 1; });
        }

        // Upgraded palette entries as our ids; unknown blocks (other versions or mods) become "don't care".
        int[] palette(ListTag states, HolderLookup<Block> blocks) {
            var result = new int[states.size()];
            for (int i = 0; i < states.size(); i++) {
                var tag = states.get(i) instanceof CompoundTag state ? state : new CompoundTag();
                var name = Identifier.tryParse(Nbt.string(tag, STATE_NAME));
                if (name == null || !BuiltInRegistries.BLOCK.containsKey(name)) {
                    result[i] = UNKNOWN;
                    unknown.add(Nbt.string(tag, STATE_NAME));
                } else result[i] = add(NbtUtils.readBlockState(blocks, tag));
            }
            return result;
        }

        void addBlockEntities(CompoundTag upgraded) {
            for (var entry : list(upgraded, "blocks", Tag.TAG_COMPOUND)) {
                var block = (CompoundTag) entry;
                var pos = list(block, "pos", Tag.TAG_INT);
                blockEntities.put(index(at(pos, 0), at(pos, 1), at(pos, 2)), Nbt.compound(block, "nbt"));
            }
        }

        Schematic build() {
            // Keep block entities only where the cell holds a block that has one.
            blockEntities.keySet().removeIf(index -> cells[index] < 0 || !palette.get(cells[index]).hasBlockEntity());
            return new Schematic(sizeX, sizeY, sizeZ, List.copyOf(palette), cells, Map.copyOf(blockEntities), Set.copyOf(unknown), unseen);
        }
    }
}
