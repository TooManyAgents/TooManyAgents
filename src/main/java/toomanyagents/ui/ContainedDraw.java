package toomanyagents.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import toomanyagents.Contained;

/**
 * Contained, for drawing. A draw that fails partway leaves behind the transforms it pushed and the clip and tint it set,
 * which would move, clip or tint whatever the game draws next.
 */
public final class ContainedDraw {
    private static int seen;
    private ContainedDraw() {}

    public static void register() {
        // A new frame starts unclipped and untinted after any failure, whichever listener or panel it was in.
        Contained.listen(RenderFrameEvent.Pre.class, event -> {
            if (seen == Contained.failures()) return;
            seen = Contained.failures();
            RenderSystem.disableScissor();
            RenderSystem.setShaderColor(1, 1, 1, 1);
        });
    }

    /** Runs a draw, and after a failure takes off the transforms it left on the stack. */
    public static void run(PoseStack pose, String doing, Runnable work) {
        var top = pose.last();
        try { work.run(); }
        catch (Exception | LinkageError | StackOverflowError failure) {
            while (pose.last() != top && !pose.clear()) pose.popPose();
            Contained.report(doing, failure);
        }
    }
}
