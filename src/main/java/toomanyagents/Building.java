package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluids;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.stream.Stream;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Compares a placed plan with the world. Server thread only. */
final class Building {
    private Building() {}

    private static final int EXAMPLES = 5;
    // Properties the game sets itself, from neighbours or while running; a block that differs only in these is done.
    private static final Set<String> DERIVED = Set.of("shape", "distance", "persistent", "power", "powered", "triggered", "lit",
        "snowy", "waterlogged", "instrument", "in_wall", "occupied", "attached", "disarmed", "has_book", "has_record", "bottom", "enabled");
    private static final Set<String> SIDES = Set.of("north", "east", "south", "west", "up", "down");

    /** Counts of each kind of difference, a few examples of each, and the materials still needed, as far as a body with this sight can tell. */
    static JsonObject diff(ServerLevel level, Schematic plan, Schematic.Placement placement, boolean ignoreAir, Inventory inventory, GroundSight sight) {
        var size = requireInsideWorld(level, plan, placement);
        int cells = 0, done = 0, missing = 0, wrong = 0, conflicts = 0, floating = 0, unloaded = 0, unseen = 0;
        var ground = new GroundSight.Reading(level, sight);
        var toFill = new HashSet<BlockPos>();
        var examples = new JsonObject();
        for (var kind : List.of("missing", "wrongState", "conflicts")) examples.add(kind, new JsonArray());
        var conflicting = new HashMap<String, Integer>();
        var need = new HashMap<Item, Integer>();
        for (int y = 0; y < plan.sizeY; y++) for (int z = 0; z < plan.sizeZ; z++) for (int x = 0; x < plan.sizeX; x++) {
            var planned = plan.at(plan.index(x, y, z));
            if (planned == null || ignoreAir && planned.isAir()) continue;
            cells++;
            var want = placement.state(planned);
            var pos = placement.world(plan, x, y, z);
            if (!level.hasChunkAt(pos)) { unloaded++; continue; }
            var have = ground.at(pos);
            if (have != null && matches(want, have)) { done++; continue; }
            // What unseen ground needs is counted too, as it may all be still to place.
            if (!want.isAir()) need.merge(item(want), count(want), Integer::sum);
            if (have == null) { unseen++; continue; }
            String kind;
            if (have.getBlock() == want.getBlock()) { wrong++; kind = "wrongState"; }
            else if (!want.isAir() && (have.isAir() || have.canBeReplaced())) { missing++; kind = "missing"; toFill.add(pos); }
            else { conflicts++; kind = "conflicts"; conflicting.merge(name(have.getBlock()), 1, Integer::sum); }
            if (y == 0 && !want.isAir() && ground.at(pos.below()) instanceof BlockState below && below.canBeReplaced()) floating++;
            var list = examples.getAsJsonArray(kind);
            if (list.size() < EXAMPLES) {
                var example = new JsonObject();
                example.add("at", Observations.coordinates(pos.getX(), pos.getY(), pos.getZ()));
                if (!kind.equals("missing")) example.addProperty("has", text(have));
                example.addProperty("wants", text(want));
                list.add(example);
            }
        }
        need.remove(null);
        var result = new JsonObject();
        result.add("size", Observations.coordinates(size.getX(), size.getY(), size.getZ()));
        result.add("origin", Observations.coordinates(placement.origin().getX(), placement.origin().getY(), placement.origin().getZ()));
        result.addProperty("cells", cells);
        result.addProperty("done", done);
        result.addProperty("missing", missing);
        result.addProperty("wrongState", wrong);
        result.addProperty("conflicts", conflicts);
        result.addProperty("floating", floating);
        result.addProperty("unanchored", unanchored(level, toFill, ground).size());
        result.addProperty("unloaded", unloaded);
        result.addProperty("unseen", unseen);
        var byBlock = new JsonObject();
        conflicting.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(10)
            .forEach(entry -> byBlock.addProperty(entry.getKey(), entry.getValue()));
        result.add("conflicting", byBlock);
        var materials = new JsonObject();
        need.entrySet().stream().sorted(Map.Entry.<Item, Integer>comparingByValue().reversed()).forEach(entry -> {
            var row = new JsonObject();
            row.addProperty("need", entry.getValue());
            row.addProperty("have", inventory.countItem(entry.getKey()));
            materials.add(name(entry.getKey()), row);
        });
        result.add("materials", materials);
        result.add("examples", examples);
        return result;
    }

    /** The placed plan's size, once it is known to fit inside the world. */
    private static BlockPos requireInsideWorld(ServerLevel level, Schematic plan, Schematic.Placement placement) {
        var size = placement.size(plan);
        int bottom = placement.origin().getY();
        long top = (long) bottom + size.getY() - 1;
        if (bottom < level.getMinY() || top >= level.getMinY() + level.getHeight())
            throw new IllegalStateException("build_outside_world: it spans y " + bottom + " to " + top
                + ", but blocks go from " + level.getMinY() + " to " + (level.getMinY() + level.getHeight() - 1));
        var far = placement.origin().offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);
        if (!level.isInWorldBounds(placement.origin()) || !level.isInWorldBounds(far))
            throw new IllegalStateException("build_outside_world: it reaches past the world's edge, " + net.minecraft.world.level.Level.MAX_LEVEL_SIZE + " blocks out; build it nearer the middle");
        return size;
    }

    /**
     * Cells to fill that no chain of faces, through other such cells, joins to a solid block in the world.
     * Blocks go in against a face, so nothing in this plan alone can ever hold these up.
     */
    static Set<BlockPos> unanchored(ServerLevel level, Set<BlockPos> cells, GroundSight.Reading ground) {
        var reached = new HashSet<BlockPos>();
        var queue = new ArrayDeque<BlockPos>();
        for (var pos : cells)
            for (var side : Direction.values()) {
                var next = pos.relative(side);
                // An unloaded or unseen neighbour may well be solid; only claim what is known.
                if (!cells.contains(next) && (!level.hasChunkAt(next) || !(ground.at(next) instanceof BlockState beside) || solid(beside))) {
                    reached.add(pos); queue.add(pos); break;
                }
            }
        while (!queue.isEmpty()) {
            var pos = queue.poll();
            for (var side : Direction.values()) {
                var next = pos.relative(side);
                if (cells.contains(next) && reached.add(next)) queue.add(next);
            }
        }
        var left = new HashSet<>(cells);
        left.removeAll(reached);
        return left;
    }

    private static boolean solid(BlockState state) { return !state.isAir() && !state.canBeReplaced(); }

    /** Size, block count and materials for the whole plan, before it is placed anywhere. */
    static JsonObject summary(Schematic plan) {
        int blocks = 0;
        var need = new HashMap<Item, Integer>();
        for (int i = 0; i < plan.cells.length; i++) {
            var state = plan.at(i);
            if (state == null || state.isAir()) continue;
            blocks++;
            need.merge(item(state), count(state), Integer::sum);
        }
        need.remove(null);
        var result = new JsonObject();
        result.add("size", Observations.coordinates(plan.sizeX, plan.sizeY, plan.sizeZ));
        result.addProperty("blocks", blocks);
        var materials = new JsonObject();
        need.entrySet().stream().sorted(Map.Entry.<Item, Integer>comparingByValue().reversed())
            .forEach(entry -> materials.addProperty(name(entry.getKey()), entry.getValue()));
        result.add("materials", materials);
        var unknown = new JsonArray();
        plan.unknown.forEach(unknown::add);
        result.add("unknown", unknown);
        result.addProperty("unseen", plan.unseen);
        return result;
    }

    enum Clear { NONE, REPLACEABLE, ALL }

    /**
     * One build: the cells still to place and the rules for placing them. A body places a cell like a player would,
     * minus the click: the cell is in reach and free, something is beside it to place against, the block can stand
     * there, and in survival one item is used. It sets the exact planned state, so orientation comes from the plan.
     */
    static final class Job {
        private final ServerLevel level;
        private final Schematic plan;
        private final Schematic.Placement placement;
        private final AgentHands hands;
        private final Clear clear;
        private final boolean creative;
        // As for a player: command, structure and jigsaw blocks, and the contents of spawners, signs and lecterns,
        // need creative and an owner who is an operator (Player.canUseGameMasterBlocks).
        private final boolean gameMaster;
        // World position to wanted state, for cells that don't match yet.
        private final Map<BlockPos, BlockState> pending = new HashMap<>();
        private final Map<BlockPos, net.minecraft.nbt.CompoundTag> data = new HashMap<>();
        // Items as last counted for hanging(), which runs for many spots; placing and moving on count them again.
        private final Map<Item, Integer> stock = new HashMap<>();
        // Cells given up this run, with why.
        private final Map<BlockPos, String> unreachable = new HashMap<>();
        // Halves of a bed, door or tall plant whose other half the plan puts somewhere else, so neither goes in.
        private final Set<BlockPos> unpaired = new HashSet<>();
        // The blocks of the finished plan, and for the cells asked about so far whether it encloses them.
        private final Set<BlockPos> walls = new HashSet<>();
        private final Map<BlockPos, Boolean> enclosed = new HashMap<>();
        private final boolean door;
        // Cells no walk gets to as things stand, with why: they wait for a tower.
        private final Map<BlockPos, String> noWalk = new HashMap<>();
        // The highest layer placing goes up to, from next(). A flyer builds in layers and rises with them; since it can look
        // down, it places the layer above too. A walker builds what is in reach to its full height before moving on, but
        // nothing over a cell the finished plan encloses while that is still to fill.
        private int layer = Integer.MIN_VALUE;
        private int placed, noWalkAt, retried;
        // The cell set last and its item, which is in hand: building carries on from there with it.
        private BlockPos last;
        private Item held;

        Job(ServerLevel level, Schematic plan, Schematic.Placement placement, boolean ignoreAir, Clear clear, AgentHands hands, boolean gameMaster) {
            this.level = level; this.plan = plan; this.placement = placement; this.hands = hands; this.clear = clear;
            this.creative = hands.mode().creative;
            this.gameMaster = creative && gameMaster;
            if (clear == Clear.ALL && !creative) throw new IllegalStateException("survival_cannot_clear: clear: 'all' is only for creative");
            requireInsideWorld(level, plan, placement);
            var planned = new HashMap<BlockPos, BlockState>();
            for (int y = 0; y < plan.sizeY; y++) for (int z = 0; z < plan.sizeZ; z++) for (int x = 0; x < plan.sizeX; x++) {
                int index = plan.index(x, y, z);
                var state = plan.at(index);
                if (state == null || ignoreAir && state.isAir()) continue;
                var pos = placement.world(plan, x, y, z);
                var want = placement.state(state);
                planned.put(pos, want);
                if (!level.hasChunkAt(pos)) throw new IllegalStateException("build_unloaded: " + at(pos) + " is in an unloaded chunk; move closer first");
                if (matches(want, level.getBlockState(pos))) continue;
                pending.put(pos, want);
                // Survival builds place blocks, not their contents.
                if (creative && plan.blockEntities.containsKey(index)) data.put(pos, plan.blockEntities.get(index));
            }
            planned.forEach((pos, want) -> { if (!want.getCollisionShape(level, pos).isEmpty()) walls.add(pos); });
            door = planned.values().stream().anyMatch(want -> want.getBlock() instanceof DoorBlock);
            // The halves of a bed, door or tall plant must point at each other, and a second half goes in only with its first.
            pending.forEach((pos, want) -> {
                var other = pair(pos, want);
                if (other == null) return;
                var there = planned.get(other);
                boolean agree = there == null ? !second(want) : there.getBlock() == want.getBlock() && second(there) != second(want)
                    && pos.equals(pair(other, there)) && (!second(want) || pending.containsKey(other));
                if (!agree) unpaired.add(pos);
            });
            // A first half alone goes in with its other half, unless a stray second half of the same block lies beside it.
            pending.forEach((pos, want) -> {
                var other = pair(pos, want);
                if (other == null || second(want) || planned.containsKey(other)) return;
                for (var side : Direction.values()) {
                    var stray = pending.get(pos.relative(side));
                    if (stray != null && stray.getBlock() == want.getBlock() && second(stray) && unpaired.contains(pos.relative(side))) unpaired.add(pos);
                }
            });
        }

        // Whether the finished plan encloses this cell: no straight line leads up or to a side from beside it to the open.
        private boolean enclosed(BlockPos pos) {
            return enclosed.computeIfAbsent(pos, cell -> {
                // With the ground close by, which can hide a cell too.
                var box = bounds().inflatedBy(2);
                for (var side : Direction.values()) for (var way : Direction.values()) {
                    if (way == Direction.DOWN) continue;
                    var at = cell.relative(side);
                    while (box.isInside(at) && open(at)) at = at.relative(way);
                    if (!box.isInside(at)) return false;
                }
                return true;
            });
        }

        private boolean open(BlockPos pos) {
            return !walls.contains(pos) && level.hasChunkAt(pos) && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
        }

        /** Whether a body on this spot would be shut in by the finished plan: one that encloses it and has no door. */
        boolean shutsIn(BlockPos spot) { return !door && enclosed(spot); }

        boolean finished() { return pending.isEmpty(); }

        int placed() { return placed; }

        /** Creative with commands: writes the whole plan at once, like /place, leaving protected and blocked cells. */
        JsonObject writeAll() {
            var written = new ArrayList<BlockPos>();
            var settle = new ArrayList<BlockPos>();
            for (var entry : List.copyOf(pending.entrySet())) {
                var pos = entry.getKey();
                var want = entry.getValue();
                if (!writable(pos, want)) continue;
                level.setBlock(pos, want, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                written.add(pos);
                settle.add(pos);
                // A door or bed the plan gives one half of gets its other half too, as a player's placing does.
                var pair = second(want) ? null : pair(pos, want);
                if (pair != null && !pending.containsKey(pair) && writable(pair, want)) {
                    level.setBlock(pair, paired(want), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                    settle.add(pair);
                }
            }
            // Then let blocks settle against their new neighbours, as structure placement does.
            for (var pos : settle) {
                var state = level.getBlockState(pos);
                var shaped = Block.updateFromNeighbourShapes(state, level, pos);
                if (shaped != state && !shaped.isAir()) level.setBlock(pos, shaped, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                level./*? if >=1.21.5 {*/ updateNeighborsAt /*?} else {*/ /*blockUpdated*//*?}*/(pos, shaped.getBlock());
                // Before the plan's own data for the block, which a hand-placed command block's defaults would replace.
                // A plan's wither skulls stay a statue, as /place leaves them.
                if (!(shaped.getBlock() instanceof net.minecraft.world.level.block.WitherSkullBlock)) placedByHand(pos);
                loadData(pos);
            }
            refresh();
            placed += written.size();
            return result(null, null);
        }

        private boolean writable(BlockPos pos, BlockState want) {
            var have = level.getBlockState(pos);
            return !protectedBlock(have) && !protectedBlock(want) && clearable(have, want) && level.mayInteract(hands, pos)
                && !toomanyagents.wards.Wards.locked(level, pos);
        }

        /**
         * The cell ready to place next within reach and view of the eyes, or null. On a tower, any layer goes. It builds as a
         * player does, by these rules in turn: each column goes up from the bottom, so a cell still to fill keeps its top
         * open to be placed from above; the lowest goes first; then the farthest, a block at a time, so a near block never
         * hides one beyond it; the block in hand stays in use; and it carries on beside the cell set last.
         */
        BlockPos inReach(Vec3 eye, double range, boolean anyLayer) {
            int r = (int) Math.ceil(range);
            var centre = BlockPos.containing(eye);
            var counted = new HashMap<Item, Integer>();
            var ready = new ArrayList<Candidate>();
            for (var cell : BlockPos.betweenClosed(centre.offset(-r, -r, -r), centre.offset(r, r, r))) {
                var want = pending.get(cell);
                if (want == null || !anyLayer && cell.getY() - (creative ? 1 : 0) > layer) continue;
                double distance = new AABB(cell).distanceToSqr(eye);
                if (distance >= range * range) continue;
                var pos = cell.immutable();
                if (ready(pos, want, null, counted) != null || onOpenCell(pos, want, counted)) continue;
                ready.add(new Candidate(pos, -(int) Math.sqrt(distance), takesAnother(want), last == null ? 0 : last.distSqr(pos)));
            }
            ready.sort(Comparator.<Candidate>comparingInt(candidate -> candidate.pos().getY())
                .thenComparingInt(Candidate::nearness).thenComparing(Candidate::takesAnother).thenComparingDouble(Candidate::fromLast));
            for (var candidate : ready) if (inView(eye, candidate.pos(), range)) return candidate.pos();
            return null;
        }

        private record Candidate(BlockPos pos, int nearness, boolean takesAnother, double fromLast) {}

        // Whether setting this state takes an item other than the one in hand.
        private boolean takesAnother(BlockState want) { return !want.isAir() && held != null && item(want) != held; }

        // Whether placing want here would cover a cell below still to fill that could be placed now. A cell that can't be
        // placed yet, such as one hanging from this one, doesn't hold it up.
        private boolean onOpenCell(BlockPos pos, BlockState want, Map<Item, Integer> counted) {
            var below = pos.below();
            var other = pending.get(below);
            return !want.isAir() && other != null && !other.isAir() && !unreachable.containsKey(below)
                && ready(below, other, hands.visibleBody(), counted) == null;
        }

        /** Where a player would click to set this cell: the middle of a face it is placed against, in view, or the cell itself. */
        Vec3 aim(Vec3 eye, BlockPos pos, double range) {
            var want = pending.get(pos);
            if (want != null && !want.isAir())
                for (var side : against(pos, want))
                    if (hands.inView(eye, pos.relative(side), side.getOpposite(), range))
                        return Vec3.atCenterOf(pos).add(side.getStepX() * 0.5, side.getStepY() * 0.5, side.getStepZ() * 0.5);
            return Vec3.atCenterOf(pos);
        }

        /** The nearest cell that is ready to place and not given up on, or null: one that waits for a tower only when there is no other. */
        BlockPos next(BlockPos from, boolean flying) {
            stock.clear();
            var lowest = pick(BlockPos::getY, pos -> flying || enclosed(pos));
            layer = lowest == null ? Integer.MAX_VALUE : lowest.getY();
            return pick(pos -> pos.distSqr(from) + (noWalk.containsKey(pos) ? 1e9 : 0), pos -> pos.getY() <= layer);
        }

        /** Of the cells that are ready to place and not given up on and pass the test, the one that comes first in this order, or null. */
        BlockPos pick(ToDoubleFunction<BlockPos> order, Predicate<BlockPos> test) {
            BlockPos best = null;
            double least = Double.MAX_VALUE;
            var counted = new HashMap<Item, Integer>();
            for (var entry : pending.entrySet()) {
                var pos = entry.getKey();
                double at = order.applyAsDouble(pos);
                if (at >= least || unreachable.containsKey(pos) || !test.test(pos) || ready(pos, entry.getValue(), hands.visibleBody(), counted) != null
                    || onOpenCell(pos, entry.getValue(), counted)) continue;
                best = pos; least = at;
            }
            return best;
        }

        /** Notes that no walk gets to this cell, nor then to those over it and close by. */
        void noWalk(BlockPos pos, String why) {
            if (placed != noWalkAt) noWalk.clear();
            noWalkAt = placed;
            for (var cell : pending.keySet())
                if (cell.getY() >= pos.getY() && Math.abs(cell.getX() - pos.getX()) <= 3 && Math.abs(cell.getZ() - pos.getZ()) <= 3) noWalk.putIfAbsent(cell, why);
        }

        /** Why the cell waits for a tower, or null when a walk may get to it: also when blocks have gone in since, which may be a way up. */
        String whyNoWalk(BlockPos pos) {
            if (noWalk.containsKey(pos) && placed != noWalkAt) noWalk.clear();
            return noWalk.get(pos);
        }

        /** Forgets which cells no walk gets to, for a body that has gone up or come down. */
        void moved() { noWalk.clear(); }

        /** Takes up the cells given up on again, if any blocks went in since the last time; false when there is nothing to retry. */
        boolean retry() {
            if (unreachable.isEmpty() || retried == placed) return false;
            retried = placed;
            unreachable.clear();
            return true;
        }

        /** About how many cells a tower on this spot would bring in reach. It ends under the first cell to fill in its own column, or at most this high. */
        int over(BlockPos spot, int most) {
            int height = 1, count = 0;
            while (height < most && !pending.containsKey(spot.above(height))) height++;
            for (var cell : BlockPos.betweenClosed(spot.offset(-3, 1, -3), spot.offset(3, height + 3, 3)))
                if (pending.containsKey(cell) && !unreachable.containsKey(cell)) count++;
            return count;
        }

        /** Whether the plan still has a block to put in this cell. */
        boolean fills(BlockPos pos) { return pending.containsKey(pos) && !pending.get(pos).isAir(); }

        // Chests, beds, lights, carpets, plants: what goes in a room rather than making it.
        private static boolean furnishing(BlockState state) {
            if (state.isAir()) return false;
            var shape = state.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            return state.hasBlockEntity() || shape.isEmpty() || shape.max(Direction.Axis.Y) < 0.5;
        }

        /** Whether eyes here see what a player would click to set this cell: the block it replaces or clears, or a face to place against. */
        boolean inView(Vec3 eye, BlockPos pos, double range) {
            var want = pending.get(pos);
            // Clearing takes the block itself, as digging does, and so does any cell the build isn't setting, as its tower.
            if (want == null || want.isAir()) return hands.inView(eye, pos, null, range);
            if (!fromAbove(eye, pos, want)) return false;
            // Once this block is set, what hangs from it can be set only from below, so it is set with it, from where the
            // eyes see its cell now through this one.
            var hanging = hanging(pos);
            if (hanging != null && !reaches(eye, hanging, range)) return false;
            // A placed block may replace one with an outline, as tall grass.
            if (!level.getBlockState(pos).getShape(level, pos).isEmpty() && hands.inView(eye, pos, null, range)) return true;
            for (var side : against(pos, want))
                if (hands.inView(eye, pos.relative(side), side.getOpposite(), range)) return true;
            return false;
        }

        // A flyer sets a block from above, its feet at most half a block under the block's top, so it rises with the build
        // and never roofs itself in. Furnishings, blocks that hang from the one above, and cells with a block already over
        // them within a body's height, as under a ceiling or a roof built earlier, go in from beside or below.
        private boolean fromAbove(Vec3 eye, BlockPos pos, BlockState want) {
            return !creative || furnishing(want) || eye.y - hands.visibleBody().getEyeHeight() >= pos.getY() + 0.5
                || against(pos, want).equals(List.of(Direction.UP)) || overhead(pos);
        }

        // The cell under this one when it holds a block still to set that nothing else will hold, and that could be set
        // but for that, or null.
        private BlockPos hanging(BlockPos pos) {
            var below = pos.below();
            var want = pending.get(below);
            return want != null && !want.isAir() && against(below, want).isEmpty() && "unsupported".equals(ready(below, want, null, stock)) ? below : null;
        }

        // Whether eyes here have this empty cell in reach and in view.
        private boolean reaches(Vec3 eye, BlockPos cell, double range) {
            return new AABB(cell).distanceToSqr(eye) < range * range && hands.inView(eye, cell, null, range);
        }

        // Whether a block already stands where the body would hover to set this one from above.
        private boolean overhead(BlockPos pos) {
            for (int up = 1; up <= (int) (0.5 + hands.visibleBody().getBbHeight()); up++)
                if (!level.getBlockState(pos.above(up)).getCollisionShape(level, pos.above(up)).isEmpty()) return true;
            return false;
        }

        /** The cells the plan covers in the world. */
        net.minecraft.world.level.levelgen.structure.BoundingBox bounds() {
            var min = placement.origin();
            return net.minecraft.world.level.levelgen.structure.BoundingBox.fromCorners(min, min.offset(placement.size(plan)).offset(-1, -1, -1));
        }

        // The sides of the cell a player can place want against: solid blocks, or the water below for a lily pad or frogspawn.
        private List<Direction> against(BlockPos pos, BlockState want) {
            var sides = new ArrayList<Direction>();
            for (var side : Direction.values()) if (solid(level.getBlockState(pos.relative(side)))) sides.add(side);
            if (want.getBlock().asItem() instanceof net.minecraft.world.item.PlaceOnFluidBlockItem && level.getFluidState(pos.below()).isSource()) sides.add(Direction.DOWN);
            return sides;
        }

        void unreachable(BlockPos pos, String why) { unreachable.put(pos, why); }

        /**
         * Whether the body's box at these feet would sit in a cell still to be filled. A flyer may hover in the layers above
         * those it places, to see straight down into a column still to fill.
         */
        boolean inTheWay(AABB box) {
            for (var cell : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX - 1e-6, box.maxY - 1e-6, box.maxZ - 1e-6)))
                if (fills(cell) && (!creative || cell.getY() - 1 <= layer)) return true;
            return false;
        }

        // What stands where want would go, other than except; null when nothing does.
        private Entity occupant(BlockPos pos, BlockState want, Entity except) {
            for (var box : want.getCollisionShape(level, pos).toAabbs()) {
                var found = level.getEntities(except, box.move(pos), entity -> !entity.isRemoved() && entity.blocksBuilding);
                if (!found.isEmpty()) return found.getFirst();
            }
            return null;
        }

        // Why a cell can't be placed yet, or null when it can. Picking cells passes the builder as except: it can move
        // out of a cell, so its own body only stops the placing itself. held: items counted so far in this pass over
        // the cells, which never changes the inventory.
        private String ready(BlockPos pos, BlockState want, Entity except, Map<Item, Integer> counted) {
            var have = level.getBlockState(pos);
            if (matches(want, have)) return null;
            if (protectedBlock(have) || protectedBlock(want)) return "protected";
            if (!clearable(have, want)) return "blocked";
            if (!level.mayInteract(hands, pos) || toomanyagents.wards.Wards.locked(level, pos)) return "protected";
            if (covered(pos)) return "covered";
            if (want.isAir()) return null;
            if (unpaired.contains(pos)) return "unpaired";
            // The second half of a door, bed or tall plant goes in with the first.
            if (second(want)) return "pair";
            var other = pair(pos, want);
            if (other != null) {
                // The other half's cell is built on too, so it answers to the same rules.
                var there = level.getBlockState(other);
                if (protectedBlock(there) || !level.mayInteract(hands, other) || toomanyagents.wards.Wards.locked(level, other)) return "protected";
                if (!clearable(there, want)) return "blocked";
            }
            if (!creative && counted.computeIfAbsent(item(want) == null ? Items.AIR : item(want), hands.getInventory()::countItem) < count(want)) return "materials";
            if (against(pos, want).isEmpty() || !want.canSurvive(level, pos)) return "unsupported";
            if (want.getBlock() instanceof FallingBlock && FallingBlock.isFree(level.getBlockState(pos.below()))) return "unsupported";
            if (occupant(pos, want, except) != null) return "occupied";
            return null;
        }

        // Shut in by full blocks on every side, so nothing a player clicks to set it can be seen.
        private boolean covered(BlockPos pos) {
            for (var side : Direction.values()) {
                var beside = pos.relative(side);
                if (!level.getBlockState(beside).isCollisionShapeFullBlock(level, beside)) return false;
            }
            return true;
        }

        // Water and lava take a block placed in them, as a player bridges; only air in the plan leaves them.
        private boolean clearable(BlockState have, BlockState want) {
            if (have.isAir()) return true;
            if (have.canBeReplaced() && (have.getFluidState().isEmpty() || !want.isAir())) return clear != Clear.NONE;
            return clear == Clear.ALL;
        }

        void place(BlockPos pos) {
            stock.clear();
            // What hangs from this block alone goes in right after it, as far down as the eyes reach and see now: once it
            // is set, they no longer see down through it. The rest goes in later from beside or below.
            var eye = hands.getEyePosition();
            double range = hands.blockInteractionRange();
            var column = new ArrayList<BlockPos>();
            if (!pending.get(pos).isAir())
                for (var cell = hanging(pos); cell != null && reaches(eye, cell, range); cell = hanging(cell)) column.add(cell);
            put(pos);
            for (var cell : column) {
                if (ready(cell, pending.get(cell), null, new HashMap<>()) != null) break;
                put(cell);
            }
        }

        private void put(BlockPos pos) {
            var want = pending.remove(pos);
            last = pos;
            if (!want.isAir()) held = item(want);
            var have = level.getBlockState(pos);
            if (!have.isAir()) level.levelEvent(2001, pos, Block.getId(have));   // break particles and sound
            if (want.isAir()) { level.setBlock(pos, want, Block.UPDATE_ALL); placed++; return; }
            var pair = pair(pos, want);
            if (pair == null) {
                set(level, hands, pos, Block.updateFromNeighbourShapes(want, level, pos), creative);
                placedByHand(pos);
            } else {
                set(level, hands, pos, want, creative);
                // Only this block's own other half goes in with it; anything else the plan wants there waits its turn.
                var planned = pending.get(pair);
                boolean half = planned != null && planned.getBlock() == want.getBlock() && second(planned);
                level.setBlock(pair, half ? pending.remove(pair) : paired(want), Block.UPDATE_ALL);
            }
            loadData(pos);
            placed++;
        }

        /** Items still to place of this kind. */
        int needs(Item item) {
            int count = 0;
            for (var want : pending.values()) if (item(want) == item) count += count(want);
            return count;
        }

        private void loadData(BlockPos pos) {
            var tag = data.remove(pos);
            var entity = tag == null ? null : level.getBlockEntity(pos);
            if (entity == null || entity./*? if >=1.21.4 {*/ getType(). /*?}*/onlyOpCanSetNbt() && !gameMaster) return;
            var copy = tag.copy();
            copy.putInt("x", pos.getX()); copy.putInt("y", pos.getY()); copy.putInt("z", pos.getZ());
            //? if >=1.21.6 {
            entity.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, level.registryAccess(), copy));
            //?} else
            //entity.loadWithComponents(copy, level.registryAccess());
            entity.setChanged();
        }

        /**
         * What a block does on being placed by hand: a repeater or comparator reads its input, a tripwire hook finds its
         * pair, a piston extends. Not doors, beds and tall plants, which put their other half in, as the plan does.
         */
        private void placedByHand(BlockPos pos) {
            var state = level.getBlockState(pos);
            if (pair(pos, state) == null) state.getBlock().setPlacedBy(level, pos, state, hands, new ItemStack(state.getBlock()));
        }

        // Where the other half of a two-block state goes, or null for single blocks.
        private static BlockPos pair(BlockPos pos, BlockState state) {
            if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) return second(state) ? pos.below() : pos.above();
            if (state.hasProperty(BlockStateProperties.BED_PART))
                return pos.relative(state.getValue(BlockStateProperties.HORIZONTAL_FACING), second(state) ? -1 : 1);
            return null;
        }

        // The cell a half waits on: its first half, or itself.
        private BlockPos first(BlockPos pos) {
            var want = pending.get(pos);
            var other = want != null && second(want) && !unpaired.contains(pos) ? pair(pos, want) : null;
            return other != null && pending.containsKey(other) ? other : pos;
        }

        private static BlockState paired(BlockState state) {
            return state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) ? state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER)
                : state.setValue(BlockStateProperties.BED_PART, BedPart.HEAD);
        }

        private static boolean second(BlockState state) {
            return state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER
                || state.hasProperty(BlockStateProperties.BED_PART) && state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD;
        }

        private boolean protectedBlock(BlockState state) {
            return state.getBlock() instanceof toomanyagents.stations.StationBlock || state.getBlock() instanceof toomanyagents.stations.ProjectBlock
                || !gameMaster && state.getBlock() instanceof net.minecraft.world.level.block.GameMasterBlock;
        }

        // Drops cells that match now, whoever placed them.
        private void refresh() { pending.entrySet().removeIf(entry -> matches(entry.getValue(), level.getBlockState(entry.getKey()))); }

        /**
         * What was placed, what is left, and why it stopped: done, time, or what the agent has to sort out. It names only
         * blocks a body with this sight knows; building itself goes by what is there.
         */
        JsonObject result(String stopped, GroundSight sight) {
            refresh();
            var reasons = new TreeMap<String, List<BlockPos>>();
            var need = new HashMap<Item, Integer>();
            var held = new HashMap<Item, Integer>();
            for (var entry : pending.entrySet()) {
                // A second half waits with its first.
                var first = first(entry.getKey());
                var reason = ready(first, pending.get(first), hands.visibleBody(), held);
                if (reason == null) reason = unreachable.containsKey(first) ? "unreachable" : "ready";
                // A second half whose first went in some other way can't go in alone.
                if (reason.equals("pair")) reason = "unpaired";
                reasons.computeIfAbsent(reason, key -> new ArrayList<>()).add(entry.getKey());
                if (reason.equals("materials") && item(entry.getValue()) != null) need.merge(item(entry.getValue()), count(entry.getValue()), Integer::sum);
            }
            // Unsupported cells that the rest of this plan can never hold up wait on someone else's build, or a changed plan.
            var unsupported = reasons.get("unsupported");
            if (unsupported != null) {
                var open = new HashSet<BlockPos>();
                pending.forEach((pos, want) -> { if (!want.isAir()) open.add(pos); });
                var loose = unanchored(level, open, new GroundSight.Reading(level, null));
                var stranded = new ArrayList<BlockPos>();
                unsupported.removeIf(pos -> loose.contains(pos) && stranded.add(pos));
                if (unsupported.isEmpty()) reasons.remove("unsupported");
                if (!stranded.isEmpty()) reasons.put("unanchored", stranded);
            }
            if (stopped == null) stopped = pending.isEmpty() ? "done"
                : Stream.of("materials", "blocked", "protected", "covered", "unpaired", "unreachable", "occupied", "unsupported", "unanchored").filter(reasons::containsKey).findFirst()
                    .map(reason -> reason.equals("materials") ? "needMaterials" : reason).orElse("unsupported");
            var result = new JsonObject();
            result.addProperty("stopped", stopped);
            result.addProperty("placed", placed);
            result.addProperty("remaining", pending.size());
            var counts = new JsonObject();
            var examples = new JsonObject();
            var ground = new GroundSight.Reading(level, sight);
            // Cells waiting for the same reason say it once.
            var said = new HashSet<String>();
            reasons.forEach((reason, cells) -> {
                counts.addProperty(reason, cells.size());
                var rows = new JsonArray();
                cells.stream().sorted(Comparator.comparingInt(BlockPos::getY)).limit(EXAMPLES).forEach(pos -> {
                    var row = new JsonObject();
                    row.add("at", Observations.coordinates(pos.getX(), pos.getY(), pos.getZ()));
                    var have = ground.at(pos);
                    if (have != null && !have.isAir()) row.addProperty("has", text(have));
                    var want = pending.get(pos);
                    row.addProperty("wants", text(want));
                    // A second half's why is its first half's.
                    var cell = first(pos);
                    var wanted = pending.get(cell);
                    String why = switch (reason) {
                        case "unreachable" -> unreachable.get(cell);
                        case "unpaired" -> want.hasProperty(BlockStateProperties.BED_PART)
                            ? "a bed's head goes in the cell its foot faces, so with facing=" + want.getValue(BlockStateProperties.HORIZONTAL_FACING).getSerializedName()
                                + " the head is one block " + want.getValue(BlockStateProperties.HORIZONTAL_FACING).getSerializedName() + " of the foot: swap the two halves or turn the facing"
                            : "the upper half of " + name(want.getBlock()) + " goes right above its lower half, with the same settings, so line the two halves up in the plan";
                        case "covered" -> "full blocks on all six sides hide every face to place it against";
                        case "unanchored" -> "no face of it touches anything solid, in the world or through other blocks of this plan";
                        case "unsupported" -> against(cell, wanted).isEmpty() ? "nothing solid touches any face of it yet"
                            : !wanted.canSurvive(level, cell) ? "this block can't stay here without the right block under or behind it, as a door needs ground and a torch a wall"
                            : "it would fall, as sand and gravel do with nothing under them";
                        default -> null;
                    };
                    if (why != null && said.add(why)) row.addProperty("why", why);
                    // Bodies in a crowd are often each other's obstacle; say whose.
                    var occupant = have != null && reason.equals("occupied") ? occupant(pos, want, hands.visibleBody()) : null;
                    if (occupant != null) row.addProperty("by", occupant.getName().getString());
                    rows.add(row);
                });
                examples.add(reason, rows);
            });
            result.add("waiting", counts);
            result.add("examples", examples);
            if (!need.isEmpty()) {
                var materials = new JsonObject();
                need.forEach((item, count) -> {
                    var row = new JsonObject();
                    row.addProperty("need", count);
                    row.addProperty("have", hands.getInventory().countItem(item));
                    materials.add(name(item), row);
                });
                result.add("need", materials);
            }
            return result;
        }

        private static String at(BlockPos pos) { return pos.getX() + "," + pos.getY() + "," + pos.getZ(); }
    }

    /** Puts a block in as a player's click would: uses the item in survival, shows it in hand, and sounds. */
    static void set(ServerLevel level, AgentHands hands, BlockPos pos, BlockState state, boolean creative) {
        var item = item(state);
        if (!creative && item != null) hands.getInventory().clearOrCountMatchingItems(stack -> stack.is(item), /*? if >=26.3 {*/ false, /*?}*/ count(state), hands.inventoryMenu.getCraftSlots());
        if (item != null) hands.show(new ItemStack(item));
        level.setBlock(pos, state, Block.UPDATE_ALL);
        //? if >=26.4 {
        var sound = state.getSounds(level, pos, hands);
        sound.placeSound().ifPresent(place -> level.playSound(null, pos, place.value(), net.minecraft.sounds.SoundSource.BLOCKS, (sound.volume() + 1) / 2, sound.pitch() * 0.8F));
        //?} else {
        /*var sound = state.getSoundType(level, pos, hands);
        level.playSound(null, pos, sound.getPlaceSound(), net.minecraft.sounds.SoundSource.BLOCKS, (sound.getVolume() + 1) / 2, sound.getPitch() * 0.8F);
        *///?}
        level.gameEvent(net.minecraft.world.level.gameevent.GameEvent.BLOCK_PLACE, pos, net.minecraft.world.level.gameevent.GameEvent.Context.of(hands, state));
    }

    static boolean matches(BlockState want, BlockState have) {
        if (want == have) return true;
        if (want.getBlock() != have.getBlock()) return false;
        for (var property : want.getProperties())
            if (!derived(want.getBlock(), property) && !want.getValue(property).equals(have.getValue(property))) return false;
        return true;
    }

    private static boolean derived(Block block, Property<?> property) {
        var name = property.getName();
        if (DERIVED.contains(name)) return true;
        // Connections to neighbours, and which half of a double chest.
        if (SIDES.contains(name)) return block instanceof CrossCollisionBlock || block instanceof WallBlock
            || block instanceof RedstoneWireBlock || block instanceof TripWireBlock || block instanceof FireBlock;
        return name.equals("type") && block instanceof ChestBlock;
    }

    // The item a player places for this state; null for the second half of a door, bed or tall plant.
    private static Item item(BlockState state) {
        if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return null;
        if (state.hasProperty(BlockStateProperties.BED_PART) && state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD) return null;
        if (state.getFluidState().isSource() && state.getBlock() instanceof LiquidBlock)
            return state.getFluidState().is(Fluids.WATER) ? Items.WATER_BUCKET : Items.LAVA_BUCKET;
        var item = state.getBlock().asItem();
        return item == Items.AIR ? null : item;
    }

    private static int count(BlockState state) {
        return state.hasProperty(BlockStateProperties.SLAB_TYPE) && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE ? 2 : 1;
    }

    static String text(BlockState state) { return BlockStateParser.serialize(state).replaceFirst("^minecraft:", ""); }

    static String name(Block block) { return BuiltInRegistries.BLOCK.getKey(block).toString().replaceFirst("^minecraft:", ""); }

    static String name(Item item) { return BuiltInRegistries.ITEM.getKey(item).toString().replaceFirst("^minecraft:", ""); }
}
