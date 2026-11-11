package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/**
 * An agent body never takes items as its mob type would: not from the ground, as a fox, allay, villager or zombie does,
 * nor from a dispenser. Its hands collect what it picks up. Every type's own pickup passes through these two.
 */
@Mixin(Mob.class)
abstract class MobLootMixin {
    @WrapOperation(method = {"aiStep", "canTakeItem"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Mob;canPickUpLoot()Z"))
    private boolean noLooting(Mob mob, Operation<Boolean> original) {
        return original.call(mob) && !AgentRules.isAgent(mob);
    }
}
