package toomanyagents.screens;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.function.Function;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import toomanyagents.ProjectColor;
import toomanyagents.TooManyAgentsClientSettings;

/** Draws a screen: its stone body, the page, any popup, status, and the chin's fields. */
final class ScreenRenderer extends EntityRenderer<ScreenEntity> {
    static final int SURFACE = 0xFF0E1013, SLOT = 0xFF0B0C0E, BAR = 0xFF15171B, FIELD = 0xFF24272D, SELECTION = 0xFF35618F;
    static final int TEXT = 0xFFE6E8EB, STATUS = 0xFF9A9A9A, DIM = 0xFF6B717B, WARN = 0xFFE8A27C;
    /** A nametag's backdrop. */
    static final int LABEL = 0x40000000;
    private static final int LIGHT = LightTexture.FULL_BRIGHT;
    /** Like vanilla's text type, but filtered smoothly with mipmaps so distant pages don't shimmer. */
    private static final Function<ResourceLocation, RenderType> PAGE = Util.memoize(texture -> RenderType.create(
        "too_many_agents_screen_page", DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP, VertexFormat.Mode.QUADS, 256, false, true,
        RenderType.CompositeState.builder()
            .setShaderState(RenderStateShard.RENDERTYPE_TEXT_SHADER)
            .setTextureState(new RenderStateShard.TextureStateShard(texture, true, true))
            .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
            .setLightmapState(RenderStateShard.LIGHTMAP)
            .createCompositeState(false)));

    ScreenRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    @Override public ResourceLocation getTextureLocation(ScreenEntity screen) { return null; }

    @Override public void render(ScreenEntity screen, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a screen", () -> draw(screen, yaw, partialTick, pose, buffers, light));
    }

    private void draw(ScreenEntity screen, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        var view = ScreenViews.view(screen);
        view.prepare();
        pose.pushPose();
        // Page space: x right and y down across the page in blocks from its top-left corner; -z comes toward the viewer.
        var origin = view.topLeft.subtract(screen.position());
        pose.translate(origin.x, origin.y, origin.z);
        Vec3 r = view.rightVector, n = view.normal, u = view.upVector;
        pose.mulPose(new Matrix4f(
            (float) r.x, (float) r.y, (float) r.z, 0,
            (float) -u.x, (float) -u.y, (float) -u.z, 0,
            (float) -n.x, (float) -n.y, (float) -n.z, 0,
            0, 0, 0, 1));
        ScreenBezel.draw(pose, buffers, view, light, ProjectColor.worldRgb(screen.color()));
        page(pose, buffers, view);
        swatches(buffers, pose.last().pose(), view);
        address(pose, buffers, view);
        label(pose, buffers, view);
        pose.popPose();
    }

    /** The page in page space, with any popup, status or blank page's buttons: all a screen's GUI shows of it. */
    static void page(PoseStack pose, MultiBufferSource buffers, ScreenView view) {
        var matrix = pose.last().pose();
        double w = view.pageWidth, h = view.pageHeight;

        if (view.picker != null && view.picker.painted()) texture(buffers, matrix, view.picker.texture(), 0, 0, w, h, 0, true);
        else if (view.picker == null && view.painted() && view.browser != null && !view.crashed) texture(buffers, matrix, view.pageTexture(), 0, 0, w, h, 0, false);
        // Another player's page, as they share it.
        else if (!view.owned && view.painted()) texture(buffers, matrix, view.pageTexture(), 0, 0, w, h, 0, false);
        else if (view.url.isBlank()) offGlow(buffers, matrix, view);
        else rect(buffers, matrix, 0, 0, w, h, 0, SURFACE);
        if (view.popupVisible()) {
            var b = view.popupBounds;
            double sx = w / view.pixelWidth, sy = h / view.pixelHeight;
            texture(buffers, matrix, view.popupTexture(), b.x * sx, b.y * sy, (b.x + b.width) * sx, (b.y + b.height) * sy, -0.001, false);
        }

        String status = status(view);
        if (status != null) {
            // Scales with the screen, narrowed so its widest line fits.
            var lines = status.split("\n");
            int widest = java.util.Arrays.stream(lines).mapToInt(Minecraft.getInstance().font::width).max().orElse(1);
            double size = Math.min(Math.clamp(h * 0.05, 0.08, 0.2), w * 0.8 * 9 / widest);
            double y = h / 2 - size * (1.4 * lines.length - 0.4) / 2;
            if (view.url.isBlank()) {
                // Below the blank page's buttons, kept inside the page.
                var lower = view.blankBounds(ScreenView.BlankAction.ADDRESS);
                double below = lower.y() + lower.height(), gap = lower.height() * 0.25;
                size = Math.min(size, Math.max(0, h - below - gap * 2));
                y = below + gap;
            }
            for (var line : lines) {
                text(pose, buffers, line, w / 2, y, size, STATUS, true, -0.002);
                y += size * 1.4;
            }
        }
        // Another player's screen is only a switched-off panel here, unless they share it.
        if (view.url.isBlank() && view.owned) blankButtons(pose, buffers, view);
    }

    private static final java.util.Map<String, ResourceLocation> OFF_GLOWS = new java.util.HashMap<>();

    /**
     * A switched-off tube, like an unlinked station's: the glass is faintly lit and darkens over its last few texels
     * toward the rim, round at the corners. The falloff is a fixed width, so a big screen stays flat across its middle.
     */
    private static void offGlow(MultiBufferSource buffers, Matrix4f m, ScreenView view) {
        int w = (int) Math.round(view.pageWidth / ScreenEntity.PX), h = view.blocksHigh * 16 - 1 - view.chinPixels;
        var id = OFF_GLOWS.computeIfAbsent(w + "x" + h, key -> {
            var image = new NativeImage(w, h, false);
            // Texels from the rim to full light, a step each.
            int fade = 5;
            for (int r = 0; r < h; r++)
                for (int c = 0; c < w; c++) {
                    double dx = Math.max(0, Math.abs(c + 0.5 - w / 2.0) - (w / 2.0 - fade));
                    double dy = Math.max(0, Math.abs(r + 0.5 - h / 2.0) - (h / 2.0 - fade));
                    double t = Math.floor(Math.max(0, fade - Math.hypot(dx, dy)) + 0.5) / fade;
                    // From the page's surface to a dim blue-gray; ABGR.
                    int red = (int) Math.round(0x0E + t * (0x1C - 0x0E)), green = (int) Math.round(0x10 + t * (0x1F - 0x10)), blue = (int) Math.round(0x13 + t * (0x22 - 0x13));
                    image.setPixelRGBA(c, r, 0xFF000000 | blue << 16 | green << 8 | red);
                }
            var glow = ResourceLocation.fromNamespaceAndPath("too_many_agents", "screen/off_" + key);
            Minecraft.getInstance().getTextureManager().register(glow, new DynamicTexture(image));
            return glow;
        });
        var out = buffers.getBuffer(RenderType.text(id));
        float x1 = (float) view.pageWidth, y1 = (float) view.pageHeight;
        out.addVertex(m, 0, 0, 0).setColor(-1).setUv(0, 0).setLight(LIGHT);
        out.addVertex(m, 0, y1, 0).setColor(-1).setUv(0, 1).setLight(LIGHT);
        out.addVertex(m, x1, y1, 0).setColor(-1).setUv(1, 1).setLight(LIGHT);
        out.addVertex(m, x1, 0, 0).setColor(-1).setUv(1, 0).setLight(LIGHT);
    }

    private static String status(ScreenView view) {
        // The picker shows its own errors and needs no browser.
        if (view.picker != null) return null;
        if (!view.fileError.isEmpty()) return view.fileError;
        if (view.url.isBlank()) return null;
        if (asksForBrowser(view)) return Chromium.retryable() ? "Could not download the browser.\nClick to try again."
            : Chromium.download() == Chromium.Download.UPDATE ? "Too Many Agents needs a 150 MB browser update.\nClick to download it."
            : "Pages need a 150 MB browser download.\nClick to download it.";
        // Another player's link shows only its address while it doesn't load here.
        if (!view.owned && (ScreenLink.status(view) != null || view.browser == null)) return ScreenLink.status(view);
        if (view.crashed) return "The page crashed. Click to reload.";
        if (Chromium.phase() != Chromium.Phase.READY) return Chromium.progress();
        if (view.browser == null && !ScreenViews.canOpen()) return ScreenViews.FULL;
        if (!view.painted()) return "Loading…";
        return null;
    }

    /** Whether the screen waits on the player's yes to download the browser, or to try again: their own page, or a link another player shares. */
    static boolean asksForBrowser(ScreenView view) {
        if (Chromium.phase() != Chromium.Phase.WAITING && !Chromium.retryable() || view.picker != null || !view.fileError.isEmpty() || view.url.isBlank()) return false;
        return view.owned || view.browser == null && !view.painted() && ScreenLink.loads(view);
    }

    private static void blankButtons(PoseStack pose, MultiBufferSource buffers, ScreenView view) {
        var font = Minecraft.getInstance().font;
        var actions = ScreenView.BlankAction.values();
        // One text size for all buttons, narrowed so the longest label fits.
        var first = view.blankBounds(actions[0]);
        double size = first.height() * 0.36;
        for (var action : actions) size = Math.min(size, first.width() * 0.85 * 9 / (13 + font.width(blankLabel(action))));
        for (var action : actions) {
            var b = view.blankBounds(action);
            rect(buffers, pose.last().pose(), b.x(), b.y(), b.x() + b.width(), b.y() + b.height(), -0.002, FIELD);
            String label = blankLabel(action);
            double pixel = size / 9, x = b.x() + (b.width() - (13 + font.width(label)) * pixel) / 2;
            double y = b.y() + (b.height() - size) / 2;
            var mask = switch (action) {
                case TERMINAL -> FilePicker.TERMINAL_ICON;
                case FILES -> FilePicker.FILES_ICON;
                case ADDRESS -> WEB_ICON;
            };
            icon(buffers, pose.last().pose(), mask, x, y, pixel, TEXT, -0.003);
            text(pose, buffers, label, x + 13 * pixel, y, size, TEXT, false, -0.003);
        }
    }

    private static final String[] WEB_ICON = {
        "..#####..",
        ".#.#.#.#.",
        "#.#...#.#",
        "#########",
        "#.#...#.#",
        "#########",
        "#.#...#.#",
        ".#.#.#.#.",
        "..#####.."};

    private static String blankLabel(ScreenView.BlankAction action) {
        return switch (action) {
            case FILES -> "Open a file or folder";
            case TERMINAL -> "Open a terminal";
            case ADDRESS -> "Open a URL or search the web";
        };
    }

    /** The pen's colors, while chosen, on the glass beside the Color key, rimmed gray to show on any page, the picked one ringed. */
    private static void swatches(MultiBufferSource buffers, Matrix4f m, ScreenView view) {
        if (!ScreenDrawing.choosing(view)) return;
        int pen = ScreenDrawing.pen();
        double ring = view.band / 10;
        for (int i = 0; i < ScreenDrawing.COLORS.size(); i++) {
            var b = view.swatch(i);
            int color = ScreenDrawing.COLORS.get(i);
            boolean picked = color == pen;
            if (picked) rect(buffers, m, b.x() - 2 * ring, b.y() - 2 * ring, b.x() + b.width() + 2 * ring, b.y() + b.height() + 2 * ring, -0.003, SURFACE);
            rect(buffers, m, b.x() - ring, b.y() - ring, b.x() + b.width() + ring, b.y() + b.height() + ring, -0.004, picked ? TEXT : DIM);
            rect(buffers, m, b.x(), b.y(), b.x() + b.width(), b.y() + b.height(), -0.005, 0xFF000000 | color);
        }
    }

    /**
     * The screen's name on the wall, like a nametag in its project's color, while you look at the screen or always if
     * you choose. Click it to rename the screen.
     */
    private static void label(PoseStack pose, MultiBufferSource buffers, ScreenView view) {
        String editing = ScreenInput.fieldText(view, ScreenView.Part.NAME);
        var mc = Minecraft.getInstance();
        boolean looking = ScreenInput.aimed(view) || mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult hit && hit.getEntity() == view.screen;
        boolean shown = editing != null || looking || TooManyAgentsClientSettings.get().screenNames();
        // Another player's screen says whose it is, never its name, the same for every player.
        String text = view.owned ? ScreenView.label(view.screen.record().name(), view.screen.holder())
            : ScreenView.label(toomanyagents.stations.Stations.atStart(ScreenViews.ownerName(view.screen.owner())) + "'s screen", view.screen.holder());
        view.placeLabel(!shown || mc.options.hideGui ? null : editing != null ? editing : text);
        if (view.labelText == null) return;
        var matrix = pose.last().pose();
        double pixel = ScreenView.LABEL_PIXEL, x = view.labelLeft + pixel, y = view.labelTop + pixel, z = ScreenView.LABEL_Z;
        rect(buffers, matrix, view.labelLeft, view.labelTop, view.labelRight, view.labelBottom, z, LABEL);
        double end = x + Minecraft.getInstance().font.width(view.labelText) * pixel;
        if (editing != null && ScreenInput.fieldSelected() && !editing.isEmpty()) rect(buffers, matrix, x, y - pixel, end, y + 8 * pixel, z - 0.001, SELECTION);
        fieldText(pose, buffers, view.labelText, x, y, z - 0.002, pixel, 0xFF000000 | ProjectColor.rgb(view.screen.color()));
        if (editing != null && Util.getMillis() / 500 % 2 == 0) rect(buffers, matrix, end, y - pixel, end + pixel, y + 8 * pixel, z - 0.003, TEXT);
    }

    /** The chin's address field, sunk into the stone. */
    private static void address(PoseStack pose, MultiBufferSource buffers, ScreenView view) {
        var font = Minecraft.getInstance().font;
        double pixel = view.fontPixel() * ScreenEntity.PX;
        int room = (int) ((view.end(ScreenView.Part.ADDRESS) - view.start(ScreenView.Part.ADDRESS)) / pixel - 3);
        String address = view.url.isBlank() ? (view.owned ? ScreenView.fit("Enter an address", text -> font.width(text) <= room) : "")
            : font.width(view.url) <= room ? view.url : font.plainSubstrByWidth(view.url, room - font.width("…")) + "…";
        field(pose, buffers, view, ScreenView.Part.ADDRESS, address, view.url.isBlank() ? DIM : TEXT);
    }

    /** A field: the text being typed with its caret and selection, or else what it shows at rest. */
    private static void field(PoseStack pose, MultiBufferSource buffers, ScreenView view, ScreenView.Part part, String resting, int restingColor) {
        var matrix = pose.last().pose();
        var font = Minecraft.getInstance().font;
        String editing = ScreenInput.fieldText(view, part);
        double left = view.start(part), right = view.end(part), top = view.bandTop(), bottom = top + view.band;
        // The field's floor, sunk into the chin by its relief.
        double floor = ScreenBezel.FRONT + view.relief;
        rect(buffers, matrix, left, top, right, bottom, floor, editing != null ? BAR : SLOT);
        // Font pixels: capitals are 7 tall, centred, with a pixel and a half before the text.
        double pixel = view.fontPixel() * ScreenEntity.PX, x = left + pixel * 1.5, y = top + (view.band - 7 * pixel) / 2;
        int room = Math.max(0, (int) ((right - left) / pixel - 3));
        if (editing == null) {
            fieldText(pose, buffers, resting, x, y, floor - 0.002, pixel, restingColor);
            return;
        }
        String shown = font.plainSubstrByWidth(editing, room, true);
        double end = x + font.width(shown) * pixel;
        if (ScreenInput.fieldSelected() && !shown.isEmpty()) rect(buffers, matrix, x, y - pixel, end, y + 8 * pixel, floor - 0.001, SELECTION);
        fieldText(pose, buffers, shown, x, y, floor - 0.002, pixel, TEXT);
        if (Util.getMillis() / 500 % 2 == 0) rect(buffers, matrix, end, y - pixel, end + pixel, y + 8 * pixel, floor - 0.003, TEXT);
    }

    private static void fieldText(PoseStack pose, MultiBufferSource buffers, String text, double x, double y, double z, double pixel, int color) {
        pose.pushPose();
        pose.translate(x, y, z);
        pose.scale((float) pixel, (float) pixel, (float) pixel);
        Minecraft.getInstance().font.drawInBatch(text, 0, 0, color, false, pose.last().pose(), buffers, Font.DisplayMode.NORMAL, 0, LIGHT);
        pose.popPose();
    }

    private static void icon(MultiBufferSource buffers, Matrix4f m, String[] mask, double x, double y, double pixel, int color, double z) {
        for (int j = 0; j < mask.length; j++)
            for (int i = 0; i < mask[j].length(); i++)
                if (mask[j].charAt(i) == '#') rect(buffers, m, x + i * pixel, y + j * pixel, x + (i + 1) * pixel, y + (j + 1) * pixel, z, color);
    }

    /** flipped is for textures drawn by OpenGL, whose first row is the bottom; Chromium's frames start at the top. */
    private static void texture(MultiBufferSource buffers, Matrix4f m, ResourceLocation texture, double x0, double y0, double x1, double y1, double z, boolean flipped) {
        var out = buffers.getBuffer(PAGE.apply(texture));
        float top = flipped ? 1 : 0, bottom = 1 - top;
        // Counter-clockwise as seen from the front.
        out.addVertex(m, (float) x0, (float) y0, (float) z).setColor(-1).setUv(0, top).setLight(LIGHT);
        out.addVertex(m, (float) x0, (float) y1, (float) z).setColor(-1).setUv(0, bottom).setLight(LIGHT);
        out.addVertex(m, (float) x1, (float) y1, (float) z).setColor(-1).setUv(1, bottom).setLight(LIGHT);
        out.addVertex(m, (float) x1, (float) y0, (float) z).setColor(-1).setUv(1, top).setLight(LIGHT);
    }

    static void rect(MultiBufferSource buffers, Matrix4f m, double x0, double y0, double x1, double y1, double z, int color) {
        var out = buffers.getBuffer(RenderType.textBackground());
        out.addVertex(m, (float) x0, (float) y0, (float) z).setColor(color).setLight(LIGHT);
        out.addVertex(m, (float) x0, (float) y1, (float) z).setColor(color).setLight(LIGHT);
        out.addVertex(m, (float) x1, (float) y1, (float) z).setColor(color).setLight(LIGHT);
        out.addVertex(m, (float) x1, (float) y0, (float) z).setColor(color).setLight(LIGHT);
    }

    /** Text whose capital letters are about size blocks tall, left-aligned or centred on x. */
    private static void text(PoseStack pose, MultiBufferSource buffers, String text, double x, double y, double size, int color, boolean centred, double z) {
        var font = Minecraft.getInstance().font;
        float scale = (float) (size / 9);
        pose.pushPose();
        pose.translate(x, y, z);
        pose.scale(scale, scale, scale);
        float left = centred ? -font.width(text) / 2f : 0;
        font.drawInBatch(text, left, 1, color, false, pose.last().pose(), buffers, Font.DisplayMode.NORMAL, 0, LIGHT);
        pose.popPose();
    }

}
