package toomanyagents.screens;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.Minecraft;
import org.cef.browser.CefFrame;

/**
 * Wayland gives the clipboard only to a focused window, which a page doesn't have, so there Chromium's clipboard is
 * apart from the desktop's. Under X11 they share one, but Chromium neither gives nor gets through it here. So text
 * passes between them through the game's. Render thread only.
 */
final class ScreenClipboard {
    private static final boolean LINUX = System.getProperty("os.name", "").startsWith("Linux");
    /** As Chromium itself chooses Wayland. */
    private static final boolean APART = LINUX && "wayland".equals(System.getenv("XDG_SESSION_TYPE"));
    static final String SCRIPT = LINUX ? Chromium.script("clipboard.js") : "";
    /** Puts text on Chromium's clipboard, unseen by the page. False in a password field, where nothing can be copied. */
    private static final String WRITE = """
        (text => {
          let written = false;
          const write = event => {
            event.stopImmediatePropagation();
            event.preventDefault();
            event.clipboardData.clearData();
            event.clipboardData.setData('text/plain', text);
            written = true;
          };
          window.addEventListener('copy', write, true);
          document.execCommand('copy');
          window.removeEventListener('copy', write, true);
          return written;
        })""";
    /** What the desktop's clipboard held when the two last agreed, or when a page copied something newer. */
    private static String known = "";

    private ScreenClipboard() {}

    /** A page copied this, by the player's shortcut or its own button. */
    static void copied(ScreenView view, String encoded) {
        // Any page can send this, and elsewhere Chromium has the desktop's clipboard itself.
        if (!LINUX) return;
        var keyboard = Minecraft.getInstance().keyboardHandler;
        String text = view.recentInput() ? URLDecoder.decode(encoded, StandardCharsets.UTF_8) : "";
        // Under X11 a page never hands over what it copied: the next paste anywhere in the game would wait for it, on
        // 1.21.1 forever. So the game takes the clipboard over, even for a picture. It ignores empty text.
        if (!APART) {
            keyboard.setClipboard(text.isEmpty() ? " " : text);
            return;
        }
        if (!view.recentInput()) return;
        if (!text.isEmpty()) keyboard.setClipboard(text);
        known = keyboard.getClipboard();
    }

    static void paste(ScreenView view, CefFrame frame) {
        String text = LINUX ? Minecraft.getInstance().keyboardHandler.getClipboard() : "";
        // Under X11 a page that pastes by itself waits for an answer that never comes, and freezes.
        if (LINUX && !APART) {
            if (!text.isEmpty()) ScreenKeys.insert(view, text);
            return;
        }
        if (text.equals(known)) {
            frame.paste();
            return;
        }
        // The desktop has something newer than the page's copy, but not text.
        if (text.isEmpty()) return;
        var browser = view.browser;
        // In a world of its own, the script can't be watched by the page. Chromium takes no call from inside an answer.
        browser.devTools("Page.getFrameTree", "{}").thenComposeAsync(tree -> {
            var params = new JsonObject();
            params.add("frameId", JsonParser.parseString(tree).getAsJsonObject().getAsJsonObject("frameTree").getAsJsonObject("frame").get("id"));
            return browser.devTools("Page.createIsolatedWorld", params.toString());
        }).thenComposeAsync(world -> {
            var params = new JsonObject();
            params.add("contextId", JsonParser.parseString(world).getAsJsonObject().get("executionContextId"));
            params.addProperty("expression", WRITE + "(" + new JsonPrimitive(text) + ")");
            params.addProperty("userGesture", true);
            return browser.devTools("Runtime.evaluate", ScreenView.escaped(params));
        }).thenAccept(answer -> Minecraft.getInstance().execute(() -> {
            if (view.browser != browser) return;
            var value = JsonParser.parseString(answer).getAsJsonObject().getAsJsonObject("result").get("value");
            if (value != null && value.getAsBoolean()) {
                known = text;
                frame.paste();
            } else ScreenKeys.text(view, text);
        })).exceptionally(failure -> {
            com.mojang.logging.LogUtils.getLogger().warn("Could not paste on a screen: {}", failure.getMessage());
            return null;
        });
    }
}
