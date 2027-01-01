package toomanyagents.screens;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.resources.Identifier;
import net.minecraft.client.renderer.rendertype.RenderType;
//? if >=26.3
import net.minecraft.util.ARGB;
import toomanyagents.ui.Textures;

/**
 * A screen's stone body on the 16-per-block pixel grid: the bezel and its sides, the recesses of the page and the
 * chin's fields, the raised keys with their carved icons, the focus veins and mining cracks. Positions here are in
 * bezel pixels from the screen's top-left corner; depths are in page space, where -z comes toward the viewer.
 */
final class ScreenBezel {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final double PX = ScreenEntity.PX;
    /** The page glass, the bezel's front, a raised key's face and the wall behind. */
    static final double GLASS = 0, FRONT = -PX, BACK = PX;
    /** Full bright. */
    private static final int LIGHT = 0xF000F0;
    /** Baked directional shading, as vanilla shades block faces. */
    private static final float FACING = 0.8F, UP = 1.0F, DOWN = 0.5F, SIDE = 0.6F;
    private static final float CHIN = 0.94F, KEY_FACE = 1.32F;

    private static final Identifier STONE = Identifier.fromNamespaceAndPath("too_many_agents", "screen/bezel");
    /** Each crack texel's strength, 0 to 1, from the 16x16 tile that veins glow through. */
    private static final float[] CRACK = new float[256];
    private static final Stroke[] NO_STROKES = {};
    private static boolean loaded;

    private ScreenBezel() {}

    /** A key's icon as a 7x7 mask, and its carving. */
    record Icon(String[] rows, Stroke[] strokes) {
        Icon(String... rows) { this(rows, carve(rows)); }
    }
    private static final Icon
        BACK_ICON = new Icon("...#...", "..#....", ".#.....", "#######", ".#.....", "..#....", "...#..."),
        FORWARD_ICON = new Icon("...#...", "....#..", ".....#.", "#######", ".....#.", "....#..", "...#..."),
        RELOAD_ICON = new Icon("..###.#", ".#...##", "#...###", "#......", "#.....#", ".#...#.", "..###.."),
        LIVE_ICON = new Icon(".......", "..###..", ".#...#.", "#..#..#", ".#...#.", "..###..", "......."),
        LINK_ICON = new Icon(".......", "###.###", "#.#.#.#", "#.###.#", "#.#.#.#", "###.###", "......."),
        PRIVATE_ICON = new Icon(".......", ".......", "#.....#", ".#####.", "#.#.#.#", ".......", "......."),
        SOUND_ICON = new Icon("..#....", ".##..#.", "###...#", "###.#.#", "###...#", ".##..#.", "..#...."),
        MUTED_ICON = new Icon("..#....", ".##....", "###.#.#", "###..#.", "###.#.#", ".##....", "..#...."),
        POWER_ICON = new Icon("...#...", ".#.#.#.", "#..#..#", "#..#..#", "#.....#", ".#...#.", "..###.."),
        DRAW_ICON = new Icon(".....##", "....###", "...###.", "..###..", ".###...", ".##....", "#......"),
        COLOR_ICON = new Icon("#######", "#.....#", "#.....#", "#.....#", "#.....#", "#.....#", "#######"),
        CLEAR_ICON = new Icon("..###..", "#######", ".#.#.#.", ".#.#.#.", ".#.#.#.", ".#.#.#.", ".#####.");
    static final ScreenView.Part[] KEYS = {ScreenView.Part.BACK, ScreenView.Part.FORWARD, ScreenView.Part.RELOAD, ScreenView.Part.DRAW,
        ScreenView.Part.COLOR, ScreenView.Part.CLEAR, ScreenView.Part.SHARE, ScreenView.Part.SOUND, ScreenView.Part.POWER};

    /**
     * A key's icon. The share key's shows how the screen is shared: private, as a link, or live; to its owner by their
     * choice and to others by what they get of it. The sound key's shows whether it is muted, which for a screen shared
     * live is its owner's choice.
     */
    static Icon icon(ScreenView view, ScreenView.Part part) {
        return switch (part) {
            case BACK -> BACK_ICON;
            case FORWARD -> FORWARD_ICON;
            case RELOAD -> RELOAD_ICON;
            case DRAW -> DRAW_ICON;
            case COLOR -> COLOR_ICON;
            case CLEAR -> CLEAR_ICON;
            case SHARE -> switch (view.owned ? ScreenShare.mode(view)
                : ScreenPicture.shown(view) ? ScreenShare.Mode.LIVE : ScreenLink.linked(view) ? ScreenShare.Mode.LINK : ScreenShare.Mode.PRIVATE) {
                case PRIVATE -> PRIVATE_ICON;
                case LINK -> LINK_ICON;
                case LIVE -> LIVE_ICON;
            };
            case SOUND -> ScreenAudio.muted(view) ? MUTED_ICON : SOUND_ICON;
            default -> POWER_ICON;
        };
    }

    static void draw(PoseStack pose, ScreenRenderer.Canvas canvas, ScreenView view, int light, int tint) {
        load();
        int w = view.blocksWide * 16, h = view.blocksHigh * 16, ledge = h - view.chinPixels;
        double bandTop = ledge + 1, bandBottom = h - 1, pageRight = column(view.pageWidth);
        var regions = front(view);
        var address = ScreenView.Part.ADDRESS;
        float addressLight = ScreenInput.fieldText(view, address) != null ? 1.6F : 1;
        boolean carved = carved(view);
        canvas.quads(pose, ScreenRenderer.textType(STONE), (p, stone) -> {
            for (var r : regions) face(stone, p, r[0], r[1], r[2], r[3], FRONT, gray(r[4] * FACING), light);
            // The outer sides and back.
            wall(stone, p, 0, 0, w, 0, FRONT, BACK, gray(UP), light);
            wall(stone, p, 0, h, w, h, FRONT, BACK, gray(DOWN), light);
            wall(stone, p, 0, 0, 0, h, FRONT, BACK, gray(SIDE), light);
            wall(stone, p, w, 0, w, h, FRONT, BACK, gray(SIDE), light);
            face(stone, p, w, 0, 0, h, BACK, gray(DOWN), light);
            // The page's recess, then the address's, whose walls light while it's typed in.
            recess(stone, p, 1, 1, pageRight, ledge, GLASS, 1, light);
            recess(stone, p, column(view.start(address)), bandTop, column(view.end(address)), bandBottom, FRONT + view.relief, addressLight, light);
            for (var part : KEYS) key(stone, p, view, part, carved ? icon(view, part).strokes : NO_STROKES, light);
        });
        // The Color key's frame holds the pen's color.
        var color = ScreenView.Part.COLOR;
        if (enabled(view, color)) {
            double inset = (view.end(color) - view.start(color)) * 2 / 9;
            ScreenRenderer.rect(canvas, pose, view.start(color) + inset, view.top(color) + inset, view.end(color) - inset,
                view.bottom(color) - inset, keyZ(view, color) - 0.001, 0xFF000000 | ScreenDrawing.pen());
        }

        // The veins glow while the screen takes your input: a little while pointed at, further while typed into.
        boolean typing = ScreenInput.typing(view);
        if (typing || ScreenInput.pointing(view) && !ScreenInput.sneaking()) veins(canvas, pose, view, typing, tint);
        int stage = view.screen == null ? -1 : ScreenMining.stage(view.screen);
        if (stage >= 0) canvas.overlay(pose, crumbling(stage), (p, crack) -> {
            // The glass cracks too: the bezel alone is too thin to show it.
            for (var r : regions) face(crack, p, r[0], r[1], r[2], r[3], FRONT, -1, light);
            face(crack, p, 1, 1, pageRight, ledge, GLASS, -1, light);
            wall(crack, p, 0, 0, w, 0, FRONT, BACK, -1, light);
            wall(crack, p, 0, h, w, h, FRONT, BACK, -1, light);
            wall(crack, p, 0, 0, 0, h, FRONT, BACK, -1, light);
            wall(crack, p, w, 0, w, h, FRONT, BACK, -1, light);
        });
    }

    /** Vanilla's block-breaking overlay at a stage from 0 to 9. */
    private static RenderType crumbling(int stage) {
        //? if >=26.3 {
        return (Minecraft.getInstance().gameRenderer.useImprovedTransparency() ? ModelBakery.DESTROY_TYPES_OIT : ModelBakery.DESTROY_TYPES).get(stage);
        //?} else
        //return RenderType.crumbling(ModelBakery.BREAKING_LOCATIONS.get(stage));
    }

    /** What a control says while pointed at, in the world and in the screen's GUI. Nothing for the fields, or a key that does nothing. */
    static String hint(ScreenView view, ScreenView.Part part) {
        if (part == ScreenView.Part.NAME || part == ScreenView.Part.ADDRESS || !enabled(view, part)) return null;
        return switch (part) {
            case BACK -> "Back";
            case FORWARD -> "Forward";
            case RELOAD -> view.owned ? "Reload" : "Click to return to their page";
            case DRAW -> ScreenDrawing.on(view) ? "Stop drawing" : "Draw on the page";
            case COLOR -> ScreenDrawing.choosing(view) ? "Close colors" : "Choose a pen color";
            case CLEAR -> "Clear drawing";
            case SHARE -> ScreenShare.hint(view);
            // A screen shared live sounds for its viewers as it does for its owner.
            case SOUND -> "Click to " + (ScreenAudio.muted(view) ? "unmute" : "mute")
                + (view.owned && ScreenShare.mode(view) == ScreenShare.Mode.LIVE ? " for everyone" : "");
            default -> "Turn off";
        };
    }

    /**
     * Whether a key works. On another player's page shared as a link, only reload, back to their page, and sound do.
     * Clear works only while the page has a drawing.
     */
    static boolean enabled(ScreenView view, ScreenView.Part part) {
        return switch (part) {
            case BACK -> view.owned && view.canGoBack;
            case FORWARD -> view.owned && view.canGoForward;
            case RELOAD -> view.awake();
            case DRAW -> ScreenDrawing.available(view);
            case COLOR -> view.owned;
            case CLEAR -> view.owned && ScreenDrawing.strokes(view) > 0;
            case SHARE -> view.owned && ScreenShare.available();
            case SOUND -> view.owned || ScreenLink.linked(view);
            default -> view.owned && (!view.url.isBlank() || view.picker != null);
        };
    }

    /** A control's edge as a bezel column: the page, and so page-space x, starts a pixel in. */
    static double column(double x) { return x / PX + 1; }

    /**
     * The front's stone, as {left, top, right, bottom, shade}: lit top and left edges, shaded right and bottom, the
     * chin a little darker around its address and up any rail, and a lit ledge under the glass.
     */
    private static List<double[]> front(ScreenView view) {
        int w = view.blocksWide * 16, h = view.blocksHigh * 16, ledge = h - view.chinPixels;
        double pageRight = column(view.pageWidth);
        var out = new ArrayList<double[]>();
        out.add(new double[] {1, 0, w - 1, 1, 1.12});
        out.add(new double[] {0, 0, 1, h - 1, 1.06});
        out.add(new double[] {w - 1, 0, w, h - 1, 0.86});
        out.add(new double[] {0, h - 1, w, h, 0.78});
        out.add(new double[] {1, ledge, pageRight, ledge + 1, 1.10});
        if (view.rail) out.add(new double[] {pageRight, 1, w - 1, ledge + 1, CHIN});
        double[] edges = {1, column(view.start(ScreenView.Part.ADDRESS)), column(view.end(ScreenView.Part.ADDRESS)), w - 1};
        for (int i = 0; i < edges.length; i += 2)
            if (edges[i + 1] > edges[i]) out.add(new double[] {edges[i], ledge + 1, edges[i + 1], h - 1, CHIN});
        return out;
    }

    /** The four inner walls of a hole down to its floor, shaded by which way each faces. */
    private static void recess(VertexConsumer out, PoseStack.Pose p, double left, double top, double right, double bottom, double floor, float lift, int light) {
        wall(out, p, left, top, right, top, FRONT, floor, gray(DOWN * lift), light);
        wall(out, p, left, bottom, right, bottom, FRONT, floor, gray(UP * lift), light);
        wall(out, p, left, top, left, bottom, FRONT, floor, gray(SIDE * lift), light);
        wall(out, p, right, top, right, bottom, FRONT, floor, gray(SIDE * lift), light);
    }

    /** Whether the keys are more than a pixel or so tall from the camera, for what is carved in them to show. */
    private static boolean carved(ScreenView view) {
        var mc = Minecraft.getInstance();
        //? if >=26.3 {
        var camera = mc.gameRenderer.mainCamera();
        var eye = camera.position();
        double zoom = 1 / Math.tan(Math.toRadians(camera.getFov()) / 2);
        //?} else {
        /*var eye = mc.gameRenderer.getMainCamera().getPosition();
        double zoom = com.mojang.blaze3d.systems.RenderSystem.getProjectionMatrix().m11();
        *///?}
        return view.band * zoom * mc.getWindow().getHeight() / 2 > 1.5 * eye.distanceTo(view.center());
    }

    /**
     * A key stands proud of the chin, cut from its stone but lighter, with its icon carved on a 9x9 grid across the
     * face. Pressed, it sinks flush for a moment. Disabled, its carving fades. While the screen is drawn on, the Draw
     * key is lit: full-bright, pale, its carving dark.
     */
    private static void key(VertexConsumer out, PoseStack.Pose p, ScreenView view, ScreenView.Part part, Stroke[] icon, int light) {
        double left = column(view.start(part)), right = column(view.end(part)), top = column(view.top(part)), bottom = column(view.bottom(part));
        boolean pressed = ScreenInput.keyDown(view, part);
        boolean hovered = !pressed && ScreenInput.hoveredPart(view) == part;
        boolean enabled = enabled(view, part), lit = part == ScreenView.Part.DRAW && ScreenDrawing.on(view);
        double proud = FRONT - view.relief, z = keyZ(view, part);
        if (lit) light = LIGHT;
        // A hovered key lightens as a whole, sides and all.
        float lift = lit ? 1.7F : hovered ? 1.12F : 1, base = CHIN * KEY_FACE * FACING * lift * (pressed ? 0.92F : 1);
        if (!pressed) {
            wall(out, p, left, top, right, top, proud, FRONT, gray(UP * lift), light);
            wall(out, p, left, bottom, right, bottom, proud, FRONT, gray(DOWN * lift), light);
            wall(out, p, left, top, left, bottom, proud, FRONT, gray(SIDE * lift), light);
            wall(out, p, right, top, right, bottom, proud, FRONT, gray(SIDE * lift), light);
        }
        face(out, p, left, top, right, bottom, z, gray(base), light);
        // Carving: an enabled glyph is cut nearly black, a disabled one only a little darker than the key. The cell
        // below a glyph catches light.
        int cut = gray(base * (enabled ? lit ? 0.06F : 0.12F : 0.78F)), lip = gray(base * (enabled ? 1.15F : 1.05F));
        double cw = (right - left) / 9, ch = (bottom - top) / 9;
        for (var stroke : icon)
            face(out, p, left + stroke.left * cw, top + stroke.row * ch, left + stroke.right * cw,
                top + (stroke.row + 1) * ch, z - 0.0005, stroke.cut ? cut : lip, light);
    }

    /** A key's face: proud of the chin, or flush while pressed. */
    private static double keyZ(ScreenView view, ScreenView.Part part) {
        return ScreenInput.keyDown(view, part) ? FRONT - 0.0005 : FRONT - view.relief;
    }

    /** Adjacent pixels of the same shade share a textured face. */
    record Stroke(int left, int right, int row, boolean cut) {}

    private static Stroke[] carve(String... icon) {
        var strokes = new ArrayList<Stroke>();
        for (int row = 0; row < 9; row++) {
            for (int left = 0; left < 9;) {
                int shade = shade(icon, left, row);
                int right = left + 1;
                while (right < 9 && shade(icon, right, row) == shade) right++;
                if (shade != 0) strokes.add(new Stroke(left, right, row, shade < 0));
                left = right;
            }
        }
        return strokes.toArray(Stroke[]::new);
    }

    private static int shade(String[] icon, int x, int y) {
        return glyph(icon, x - 1, y - 1) ? -1 : glyph(icon, x - 1, y - 2) ? 1 : 0;
    }

    private static boolean glyph(String[] icon, int x, int y) {
        return y >= 0 && y < icon.length && x >= 0 && x < icon[y].length() && icon[y].charAt(x) == '#';
    }

    // Veins.

    /** A view's cached vein masks, rebuilt when its size or field layout changes. */
    static final class Veins {
        private final String layout;
        private final Identifier[] ids = new Identifier[2];

        private Veins(String layout) { this.layout = layout; }

        void release() {
            for (var id : ids) if (id != null) Textures.release(id);
        }
    }

    private static int nextVeins;

    /** Light from inside the stone glows through its cracks at the corners, reaching further when locked. Full-bright. */
    private static void veins(ScreenRenderer.Canvas canvas, PoseStack pose, ScreenView view, boolean locked, int tint) {
        int w = view.blocksWide * 16, h = view.blocksHigh * 16, ledge = h - view.chinPixels;
        double addressLeft = column(view.start(ScreenView.Part.ADDRESS)), addressRight = column(view.end(ScreenView.Part.ADDRESS)), pageRight = column(view.pageWidth);
        String layout = w + "x" + h + ":" + view.chinPixels + ":" + addressLeft + "-" + addressRight + ":" + pageRight;
        if (view.veins == null || !view.veins.layout.equals(layout)) {
            if (view.veins != null) view.veins.release();
            view.veins = new Veins(layout);
        }
        int state = locked ? 1 : 0;
        if (view.veins.ids[state] == null) {
            boolean[] glass = new boolean[w * h];
            for (int r = 0; r < h; r++)
                for (int c = 0; c < w; c++) {
                    boolean page = r >= 1 && r < ledge && c >= 1 && c < pageRight;
                    boolean band = r >= ledge + 1 && r < h - 1;
                    boolean field = band && c + 1 > addressLeft && c < addressRight;
                    glass[r * w + c] = page || field;
                }
            float[] alpha = mask(w, h, locked, glass);
            var image = new NativeImage(w, h, false);
            for (int r = 0; r < h; r++)
                for (int c = 0; c < w; c++) {
                    int gray = Math.round((0.75F + 0.25F * CRACK[(r % 16) * 16 + c % 16]) * 255), a = Math.round(alpha[r * w + c] * 255);
                    image.setPixelABGR(c, r, a << 24 | gray << 16 | gray << 8 | gray);
                }
            var id = Identifier.fromNamespaceAndPath("too_many_agents", "screen/veins_" + nextVeins++);
            Textures.register(id, image);
            view.veins.ids[state] = id;
        }
        canvas.overlay(pose, ScreenRenderer.textType(view.veins.ids[state]), (p, out) -> glow(out, p, w, h, ledge, pageRight, tint));
    }

    private static void glow(VertexConsumer out, PoseStack.Pose p, int w, int h, int ledge, double pageRight, int tint) {
        int color = 0xFF000000 | tint, fade = 0xFFFFFF & tint;
        // The front, just over the stone; glass and field holes are clear in the mask.
        double e = 0.01, z = FRONT - 0.0004;
        quad(out, p, new double[][] {{0, 0, z, 0, 0}, {0, h, z, 0, 1}, {w, h, z, 1, 1}, {w, 0, z, 1, 0}}, color, LIGHT, false);
        // The outer sides carry each edge texel's glow back toward the wall, fading.
        for (int row = 0; row < 2; row++) {
            double z0 = row == 0 ? FRONT : GLASS, z1 = row == 0 ? GLASS : BACK;
            int c2 = (row == 0 ? 0xF2000000 : 0x9E000000) | fade;
            double top = 0.5 / h, bottom = (h - 0.5) / h, leftU = 0.5 / w, rightU = (w - 0.5) / w;
            quad(out, p, new double[][] {{0, -e, z0, 0, top}, {w, -e, z0, 1, top}, {w, -e, z1, 1, top}, {0, -e, z1, 0, top}}, c2, LIGHT, true);
            quad(out, p, new double[][] {{0, h + e, z0, 0, bottom}, {w, h + e, z0, 1, bottom}, {w, h + e, z1, 1, bottom}, {0, h + e, z1, 0, bottom}}, c2, LIGHT, true);
            quad(out, p, new double[][] {{-e, 0, z0, leftU, 0}, {-e, h, z0, leftU, 1}, {-e, h, z1, leftU, 1}, {-e, 0, z1, leftU, 0}}, c2, LIGHT, true);
            quad(out, p, new double[][] {{w + e, 0, z0, rightU, 0}, {w + e, h, z0, rightU, 1}, {w + e, h, z1, rightU, 1}, {w + e, 0, z1, rightU, 0}}, c2, LIGHT, true);
        }
        // The page recess's lip takes the glow of the bezel texel beside it.
        int lip = 0xE6000000 | fade;
        double topV = 0.5 / h, ledgeV = (ledge + 0.5) / h, leftU = 0.5 / w, rightU = (pageRight + 0.5) / w, x = pageRight, u = pageRight / w;
        quad(out, p, new double[][] {{1, 1 + e, FRONT, 1.0 / w, topV}, {x, 1 + e, FRONT, u, topV}, {x, 1 + e, GLASS, u, topV}, {1, 1 + e, GLASS, 1.0 / w, topV}}, lip, LIGHT, true);
        quad(out, p, new double[][] {{1, ledge - e, FRONT, 1.0 / w, ledgeV}, {x, ledge - e, FRONT, u, ledgeV}, {x, ledge - e, GLASS, u, ledgeV}, {1, ledge - e, GLASS, 1.0 / w, ledgeV}}, lip, LIGHT, true);
        quad(out, p, new double[][] {{1 + e, 1, FRONT, leftU, 1.0 / h}, {1 + e, ledge, FRONT, leftU, (double) ledge / h}, {1 + e, ledge, GLASS, leftU, (double) ledge / h}, {1 + e, 1, GLASS, leftU, 1.0 / h}}, lip, LIGHT, true);
        quad(out, p, new double[][] {{x - e, 1, FRONT, rightU, 1.0 / h}, {x - e, ledge, FRONT, rightU, (double) ledge / h}, {x - e, ledge, GLASS, rightU, (double) ledge / h}, {x - e, 1, GLASS, rightU, 1.0 / h}}, lip, LIGHT, true);
    }

    /**
     * Each bezel texel's vein alpha, row 0 at the top: a cosine falloff from every corner, wobbling along the edges,
     * with a few faint patches mid-edge, all modulated by the crack tile.
     */
    static float[] mask(int w, int h, boolean locked, boolean[] glass) {
        double reach = (locked ? 0.62 : 0.34) * Math.min(w, h);
        double rh = Math.min(reach, 0.42 * w), rv = Math.min(reach, 0.42 * h), strength = locked ? 0.86 : 0.5;
        int[][] corners = {{0, 0}, {0, w - 1}, {h - 1, 0}, {h - 1, w - 1}};
        // Edges: 0 top and 1 bottom run along x, 2 left and 3 right along y.
        var patches = List.of(patches(0, w, rh), patches(1, w, rh), patches(2, h, rv), patches(3, h, rv));
        float[] out = new float[w * h];
        for (int r = 0; r < h; r++)
            for (int c = 0; c < w; c++) {
                if (glass[r * w + c]) continue;
                double s = Double.MAX_VALUE;
                for (var q : corners) s = Math.min(s, Math.abs(c - q[1]) / rh + Math.abs(r - q[0]) / rv);
                double g = 0.5 * (1 + Math.cos(Math.PI * Math.clamp(s, 0, 1)));
                double v = CRACK[(r % 16) * 16 + c % 16];
                int[] ds = {r, h - 1 - r, c, w - 1 - c}, pos = {c, c, r, r};
                int e = 0;
                for (int k = 1; k < 4; k++) if (ds[k] < ds[e]) e = k;
                g *= 1 - 0.2 + 0.4 * wobble(e, pos[e]);
                double a = strength * g * (0.3 + 0.7 * v);
                for (int k = 0; k < 4; k++)
                    for (var patch : patches.get(k)) {
                        double t = Math.abs(pos[k] - patch[0]) / patch[1];
                        if (t >= 1 || ds[k] >= patch[3]) continue;
                        double weight = patch[2] * 0.5 * (1 + Math.cos(Math.PI * t)) * (1 - ds[k] / patch[3]);
                        a = Math.max(a, strength * weight * (0.25 + 0.75 * v));
                    }
                a *= 0.85 + 0.15 * hash(c, r, 9);
                out[r * w + c] = a < 0.04 ? 0 : (float) Math.min(a, 0.92);
            }
        return out;
    }

    /** Mid-edge patches as {centre, half length, amplitude, depth}, at most one per 16 pixels, kept clear of the corners. */
    private static List<double[]> patches(int edge, int length, double reach) {
        var out = new ArrayList<double[]>();
        for (int i = 0; i < (length + 15) / 16; i++) {
            if (hash(edge, i, 1) >= 0.5) continue;
            double half = lerp(2.5, 4.5, hash(edge, i, 2)), centre = 16 * i + 2 + 12 * hash(edge, i, 3);
            if (centre - half < reach * 0.8 + 1 || centre + half > length - reach * 0.8 - 1) continue;
            out.add(new double[] {centre, half, lerp(0.5, 0.8, hash(edge, i, 4)), lerp(1.5, 2.5, hash(edge, i, 5))});
        }
        return out;
    }

    /** Smoothed hash noise along an edge, 0 to 1, with a lattice point every 6 pixels. */
    private static double wobble(int edge, int pos) {
        double t = pos / 6.0;
        int i = (int) Math.floor(t);
        double f = t - i;
        f = f * f * (3 - 2 * f);
        return hash(edge, i, 21) + (hash(edge, i + 1, 21) - hash(edge, i, 21)) * f;
    }

    static double hash(int a, int b, int salt) {
        int h = a * 374761393 ^ b * 668265263 ^ salt * (int) 2246822519L;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0xFFFFFFFFL) / 4294967296.0;
    }

    private static double lerp(double from, double to, double t) { return from + (to - from) * t; }

    // Drawing.

    /** The stone tile is stored at double brightness, so vertex colours can brighten it as well as shade it. */
    private static int gray(float shade) {
        int v = Math.clamp(Math.round(shade / 2 * 255), 0, 255);
        return 0xFF000000 | v << 16 | v << 8 | v;
    }
    private static int gray(double shade) { return gray((float) shade); }

    /** A face toward the viewer, its texture tiled one texel per pixel. */
    private static void face(VertexConsumer out, PoseStack.Pose p, double left, double top, double right, double bottom, double z, int color, int light) {
        vertex(out, p, left, top, z, left / 16, top / 16, color, light);
        vertex(out, p, left, bottom, z, left / 16, bottom / 16, color, light);
        vertex(out, p, right, bottom, z, right / 16, bottom / 16, color, light);
        vertex(out, p, right, top, z, right / 16, top / 16, color, light);
    }

    /** A wall along a line of pixels between two depths, drawn from both sides. Its texture runs along the line and a texel per pixel of depth. */
    private static void wall(VertexConsumer out, PoseStack.Pose p, double c0, double r0, double c1, double r1, double z0, double z1, int color, int light) {
        double depth = Math.abs(z1 - z0) / PX / 16;
        boolean across = r0 == r1;
        double[] a = {c0, r0, z0, c0 / 16, r0 / 16}, b = {c1, r1, z0, c1 / 16, r1 / 16};
        double[] bb = {c1, r1, z1, c1 / 16 + (across ? 0 : depth), r1 / 16 + (across ? depth : 0)};
        double[] aa = {c0, r0, z1, c0 / 16 + (across ? 0 : depth), r0 / 16 + (across ? depth : 0)};
        quad(out, p, new double[][] {a, b, bb, aa}, color, light, true);
    }

    /** Corners as {column, row, z, u, v}. */
    private static void quad(VertexConsumer out, PoseStack.Pose p, double[][] corners, int color, int light, boolean bothSides) {
        for (var q : corners) vertex(out, p, q, color, light);
        if (bothSides) for (int i = corners.length - 1; i >= 0; i--) vertex(out, p, corners[i], color, light);
    }

    private static void vertex(VertexConsumer out, PoseStack.Pose p, double[] q, int color, int light) {
        vertex(out, p, q[0], q[1], q[2], q[3], q[4], color, light);
    }

    private static void vertex(VertexConsumer out, PoseStack.Pose p, double x, double y, double z, double u, double v, int color, int light) {
        out.addVertex(p.pose(), (float) ((x - 1) * PX), (float) ((y - 1) * PX), (float) z)
            .setColor(color).setUv((float) u, (float) v).setLight(light).setNormal(p, 0, 0, -1);
    }

    private static void load() {
        if (loaded) return;
        loaded = true;
        var stone = read("bezel_16");
        for (int y = 0; y < stone.getHeight(); y++)
            for (int x = 0; x < stone.getWidth(); x++) {
                int pixel = abgr(stone, x, y), doubled = 0xFF000000;
                for (int shift = 0; shift < 24; shift += 8) doubled |= Math.min(255, (pixel >>> shift & 0xFF) * 2) << shift;
                stone.setPixelABGR(x, y, doubled);
            }
        Textures.register(STONE, stone);
        // Sampled to 16x16, so a resource pack's crack can be any size.
        try (var crack = read("crack_16")) {
            for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++)
                CRACK[y * 16 + x] = (abgr(crack, x * crack.getWidth() / 16, y * crack.getHeight() / 16) & 0xFF) / 255F;
        }
    }

    /** A pixel as its bytes lie in memory: red lowest. */
    private static int abgr(NativeImage image, int x, int y) {
        //? if >=26.3 {
        return ARGB.toABGR(image.getPixel(x, y));
        //?} else
        //return image.getPixelRGBA(x, y);
    }

    private static NativeImage read(java.io.InputStream in) throws IOException {
        //? if >=26.3 {
        return NativeImage.read(in);
        //?} else
        //return NativeImage.read(NativeImage.Format.RGBA, in);
    }

    /** A resource pack's texture, or the mod's own when the pack's isn't an image. */
    private static NativeImage read(String name) {
        String path = "textures/screen/" + name + ".png";
        try (var in = Minecraft.getInstance().getResourceManager().open(Identifier.fromNamespaceAndPath("too_many_agents", path))) {
            return read(in);
        } catch (IOException | RuntimeException unreadable) {
            LOG.warn("Using the mod's own screen texture {}, since a resource pack's can't be read", name, unreadable);
        }
        try (var in = ScreenBezel.class.getResourceAsStream("/assets/too_many_agents/" + path)) {
            return read(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
