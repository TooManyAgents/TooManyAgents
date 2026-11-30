package toomanyagents.mixin;

import net.minecraft.client.KeyboardHandler;
//? if >=26.3 {
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
//?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.screens.ScreenInput;

/** Esc ends agent locating or the area view before the game sees it, and in typing mode text goes to the screen. */
@Mixin(KeyboardHandler.class)
abstract class ScreenTypingMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    //? if >=26.3 {
    private void typeOnScreen(long window, int action, KeyEvent event, CallbackInfo info) {
        int key = event.key();
    //?} else {
    /*private void typeOnScreen(long window, int key, int scanCode, int action, int modifiers, CallbackInfo info) {
    *///?}
        // Esc ends locating first, whose hint is the upper one, then the areas.
        if (toomanyagents.ui.AgentLocator.keyPress(key, action) || toomanyagents.ui.SurveyMode.keyPress(key, action)) info.cancel();
    }

    @Inject(method = "charTyped", at = @At("HEAD"), cancellable = true)
    //? if >=26.3 {
    private void typeTextOnScreen(long window, CharacterEvent event, CallbackInfo info) {
        if (ScreenInput.charTyped(event.codepoint(), 0)) info.cancel();
    }
    //?} else {
    /*private void typeTextOnScreen(long window, int codePoint, int modifiers, CallbackInfo info) {
        if (ScreenInput.charTyped(codePoint, modifiers)) info.cancel();
    }
    *///?}
}
