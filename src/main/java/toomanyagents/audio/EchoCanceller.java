package toomanyagents.audio;

import dev.onvoid.webrtc.media.audio.AudioProcessing;
import dev.onvoid.webrtc.media.audio.AudioProcessingConfig;
import dev.onvoid.webrtc.media.audio.AudioProcessingStreamConfig;

/**
 * Takes what the speakers play out of what the microphone hears, so a voice doesn't hear itself and stop: WebRTC's
 * echo canceller, the one browsers use, with its noise suppression and gain control.
 * Fed 10 ms frames of 48 kHz mono PCM, what is played and what is heard, each as it happens. One thread.
 */
final class EchoCanceller implements AutoCloseable {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    // The library failed to load. A class that fails to load stays failed until the game restarts.
    private static volatile boolean broken;

    private final AudioProcessing processing = new AudioProcessing();
    private final AudioProcessingStreamConfig mono = new AudioProcessingStreamConfig(VoiceAudio.RATE, 1);
    private final byte[] cleaned = new byte[VoiceAudio.FRAME_BYTES], unused = new byte[VoiceAudio.FRAME_BYTES];

    /** A canceller, or null when its library isn't downloaded or doesn't load on this computer. */
    static EchoCanceller open() {
        if (broken || EchoLibrary.state() != EchoLibrary.State.READY) return null;
        try {
            // Loaded where it was downloaded to, not from a JAR.
            System.setProperty("webrtc.java.library.dir", EchoLibrary.folder().toString());
            return new EchoCanceller();
        } catch (RuntimeException | LinkageError failure) {
            broken = true;
            LOG.warn("Echo cancellation is unavailable: its library did not load", failure);
            return null;
        }
    }

    /** Whether the downloaded library failed to load here. */
    static boolean broken() { return broken; }

    private EchoCanceller() {
        var config = new AudioProcessingConfig();
        config.echoCanceller.enabled = true;
        config.highPassFilter.enabled = true;
        config.noiseSuppression.enabled = true;
        // A game is played beside a keyboard and its fans.
        config.noiseSuppression.level = AudioProcessingConfig.NoiseSuppression.Level.HIGH;
        config.gainControllerDigital.enabled = true;
        config.gainControllerDigital.adaptiveDigital.enabled = true;
        processing.applyConfig(config);
    }

    /** A frame on its way to the speakers. */
    void played(byte[] frame) { processing.processReverseStream(frame, mono, mono, unused); }

    /** A frame from the microphone, cleaned in place. */
    void heard(byte[] frame) {
        processing.processStream(frame, mono, mono, cleaned);
        System.arraycopy(cleaned, 0, frame, 0, frame.length);
    }

    @Override public void close() { processing.dispose(); }
}
