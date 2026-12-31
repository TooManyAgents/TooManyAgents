package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.feline.Cat;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** A cat in a bed lies as it does on its owner's. */
@Mixin(Cat.class)
abstract class AgentCatSleepsMixin extends Animal {
    AgentCatSleepsMixin(EntityType<? extends Animal> type, Level level) { super(type, level); }

    @ModifyReturnValue(method = "isLying", at = @At("RETURN"))
    private boolean orInBed(boolean lying) { return lying || getSleepingPos().isPresent(); }
}
