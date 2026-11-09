package toomanyagents.mixin;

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
}
