package toomanyagents.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentHands;
import toomanyagents.AgentRules;

/** What an agent tames belongs to its hands, which aren't in the world; its body stands in for them, so pets follow, guard and sit for it. */
@Mixin(TamableAnimal.class)
abstract class AgentPetsMixin extends Animal implements OwnableEntity {
    private AgentPetsMixin(EntityType<? extends Animal> type, Level level) { super(type, level); }

    @Override
    public LivingEntity getOwner() {
        var owner = getOwnerUUID();
        if (owner == null) return null;
        var player = level().getPlayerByUUID(owner);
        if (player != null || !(level() instanceof ServerLevel level)) return player;
        for (var body : level.getEntitiesOfClass(Mob.class, getBoundingBox().inflate(64), AgentRules::isAgent))
            if (AgentHands.id(body).equals(owner)) return body;
        return null;
    }

    @Inject(method = "isOwnedBy", at = @At("RETURN"), cancellable = true)
    private void ownedByHands(LivingEntity entity, CallbackInfoReturnable<Boolean> callback) {
        if (!callback.getReturnValue() && entity.getUUID().equals(getOwnerUUID())) callback.setReturnValue(true);
    }
}
