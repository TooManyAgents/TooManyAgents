package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** An agent's horse, donkey or llama climbs ladders as any other animal does, and doesn't put its head down to graze while the agent walks it. */
@Mixin(AbstractHorse.class)
abstract class AgentHorseMixin extends Animal {
    AgentHorseMixin(EntityType<? extends Animal> type, Level level) { super(type, level); }

    @ModifyReturnValue(method = "onClimbable", at = @At("RETURN"))
    private boolean climbs(boolean original) { return original || AgentRules.isAgent(this) && super.onClimbable(); }

    @ModifyReturnValue(method = "canEatGrass", at = @At("RETURN"))
    private boolean grazes(boolean original) { return original && !AgentRules.isAgent(this); }
}
