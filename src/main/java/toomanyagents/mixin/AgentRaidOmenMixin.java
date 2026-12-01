package toomanyagents.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentPresence;
import toomanyagents.AgentRules;
import toomanyagents.Nbt;

/**
 * An agent with Bad Omen in a village gets Raid Omen, and when that runs out the raid starts, as for a player. Minecraft
 * does both only for players; this repeats its steps for the body, with its stand-in where a raid takes a player.
 */
@Mixin(targets = {"net.minecraft.world.effect.BadOmenMobEffect", "net.minecraft.world.effect.RaidOmenMobEffect"})
abstract class AgentRaidOmenMixin {
    @Unique private static final String RAID_OMEN_AT = "too_many_agents_raid_omen_at";

    @Inject(method = "applyEffectTick", at = @At("HEAD"), cancellable = true)
    //? if >=1.21.2 {
    private void forAgent(ServerLevel level, LivingEntity entity, int amplifier, CallbackInfoReturnable<Boolean> callback) {
        if (!(entity instanceof Mob body) || !AgentRules.isAgent(body)) return;
    //?} else {
    /*private void forAgent(LivingEntity entity, int amplifier, CallbackInfoReturnable<Boolean> callback) {
        if (!(entity instanceof Mob body) || !(body.level() instanceof ServerLevel level) || !AgentRules.isAgent(body)) return;
    *///?}
        var data = body.getPersistentData();
        if ((Object) this == MobEffects.BAD_OMEN.value()) {
            var at = body.blockPosition();
            if (level.getDifficulty() != Difficulty.PEACEFUL && level.isVillage(at)) {
                var raid = level.getRaidAt(at);
                if (raid == null || raid.getRaidOmenLevel() < raid.getMaxRaidOmenLevel()) {
                    body.addEffect(new MobEffectInstance(MobEffects.RAID_OMEN, 600, amplifier));
                    data.putLong(RAID_OMEN_AT, at.asLong());
                    callback.setReturnValue(false);
                    return;
                }
            }
            callback.setReturnValue(true);
            return;
        }
        var standIn = AgentPresence.standIn(body);
        if (data.contains(RAID_OMEN_AT) && standIn != null) {
            // A raid takes its strength from the omen its player has.
            standIn.addEffect(new MobEffectInstance(MobEffects.RAID_OMEN, 1, amplifier));
            level.getRaids().createOrExtendRaid(standIn, BlockPos.of(Nbt.longValue(data, RAID_OMEN_AT, 0)));
            standIn.removeEffect(MobEffects.RAID_OMEN);
            data.remove(RAID_OMEN_AT);
            callback.setReturnValue(false);
            return;
        }
        callback.setReturnValue(true);
    }
}
