package toomanyagents.ui;

//? if >=26.3 {
import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLKeycode;
import org.lwjgl.sdl.SDLScancode;
//?}
//? if >=1.21.9
import net.minecraft.client.KeyMapping;

/** Key constants 1.21.1's InputConstants lacks, the mod's controls category, and the GLFW numbers the development tools send, as this version's input. */
public final class Keys {
    //? if >=26.3 {
    public static final int MOD_SHIFT = InputConstants.MOD_SHIFT;
    public static final int MOD_ALT = InputConstants.MOD_ALT;
    public static final int MOD_SUPER = InputConstants.MOD_SUPER;
    public static final int KEY_LSUPER = InputConstants.KEY_LGUI;
    public static final int KEY_RSUPER = InputConstants.KEY_RGUI;
    public static final int KEY_MENU = SDLScancode.SDL_SCANCODE_APPLICATION, KEY_KP_DECIMAL = SDLScancode.SDL_SCANCODE_KP_PERIOD,
        KEY_KP_DIVIDE = SDLScancode.SDL_SCANCODE_KP_DIVIDE, KEY_KP_SUBTRACT = SDLScancode.SDL_SCANCODE_KP_MINUS;
    //?} else {
    /*public static final int MOD_SHIFT = org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT;
    public static final int MOD_ALT = org.lwjgl.glfw.GLFW.GLFW_MOD_ALT;
    public static final int MOD_SUPER = org.lwjgl.glfw.GLFW.GLFW_MOD_SUPER;
    public static final int KEY_LSUPER = org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_SUPER;
    public static final int KEY_RSUPER = org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT_SUPER;
    public static final int KEY_MENU = org.lwjgl.glfw.GLFW.GLFW_KEY_MENU, KEY_KP_DECIMAL = org.lwjgl.glfw.GLFW.GLFW_KEY_KP_DECIMAL,
        KEY_KP_DIVIDE = org.lwjgl.glfw.GLFW.GLFW_KEY_KP_DIVIDE, KEY_KP_SUBTRACT = org.lwjgl.glfw.GLFW.GLFW_KEY_KP_SUBTRACT;
    *///?}

    /** Where the mod's key mappings are listed in the controls screen. */
    //? if >=1.21.9 {
    public static final KeyMapping.Category CATEGORY = new KeyMapping.Category(net.minecraft.resources.Identifier.fromNamespaceAndPath("too_many_agents", "keys"));
    //?} else
    //public static final String CATEGORY = "Too Many Agents";

    private Keys() {}

    /** A GLFW key code, as the development tools send on every version, as this version's key, or -1 when it has none. */
    public static int glfwKey(int key) {
        //? if >=26.3 {
        return switch (key) {
            case 32 -> InputConstants.KEY_SPACE;
            case 39 -> InputConstants.KEY_APOSTROPHE;
            case 44 -> InputConstants.KEY_COMMA;
            case 45 -> InputConstants.KEY_MINUS;
            case 46 -> InputConstants.KEY_PERIOD;
            case 47 -> InputConstants.KEY_SLASH;
            case 48 -> InputConstants.KEY_0;
            case 49 -> InputConstants.KEY_1;
            case 50 -> InputConstants.KEY_2;
            case 51 -> InputConstants.KEY_3;
            case 52 -> InputConstants.KEY_4;
            case 53 -> InputConstants.KEY_5;
            case 54 -> InputConstants.KEY_6;
            case 55 -> InputConstants.KEY_7;
            case 56 -> InputConstants.KEY_8;
            case 57 -> InputConstants.KEY_9;
            case 59 -> InputConstants.KEY_SEMICOLON;
            case 61 -> InputConstants.KEY_EQUALS;
            case 65 -> InputConstants.KEY_A;
            case 66 -> InputConstants.KEY_B;
            case 67 -> InputConstants.KEY_C;
            case 68 -> InputConstants.KEY_D;
            case 69 -> InputConstants.KEY_E;
            case 70 -> InputConstants.KEY_F;
            case 71 -> InputConstants.KEY_G;
            case 72 -> InputConstants.KEY_H;
            case 73 -> InputConstants.KEY_I;
            case 74 -> InputConstants.KEY_J;
            case 75 -> InputConstants.KEY_K;
            case 76 -> InputConstants.KEY_L;
            case 77 -> InputConstants.KEY_M;
            case 78 -> InputConstants.KEY_N;
            case 79 -> InputConstants.KEY_O;
            case 80 -> InputConstants.KEY_P;
            case 81 -> InputConstants.KEY_Q;
            case 82 -> InputConstants.KEY_R;
            case 83 -> InputConstants.KEY_S;
            case 84 -> InputConstants.KEY_T;
            case 85 -> InputConstants.KEY_U;
            case 86 -> InputConstants.KEY_V;
            case 87 -> InputConstants.KEY_W;
            case 88 -> InputConstants.KEY_X;
            case 89 -> InputConstants.KEY_Y;
            case 90 -> InputConstants.KEY_Z;
            case 91 -> InputConstants.KEY_LBRACKET;
            case 92 -> InputConstants.KEY_BACKSLASH;
            case 93 -> InputConstants.KEY_RBRACKET;
            case 96 -> InputConstants.KEY_GRAVE;
            case 256 -> InputConstants.KEY_ESCAPE;
            case 257 -> InputConstants.KEY_RETURN;
            case 258 -> InputConstants.KEY_TAB;
            case 259 -> InputConstants.KEY_BACKSPACE;
            case 260 -> InputConstants.KEY_INSERT;
            case 261 -> InputConstants.KEY_DELETE;
            case 262 -> InputConstants.KEY_RIGHT;
            case 263 -> InputConstants.KEY_LEFT;
            case 264 -> InputConstants.KEY_DOWN;
            case 265 -> InputConstants.KEY_UP;
            case 266 -> InputConstants.KEY_PAGEUP;
            case 267 -> InputConstants.KEY_PAGEDOWN;
            case 268 -> InputConstants.KEY_HOME;
            case 269 -> InputConstants.KEY_END;
            case 280 -> InputConstants.KEY_CAPSLOCK;
            case 281 -> InputConstants.KEY_SCROLLLOCK;
            case 282 -> InputConstants.KEY_NUMLOCK;
            case 283 -> InputConstants.KEY_PRINTSCREEN;
            case 284 -> InputConstants.KEY_PAUSE;
            case 290 -> InputConstants.KEY_F1;
            case 291 -> InputConstants.KEY_F2;
            case 292 -> InputConstants.KEY_F3;
            case 293 -> InputConstants.KEY_F4;
            case 294 -> InputConstants.KEY_F5;
            case 295 -> InputConstants.KEY_F6;
            case 296 -> InputConstants.KEY_F7;
            case 297 -> InputConstants.KEY_F8;
            case 298 -> InputConstants.KEY_F9;
            case 299 -> InputConstants.KEY_F10;
            case 300 -> InputConstants.KEY_F11;
            case 301 -> InputConstants.KEY_F12;
            case 302 -> InputConstants.KEY_F13;
            case 303 -> InputConstants.KEY_F14;
            case 304 -> InputConstants.KEY_F15;
            case 305 -> InputConstants.KEY_F16;
            case 306 -> InputConstants.KEY_F17;
            case 307 -> InputConstants.KEY_F18;
            case 308 -> InputConstants.KEY_F19;
            case 309 -> InputConstants.KEY_F20;
            case 310 -> InputConstants.KEY_F21;
            case 311 -> InputConstants.KEY_F22;
            case 312 -> InputConstants.KEY_F23;
            case 313 -> InputConstants.KEY_F24;
            case 320 -> InputConstants.KEY_NUMPAD0;
            case 321 -> InputConstants.KEY_NUMPAD1;
            case 322 -> InputConstants.KEY_NUMPAD2;
            case 323 -> InputConstants.KEY_NUMPAD3;
            case 324 -> InputConstants.KEY_NUMPAD4;
            case 325 -> InputConstants.KEY_NUMPAD5;
            case 326 -> InputConstants.KEY_NUMPAD6;
            case 327 -> InputConstants.KEY_NUMPAD7;
            case 328 -> InputConstants.KEY_NUMPAD8;
            case 329 -> InputConstants.KEY_NUMPAD9;
            case 330 -> KEY_KP_DECIMAL;
            case 331 -> KEY_KP_DIVIDE;
            case 332 -> InputConstants.KEY_MULTIPLY;
            case 333 -> KEY_KP_SUBTRACT;
            case 334 -> InputConstants.KEY_ADD;
            case 335 -> InputConstants.KEY_NUMPADENTER;
            case 336 -> InputConstants.KEY_NUMPADEQUALS;
            case 340 -> InputConstants.KEY_LSHIFT;
            case 341 -> InputConstants.KEY_LCONTROL;
            case 342 -> InputConstants.KEY_LALT;
            case 343 -> InputConstants.KEY_LGUI;
            case 344 -> InputConstants.KEY_RSHIFT;
            case 345 -> InputConstants.KEY_RCONTROL;
            case 346 -> InputConstants.KEY_RALT;
            case 347 -> InputConstants.KEY_RGUI;
            case 348 -> KEY_MENU;
            default -> -1;
        };
        //?} else
        //return key;
    }

    /** GLFW modifier bits as this version's, each as its left-hand key. */
    public static int glfwModifiers(int modifiers) {
        //? if >=26.3 {
        return ((modifiers & 1) != 0 ? SDLKeycode.SDL_KMOD_LSHIFT : 0) | ((modifiers & 2) != 0 ? SDLKeycode.SDL_KMOD_LCTRL : 0)
            | ((modifiers & 4) != 0 ? SDLKeycode.SDL_KMOD_LALT : 0) | ((modifiers & 8) != 0 ? SDLKeycode.SDL_KMOD_LGUI : 0)
            | ((modifiers & 16) != 0 ? SDLKeycode.SDL_KMOD_CAPS : 0) | ((modifiers & 32) != 0 ? SDLKeycode.SDL_KMOD_NUM : 0);
        //?} else
        //return modifiers;
    }

    /** A GLFW mouse button (0 left, 1 right, 2 middle) as this version's. */
    public static int glfwButton(int button) {
        //? if >=26.3 {
        return switch (button) {
            case 0 -> InputConstants.MOUSE_BUTTON_LEFT;
            case 1 -> InputConstants.MOUSE_BUTTON_RIGHT;
            case 2 -> InputConstants.MOUSE_BUTTON_MIDDLE;
            default -> button + 1;
        };
        //?} else
        //return button;
    }

    //? if >=26.3 {
    /** The layout's key code for a key, which a real key event carries beside it. */
    public static int keycode(int key, int modifiers) {
        return SDLKeyboard.SDL_GetKeyFromScancode(key, (short) modifiers, true);
    }
    //?}
}
