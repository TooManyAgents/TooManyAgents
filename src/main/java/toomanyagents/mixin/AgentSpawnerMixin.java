package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentPresence;

/** A spawner wakes for an agent's body within its range, as for a player. */
@Mixin(BaseSpawner.class)
abstract class AgentSpawnerMixin {
    @WrapOperation(method = "isNearPlayer", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;hasNearbyAlivePlayer(DDDD)Z"))
    private boolean orAgent(Level level, double x, double y, double z, double range, Operation<Boolean> original) {
        return original.call(level, x, y, z, range) || level instanceof ServerLevel server && AgentPresence.near(server, x, y, z, range);
    }
}
