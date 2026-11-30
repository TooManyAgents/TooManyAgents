package toomanyagents.screens;

import com.mojang.blaze3d.platform.InputConstants;
import java.awt.Cursor;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import toomanyagents.ui.Draw;
//? if >=26.3 {
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.jspecify.annotations.Nullable;
import org.lwjgl.sdl.SDLMouse;
//?} else {
/*import net.minecraft.client.renderer.rendertype.RenderType;
import org.lwjgl.glfw.GLFW;
*///?}

/**
 * A screen opened in front of you, over the dimmed world like a crafting table: the page in the game's own panel, with
 * the game's own buttons and text field for its bar. ScreenInput takes the page's input.
 */
public final class ScreenGui extends net.minecraft.client.gui.screens.Screen {
    /** The panel's margin, the title's row above the page, the gap above the bar, the bar's height and a key's width, in GUI pixels. */
    private static final int PAD = 7, TITLE = 17, GAP = 4, BAR = 20, KEY = 20;
    private static final Identifier BUTTON = Identifier.withDefaultNamespace("widget/button"),
        BUTTON_HOVERED = Identifier.withDefaultNamespace("widget/button_highlighted"),
        BUTTON_DISABLED = Identifier.withDefaultNamespace("widget/button_disabled"),
        FIELD = Identifier.withDefaultNamespace("widget/text_field"),
        FIELD_FOCUSED = Identifier.withDefaultNamespace("widget/text_field_highlighted"),
        SLOT = Identifier.withDefaultNamespace("textures/gui/container/inventory.png");
    //? if <26.3 {
    /*private static final Identifier PANEL = Identifier.withDefaultNamespace("textures/gui/demo_background.png");
    *///?}

    final ScreenView view;
    /** GUI units per block of page, and the page's top-left corner. */
    private double scale, pageLeft, pageTop;
    /** The panel, and the page's well inside it. */
    private int left, top, right, bottom, wellLeft, wellTop, wellRight, wellBottom;
    private int shape = -1;
    //? if <26.3
    //private long cursor;

    ScreenGui(ScreenView view) {
        super(Component.literal(view.screen == null ? "Screen" : view.owned ? view.screen.record().name()
            : toomanyagents.stations.Stations.atStart(ScreenViews.ownerName(view.screen.owner())) + "'s screen"));
        this.view = view;
    }

    @Override protected void init() {
        var window = Minecraft.getInstance().getWindow();
        double gui = window.getGuiScale();
        int frameWidth = 2 * PAD + 2, frameHeight = TITLE + 2 + GAP + BAR + PAD;
        // A whole number of window pixels per painted pixel keeps the page sharp, when it fits.
        int texelsWide = view.frameWidth(), texelsHigh = view.frameHeight();
        double fit = Math.min((window.getWidth() * 0.9 - frameWidth * gui) / texelsWide, (window.getHeight() * 0.9 - frameHeight * gui) / texelsHigh);
        double perPixel = fit >= 1 ? Math.floor(fit) : Math.max(fit, 0.1);
        scale = perPixel * texelsWide / gui / view.pageWidth;
        int innerWidth = (int) Math.ceil(view.pageWidth * scale), innerHeight = (int) Math.ceil(view.pageHeight * scale);
        int panelWidth = Math.max(innerWidth + frameWidth, 2 * PAD + 3 * (KEY + 2) + 80 + 6 * KEY + 10);
        left = (width - panelWidth) / 2;
        right = left + panelWidth;
        top = (height - innerHeight - frameHeight) / 2;
        bottom = top + innerHeight + frameHeight;
        wellLeft = left + (panelWidth - innerWidth) / 2 - 1;
        wellTop = top + TITLE;
        wellRight = wellLeft + innerWidth + 2;
        wellBottom = wellTop + innerHeight + 2;
        pageLeft = wellLeft + 1;
        pageTop = wellTop + 1;
    }

    /** Dimmed but not blurred, like a container's. */
    @Override public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        //? if >=26.3 {
        extractTransparentBackground(graphics);
        //?} else
        //renderTransparentBackground(graphics);
    }

    //? if >=26.3 {
    @Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    //?} else {
    /*@Override public void render(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
    *///?}
        panel(graphics);
        graphics.text(font, ScreenView.fit(title.getString(), t -> font.width(t) <= right - left - 2 * PAD - 2), left + PAD + 1, top + 6, 0xFF404040, false);
        graphics.fill(wellLeft + 1, wellTop + 1, wellRight - 1, wellBottom - 1, ScreenRenderer.SURFACE);
        view.prepare();
        //? if >=26.3 {
        graphics.submitPictureInPictureRenderState(new Page(view, wellLeft + 1, wellTop + 1, wellRight - 1, wellBottom - 1, (float) scale, graphics.peekScissorStack()));
        //?} else {
        /*var pose = graphics.pose();
        pose.pushPose();
        // Page space: x right and y down in blocks from the page's top-left corner, -z toward you.
        pose.translate(pageLeft, pageTop, 10);
        pose.scale((float) scale, (float) scale, (float) -scale);
        ScreenRenderer.page(pose, new ScreenRenderer.Canvas(graphics.bufferSource()), view);
        graphics.flush();
        pose.popPose();
        *///?}

        var hovered = ScreenInput.pointerLocked() ? null : part(mouseX, mouseY);
        for (var part : ScreenBezel.KEYS) {
            int x = keyLeft(part), y = barTop();
            boolean enabled = ScreenBezel.enabled(view, part), lit = part == ScreenView.Part.DRAW && ScreenDrawing.on(view);
            Draw.sprite(graphics, !enabled ? BUTTON_DISABLED : hovered == part ? BUTTON_HOVERED : BUTTON, x, y, KEY, KEY, -1);
            // Drawing lights the Draw key pale, its icon dark.
            if (lit) graphics.fill(x + 2, y + 2, x + KEY - 2, y + KEY - 2, 0xFFEDEBE3);
            icon(graphics, ScreenBezel.icon(view, part).rows(), x + 7, y + 6, lit ? 0xFF101114 : enabled ? 0xFFFFFFFF : 0xFFA0A0A0);
            if (part == ScreenView.Part.COLOR && enabled) graphics.fill(x + 8, y + 7, x + 13, y + 12, 0xFF000000 | ScreenDrawing.pen());
        }
        address(graphics);
        swatches(graphics);
        String tip = hovered == null ? null : ScreenBezel.hint(view, hovered);
        //? if >=26.3 {
        if (tip != null) graphics.setTooltipForNextFrame(Component.literal(tip), mouseX, mouseY);
        //?} else
        //if (tip != null) graphics.renderTooltip(font, Component.literal(tip), mouseX, mouseY);

        var window = Minecraft.getInstance().getWindow();
        var mouse = Minecraft.getInstance().mouseHandler;
        double guiX = mouse.xpos() * width / window.getScreenWidth(), guiY = mouse.ypos() * height / window.getScreenHeight();
        double[] at = page(guiX, guiY);
        int shape = swatch(guiX, guiY) >= 0 ? Cursor.HAND_CURSOR : view.onPage(at[0], at[1]) ? ScreenInput.cursorShape(view) : Cursor.DEFAULT_CURSOR;
        //? if >=26.3 {
        setCursor(graphics, shape);
        //?} else
        //setCursor(shape);
        if (shape == CursorArt.PEN) {
            graphics.pose().pushMatrix();
            Draw.lift(graphics, 500);
            CursorArt.pen(graphics, mouseX, mouseY);
            graphics.pose().popMatrix();
        }
    }

    //? if >=26.3 {
    /** The page drawn into the GUI through its own texture, scale GUI units to a block, with its top-left at x0, y0. */
    record Page(ScreenView view, int x0, int y0, int x1, int y1, float scale, @Nullable ScreenRectangle scissorArea, @Nullable ScreenRectangle bounds)
        implements PictureInPictureRenderState {
        Page(ScreenView view, int x0, int y0, int x1, int y1, float scale, @Nullable ScreenRectangle scissorArea) {
            this(view, x0, y0, x1, y1, scale, scissorArea, PictureInPictureRenderState.getBounds(x0, y0, x1, y1, scissorArea));
        }
    }

    static final class PageRenderer extends PictureInPictureRenderer<Page> {
        @Override public Class<Page> getRenderStateClass() { return Page.class; }
        @Override protected String getTextureLabel() { return "too_many_agents_screen_page"; }
        /** From the texture's top-left. */
        @Override protected float getTranslateY(int height, int guiScale) { return 0; }

        @Override protected void renderToTexture(Page page, PoseStack pose, SubmitNodeCollector collector) {
            // Page space: x right and y down in blocks from the page's top-left corner, -z toward you.
            pose.translate(-(page.x1() - page.x0()) / 2f / page.scale(), 0, 0);
            ScreenRenderer.page(pose, new ScreenRenderer.Canvas(collector), page.view());
        }
    }
    //?}

    /** While chosen, the pen's colors rise from the Color key over the page, the picked one outlined. */
    private void swatches(GuiGraphicsExtractor graphics) {
        if (!ScreenDrawing.choosing(view)) return;
        int pen = ScreenDrawing.pen(), size = swatchSize(), x = keyLeft(ScreenView.Part.COLOR) + (KEY - size) / 2;
        graphics.pose().pushMatrix();
        Draw.lift(graphics, 50);
        for (int i = 0; i < ScreenDrawing.COLORS.size(); i++) {
            int y = swatchTop(i), color = ScreenDrawing.COLORS.get(i);
            boolean picked = color == pen;
            if (picked) graphics.fill(x - 2, y - 2, x + size + 2, y + size + 2, 0xFF101114);
            graphics.fill(x - 1, y - 1, x + size + 1, y + size + 1, picked ? 0xFFFFFFFF : ScreenRenderer.DIM);
            graphics.fill(x, y, x + size, y + size, 0xFF000000 | color);
        }
        graphics.pose().popMatrix();
    }

    /** Swatches are as tall as lets every color fit over the page, up to most of a key. */
    private int swatchSize() { return Math.clamp((wellBottom - wellTop - 6) / ScreenDrawing.COLORS.size() - 3, 4, KEY - 6); }
    private int swatchTop(int index) { return wellBottom - 4 - (index + 1) * (swatchSize() + 3); }

    /** The swatch at a GUI position while the colors show, or -1. */
    int swatch(double x, double y) {
        if (!ScreenDrawing.choosing(view)) return -1;
        int size = swatchSize(), left = keyLeft(ScreenView.Part.COLOR) + (KEY - size) / 2;
        for (int i = 0; i < ScreenDrawing.COLORS.size(); i++)
            if (x >= left - 1 && x < left + size + 1 && y >= swatchTop(i) - 1 && y < swatchTop(i) + size + 1) return i;
        return -1;
    }

    /** The game's own panel, with the page in an inventory slot's well. */
    private void panel(GuiGraphicsExtractor graphics) {
        //? if >=26.3 {
        // 26.3 has no demo panel: the inventory's frame, its middle the panel's plain grey.
        nineSlice(graphics, SLOT, 0, 0, 176, 166, 4, left, top, right - left, bottom - top);
        graphics.fill(left + 4, top + 4, right - 4, bottom - 4, 0xFFC6C6C6);
        //?} else {
        /*nineSlice(graphics, PANEL, 0, 0, 248, 166, 4, left, top, right - left, bottom - top);
        *///?}
        nineSlice(graphics, SLOT, 7, 83, 18, 18, 1, wellLeft, wellTop, wellRight - wellLeft, wellBottom - wellTop);
    }

    /**
     * Part of a 256-pixel GUI texture at any size: its corners as they are, its edges and middle tiled. Drawing the
     * game's textures keeps the panel in step with resource packs.
     */
    private static void nineSlice(GuiGraphicsExtractor graphics, Identifier texture, int u, int v, int width, int height, int border, int x, int y, int w, int h) {
        int[] us = {u, u + border, u + width - border}, uw = {border, width - 2 * border, border};
        int[] vs = {v, v + border, v + height - border}, vh = {border, height - 2 * border, border};
        int[] xs = {x, x + border, x + w - border}, xw = {border, w - 2 * border, border};
        int[] ys = {y, y + border, y + h - border}, yh = {border, h - 2 * border, border};
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++)
                for (int dx = 0; dx < xw[i]; dx += uw[i])
                    for (int dy = 0; dy < yh[j]; dy += vh[j])
                        Draw.blit(graphics, texture, xs[i] + dx, ys[j] + dy, Math.min(uw[i], xw[i] - dx), Math.min(vh[j], yh[j] - dy),
                            us[i], vs[j], Math.min(uw[i], xw[i] - dx), Math.min(vh[j], yh[j] - dy), 256, 256, -1);
    }

    private static void icon(GuiGraphicsExtractor graphics, String[] rows, int x, int y, int color) {
        for (int r = 0; r < rows.length; r++)
            for (int c = 0; c < rows[r].length(); c++)
                if (rows[r].charAt(c) == '#') graphics.fill(x + c, y + r, x + c + 1, y + r + 1, color);
    }

    /** The address in the game's text field: what is being typed with its selection and caret, or else the page's address. */
    private void address(GuiGraphicsExtractor graphics) {
        int x0 = addressLeft(), x1 = addressRight(), y = barTop();
        String editing = ScreenInput.fieldText(view, ScreenView.Part.ADDRESS);
        Draw.sprite(graphics, editing != null ? FIELD_FOCUSED : FIELD, x0, y, x1 - x0, BAR, -1);
        int room = x1 - x0 - 8, textX = x0 + 4, textY = y + 6;
        if (editing == null) {
            String text = view.url.isBlank() ? ScreenView.fit("Enter an address", t -> font.width(t) <= room)
                : font.width(view.url) <= room ? view.url : font.plainSubstrByWidth(view.url, room - font.width("…")) + "…";
            graphics.text(font, text, textX, textY, view.url.isBlank() ? 0xFF707070 : 0xFFE0E0E0, true);
            return;
        }
        String shown = font.plainSubstrByWidth(editing, room - 6, true);
        //? if >=26.3 {
        graphics.text(font, shown, textX, textY, 0xFFE0E0E0, true);
        // Where 1.21.1's text call said it ended: past the text and its shadow.
        int end = textX + font.width(shown) + 1;
        if (ScreenInput.fieldSelected() && !shown.isEmpty()) graphics.textHighlight(textX, textY - 1, end - 1, textY + 9, true);
        //?} else {
        /*int end = graphics.text(font, shown, textX, textY, 0xFFE0E0E0, true);
        if (ScreenInput.fieldSelected() && !shown.isEmpty()) graphics.fill(RenderType.guiTextHighlight(), textX, textY - 1, end - 1, textY + 9, 0xFF0000FF);
        *///?}
        if (Util.getMillis() / 300 % 2 == 0) graphics.text(font, "_", end, textY, 0xFFE0E0E0, true);
    }

    private int barTop() { return wellBottom + GAP; }
    private int keyLeft(ScreenView.Part part) {
        return switch (part) {
            case BACK, FORWARD, RELOAD -> left + PAD + (part.ordinal() - 1) * (KEY + 2);
            // The keys after the address, from the right.
            default -> right - PAD - KEY - (ScreenView.Part.POWER.ordinal() - part.ordinal()) * (KEY + 2);
        };
    }
    private int addressLeft() { return keyLeft(ScreenView.Part.RELOAD) + KEY + 3; }
    private int addressRight() { return keyLeft(ScreenView.Part.DRAW) - 3; }

    /** The bar control at a GUI position, or null. */
    private ScreenView.Part part(double x, double y) {
        if (y < barTop() || y >= barTop() + BAR) return null;
        if (x >= addressLeft() && x < addressRight()) return ScreenView.Part.ADDRESS;
        for (var part : ScreenBezel.KEYS) if (x >= keyLeft(part) && x < keyLeft(part) + KEY) return part;
        return null;
    }

    //? if >=26.3 {
    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) { return clicked(event.x(), event.y(), event.button()); }
    //?} else
    //@Override public boolean mouseClicked(double x, double y, int button) { return clicked(x, y, button); }

    private boolean clicked(double x, double y, int button) {
        int swatch = swatch(x, y);
        if (swatch >= 0 && button == InputConstants.MOUSE_BUTTON_LEFT) {
            ScreenDrawing.pick(view, swatch);
            return true;
        }
        var part = ScreenInput.pointerLocked() ? null : part(x, y);
        if (part == null || button != InputConstants.MOUSE_BUTTON_LEFT || part != ScreenView.Part.ADDRESS && !ScreenBezel.enabled(view, part)) return false;
        if (part != ScreenView.Part.ADDRESS)
            Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1));
        ScreenInput.press(view, part);
        return true;
    }

    /** A GUI position in page space. */
    double[] page(double x, double y) { return new double[] {(x - pageLeft) / scale, (y - pageTop) / scale}; }

    @Override public boolean mouseScrolled(double x, double y, double deltaX, double deltaY) { return ScreenInput.scroll(deltaX, deltaY); }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void removed() {
        //? if >=26.3 {
        if (shape == CursorArt.PEN) SDLMouse.SDL_ShowCursor();
        shape = -1;
        //?} else
        //setCursor(Cursor.DEFAULT_CURSOR);
        ScreenInput.closed(view);
    }

    //? if >=26.3 {
    /** The page's cursor as the system's own, asked for each frame; the pen is drawn by the GUI over a hidden cursor. */
    private void setCursor(GuiGraphicsExtractor graphics, int awt) {
        var standard = switch (awt) {
            case Cursor.TEXT_CURSOR -> CursorTypes.IBEAM;
            case Cursor.HAND_CURSOR -> CursorTypes.POINTING_HAND;
            case Cursor.CROSSHAIR_CURSOR -> CursorTypes.CROSSHAIR;
            case Cursor.MOVE_CURSOR -> CursorTypes.RESIZE_ALL;
            case Cursor.E_RESIZE_CURSOR, Cursor.W_RESIZE_CURSOR -> CursorTypes.RESIZE_EW;
            case Cursor.N_RESIZE_CURSOR, Cursor.S_RESIZE_CURSOR -> CursorTypes.RESIZE_NS;
            default -> null;
        };
        if (standard != null) graphics.requestCursor(standard);
        boolean pen = awt == CursorArt.PEN;
        if (pen != (shape == CursorArt.PEN)) {
            if (pen) SDLMouse.SDL_HideCursor();
            else SDLMouse.SDL_ShowCursor();
        }
        shape = awt;
    }
    //?} else {
    /*// A cursor that shows nothing, while the GUI draws the pen in its place.
    private static long hidden() {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var image = org.lwjgl.glfw.GLFWImage.malloc(stack).set(1, 1, stack.calloc(4));
            return GLFW.glfwCreateCursor(image, 0, 0);
        }
    }

    // The page's cursor as the system's own; the pen is drawn by the GUI.
    private void setCursor(int awt) {
        if (awt == shape) return;
        shape = awt;
        if (cursor != 0) GLFW.glfwDestroyCursor(cursor);
        int standard = switch (awt) {
            case Cursor.TEXT_CURSOR -> GLFW.GLFW_IBEAM_CURSOR;
            case Cursor.HAND_CURSOR -> GLFW.GLFW_POINTING_HAND_CURSOR;
            case Cursor.CROSSHAIR_CURSOR -> GLFW.GLFW_CROSSHAIR_CURSOR;
            case Cursor.MOVE_CURSOR -> GLFW.GLFW_RESIZE_ALL_CURSOR;
            case Cursor.E_RESIZE_CURSOR, Cursor.W_RESIZE_CURSOR -> GLFW.GLFW_RESIZE_EW_CURSOR;
            case Cursor.N_RESIZE_CURSOR, Cursor.S_RESIZE_CURSOR -> GLFW.GLFW_RESIZE_NS_CURSOR;
            default -> 0;
        };
        cursor = awt == CursorArt.PEN ? hidden() : standard == 0 ? 0 : GLFW.glfwCreateStandardCursor(standard);
        GLFW.glfwSetCursor(Minecraft.getInstance().getWindow().handle(), cursor);
    }
    *///?}
}
