package toomanyagents.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
//? if >=26.2 {
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;
//?}

/**
 * An agent's body goes to another dimension in peaceful, monsters too. 26.3 makes the body again there as if spawning
 * it, which refuses a monster in peaceful; 1.21.1 never refused one, so it adds nothing there.
 */
@Mixin(Entity.class)
abstract class PeacefulBodiesTravelMixin {
    //? if >=26.2 {
    @WrapOperation(method = "teleportCrossDimension", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/EntityType;create(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnReason;)Lnet/minecraft/world/entity/Entity;"))
    private Entity keepBody(EntityType<?> type, Level level, EntitySpawnReason reason, Operation<Entity> original) {
        boolean body = (Object) this instanceof LivingEntity living && AgentRules.isAgent(living);
        return body ? type.create(level, new EntitySpawnRequest(reason, true)) : original.call(type, level, reason);
    }
    //?}
}
