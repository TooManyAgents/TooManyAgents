package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.PathFinder;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/**
 * An agent's walk measures its length along the way it keeps to each cell. Vanilla's counts the last way it tried to the
 * cell, kept or not, which overcounts a way round walls by a quarter or more. It counts the blocks walked, not what a
 * hurting drop or a berry bush adds to a step's cost (AgentRules.stepCost), so a short way through bushes isn't too long.
 */
@Mixin(PathFinder.class)
abstract class AgentWalkLengthMixin {
    @WrapOperation(method = "findPath*", at = @At(value = "FIELD", target = "Lnet/minecraft/world/level/pathfinder/Node;walkedDistance:F", opcode = Opcodes.PUTFIELD))
    private void keptWay(Node next, float walked, Operation<Void> original, @Local(ordinal = 1) Node current, @Local(ordinal = 2) float step) {
        if (!AgentRules.plansWalk()) { original.call(next, walked); return; }
        // Vanilla keeps this way when next is new to the search or this way costs less, as it decides just after.
        if (next.inOpenSet() && !(current.g + step + next.costMalus < next.g)) return;
        float length = current.walkedDistance + current.distanceTo(next);
        original.call(next, length);
        AgentRules.walked(length);
    }
}
