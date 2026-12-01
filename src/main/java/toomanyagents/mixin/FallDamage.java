package toomanyagents.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** A creature's own fall damage for a height, with its safe distance and fall damage attributes and overrides. */
@Mixin(LivingEntity.class)
public interface FallDamage {
    @Invoker("calculateFallDamage")
    int tooManyAgents$fallDamage(/*? if >=26.3 {*/ double /*?} else {*/ /*float*//*?}*/ distance, float multiplier);
}
