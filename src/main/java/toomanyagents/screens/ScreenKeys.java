package toomanyagents.screens;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonObject;
import toomanyagents.ui.Keys;

/** Keys go to Chromium through DevTools, since JCEF's AWT key translation is incomplete (notably modifiers on macOS). */
final class ScreenKeys {
    private static final int[] DIGITS = {InputConstants.KEY_0, InputConstants.KEY_1, InputConstants.KEY_2, InputConstants.KEY_3,
        InputConstants.KEY_4, InputConstants.KEY_5, InputConstants.KEY_6, InputConstants.KEY_7, InputConstants.KEY_8, InputConstants.KEY_9};
    private static final int[] NUMPAD = {InputConstants.KEY_NUMPAD0, InputConstants.KEY_NUMPAD1, InputConstants.KEY_NUMPAD2,
        InputConstants.KEY_NUMPAD3, InputConstants.KEY_NUMPAD4, InputConstants.KEY_NUMPAD5, InputConstants.KEY_NUMPAD6,
        InputConstants.KEY_NUMPAD7, InputConstants.KEY_NUMPAD8, InputConstants.KEY_NUMPAD9};
    private static final int[] FUNCTIONS = {InputConstants.KEY_F1, InputConstants.KEY_F2, InputConstants.KEY_F3, InputConstants.KEY_F4,
        InputConstants.KEY_F5, InputConstants.KEY_F6, InputConstants.KEY_F7, InputConstants.KEY_F8, InputConstants.KEY_F9,
        InputConstants.KEY_F10, InputConstants.KEY_F11, InputConstants.KEY_F12, InputConstants.KEY_F13, InputConstants.KEY_F14,
        InputConstants.KEY_F15, InputConstants.KEY_F16, InputConstants.KEY_F17, InputConstants.KEY_F18, InputConstants.KEY_F19,
        InputConstants.KEY_F20, InputConstants.KEY_F21, InputConstants.KEY_F22, InputConstants.KEY_F23, InputConstants.KEY_F24};

    private ScreenKeys() {}

    static void send(ScreenView view, int key, int scanCode, int action, int mods) {
        String code, value;
        int virtualKey, location = 0;
        int letter = key - InputConstants.KEY_A, digit = index(DIGITS, key), function = index(FUNCTIONS, key);
        if (letter >= 0 && letter < 26) {
            code = "Key" + (char) ('A' + letter);
            virtualKey = 'A' + letter;
        } else if (digit >= 0) {
            code = "Digit" + digit;
            virtualKey = '0' + digit;
        } else if (function >= 0) {
            code = "F" + (function + 1);
            virtualKey = 112 + function;
        } else {
            switch (key) {
                case InputConstants.KEY_SPACE -> { code = "Space"; virtualKey = 32; }
                case InputConstants.KEY_ESCAPE -> { code = "Escape"; virtualKey = 27; }
                case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> { code = key == InputConstants.KEY_RETURN ? "Enter" : "NumpadEnter"; virtualKey = 13; }
                case InputConstants.KEY_TAB -> { code = "Tab"; virtualKey = 9; }
                case InputConstants.KEY_BACKSPACE -> { code = "Backspace"; virtualKey = 8; }
                case InputConstants.KEY_DELETE -> { code = "Delete"; virtualKey = 46; }
                case InputConstants.KEY_INSERT -> { code = "Insert"; virtualKey = 45; }
                case InputConstants.KEY_HOME -> { code = "Home"; virtualKey = 36; }
                case InputConstants.KEY_END -> { code = "End"; virtualKey = 35; }
                case InputConstants.KEY_PAGEUP -> { code = "PageUp"; virtualKey = 33; }
                case InputConstants.KEY_PAGEDOWN -> { code = "PageDown"; virtualKey = 34; }
                case InputConstants.KEY_LEFT -> { code = "ArrowLeft"; virtualKey = 37; }
                case InputConstants.KEY_UP -> { code = "ArrowUp"; virtualKey = 38; }
                case InputConstants.KEY_RIGHT -> { code = "ArrowRight"; virtualKey = 39; }
                case InputConstants.KEY_DOWN -> { code = "ArrowDown"; virtualKey = 40; }
                case InputConstants.KEY_LSHIFT, InputConstants.KEY_RSHIFT -> { code = key == InputConstants.KEY_LSHIFT ? "ShiftLeft" : "ShiftRight"; virtualKey = 16; }
                case InputConstants.KEY_LCONTROL, InputConstants.KEY_RCONTROL -> { code = key == InputConstants.KEY_LCONTROL ? "ControlLeft" : "ControlRight"; virtualKey = 17; }
                case InputConstants.KEY_LALT, InputConstants.KEY_RALT -> { code = key == InputConstants.KEY_LALT ? "AltLeft" : "AltRight"; virtualKey = 18; }
                case Keys.KEY_LSUPER, Keys.KEY_RSUPER -> { code = key == Keys.KEY_LSUPER ? "MetaLeft" : "MetaRight"; virtualKey = 91; }
                case InputConstants.KEY_CAPSLOCK -> { code = "CapsLock"; virtualKey = 20; }
                case InputConstants.KEY_NUMLOCK -> { code = "NumLock"; virtualKey = 144; }
                case InputConstants.KEY_SCROLLLOCK -> { code = "ScrollLock"; virtualKey = 145; }
                case InputConstants.KEY_PAUSE -> { code = "Pause"; virtualKey = 19; }
                case InputConstants.KEY_PRINTSCREEN -> { code = "PrintScreen"; virtualKey = 44; }
                case Keys.KEY_MENU -> { code = "ContextMenu"; virtualKey = 93; }
                case InputConstants.KEY_SEMICOLON -> { code = "Semicolon"; virtualKey = 186; }
                case InputConstants.KEY_EQUALS -> { code = "Equal"; virtualKey = 187; }
                case InputConstants.KEY_COMMA -> { code = "Comma"; virtualKey = 188; }
                case InputConstants.KEY_MINUS -> { code = "Minus"; virtualKey = 189; }
                case InputConstants.KEY_PERIOD -> { code = "Period"; virtualKey = 190; }
                case InputConstants.KEY_SLASH -> { code = "Slash"; virtualKey = 191; }
                case InputConstants.KEY_GRAVE -> { code = "Backquote"; virtualKey = 192; }
                case InputConstants.KEY_LBRACKET -> { code = "BracketLeft"; virtualKey = 219; }
                case InputConstants.KEY_BACKSLASH -> { code = "Backslash"; virtualKey = 220; }
                case InputConstants.KEY_RBRACKET -> { code = "BracketRight"; virtualKey = 221; }
                case InputConstants.KEY_APOSTROPHE -> { code = "Quote"; virtualKey = 222; }
                case Keys.KEY_KP_DECIMAL -> { code = "NumpadDecimal"; virtualKey = 110; }
                case Keys.KEY_KP_DIVIDE -> { code = "NumpadDivide"; virtualKey = 111; }
                case InputConstants.KEY_MULTIPLY -> { code = "NumpadMultiply"; virtualKey = 106; }
                case Keys.KEY_KP_SUBTRACT -> { code = "NumpadSubtract"; virtualKey = 109; }
                case InputConstants.KEY_ADD -> { code = "NumpadAdd"; virtualKey = 107; }
                case InputConstants.KEY_NUMPADEQUALS -> { code = "NumpadEqual"; virtualKey = 187; }
                default -> {
                    int numpad = index(NUMPAD, key);
                    if (numpad < 0) return;
                    code = "Numpad" + numpad;
                    virtualKey = 96 + numpad;
                }
            }
        }
        value = switch (virtualKey) {
            case 16 -> "Shift";
            case 17 -> "Control";
            case 18 -> "Alt";
            case 91 -> "Meta";
            case 32 -> " ";
            default -> code;
        };
        //? if >=26.3 {
        String name = keyName(key);
        //?} else
        //String name = org.lwjgl.glfw.GLFW.glfwGetKeyName(key, scanCode);
        if (name != null) value = (mods & Keys.MOD_SHIFT) != 0 ? name.toUpperCase(java.util.Locale.ROOT) : name;
        if (key == InputConstants.KEY_LSHIFT || key == InputConstants.KEY_LCONTROL || key == InputConstants.KEY_LALT || key == Keys.KEY_LSUPER) location = 1;
        if (key == InputConstants.KEY_RSHIFT || key == InputConstants.KEY_RCONTROL || key == InputConstants.KEY_RALT || key == Keys.KEY_RSUPER) location = 2;
        if (code.startsWith("Numpad")) location = 3;
        int modifiers = ((mods & Keys.MOD_ALT) != 0 ? 1 : 0) | ((mods & InputConstants.MOD_CONTROL) != 0 ? 2 : 0)
            | ((mods & Keys.MOD_SUPER) != 0 ? 4 : 0) | ((mods & Keys.MOD_SHIFT) != 0 ? 8 : 0);
        var params = new JsonObject();
        params.addProperty("type", action == InputConstants.RELEASE ? "keyUp" : virtualKey == 13 ? "keyDown" : "rawKeyDown");
        if (virtualKey == 13 && action != InputConstants.RELEASE) params.addProperty("text", "\r");
        params.addProperty("code", code);
        params.addProperty("key", value);
        params.addProperty("windowsVirtualKeyCode", virtualKey);
        params.addProperty("modifiers", modifiers);
        params.addProperty("location", location == 3 ? 0 : location);
        params.addProperty("isKeypad", location == 3);
        params.addProperty("autoRepeat", action == InputConstants.REPEAT);
        // On macOS the browser, not the page, turns a shortcut into an editing command, so a synthetic key names its own.
        // The page sees the key first and can cancel the command, as a canvas app's undo does.
        String command = !net.minecraft.client.input.InputQuirks.ON_OSX || action == InputConstants.RELEASE || (mods & Keys.MOD_SUPER) == 0 ? null : switch (key) {
            case InputConstants.KEY_A -> "selectAll";
            case InputConstants.KEY_Z -> (mods & Keys.MOD_SHIFT) != 0 ? "redo" : "undo";
            case InputConstants.KEY_Y -> "redo";
            default -> null;
        };
        if (command != null) {
            var commands = new com.google.gson.JsonArray();
            commands.add(command);
            params.add("commands", commands);
        }
        view.playerInput("Input.dispatchKeyEvent", params);
    }

    static boolean function(int key) { return index(FUNCTIONS, key) >= 0; }

    /** The key's place in keys, or -1. */
    private static int index(int[] keys, int key) {
        for (int i = 0; i < keys.length; i++) if (keys[i] == key) return i;
        return -1;
    }

    //? if >=26.3 {
    /** A printable key's name as GLFW gave it: what it types unshifted on this layout, or a keypad key's character. Null for the others. */
    private static String keyName(int key) {
        int numpad = index(NUMPAD, key);
        if (numpad >= 0) return String.valueOf(numpad);
        if (key == Keys.KEY_KP_DECIMAL) return ".";
        if (key == Keys.KEY_KP_DIVIDE) return "/";
        if (key == InputConstants.KEY_MULTIPLY) return "*";
        if (key == Keys.KEY_KP_SUBTRACT) return "-";
        if (key == InputConstants.KEY_ADD) return "+";
        if (key == InputConstants.KEY_NUMPADEQUALS) return "=";
        int typed = org.lwjgl.sdl.SDLKeyboard.SDL_GetKeyFromScancode(key, (short) 0, false);
        return typed > ' ' && typed != 0x7F && (typed & org.lwjgl.sdl.SDLKeycode.SDLK_SCANCODE_MASK) == 0 ? Character.toString(typed) : null;
    }
    //?}

    /** Puts text in as one edit, however long, without any key. */
    static void insert(ScreenView view, String text) {
        var params = new JsonObject();
        params.addProperty("text", text);
        view.playerInput("Input.insertText", params);
    }

    static void text(ScreenView view, String text) {
        // Half a surrogate pair is no character, and Chromium refuses it.
        if (text.length() == 1 && Character.isSurrogate(text.charAt(0))) return;
        // Chromium's char event rejects supplementary Unicode; IME-style insertion handles those code points.
        if (text.length() > 1) {
            insert(view, text);
            return;
        }
        var params = new JsonObject();
        params.addProperty("type", "char");
        params.addProperty("key", text);
        params.addProperty("text", text);
        params.addProperty("unmodifiedText", text);
        view.playerInput("Input.dispatchKeyEvent", params);
    }
}
