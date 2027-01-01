package toomanyagents;

import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.animal.bee.Bee;

/**
 * A hum for a bee body in the air. A bee's own buzz follows its speed, so one hanging in place is silent;
 * this tops the buzz up to a hum. Client only.
 */
final class BeeHoverSound extends AbstractTickableSoundInstance {
    private static final float HUM = 0.15F;
    private final Bee bee;

    BeeHoverSound(Bee bee) {
        super(SoundEvents.BEE_LOOP, SoundSource.NEUTRAL, SoundInstance.createUnseededRandom());
        this.bee = bee;
        looping = true;
        delay = 0;
        volume = 0;
    }

    @Override
    public void tick() {
        if (bee.isRemoved()) { stop(); return; }
        x = bee.getX(); y = bee.getY(); z = bee.getZ();
        // As BeeSoundInstance sets the bee's own volume.
        float speed = (float) bee.getDeltaMovement().horizontalDistance();
        float own = speed < 0.01F ? 0 : 1.2F * Math.min(speed, 0.5F);
        volume = !bee.onGround() ? Math.max(0, HUM - own) : 0;
    }

    @Override public boolean canStartSilent() { return true; }
    /** Only a body has no AI. Asked before the sound starts, so other bees take none of the game's sound channels. */
    @Override public boolean canPlaySound() { return bee.isNoAi() && !bee.isSilent(); }
}
