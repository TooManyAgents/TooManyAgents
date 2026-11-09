package toomanyagents.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.goal.TemptGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentRules;

/** Animals follow an agent holding their food as they follow a player. Skittish ones, which watch a player keep still, don't. */
@Mixin(TemptGoal.class)
abstract class TemptByAgentsMixin {
    @Shadow @Final protected PathfinderMob mob;
    @Shadow @Final private double speedModifier;
    @Shadow protected Player player;
    @Shadow private int calmDown;
    @Shadow private boolean isRunning;
    @Shadow protected abstract boolean canScare();
    @Shadow private boolean shouldFollow(LivingEntity entity) { throw new AssertionError(); }
    @Unique private LivingEntity agent;

    @Inject(method = "canUse", at = @At("RETURN"), cancellable = true)
    private void temptedByAgents(CallbackInfoReturnable<Boolean> callback) {
        agent = null;
        if (callback.getReturnValue() || calmDown > 0 || canScare() || !(mob.level() instanceof ServerLevel level)) return;
        var conditions = TargetingConditions.forNonCombat().range(10).ignoreLineOfSight().selector(this::shouldFollow);
        agent = level.getNearestEntity(level.getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(10), AgentRules::isAgent),
            conditions, mob, mob.getX(), mob.getEyeY(), mob.getZ());
        if (agent != null) callback.setReturnValue(true);
    }

    @Inject(method = "start", at = @At("HEAD"), cancellable = true)
    private void startFollowingAgent(CallbackInfo callback) {
        if (agent == null) return;
        isRunning = true;
        callback.cancel();
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void followAgent(CallbackInfo callback) {
        if (agent == null) return;
        mob.getLookControl().setLookAt(agent, mob.getMaxHeadYRot() + 20, mob.getMaxHeadXRot());
        if (mob.distanceToSqr(agent) < 6.25) mob.getNavigation().stop();
        else mob.getNavigation().moveTo(agent, speedModifier);
        callback.cancel();
    }

    @Inject(method = "stop", at = @At("HEAD"))
    private void stopFollowingAgent(CallbackInfo callback) { agent = null; }
}
