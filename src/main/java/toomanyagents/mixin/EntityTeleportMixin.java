package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import toomanyagents.AgentRules;
import toomanyagents.ScriptForcedMoveEvent;

@Mixin(Entity.class)
abstract class EntityTeleportMixin {
    //? if >=1.21.2 {
    @WrapMethod(method = "teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/world/entity/Entity;")
    //?} else
    //@WrapMethod(method = "changeDimension(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/world/entity/Entity;")
    private Entity observeSameLevelTransition(TeleportTransition transition, Operation<Entity> original) {
        var entity = (Entity) (Object) this;
        if (transition.newLevel() != entity.level()) return original.call(transition);
        // Preserve the actual nullable/replacement result, not a derived boolean.
        Entity[] result = new Entity[1];
        ScriptForcedMoveEvent.observe(entity, () -> {
            result[0] = original.call(transition);
            return result[0] == entity;
        });
        return result[0];
    }

    @WrapMethod(method = "teleportTo(DDD)V")
    private void observePosition(double x, double y, double z, Operation<Void> original) {
        ScriptForcedMoveEvent.observe((Entity) (Object) this, () -> {
            original.call(x, y, z);
            return true;
        });
    }

    //? if >=26.3 {
    @WrapMethod(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FFZ)Z")
    private boolean observeSameLevel(ServerLevel level, double x, double y, double z,
                                     Set<Relative> relative, float yaw, float pitch, boolean resetCamera, Operation<Boolean> original) {
        var entity = (Entity) (Object) this;
        wake(entity);
        if (entity.level() != level) return original.call(level, x, y, z, relative, yaw, pitch, resetCamera);
        return ScriptForcedMoveEvent.observe(entity, () -> original.call(level, x, y, z, relative, yaw, pitch, resetCamera));
    }
    //?} else {
    /*@WrapMethod(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FF)Z")
    private boolean observeSameLevel(ServerLevel level, double x, double y, double z,
                                     Set<Relative> relative, float yaw, float pitch, Operation<Boolean> original) {
        var entity = (Entity) (Object) this;
        wake(entity);
        if (entity.level() != level) return original.call(level, x, y, z, relative, yaw, pitch);
        return ScriptForcedMoveEvent.observe(entity, () -> original.call(level, x, y, z, relative, yaw, pitch));
    }
    *///?}

    /** An agent's sleeping body wakes, as a player does, so it isn't left asleep where it goes and its bed taken. */
    @Unique
    private static void wake(Entity entity) {
        if (entity instanceof Mob mob && mob.isSleeping() && AgentRules.isAgent(mob)) mob.stopSleeping();
    }
}
