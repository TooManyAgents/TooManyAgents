package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
//? if >=26.1
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
//? if <26.1
/*import net.minecraft.core.Direction;*/
import net.minecraft.world.entity.EntityType;
//? if >=26.2
import net.minecraft.world.entity.EntityTypes;
//? if <26.1
/*import net.minecraft.world.entity.LivingEntity;*/
import net.minecraft.world.entity.Pose;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import toomanyagents.mobs.Mobs;

/** Lays an animal down in the middle of its bed with its head to the pillow, for those AnimalsSleepMixin keeps from vanilla's pose. */
@Mixin(LivingEntityRenderer.class)
abstract class AnimalsInBedMixin {
    //? if >=26.1 {
    @WrapMethod(method = "setupRotations")
    private void layDown(LivingEntityRenderState state, PoseStack pose, float yaw, float scale, Operation<Void> original) {
        var bed = state.hasPose(Pose.SLEEPING) ? null : state.bedOrientation;
        original.call(state, pose, bed == null ? yaw : bed.toYRot(), scale);
        if (bed != null) lie(pose, state.entityType, state.boundingBoxWidth / scale, state.boundingBoxHeight / scale, scale);
    }
    //?} else {
    /*@WrapMethod(method = "setupRotations")
    private void layDown(LivingEntity mob, PoseStack pose, float bob, float yaw, float partialTick, float scale, Operation<Void> original) {
        // NeoForge answers UP for someone who isn't in a bed.
        var facing = mob.getBedOrientation();
        var bed = mob.hasPose(Pose.SLEEPING) || facing == Direction.UP ? null : facing;
        original.call(mob, pose, bob, bed == null ? yaw : bed.toYRot(), partialTick, scale);
        if (bed != null) lie(pose, mob.getType(), mob.getBbWidth() / scale, mob.getBbHeight() / scale, scale);
    }
    *///?}

    @Unique
    private static void lie(PoseStack pose, EntityType<?> type, float width, float height, float scale) {
        // A sleeper is kept over the pillow, an eighth of a block above the mattress.
        pose.translate(0, -0.125F / scale, 0.5F / scale);
        if (type == Mobs.CLAWD.get()) {
            // On its back, its eyes to the ceiling.
            turn(pose, Axis.YP, 180);
            pose.translate(0, 0.25F, 0.2F - height / 2);
            turn(pose, Axis.XP, 90);
        } else if (type == EntityTypes.PIG || type == EntityTypes.PANDA) {
            pose.translate(0, height, 0);
            turn(pose, Axis.ZP, 180);
        } else if (type == EntityTypes.CHICKEN) {
            // Its legs go into the mattress, as if tucked under it.
            pose.translate(0, -0.3F, 0);
        } else if (type != EntityTypes.CAT && type != EntityTypes.FOX && type != EntityTypes.PARROT && type != EntityTypes.BEE && width < height * 1.2F) {
            // On its side. A body is narrower than its box, and no animal's is much wider than a cow's.
            pose.translate(0, Math.min(width * 0.4F, 0.36F), 0);
            turn(pose, Axis.ZP, 90);
            pose.translate(0, -height / 2, 0);
        }
    }

    @Unique
    private static void turn(PoseStack pose, Axis axis, float degrees) {
        //? if >=26.3 {
        pose.rotateDegrees(axis, degrees);
        //?} else
        //pose.mulPose(axis.rotationDegrees(degrees));
    }
}
