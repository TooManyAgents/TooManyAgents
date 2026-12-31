package toomanyagents.mixin;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;

/** The pose for beds lays down someone who stands upright, and would stand an animal or a spider on its tail. AnimalsInBedMixin lays them down. */
@Mixin(Mob.class)
abstract class AnimalsSleepMixin extends LivingEntity {
    AnimalsSleepMixin(EntityType<? extends LivingEntity> type, Level level) { super(type, level); }

    @Override
    public Pose getPose() {
        var pose = super.getPose();
        if (pose != Pose.SLEEPING) return pose;
        boolean upright = !((Object) this instanceof Animal) && getType().getWidth() < getType().getHeight();
        return upright ? pose : Pose.STANDING;
    }

    // A sleeper is kept just above the mattress, where a chicken or a bee would beat its wings all night.
    @Override
    public boolean onGround() { return super.onGround() || getSleepingPos().isPresent(); }
}
