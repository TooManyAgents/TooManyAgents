package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.ui.ScreenFailures;

/** The game crashes on anything a screen throws while drawing. */
@Mixin(GameRenderer.class)
abstract class GameRendererScreenFailureMixin {
    @WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/client/ClientHooks;drawScreen(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V"), require = 0)
    private void closeOwnScreenThatFailedToDraw(Screen screen, GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, Operation<Void> original) {
        try { original.call(screen, graphics, mouseX, mouseY, partialTick); }
        catch (RuntimeException failure) { if (!ScreenFailures.closed("drawing", failure)) throw failure; }
    }
}
