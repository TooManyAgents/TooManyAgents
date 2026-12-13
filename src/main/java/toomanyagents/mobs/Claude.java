package toomanyagents.mobs;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.PanicGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import org.jetbrains.annotations.Nullable;
//? if >=1.21.2 {
import net.minecraft.world.entity.EntitySpawnReason;
//?} else
//import net.minecraft.world.entity.MobSpawnType;
//? if >=1.21.6 {
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
//?} else
//import net.minecraft.nbt.CompoundTag;

/**
 * A humanoid Claude with the spark around its face, grown up or a baby. On its own it wanders like a passive animal;
 * as an agent body its agent moves it. A grown-up one is as likely to spawn in its suit as in its everyday clothes.
 */
public final class Claude extends PathfinderMob {
    private static final EntityDataAccessor<Integer> VARIANT = SynchedEntityData.defineId(Claude.class, EntityDataSerializers.INT);
    private static final int SUIT = 1;

    Claude(EntityType<? extends Claude> type, Level level) {
        super(type, level);
    }

    boolean suit() {
        return entityData.get(VARIANT) == SUIT;
    }

    // Only the grown-up one has variants, so Small Claude saves none.
    private boolean dresses() {
        return getType() == Mobs.CLAUDE.get();
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(VARIANT, 0);
    }

    @Override
    public @Nullable SpawnGroupData finalizeSpawn(ServerLevelAccessor level, DifficultyInstance difficulty,
            /*? if >=1.21.2 {*/EntitySpawnReason/*?} else {*//*MobSpawnType*//*?}*/ reason, @Nullable SpawnGroupData group) {
        if (dresses()) entityData.set(VARIANT, level.getRandom().nextInt(2));
        return super.finalizeSpawn(level, difficulty, reason, group);
    }

    //? if >=1.21.6 {
    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        if (dresses()) output.putInt("Variant", entityData.get(VARIANT));
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        entityData.set(VARIANT, input.getIntOr("Variant", 0) == SUIT ? SUIT : 0);
    }
    //?} else {
    /*@Override
    public void addAdditionalSaveData(CompoundTag output) {
        super.addAdditionalSaveData(output);
        if (dresses()) output.putInt("Variant", entityData.get(VARIANT));
    }

    @Override
    public void readAdditionalSaveData(CompoundTag input) {
        super.readAdditionalSaveData(input);
        entityData.set(VARIANT, input.getInt("Variant") == SUIT ? SUIT : 0);
    }
    *///?}

    // Agent bodies are NoAI, so these only run for Claudes spawned as ordinary mobs.
    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new PanicGoal(this, 1.4));
        goalSelector.addGoal(5, new WaterAvoidingRandomStrollGoal(this, 1.0));
        goalSelector.addGoal(6, new LookAtPlayerGoal(this, Player.class, 6));
        goalSelector.addGoal(7, new RandomLookAroundGoal(this));
    }

    static AttributeSupplier.Builder attributes() {
        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 20).add(Attributes.MOVEMENT_SPEED, 0.25);
    }
}
