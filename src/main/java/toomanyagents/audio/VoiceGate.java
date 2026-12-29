package toomanyagents.audio;

import java.util.ArrayDeque;

/**
 * What an open microphone passes on: only voices, and only from the player's own level up. It opens a moment after a voice
 * starts, so the sound just before is kept and passed on first, and stays open through the pauses between words.
 * Fed 20 ms at a time. One thread.
 */
final class VoiceGate {
    // Low, since missing a word is worse than passing on a cough.
    private static final float VOICE = 0.2F;
    // In frames: how much is kept from before it opened, how long it stays open after, and how long ago the voice may
    // last have been loud enough, since it is judged a little later than it is heard.
    private static final int LEADING = 6, TRAILING = 25, LOUD = 5;

    private final VoiceDetector detector = new VoiceDetector();
    private final ArrayDeque<byte[]> before = new ArrayDeque<>();
    private int trailing, loud;

    /** Takes the next 20 ms, this loud at the microphone, and passes on what is due. */
    void hear(byte[] pcm, float decibels, float least, VoiceAudio.Microphone to) {
        loud = decibels >= least ? LOUD : Math.max(0, loud - 1);
        trailing = detector.hear(pcm) >= VOICE && loud > 0 ? TRAILING : Math.max(0, trailing - 1);
        before.add(pcm);
        if (!open()) { while (before.size() > LEADING) before.remove(); }
        else while (!before.isEmpty()) to.heard(before.remove());
    }

    boolean open() { return trailing > 0; }

    /** Closes it, for a microphone that was closed. */
    void reset() {
        detector.reset();
        before.clear();
        trailing = loud = 0;
    }
}
