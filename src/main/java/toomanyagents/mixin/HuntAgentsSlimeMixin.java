package toomanyagents.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.cubemob.Slime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.AgentRules;

/** Slimes hurt what they touch only if it's a player or an iron golem; a hunted agent is hurt as a player is. */
@Mixin(Slime.class)
abstract class HuntAgentsSlimeMixin {
    @Shadow protected abstract boolean isDealsDamage();
    @Shadow protected abstract void dealDamage(LivingEntity target);

    @Inject(method = "push(Lnet/minecraft/world/entity/Entity;)V", at = @At("TAIL"))
    private void hurtAgents(Entity entity, CallbackInfo callback) {
        if (entity instanceof LivingEntity agent && AgentRules.isAgent(agent) && isDealsDamage()
            && agent.level() instanceof ServerLevel level && level.getGameRules().getBoolean(AgentRules.HOSTILES_HUNT)) dealDamage(agent);
    }
}
