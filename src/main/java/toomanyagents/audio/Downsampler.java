package toomanyagents.audio;

/** Makes 48 kHz sound 16 kHz, the rate speech recognition hears, taking out first what that rate can't hold. One thread. */
public final class Downsampler {
    private static final int SLOWER = 3;
    private static final float[] LOWPASS = new float[16 * SLOWER + 1];
    static {
        int middle = LOWPASS.length / 2;
        for (int i = 0; i < LOWPASS.length; i++) {
            double x = Math.PI * (i - middle) / SLOWER, taper = 0.5 + 0.5 * Math.cos(Math.PI * (i - middle) / (middle + 1));
            LOWPASS[i] = (float) ((x == 0 ? 1 : Math.sin(x) / x) * taper / SLOWER);
        }
    }

    private final float[] recent = new float[LOWPASS.length];
    private int at;

    /** The next 16-bit mono PCM, a whole number of three samples, as samples from -1 to 1. */
    public float[] hear(byte[] pcm) {
        var slower = new float[pcm.length / 2 / SLOWER];
        for (int i = 0; i < slower.length * SLOWER; i++) {
            recent[at] = VoiceAudio.sample(pcm, i) / 32768F;
            at = (at + 1) % recent.length;
            if (i % SLOWER != SLOWER - 1) continue;
            float sum = 0;
            for (int k = 0; k < recent.length; k++) sum += recent[(at + k) % recent.length] * LOWPASS[k];
            slower[i / SLOWER] = sum;
        }
        return slower;
    }

    void reset() {
        java.util.Arrays.fill(recent, 0);
        at = 0;
    }
}
