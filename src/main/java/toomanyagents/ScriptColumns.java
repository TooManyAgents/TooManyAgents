package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.SectionPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * The chunks a script sees: those its render distance keeps loaded around the body. Each chunk is sent
 * once when it comes into range, then only its block and light changes, as Minecraft does for clients.
 */
final class ScriptColumns {
    // Writing a chunk takes up to a millisecond or two of the server's tick, so a frame carries at most 9 (the 3x3
    // around the body); the rest follow on later ticks, nearest first.
    private static final int NEW_COLUMNS_PER_FRAME = 9, CHANGES_PER_FRAME = 4096;
    private static final BitSet NONE = new BitSet(0);
    private ServerLevel level;
    private final Set<Long> sent = new HashSet<>();
    private final Set<BlockPos> blocks = new LinkedHashSet<>();
    private final Set<SectionPos> light = new LinkedHashSet<>();
    private boolean more;
    private GroundSight sight;

    /** Whether loaded chunks are still waiting to be sent. */
    boolean incomplete() { return more; }
    /** Whether blocks changed in chunks the script has. */
    boolean hasChanges() { return !blocks.isEmpty(); }

    void changed(ScriptChunkChangeEvent event) {
        if (event.level != level) return;
        if (event.block != null) {
            changed(event.block);
            if (sight != null) {
                sight.changed(level, event.block);
                // A change can lower its column's ground and open up the blocks beside and under it, which then show as they
                // are with nothing else to say so: the shaft floor under a body that dug down to it, or a cave it dug into.
                for (var side : net.minecraft.core.Direction.values()) changed(event.block.relative(side));
                if (level.getBlockState(event.block).isAir() && !level.dimensionType().hasCeiling())
                    for (var below = event.block.below(GroundSight.SURFACE + 1); !level.isOutsideBuildHeight(below) && !sight.hides(level, below); below = below.below()) {
                        changed(below);
                        light.add(SectionPos.of(below));
                    }
            }
        }
        if (event.light != null && sent.contains(Compat.key(event.light.chunk()))) light.add(event.light);
    }

    private void changed(BlockPos pos) {
        if (!sent.contains(ChunkPos.pack(pos)) || level.isOutsideBuildHeight(pos)) return;
        // Too many changes at once (an explosion, /fill): send the whole chunk again instead.
        if (blocks.size() < CHANGES_PER_FRAME) blocks.add(pos);
        else sent.remove(ChunkPos.pack(pos));
    }

    /** sight is what the body knows of the ground around it, or null for a body that sees all of it. */
    JsonObject snapshot(ServerLevel level, Mob body, int radius, GroundSight sight) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("columns_require_server_thread");
        if (level != this.level) { sent.clear(); blocks.clear(); light.clear(); this.level = level; }
        // A script's first look is a fresh one: the ground may have changed while nothing was watching.
        if (sight != this.sight && sight != null) sight.changed();
        this.sight = sight;
        // What the body's space has just reached is a change like any other: the rock it was taken for turns out to be
        // something else. Before any chunk is written, so a new chunk has it too.
        if (sight != null) for (var found : sight.look(level, body)) {
            blocks.add(found);
            light.add(SectionPos.of(found));
        }
        var center = body.blockPosition();
        var wanted = new ArrayList<ChunkPos>();
        int x0 = Math.floorDiv(center.getX() - radius, 16), x1 = Math.floorDiv(center.getX() + radius, 16);
        int z0 = Math.floorDiv(center.getZ() - radius, 16), z1 = Math.floorDiv(center.getZ() + radius, 16);
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) wanted.add(new ChunkPos(x, z));
        var middle = body.chunkPosition();
        wanted.sort(java.util.Comparator.comparingInt(pos -> pos.getChessboardDistance(middle)));

        var removed = new JsonArray();
        var keep = new HashSet<Long>();
        var columns = new JsonObject();
        var nbtBudget = new ScriptNbt.Budget(262_144, 4 * 1024 * 1024);
        more = false;
        for (var pos : wanted) {
            // getChunkNow never starts a load/generation operation.
            //? if >=26.1 {
            int x = pos.x(), z = pos.z();
            //?} else
            //int x = pos.x, z = pos.z;
            var chunk = level.getChunkSource().getChunkNow(x, z);
            if (chunk == null || !chunk.isLightCorrect() || !level.getWorldBorder().isWithinBounds(pos)) continue;
            long key = Compat.key(pos);
            if (sent.contains(key)) { keep.add(key); continue; }
            if (more || columns.size() >= NEW_COLUMNS_PER_FRAME) { more = true; continue; }
            var column = column(level, chunk, nbtBudget, sight);
            // Its block entities didn't fit what earlier columns left: it comes whole in a later frame.
            if (column == null) { more = true; continue; }
            columns.add(x + "," + z, column);
            keep.add(key);
        }
        for (long key : sent) if (!keep.contains(key)) removed.add(ChunkPos.getX(key) + "," + ChunkPos.getZ(key));

        // Changes in chunks sent before this frame; a new or removed chunk's changes are already in it, or moot.
        var changes = new JsonArray();
        var entities = new JsonArray();
        var later = new ArrayList<BlockPos>();
        for (var pos : blocks) {
            long key = ChunkPos.pack(pos);
            if (!sent.contains(key) || !keep.contains(key)) continue;
            var state = level.getBlockState(pos);
            var shown = sight == null ? state : sight.shown(level.getChunkAt(pos), pos, state);
            var entity = shown == state && state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
            var tag = entity == null ? null : entity.getUpdateTag(level.registryAccess());
            JsonObject nbt = null;
            if (tag != null && !tag.isEmpty()) {
                boolean untouched = nbtBudget.untouched();
                nbt = ScriptNbt.typedWithin(tag, nbtBudget);
                // A change whose data would fit a frame of its own waits for the next, rather than reading as none.
                if (nbt == null && !untouched) { later.add(pos); continue; }
            }
            changes.add(pos.getX()); changes.add(pos.getY()); changes.add(pos.getZ()); changes.add(Block.getId(shown));
            entities.add(JsonState.object("x", pos.getX(), "y", pos.getY(), "z", pos.getZ(), "nbt", nbt));
        }
        var lights = new JsonArray();
        var surfaces = new HashMap<Long, int[]>();
        for (var section : light) {
            long key = Compat.key(section.chunk());
            if (!sent.contains(key) || !keep.contains(key)) continue;
            if (section.y() < level.getMinSectionY() - 1 || section.y() > maxSection(level)) continue;
            var hidden = sight == null ? NONE : sight.hidden(section,
                surfaces.computeIfAbsent(key, chunk -> GroundSight.surfaces(level.getChunk(section.x(), section.z()))));
            lights.add(JsonState.object("x", section.x(), "y", section.y(), "z", section.z(),
                "sky", light(level, section.chunk(), section.y(), LightLayer.SKY, hidden),
                "block", light(level, section.chunk(), section.y(), LightLayer.BLOCK, hidden)));
        }
        blocks.clear(); light.clear();
        blocks.addAll(later);
        if (!later.isEmpty()) more = true;
        sent.clear(); sent.addAll(keep);
        return JsonState.object("columns", columns, "removed", removed, "blocks", changes, "blockEntities", entities,
            "light", lights, "minY", level.getMinY(), "worldHeight", level.getHeight(),
            "dimension", level.dimension().identifier().toString(), "radius", radius, "more", more);
    }

    /** The column, or null when its block entities don't fit what is left of a budget others have used. */
    private static JsonObject column(ServerLevel level, LevelChunk chunk, ScriptNbt.Budget nbtBudget, GroundSight sight) {
        boolean first = nbtBudget.untouched();
        var sections = chunk.getSections().clone();
        var surface = sight == null ? null : GroundSight.surfaces(chunk);
        if (sight != null) {
            sight.faces(chunk, surface);
            for (int i = 0; i < sections.length; i++) sections[i] = unseen(level, sections[i], chunk.getPos(), level.getSectionYFromSectionIndex(i), sight, surface);
        }
        var buffer = new FriendlyByteBuf(Unpooled.buffer(4096, 2 * 1024 * 1024));
        byte[] wire;
        try {
            //? if >=1.21.2 {
            var biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
            //?} else
            //var biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
            for (var section : sections) write(buffer, section, biomes);
            wire = new byte[buffer.readableBytes()]; buffer.readBytes(wire);
        } catch (IndexOutOfBoundsException tooLarge) { throw new IllegalStateException("column_wire_limit"); }
        finally { buffer.release(); }
        var pos = chunk.getPos();
        //? if >=26.1 {
        var row = JsonState.object("x", pos.x(), "z", pos.z(), "minY", level.getMinY(),
        //?} else
        //var row = JsonState.object("x", pos.x, "z", pos.z, "minY", level.getMinY(),
            "worldHeight", level.getHeight(), "data", Base64.getEncoder().encodeToString(wire));
        var sky = new JsonArray(); var block = new JsonArray();
        for (int y = level.getMinSectionY() - 1; y <= maxSection(level); y++) {
            var hidden = sight == null ? NONE : sight.hidden(SectionPos.of(pos, y), surface);
            sky.add(light(level, pos, y, LightLayer.SKY, hidden));
            block.add(light(level, pos, y, LightLayer.BLOCK, hidden));
        }
        row.add("skyLight", sky); row.add("blockLight", block);
        // A block entity whose data could never fit is left out, as one with none: a dense base of another mod's machines
        // can't fail the frame.
        var entities = new JsonArray();
        int bytes = 0;
        for (var entity : chunk.getBlockEntities().values()) {
            if (entities.size() >= 4096) break;
            if (sight != null && sight.shown(chunk, entity.getBlockPos(), entity.getBlockState()) != entity.getBlockState()) continue;
            var tag = entity.getUpdateTag(level.registryAccess());
            if (tag.isEmpty()) continue;
            var nbt = ScriptNbt.typedWithin(tag, nbtBudget);
            if (nbt == null && !first) return null;
            if (nbt == null) continue;
            var p = entity.getBlockPos();
            var record = JsonState.object("x", p.getX() & 15, "y", p.getY(), "z", p.getZ() & 15, "nbt", nbt);
            int size = record.toString().getBytes(StandardCharsets.UTF_8).length;
            if (bytes + size > 1024 * 1024) continue;
            bytes += size;
            entities.add(record);
        }
        row.add("blockEntities", entities);
        return row;
    }

    /**
     * A section as scripts read it, the same whatever the game version: 1.21.1's network layout. The count is of
     * non-air blocks plus fluids, then the block states and the biomes, each as bits, palette and length-prefixed longs.
     */
    private static void write(FriendlyByteBuf out, LevelChunkSection section, Registry<Biome> biomes) {
        var states = section.getStates();
        var distinct = new ArrayList<BlockState>();
        int[] count = {0};
        states.count((state, n) -> {
            distinct.add(state);
            if (!state.isEmpty()) count[0] += n;
            if (!state.getFluidState().isEmpty()) count[0] += n;
        });
        out.writeShort(count[0]);
        if (distinct.size() == 1) single(out, Block.getId(distinct.getFirst()));
        else {
            var ids = new int[4096];
            for (int i = 0; i < ids.length; i++) ids[i] = Block.getId(states.get(i & 15, i >> 8, i >> 4 & 15));
            container(out, ids, 4, 8, ceilLog2(Block.BLOCK_STATE_REGISTRY.size()));
        }
        var biomeIds = new int[64];
        for (int i = 0; i < biomeIds.length; i++) biomeIds[i] = biomes.getId(section.getBiomes().get(i & 3, i >> 4, i >> 2 & 3).value());
        container(out, biomeIds, 1, 3, ceilLog2(biomes.size()));
    }

    /** Values as a paletted container: one value alone, else a palette up to indirect bits, else global ids. Longs don't span. */
    private static void container(FriendlyByteBuf out, int[] values, int fewestBits, int indirect, int global) {
        var palette = new IntArrayList();
        var index = new Int2IntOpenHashMap();
        for (int value : values) if (!index.containsKey(value)) { index.put(value, palette.size()); palette.add(value); }
        if (palette.size() == 1) { single(out, palette.getInt(0)); return; }
        int bits = Math.max(fewestBits, ceilLog2(palette.size()));
        boolean paletted = bits <= indirect;
        if (!paletted) bits = global;
        out.writeByte(bits);
        if (paletted) { out.writeVarInt(palette.size()); for (int id : palette) out.writeVarInt(id); }
        int perLong = 64 / bits, longs = (values.length + perLong - 1) / perLong;
        out.writeVarInt(longs);
        for (int word = 0; word < longs; word++) {
            long packed = 0;
            for (int j = 0, i = word * perLong; j < perLong && i < values.length; j++, i++)
                packed |= (long) (paletted ? index.get(values[i]) : values[i]) << (j * bits);
            out.writeLong(packed);
        }
    }

    /** One value alone: no bits, the value, no longs. */
    private static void single(FriendlyByteBuf out, int value) { out.writeByte(0); out.writeVarInt(value); out.writeVarInt(0); }

    private static int ceilLog2(int size) { return 32 - Integer.numberOfLeadingZeros(size - 1); }

    /** The section as the body knows it: a copy with what it doesn't know turned to rock, or the section itself when it knows all of it. */
    private static LevelChunkSection unseen(ServerLevel level, LevelChunkSection section, ChunkPos chunk, int sectionY, GroundSight sight, int[] surface) {
        int bottom = sectionY << 4;
        //? if >=26.1 {
        var known = sight.known(chunk.x(), sectionY, chunk.z());
        //?} else
        //var known = sight.known(chunk.x, sectionY, chunk.z);
        var states = GroundSight.unseen(section.getStates(), bottom, known, GroundSight.ground(level, bottom), surface);
        return states == section.getStates() ? section : rock(section, states);
    }

    /** The section above the highest, as 1.21.1's exclusive getMaxSection() named it, where light still reaches. */
    private static int maxSection(ServerLevel level) { return level.getMinSectionY() + level.getSectionsCount(); }

    private static LevelChunkSection rock(LevelChunkSection section, PalettedContainer<BlockState> states) {
        var copy = new LevelChunkSection(states, section.getBiomes());
        copy.recalcBlockCounts();
        return copy;
    }

    /** A section's light, one value when it is all the same, and dark in the hidden cells. */
    private static JsonElement light(ServerLevel level, ChunkPos chunk, int sectionY, LightLayer kind, BitSet hidden) {
        if (kind == LightLayer.SKY && !level.dimensionType().hasSkyLight() || hidden.cardinality() == 4096) return new JsonPrimitive(0);
        var listener = level.getLightEngine().getLayerListener(kind);
        var layer = listener.getDataLayerData(SectionPos.of(chunk, sectionY));
        if (layer != null && layer.isDefinitelyHomogenous() && hidden.isEmpty()) return new JsonPrimitive(layer.get(0, 0, 0));
        byte[] bytes;
        // The layer is the light engine's own, so cells are darkened in a copy.
        if (layer != null) bytes = hidden.isEmpty() ? layer.getData() : layer.copy().getData();
        else if (kind == LightLayer.BLOCK) return new JsonPrimitive(0);
        else {
            // Missing sky sections inherit the next layer's bottom X/Z plane.
            // Query native light for that plane instead of assuming bright air.
            bytes = new byte[2048];
            var p = new BlockPos.MutableBlockPos();
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x += 2) {
                int a = listener.getLightValue(p.set(chunk.getMinBlockX() + x, sectionY * 16, chunk.getMinBlockZ() + z));
                int b = listener.getLightValue(p.set(chunk.getMinBlockX() + x + 1, sectionY * 16, chunk.getMinBlockZ() + z));
                for (int y = 0; y < 16; y++) bytes[(y * 256 + z * 16 + x) / 2] = (byte)(a | b << 4);
            }
        }
        for (int cell = hidden.nextSetBit(0); cell >= 0; cell = hidden.nextSetBit(cell + 1)) bytes[cell >> 1] &= (byte) ((cell & 1) == 0 ? 0xF0 : 0x0F);
        int value = bytes[0] & 15, packed = value | value << 4;
        boolean uniform = true;
        for (byte b : bytes) if ((b & 255) != packed) { uniform = false; break; }
        return uniform ? new JsonPrimitive(value) : new JsonPrimitive(Base64.getEncoder().encodeToString(bytes));
    }
}
