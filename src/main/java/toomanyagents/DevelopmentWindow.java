package toomanyagents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.loading.FMLPaths;
import org.lwjgl.glfw.GLFW;

/** A development client reopens where its window was when tools/dev last restarted or stopped it. */
final class DevelopmentWindow {
    private static final Path FILE = FMLPaths.GAMEDIR.get().resolve("too-many-agents/development-window.json");
    private static boolean restored;

    /** Before a managed shutdown. Fullscreen is Minecraft's own option and needs nothing here. */
    static void save() {
        var window = Minecraft.getInstance().getWindow();
        if (window.isFullscreen()) return;
        long handle = window.getWindow();
        int[] x = new int[1], y = new int[1], width = new int[1], height = new int[1];
        GLFW.glfwGetWindowPos(handle, x, y);
        GLFW.glfwGetWindowSize(handle, width, height);
        boolean maximized = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_MAXIMIZED) == GLFW.GLFW_TRUE;
        try { JsonState.write(FILE, JsonState.object("x", x[0], "y", y[0], "width", width[0], "height", height[0], "maximized", maximized)); }
        catch (Exception failure) { LogUtils.getLogger().warn("Could not save the development window", failure); }
    }

    static void restore() {
        if (restored) return;
        restored = true;
        var window = Minecraft.getInstance().getWindow();
        if (window.isFullscreen() || !Files.isRegularFile(FILE)) return;
        try {
            var saved = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
            int x = saved.get("x").getAsInt(), y = saved.get("y").getAsInt();
            int width = saved.get("width").getAsInt(), height = saved.get("height").getAsInt();
            if (width < 100 || height < 100) return;
            long handle = window.getWindow();
            // Wayland doesn't let apps place windows; size still applies. Skip a spot no monitor shows anymore.
            if (GLFW.glfwGetPlatform() != GLFW.GLFW_PLATFORM_WAYLAND && visible(x, y, width, height))
                GLFW.glfwSetWindowPos(handle, x, y);
            GLFW.glfwSetWindowSize(handle, width, height);
            if (saved.get("maximized").getAsBoolean()) GLFW.glfwMaximizeWindow(handle);
        } catch (Exception failure) { LogUtils.getLogger().warn("Could not restore the development window", failure); }
    }

    /** Whether a reasonable part of the window lands within some monitor's work area. */
    private static boolean visible(int x, int y, int width, int height) {
        var monitors = GLFW.glfwGetMonitors();
        if (monitors == null) return false;
        int[] left = new int[1], top = new int[1], areaWidth = new int[1], areaHeight = new int[1];
        for (int i = 0; i < monitors.limit(); i++) {
            GLFW.glfwGetMonitorWorkarea(monitors.get(i), left, top, areaWidth, areaHeight);
            int overlapX = Math.min(x + width, left[0] + areaWidth[0]) - Math.max(x, left[0]);
            int overlapY = Math.min(y + height, top[0] + areaHeight[0]) - Math.max(y, top[0]);
            if (overlapX >= 100 && overlapY >= 50 && y >= top[0]) return true;
        }
        return false;
    }

    private DevelopmentWindow() {}
}
