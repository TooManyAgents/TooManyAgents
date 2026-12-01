package toomanyagents.mixin;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.AgentHands;
import toomanyagents.AgentRules;

/** A horse, donkey, mule or llama an agent tames belongs to the player, as AgentTamesMixin. */
@Mixin(AbstractHorse.class)
abstract class AgentTamesHorseMixin {
    @ModifyVariable(method = "tameWithName", at = @At("HEAD"), argsOnly = true)
    private Player tameForPlayer(Player tamer) { return AgentHands.tamer(tamer); }

    /**
     * An agent's body steers a horse only once it's saddled, as a player does. A mob riding a mob otherwise takes it
     * over, and the horse would never run about to buck its rider or take to it.
     */
    @Inject(method = "getControllingPassenger", at = @At("HEAD"), cancellable = true)
    private void unsaddledGoesItsOwnWay(CallbackInfoReturnable<LivingEntity> callback) {
        var horse = (AbstractHorse) (Object) this;
        if (!horse.isSaddled() && horse.getFirstPassenger() instanceof LivingEntity rider && AgentRules.isAgent(rider)) callback.setReturnValue(null);
    }
}
