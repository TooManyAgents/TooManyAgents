package toomanyagents.mobs;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.PanicGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/** Clawd, the Claude Code mascot. On its own it wanders like a passive animal; as an agent body its agent moves it. */
public final class Clawd extends PathfinderMob {
    Clawd(EntityType<? extends Clawd> type, Level level) {
        super(type, level);
    }

    // A step sounds as each foot lands, by how fast the model moves its legs. In water this paces the strokes instead.
    @Override
    protected float nextStep() {
        return isInWater() ? super.nextStep() : moveDist + 0.46F;
    }

    @Override
    protected void playStepSound(BlockPos pos, BlockState state) {
        Mobs.playSmallStep(this, pos, state);
    }

    // Agent bodies are NoAI, so these only run for Clawds spawned as ordinary mobs.
    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new PanicGoal(this, 1.4));
        goalSelector.addGoal(5, new WaterAvoidingRandomStrollGoal(this, 1.0));
        goalSelector.addGoal(6, new LookAtPlayerGoal(this, Player.class, 6));
        goalSelector.addGoal(7, new RandomLookAroundGoal(this));
    }

    static AttributeSupplier.Builder attributes() {
        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 10).add(Attributes.MOVEMENT_SPEED, 0.25);
    }
}
