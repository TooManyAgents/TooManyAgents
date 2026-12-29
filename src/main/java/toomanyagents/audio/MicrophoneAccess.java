package toomanyagents.audio;

import net.minecraft.client.Minecraft;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.macosx.CoreFoundation;
import org.lwjgl.system.macosx.MacOSXLibrary;
import org.lwjgl.system.macosx.ObjCRuntime;
import org.slf4j.Logger;

/**
 * Whether macOS lets the game hear the microphone. Where it doesn't, the microphone still opens, but gives only silence.
 * macOS asks the player in the launcher's name, and never asks for a launcher that doesn't say it uses the microphone,
 * as Minecraft's own doesn't.
 */
public final class MicrophoneAccess {
    public static final String BLOCKED = "macOS is blocking the microphone";
    private static final String DENIED = "macOS is blocking the microphone. Allow your launcher under Privacy & Security, Microphone in System Settings, then restart Minecraft.";
    private static final String NEVER_ASKED = "This launcher can't use the microphone on a Mac. Use Prism Launcher to talk or dictate.";
    // macOS asks as the microphone first opens. Not asked after this long, it never will.
    private static final long ASKS_MS = 5_000, CHECK_MS = 1_000;
    // What macOS answers: AVAuthorizationStatus. Restricted, by a parent or company, is 1.
    private static final int NOT_ASKED = 0, ALLOWED = 3;
    private static final Logger LOG = com.mojang.logging.LogUtils.getLogger();

    // Since when the microphone has been tried with the game's window in front, or 0 before.
    private static long triedAt;
    private static long checkedAt;
    private static boolean allowed = !net.minecraft.client.input.InputQuirks.ON_OSX;
    private static String problem = "";
    // The framework that knows, loaded once.
    private static MacOSXLibrary framework;
    // Stands in for macOS's answer in tests, or -1.
    private static int pretended = -1;

    private MicrophoneAccess() {}

    /** The microphone is being opened. */
    static synchronized void tried() { if (triedAt == 0) triedAt = System.currentTimeMillis(); }

    /** What the player can do about a blocked microphone, or empty while it isn't known to be blocked. */
    public static synchronized String problem() {
        long now = System.currentTimeMillis();
        if (allowed || triedAt == 0 || now - checkedAt < CHECK_MS) return problem;
        checkedAt = now;
        // While macOS is asking, its window is in front of the game's.
        if (!Minecraft.getInstance().isWindowActive()) triedAt = now;
        int answer = pretended >= 0 ? pretended : ask();
        allowed = answer == ALLOWED;
        problem = allowed ? "" : answer != NOT_ASKED ? DENIED : now - triedAt > ASKS_MS ? NEVER_ASKED : "";
        return problem;
    }

    /** For tests: macOS seems to have given this answer as the microphone opened; -1 asks it again. */
    public static synchronized void pretend(int answer) {
        pretended = answer;
        allowed = false;
        problem = "";
        checkedAt = 0;
        triedAt = answer < 0 ? 0 : System.currentTimeMillis();
    }

    /** [AVCaptureDevice authorizationStatusForMediaType: AVMediaTypeAudio], which never makes macOS ask the player. */
    private static int ask() {
        long audio = 0;
        try (var stack = MemoryStack.stackPush()) {
            if (framework == null) framework = MacOSXLibrary.create("/System/Library/Frameworks/AVFoundation.framework");
            audio = CoreFoundation.CFStringCreateWithCString(0, stack.ASCII("soun"), CoreFoundation.kCFStringEncodingUTF8);
            return (int) JNI.invokePPPP(ObjCRuntime.objc_getClass("AVCaptureDevice"), ObjCRuntime.sel_getUid("authorizationStatusForMediaType:"), audio,
                ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend"));
        } catch (RuntimeException | LinkageError failure) {
            LOG.warn("Could not ask macOS about the microphone", failure);
            return ALLOWED;
        } finally { if (audio != 0) CoreFoundation.CFRelease(audio); }
    }
}
