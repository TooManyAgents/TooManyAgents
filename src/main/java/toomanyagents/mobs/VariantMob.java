package toomanyagents.mobs;

import java.util.List;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.SpawnGroupData;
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

/** A mob that is one of its variants (Mobs.variants), each as likely as the others, picked as it spawns and kept. */
abstract class VariantMob extends PathfinderMob {
    private static final EntityDataAccessor<String> VARIANT = SynchedEntityData.defineId(VariantMob.class, EntityDataSerializers.STRING);
    private final List<String> variants = Mobs.variants(EntityType.getKey(getType()).getPath());

    VariantMob(EntityType<? extends VariantMob> type, Level level) {
        super(type, level);
    }

    /** Its variant's name: its mob's first when it was never given one, or one this game doesn't have. */
    String variant() {
        String variant = entityData.get(VARIANT);
        return variants.contains(variant) ? variant : variants.getFirst();
    }

    // A name this game doesn't have is kept, for a game that does.
    private String saved() {
        String variant = entityData.get(VARIANT);
        return variant.isEmpty() ? variant() : variant;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(VARIANT, "");
    }

    @Override
    public @Nullable SpawnGroupData finalizeSpawn(ServerLevelAccessor level, DifficultyInstance difficulty,
            /*? if >=1.21.2 {*/EntitySpawnReason/*?} else {*//*MobSpawnType*//*?}*/ reason, @Nullable SpawnGroupData group) {
        entityData.set(VARIANT, variants.get(level.getRandom().nextInt(variants.size())));
        return super.finalizeSpawn(level, difficulty, reason, group);
    }

    //? if >=1.21.6 {
    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        if (!saved().isEmpty()) output.putString("variant", saved());
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        entityData.set(VARIANT, input.getStringOr("variant", ""));
    }
    //?} else {
    /*@Override
    public void addAdditionalSaveData(CompoundTag output) {
        super.addAdditionalSaveData(output);
        if (!saved().isEmpty()) output.putString("variant", saved());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag input) {
        super.readAdditionalSaveData(input);
        entityData.set(VARIANT, input.getString("variant"));
    }
    *///?}
}
