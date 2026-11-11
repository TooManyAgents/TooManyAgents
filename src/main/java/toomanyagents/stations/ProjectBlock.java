package toomanyagents.stations;

import com.mojang.serialization.MapCodec;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A marker for a BB project, tinted its color. It confines nothing and nothing reads its position. */
public final class ProjectBlock extends BaseEntityBlock {
    private static final MapCodec<ProjectBlock> CODEC = simpleCodec(ProjectBlock::new);

    private static final VoxelShape SHAPE = wellShape();

    /** Carve the six one-pixel steps above the ten-pixel base, matching the model. Fog has no collision. */
    private static VoxelShape wellShape() {
        VoxelShape shape = Shapes.block();
        for (int y = 10; y < 16; y++) {
            int rim = 17 - y;
            shape = Shapes.join(shape, box(rim, y, rim, 16 - rim, 16, 16 - rim), BooleanOp.ONLY_FIRST);
        }
        return shape.optimize();
    }

    @Override protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    public static final BooleanProperty LINKED =
        BooleanProperty.create("linked");

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(LINKED);
    }

    ProjectBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(LINKED, false));
    }

    @Override protected MapCodec<ProjectBlock> codec() { return CODEC; }
    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.MODEL; }
    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new ProjectBlockEntity(pos, state); }

    /** No cracks for a player who may not break it. */
    @Override protected float getDestroyProgress(BlockState state, net.minecraft.world.entity.player.Player player, BlockGetter level, BlockPos pos) {
        return Stations.mayMine(player, level, pos) ? super.getDestroyProgress(state, player, level, pos) : 0;
    }

    /** It belongs to whoever placed it; an agent places it for its owner. */
    @Override public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (!level.isClientSide && placer != null && level.getBlockEntity(pos) instanceof ProjectBlockEntity block) block.placedBy(Stations.actor(placer));
    }
}
