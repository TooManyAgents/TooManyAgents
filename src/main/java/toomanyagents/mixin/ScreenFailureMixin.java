package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.ReportedException;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import toomanyagents.ui.ScreenFailures;
//? if >=26.3 {
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.injection.At;
//?}

/**
 * The game runs a screen's tick and its mouse and key handlers here, and crashes on anything they throw. On 26.3 each
 * input handler reports its own failure, so the handlers are wrapped whole; each target has only some of these methods.
 */
//? if >=26.3 {
@Mixin({MouseHandler.class, KeyboardHandler.class, Gui.class})
//?} else
/*@Mixin(Screen.class)*/
abstract class ScreenFailureMixin {
    //? if >=26.3 {
    @WrapMethod(method = "onButton", require = 0)
    private void closeOwnFailedScreen(long handle, MouseButtonInfo button, int action, Operation<Void> original) {
        try { original.call(handle, button, action); }
        catch (ReportedException failure) { if (!ScreenFailures.closed(failure.getReport().getTitle(), failure)) throw failure; }
    }

    @WrapMethod(method = "handleAccumulatedMovement", require = 0)
    private void closeOwnFailedScreen(Operation<Void> original) {
        try { original.call(); }
        catch (ReportedException failure) { if (!ScreenFailures.closed(failure.getReport().getTitle(), failure)) throw failure; }
    }

    @WrapMethod(method = "keyPress", require = 0)
    private void closeOwnFailedScreen(long handle, int action, KeyEvent event, Operation<Void> original) {
        try { original.call(handle, action, event); }
        catch (ReportedException failure) { if (!ScreenFailures.closed(failure.getReport().getTitle(), failure)) throw failure; }
    }

    @WrapMethod(method = "charTyped", require = 0)
    private void closeOwnFailedScreen(long handle, CharacterEvent event, Operation<Void> original) {
        try { original.call(handle, event); }
        catch (ReportedException failure) { if (!ScreenFailures.closed(failure.getReport().getTitle(), failure)) throw failure; }
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;tick()V"), require = 0)
    private void closeOwnFailedTick(Screen screen, Operation<Void> original) {
        try { original.call(screen); }
        catch (RuntimeException failure) { if (!ScreenFailures.closed("Ticking screen", failure)) throw failure; }
    }
    //?} else {
    /*@WrapMethod(method = "wrapScreenError", require = 0)
    private static void closeOwnFailedScreen(Runnable action, String doing, String screen, Operation<Void> original) {
        try { original.call(action, doing, screen); }
        catch (ReportedException failure) { if (!ScreenFailures.closed(doing, failure)) throw failure; }
    }
    *///?}
}
