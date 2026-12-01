package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import toomanyagents.KeyboardModifiers;
import toomanyagents.screens.ScreenInput;
import toomanyagents.ui.AgentKey;
//? if >=26.3
import net.minecraft.client.input.KeyEvent;

@Mixin(KeyboardHandler.class)
abstract class KeyboardHandlerMixin {
    //? if >=26.3 {
    @WrapMethod(method = "keyPress")
    private void dispatchWithModifiers(long window, int action, KeyEvent event, Operation<Void> original) {
        int key = event.key(), scanCode = event.keycode(), modifiers = event.modifiers();
        Runnable vanilla = () -> original.call(window, action, event);
    //?} else {
    /*@WrapMethod(method = "keyPress")
    private void dispatchWithModifiers(long window, int key, int scanCode, int action, int modifiers, Operation<Void> original) {
        Runnable vanilla = () -> original.call(window, key, scanCode, action, modifiers);
    *///?}
        AgentKey.track(window, key, scanCode, action);
        // An open screen owns the keyboard before any game shortcut can see it.
        if (ScreenInput.keyPress(key, scanCode, action, modifiers)) return;
        if (AgentKey.keyPress(window, key, scanCode, action)) return;
        if (!net.minecraft.client.input.InputQuirks.ON_OSX) {
            vanilla.run();
            return;
        }
        Integer previous = KeyboardModifiers.CURRENT.get();
        KeyboardModifiers.CURRENT.set(modifiers);
        try {
            vanilla.run();
        } finally {
            if (previous == null) KeyboardModifiers.CURRENT.remove();
            else KeyboardModifiers.CURRENT.set(previous);
        }
    }
}
