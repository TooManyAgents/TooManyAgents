package toomanyagents.mixin;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.parrot.Parrot;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;

/** A parrot in a bed roosts as it does when told to sit. */
@Mixin(Parrot.class)
abstract class AgentParrotSleepsMixin extends TamableAnimal {
    AgentParrotSleepsMixin(EntityType<? extends TamableAnimal> type, Level level) { super(type, level); }

    @Override
    public boolean isInSittingPose() { return super.isInSittingPose() || getSleepingPos().isPresent(); }
}
