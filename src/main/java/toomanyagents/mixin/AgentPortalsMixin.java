package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.block.NetherPortalBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** A Nether portal takes an agent's body as it takes a player: after standing in it 4 s, or at once in Creative. */
@Mixin(NetherPortalBlock.class)
abstract class AgentPortalsMixin {
    @ModifyReturnValue(method = "getPortalTransitionTime", at = @At("RETURN"))
    private int asPlayer(int ticks, ServerLevel level, Entity entity) {
        if (!(entity instanceof Mob body) || !(AgentPresence.standIn(body) instanceof AgentPresence.StandIn player)) return ticks;
        //? if >=26.3 {
        return Math.max(1, level.getGameRules().get(player.getAbilities().invulnerable
            ? GameRules.PLAYERS_NETHER_PORTAL_CREATIVE_DELAY : GameRules.PLAYERS_NETHER_PORTAL_DEFAULT_DELAY));
        //?} else {
        /*return Math.max(1, level.getGameRules().getInt(player.getAbilities().invulnerable
            ? GameRules.RULE_PLAYERS_NETHER_PORTAL_CREATIVE_DELAY : GameRules.RULE_PLAYERS_NETHER_PORTAL_DEFAULT_DELAY));
        *///?}
    }
}
