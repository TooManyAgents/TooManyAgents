package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Collection;
import net.minecraft.server.level.ServerLevel;
//? if >=26.3 {
import net.minecraft.world.level.dimension.end.EnderDragonFight;
//?} else {
/*import net.minecraft.world.level.dimension.end.EndDragonFight;
import org.spongepowered.asm.mixin.Final;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** An agent's body in the dragon's arena runs the fight as a player there does: the dragon spawns, and the arena stays loaded. */
//? if >=26.3 {
@Mixin(EnderDragonFight.class)
//?} else
/*@Mixin(EndDragonFight.class)*/
abstract class AgentDragonFightMixin {
    @Shadow /*? if <26.3 {*/ /*@Final*//*?}*/ private ServerLevel level;

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Ljava/util/Collection;isEmpty()Z"))
    private boolean orAgent(Collection<?> players, Operation<Boolean> original) {
        return original.call(players) && !AgentPresence.any(level, ((/*? if >=26.3 {*/ EnderDragonFight /*?} else {*/ /*EndDragonFight*//*?}*/) (Object) this).validPlayer);
    }
}
