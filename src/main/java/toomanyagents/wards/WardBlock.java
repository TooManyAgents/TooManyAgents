package toomanyagents.wards;

import com.mojang.serialization.MapCodec;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * An amethyst crystal set in stone, floating and turning above its block, its colour drained while its ward isn't active.
 * Its area lives in Wards from when it appears, however it was placed, until it goes.
 */
public final class WardBlock extends Block implements EntityBlock {
    private static final MapCodec<WardBlock> CODEC = simpleCodec(WardBlock::new);
    private static final VoxelShape SHAPE = box(2, 0, 2, 14, 16, 14);
    public static final BooleanProperty ACTIVE = BooleanProperty.create("active");

    WardBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(ACTIVE, true));
    }

    @Override protected MapCodec<WardBlock> codec() { return CODEC; }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) { builder.add(ACTIVE); }

    @Override protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) { return SHAPE; }

    // The crystal is drawn by its block entity, so it can move.
    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.ENTITYBLOCK_ANIMATED; }

    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new WardBlockEntity(pos, state); }

    @Override protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        super.onPlace(state, level, pos, old, moved);
        if (level instanceof ServerLevel server && !old.is(this)) Wards.get(server.getServer()).placed(server, pos);
    }

    /** No cracks for a player who may not break it. */
    @Override protected float getDestroyProgress(BlockState state, net.minecraft.world.entity.player.Player player, BlockGetter level, BlockPos pos) {
        return toomanyagents.stations.Stations.mayMine(player, level, pos) ? super.getDestroyProgress(state, player, level, pos) : 0;
    }

    /** It belongs to whoever placed it. */
    @Override public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level instanceof ServerLevel server && placer != null)
            Wards.get(server.getServer()).placedBy(server, pos, toomanyagents.stations.Stations.actor(placer));
    }

    @Override protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        if (level instanceof ServerLevel server && !replacement.is(this)) Wards.get(server.getServer()).removed(server, pos);
        super.onRemove(state, level, pos, replacement, moved);
    }
}
