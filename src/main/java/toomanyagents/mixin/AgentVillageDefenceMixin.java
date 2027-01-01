package toomanyagents.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.target.DefendVillageTargetGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentPresence;
import toomanyagents.AgentRules;

/** An iron golem goes for an agent its villagers have come to hate, as it does such a player. */
@Mixin(DefendVillageTargetGoal.class)
abstract class AgentVillageDefenceMixin {
    @Shadow @Final private IronGolem golem;
    @Shadow private LivingEntity potentialTarget;
    @Shadow @Final private TargetingConditions attackTargeting;

    // Vanilla never lets go of who it last chose, and takes anything but a player as still wanted.
    @Inject(method = "canUse", at = @At("HEAD"))
    private void forgetAgent(CallbackInfoReturnable<Boolean> callback) {
        if (!(potentialTarget instanceof Player)) potentialTarget = null;
    }

    @Inject(method = "canUse", at = @At("RETURN"), cancellable = true)
    private void orAgent(CallbackInfoReturnable<Boolean> callback) {
        var level = (ServerLevel) golem.level();
        if (callback.getReturnValue() || AgentPresence.standIns(level).isEmpty()) return;
        var box = golem.getBoundingBox().inflate(10, 8, 10);
        var villagers = level.getNearbyEntities(Villager.class, attackTargeting, golem, box);
        if (villagers.isEmpty()) return;
        for (var agent : AgentPresence.standIns(level)) {
            var body = agent.body;
            if (!box.intersects(body.getBoundingBox()) || !AgentRules.hunted(body)
                || !attackTargeting.test(/*? if >=1.21.2 {*/ level, /*?}*/ golem, body)) continue;
            // What its hands did is told of them, and its own blows of its body.
            for (var villager : villagers)
                if (villager.getPlayerReputation(agent) + villager.getGossips().getReputation(body.getUUID(), type -> true) <= -100) {
                    potentialTarget = body;
                    callback.setReturnValue(true);
                    return;
                }
        }
    }
}
