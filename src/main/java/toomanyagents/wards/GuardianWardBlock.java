package toomanyagents.wards;

//? if <26.3
/*import com.mojang.serialization.MapCodec;*/
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A core bound by two chains that cross under a button on each end. A player presses either button to switch it on or
 * off, and the button springs back as a stone button's does; a click anywhere else opens the ward's screen, which also
 * switches it. Nothing else does: no agent (AgentEdits) and no redstone. It starts off, and a comparator reads 15 from
 * it while it's on. It is transparent as glass is: it casts no shadow on the blocks beside it and lets light through.
 * Its area lives in Wards from when it appears, however it was placed, until it goes, and keeps whether the block is on.
 */
public final class GuardianWardBlock extends TransparentBlock {
    //? if <26.3
    /*private static final MapCodec<GuardianWardBlock> CODEC = simpleCodec(GuardianWardBlock::new);*/
    public static final BooleanProperty ACTIVE = BooleanProperty.create("active");
    public static final BooleanProperty PRESSED = BooleanProperty.create("pressed");
    // The axis its buttons face along. Its two ends look alike, so an axis is all a direction needs.
    public static final EnumProperty<Direction.Axis> AXIS = BlockStateProperties.AXIS;
    // The core, out to the block's edge along the buttons' axis. Short of a full block, so Minecraft lights its faces from
    // its own light rather than its neighbours', which are dark beside a solid block. Its chains reach the other edges
    // but are only drawn.
    private static final Map<Direction.Axis, VoxelShape> SHAPES = Map.of(
        Direction.Axis.X, box(0, 1, 1, 16, 15, 15), Direction.Axis.Y, box(1, 0, 1, 15, 16, 15), Direction.Axis.Z, box(1, 1, 0, 15, 15, 16));
    // A button's face, in pixels across the end it's on, and how long it stays pressed, as a stone button.
    private static final double BUTTON_FROM = 6 / 16D, BUTTON_TO = 10 / 16D;
    private static final int PRESS_TICKS = 20;

    GuardianWardBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(ACTIVE, false).setValue(PRESSED, false).setValue(AXIS, Direction.Axis.Z));
    }

    //? if <26.3 {
    /*@Override protected MapCodec<GuardianWardBlock> codec() { return CODEC; }
    *///?}

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) { builder.add(ACTIVE, PRESSED, AXIS); }

    // As a barrel: a button faces the player who places it.
    @Override public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(AXIS, context.getNearestLookingDirection().getAxis());
    }

    @Override protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPES.get(state.getValue(AXIS));
    }

    // Walks go around it. Minecraft plans through any block that isn't a full cube unless told otherwise.
    @Override protected boolean isPathfindable(BlockState state, PathComputationType type) { return false; }

    @Override protected BlockState rotate(BlockState state, Rotation rotation) { return RotatedPillarBlock.rotatePillar(state, rotation); }

    /** Whether a click lands on one of the ward's buttons. */
    public static boolean onButton(BlockState state, BlockPos pos, BlockHitResult hit) {
        if (!(state.getBlock() instanceof GuardianWardBlock) || hit.getDirection().getAxis() != state.getValue(AXIS)) return false;
        var at = hit.getLocation().subtract(pos.getX(), pos.getY(), pos.getZ());
        for (var axis : Direction.Axis.values()) {
            double across = at.get(axis);
            if (axis != state.getValue(AXIS) && (across < BUTTON_FROM || across > BUTTON_TO)) return false;
        }
        return true;
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (state.getValue(PRESSED) || !onButton(state, pos, hit)) return InteractionResult.PASS;
        if (level.isClientSide()) return InteractionResult.SUCCESS;
        // Refused while an agent acts.
        if (!level.setBlock(pos, state.cycle(ACTIVE).setValue(PRESSED, true), UPDATE_ALL)) return InteractionResult.FAIL;
        level.scheduleTick(pos, this, PRESS_TICKS);
        level.playSound(null, pos, SoundEvents.STONE_BUTTON_CLICK_ON, SoundSource.BLOCKS);
        sound(level, pos, !state.getValue(ACTIVE));
        return InteractionResult.CONSUME;
    }

    /** Switches the ward here on or off, as its screen does. */
    static void turn(Level level, BlockPos pos, boolean active) {
        var state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof GuardianWardBlock) || state.getValue(ACTIVE) == active) return;
        if (level.setBlock(pos, state.setValue(ACTIVE, active), UPDATE_ALL)) sound(level, pos, active);
    }

    private static void sound(Level level, BlockPos pos, boolean active) {
        level.playSound(null, pos, active ? SoundEvents.COPPER_BULB_TURN_ON : SoundEvents.COPPER_BULB_TURN_OFF, SoundSource.BLOCKS);
    }

    @Override protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (!state.getValue(PRESSED)) return;
        level.setBlock(pos, state.setValue(PRESSED, false), UPDATE_ALL);
        level.playSound(null, pos, SoundEvents.STONE_BUTTON_CLICK_OFF, SoundSource.BLOCKS);
    }

    @Override protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        super.onPlace(state, level, pos, old, moved);
        if (!(level instanceof ServerLevel server)) return;
        if (old.is(this)) Wards.get(server.getServer()).switched(server, pos, state.getValue(ACTIVE));
        else Wards.get(server.getServer()).placed(server, pos, state.getValue(ACTIVE));
    }

    //? if >=1.21.5 {
    // Called only when the block becomes another one.
    @Override protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean moved) {
        Wards.get(level.getServer()).removed(level, pos);
        super.affectNeighborsAfterRemoval(state, level, pos, moved);
    }
    //?} else {
    /*@Override protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        if (level instanceof ServerLevel server && !replacement.is(this)) Wards.get(server.getServer()).removed(server, pos);
        super.onRemove(state, level, pos, replacement, moved);
    }
    *///?}

    @Override protected boolean hasAnalogOutputSignal(BlockState state) { return true; }

    @Override protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos /*? if >=1.21.9 {*/, Direction direction /*?}*/) {
        return state.getValue(ACTIVE) ? 15 : 0;
    }
}
