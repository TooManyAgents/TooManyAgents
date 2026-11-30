package toomanyagents.ui;

//? if <26.3 {
/*import com.mojang.blaze3d.systems.RenderSystem;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
*///?}
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.GuiGraphicsExtractor;
//? if >=26.3
import org.joml.Matrix3x2f;
import toomanyagents.Contained;

/**
 * Contained, for drawing. A draw that fails partway leaves behind the transforms it pushed and the clip and tint it set,
 * which would move, clip or tint whatever the game draws next.
 */
public final class ContainedDraw {
    //? if <26.3
    /*private static int seen;*/
    private ContainedDraw() {}

    public static void register() {
        //? if >=26.3 {
        // Every frame draws the GUI with fresh graphics, so a failure's clip ends with its frame.
        //?} else {
        /*// A new frame starts unclipped and untinted after any failure, whichever listener or panel it was in.
        Contained.listen(RenderFrameEvent.Pre.class, event -> {
            if (seen == Contained.failures()) return;
            seen = Contained.failures();
            RenderSystem.disableScissor();
            RenderSystem.setShaderColor(1, 1, 1, 1);
        });
        *///?}
    }

    /** Runs a draw, and after a failure takes off the transforms it left on the stack. */
    public static void run(PoseStack pose, String doing, Runnable work) {
        var top = pose.last();
        try { work.run(); }
        catch (Exception | LinkageError | StackOverflowError failure) {
            while (pose.last() != top && !pose./*? if >=26.3 {*/isEmpty()/*?} else {*//*clear()*//*?}*/) pose.popPose();
            Contained.report(doing, failure);
        }
    }

    /**
     * Runs a GUI draw, and after a failure takes off the transforms and clips it left. Call it where nothing has pushed
     * the pose yet, as in a HUD layer: a failure may return the pose to the bottom of its stack, with its transform on entry.
     */
    public static void run(GuiGraphicsExtractor g, String doing, Runnable work) {
        //? if >=26.3 {
        var saved = new Matrix3x2f(g.pose());
        var clip = g.peekScissorStack();
        try { work.run(); }
        catch (Exception | LinkageError | StackOverflowError failure) {
            g.pose().clear().set(saved);
            while (g.peekScissorStack() != null && g.peekScissorStack() != clip) g.disableScissor();
            Contained.report(doing, failure);
        }
        //?} else
        /*run(g.pose(), doing, work);*/
    }
}
