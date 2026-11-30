package toomanyagents.stations;

//? if <26.3
/*import com.mojang.serialization.MapCodec;*/
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
//? if >=1.21.2 {
import net.minecraft.world.level.block.state.properties.EnumProperty;
//?} else
/*import net.minecraft.world.level.block.state.properties.DirectionProperty;*/
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A marker for a BB project, tinted its color. It confines nothing. */
public final class ProjectBlock extends BaseEntityBlock {
    //? if <26.3
    /*private static final MapCodec<ProjectBlock> CODEC = simpleCodec(ProjectBlock::new);*/

    public static final BooleanProperty LINKED =
        BooleanProperty.create("linked");
    /** The side the well opens on: away from whatever it was placed against. */
    public static final /*? if >=1.21.2 {*/ EnumProperty<Direction> /*?} else {*/ /*DirectionProperty*//*?}*/ FACING =
        BlockStateProperties.FACING;

    private static final Map<Direction, VoxelShape> SHAPES = Arrays.stream(Direction.values())
        .collect(Collectors.toMap(facing -> facing, ProjectBlock::wellShape, (a, b) -> a, () -> new EnumMap<>(Direction.class)));

    /** Carve the six one-pixel steps into the open face, matching the model. Fog has no collision. */
    private static VoxelShape wellShape(Direction facing) {
        VoxelShape shape = Shapes.block();
        int axis = facing.getAxis().ordinal();
        boolean positive = facing.getAxisDirection() == Direction.AxisDirection.POSITIVE;
        for (int depth = 1; depth <= 6; depth++) {
            int rim = depth + 1;
            double[] min = {rim, rim, rim}, max = {16 - rim, 16 - rim, 16 - rim};
            min[axis] = positive ? 16 - depth : 0;
            max[axis] = positive ? 16 : depth;
            shape = Shapes.join(shape, box(min[0], min[1], min[2], max[0], max[1], max[2]), BooleanOp.ONLY_FIRST);
        }
        return shape.optimize();
    }

    @Override protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPES.get(state.getValue(FACING));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(LINKED, FACING);
    }

    @Override public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getClickedFace());
    }

    @Override protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    ProjectBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(LINKED, false).setValue(FACING, Direction.UP));
    }

    //? if <26.3
    /*@Override protected MapCodec<ProjectBlock> codec() { return CODEC; }*/
    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.MODEL; }
    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new ProjectBlockEntity(pos, state); }

    /** It belongs to whoever placed it; an agent places it for its owner. */
    @Override public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (!level.isClientSide() && placer != null && level.getBlockEntity(pos) instanceof ProjectBlockEntity block) block.placedBy(Stations.actor(placer));
    }
}
