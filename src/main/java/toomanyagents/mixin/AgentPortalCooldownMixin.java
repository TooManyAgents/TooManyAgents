package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** After a portal trip an agent's body waits as a player does, half a second rather than a mob's 15, as AgentPortalsMixin times its trips. */
@Mixin(Entity.class)
abstract class AgentPortalCooldownMixin {
    @ModifyReturnValue(method = "getDimensionChangingDelay", at = @At("RETURN"))
    private int asPlayer(int ticks) {
        return (Object) this instanceof Mob body && AgentPresence.standIn(body) != null ? 10 : ticks;
    }
}
