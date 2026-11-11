package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** An agent body never picks up items as its mob type would, such as an allay matching what it holds: its hands collect them. */
@Mixin(Mob.class)
abstract class MobLootMixin {
    @WrapOperation(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Mob;canPickUpLoot()Z"))
    private boolean noLooting(Mob mob, Operation<Boolean> original) {
        return original.call(mob) && !AgentRules.isAgent(mob);
    }
}
