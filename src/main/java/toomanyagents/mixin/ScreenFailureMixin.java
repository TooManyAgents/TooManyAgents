package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.ReportedException;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import toomanyagents.ui.ScreenFailures;

/** The game runs a screen's tick and its mouse and key handlers through here, and crashes on anything they throw. */
@Mixin(Screen.class)
abstract class ScreenFailureMixin {
    @WrapMethod(method = "wrapScreenError", require = 0)
    private static void closeOwnFailedScreen(Runnable action, String doing, String screen, Operation<Void> original) {
        try { original.call(action, doing, screen); }
        catch (ReportedException failure) { if (!ScreenFailures.closed(doing, failure)) throw failure; }
    }
}
