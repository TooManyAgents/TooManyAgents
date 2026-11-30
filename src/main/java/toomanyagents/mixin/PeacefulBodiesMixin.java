package toomanyagents.mixin;

import net.minecraft.world.entity.EntityType;
import org.spongepowered.asm.mixin.Mixin;
//? if >=26.2 {
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.Optional;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
//?}

/**
 * A chunk loading in peaceful keeps the agents' bodies in it, monsters too. 26.3 loads each entity as if spawning it,
 * which refuses a monster there; 1.21.1's loading never refused one, so it adds nothing there.
 */
@Mixin(EntityType.class)
abstract class PeacefulBodiesMixin {
    //? if >=26.2 {
    @WrapMethod(method = "create(Lnet/minecraft/world/level/storage/ValueInput;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnRequest;)Ljava/util/Optional;")
    private static Optional<Entity> keepBodies(ValueInput input, Level level, EntitySpawnRequest request, Operation<Optional<Entity>> original) {
        // Still refused when its type isn't enabled in this world, as 1.21.1 refused it.
        boolean body = !request.ignoreChecks()
            && input.child("NeoForgeData").filter(data -> !data.getStringOr("too_many_agents_agent", "").isBlank()).isPresent()
            && EntityType.by(input).filter(type -> type.isEnabled(level.enabledFeatures())).isPresent();
        return original.call(input, level, body ? new EntitySpawnRequest(request.reason(), true) : request);
    }
    //?}
}
