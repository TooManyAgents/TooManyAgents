package toomanyagents.mobs;

import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Mob;
//? if <1.21.2
//import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.control.FlyingMoveControl;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.PanicGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomFlyingGoal;
import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import toomanyagents.stations.Stations;

/**
 * A Wisp or an Elder Wisp. It flies and hovers as an allay does, but takes no items and doesn't dance. On its own
 * it wanders the air; as an agent body its agent moves it.
 */
public final class Wisp extends VariantMob {
    // The colours of the motes each variant sheds.
    private static final Map<String, int[]> MOTES = Map.of(
        "teal", new int[] {0xB4F7EC, 0x74EFDC, 0x3CBCE0},
        "fire", new int[] {0xFFE474, 0xFFB046, 0xFF7030},
        "coral", new int[] {0xFFC9B8, 0xFFAB91, 0xFF5A78},
        "azure", new int[] {0xC4E2FF, 0x97CFFE, 0xB58CFF},
        "moon", new int[] {0xDCEAF1, 0xB5D5E3, 0x9A9CD0});

    // Where its right and left hands are and were a tick ago, on a client.
    private final Vec3[] hands = new Vec3[2], handsBefore = new Vec3[2];

    // How far an Elder Wisp ducks under a low ceiling, from 0 to 1, and did a tick ago, on a client.
    private float duck, duckBefore;

    Wisp(EntityType<? extends Wisp> type, Level level) {
        super(type, level);
        moveControl = new FlyingMoveControl/*? if >=26.3 {*/<>/*?}*/(this, 20, true);
    }

    @Override
    protected PathNavigation createNavigation(Level level) {
        var navigation = new FlyingPathNavigation(this, level);
        navigation.setCanOpenDoors(false);
        navigation.setCanFloat(true);
        //? if >=1.21.2 {
        navigation.setRequiredPathLength(48);
        //?} else
        //navigation.setCanPassDoors(true);
        return navigation;
    }

    @Override
    public void travel(Vec3 input) {
        //? if >=26.3 {
        travelFlying(input, getSpeed());
        //?} else {
        /*if (isControlledByLocalInstance()) {
            boolean swims = isInWater() || isInLava();
            moveRelative(swims ? 0.02F : getSpeed(), input);
            move(MoverType.SELF, getDeltaMovement());
            setDeltaMovement(getDeltaMovement().scale(isInWater() ? 0.8F : isInLava() ? 0.5F : 0.91F));
        }
        calculateEntityAnimation(false);
        *///?}
    }

    @Override
    protected void checkFallDamage(/*? if <26.4 {*//*double height, *//*?}*/boolean onGround, BlockState state, BlockPos pos) {}

    @Override
    public boolean isFlapping() {
        return !onGround();
    }

    @Override
    protected void playStepSound(BlockPos pos, BlockState state) {}

    @Override
    protected SoundEvent getHurtSound(DamageSource source) {
        return SoundEvents.VEX_HURT;
    }

    @Override
    protected SoundEvent getDeathSound() {
        return SoundEvents.VEX_DEATH;
    }

    // A vex's voice, lower, and lower still for an Elder Wisp.
    @Override
    public float getVoicePitch() {
        return super.getVoicePitch() * (getType() == Mobs.WISP.get() ? 0.9F : 0.7F);
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (!level().isClientSide()) return;
        moveHands();
        duckBefore = duck;
        // Its hood reaches 0.3 blocks over its box.
        boolean low = getType() == Mobs.ELDER_WISP.get() && !level().noCollision(this, getBoundingBox().expandTowards(0, 0.35, 0));
        duck = Mth.approach(duck, low ? 1 : 0, 0.25F);
    }

    /** How far it ducks under a low ceiling this frame, from 0 to 1. */
    float duck(float partialTick) {
        return Mth.lerp(partialTick, duckBefore, duck);
    }

    private void moveHands() {
        boolean loose = getType() == Mobs.WISP.get();
        for (int i = 0; i < 2; i++) {
            int side = i == 0 ? -1 : 1;
            var offset = loose ? drift(side) : new Vec3(side * 0.38, 0.27, 0.1);
            var place = position().add(offset.yRot(-yBodyRot * Mth.DEG_TO_RAD));
            if (hands[i] == null) hands[i] = place;
            handsBefore[i] = hands[i];
            // A loose hand chases its place, so it falls behind in flight, one hand further than the other, but never far.
            var behind = hands[i].subtract(place).scale(loose ? i == 0 ? 0.73 : 0.8 : 0);
            hands[i] = place.add(behind.scale(Math.min(1, 1.2 / Math.max(1.2, behind.length()))));
            if (free(side) && !isInvisible()) shed(hands[i], hands[i].subtract(handsBefore[i]));
        }
    }

    // Where a loose hand is headed, from the wisp's feet as it faces south: round the wisp, opposite the other, low in front
    // and high behind so that it passes under the face. side: -1 for the right hand, 1 for the left.
    private Vec3 drift(int side) {
        float t = (tickCount + getId() * 37) * 0.05F, around = t * 1.1F + 0.6F * Mth.sin(t * 0.7F) + (side < 0 ? Mth.PI : 0);
        float tilt = 0.5F + 0.1F * Mth.sin(t * 0.43F), reach = 0.46F + 0.04F * Mth.sin(t * 1.7F + side), flight = Math.min(1, walkAnimation.speed());
        return new Vec3(Mth.cos(around) * reach * (1 - 0.4F * flight), 0.4F + Mth.sin(around) * Mth.sin(tilt) * reach,
            -Mth.sin(around) * Mth.cos(tilt) * reach - 0.12F * flight);
    }

    // Now and then leaves a mote of light where a hand is, more often the faster it moves.
    private void shed(Vec3 hand, Vec3 going) {
        if (random.nextFloat() > 0.15F * (0.04F + Math.min(0.5F, (float) going.length() * 2.2F))) return;
        var colors = MOTES.get(variant());
        var mote = ColorParticleOption.create(Stations.WISP_MOTE.get(), 0xFF000000 | colors[random.nextInt(colors.length)]);
        level().addParticle(mote, hand.x + stray(0.06), hand.y + stray(0.06), hand.z + stray(0.06),
            going.x * 0.15 + stray(0.004), going.y * 0.15 + stray(0.004), going.z * 0.15 + stray(0.004));
    }

    private double stray(double most) {
        return (random.nextDouble() * 2 - 1) * most;
    }

    private boolean free(int side) {
        return (getMainArm() == HumanoidArm.RIGHT == side < 0 ? getMainHandItem() : getOffhandItem()).isEmpty();
    }

    /**
     * Where a loose hand is this frame, in the model's pixels from the wisp's middle: y down and z behind. Null when it holds
     * something, belongs in a sleeve or hasn't moved yet. side: -1 for the right hand, 1 for the left.
     */
    @Nullable Vec3 looseHand(int side, float partialTick) {
        int i = side < 0 ? 0 : 1;
        if (hands[i] == null || getType() != Mobs.WISP.get() || !free(side)) return null;
        var from = handsBefore[i].lerp(hands[i], partialTick).subtract(getPosition(partialTick))
            .yRot(Mth.rotLerp(partialTick, yBodyRotO, yBodyRot) * Mth.DEG_TO_RAD);
        return new Vec3(from.x * 16, 7 - from.y * 16, -from.z * 16);
    }

    // Agent bodies are NoAI, so these only run for wisps spawned as ordinary mobs.
    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new PanicGoal(this, 2.5));
        goalSelector.addGoal(5, new WaterAvoidingRandomFlyingGoal(this, 1.0));
        goalSelector.addGoal(6, new LookAtPlayerGoal(this, Player.class, 6));
        goalSelector.addGoal(7, new RandomLookAroundGoal(this));
    }

    static AttributeSupplier.Builder attributes() {
        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 20).add(Attributes.FLYING_SPEED, 0.1F).add(Attributes.MOVEMENT_SPEED, 0.1F)
            /*? if <1.21.2 {*//*.add(Attributes.FOLLOW_RANGE, 48)*//*?}*/.add(Attributes.ATTACK_DAMAGE, 2);
    }
}
