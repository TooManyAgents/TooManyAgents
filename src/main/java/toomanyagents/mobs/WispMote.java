package toomanyagents.mobs;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.GlowParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.core.particles.ColorParticleOption;
//? if >=26.3
import net.minecraft.util.RandomSource;

/** A see-through square of light off a Wisp's hand, which shrinks away in steps. */
public final class WispMote extends GlowParticle {
    private WispMote(ClientLevel level, double x, double y, double z, double xa, double ya, double za, SpriteSet sprites) {
        super(level, x, y, z, 0, 0, 0, sprites);
        setParticleSpeed(xa, ya, za);
        friction = 0.94F;
        quadSize = 0.045F;
        alpha = 0.35F;
        lifetime = 14 + random.nextInt(12);
    }

    @Override public float getQuadSize(float partialTick) {
        return quadSize * (1 - 0.25F * Math.min(3, age * 4 / lifetime));
    }

    //? if >=26.3 {
    @Override public Layer getLayer() {
        return Layer.TRANSLUCENT;
    }

    @Override public int getLightCoords(float partialTick) {
        return VariantRenderer.FULL_BRIGHT;
    }
    //?} else {
    /*@Override public int getLightColor(float partialTick) {
        return VariantRenderer.FULL_BRIGHT;
    }
    *///?}

    public record Provider(SpriteSet sprites) implements ParticleProvider<ColorParticleOption> {
        @Override public Particle createParticle(ColorParticleOption color, ClientLevel level, double x, double y, double z,
                double xa, double ya, double za/*? if >=26.3 {*/, RandomSource random/*?}*/) {
            var mote = new WispMote(level, x, y, z, xa, ya, za, sprites);
            mote.setColor(color.getRed(), color.getGreen(), color.getBlue());
            return mote;
        }
    }
}
