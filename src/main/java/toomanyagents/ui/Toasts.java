package toomanyagents.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

/** The corner notice for something that failed away from where it was asked. */
public final class Toasts {
    private Toasts() {}

    /** Replaces the notice showing with title and its reason wrapped beneath, so a long one stays on screen. */
    public static void show(String title, String reason) {
        var minecraft = Minecraft.getInstance();
        var id = SystemToast.SystemToastId.PERIODIC_NOTIFICATION;
        Component message = reason.isBlank() ? null : Component.literal(reason);
        //? if >=26.3 {
        SystemToast.addOrUpdate(minecraft.gui.toastManager(), id, Component.literal(title), message);
        //?} else {
        /*// Only a multiline toast wraps here.
        var toasts = minecraft.getToasts();
        SystemToast.forceHide(toasts, id);
        toasts.addToast(message == null ? new SystemToast(id, Component.literal(title), null) : SystemToast.multiline(minecraft, id, Component.literal(title), message));
        *///?}
    }
}
