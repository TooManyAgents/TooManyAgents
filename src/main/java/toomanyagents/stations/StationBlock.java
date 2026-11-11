package toomanyagents.stations;

import com.mojang.serialization.MapCodec;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A station: a block an agent works at. Pistons can't move it and explosions can't break it. Its owner archives an
 * occupied station's agent before breaking it (see Stations); it drops an item carrying its settings, in creative too.
 */
public final class StationBlock extends BaseEntityBlock implements SimpleWaterloggedBlock {
    private static final MapCodec<StationBlock> CODEC = simpleCodec(StationBlock::new);

    public static final EnumProperty<AttachFace> FACE =
        BlockStateProperties.ATTACH_FACE;
    public static final DirectionProperty FACING =
        BlockStateProperties.HORIZONTAL_FACING;
    public static final EnumProperty<Status> STATUS =
        EnumProperty.create("status", Status.class);

    public static final BooleanProperty WATERLOGGED = BlockStateProperties.WATERLOGGED;

    public enum Status implements StringRepresentable {
        UNLINKED, LINKED, OCCUPIED;
        @Override public String getSerializedName() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACE, FACING, STATUS, WATERLOGGED);
    }

    @Override public BlockState getStateForPlacement(BlockPlaceContext context) {
        var clicked = context.getClickedFace();
        var face = switch (clicked) {
            case UP -> AttachFace.FLOOR;
            case DOWN -> AttachFace.CEILING;
            default -> AttachFace.WALL;
        };
        var facing = clicked.getAxis().isHorizontal() ? clicked : context.getHorizontalDirection().getOpposite();
        return defaultBlockState().setValue(FACE, face).setValue(FACING, facing)
            .setValue(WATERLOGGED, context.getLevel().getFluidState(context.getClickedPos()).getType() == Fluids.WATER);
    }

    @Override protected FluidState getFluidState(BlockState state) {
        return state.getValue(WATERLOGGED) ? Fluids.WATER.getSource(false) : super.getFluidState(state);
    }

    @Override protected BlockState updateShape(BlockState state, Direction direction, BlockState neighbor,
            LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
        if (state.getValue(WATERLOGGED)) level.scheduleTick(pos, Fluids.WATER, Fluids.WATER.getTickDelay(level));
        return super.updateShape(state, direction, neighbor, level, pos, neighborPos);
    }

    @Override protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos,
            CollisionContext context) {
        var facing = state.getValue(FACING);
        if (state.getValue(FACE) == AttachFace.WALL) return switch (facing) {
            case NORTH -> box(3, 4, 8, 13, 12, 16);
            case EAST -> box(0, 4, 3, 8, 12, 13);
            case SOUTH -> box(3, 4, 0, 13, 12, 8);
            case WEST -> box(8, 4, 3, 16, 12, 13);
            default -> throw new IllegalStateException("Station facing must be horizontal");
        };
        int y = state.getValue(FACE) == AttachFace.CEILING ? 8 : 0;
        return facing.getAxis() == Direction.Axis.Z
            ? box(3, y, 4, 13, y + 8, 12) : box(4, y, 3, 12, y + 8, 13);
    }

    StationBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACE, AttachFace.FLOOR)
            .setValue(FACING, Direction.NORTH).setValue(STATUS, Status.UNLINKED).setValue(WATERLOGGED, false));
    }

    @Override protected MapCodec<StationBlock> codec() { return CODEC; }
    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.MODEL; }
    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new StationBlockEntity(pos, state); }

    static boolean occupied(BlockGetter level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof StationBlockEntity block && block.station().occupied();
    }

    /** No cracks on a station this player's own agent occupies: they archive it first (Stations.keepsOccupant). */
    @Override protected float getDestroyProgress(BlockState state, Player player, BlockGetter level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof StationBlockEntity block) || !block.station().occupied())
            return super.getDestroyProgress(state, player, level, pos);
        boolean own = level instanceof net.minecraft.server.level.ServerLevel server
            ? Stations.keepsOccupant(server, pos, Stations.actor(player)) : Stations.ownAgent.test(block.station().agentId());
        return own ? 0 : super.getDestroyProgress(state, player, level, pos);
    }

    /** The block takes its id and name now, rather than when it first ticks. */
    @Override public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof StationBlockEntity block) {
            var index = StationIndex.get(level.getServer());
            // An agent places a station for its owner; a machine for whoever's settings the item carries.
            var owner = Stations.actor(placer);
            if (owner == null) owner = stack.get(Stations.STATION_OWNER.get());
            if (owner == null) { index.added(block); return; }
            // The placer keeps of the item's settings what they would holding it.
            var settings = stack.get(Stations.STATION_DATA.get());
            if (settings != null) block.adopt(StationItem.owned(stack.copy(), settings, level.getServer(), owner)
                .withIdentity(block.station().id(), block.station().agentId()));
            index.placed(block, owner);
        }
    }

    // The loot table drops a plain station; what it carries depends on who broke it.
    @Override protected List<ItemStack> getDrops(BlockState state, LootParams.Builder params) {
        var drops = super.getDrops(state, params);
        if (params.getOptionalParameter(LootContextParams.BLOCK_ENTITY) instanceof StationBlockEntity block)
            for (var stack : drops) if (stack.is(asItem())) block.drop(stack, params.getOptionalParameter(LootContextParams.THIS_ENTITY));
        return drops;
    }

    // Like a shulker box: creative breaking would otherwise drop nothing and lose the settings.
    @Override public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (!level.isClientSide && player.isCreative() && level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS)
            && level.getBlockEntity(pos) instanceof StationBlockEntity block) {
            var stack = new ItemStack(this);
            block.drop(stack, player);
            var item = new ItemEntity(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, stack);
            item.setDefaultPickUpDelay();
            level.addFreshEntity(item);
        }
        return super.playerWillDestroy(level, pos, state, player);
    }

    /** However the block goes, including commands, the index forgets it. Unloading isn't removal. */
    @Override protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        if (!level.isClientSide && !state.is(replacement.getBlock()) && level.getBlockEntity(pos) instanceof StationBlockEntity block)
            block.removed();
        super.onRemove(state, level, pos, replacement, moved);
    }
}
