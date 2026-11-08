package toomanyagents.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import toomanyagents.TooManyAgentsClientSettings;
import toomanyagents.ui.OverheadAgentCards;
import toomanyagents.ui.RodCasting;

/** Outlines an agent armed for archiving, by the summoning rod or the quick key, until a second hit archives it or the wait runs out, and the agent hearing your voice. */
@Mixin(Minecraft.class)
abstract class MinecraftGlowMixin {
    @Inject(method = "shouldEntityAppearGlowing", at = @At("HEAD"), cancellable = true)
    private void armed(Entity entity, CallbackInfoReturnable<Boolean> info) {
        if (RodCasting.armed(entity)
            || TooManyAgentsClientSettings.get().listenerGlow() && entity.getUUID().equals(OverheadAgentCards.listener())) info.setReturnValue(true);
    }
}
