package toomanyagents;

import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.loading.FMLPaths;
//? if >=26.3 {
import org.lwjgl.sdl.SDLStdinc;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Rect;
import org.lwjgl.system.MemoryStack;
//?} else
//import org.lwjgl.glfw.GLFW;

/** A development client reopens where its window was when tools/dev last restarted or stopped it. */
final class DevelopmentWindow {
    private static final Path FILE = FMLPaths.GAMEDIR.get().resolve("too-many-agents/development-window.json");
    private static boolean restored;

    /** Before a managed shutdown. Fullscreen is Minecraft's own option and needs nothing here. */
    static void save() {
        var window = Minecraft.getInstance().getWindow();
        //? if >=26.3 {
        long handle = window.handle();
        if ((SDLVideo.SDL_GetWindowFlags(handle) & SDLVideo.SDL_WINDOW_FULLSCREEN) != 0) return;
        int x, y, width, height;
        try (var stack = MemoryStack.stackPush()) {
            var first = stack.mallocInt(1);
            var second = stack.mallocInt(1);
            SDLVideo.SDL_GetWindowPosition(handle, first, second);
            x = first.get(0); y = second.get(0);
            SDLVideo.SDL_GetWindowSize(handle, first, second);
            width = first.get(0); height = second.get(0);
        }
        boolean maximized = (SDLVideo.SDL_GetWindowFlags(handle) & SDLVideo.SDL_WINDOW_MAXIMIZED) != 0;
        try { JsonState.write(FILE, JsonState.object("x", x, "y", y, "width", width, "height", height, "maximized", maximized)); }
        //?} else {
        /*if (window.isFullscreen()) return;
        long handle = window.getWindow();
        int[] x = new int[1], y = new int[1], width = new int[1], height = new int[1];
        GLFW.glfwGetWindowPos(handle, x, y);
        GLFW.glfwGetWindowSize(handle, width, height);
        boolean maximized = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_MAXIMIZED) == GLFW.GLFW_TRUE;
        try { JsonState.write(FILE, JsonState.object("x", x[0], "y", y[0], "width", width[0], "height", height[0], "maximized", maximized)); }
        *///?}
        catch (Exception failure) { LogUtils.getLogger().warn("Could not save the development window", failure); }
    }

    static void restore() {
        if (restored) return;
        restored = true;
        // 26.3 slows a window nobody has touched for a while to 10 frames a second, which a test client always is.
        //? if >=26.3
        if (DevelopmentWorld.ENABLED) Minecraft.getInstance().options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
        var window = Minecraft.getInstance().getWindow();
        //? if >=26.3 {
        long handle = window.handle();
        if ((SDLVideo.SDL_GetWindowFlags(handle) & SDLVideo.SDL_WINDOW_FULLSCREEN) != 0 || !Files.isRegularFile(FILE)) return;
        //?} else
        //if (window.isFullscreen() || !Files.isRegularFile(FILE)) return;
        try {
            var saved = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
            int x = saved.get("x").getAsInt(), y = saved.get("y").getAsInt();
            int width = saved.get("width").getAsInt(), height = saved.get("height").getAsInt();
            if (width < 100 || height < 100) return;
            // Wayland doesn't let apps place windows; size still applies. Skip a spot no monitor shows anymore.
            //? if >=26.3 {
            if (!"wayland".equals(SDLVideo.SDL_GetCurrentVideoDriver()) && visible(x, y, width, height))
                SDLVideo.SDL_SetWindowPosition(handle, x, y);
            SDLVideo.SDL_SetWindowSize(handle, width, height);
            if (saved.get("maximized").getAsBoolean()) SDLVideo.SDL_MaximizeWindow(handle);
            //?} else {
            /*long handle = window.getWindow();
            if (GLFW.glfwGetPlatform() != GLFW.GLFW_PLATFORM_WAYLAND && visible(x, y, width, height))
                GLFW.glfwSetWindowPos(handle, x, y);
            GLFW.glfwSetWindowSize(handle, width, height);
            if (saved.get("maximized").getAsBoolean()) GLFW.glfwMaximizeWindow(handle);
            *///?}
        } catch (Exception failure) { LogUtils.getLogger().warn("Could not restore the development window", failure); }
    }

    // Most of an idle game's cost is drawing frames, and a test client in the background has nobody watching them.
    private static final int BACKGROUND_FPS = 30;

    /** Each tick: a test client's window draws at most BACKGROUND_FPS while it isn't the one in front, unless it is being recorded. */
    static void pace(boolean recording) {
        //? if >=26.3 {
        if (!DevelopmentWorld.ENABLED) return;
        var client = Minecraft.getInstance();
        int limit = client.options.framerateLimit().get();
        client.getFramerateLimitTracker().setFramerateLimit(recording || focused() ? limit : Math.min(limit, BACKGROUND_FPS));
        //?}
    }

    //? if >=26.3 {
    /** Whether the window has the desktop's focus, whatever the game believes. */
    static boolean focused() {
        return (SDLVideo.SDL_GetWindowFlags(Minecraft.getInstance().getWindow().handle()) & SDLVideo.SDL_WINDOW_INPUT_FOCUS) != 0;
    }
    //?}

    /** Whether a reasonable part of the window lands within some monitor's work area. */
    private static boolean visible(int x, int y, int width, int height) {
        //? if >=26.3 {
        var displays = SDLVideo.SDL_GetDisplays();
        if (displays == null) return false;
        try (var stack = MemoryStack.stackPush()) {
            var area = SDL_Rect.malloc(stack);
            for (int i = 0; i < displays.limit(); i++) {
                if (!SDLVideo.SDL_GetDisplayUsableBounds(displays.get(i), area)) continue;
                int overlapX = Math.min(x + width, area.x() + area.w()) - Math.max(x, area.x());
                int overlapY = Math.min(y + height, area.y() + area.h()) - Math.max(y, area.y());
                if (overlapX >= 100 && overlapY >= 50 && y >= area.y()) return true;
            }
        } finally {
            SDLStdinc.SDL_free(displays);
        }
        //?} else {
        /*var monitors = GLFW.glfwGetMonitors();
        if (monitors == null) return false;
        int[] left = new int[1], top = new int[1], areaWidth = new int[1], areaHeight = new int[1];
        for (int i = 0; i < monitors.limit(); i++) {
            GLFW.glfwGetMonitorWorkarea(monitors.get(i), left, top, areaWidth, areaHeight);
            int overlapX = Math.min(x + width, left[0] + areaWidth[0]) - Math.max(x, left[0]);
            int overlapY = Math.min(y + height, top[0] + areaHeight[0]) - Math.max(y, top[0]);
            if (overlapX >= 100 && overlapY >= 50 && y >= top[0]) return true;
        }
        *///?}
        return false;
    }

    private DevelopmentWindow() {}
}
