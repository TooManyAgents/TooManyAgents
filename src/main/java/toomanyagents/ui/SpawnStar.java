package toomanyagents.ui;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.GlowParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.core.particles.ColorParticleOption;
//? if >=26.3
import net.minecraft.util.RandomSource;
import net.neoforged.bus.api.IEventBus;
//? if <26.4
//import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
import toomanyagents.mobs.WispMote;
import toomanyagents.stations.Stations;

/**
 * Vanilla's spark in a project's color, crumbling into dust as it goes out: its sprites are the star, then dust a size
 * smaller each tick. A spark lives a few ticks and jitters, marking where a new agent will stand; a star shines longer
 * and drifts, at a ghost's feet.
 */
public final class SpawnStar extends GlowParticle {
    private static final int DUST = 4;
    private final SpriteSet sprites;
    private final int shining;

    private SpawnStar(ClientLevel level, double x, double y, double z, double xa, double ya, double za, SpriteSet sprites, int shining) {
        super(level, x, y, z, 0, 0, 0, sprites);
        setParticleSpeed(xa, ya, za);
        friction = 0.9F;
        this.sprites = sprites;
        this.shining = shining;
        lifetime = shining + DUST;
    }

    @Override public void tick() {
        super.tick();
        setSprite(sprites.get(Math.clamp(age - shining + 1, 0, DUST), DUST));
    }

    /** The providers of all our particles. */
    public static void register(IEventBus modBus) {
        //? if >=26.4 {
        var providers = net.neoforged.neoforge.client.registries.DependentDeferredRegister.createParticleProviders("too_many_agents");
        providers.registerSpriteRegistration(Stations.SPAWN_SPARK, sprites -> new Provider(sprites, 2, 3));
        providers.registerSpriteRegistration(Stations.SPAWN_STAR, sprites -> new Provider(sprites, 10, 8));
        providers.registerSpriteRegistration(Stations.WISP_MOTE, WispMote.Provider::new);
        providers.register(modBus);
        //?} else {
        /*modBus.addListener((RegisterParticleProvidersEvent event) -> {
            event.registerSpriteSet(Stations.SPAWN_SPARK.get(), sprites -> new Provider(sprites, 2, 3));
            event.registerSpriteSet(Stations.SPAWN_STAR.get(), sprites -> new Provider(sprites, 10, 8));
            event.registerSpriteSet(Stations.WISP_MOTE.get(), WispMote.Provider::new);
        });
        *///?}
    }

    /** Stars that shine for shining ticks, and up to spread more, before they crumble. */
    private record Provider(SpriteSet sprites, int shining, int spread) implements ParticleProvider<ColorParticleOption> {
        @Override public Particle createParticle(ColorParticleOption color, ClientLevel level, double x, double y, double z,
                double xa, double ya, double za/*? if >=26.3 {*/, RandomSource random/*?}*/) {
            var star = new SpawnStar(level, x, y, z, xa, ya, za, sprites, shining + level.getRandom().nextInt(spread));
            star.setColor(color.getRed(), color.getGreen(), color.getBlue());
            return star;
        }
    }
}
