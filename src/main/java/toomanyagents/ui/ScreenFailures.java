package toomanyagents.ui;

//? if <26.3
/*import com.mojang.blaze3d.systems.RenderSystem;*/
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

/**
 * A failure in one of the mod's screens closes that screen and tells the player, where the game would crash. Failures
 * the mod had no part in stay the game's to report.
 */
public final class ScreenFailures {
    private static final Logger LOGGER = LogUtils.getLogger();
    private ScreenFailures() {}

    /** Whether the mod's code was running when this was thrown. */
    public static boolean ours(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            for (var frame : cause.getStackTrace()) if (frame.getClassName().startsWith("toomanyagents.")) return true;
        return false;
    }

    /** Closes the open screen after a failure of ours. False leaves the failure to the game. */
    public static boolean closed(String doing, Throwable failure) {
        if (!ours(failure)) return false;
        var client = Minecraft.getInstance();
        LOGGER.error("{} failed and was closed ({})", client.gui.screen() == null ? "A screen" : client.gui.screen().getClass().getName(), doing, failure);
        TrustWarning.failed(client.gui.screen());
        //? if <26.3 {
        /*// A draw that stopped halfway may have left these set, and they would clip or tint everything drawn after.
        RenderSystem.disableScissor();
        RenderSystem.setShaderColor(1, 1, 1, 1);
        *///?}
        try {
            // The server has a container open for a container screen and must hear that it closed.
            if (client.gui.screen() instanceof AbstractContainerScreen<?> && client.player != null) client.player.closeContainer();
            else if (client.gui.screen() != null) client.gui.setScreen(null);
        } catch (RuntimeException stuck) {
            // The game refuses to return to the world while leaving it. Whatever it shows next replaces the screen.
            LOGGER.error("Could not close the failed screen", stuck);
        }
        if (client.player != null) toomanyagents.Compat.tell(client.player, Component.literal("That screen hit an error and was closed. The error is in the game log."), false);
        return true;
    }

    /** A screen failing as it goes away is already closing: log it and let the game carry on. */
    public static boolean removed(Throwable failure) {
        if (!ours(failure)) return false;
        LOGGER.error("A screen failed while closing", failure);
        return true;
    }
}
