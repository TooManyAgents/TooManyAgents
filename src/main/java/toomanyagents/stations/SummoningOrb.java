package toomanyagents.stations;

import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.ThrowableProjectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/** A summoning bow's cast: the charged arrow, burning with the bow's fire. It flies like an arrow drawn as far and summons an agent where it lands. */
public final class SummoningOrb extends ThrowableProjectile {
    private static final EntityDataAccessor<Integer> COLOR = SynchedEntityData.defineId(SummoningOrb.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> FULL = SynchedEntityData.defineId(SummoningOrb.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> SOUL = SynchedEntityData.defineId(SummoningOrb.class, EntityDataSerializers.BOOLEAN);
    /** Arrows fall out of range long before this. */
    private static final int LIFETIME = 120;
    /** Server thread: who cast it, the spawn request the bow cast, and the space it landed in. Tells the caster's client. */
    public static volatile Landed landed = (caster, spawn, pos) -> {};
    /** Any thread, on the hosting client: its player's cast landed, so it asks BB to spawn there. A guest's lands through BowCasting.landed. */
    public static volatile BiConsumer<String, BlockPos> summon = (spawn, pos) -> {};

    public interface Landed { void accept(ServerPlayer caster, String spawn, BlockPos pos); }

    private String spawn = "";

    SummoningOrb(EntityType<? extends SummoningOrb> type, Level level) { super(type, level); }

    public SummoningOrb(LivingEntity caster, int rgb, String spawn, float power, boolean soul) {
        //? if >=26.3 {
        super(Stations.SUMMONING_ORB.get(), caster.getX(), caster.getEyeY() - 0.1F, caster.getZ(), caster.level());
        setOwner(caster);
        //?} else
        /*super(Stations.SUMMONING_ORB.get(), caster, caster.level());*/
        entityData.set(COLOR, rgb);
        this.spawn = spawn;
        entityData.set(FULL, power >= 1);
        entityData.set(SOUL, soul);
        // As fast as an arrow from a vanilla bow drawn as far.
        shootFromRotation(caster, caster.getXRot(), caster.getYRot(), 0, power * 3.0F, 1.0F);
    }

    public int rgb() { return entityData.get(COLOR); }

    public boolean soul() { return entityData.get(SOUL); }

    @Override protected void defineSynchedData(SynchedEntityData.Builder builder) { builder.define(COLOR, 0xFFFFFF).define(FULL, false).define(SOUL, true); }

    @Override protected double getDefaultGravity() { return 0.05; }

    @Override public void tick() {
        super.tick();
        if (level().isClientSide()) toomanyagents.Contained.run("a summoning orb's trail", this::trail);
        else if (tickCount > LIFETIME) discard();
    }

    /** Fully drawn, like a vanilla arrow, it sheds crits along the step it moved, thrown back against its flight. */
    private void trail() {
        // Not yet, while they would still cloud the caster's view.
        if (tickCount < 3 || !entityData.get(FULL)) return;
        var motion = getDeltaMovement();
        for (int i = 0; i < 4; i++)
            level().addParticle(ParticleTypes.CRIT, xo + motion.x * i / 4, yo + motion.y * i / 4, zo + motion.z * i / 4, -motion.x, -motion.y + 0.2, -motion.z);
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
        // It breaks into its fire, and souls or smoke rise from where the agent will stand.
        server.sendParticles(soul() ? ParticleTypes.SOUL_FIRE_FLAME : ParticleTypes.FLAME, at.x, at.y, at.z, 18, 0.25, 0.15, 0.25, 0.04);
        server.sendParticles(soul() ? ParticleTypes.SOUL : ParticleTypes.LARGE_SMOKE, at.x, at.y + 0.2, at.z, 5, 0.3, 0.2, 0.3, 0.02);
        server.playSound(null, at.x, at.y, at.z, SoundEvents.EVOKER_PREPARE_SUMMON, SoundSource.PLAYERS, 1.0F, 1.0F);
        discard();
        if (getOwner() instanceof ServerPlayer caster) landed.accept(caster, spawn, pos);
    }
}
