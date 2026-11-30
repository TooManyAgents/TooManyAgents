package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
//? if >=26.3
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import toomanyagents.AgentHands;

/** A wolf, cat or parrot an agent tames belongs to the player, since the agent's hands aren't in the world to own it. */
@Mixin(TamableAnimal.class)
abstract class AgentTamesMixin {
    @ModifyVariable(method = "tame", at = @At("HEAD"), argsOnly = true)
    private Player tameForPlayer(Player tamer) { return AgentHands.tamer(tamer); }

    /** A player's agents handle that player's pets as the player does: sit and stand them, dye a collar, fit armour. */
    @ModifyReturnValue(method = "isOwnedBy", at = @At("RETURN"))
    private boolean orOwnersAgent(boolean owned, LivingEntity entity) {
        return owned || entity instanceof AgentHands hands && hands.owner() != null
            //? if >=26.3 {
            && ((TamableAnimal) (Object) this).getOwnerReference() instanceof EntityReference<?> owner && hands.owner().equals(owner.getUUID());
            //?} else
            /*&& hands.owner().equals(((TamableAnimal) (Object) this).getOwnerUUID());*/
    }
}
