package toomanyagents.wards;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A boundary stone, lit while its ward is active. Its area lives in Wards from when it appears, however it was placed,
 * until it goes.
 */
public final class WardBlock extends Block {
    private static final MapCodec<WardBlock> CODEC = simpleCodec(WardBlock::new);
    private static final VoxelShape SHAPE = Shapes.or(box(3, 0, 3, 13, 3, 13), box(5, 3, 5, 11, 12, 11), box(4, 12, 4, 12, 15, 12));
    public static final BooleanProperty ACTIVE = BooleanProperty.create("active");

    WardBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(ACTIVE, true));
    }

    @Override protected MapCodec<WardBlock> codec() { return CODEC; }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) { builder.add(ACTIVE); }

    @Override protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) { return SHAPE; }

    @Override protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        super.onPlace(state, level, pos, old, moved);
        if (level instanceof ServerLevel server && !old.is(this)) Wards.get(server.getServer()).placed(server, pos);
    }

    @Override protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        if (level instanceof ServerLevel server && !replacement.is(this)) Wards.get(server.getServer()).removed(server, pos);
        super.onRemove(state, level, pos, replacement, moved);
    }
}
