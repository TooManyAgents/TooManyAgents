package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import toomanyagents.Contained;

/**
 * A listener of ours that failed partway through drawing in the level, such as a name tag, leaves its transforms pushed,
 * and the game crashes when it finds them still there after drawing the level. They are dropped instead.
 */
@Mixin(LevelRenderer.class)
abstract class LevelRendererPoseMixin {
    @Unique private static int tooManyAgents$seen;

    @WrapMethod(method = "checkPoseStack", require = 0)
    private void dropTransformsLeftByFailedDraw(PoseStack pose, Operation<Void> original) {
        if (tooManyAgents$seen != Contained.failures()) {
            tooManyAgents$seen = Contained.failures();
            while (!pose./*? if >=26.3 {*/isEmpty/*?} else {*//*clear*//*?}*/()) pose.popPose();
        }
        original.call(pose);
    }
}
