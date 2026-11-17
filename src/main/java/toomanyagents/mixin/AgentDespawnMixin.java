package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** A mob near an agent's body stays, as one near a player does, and despawns by its distance from the nearer of the two. */
@Mixin(Mob.class)
abstract class AgentDespawnMixin {
    @WrapOperation(method = "checkDespawn", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;getNearestPlayer(Lnet/minecraft/world/entity/Entity;D)Lnet/minecraft/world/entity/player/Player;"))
    private Player orAgent(Level level, Entity mob, double range, Operation<Player> original) {
        var player = original.call(level, mob, range);
        return level instanceof ServerLevel server ? AgentPresence.nearest(server, player, mob.getX(), mob.getY(), mob.getZ()) : player;
    }
}
