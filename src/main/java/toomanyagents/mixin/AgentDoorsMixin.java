package toomanyagents.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import toomanyagents.AgentRules;

/**
 * An open door's leaf doesn't block an agent's body. Beside the leaf a doorway is 13/16 of a block wide, so a body as wide as
 * a pig or a cow couldn't pass one; a player would expect anything a block wide to. A body's sight passes the leaf too.
 */
@Mixin(DoorBlock.class)
abstract class AgentDoorsMixin extends Block {
    AgentDoorsMixin(Properties properties) { super(properties); }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        if (state.getValue(DoorBlock.OPEN) && context instanceof EntityCollisionContext entity
            && entity.getEntity() instanceof Mob body && AgentRules.isAgent(body)) return Shapes.empty();
        return super.getCollisionShape(state, level, pos, context);
    }
}
