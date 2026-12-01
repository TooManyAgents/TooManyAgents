package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.ui.ScreenFailures;
//? if >=26.3 {
import net.minecraft.client.gui.Gui;
//?} else
//import net.minecraft.client.Minecraft;

/** A screen of ours that fails as it opens is closed again, and one that fails as it closes still closes. */
//? if >=26.3 {
@Mixin(Gui.class)
//?} else
//@Mixin(Minecraft.class)
abstract class MinecraftScreenFailureMixin {
    //? if >=26.3 {
    @WrapOperation(method = "setScreen", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;init(II)V"), require = 0)
    private void closeScreenThatFailedToOpen(Screen screen, int width, int height, Operation<Void> original) {
        try { original.call(screen, width, height); }
    //?} else {
    /*@WrapOperation(method = "setScreen", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;init(Lnet/minecraft/client/Minecraft;II)V"), require = 0)
    private void closeScreenThatFailedToOpen(Screen screen, Minecraft client, int width, int height, Operation<Void> original) {
        try { original.call(screen, client, width, height); }
    *///?}
        catch (RuntimeException failure) { if (!ScreenFailures.closed("opening", failure)) throw failure; }
    }

    @WrapOperation(method = "setScreen", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;removed()V"), require = 0)
    private void finishClosingFailedScreen(Screen screen, Operation<Void> original) {
        try { original.call(screen); }
        catch (RuntimeException failure) { if (!ScreenFailures.removed(failure)) throw failure; }
    }
}
