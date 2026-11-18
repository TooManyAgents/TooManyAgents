package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.ElderGuardian;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;
import toomanyagents.AgentRules;

/** An elder guardian tires the agents near it as it does the players: every survival one within range, when theirs is weaker or about to run out. */
@Mixin(ElderGuardian.class)
abstract class AgentElderGuardianMixin {
    @WrapOperation(method = "customServerAiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/effect/MobEffectUtil;addEffectToPlayersAround(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;DLnet/minecraft/world/effect/MobEffectInstance;I)Ljava/util/List;"))
    private List<ServerPlayer> andAgents(ServerLevel level, Entity source, Vec3 from, double range, MobEffectInstance effect, int renew,
                                         Operation<List<ServerPlayer>> original) {
        for (var agent : AgentPresence.standIns(level)) {
            var body = agent.body;
            if (!agent.mortal() || !AgentRules.hunted(body) || !from.closerThan(body.position(), range)) continue;
            var has = body.getEffect(effect.getEffect());
            if (has == null || has.getAmplifier() < effect.getAmplifier() || has.endsWithin(renew - 1)) body.addEffect(new MobEffectInstance(effect), source);
        }
        return original.call(level, source, from, range, effect, renew);
    }
}
