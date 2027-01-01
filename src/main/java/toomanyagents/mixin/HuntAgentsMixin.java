package toomanyagents.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.goal.target.TargetGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.AgentPresence;
import toomanyagents.AgentRules;

/** Mobs that hunt players hunt agents the same way: by the same conditions, whichever is nearer. */
@Mixin(NearestAttackableTargetGoal.class)
abstract class HuntAgentsMixin extends TargetGoal {
    @Shadow @Final protected Class<? extends LivingEntity> targetType;
    @Shadow protected LivingEntity target;
    @Shadow /*? if >=26.1 {*/ @Final /*?}*/ protected TargetingConditions targetConditions;
    @Shadow protected abstract AABB getTargetSearchArea(double distance);

    private HuntAgentsMixin() { super(null, false); }

    @Inject(method = "findTarget", at = @At("TAIL"))
    private void huntAgents(CallbackInfo callback) {
        if (targetType != Player.class && targetType != ServerPlayer.class) return;
        if (!(mob.level() instanceof ServerLevel level) || !AgentRules.HOSTILES_HUNT.on(level.getServer())) return;
        var agents = AgentPresence.standIns(level);
        if (agents.isEmpty()) return;
        var area = getTargetSearchArea(getFollowDistance());
        // Bodies that can't be hurt are vanilla-invulnerable, which also keeps them out of the conditions.
        var agent = level.getNearestEntity(agents.stream().map(standIn -> standIn.body)
                .filter(body -> body != mob && area.intersects(body.getBoundingBox())).toList(),
            targetConditions, mob, mob.getX(), mob.getEyeY(), mob.getZ());
        if (agent != null && (target == null || mob.distanceToSqr(agent) < mob.distanceToSqr(target))) target = agent;
    }
}
