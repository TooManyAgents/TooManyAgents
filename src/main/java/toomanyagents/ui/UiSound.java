package toomanyagents.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.Holder;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;

/** Sounds the interface plays to you alone. */
public final class UiSound {
    private UiSound() {}

    /** A button's click. */
    public static void click() { click(1); }

    /** A button's click at another pitch, such as voice input's start and end. */
    public static void click(float pitch) { play(SoundEvents.UI_BUTTON_CLICK, pitch, 0.25F); }

    static void play(SoundEvent sound, float pitch, float volume) { play(Holder.direct(sound), pitch, volume); }

    static void play(Holder<SoundEvent> sound, float pitch, float volume) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound/*? if <26.4 {*//*.value()*//*?}*/, pitch, volume));
    }
}
