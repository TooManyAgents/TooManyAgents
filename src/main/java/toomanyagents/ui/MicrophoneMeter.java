package toomanyagents.ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.Mth;
import toomanyagents.TooManyAgentsClientSettings;
import toomanyagents.audio.VoiceAudio;

/** How loud the microphone is, inside the sensitivity slider and on its scale: green to red while others would hear it, dark while not. */
final class MicrophoneMeter {
    private static final int GREEN = 0xFF35A83A, YELLOW = 0xFFE3BE2B, RED = 0xFFD0382B;
    // How fast the bar falls, in decibels a second, so that the eye can follow it.
    private static final float FALL = 45;

    private float shown = TooManyAgentsClientSettings.ANY_VOICE;
    private long drawnAt = System.currentTimeMillis();

    /** Draws it in a slider's place. The middle of the slider's handle is where it is set to, so that is where a level is too. */
    void draw(GuiGraphicsExtractor g, int x, int y, int width, int height) {
        long now = System.currentTimeMillis();
        shown = Math.max(VoiceAudio.get().micDecibels(), shown - FALL * (now - drawnAt) / 1000F);
        drawnAt = now;
        float level = Mth.inverseLerp(shown, TooManyAgentsClientSettings.ANY_VOICE, TooManyAgentsClientSettings.LOUD_VOICE);
        if (level <= 0) return;
        int inside = width - 2, reach = Math.min(inside, 3 + Math.round(level * (width - 8)));
        boolean heard = VoiceAudio.get().speaking();
        Draw.shape(g, shape -> {
            for (int i = 0; i < reach; i++) shape.fill(x + 1 + i, y + 1, x + 2 + i, y + height - 1, color(i / (float) inside, heard ? 1 : 0.4F));
        });
    }

    private static int color(float at, float bright) {
        int from = at < 0.5F ? GREEN : YELLOW, to = at < 0.5F ? YELLOW : RED, color = 0xFF;
        for (int shift = 16; shift >= 0; shift -= 8)
            color = color << 8 | Math.round(Mth.lerp(at * 2 % 1, from >> shift & 0xFF, to >> shift & 0xFF) * bright);
        return color;
    }
}
