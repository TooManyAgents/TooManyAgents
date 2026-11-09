package toomanyagents.mixin;

import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import toomanyagents.AgentHands;

/** A horse, donkey, mule or llama an agent tames belongs to the player, as AgentTamesMixin. */
@Mixin(AbstractHorse.class)
abstract class AgentTamesHorseMixin {
    @ModifyVariable(method = "tameWithName", at = @At("HEAD"), argsOnly = true)
    private Player tameForPlayer(Player tamer) { return AgentHands.tamer(tamer); }
}
