package toomanyagents;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * The chunks a script sees: those its render distance keeps loaded around the body. Each chunk is sent
 * once when it comes into range, then only its block and light changes, as Minecraft does for clients.
 */
final class ScriptColumns {
    // A script decodes each new chunk within its 1 s CPU slice, so a frame carries at most 9 (the 3x3
    // around the body); the rest follow on later ticks, nearest first.
    private static final int NEW_COLUMNS_PER_FRAME = 9, CHANGES_PER_FRAME = 4096;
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
        if (event.block != null && sight != null) sight.changed();
        if (event.block != null && sent.contains(ChunkPos.asLong(event.block))) {
            // Too many changes at once (an explosion, /fill): send the whole chunk again instead.
            if (blocks.size() < CHANGES_PER_FRAME) blocks.add(event.block);
            else sent.remove(ChunkPos.asLong(event.block));
        }
        if (event.light != null && sent.contains(event.light.chunk().toLong())) light.add(event.light);
    }

    /** sight is what the body knows of the ground around it, or null for a body that sees all of it. */
    JsonObject snapshot(ServerLevel level, Mob body, int radius, GroundSight sight) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("columns_require_server_thread");
        if (level != this.level) { sent.clear(); blocks.clear(); light.clear(); this.level = level; }
        // What the body's space has just reached is a change like any other: the rock it was taken for turns out to be
        // something else. Before any chunk is written, so a new chunk has it too.
        // A script's first look is a fresh one: the ground may have changed while nothing was watching.
        if (sight != this.sight && sight != null) sight.changed();
        this.sight = sight;
        if (sight != null) blocks.addAll(sight.look(level, body));
        var center = body.blockPosition();
        var wanted = new ArrayList<ChunkPos>();
        int x0 = Math.floorDiv(center.getX() - radius, 16), x1 = Math.floorDiv(center.getX() + radius, 16);
        int z0 = Math.floorDiv(center.getZ() - radius, 16), z1 = Math.floorDiv(center.getZ() + radius, 16);
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) wanted.add(new ChunkPos(x, z));
        var middle = body.chunkPosition();
        wanted.sort(java.util.Comparator.comparingInt(pos -> Math.max(Math.abs(pos.x - middle.x), Math.abs(pos.z - middle.z))));

        var removed = new JsonArray();
        var keep = new HashSet<Long>();
        var columns = new JsonObject();
        var nbtBudget = new ScriptNbt.Budget(262_144, 4 * 1024 * 1024);
        more = false;
        for (var pos : wanted) {
            // getChunkNow never starts a load/generation operation.
            var chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
            if (chunk == null || !chunk.isLightCorrect() || !level.getWorldBorder().isWithinBounds(pos)) continue;
            if (sent.contains(pos.toLong())) { keep.add(pos.toLong()); continue; }
            if (columns.size() >= NEW_COLUMNS_PER_FRAME) { more = true; continue; }
            columns.add(pos.x + "," + pos.z, column(level, chunk, nbtBudget, sight));
            keep.add(pos.toLong());
        }
        for (long key : sent) if (!keep.contains(key)) removed.add(ChunkPos.getX(key) + "," + ChunkPos.getZ(key));

        // Changes in chunks sent before this frame; a new or removed chunk's changes are already in it, or moot.
        var changes = new JsonArray();
        var entities = new JsonArray();
        for (var pos : blocks) {
            long key = ChunkPos.asLong(pos);
            if (!sent.contains(key) || !keep.contains(key)) continue;
            var state = level.getBlockState(pos);
            var shown = sight == null ? state : sight.shown(level.getChunkAt(pos), pos, state);
            changes.add(pos.getX()); changes.add(pos.getY()); changes.add(pos.getZ()); changes.add(Block.getId(shown));
            var entity = shown == state && state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
            var tag = entity == null ? null : entity.getUpdateTag(level.registryAccess());
            entities.add(JsonState.object("x", pos.getX(), "y", pos.getY(), "z", pos.getZ(),
                "nbt", tag == null || tag.isEmpty() ? null : ScriptNbt.typed(tag, nbtBudget)));
        }
        var lights = new JsonArray();
        for (var section : light) {
            long key = section.chunk().toLong();
            if (!sent.contains(key) || !keep.contains(key)) continue;
            if (section.y() < level.getMinSection() - 1 || section.y() > level.getMaxSection()) continue;
            lights.add(JsonState.object("x", section.x(), "y", section.y(), "z", section.z(),
                "sky", light(level, section.chunk(), section.y(), LightLayer.SKY),
                "block", light(level, section.chunk(), section.y(), LightLayer.BLOCK)));
        }
        blocks.clear(); light.clear();
        sent.clear(); sent.addAll(keep);
        return JsonState.object("columns", columns, "removed", removed, "blocks", changes, "blockEntities", entities,
            "light", lights, "minY", level.getMinBuildHeight(), "worldHeight", level.getHeight(),
            "dimension", level.dimension().location().toString(), "radius", radius);
    }

    private static JsonObject column(ServerLevel level, LevelChunk chunk, ScriptNbt.Budget nbtBudget, GroundSight sight) {
        var sections = chunk.getSections().clone();
        if (sight != null) {
            var surface = new int[256];
            int lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
            for (int i = 0; i < 256; i++) {
                surface[i] = GroundSight.surface(chunk, i & 15, i >> 4);
                lowest = Math.min(lowest, surface[i]); highest = Math.max(highest, surface[i]);
            }
            for (int i = 0; i < sections.length; i++) sections[i] = unseen(level, sections[i], chunk.getPos(), level.getSectionYFromSectionIndex(i), sight, surface, lowest, highest);
        }
        int size = 0;
        for (var section : sections) size = Math.addExact(size, section.getSerializedSize());
        if (size > 2 * 1024 * 1024) throw new IllegalStateException("column_wire_limit");
        var buffer = new FriendlyByteBuf(Unpooled.buffer(size, size));
        byte[] wire;
        try {
            for (var section : sections) section.write(buffer);
            wire = new byte[buffer.readableBytes()]; buffer.readBytes(wire);
        } finally { buffer.release(); }
        var pos = chunk.getPos();
        var row = JsonState.object("x", pos.x, "z", pos.z, "minY", level.getMinBuildHeight(),
            "worldHeight", level.getHeight(), "data", Base64.getEncoder().encodeToString(wire));
        var sky = new JsonArray(); var block = new JsonArray();
        for (int y = level.getMinSection() - 1; y <= level.getMaxSection(); y++) {
            sky.add(light(level, pos, y, LightLayer.SKY));
            block.add(light(level, pos, y, LightLayer.BLOCK));
        }
        row.add("skyLight", sky); row.add("blockLight", block);
        var entities = new JsonArray();
        int bytes = 0;
        for (var entity : chunk.getBlockEntities().values()) {
            if (sight != null && sight.shown(chunk, entity.getBlockPos(), entity.getBlockState()) != entity.getBlockState()) continue;
            var tag = entity.getUpdateTag(level.registryAccess());
            if (tag.isEmpty()) continue;
            if (entities.size() >= 4096) throw new IllegalStateException("column_block_entity_limit");
            var p = entity.getBlockPos();
            var record = JsonState.object("x", p.getX() & 15, "y", p.getY(), "z", p.getZ() & 15,
                "nbt", ScriptNbt.typed(tag, nbtBudget));
            bytes += record.toString().getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 1024 * 1024) throw new IllegalStateException("column_block_entity_bytes");
            entities.add(record);
        }
        row.add("blockEntities", entities);
        return row;
    }

    /**
     * The section as the body knows it: a copy with what it doesn't know turned to rock, or the section itself when it
     * knows all of it. surface is each column's lowest height that shows from above, and lowest and highest its range.
     */
    private static LevelChunkSection unseen(ServerLevel level, LevelChunkSection section, ChunkPos chunk, int sectionY, GroundSight sight, int[] surface, int lowest, int highest) {
        int bottom = sectionY << 4;
        // All above ground: only ore can be hidden.
        if (bottom >= highest && (section.hasOnlyAir() || !section.maybeHas(GroundSight::ore))) return section;
        var known = sight.known(chunk.x, sectionY, chunk.z);
        var ground = GroundSight.ground(level, bottom);
        // All below ground and none of it reached: solid rock.
        if (known == null && bottom + 15 < lowest) return rock(section, new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, ground, PalettedContainer.Strategy.SECTION_STATES));
        var hidden = new IntArrayList();
        BlockState last = null;
        boolean ore = false;
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int cell = x | z << 4 | y << 8;
            if (known != null && known.get(cell)) continue;
            var state = section.getBlockState(x, y, z);
            if (state == ground) continue;
            if (state != last) { last = state; ore = GroundSight.ore(state); }
            if (ore || bottom + y < surface[x | z << 4]) hidden.add(cell);
        }
        if (hidden.isEmpty()) return section;
        // A copied container still grows the original's palette, so a copy only takes rock the section already has;
        // otherwise the section is built again cell by cell into a container of its own.
        PalettedContainer<BlockState> states;
        if (section.maybeHas(state -> state == ground)) states = section.getStates().copy();
        else {
            states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) states.getAndSetUnchecked(x, y, z, section.getBlockState(x, y, z));
        }
        for (int i = 0; i < hidden.size(); i++) {
            int cell = hidden.getInt(i);
            states.getAndSetUnchecked(cell & 15, cell >> 8, cell >> 4 & 15, ground);
        }
        return rock(section, states);
    }

    private static LevelChunkSection rock(LevelChunkSection section, PalettedContainer<BlockState> states) {
        var copy = new LevelChunkSection(states, section.getBiomes());
        copy.recalcBlockCounts();
        return copy;
    }

    private static JsonElement light(ServerLevel level, ChunkPos chunk, int sectionY, LightLayer kind) {
        if (kind == LightLayer.SKY && !level.dimensionType().hasSkyLight()) return new JsonPrimitive(0);
        var listener = level.getLightEngine().getLayerListener(kind);
        var layer = listener.getDataLayerData(SectionPos.of(chunk.x, sectionY, chunk.z));
        if (layer != null && layer.isDefinitelyHomogenous()) return new JsonPrimitive(layer.get(0, 0, 0));
        byte[] bytes;
        if (layer != null) bytes = layer.getData();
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
        int value = bytes[0] & 15, packed = value | value << 4;
        boolean uniform = true;
        for (byte b : bytes) if ((b & 255) != packed) { uniform = false; break; }
        return uniform ? new JsonPrimitive(value) : new JsonPrimitive(Base64.getEncoder().encodeToString(bytes));
    }
}
