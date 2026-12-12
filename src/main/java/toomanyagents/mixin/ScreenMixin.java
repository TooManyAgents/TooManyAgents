package toomanyagents.mixin;

import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
//? if >=26.4 {
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.ui.InventoryAgents;
//?}
//? if <26.3 {
/*import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.KeyboardModifiers;
*///?}

/**
 * On 1.21.1, a screen's shortcuts read the keystroke's own modifiers. 26.3's key events carry theirs, so it adds nothing there.
 * From 26.4, a chat docked beside a screen captures typed keys as the screen's own field would, so typing a space or an
 * arrow doesn't switch the screen to keyboard navigation.
 */
@Mixin(Screen.class)
abstract class ScreenMixin {
    //? if >=26.4 {
    @Inject(method = "isInputCaptured", at = @At("HEAD"), cancellable = true)
    private void paneTyping(CallbackInfoReturnable<Boolean> result) {
        if (InventoryAgents.typing((Screen) (Object) this)) result.setReturnValue(true);
    }
    //?}

    //? if <26.3 {
    /*@Inject(method = "hasControlDown", at = @At("HEAD"), cancellable = true)
    private static void commandFromKeystroke(CallbackInfoReturnable<Boolean> result) {
        Integer modifiers = KeyboardModifiers.CURRENT.get();
        // On macOS this method means Command. A missed release must not change later keystrokes.
        if (modifiers != null) result.setReturnValue((modifiers & GLFW.GLFW_MOD_SUPER) != 0);
    }
    *///?}
}
