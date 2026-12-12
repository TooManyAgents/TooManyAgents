package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.ui.ScreenFailures;
//? if >=26.3 {
import java.util.Stack;
import net.minecraft.client.gui.Gui;
import org.joml.Matrix3x2f;
//?} else
//import net.minecraft.client.renderer.GameRenderer;

/** The game crashes on anything a screen throws while drawing. */
//? if >=26.3 {
@Mixin(Gui.class)
//?} else
//@Mixin(GameRenderer.class)
abstract class GameRendererScreenFailureMixin {
    //? if >=26.3 {
    //? if >=26.4 {
    @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/client/ClientHooks;extractScreen(Lnet/minecraft/client/gui/screens/Screen;Ljava/util/Stack;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"), require = 0)
    private void closeOwnScreenThatFailedToDraw(Screen screen, Stack<Screen> layers, GuiGraphicsExtractor graphics, Operation<Void> original) {
    //?} else {
    /*@WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/client/ClientHooks;extractScreen(Lnet/minecraft/client/gui/screens/Screen;Ljava/util/Stack;Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V"), require = 0)
    private void closeOwnScreenThatFailedToDraw(Screen screen, Stack<Screen> layers, GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, Operation<Void> original) {
    *///?}
        // The rest of the frame draws with these graphics, so a failure must not leave its transforms or clips on them.
        var pose = new Matrix3x2f(graphics.pose());
        var clip = graphics.peekScissorStack();
        try { original.call(screen, layers, graphics/*? if <26.4 {*//*, mouseX, mouseY, partialTick*//*?}*/); }
        catch (RuntimeException failure) {
            if (!ScreenFailures.closed("drawing", failure)) throw failure;
            graphics.pose().clear().set(pose);
            while (graphics.peekScissorStack() != null && graphics.peekScissorStack() != clip) graphics.disableScissor();
        }
    }
    //?} else {
    /*@WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/client/ClientHooks;drawScreen(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V"), require = 0)
    private void closeOwnScreenThatFailedToDraw(Screen screen, GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, Operation<Void> original) {
        try { original.call(screen, graphics, mouseX, mouseY, partialTick); }
        catch (RuntimeException failure) { if (!ScreenFailures.closed("drawing", failure)) throw failure; }
    }
    *///?}
}
