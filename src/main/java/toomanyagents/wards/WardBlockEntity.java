package toomanyagents.wards;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Only so a ward's crystal can be drawn moving. The ward's settings live in Wards; this keeps how its crystal moves now. */
public final class WardBlockEntity extends BlockEntity {
    /** Client only: how far the crystal has turned in degrees, and its float's phase. */
    public float angle, phase;
    public double lastTime = -1;

    public WardBlockEntity(BlockPos pos, BlockState state) { super(Wards.WARD_ENTITY.get(), pos, state); }
}
