package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
//? if >=26.3
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.ContainerOpenersCounter;
//? if <26.3
/*import net.minecraft.world.level.entity.EntityTypeTest;*/
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.ScriptContainerOpenersEvent;

@Mixin(ContainerOpenersCounter.class)
abstract class ContainerOpenersCounterMixin {
    //? if >=26.3 {
    @WrapOperation(method = "getEntitiesWithContainerOpen", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
    private List<Entity> includeHands(Level level, Entity except, AABB bounds,
                                      Predicate<? super Entity> predicate, Operation<List<Entity>> original) {
        var entities = original.call(level, except, bounds, predicate);
        var players = entities.stream().filter(Player.class::isInstance).map(Player.class::cast).toList();
        var openers = new ArrayList<>(entities);
        for (var player : ScriptContainerOpenersEvent.includeHands(level, bounds, predicate::test, players))
            if (!openers.contains(player)) openers.add(player);
        return openers;
    }
    //?} else {
    /*@WrapOperation(method = "getPlayersWithContainerOpen", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
    private List<Player> includeHands(Level level, EntityTypeTest<Entity, Player> type,
                                     AABB bounds, Predicate<? super Player> predicate, Operation<List<Player>> original) {
        var players = original.call(level, type, bounds, predicate);
        return ScriptContainerOpenersEvent.includeHands(level, bounds, predicate, players);
    }
    *///?}
}
