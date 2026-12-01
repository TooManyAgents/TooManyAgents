package toomanyagents.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Mixin;
//? if >=26.3 {
import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.DevelopmentClient;
//?}

/** A test client without the desktop's focus leaves the real pointer where it is. See DevelopmentClient.leavesMouse. */
@Mixin(InputConstants.class)
abstract class DevelopmentMouseMixin {
    //? if >=26.3 {
    @Inject(method = {"grabMouse", "releaseMouse"}, at = @At("HEAD"), cancellable = true)
    private static void leaveMouse(Window window, double x, double y, CallbackInfo info) {
        if (DevelopmentClient.leavesMouse()) info.cancel();
    }
    //?}
}
