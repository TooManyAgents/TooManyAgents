package toomanyagents.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.KubePacks;

/**
 * KubeJS, when the player has it: as the game finishes loading, agents' failing startup scripts come out just before
 * KubeJS acts on startup errors, which with its error screen off is to stop the game. Absent KubeJS, this does nothing.
 */
@Pseudo
@Mixin(targets = "dev.latvian.mods.kubejs.KubeJSModEventHandler")
abstract class KubeJSLaunchMixin {
    @Inject(method = "loadComplete0", at = @At(value = "INVOKE", target = "Ldev/latvian/mods/kubejs/util/UtilsJS;postModificationEvents()V", shift = At.Shift.AFTER),
        require = 0)
    private static void checkAgentScripts(CallbackInfo info) { KubePacks.launched(); }
}
