package toomanyagents.mixin;

import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Vanilla's search for the way to the nearest of several goals, with a limit on its length. */
@Mixin(PathNavigation.class)
public interface PathNavigationAccess {
    @Invoker("createPath")
    @Nullable Path pathToNearest(Set<BlockPos> goals, int margin, boolean above, int accuracy, float length);
}
