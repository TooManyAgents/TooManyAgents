package toomanyagents.audio;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Line;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import toomanyagents.TooManyAgentsClientSettings;

/** This computer's microphones, and the one the player chose, for talking and dictation alike. */
public final class Microphones {
    // What Java calls the system's default on macOS, Windows and Linux, which isn't a microphone of its own.
    private static final Set<String> DEFAULTS = Set.of("Default Audio Device", "Primary Sound Capture Driver", "default [default]");

    private Microphones() {}

    /** The names of those connected now. */
    public static List<String> names() {
        var names = new ArrayList<String>();
        for (var info : AudioSystem.getMixerInfo())
            if (!DEFAULTS.contains(info.getName()) && !names.contains(info.getName()) && records(info)) names.add(info.getName());
        return names;
    }

    /** The chosen microphone, or the system's default when none is chosen or it isn't connected, for the caller to open. */
    public static TargetDataLine line(AudioFormat format) throws LineUnavailableException {
        MicrophoneAccess.tried();
        String chosen = TooManyAgentsClientSettings.get().microphone();
        if (!chosen.isEmpty()) for (var info : AudioSystem.getMixerInfo())
            if (info.getName().equals(chosen) && records(info)) return (TargetDataLine) AudioSystem.getMixer(info).getLine(new DataLine.Info(TargetDataLine.class, format));
        return AudioSystem.getTargetDataLine(format);
    }

    private static boolean records(Mixer.Info info) { return AudioSystem.getMixer(info).isLineSupported(new Line.Info(TargetDataLine.class)); }
}
