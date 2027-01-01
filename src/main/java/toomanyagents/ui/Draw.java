package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.joml.Quaternionf;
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

    /** A project's six-pixel mark: the world's grass block, or a square in the project's color. */
    static void project(GuiGraphicsExtractor graphics, int argb, int x, int y) {
        if ((argb & 0xFFFFFF) != toomanyagents.ProjectColor.rgb("white")) { graphics.fill(x, y, x + 6, y + 6, argb); return; }
        graphics.pose().pushMatrix();
        translate(graphics, x - 1, y - 1);
        scale(graphics, 0.5F);
        graphics.item(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GRASS_BLOCK), 0, 0);
        graphics.pose().popMatrix();
    }

    /** The worktree mark: a branch splitting off, nine pixels square at scale 1. */
    static void worktree(GuiGraphicsExtractor graphics, float x, float y, float scale, int color) { pattern(graphics, WORKTREE, x, y, scale, color); }

    /** Runs draws as one batch, where the GUI doesn't already batch them. */
    static void managed(GuiGraphicsExtractor g, Runnable draws) {
        //? if >=1.21.6 {
        draws.run();
        //?} else
        //g.drawManaged(draws);
    }

    /** Draws what is batched so far, so later draws land on top of it, where the GUI doesn't already order them. */
    static void flush(GuiGraphicsExtractor g) {
        //? if <1.21.6
        //g.flush();
    }

    /** A pixel icon from rows of '#', each pixel scale units square. Each run of pixels across a row is one rectangle. */
    static void pattern(GuiGraphicsExtractor graphics, String[] rows, float x, float y, float scale, int color) {
        managed(graphics, () -> {
            graphics.pose().pushMatrix();
            translate(graphics, x, y);
            scale(graphics, scale);
            for (int row = 0; row < rows.length; row++) for (int col = 0; col < rows[row].length(); col++) {
                if (rows[row].charAt(col) != '#') continue;
                int start = col;
                while (col + 1 < rows[row].length() && rows[row].charAt(col + 1) == '#') col++;
                graphics.fill(start, row, col + 1, row + 1, color);
            }
            graphics.pose().popMatrix();
        });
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
