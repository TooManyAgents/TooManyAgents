package toomanyagents.mixin;

import java.util.Comparator;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.monster.Phantom;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentPresence;
import toomanyagents.AgentRules;

/** A phantom that finds no player to swoop on hunts an agent instead, highest first. */
@Mixin(targets = "net.minecraft.world.entity.monster.Phantom$PhantomAttackPlayerTargetGoal")
abstract class HuntAgentsPhantomMixin {
    @Shadow @Final Phantom this$0;
    @Shadow @Final private TargetingConditions attackTargeting;

    // The last return is a finished scan that found nobody.
    @Inject(method = "canUse", at = @At(value = "RETURN", ordinal = 2), cancellable = true)
    private void huntAgents(CallbackInfoReturnable<Boolean> callback) {
        var phantom = this$0;
        if (!(phantom.level() instanceof ServerLevel level) || !AgentRules.HOSTILES_HUNT.on(level.getServer())) return;
        var area = phantom.getBoundingBox().inflate(16.0, 64.0, 16.0);
        AgentPresence.standIns(level).stream().map(standIn -> standIn.body).filter(body -> area.intersects(body.getBoundingBox()))
            //? if >=1.21.2 {
            .filter(body -> attackTargeting.test(level, phantom, body) && TargetingConditions.DEFAULT.test(level, phantom, body))
            //?} else
            //.filter(body -> attackTargeting.test(phantom, body) && phantom.canAttack(body, TargetingConditions.DEFAULT))
            .max(Comparator.comparingDouble(Entity::getY))
            .ifPresent(agent -> { phantom.setTarget(agent); callback.setReturnValue(true); });
    }
}
