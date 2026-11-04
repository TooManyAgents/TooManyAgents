package toomanyagents.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentEdits;

/** Every block change, commands and explosions included, passes here; see AgentEdits. */
@Mixin(Level.class)
abstract class LevelMixin {
    private static final String SET_BLOCK = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z";

    @Inject(method = SET_BLOCK, at = @At("HEAD"), cancellable = true)
    private void beforeChange(BlockPos pos, BlockState state, int flags, int recursion, CallbackInfoReturnable<Boolean> result) {
        if (!AgentEdits.before((Level) (Object) this, pos, state)) result.setReturnValue(false);
    }

    @Inject(method = SET_BLOCK, at = @At("RETURN"))
    private void afterChange(BlockPos pos, BlockState state, int flags, int recursion, CallbackInfoReturnable<Boolean> result) {
        AgentEdits.after((Level) (Object) this, result.getReturnValueZ());
    }
}
