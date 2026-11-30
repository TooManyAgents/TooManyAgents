package toomanyagents.screens;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonObject;
import org.lwjgl.glfw.GLFW;

/** Keys go to Chromium through DevTools, since JCEF's AWT key translation is incomplete (notably modifiers on macOS). */
final class ScreenKeys {
    private ScreenKeys() {}

    static void send(ScreenView view, int key, int scanCode, int action, int mods) {
        String code, value;
        int virtualKey = key, location = 0;
        if (key >= InputConstants.KEY_A && key <= InputConstants.KEY_Z) code = "Key" + (char) key;
        else if (key >= InputConstants.KEY_0 && key <= InputConstants.KEY_9) code = "Digit" + (char) key;
        else if (key >= InputConstants.KEY_F1 && key <= InputConstants.KEY_F24) {
            code = "F" + (key - InputConstants.KEY_F1 + 1);
            virtualKey = 112 + key - InputConstants.KEY_F1;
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
                case GLFW.GLFW_KEY_LEFT_SUPER, GLFW.GLFW_KEY_RIGHT_SUPER -> { code = key == GLFW.GLFW_KEY_LEFT_SUPER ? "MetaLeft" : "MetaRight"; virtualKey = 91; }
                case InputConstants.KEY_CAPSLOCK -> { code = "CapsLock"; virtualKey = 20; }
                case InputConstants.KEY_NUMLOCK -> { code = "NumLock"; virtualKey = 144; }
                case InputConstants.KEY_SCROLLLOCK -> { code = "ScrollLock"; virtualKey = 145; }
                case InputConstants.KEY_PAUSE -> { code = "Pause"; virtualKey = 19; }
                case InputConstants.KEY_PRINTSCREEN -> { code = "PrintScreen"; virtualKey = 44; }
                case GLFW.GLFW_KEY_MENU -> { code = "ContextMenu"; virtualKey = 93; }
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
                case GLFW.GLFW_KEY_KP_DECIMAL -> { code = "NumpadDecimal"; virtualKey = 110; }
                case GLFW.GLFW_KEY_KP_DIVIDE -> { code = "NumpadDivide"; virtualKey = 111; }
                case InputConstants.KEY_MULTIPLY -> { code = "NumpadMultiply"; virtualKey = 106; }
                case GLFW.GLFW_KEY_KP_SUBTRACT -> { code = "NumpadSubtract"; virtualKey = 109; }
                case InputConstants.KEY_ADD -> { code = "NumpadAdd"; virtualKey = 107; }
                case InputConstants.KEY_NUMPADEQUALS -> { code = "NumpadEqual"; virtualKey = 187; }
                default -> {
                    if (key < InputConstants.KEY_NUMPAD0 || key > InputConstants.KEY_NUMPAD9) return;
                    code = "Numpad" + (key - InputConstants.KEY_NUMPAD0);
                    virtualKey = 96 + key - InputConstants.KEY_NUMPAD0;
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
        String name = GLFW.glfwGetKeyName(key, scanCode);
        if (name != null) value = (mods & GLFW.GLFW_MOD_SHIFT) != 0 ? name.toUpperCase(java.util.Locale.ROOT) : name;
        if (key >= InputConstants.KEY_LSHIFT && key <= GLFW.GLFW_KEY_LEFT_SUPER) location = 1;
        if (key >= InputConstants.KEY_RSHIFT && key <= GLFW.GLFW_KEY_RIGHT_SUPER) location = 2;
        if (code.startsWith("Numpad")) location = 3;
        int modifiers = ((mods & GLFW.GLFW_MOD_ALT) != 0 ? 1 : 0) | ((mods & InputConstants.MOD_CONTROL) != 0 ? 2 : 0)
            | ((mods & GLFW.GLFW_MOD_SUPER) != 0 ? 4 : 0) | ((mods & GLFW.GLFW_MOD_SHIFT) != 0 ? 8 : 0);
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
        view.playerInput("Input.dispatchKeyEvent", params);
    }

    static void text(ScreenView view, String text) {
        // Half a surrogate pair is no character, and Chromium refuses it.
        if (text.length() == 1 && Character.isSurrogate(text.charAt(0))) return;
        var params = new JsonObject();
        // Chromium's char event rejects supplementary Unicode; IME-style insertion handles those code points.
        if (text.length() > 1) {
            params.addProperty("text", text);
            view.playerInput("Input.insertText", params);
            return;
        }
        params.addProperty("type", "char");
        params.addProperty("key", text);
        params.addProperty("text", text);
        params.addProperty("unmodifiedText", text);
        view.playerInput("Input.dispatchKeyEvent", params);
    }
}
