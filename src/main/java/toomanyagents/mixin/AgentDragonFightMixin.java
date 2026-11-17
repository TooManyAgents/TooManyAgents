package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Collection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.dimension.end.EndDragonFight;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** An agent's body in the dragon's arena runs the fight as a player there does: the dragon spawns, and the arena stays loaded. */
@Mixin(EndDragonFight.class)
abstract class AgentDragonFightMixin {
    @Shadow @Final private ServerLevel level;

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Ljava/util/Collection;isEmpty()Z"))
    private boolean orAgent(Collection<?> players, Operation<Boolean> original) {
        return original.call(players) && !AgentPresence.any(level, ((EndDragonFight) (Object) this).validPlayer);
    }
}
