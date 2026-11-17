package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** Trial spawners and vaults find agents as they find players: in range, not creative, and for spawners in sight. */
@Mixin(targets = "net.minecraft.world.level.block.entity.trialspawner.PlayerDetector$EntitySelector$1")
abstract class AgentTrialsMixin {
    @ModifyReturnValue(method = "getPlayers", at = @At("RETURN"))
    private List<ServerPlayer> andAgents(List<ServerPlayer> players, ServerLevel level, Predicate<? super Player> test) {
        return AgentPresence.with(players, level, test);
    }
}
