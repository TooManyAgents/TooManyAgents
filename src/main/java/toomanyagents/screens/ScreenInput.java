package toomanyagents.screens;

import com.mojang.blaze3d.platform.InputConstants;
import toomanyagents.ui.HudHint;
import java.awt.Cursor;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderHudEvent;
import net.neoforged.neoforge.client.event.RenderHudLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaHudLayers;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.ui.Keys;
import toomanyagents.ui.Tips;

/**
 * Whatever you hold, the crosshair is the mouse of the screen it points at: hover, click, drag and scroll go to the
 * page, and so do keys the game doesn't use. Clicking into a text field starts typing mode, where keys go to the page
 * until Esc or a click elsewhere.
 * Sneaking handles the screen itself: sneak-use opens it flat in a GUI of its own until Esc, where the mouse is the
 * pointer and keys go to the page, and sneak-attack mines it.
 * The bar's own fields, the screen's name and address, are edited the same way. While a screen is drawn on
 * (ScreenDrawing), presses on its page draw and erase instead of reaching it. Render thread only.
 */
public final class ScreenInput {
    static final double REACH = 8;
    private static final long DOUBLE_CLICK_NANOS = 400_000_000L, FOCUS_AFTER_CLICK_NANOS = 1_500_000_000L;

    private record Aim(ScreenView view, double x, double y) {}
    private static Aim aim;
    /** What the crosshair is on, usable or not; its name shows either way. */
    private static Aim looked;
    private static ScreenView hovered, pressed;
    /** The held press went to a file picker rather than a browser, or draws or erases on the page. */
    private static boolean pressedPicker, pressedPen;
    private static final Set<Integer> pressedButtons = new HashSet<>(), consumedButtons = new HashSet<>();
    private static int lastX = -1, lastY = -1, clicks;
    private static long lastClickAt;
    private static ScreenView clicked;
    private static int lastClickButton = -1;
    /** The screen open in its GUI, where every key goes to it. */
    private static ScreenView opened;
    /** The page's frame holding a pointer lock, and where the hidden cursor last was */
    private static String lockedFrame;
    private static double lockedX, lockedY;
    private static final Set<Integer> openKeys = new HashSet<>();
    private static final Set<Integer> heldKeys = new HashSet<>();
    private static final Set<Integer> consumedKeys = new HashSet<>();
    /** Keys pressed while pointing that went to a page, which gets their repeats and release too. */
    private static final Map<Integer, ScreenView> pointedKeys = new HashMap<>();
    private static final Set<Integer> MODIFIERS = Set.of(InputConstants.KEY_LSHIFT, InputConstants.KEY_RSHIFT, InputConstants.KEY_LCONTROL,
        InputConstants.KEY_RCONTROL, InputConstants.KEY_LALT, InputConstants.KEY_RALT, Keys.KEY_LSUPER, Keys.KEY_RSUPER);
    /** The page the player last clicked or sent a key to, and when: a field it focuses soon after starts typing. */
    private static ScreenView gestured;
    private static long gesturedAt;

    private static ScreenView typing;
    /** When the crosshair left the screen being typed on, or 0 while it's on it. */
    private static long awaySince;
    private static final long AWAY_NANOS = 250_000_000L;
    /** The bar field being edited (name or address), or null when keys go to the page. */
    private static ScreenView.Part field;
    private static boolean fieldSelected;
    private static final StringBuilder fieldText = new StringBuilder();

    /** The bar key last clicked, drawn pressed while the button is held and briefly after. */
    private static ScreenView keyView;
    private static ScreenView.Part keyPart;
    private static long keyUntil;
    private static final long KEY_NANOS = 150_000_000L;

    private ScreenInput() {}

    static void register() {
        toomanyagents.Contained.listen(RenderFrameEvent.Pre.class, event -> frame(event.getPartialTick().getGameTimeDeltaPartialTick(true)));
        toomanyagents.Contained.listen(net.neoforged.neoforge.client.event.InputEvent.MouseButton.Pre.class, ScreenInput::mouseButton);
        toomanyagents.Contained.listen(net.neoforged.neoforge.client.event.InputEvent.MouseScrollingEvent.class, ScreenInput::wheel);
        toomanyagents.Contained.listen(RenderHudLayerEvent.Pre.class, ScreenInput::crosshair);
        toomanyagents.Contained.listen(RenderHudEvent.Post.class, event -> hint());
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, event -> {
            var mc = Minecraft.getInstance();
            if (opened != null && !(mc.gui.screen() instanceof ScreenGui gui && gui.view == opened)) closed(opened);
            else if (opened != null && !openValid()) mc.gui.setScreen(null);
            if (opened == null && typing != null && mc.gui.screen() != null) stopTyping(false);
        });
    }

    // What the views and renderer ask.

    /** The text being edited in a bar field of this view, or null. */
    static String fieldText(ScreenView view, ScreenView.Part part) { return typing == view && field == part ? fieldText.toString() : null; }
    static boolean fieldSelected() { return fieldSelected; }
    static boolean typing(ScreenView view) { return typing == view && (opened == view || Minecraft.getInstance().gui.screen() == null); }
    /** Whether keys go to any screen rather than the game. */
    public static boolean typing() { return typing != null && typing(typing); }
    static boolean pageTyping(ScreenView view) { return typing(view) && field == null; }
    static boolean pointing(ScreenView view) { return aim != null && aim.view == view && pointing(); }
    /** The crosshair is on the screen or its name. */
    static boolean aimed(ScreenView view) { return aim != null && aim.view == view || looked != null && looked.view == view; }
    /** The bar control under the crosshair on this view, or null. */
    static ScreenView.Part hoveredPart(ScreenView view) { return aim != null && aim.view == view ? view.part(aim.x, aim.y) : null; }
    static boolean pointerLocked() { return lockedFrame != null; }
    static boolean keyDown(ScreenView view, ScreenView.Part part) {
        if (keyView != view || keyPart != part) return false;
        //? if >=26.3 {
        boolean down = (org.lwjgl.sdl.SDLMouse.SDL_GetMouseState(null, null) & org.lwjgl.sdl.SDLMouse.SDL_BUTTON_LMASK) != 0;
        //?} else {
        /*long window = Minecraft.getInstance().getWindow().handle();
        boolean down = org.lwjgl.glfw.GLFW.glfwGetMouseButton(window, InputConstants.MOUSE_BUTTON_LEFT) == InputConstants.PRESS;
        *///?}
        boolean held = down && hoveredPart(view) == part;
        return held || System.nanoTime() < keyUntil;
    }

    /** A page is closing or changing under the player: stop typing into it. An open screen stays open. */
    static void closing(ScreenView view) {
        if (opened == view) {
            releaseOpenKeys(true);
            unlockCursor();
        }
        if (typing == view) stopTyping(false);
    }

    static void forget(ScreenView view) {
        // The rest of a held key's presses go nowhere rather than to the game.
        pointedKeys.entrySet().removeIf(pointed -> pointed.getValue() == view && consumedKeys.add(pointed.getKey()));
        if (opened == view) Minecraft.getInstance().gui.setScreen(null);
        closing(view);
        if (keyView == view) keyView = null;
        if (typing == view) typing = null;
        if (hovered == view) hovered = null;
        if (pressed == view) { pressed = null; pressedPicker = pressedPen = false; pressedButtons.clear(); }
        if (clicked == view) clicked = null;
        if (gestured == view) gestured = null;
        if (aim != null && aim.view == view) aim = null;
        if (looked != null && looked.view == view) looked = null;
    }

    /** Where the player points on this view's page, in blocks from its top-left, or null. */
    static double[] pagePoint(ScreenView view) {
        if (aim == null || aim.view != view || !view.onPage(aim.x, aim.y)) return null;
        return new double[] {aim.x, aim.y};
    }

    /** The picker went away; its keyboard doesn't pass to whatever page comes next. */
    static void pickerClosed(ScreenView view) {
        if (typing == view && opened != view && field == null) stopTyping(false);
    }

    /** The page reports a focused field or tree. Only a click or key of yours starts keyboard input. */
    static void editingChanged(ScreenView view, boolean editable) {
        if (opened != null) return;
        if (editable && gestured == view && System.nanoTime() - gesturedAt < FOCUS_AFTER_CLICK_NANOS && (typing == null || typing == view)) {
            if (typing == null) KeyMapping.releaseAll();
            typing = view;
            field = null;
        } else if (!editable && typing == view && field == null) {
            typing = null;
        }
    }

    // Pointing.

    private static boolean pointing() {
        var mc = Minecraft.getInstance();
        return mc.gui.screen() == null && mc.gui.overlay() == null && mc.player != null && !mc.player.isSpectator() && !ScreenPlacement.placing();
    }

    /** The sneak key is down, so clicks go to the screen itself rather than its page. */
    static boolean sneaking() { return Minecraft.getInstance().options.keyShift.isDown(); }

    private static void frame(float partialTick) {
        var mc = Minecraft.getInstance();
        textInput(mc);
        ScreenDrawing.frame(opened != null ? opened : pressed != null ? pressed : aim != null ? aim.view : null);
        if (opened != null) {
            if (mc.gui.screen() instanceof ScreenGui gui && gui.view == opened) openFrame(mc, gui);
            return;
        }
        if (mc.level == null || mc.player == null) {
            aim = looked = null;
            return;
        }
        Vec3 eye = mc.player.getEyePosition(partialTick), look = mc.player.getViewVector(partialTick);
        looked = mc.gui.screen() == null && !mc.player.isSpectator() ? find(eye, look) : null;
        aim = pointing() ? looked : null;
        if (pressed != null) {
            // A held button keeps dragging on its own screen, even past the edge.
            double[] at = pressed.hit(eye, look, 0);
            if (at != null) move(pressed, at[0], at[1]);
            return;
        }
        hover();
        lookAway(eye, look);
    }

    /** On 26.3 typed text arrives only while text input is on, which vanilla turns on just for its own fields. */
    private static void textInput(Minecraft mc) {
        //? if >=26.3 {
        if (typing()) mc.textInputManager().startTextInput(ScreenInput.class);
        else mc.textInputManager().stopTextInput(ScreenInput.class);
        //?}
    }

    /**
     * Looking away from the screen being typed on stops typing once it's clearly not a nudge past the edge. A name being
     * edited is kept; an address is dropped, as Esc does.
     */
    private static void lookAway(Vec3 eye, Vec3 look) {
        if (typing == null || typing.screen == null || Minecraft.getInstance().gui.screen() != null) {
            awaySince = 0;
            return;
        }
        // The name sits on the wall outside the screen's box, so looking at it counts as looking at the screen.
        boolean onScreen = looked != null && looked.view == typing || typing.screen.getBoundingBox().clip(eye, eye.add(look.scale(REACH))).isPresent();
        if (onScreen) awaySince = 0;
        else if (awaySince == 0) awaySince = System.nanoTime();
        else if (System.nanoTime() - awaySince > AWAY_NANOS) {
            if (field == ScreenView.Part.NAME) saveName();
            else stopTyping(field == null && typing.picker == null);
        }
    }

    private static void hover() {
        // Native controls own their hover; page drags still get movement and a release at the edge.
        if (pressed != null && aim != null && pressed == aim.view) {
            move(pressed, aim.x, aim.y);
            return;
        }
        boolean onPage = aim != null && aim.view.onPage(aim.x, aim.y);
        if (hovered != null && (!onPage || aim.view != hovered)) {
            if (hovered.browser != null) hovered.browser.mouse(MouseEvent.MOUSE_EXITED, lastX, lastY, MouseEvent.NOBUTTON, 0, 0);
            hovered = null;
            lastX = lastY = -1;
        }
        if (onPage) {
            hovered = aim.view;
            move(aim.view, aim.x, aim.y);
        }
    }

    private static Aim find(Vec3 eye, Vec3 look) {
        Aim best = null;
        double bestDistance = REACH;
        for (var view : ScreenViews.views()) {
            // Another player's screen is inert here unless they share it as a link; it can still be mined, which goes
            // through the game's own aim.
            if (!view.owned && !ScreenLink.linked(view) || view.screen == null || view.screen.isRemoved() || view.screen.level() != Minecraft.getInstance().level) continue;
            double[] at = view.hit(eye, look, 0);
            if (at != null && !view.onPage(at[0], at[1])) {
                // The bar's controls sit on the bezel's front, a pixel nearer than the recessed page; the name sits on the wall.
                at = view.hit(eye, look, ScreenEntity.PX);
                if (at != null && view.part(at[0], at[1]) == null) at = null;
                if (at == null && view.labelText != null) {
                    at = view.hit(eye, look, -ScreenView.LABEL_Z);
                    if (at != null && !view.onLabel(at[0], at[1])) at = null;
                }
            }
            if (at == null || at[2] > bestDistance) continue;
            best = new Aim(view, at[0], at[1]);
            bestDistance = at[2];
        }
        if (best == null) return null;
        // A block or a nearer entity in front of the screen blocks it.
        var mc = Minecraft.getInstance();
        Vec3 surface = eye.add(look.scale(bestDistance - 0.01));
        if (mc.level.clip(new ClipContext(eye, surface, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player)).getType() != HitResult.Type.MISS) return null;
        var screen = best.view.screen;
        var nearer = ProjectileUtil.getEntityHitResult(mc.player, eye, surface, new AABB(eye, surface).inflate(1),
            entity -> entity != screen && !entity.isSpectator() && entity.isPickable(), bestDistance * bestDistance);
        return nearer == null ? best : null;
    }

    private static void move(ScreenView view, double x, double y) {
        if (pressedPen) {
            if (view == pressed) ScreenDrawing.drag(view, x, y);
            return;
        }
        if (pressedPicker) {
            if (view == pressed && view.picker != null) view.picker.drag(x, y);
            return;
        }
        if (view.browser == null) return;
        int px = view.pixelX(x), py = view.pixelY(y);
        if (px == lastX && py == lastY) return;
        lastX = px;
        lastY = py;
        int id = pressedButtons.isEmpty() ? MouseEvent.MOUSE_MOVED : MouseEvent.MOUSE_DRAGGED;
        view.browser.mouse(id, px, py, MouseEvent.NOBUTTON, modifiers() | buttonMask(), 0);
    }

    private static void mouseButton(net.neoforged.neoforge.client.event.InputEvent.MouseButton.Pre event) {
        int button = event.getButton();
        if (event.getAction() == InputConstants.RELEASE) {
            if (pressedButtons.remove(button)) {
                event.setCanceled(true);
                if (pressedPen) { if (pressed != null) ScreenDrawing.release(pressed); }
                else if (pressedPicker) { if (pressed != null && pressed.picker != null) pressed.picker.release(); }
                else if (pressed != null && pressed.browser != null)
                    pressed.browser.mouse(MouseEvent.MOUSE_RELEASED, lastX, lastY, awtButton(button), modifiers() | buttonMask(), clicks);
                if (pressedButtons.isEmpty()) { pressed = null; pressedPicker = pressedPen = false; }
            } else if (consumedButtons.remove(button)) event.setCanceled(true);
            return;
        }
        if (event.getAction() != InputConstants.PRESS) return;
        refreshOpen();
        // Sneak-use opens the screen; sneak-attack goes on to the game, which mines it.
        if (opened == null && aim != null && sneaking()) {
            if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
                event.setCanceled(true);
                consumedButtons.add(button);
                open(aim.view);
            }
            return;
        }
        // An open screen's clicks are the GUI's; in the world they bypass vanilla's attack and use but still swing.
        if (opened == null && aim != null) {
            var player = Minecraft.getInstance().player;
            if (player != null) toomanyagents.Compat.swing(player, InteractionHand.MAIN_HAND);
        }
        if (field != null && (aim == null || aim.view != typing || aim.view.part(aim.x, aim.y) != field)) stopTyping(false);
        // Clicking away from a picker gives the keyboard back to the game.
        if (aim == null && typing != null && opened == null && typing.picker != null) stopTyping(false);
        if (aim == null) return;
        event.setCanceled(true);
        var view = aim.view;
        var part = view.part(aim.x, aim.y);
        // The pen's colors over the glass; the GUI has its own.
        int swatch = part != null || opened == view ? -1 : ScreenDrawing.swatch(view, aim.x, aim.y);
        if (swatch >= 0) {
            consumedButtons.add(button);
            if (button == InputConstants.MOUSE_BUTTON_LEFT) ScreenDrawing.pick(view, swatch);
            return;
        }
        // Drawing: the left button draws and the right erases, one press at a time.
        if (part == null && ScreenDrawing.on(view)) {
            boolean pen = button == InputConstants.MOUSE_BUTTON_LEFT || button == InputConstants.MOUSE_BUTTON_RIGHT;
            if (!pen || !pressedButtons.isEmpty()) { consumedButtons.add(button); return; }
            if (typing != null && typing != view) stopTyping(false);
            pressed = view;
            pressedPen = true;
            pressedButtons.add(button);
            if (button == InputConstants.MOUSE_BUTTON_RIGHT) Tips.learn(Tips.Tip.ERASE);
            ScreenDrawing.press(view, button == InputConstants.MOUSE_BUTTON_RIGHT, aim.x, aim.y);
            return;
        }
        if (part == null) Tips.learn(Tips.Tip.USE);
        if (part == null && view.picker != null) {
            if (button != InputConstants.MOUSE_BUTTON_LEFT || !pressedButtons.isEmpty()) { consumedButtons.add(button); return; }
            if (typing != null && typing != view) stopTyping(false);
            pressed = view;
            pressedPicker = true;
            pressedButtons.add(button);
            // Clicking the path or list gives its keyboard navigation focus, just like a browser control.
            if (view.picker.press(aim.x, aim.y) && opened == null) {
                if (typing == null) KeyMapping.releaseAll();
                typing = view;
                field = null;
            }
            return;
        }
        if (part != null || view.url.isBlank() || view.crashed || view.browser == null) {
            // Our own controls; the page never sees these clicks.
            consumedButtons.add(button);
            if (button != InputConstants.MOUSE_BUTTON_LEFT) return;
            if (part != null && part != ScreenView.Part.NAME && part != ScreenView.Part.ADDRESS) {
                keyView = view;
                keyPart = part;
                keyUntil = System.nanoTime() + KEY_NANOS;
            }
            if (view.owned && view.blankAction(aim.x, aim.y) == ScreenView.BlankAction.FILES) view.files();
            else if (view.owned && view.blankAction(aim.x, aim.y) == ScreenView.BlankAction.TERMINAL) view.terminal();
            else if (part != null) press(view, part);
            else if (view.owned && view.url.isBlank()) startField(view, ScreenView.Part.ADDRESS, view.url);
            else if (view.crashed) view.reload();
            else if (ScreenRenderer.asksForBrowser(view)) ScreenViews.downloadBrowser(null);
            return;
        }
        view.playerInput();
        int px = view.pixelX(aim.x), py = view.pixelY(aim.y);
        long now = System.nanoTime();
        boolean again = clicked == view && button == lastClickButton && now - lastClickAt < DOUBLE_CLICK_NANOS
            && Math.abs(px - lastX) < 6 && Math.abs(py - lastY) < 6;
        clicks = again ? clicks + 1 : 1;
        lastClickAt = gesturedAt = now;
        lastClickButton = button;
        clicked = gestured = view;
        for (var other : ScreenViews.views()) if (other != view && other.browser != null) other.browser.setFocus(false);
        view.browser.setFocus(true);
        if (typing != null && typing != view) stopTyping(false);
        pressed = view;
        pressedButtons.add(button);
        lastX = px;
        lastY = py;
        view.browser.mouse(MouseEvent.MOUSE_PRESSED, px, py, awtButton(button), modifiers() | buttonMask(), clicks);
    }

    private static void wheel(net.neoforged.neoforge.client.event.InputEvent.MouseScrollingEvent event) {
        if (scroll(event.getScrollDeltaX(), event.getScrollDeltaY())) event.setCanceled(true);
    }

    /** Scrolls the page or picker under the pointer. True when it took the wheel. */
    static boolean scroll(double deltaX, double deltaY) {
        refreshOpen();
        if (aim == null) return false;
        if (aim.view.picker != null && aim.view.onPage(aim.x, aim.y)) {
            aim.view.picker.scroll(deltaY);
            return true;
        }
        if (aim.view.browser == null || aim.view.part(aim.x, aim.y) != null) return false;
        double delta = deltaY != 0 ? deltaY : deltaX;
        int mods = modifiers() | (deltaY == 0 ? InputEvent.SHIFT_DOWN_MASK : 0);
        aim.view.browser.wheel(aim.view.pixelX(aim.x), aim.view.pixelY(aim.y), (int) Math.round(delta * 100), mods);
        return true;
    }

    // Opening a screen shows it flat in a ScreenGui. The GUI's mouse is the pointer; keys and text go to the page.

    private static boolean openValid() {
        var mc = Minecraft.getInstance();
        return mc.level != null && mc.player != null
            && opened.screen != null && !opened.screen.isRemoved() && ScreenViews.existing(opened.screen.getUUID()) == opened
            && opened.screen.getBoundingBox().distanceToSqr(mc.player.getEyePosition()) <= REACH * REACH;
    }

    private static void open(ScreenView view) {
        Tips.learn(Tips.Tip.OPEN);
        stopTyping(false);
        opened = typing = view;
        field = null;
        aim = null;
        for (var other : ScreenViews.views()) if (other.browser != null) other.browser.setFocus(other == view);
        captureScript(view, "window.__screenCapture?.enable(true)");
        Minecraft.getInstance().gui.setScreen(new ScreenGui(view));
    }

    /** The GUI closed: let go of everything it held. */
    static void closed(ScreenView view) {
        if (opened != view) return;
        captureScript(view, "window.__screenCapture?.enable(false)");
        unlockCursor();
        if (pressed == view) {
            if (pressedPen && !pressedButtons.isEmpty()) ScreenDrawing.release(view);
            else for (int button : pressedButtons) {
                if (pressedPicker) { if (view.picker != null) view.picker.release(); }
                else if (view.browser != null) view.browser.mouse(MouseEvent.MOUSE_RELEASED, lastX, lastY, awtButton(button), 0, clicks);
            }
            pressedButtons.clear();
            pressed = null;
            pressedPicker = pressedPen = false;
        }
        ScreenDrawing.off(view);
        // The game reads held keys afresh as it takes the mouse back, so it must see their releases too.
        releaseOpenKeys(false);
        consumedKeys.clear();
        opened = null;
        stopTyping(false);
        if (view.browser != null) view.browser.setFocus(false);
        if (hovered == view) {
            if (view.browser != null) view.browser.mouse(MouseEvent.MOUSE_EXITED, lastX, lastY, MouseEvent.NOBUTTON, 0, 0);
            hovered = null;
        }
        clicked = gestured = null;
        aim = null;
    }

    /** The mouse may have moved since this frame began; an open screen's click or scroll goes where it is now. */
    private static void refreshOpen() {
        var mc = Minecraft.getInstance();
        if (opened != null && mc.gui.screen() instanceof ScreenGui gui && gui.view == opened) openFrame(mc, gui);
    }

    /** Each frame of an open screen: the pointer is where the GUI's mouse is, or a locked page takes its movement. */
    private static void openFrame(Minecraft mc, ScreenGui gui) {
        double rawX = mc.mouseHandler.xpos, rawY = mc.mouseHandler.ypos;
        if (lockedFrame != null) {
            //? if >=26.3 {
            double[] motion = relativeMotion();
            double dx = motion[0], dy = motion[1];
            //?} else {
            /*double dx = rawX - lockedX, dy = rawY - lockedY;
            lockedX = rawX;
            lockedY = rawY;
            *///?}
            var frame = opened.browser == null ? null : opened.browser.getFrameByIdentifier(lockedFrame);
            if (frame == null) unlockCursor();
            else if (dx != 0 || dy != 0) {
                opened.playerInput();
                frame.executeJavaScript("window.__screenCapture?.move(" + dx + "," + dy + ")", "", 0);
            }
            return;
        }
        var window = mc.getWindow();
        double guiX = rawX * window.getGuiScaledWidth() / window.getScreenWidth(), guiY = rawY * window.getGuiScaledHeight() / window.getScreenHeight();
        double[] at = gui.page(guiX, guiY);
        aim = opened.onPage(at[0], at[1]) && gui.swatch(guiX, guiY) < 0 ? new Aim(opened, at[0], at[1]) : null;
        // A held button keeps dragging on its page, even past the edge.
        if (pressed != null) move(pressed, at[0], at[1]);
        else hover();
    }

    /** Releases the keys held on an open page; consumed, their real releases then go nowhere. */
    private static void releaseOpenKeys(boolean consume) {
        if (opened != null && opened.browser != null)
            for (int key : openKeys) ScreenKeys.send(opened, key, 0, InputConstants.RELEASE, 0);
        if (consume) consumedKeys.addAll(openKeys);
        openKeys.clear();
    }

    private static void captureScript(ScreenView view, String script) {
        // A browser still being created has no frames yet. Its page gets the script from captureLoaded once it loads.
        var ids = view.browser == null ? null : view.browser.getFrameIdentifiers();
        if (ids == null) return;
        for (String id : ids) {
            var frame = view.browser.getFrameByIdentifier(id);
            if (frame != null) frame.executeJavaScript(script, "", 0);
        }
    }

    static void captureLoaded(ScreenView view, org.cef.browser.CefFrame frame) {
        if (opened == view) frame.executeJavaScript("window.__screenCapture?.enable(true)", "", 0);
    }

    /** A page locked or released the pointer. Locked, the cursor hides and its movement goes to the page; Esc releases it. */
    static void pointerLock(ScreenView view, String frame, boolean locked) {
        if (opened != view) return;
        if (locked) {
            var mc = Minecraft.getInstance();
            lockedFrame = frame;
            lockedX = mc.mouseHandler.xpos;
            lockedY = mc.mouseHandler.ypos;
            // Locked, every click is the page's, at the pointer's last place on it.
            if (aim == null) aim = new Aim(view, view.pageWidth / 2, view.pageHeight / 2);
            //? if >=26.3 {
            InputConstants.grabMouse(mc.getWindow(), lockedX, lockedY);
            relativeMotion();
            //?} else
            //org.lwjgl.glfw.GLFW.glfwSetInputMode(mc.getWindow().handle(), org.lwjgl.glfw.GLFW.GLFW_CURSOR, org.lwjgl.glfw.GLFW.GLFW_CURSOR_DISABLED);
        } else if (frame.equals(lockedFrame)) unlockCursor();
    }

    //? if >=26.3 {
    /** The mouse's movement since this was last asked, which SDL reports even where the hidden cursor can't go. */
    private static double[] relativeMotion() {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var x = stack.mallocFloat(1);
            var y = stack.mallocFloat(1);
            org.lwjgl.sdl.SDLMouse.SDL_GetRelativeMouseState(x, y);
            return new double[] {x.get(0), y.get(0)};
        }
    }
    //?}

    private static void unlockCursor() {
        if (lockedFrame == null) return;
        lockedFrame = null;
        var mc = Minecraft.getInstance();
        long window = mc.getWindow().handle();
        //? if >=26.3 {
        // The cursor goes back where the lock found it; tell the game, which still has it there.
        InputConstants.releaseMouse(mc.getWindow(), lockedX, lockedY);
        mc.mouseHandler.onMove(window, lockedX, lockedY, 0, 0);
        //?} else {
        /*// GLFW puts the cursor back where the lock found it; tell the game, which still has the hidden cursor's place.
        org.lwjgl.glfw.GLFW.glfwSetInputMode(window, org.lwjgl.glfw.GLFW.GLFW_CURSOR, org.lwjgl.glfw.GLFW.GLFW_CURSOR_NORMAL);
        double[] x = new double[1], y = new double[1];
        org.lwjgl.glfw.GLFW.glfwGetCursorPos(window, x, y);
        mc.mouseHandler.onMove(window, x[0], y[0]);
        *///?}
    }

    // Typing.

    /** Called from the keyboard handler before Minecraft sees a key. True when the key went to a screen. */
    public static boolean keyPress(int key, int scancode, int action, int mods) {
        if (key == InputConstants.KEY_ESCAPE && action == InputConstants.PRESS && typing != null && opened == null && Minecraft.getInstance().gui.screen() == null)
            Tips.learn(Tips.Tip.STOP_TYPING);
        var pointedView = pointedKeys.get(key);
        if (pointedView != null) {
            if (action == InputConstants.RELEASE) pointedKeys.remove(key);
            ScreenKeys.send(pointedView, key, scancode, action, mods);
            return true;
        }
        if (consumedKeys.contains(key)) {
            if (action == InputConstants.RELEASE) {
                consumedKeys.remove(key);
            }
            return true;
        }
        // Esc lets go of a pointer lock, then an address or name being edited; then the GUI closes, as any does.
        if (key == InputConstants.KEY_ESCAPE && opened != null && (lockedFrame != null || field != null)) {
            if (action == InputConstants.PRESS) {
                // The page is told, but the cursor comes back whether or not it listens.
                if (lockedFrame != null) {
                    captureScript(opened, "document.exitPointerLock()");
                    unlockCursor();
                } else stopTyping(false);
                consumedKeys.add(key);
            }
            return true;
        }
        if (key == InputConstants.KEY_ESCAPE && opened == null && typing != null && Minecraft.getInstance().gui.screen() == null) {
            if (action == InputConstants.PRESS) {
                stopTyping(true);
                consumedKeys.add(key);
            }
            return true;
        }
        if (opened != null) {
            if (key == InputConstants.KEY_ESCAPE) return false;
            if (field != null) {
                if (action != InputConstants.RELEASE) {
                    fieldKey(key, mods);
                    if (field == null) consumedKeys.add(key);
                }
                return true;
            }
            if (opened.picker != null) {
                if (action != InputConstants.RELEASE) opened.picker.key(key, mods);
                return true;
            }
            if (pageShortcut(opened, key, action, mods)) return true;
            if (action == InputConstants.RELEASE) openKeys.remove(key); else openKeys.add(key);
            ScreenKeys.send(opened, key, scancode, action, mods);
            return true;
        }
        if (ScreenPlacement.keyPress(key, action)) return true;
        if (typing == null) return pointedKey(key, scancode, action, mods);
        if (Minecraft.getInstance().gui.screen() != null) {
            stopTyping(false);
            return false;
        }
        if (field != null) {
            if (action != InputConstants.RELEASE) fieldKey(key, mods);
            return true;
        }
        if (typing.picker != null) {
            if (action != InputConstants.RELEASE) {
                if (key == InputConstants.KEY_ESCAPE) stopTyping(false);
                else typing.picker.key(key, mods);
            }
            return true;
        }
        var browser = typing.browser;
        if (browser == null) {
            stopTyping(false);
            return false;
        }
        typing.playerInput();
        if (key == InputConstants.KEY_ESCAPE) {
            if (action == InputConstants.PRESS) stopTyping(true);
            return true;
        }
        if (pageShortcut(typing, key, action, mods)) return true;
        if (action == InputConstants.RELEASE) heldKeys.remove(key); else heldKeys.add(key);
        ScreenKeys.send(typing, key, scancode, action, mods);
        return true;
    }

    /** Called from the keyboard handler for typed text. True when the text went to a screen. */
    public static boolean charTyped(int codePoint, int mods) {
        if (typing == null || opened == null && Minecraft.getInstance().gui.screen() != null) return false;
        if (opened != null && field == null) {
            if (opened.picker != null) opened.picker.typed(codePoint);
            else ScreenKeys.text(opened, new String(Character.toChars(codePoint)));
            return true;
        }
        if (field != null) {
            if (fieldSelected) fieldText.setLength(0);
            fieldSelected = false;
            if (field != ScreenView.Part.NAME || fieldText.length() < ScreenIndex.MAX_NAME) fieldText.appendCodePoint(codePoint);
            return true;
        }
        if (typing.picker != null) {
            typing.picker.typed(codePoint);
            return true;
        }
        if (typing.browser == null) return false;
        typing.playerInput();
        ScreenKeys.text(typing, new String(Character.toChars(codePoint)));
        return true;
    }

    /** A bar control pressed, on the screen or in its GUI. Another player's page shared as a link takes only reload and sound. */
    static void press(ScreenView view, ScreenView.Part part) {
        if (!view.owned && part != ScreenView.Part.RELOAD && part != ScreenView.Part.SOUND) return;
        switch (part) {
            case NAME -> startField(view, part, view.screen.record().name());
            case BACK -> view.back();
            case FORWARD -> view.forward();
            case RELOAD -> view.reload();
            case DRAW -> ScreenDrawing.toggle(view);
            case COLOR -> ScreenDrawing.toggleColors(view);
            case CLEAR -> ScreenDrawing.erase(view);
            case SHARE -> ScreenShare.cycle(view);
            case SOUND -> ScreenAudio.toggle(view);
            case POWER -> view.powerOff();
            case ADDRESS -> startField(view, part, view.url);
        }
    }

    private static void startField(ScreenView view, ScreenView.Part part, String text) {
        releaseOpenKeys(true);
        if (typing == null) KeyMapping.releaseAll();
        typing = view;
        field = part;
        fieldText.setLength(0);
        fieldText.append(text);
        fieldSelected = !text.isBlank();
    }

    /** Stops editing the name and keeps what was typed. A blank or unchanged name keeps the old one; the server checks it's unique. */
    private static void saveName() {
        var view = typing;
        String text = fieldText.toString().strip();
        stopTyping(false);
        if (!text.isEmpty() && !text.equals(view.screen.record().name())) view.rename(text);
    }

    private static void stopTyping(boolean blurPage) {
        if (typing != null && typing.browser != null) {
            for (int key : heldKeys) ScreenKeys.send(typing, key, 0, InputConstants.RELEASE, 0);
        }
        consumedKeys.addAll(heldKeys);
        heldKeys.clear();
        if (blurPage && typing != null && typing.browser != null)
            typing.browser.executeJavaScript("document.activeElement && document.activeElement.blur()", "", 0);
        typing = opened;
        field = null;
    }

    private static void fieldKey(int key, int mods) {
        var keyboard = Minecraft.getInstance().keyboardHandler;
        if (shortcut(mods)) {
            switch (key) {
                case InputConstants.KEY_A -> fieldSelected = fieldText.length() > 0;
                case InputConstants.KEY_C -> keyboard.setClipboard(fieldText.toString());
                case InputConstants.KEY_X -> { keyboard.setClipboard(fieldText.toString()); fieldText.setLength(0); fieldSelected = false; }
                case InputConstants.KEY_V -> {
                    if (fieldSelected) fieldText.setLength(0);
                    fieldSelected = false;
                    fieldText.append(keyboard.getClipboard().replaceAll("\\s+", " ").strip());
                    if (field == ScreenView.Part.NAME && fieldText.length() > ScreenIndex.MAX_NAME) fieldText.setLength(ScreenIndex.MAX_NAME);
                }
                default -> {}
            }
            return;
        }
        switch (key) {
            case InputConstants.KEY_ESCAPE -> stopTyping(false);
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                if (field == ScreenView.Part.NAME) {
                    saveName();
                    return;
                }
                var view = typing;
                String text = fieldText.toString();
                stopTyping(false);
                String target = target(text);
                if (target.isEmpty()) return;
                view.navigate(target);
            }
            case InputConstants.KEY_BACKSPACE -> {
                if (fieldSelected) fieldText.setLength(0);
                else if (fieldText.length() > 0) fieldText.deleteCharAt(fieldText.length() - 1);
                fieldSelected = false;
            }
            case InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT, InputConstants.KEY_HOME, InputConstants.KEY_END -> fieldSelected = false;
            default -> {}
        }
    }

    /** An address as typed: a URL, a bare host, or else a search. */
    static String target(String typed) {
        String text = typed.strip();
        if (text.isEmpty()) return "";
        String file = FilePages.typedPath(text);
        if (!file.isEmpty()) return file;
        boolean port = text.matches("^[^/\\s]+:\\d+([/?#].*)?$");
        if (!port && text.matches("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")) return text;
        if (!text.contains(" ") && (port || text.contains(".") || text.startsWith("localhost"))) {
            boolean local = text.startsWith("localhost") || text.matches("^\\d+\\.\\d+\\.\\d+\\.\\d+.*");
            return (local ? "http://" : "https://") + text;
        }
        return "https://duckduckgo.com/?q=" + URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    // Cursor and hint.

    private static void crosshair(RenderHudLayerEvent.Pre event) {
        if (!event.getName().equals(VanillaHudLayers.CROSSHAIR)) return;
        var view = pressed != null ? pressed : aim != null ? aim.view : null;
        // Sneaking keeps the game's crosshair: clicks then go to the screen itself.
        if (view == null || !pointing() || sneaking() && pressed == null) return;
        event.setCanceled(true);
        var graphics = event.getGuiGraphics();
        CursorArt.draw(graphics, cursorShape(view), graphics.guiWidth() / 2, graphics.guiHeight() / 2);
    }

    static int cursorShape(ScreenView view) {
        if (pressedPen && pressed == view) return CursorArt.PEN;
        if (aim == null || aim.view != view || pressed != null) return view.cursor;
        var part = view.part(aim.x, aim.y);
        if (part == null && opened != view && ScreenDrawing.swatch(view, aim.x, aim.y) >= 0) return Cursor.HAND_CURSOR;
        if (part == null && ScreenDrawing.on(view)) return CursorArt.PEN;
        if (view.blankAction(aim.x, aim.y) != null) return Cursor.HAND_CURSOR;
        if (part == null && view.picker != null && view.onPage(aim.x, aim.y))
            return view.picker.hovered() == FilePicker.Control.PATH ? Cursor.TEXT_CURSOR : view.picker.overAction() ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR;
        if (part == ScreenView.Part.ADDRESS || part == ScreenView.Part.NAME || (part == null && view.url.isBlank())) return Cursor.TEXT_CURSOR;
        if (part != null || view.browser == null || view.crashed) return Cursor.HAND_CURSOR;
        return view.cursor;
    }

    private static void hint() {
        if (Minecraft.getInstance().gui.screen() != null) return;
        if (typing != null) {
            Tips.show(Tips.Tip.STOP_TYPING);
            return;
        }
        if (aim == null) return;
        var part = aim.view.part(aim.x, aim.y);
        if (part != null) {
            String text = ScreenBezel.hint(aim.view, part);
            if (text != null) HudHint.add(HudHint.INTERACTION, text);
        } else if (ScreenDrawing.on(aim.view)) Tips.show(Tips.Tip.ERASE);
        else if (aim.view.awake() && aim.view.onPage(aim.x, aim.y))
            Tips.show(Tips.Tip.BREAK, Tips.Tip.OPEN, Tips.Tip.USE);
    }

    // Shortcuts and AWT event details.

    /** Copying, cutting and pasting are native commands, since synthetic key events don't reach the clipboard on macOS. */
    private static boolean pageShortcut(ScreenView view, int key, int action, int mods) {
        if (view.browser == null || !shortcut(mods) || action == InputConstants.RELEASE) return false;
        // Terminal Ctrl-C belongs to the shell. On Windows/Linux, copying and pasting use Ctrl-Shift-C/V.
        if (TerminalPages.location(view.url) && !net.minecraft.client.input.InputQuirks.ON_OSX
                && ((mods & Keys.MOD_SHIFT) == 0 || key != InputConstants.KEY_C && key != InputConstants.KEY_V)) return false;
        var frame = view.browser.getFocusedFrame();
        if (frame == null) frame = view.browser.getMainFrame();
        if (frame == null) return false;
        switch (key) {
            case InputConstants.KEY_C -> frame.copy();
            case InputConstants.KEY_V -> ScreenClipboard.paste(view, frame);
            case InputConstants.KEY_X -> frame.cut();
            default -> { return false; }
        }
        view.playerInput();
        consumedKeys.add(key);
        return true;
    }

    /**
     * A key pressed while pointing at a page, not typing on it, goes to the page when the game doesn't use it: a key no
     * control is bound to, or any shortcut while Cmd is no control. Where Ctrl is the shortcut key and sprints, a
     * shortcut goes only on a key just our controls use, so Ctrl-W still sprints forward while Ctrl-Z undoes. Z alone
     * and Shift-Z still talk. Escape, the function keys and anything with the debug key held stay the game's.
     */
    private static boolean pointedKey(int key, int scancode, int action, int mods) {
        if (!pointing() || aim == null || !aim.view.onPage(aim.x, aim.y) || aim.view.browser == null || action != InputConstants.PRESS) return false;
        var view = aim.view;
        boolean shortcut = shortcut(mods), terminal = TerminalPages.location(view.url);
        // A terminal takes keys only when typed into, since its Ctrl keys signal the shell; copying its selection is fine.
        if (shortcut && (key == InputConstants.KEY_C || !terminal && (key == InputConstants.KEY_X || key == InputConstants.KEY_V)))
            return pageShortcut(view, key, action, mods);
        if (terminal || key == InputConstants.KEY_ESCAPE || ScreenKeys.function(key) || MODIFIERS.contains(key) || debugHeld()) return false;
        if (shortcut ? shortcutKeyBound() && bound(key, false) : bound(key, true)) return false;
        pointedKeys.put(key, view);
        gestured = view;
        gesturedAt = System.nanoTime();
        ScreenKeys.send(view, key, scancode, action, mods);
        return true;
    }

    /** The platform's shortcut key is itself a control, as Ctrl sprints off macOS. */
    private static boolean shortcutKeyBound() {
        return net.minecraft.client.input.InputQuirks.ON_OSX ? bound(Keys.KEY_LSUPER, true) || bound(Keys.KEY_RSUPER, true)
            : bound(InputConstants.KEY_LCONTROL, true) || bound(InputConstants.KEY_RCONTROL, true);
    }

    /** A control active in game is bound to this key; ours count only when included. */
    private static boolean bound(int key, boolean includeOurs) {
        for (var mapping : Minecraft.getInstance().options.keyMappings) {
            var bound = mapping.getKey();
            if (bound.getType() != InputConstants.Type.KEYBOARD || bound.getValue() != key || !mapping.getKeyConflictContext().isActive()
                || !includeOurs && mapping.getCategory().equals(Keys.CATEGORY)) continue;
            //? if >=26.3 {
            // The debug key's combinations act only while it's held.
            var options = Minecraft.getInstance().options;
            if (mapping.getCategory() == KeyMapping.Category.DEBUG && mapping != options.keyDebugModifier && mapping != options.keyDebugOverlay) continue;
            //?}
            return true;
        }
        return false;
    }

    private static boolean debugHeld() {
        //? if >=26.3 {
        return Minecraft.getInstance().options.keyDebugModifier.isDown();
        //?} else
        //return down(InputConstants.KEY_F3);
    }

    /** Off macOS, Ctrl with Alt is no shortcut, as in the game's own text fields: Windows reports AltGr, which types ą or @, as both. */
    static boolean shortcut(int mods) {
        if (net.minecraft.client.input.InputQuirks.ON_OSX) return (mods & Keys.MOD_SUPER) != 0;
        return (mods & InputConstants.MOD_CONTROL) != 0 && (mods & Keys.MOD_ALT) == 0;
    }

    private static int awtButton(int button) {
        return switch (button) {
            case InputConstants.MOUSE_BUTTON_RIGHT -> MouseEvent.BUTTON3;
            case InputConstants.MOUSE_BUTTON_MIDDLE -> MouseEvent.BUTTON2;
            default -> MouseEvent.BUTTON1;
        };
    }

    private static int buttonMask() {
        int mask = 0;
        if (pressedButtons.contains(InputConstants.MOUSE_BUTTON_LEFT)) mask |= InputEvent.BUTTON1_DOWN_MASK;
        if (pressedButtons.contains(InputConstants.MOUSE_BUTTON_MIDDLE)) mask |= InputEvent.BUTTON2_DOWN_MASK;
        if (pressedButtons.contains(InputConstants.MOUSE_BUTTON_RIGHT)) mask |= InputEvent.BUTTON3_DOWN_MASK;
        return mask;
    }

    /** The modifier keys held now, as AWT's extended (*_DOWN_MASK) flags. */
    private static int modifiers() {
        int awt = 0;
        if (down(InputConstants.KEY_LSHIFT) || down(InputConstants.KEY_RSHIFT)) awt |= InputEvent.SHIFT_DOWN_MASK;
        if (down(InputConstants.KEY_LCONTROL) || down(InputConstants.KEY_RCONTROL)) awt |= InputEvent.CTRL_DOWN_MASK;
        if (down(InputConstants.KEY_LALT) || down(InputConstants.KEY_RALT)) awt |= InputEvent.ALT_DOWN_MASK;
        if (down(Keys.KEY_LSUPER) || down(Keys.KEY_RSUPER)) awt |= InputEvent.META_DOWN_MASK;
        return awt;
    }

    private static boolean down(int key) {
        //? if >=26.3 {
        return InputConstants.isKeyDown(key);
        //?} else
        //return org.lwjgl.glfw.GLFW.glfwGetKey(Minecraft.getInstance().getWindow().handle(), key) == InputConstants.PRESS;
    }

    /** Status for development checks. */
    static String state() {
        if (opened != null) return lockedFrame != null ? "pointer_locked" : field == ScreenView.Part.ADDRESS ? "open_address" : "open";
        if (typing == null) return aim == null ? "none" : "pointing";
        return field == ScreenView.Part.NAME ? "name" : field == ScreenView.Part.ADDRESS ? "address" : "typing";
    }
}
