package toomanyagents.stations;

import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustColorTransitionOptions;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.ThrowableProjectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/** A summoning rod's cast. It flies like a fully drawn arrow and summons an agent where it lands. */
public final class SummoningOrb extends ThrowableProjectile {
    private static final EntityDataAccessor<Integer> COLOR = SynchedEntityData.defineId(SummoningOrb.class, EntityDataSerializers.INT);
    /** Arrows fall out of range long before this. */
    private static final int LIFETIME = 120;
    /** Server thread: who cast it, the spawn request the rod cast, and the space it landed in. Tells the caster's client. */
    public static volatile Landed landed = (caster, spawn, pos) -> {};
    /** Any thread, on the hosting client: its player's cast landed, so it asks BB to spawn there. A guest's lands through RodCasting.landed. */
    public static volatile BiConsumer<String, BlockPos> summon = (spawn, pos) -> {};

    public interface Landed { void accept(ServerPlayer caster, String spawn, BlockPos pos); }

    private String spawn = "";

    SummoningOrb(EntityType<? extends SummoningOrb> type, Level level) { super(type, level); }

    public SummoningOrb(LivingEntity caster, int rgb, String spawn) {
        super(Stations.SUMMONING_ORB.get(), caster, caster.level());
        entityData.set(COLOR, rgb);
        this.spawn = spawn;
        // A bow at full draw.
        shootFromRotation(caster, caster.getXRot(), caster.getYRot(), 0, 3.0F, 1.0F);
    }

    public int rgb() { return entityData.get(COLOR); }

    @Override protected void defineSynchedData(SynchedEntityData.Builder builder) { builder.define(COLOR, 0xFFFFFF); }

    @Override protected double getDefaultGravity() { return 0.05; }

    @Override public void tick() {
        super.tick();
        if (level().isClientSide) trail();
        else if (tickCount > LIFETIME) discard();
    }

    /** It moves blocks a tick, so dust runs along the whole step, fading to white, with a spark shed behind. */
    private void trail() {
        if (tickCount < 2) return;
        var from = new Vec3(xo, yo, zo);
        var step = position().subtract(from);
        int points = Mth.ceil(step.length() / 0.25);
        var dust = new DustColorTransitionOptions(color(), new Vector3f(1, 1, 1), 0.9F);
        double y = getBbHeight() / 2;
        for (int i = 0; i < points; i++) {
            var at = from.add(step.scale(i / (double) points));
            level().addParticle(dust, at.x + jitter(0.06), at.y + y + jitter(0.06), at.z + jitter(0.06), 0, 0, 0);
        }
        var at = from.add(step.scale(random.nextDouble()));
        level().addParticle(ParticleTypes.END_ROD, at.x, at.y + y, at.z, jitter(0.02), jitter(0.02), jitter(0.02));
    }

    @Override protected void onHit(HitResult result) {
        super.onHit(result);
        if (!(level() instanceof ServerLevel server) || isRemoved()) return;
        BlockPos pos = switch (result) {
            case BlockHitResult block -> block.getBlockPos().relative(block.getDirection());
            case EntityHitResult entity -> entity.getEntity().blockPosition();
            default -> blockPosition();
        };
        var at = result.getLocation();
        server.sendParticles(new DustParticleOptions(color(), 1.4F), at.x, at.y, at.z, 24, 0.35, 0.35, 0.35, 0);
        // A ring of sparks spreading from the landing, and a few rising.
        for (int i = 0; i < 20; i++) {
            double angle = i * Mth.TWO_PI / 20;
            server.sendParticles(ParticleTypes.END_ROD, at.x, at.y + 0.1, at.z, 0, Math.cos(angle), 0.08, Math.sin(angle), 0.16);
        }
        server.sendParticles(ParticleTypes.END_ROD, at.x, at.y, at.z, 6, 0.2, 0.1, 0.2, 0.05);
        server.playSound(null, at.x, at.y, at.z, SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.PLAYERS, 1.0F, 1.3F);
        server.playSound(null, at.x, at.y, at.z, SoundEvents.AMETHYST_CLUSTER_BREAK, SoundSource.PLAYERS, 0.8F, 1.5F);
        discard();
        if (getOwner() instanceof ServerPlayer caster) landed.accept(caster, spawn, pos);
    }

    private Vector3f color() { int rgb = rgb(); return new Vector3f((rgb >> 16 & 0xFF) / 255F, (rgb >> 8 & 0xFF) / 255F, (rgb & 0xFF) / 255F); }

    private double jitter(double spread) { return (random.nextDouble() - 0.5) * 2 * spread; }
}
