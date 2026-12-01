package toomanyagents.mixin;

import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
//? if >=1.21.5 {
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.stations.StationBlock;
import toomanyagents.stations.StationBlockEntity;
import toomanyagents.wards.Wards;
//?}

/**
 * Ward and station records follow their blocks through every change, however it was made. From 1.21.5 a block's own
 * placement and removal callbacks are skipped by commands and structures, so the chunk tells Wards and stations instead.
 * Before it the block's callbacks always run, and this adds nothing.
 */
@Mixin(LevelChunk.class)
abstract class BlockChangesMixin {
    //? if >=1.21.5 {
    // Right after the block changes, while a removed station's block entity is still there.
    @ModifyExpressionValue(method = "setBlockState", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState blockChanged(BlockState old, @Local(argsOnly = true) BlockPos pos, @Local(argsOnly = true) BlockState state) {
        var chunk = (LevelChunk) (Object) this;
        if (old == state || !(chunk.getLevel() instanceof ServerLevel level)) return old;
        Wards.blockChanged(level, pos, old, state);
        if (old.getBlock() instanceof StationBlock && !state.is(old.getBlock()) && chunk.getBlockEntities().get(pos) instanceof StationBlockEntity station) station.removed();
        return old;
    }
    //?}
}
