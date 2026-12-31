package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.fox.Fox;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** A fox counts as asleep only during its own naps, so one in a bed, as an agent's body can be, would never wake up. */
@Mixin(Fox.class)
abstract class AgentFoxSleepsMixin extends Animal {
    @Shadow private void setSleeping(boolean napping) { throw new AssertionError(); }

    AgentFoxSleepsMixin(EntityType<? extends Animal> type, Level level) { super(type, level); }

    @ModifyReturnValue(method = "isSleeping", at = @At("RETURN"))
    private boolean orInBed(boolean napping) { return napping || getSleepingPos().isPresent(); }

    // It curls up as for a nap. The pose for beds lays down someone who stands upright, and would stand a fox on its tail.
    @Override
    public Pose getPose() {
        var pose = super.getPose();
        return pose == Pose.SLEEPING ? Pose.STANDING : pose;
    }

    // Saved in a bed, it comes back napping too.
    @Override
    public void stopSleeping() {
        super.stopSleeping();
        setSleeping(false);
    }
}
