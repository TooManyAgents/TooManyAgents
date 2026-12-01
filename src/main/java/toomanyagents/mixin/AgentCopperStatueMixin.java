package toomanyagents.mixin;

import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentRules;

/** An agent's copper golem never turns into a statue, which would leave it no body. Minecraft versions without copper golems skip this. */
@Pseudo
@Mixin(targets = "net.minecraft.world.entity.animal.golem.CopperGolem")
abstract class AgentCopperStatueMixin {
    @Inject(method = "canTurnToStatue", at = @At("HEAD"), cancellable = true)
    private void notAgents(Level level, CallbackInfoReturnable<Boolean> callback) {
        if (AgentRules.isAgent((Mob) (Object) this)) callback.setReturnValue(false);
    }
}
