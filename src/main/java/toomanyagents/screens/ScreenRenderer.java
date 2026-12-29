package toomanyagents.screens;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import toomanyagents.ProjectColor;
import toomanyagents.TooManyAgentsClientSettings;
import toomanyagents.ui.Textures;
import net.minecraft.client.renderer.rendertype.RenderType;
//? if >=26.3 {
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
//?}
//? if >=26.4
import net.minecraft.client.renderer.pipeline.variant.TextRenderPipelineVariant;
//? if <26.3 {
/*import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
*///?}

/** Draws a screen: its stone body, the page, any popup, status, and the chin's fields. */
//? if >=26.3 {
final class ScreenRenderer extends EntityRenderer<ScreenEntity, ScreenRenderer.State> {
//?} else
//final class ScreenRenderer extends EntityRenderer<ScreenEntity> {
    static final int SURFACE = 0xFF0E1013, SLOT = 0xFF0B0C0E, BAR = 0xFF15171B, FIELD = 0xFF24272D, SELECTION = 0xFF35618F;
    static final int TEXT = 0xFFE6E8EB, STATUS = 0xFF9A9A9A, DIM = 0xFF6B717B, WARN = 0xFFE8A27C;
    /** A nametag's backdrop. */
    static final int LABEL = 0x40000000;
    /** Full bright. */
    private static final int LIGHT = 0xF000F0;
    /** Like vanilla's text type, but filtered smoothly with mipmaps so distant pages don't shimmer. */
    //? if >=26.4 {
    private static final Function<Identifier, RenderType> PAGE = Util.memoize(texture -> RenderType.create("too_many_agents_screen_page",
        RenderSetup.builder(stage -> RenderPipelines.text(new RenderPipelines.TextParameters(TextRenderPipelineVariant.WORLD, stage)))
            .withTexture("Sampler0", texture, () -> RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR, true))
            .useLightmap().sortOnUpload().createRenderSetup()));
    //?} else if >=26.3 {
    /*private static final Function<Identifier, RenderType> PAGE = Util.memoize(texture -> RenderType.create("too_many_agents_screen_page",
        RenderSetup.builder(RenderPipelines.TEXT).setOitPipelines(RenderPipelines.OIT_TEXT)
            .withTexture("Sampler0", texture, () -> RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR, true))
            .useLightmap().sortOnUpload().createRenderSetup()));
    *///?}
    //? if >=26.3 {
    /** Plain fills: text drawn with a white texel, as vanilla draws a text background. */
    private static final Identifier WHITE = Identifier.fromNamespaceAndPath("too_many_agents", "screen/white");
    private static boolean whiteLoaded;
    //?} else {
    /*private static final Function<Identifier, RenderType> PAGE = Util.memoize(texture -> RenderType.create(
        "too_many_agents_screen_page", DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP, VertexFormat.Mode.QUADS, 256, false, true,
        RenderType.CompositeState.builder()
            .setShaderState(RenderStateShard.RENDERTYPE_TEXT_SHADER)
            .setTextureState(new RenderStateShard.TextureStateShard(texture, true, true))
            .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
            .setLightmapState(RenderStateShard.LIGHTMAP)
            .createCompositeState(false)));
    *///?}

    /**
     * Where a screen's quads and text go: straight into the frame's buffers on 1.21.1; on 26.3 into the frame's
     * submissions, whose emitters run later in the frame with a copy of the pose.
     */
    record Canvas(/*? if >=26.3 {*/ SubmitNodeCollector out /*?} else {*/ /*MultiBufferSource out*//*?}*/) {
        void quads(PoseStack pose, RenderType type, BiConsumer<PoseStack.Pose, VertexConsumer> emit) {
            //? if >=26.3 {
            out.submitCustomGeometry(pose, type, emit::accept);
            //?} else
            //emit.accept(pose.last(), out.getBuffer(type));
        }

        /**
         * Translucent quads laid over what the screen has drawn so far. 26.3 draws a phase's render types in no fixed
         * order, so these go in a later one.
         */
        void overlay(PoseStack pose, RenderType type, BiConsumer<PoseStack.Pose, VertexConsumer> emit) {
            //? if >=26.3 {
            out.order(1).submitCustomGeometry(pose, type, emit::accept);
            //?} else
            //emit.accept(pose.last(), out.getBuffer(type));
        }

        void text(PoseStack pose, String text, float x, float y, int color, int light) {
            //? if >=26.3 {
            out.submitText(pose, x, y, FormattedCharSequence.forward(text, Style.EMPTY), false, Font.DisplayMode.NORMAL, light, color, 0, 0);
            //?} else
            //Minecraft.getInstance().font.drawInBatch(text, x, y, color, false, pose.last().pose(), out, Font.DisplayMode.NORMAL, 0, light);
        }
    }

    /** Vanilla's text type: a texture drawn with the lightmap. */
    static RenderType textType(Identifier texture) {
        //? if >=26.3 {
        return RenderTypes.text(texture);
        //?} else
        //return RenderType.text(texture);
    }

    ScreenRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    //? if >=26.3 {
    /** A screen's view, which its submit reads live, and its place and project color. */
    static final class State extends EntityRenderState {
        ScreenView view;
        Vec3 position;
        int tint;
    }

    @Override public State createRenderState() { return new State(); }

    @Override public void extractRenderState(ScreenEntity screen, State state, float partialTick) {
        super.extractRenderState(screen, state, partialTick);
        state.view = ScreenViews.view(screen);
        state.position = screen.position();
        state.tint = ProjectColor.worldRgb(screen.color());
    }

    @Override public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a screen", () -> draw(state.view, state.position, state.tint, pose, new Canvas(collector), state.lightCoords));
    }
    //?} else {
    /*@Override public Identifier getTextureLocation(ScreenEntity screen) { return null; }

    @Override public void render(ScreenEntity screen, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a screen",
            () -> draw(ScreenViews.view(screen), screen.position(), ProjectColor.worldRgb(screen.color()), pose, new Canvas(buffers), light));
    }
    *///?}

    private static void draw(ScreenView view, Vec3 position, int tint, PoseStack pose, Canvas canvas, int light) {
        view.prepare();
        pose.pushPose();
        // Page space: x right and y down across the page in blocks from its top-left corner; -z comes toward the viewer.
        var origin = view.topLeft.subtract(position);
        pose.translate(origin.x, origin.y, origin.z);
        Vec3 r = view.rightVector, n = view.normal, u = view.upVector;
        pose.mulPose(new Matrix4f(
            (float) r.x, (float) r.y, (float) r.z, 0,
            (float) -u.x, (float) -u.y, (float) -u.z, 0,
            (float) -n.x, (float) -n.y, (float) -n.z, 0,
            0, 0, 0, 1));
        ScreenBezel.draw(pose, canvas, view, light, tint);
        page(pose, canvas, view);
        swatches(canvas, pose, view);
        address(pose, canvas, view);
        label(pose, canvas, view, light);
        pose.popPose();
    }

    /** The page in page space, with any popup, status or blank page's buttons: all a screen's GUI shows of it. */
    static void page(PoseStack pose, Canvas canvas, ScreenView view) {
        double w = view.pageWidth, h = view.pageHeight;

        if (view.picker != null && view.picker.painted()) texture(canvas, pose, view.picker.texture(), 0, 0, w, h, 0, true);
        else if (view.picker == null && view.painted() && view.browser != null && !view.crashed) texture(canvas, pose, view.pageTexture(), 0, 0, w, h, 0, false);
        // Another player's page, as they share it.
        else if (!view.owned && view.painted()) texture(canvas, pose, view.pageTexture(), 0, 0, w, h, 0, false);
        else if (view.url.isBlank()) offGlow(canvas, pose, view);
        else rect(canvas, pose, 0, 0, w, h, 0, SURFACE);
        if (view.popupVisible()) {
            var b = view.popupBounds;
            double sx = w / view.pixelWidth, sy = h / view.pixelHeight;
            texture(canvas, pose, view.popupTexture(), b.x * sx, b.y * sy, (b.x + b.width) * sx, (b.y + b.height) * sy, -0.001, false);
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
                text(pose, canvas, line, w / 2, y, size, STATUS, true, -0.002);
                y += size * 1.4;
            }
        }
        // Another player's screen is only a switched-off panel here, unless they share it.
        if (view.url.isBlank() && view.owned) blankButtons(pose, canvas, view);
    }

    private static final java.util.Map<String, Identifier> OFF_GLOWS = new java.util.HashMap<>();

    /**
     * A switched-off tube, like an unlinked station's: the glass is faintly lit and darkens over its last few texels
     * toward the rim, round at the corners. The falloff is a fixed width, so a big screen stays flat across its middle.
     */
    private static void offGlow(Canvas canvas, PoseStack pose, ScreenView view) {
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
                    image.setPixelABGR(c, r, 0xFF000000 | blue << 16 | green << 8 | red);
                }
            var glow = Identifier.fromNamespaceAndPath("too_many_agents", "screen/off_" + key);
            Textures.register(glow, image);
            return glow;
        });
        float x1 = (float) view.pageWidth, y1 = (float) view.pageHeight;
        canvas.quads(pose, textType(id), (p, out) -> {
            var m = p.pose();
            out.addVertex(m, 0, 0, 0).setColor(-1).setUv(0, 0).setLight(LIGHT);
            out.addVertex(m, 0, y1, 0).setColor(-1).setUv(0, 1).setLight(LIGHT);
            out.addVertex(m, x1, y1, 0).setColor(-1).setUv(1, 1).setLight(LIGHT);
            out.addVertex(m, x1, 0, 0).setColor(-1).setUv(1, 0).setLight(LIGHT);
        });
    }

    private static String status(ScreenView view) {
        // The picker shows its own errors and needs no browser.
        if (view.picker != null) return null;
        if (!view.fileError.isEmpty()) return view.fileError;
        if (view.url.isBlank()) return null;
        if (Chromium.phase() == Chromium.Phase.UPDATE_MOD && asksForBrowser(view))
            return "Update Too Many Agents to view pages.\nClick for details.";
        if (asksForBrowser(view)) return Chromium.retryable() ? "Could not download the browser.\nClick to try again."
            : Chromium.download() == Chromium.Download.UPDATE ? "Pages need a " + Chromium.downloadMegabytes() + " MB browser update.\nClick to download it."
            : "Pages need a " + Chromium.downloadMegabytes() + " MB browser download.\nClick to download it.";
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
        if (view.picker != null || !view.fileError.isEmpty() || view.url.isBlank()) return false;
        if (Chromium.phase() != Chromium.Phase.WAITING && Chromium.phase() != Chromium.Phase.UPDATE_MOD && !Chromium.retryable()) return false;
        return view.owned || view.browser == null && !view.painted() && ScreenLink.loads(view);
    }

    private static void blankButtons(PoseStack pose, Canvas canvas, ScreenView view) {
        var font = Minecraft.getInstance().font;
        var actions = ScreenView.BlankAction.values();
        // One text size for all buttons, narrowed so the longest label fits.
        var first = view.blankBounds(actions[0]);
        double size = first.height() * 0.36;
        for (var action : actions) size = Math.min(size, first.width() * 0.85 * 9 / (13 + font.width(blankLabel(action))));
        for (var action : actions) {
            var b = view.blankBounds(action);
            rect(canvas, pose, b.x(), b.y(), b.x() + b.width(), b.y() + b.height(), -0.002, FIELD);
            String label = blankLabel(action);
            double pixel = size / 9, x = b.x() + (b.width() - (13 + font.width(label)) * pixel) / 2;
            double y = b.y() + (b.height() - size) / 2;
            var mask = switch (action) {
                case TERMINAL -> FilePicker.TERMINAL_ICON;
                case FILES -> FilePicker.FILES_ICON;
                case ADDRESS -> WEB_ICON;
            };
            icon(canvas, pose, mask, x, y, pixel, TEXT, -0.003);
            text(pose, canvas, label, x + 13 * pixel, y, size, TEXT, false, -0.003);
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
    private static void swatches(Canvas canvas, PoseStack pose, ScreenView view) {
        if (!ScreenDrawing.choosing(view)) return;
        int pen = ScreenDrawing.pen();
        double ring = view.band / 10;
        for (int i = 0; i < ScreenDrawing.COLORS.size(); i++) {
            var b = view.swatch(i);
            int color = ScreenDrawing.COLORS.get(i);
            boolean picked = color == pen;
            if (picked) rect(canvas, pose, b.x() - 2 * ring, b.y() - 2 * ring, b.x() + b.width() + 2 * ring, b.y() + b.height() + 2 * ring, -0.003, SURFACE);
            rect(canvas, pose, b.x() - ring, b.y() - ring, b.x() + b.width() + ring, b.y() + b.height() + ring, -0.004, picked ? TEXT : DIM);
            rect(canvas, pose, b.x(), b.y(), b.x() + b.width(), b.y() + b.height(), -0.005, 0xFF000000 | color);
        }
    }

    /**
     * The screen's name on the wall, like a nametag in its project's color, while you look at the screen or always if
     * you choose. Click it to rename the screen.
     */
    private static void label(PoseStack pose, Canvas canvas, ScreenView view, int light) {
        String editing = ScreenInput.fieldText(view, ScreenView.Part.NAME);
        var mc = Minecraft.getInstance();
        boolean looking = ScreenInput.aimed(view) || mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult hit && hit.getEntity() == view.screen;
        boolean shown = editing != null || looking || TooManyAgentsClientSettings.get().screenNames();
        // Another player's screen says whose it is, never its name, the same for every player.
        String text = view.owned ? ScreenView.label(view.screen.record().name(), view.screen.holder())
            : ScreenView.label(toomanyagents.stations.Stations.atStart(ScreenViews.ownerName(view.screen.owner())) + "'s screen", view.screen.holder());
        view.placeLabel(!shown || mc.gui.hud.isHidden() ? null : editing != null ? editing : text);
        if (view.labelText == null) return;
        double pixel = ScreenView.LABEL_PIXEL, x = view.labelLeft + pixel, y = view.labelTop + pixel, z = ScreenView.LABEL_Z;
        rect(canvas, pose, view.labelLeft, view.labelTop, view.labelRight, view.labelBottom, z, LABEL);
        double end = x + Minecraft.getInstance().font.width(view.labelText) * pixel;
        if (editing != null && ScreenInput.fieldSelected() && !editing.isEmpty()) rect(canvas, pose, x, y - pixel, end, y + 8 * pixel, z - 0.001, SELECTION);
        toomanyagents.ui.NametagShade.draw(0xFF000000 | ProjectColor.nameRgb(view.screen.color()), light, (shade, lit) ->
            fieldText(pose, canvas, view.labelText, x, y, z - 0.002, pixel, shade, lit));
        if (editing != null && Util.getMillis() / 500 % 2 == 0) rect(canvas, pose, end, y - pixel, end + pixel, y + 8 * pixel, z - 0.003, TEXT);
    }

    /** The chin's address field, sunk into the stone. */
    private static void address(PoseStack pose, Canvas canvas, ScreenView view) {
        var font = Minecraft.getInstance().font;
        double pixel = view.fontPixel() * ScreenEntity.PX;
        int room = (int) ((view.end(ScreenView.Part.ADDRESS) - view.start(ScreenView.Part.ADDRESS)) / pixel - 3);
        String address = view.url.isBlank() ? (view.owned ? ScreenView.fit("Enter an address", text -> font.width(text) <= room) : "")
            : font.width(view.url) <= room ? view.url : font.plainSubstrByWidth(view.url, room - font.width("…")) + "…";
        field(pose, canvas, view, ScreenView.Part.ADDRESS, address, view.url.isBlank() ? DIM : TEXT);
    }

    /** A field: the text being typed with its caret and selection, or else what it shows at rest. */
    private static void field(PoseStack pose, Canvas canvas, ScreenView view, ScreenView.Part part, String resting, int restingColor) {
        var font = Minecraft.getInstance().font;
        String editing = ScreenInput.fieldText(view, part);
        double left = view.start(part), right = view.end(part), top = view.bandTop(), bottom = top + view.band;
        // The field's floor, sunk into the chin by its relief.
        double floor = ScreenBezel.FRONT + view.relief;
        rect(canvas, pose, left, top, right, bottom, floor, editing != null ? BAR : SLOT);
        // Font pixels: capitals are 7 tall, centred, with a pixel and a half before the text.
        double pixel = view.fontPixel() * ScreenEntity.PX, x = left + pixel * 1.5, y = top + (view.band - 7 * pixel) / 2;
        int room = Math.max(0, (int) ((right - left) / pixel - 3));
        if (editing == null) {
            fieldText(pose, canvas, resting, x, y, floor - 0.002, pixel, restingColor);
            return;
        }
        String shown = font.plainSubstrByWidth(editing, room, true);
        double end = x + font.width(shown) * pixel;
        if (ScreenInput.fieldSelected() && !shown.isEmpty()) rect(canvas, pose, x, y - pixel, end, y + 8 * pixel, floor - 0.001, SELECTION);
        fieldText(pose, canvas, shown, x, y, floor - 0.002, pixel, TEXT);
        if (Util.getMillis() / 500 % 2 == 0) rect(canvas, pose, end, y - pixel, end + pixel, y + 8 * pixel, floor - 0.003, TEXT);
    }

    private static void fieldText(PoseStack pose, Canvas canvas, String text, double x, double y, double z, double pixel, int color) {
        fieldText(pose, canvas, text, x, y, z, pixel, color, LIGHT);
    }

    private static void fieldText(PoseStack pose, Canvas canvas, String text, double x, double y, double z, double pixel, int color, int light) {
        pose.pushPose();
        pose.translate(x, y, z);
        pose.scale((float) pixel, (float) pixel, (float) pixel);
        canvas.text(pose, text, 0, 0, color, light);
        pose.popPose();
    }

    private static void icon(Canvas canvas, PoseStack pose, String[] mask, double x, double y, double pixel, int color, double z) {
        for (int j = 0; j < mask.length; j++)
            for (int i = 0; i < mask[j].length(); i++)
                if (mask[j].charAt(i) == '#') rect(canvas, pose, x + i * pixel, y + j * pixel, x + (i + 1) * pixel, y + (j + 1) * pixel, z, color);
    }

    /** flipped is for textures drawn by the GPU, whose first row is the bottom; Chromium's frames start at the top. */
    private static void texture(Canvas canvas, PoseStack pose, Identifier texture, double x0, double y0, double x1, double y1, double z, boolean flipped) {
        float top = flipped ? 1 : 0, bottom = 1 - top;
        canvas.quads(pose, PAGE.apply(texture), (p, out) -> {
            var m = p.pose();
            // Counter-clockwise as seen from the front.
            out.addVertex(m, (float) x0, (float) y0, (float) z).setColor(-1).setUv(0, top).setLight(LIGHT);
            out.addVertex(m, (float) x0, (float) y1, (float) z).setColor(-1).setUv(0, bottom).setLight(LIGHT);
            out.addVertex(m, (float) x1, (float) y1, (float) z).setColor(-1).setUv(1, bottom).setLight(LIGHT);
            out.addVertex(m, (float) x1, (float) y0, (float) z).setColor(-1).setUv(1, top).setLight(LIGHT);
        });
    }

    /** A filled rectangle. Its texture coordinates are for the white texel 26.3 draws it with, and 1.21.1 ignores them. */
    static void rect(Canvas canvas, PoseStack pose, double x0, double y0, double x1, double y1, double z, int color) {
        canvas.quads(pose, rectType(), (p, out) -> {
            var m = p.pose();
            out.addVertex(m, (float) x0, (float) y0, (float) z).setColor(color).setUv(0, 0).setLight(LIGHT);
            out.addVertex(m, (float) x0, (float) y1, (float) z).setColor(color).setUv(0, 0).setLight(LIGHT);
            out.addVertex(m, (float) x1, (float) y1, (float) z).setColor(color).setUv(0, 0).setLight(LIGHT);
            out.addVertex(m, (float) x1, (float) y0, (float) z).setColor(color).setUv(0, 0).setLight(LIGHT);
        });
    }

    private static RenderType rectType() {
        //? if >=26.3 {
        if (!whiteLoaded) {
            whiteLoaded = true;
            var image = new NativeImage(1, 1, false);
            image.setPixelABGR(0, 0, -1);
            Textures.register(WHITE, image);
        }
        return RenderTypes.text(WHITE);
        //?} else
        //return RenderType.textBackground();
    }

    /** Text whose capital letters are about size blocks tall, left-aligned or centred on x. */
    private static void text(PoseStack pose, Canvas canvas, String text, double x, double y, double size, int color, boolean centred, double z) {
        var font = Minecraft.getInstance().font;
        float scale = (float) (size / 9);
        pose.pushPose();
        pose.translate(x, y, z);
        pose.scale(scale, scale, scale);
        float left = centred ? -font.width(text) / 2f : 0;
        canvas.text(pose, text, left, 1, color, LIGHT);
        pose.popPose();
    }

}
