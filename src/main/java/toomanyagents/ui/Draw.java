package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.joml.Quaternionf;
//? if >=1.21.6 {
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
//?}
//? if >=26.4 {
import net.minecraft.client.gui.GuiPipeline;
//?} else if >=1.21.6 {
/*import net.minecraft.client.renderer.pipeline.RenderPipelines;
*///?}

/** Small drawing pieces the GUI shares: pose and tint calls both targets write differently, pixel icons, shortened text and the plate color. */
public final class Draw {
    private static final String[] WORKTREE = {
        "......###", ".......##", "......#.#", ".....#...", "#####....",
        ".....#...", "......#.#", ".......##", "......###"
    };
    static final String[] FOLDER = {".......", "###....", "#######", "#.....#", "#.....#", "#.....#", "#######"};
    // Minecraft's diamond pickaxe, smaller, in its own colors. Each digit is a place in the colors.
    private static final String[] PICKAXE = {"..3333...", ".3011235.", "..444214.", "....65224", "...657414", "..657.414", ".657..404", "657....4.", "77......."};
    private static final int[] PICKAXE_COLORS = {0x33EBCB, 0x2BC7AC, 0x27B29A, 0x0E3F36, 0x082520, 0x896727, 0x493615, 0x281E0B};

    private Draw() {}

    public static void translate(GuiGraphicsExtractor g, float x, float y) {
        //? if >=1.21.6 {
        g.pose().translate(x, y);
        //?} else
        //g.pose().translate(x, y, 0);
    }

    /** Raises what follows above what was drawn before. Later draws are already on top where the GUI is layered by order. */
    public static void lift(GuiGraphicsExtractor g, float z) {
        //? if <1.21.6
        //g.pose().translate(0, 0, z);
    }

    public static void scale(GuiGraphicsExtractor g, float s) {
        //? if >=1.21.6 {
        g.pose().scale(s, s);
        //?} else
        //g.pose().scale(s, s, 1);
    }

    /** Where the pose puts the local origin, in screen coordinates. */
    public static float poseX(GuiGraphicsExtractor g) {
        //? if >=1.21.6 {
        return g.pose().m20();
        //?} else
        //return g.pose().last().pose().m30();
    }

    public static float poseY(GuiGraphicsExtractor g) {
        //? if >=1.21.6 {
        return g.pose().m21();
        //?} else
        //return g.pose().last().pose().m31();
    }

    public static float poseScale(GuiGraphicsExtractor g) {
        //? if >=1.21.6 {
        return g.pose().m00();
        //?} else
        //return g.pose().last().pose().m00();
    }

    /** A GUI sprite tinted by argb, -1 for none. */
    public static void sprite(GuiGraphicsExtractor g, Identifier sprite, int x, int y, int w, int h, int argb) {
        //? if >=1.21.6 {
        g.blitSprite(/*? if >=26.4 {*/GuiPipeline.TEXTURED/*?} else {*//*RenderPipelines.GUI_TEXTURED*//*?}*/, sprite, x, y, w, h, argb);
        //?} else {
        /*if (argb != -1) tint(g, argb);
        g.blitSprite(sprite, x, y, w, h);
        if (argb != -1) g.setColor(1, 1, 1, 1);
        *///?}
    }

    /** The w by h region at u, v of a GUI sprite that is whole at spriteW by spriteH. */
    static void region(GuiGraphicsExtractor g, Identifier sprite, int spriteW, int spriteH, int u, int v, int x, int y, int w, int h) {
        //? if >=1.21.6 {
        g.blitSprite(/*? if >=26.4 {*/GuiPipeline.TEXTURED/*?} else {*//*RenderPipelines.GUI_TEXTURED*//*?}*/, sprite, spriteW, spriteH, u, v, x, y, w, h);
        //?} else
        //g.blitSprite(sprite, spriteW, spriteH, u, v, x, y, w, h);
    }

    /** The uw by vh region at u, v of a textureW by textureH texture, drawn w by h at x, y and tinted by argb, -1 for none. */
    public static void blit(GuiGraphicsExtractor g, Identifier texture, int x, int y, int w, int h,
                            float u, float v, int uw, int vh, int textureW, int textureH, int argb) {
        //? if >=1.21.6 {
        g.blit(/*? if >=26.4 {*/GuiPipeline.TEXTURED/*?} else {*//*RenderPipelines.GUI_TEXTURED*//*?}*/, texture, x, y, u, v, w, h, uw, vh, textureW, textureH, argb);
        //?} else {
        /*if (argb != -1) tint(g, argb);
        g.blit(texture, x, y, w, h, u, v, uw, vh, textureW, textureH);
        if (argb != -1) g.setColor(1, 1, 1, 1);
        *///?}
    }

    //? if <1.21.6 {
    /*private static void tint(GuiGraphicsExtractor g, int argb) {
        g.setColor((argb >> 16 & 0xFF) / 255F, (argb >> 8 & 0xFF) / 255F, (argb & 0xFF) / 255F, (argb >>> 24) / 255F);
    }
    *///?}

    /** Rotates a pose and its normals. */
    public static void turn(PoseStack.Pose pose, Quaternionf by) {
        pose.pose().rotate(by);
        pose.normal().rotate(by);
    }

    /** Clips to a rectangle in the pose's local coordinates. */
    public static void clip(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1) {
        //? if >=1.21.6 {
        g.enableScissor(x0, y0, x1, y1);
        //?} else {
        /*float s = poseScale(g), x = poseX(g), y = poseY(g);
        g.enableScissor((int) Math.floor(x + x0 * s), (int) Math.floor(y + y0 * s), (int) Math.ceil(x + x1 * s), (int) Math.ceil(y + y1 * s));
        *///?}
    }

    /** A project's mark with its middle this far down: a square in its color, six pixels wide, or the world's pickaxe, nine and starting one further left. */
    static void project(GuiGraphicsExtractor graphics, int argb, float x, float middle) {
        boolean world = (argb & 0xFFFFFF) == toomanyagents.ProjectColor.rgb("white");
        graphics.pose().pushMatrix();
        // Each of its pixels starts on one of the screen's.
        float pixels = Picture.pixels(graphics), top = poseY(graphics) / poseScale(graphics);
        translate(graphics, world ? x - 1 : x, Math.round((top + middle - (world ? 4.5F : 3)) * pixels) / pixels - top);
        if (world) shape(graphics, out -> {
            for (int i = 0; i < PICKAXE_COLORS.length; i++) rows(out, PICKAXE, (char) ('0' + i), 0, 0, argb & 0xFF000000 | PICKAXE_COLORS[i]);
        });
        else graphics.fill(0, 0, 6, 6, argb);
        graphics.pose().popMatrix();
    }

    /** The worktree mark: a branch splitting off, nine pixels square at scale 1. */
    static void worktree(GuiGraphicsExtractor graphics, float x, float y, float scale, int color) { pattern(graphics, WORKTREE, x, y, scale, color); }

    /** Takes rectangles as the GUI's own fill does. */
    interface Rects { void fill(int x0, int y0, int x1, int y1, int color); }

    /**
     * Draws a shape made of many rectangles as one. Newer Minecraft versions compare each thing drawn with all that is
     * on screen so far, so a few icons made of pixels cost more than the rest of a screen.
     */
    static void shape(GuiGraphicsExtractor g, java.util.function.Consumer<Rects> draws) {
        //? if >=1.21.6 {
        var shape = new Shape(new org.joml.Matrix3x2f(g.pose()), g.peekScissorStack());
        draws.accept(shape);
        if (shape.size > 0) g.submitGuiElementRenderState(shape);
        //?} else
        //g.drawManaged(() -> draws.accept(g::fill));
    }

    //? if >=1.21.6 {
    private static final class Shape implements GuiElementRenderState, Rects {
        private final org.joml.Matrix3x2f pose;
        private final ScreenRectangle scissor;
        // Five numbers a rectangle, as fill takes them.
        private int[] rects = new int[5 * 32];
        private int size, left = Integer.MAX_VALUE, top = Integer.MAX_VALUE, right = Integer.MIN_VALUE, bottom = Integer.MIN_VALUE;

        Shape(org.joml.Matrix3x2f pose, ScreenRectangle scissor) {
            this.pose = pose;
            this.scissor = scissor;
        }

        @Override public void fill(int x0, int y0, int x1, int y1, int color) {
            if (size == rects.length) rects = java.util.Arrays.copyOf(rects, size * 2);
            rects[size++] = x0; rects[size++] = y0; rects[size++] = x1; rects[size++] = y1; rects[size++] = color;
            left = Math.min(left, x0); top = Math.min(top, y0); right = Math.max(right, x1); bottom = Math.max(bottom, y1);
        }

        @Override public void buildVertices(VertexConsumer out) {
            for (int i = 0; i < size; i += 5) {
                int x0 = rects[i], y0 = rects[i + 1], x1 = rects[i + 2], y1 = rects[i + 3], color = rects[i + 4];
                out.addVertexWith2DPose(pose, x0, y0).setColor(color);
                out.addVertexWith2DPose(pose, x0, y1).setColor(color);
                out.addVertexWith2DPose(pose, x1, y1).setColor(color);
                out.addVertexWith2DPose(pose, x1, y0).setColor(color);
            }
        }

        @Override public ScreenRectangle bounds() {
            var whole = new ScreenRectangle(left, top, right - left, bottom - top).transformMaxBounds(pose);
            return scissor == null ? whole : scissor.intersection(whole);
        }

        @Override public /*? if >=26.4 {*/GuiPipeline/*?} else {*//*com.mojang.blaze3d.pipeline.RenderPipeline*//*?}*/ pipeline() {
            return /*? if >=26.4 {*/GuiPipeline.DEFAULT/*?} else {*//*RenderPipelines.GUI*//*?}*/;
        }
        @Override public TextureSetup textureSetup() { return TextureSetup.noTexture(); }
        @Override public ScreenRectangle scissorArea() { return scissor; }
    }
    //?}

    /** Draws what is batched so far, so later draws land on top of it, where the GUI doesn't already order them. */
    static void flush(GuiGraphicsExtractor g) {
        //? if <1.21.6
        //g.flush();
    }

    /** A pixel icon from rows of '#', each pixel scale units square. Each run of pixels across a row is one rectangle. */
    static void pattern(GuiGraphicsExtractor graphics, String[] rows, float x, float y, float scale, int color) {
        graphics.pose().pushMatrix();
        translate(graphics, x, y);
        scale(graphics, scale);
        shape(graphics, shape -> rows(shape, rows, 0, 0, color));
        graphics.pose().popMatrix();
    }

    /** Rows of '#' from x, y, each pixel one unit. */
    static void rows(Rects out, String[] rows, int x, int y, int color) { rows(out, rows, '#', x, y, color); }

    private static void rows(Rects out, String[] rows, char ink, int x, int y, int color) {
        for (int row = 0; row < rows.length; row++) for (int col = 0; col < rows[row].length(); col++) {
            if (rows[row].charAt(col) != ink) continue;
            int start = col;
            while (col + 1 < rows[row].length() && rows[row].charAt(col + 1) == ink) col++;
            out.fill(x + start, y + row, x + col + 1, y + row + 1, color);
        }
    }

    static int background() { return Minecraft.getInstance().options.getBackgroundColor(0.25F); }

    /** A text color, opaque when given without alpha (as 0xRRGGBB). */
    static int ink(int color) { return (color & 0xFC000000) == 0 ? color | 0xFF000000 : color; }

    static String ellipsis(String value, int available) { return ellipsis(Minecraft.getInstance().font, value, available); }

    static String ellipsis(Font font, String value, int available) {
        value = value.replace('\n', ' ').replace('\r', ' ');
        if (font.width(value) <= available) return value;
        if (available < font.width("…")) return "";
        return font.plainSubstrByWidth(value, available - font.width("…")) + "…";
    }

    /** Keeps the end, such as of a path. */
    static String ellipsisBefore(String value, int available) {
        var font = Minecraft.getInstance().font;
        if (font.width(value) <= available) return value;
        int dots = font.width("…");
        return available < dots ? "" : "…" + font.plainSubstrByWidth(value, available - dots, true);
    }
}
