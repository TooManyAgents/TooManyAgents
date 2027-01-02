package toomanyagents.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3f;
import org.joml.Vector3f;
//? if <26.3
//import com.mojang.blaze3d.systems.RenderSystem;

/**
 * A small picture of textured faces, seen as the game shows a block in a slot. It is worked out here rather than by the
 * graphics card, so no other mod or shader pack can get in its way, and it is the same in every version.
 */
final class Picture {
    /** From the world to the view of an item: x to the right, y up, z toward you. */
    static final Matrix3f VIEW = new Matrix3f().rotateX((float) Math.toRadians(30)).rotateY((float) Math.toRadians(225));
    // Where the game's light falls on items from, in that view.
    private static final Vector3f LIGHT = new Vector3f(0.332F, 0.396F, 1.315F);
    // Fainter than this, the game draws nothing.
    static final int CUT = 25;
    private static int ids;

    /**
     * A flat face of three or four corners, each with its place in the texture from 0 to 1. Without a texture it is
     * plain. bright: drawn in its own color, whichever way it faces. front: not drawn from behind.
     */
    record Face(Vector3f[] at, float[] u, float[] v, int color, Pixels texture, boolean bright, boolean front) {
        /** Whether its corners are a parallelogram's, as nearly every face's are. */
        boolean even() {
            return at.length == 4 && new Vector3f(at[0]).add(at[2]).sub(at[1]).sub(at[3]).lengthSquared() < 1e-6
                && Math.abs(u[0] + u[2] - u[1] - u[3]) < 1e-4 && Math.abs(v[0] + v[2] - v[1] - v[3]) < 1e-4;
        }
    }

    private final int size;
    private final int[] argb;
    private Identifier texture;
    private Picture outline;

    private Picture(int size, int[] argb) {
        this.size = size;
        this.argb = argb;
    }

    /** The faces in a square this many pixels wide, scale of them to a block, around x and y in the view. */
    static Picture of(List<Face> faces, int size, float scale, float x, float y) {
        float left = x - size / 2F / scale, top = y + size / 2F / scale;
        // Drawn larger, then averaged, so edges come out smooth.
        int fine = size > 96 ? 2 : 3;
        var canvas = new Canvas(size * fine);
        record Seen(Face face, Vector3f[] at, float depth) {}
        var seen = new ArrayList<Seen>(faces.size());
        for (var face : faces) {
            var at = new Vector3f[face.at.length];
            float depth = 0;
            for (int i = 0; i < at.length; i++) {
                at[i] = VIEW.transform(face.at[i], new Vector3f());
                depth += at[i].z / at.length;
                at[i].x = (at[i].x - left) * scale * fine;
                at[i].y = (top - at[i].y) * scale * fine;
            }
            seen.add(new Seen(face, at, depth));
        }
        // The furthest first, for what shows through clear faces. Faces in one place keep their order, as layers of one mob do.
        seen.sort(Comparator.comparingDouble(Seen::depth));
        for (var each : seen) canvas.draw(each.face, each.at, scale * fine);
        return new Picture(size, canvas.shrunk(fine));
    }

    boolean blank() {
        for (int pixel : argb) if (pixel >>> 24 > CUT) return false;
        return true;
    }

    /** This picture's shape in white and this many pixels larger all around. */
    Picture outline(int by) {
        if (outline != null) return outline;
        int wide = size + 2 * by;
        var out = new int[wide * wide];
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) if (argb[y * size + x] >>> 24 > 127)
            for (int row = y; row <= y + 2 * by; row++) Arrays.fill(out, row * wide + x, row * wide + x + 2 * by + 1, -1);
        return outline = new Picture(wide, out);
    }

    /** How many of the screen's pixels a unit is where g draws. */
    static float pixels(GuiGraphicsExtractor g) { return Draw.poseScale(g) * (float) Minecraft.getInstance().getWindow().getGuiScale(); }

    /** Draws each of its pixels on one of the screen's, as near to x, y as that allows, tinted by color, -1 for none. */
    void draw(GuiGraphicsExtractor g, float x, float y, int color) {
        if (texture == null) {
            texture = Identifier.fromNamespaceAndPath("too_many_agents", "picture/" + ids++);
            Textures.register(texture, new Pixels(size, size, argb).image());
        }
        float pixels = pixels(g), scale = Draw.poseScale(g), left = Draw.poseX(g) / scale, top = Draw.poseY(g) / scale;
        g.pose().pushMatrix();
        Draw.translate(g, Math.round((left + x) * pixels) / pixels - left, Math.round((top + y) * pixels) / pixels - top);
        Draw.scale(g, 1 / pixels);
        //? if <26.3 {
        /*RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        *///?}
        Draw.blit(g, texture, 0, 0, size, size, 0, 0, size, size, size, size, color);
        //? if <26.3
        //RenderSystem.disableBlend();
        g.pose().popMatrix();
    }

    /** Frees its texture, which nothing may still be about to draw. */
    void release() {
        if (texture != null) Textures.release(texture);
        texture = null;
        if (outline != null) outline.release();
    }

    /** The picture as it is drawn, with how near each pixel is. */
    private static final class Canvas {
        final int size;
        final int[] argb;
        final float[] near;

        Canvas(int size) {
            this.size = size;
            argb = new int[size * size];
            near = new float[size * size];
            Arrays.fill(near, Float.NEGATIVE_INFINITY);
        }

        void draw(Face face, Vector3f[] at, float scale) {
            // Across the picture a corner is in pixels, with y down, but its depth is in blocks.
            var side = new Vector3f(at[1]).sub(at[0]).mul(1 / scale, -1 / scale, 1);
            var toward = side.cross(new Vector3f(at[2]).sub(at[1]).mul(1 / scale, -1 / scale, 1));
            if (face.front && toward.z < 0) return;
            int light = face.bright ? 256 : light(toward);
            if (face.even()) part(face, at, 0, 1, 3, true, light);
            else for (int i = 2; i < at.length; i++) part(face, at, 0, i - 1, i, false, light);
        }

        /** How lit a face is, of 256, by the way it points. */
        private static int light(Vector3f toward) {
            if (toward.lengthSquared() == 0) return 256;
            toward.normalize();
            if (toward.z < 0) toward.negate();
            return Math.round(256 * Math.min(1, 0.4F + 0.6F * Math.max(0, toward.dot(LIGHT))));
        }

        /** The parallelogram or triangle with a corner at a and its sides to b and c. */
        private void part(Face face, Vector3f[] at, int a, int b, int c, boolean whole, int light) {
            float x0 = at[a].x, y0 = at[a].y, bx = at[b].x - x0, by = at[b].y - y0, cx = at[c].x - x0, cy = at[c].y - y0;
            float det = bx * cy - by * cx;
            if (Math.abs(det) < 1e-4) return;
            float far = whole ? 1 : 0;
            int left = Math.max(0, (int) Math.floor(x0 + Math.min(Math.min(0, bx), Math.min(cx, far * (bx + cx))))),
                right = Math.min(size - 1, (int) Math.ceil(x0 + Math.max(Math.max(0, bx), Math.max(cx, far * (bx + cx))))),
                top = Math.max(0, (int) Math.floor(y0 + Math.min(Math.min(0, by), Math.min(cy, far * (by + cy))))),
                bottom = Math.min(size - 1, (int) Math.ceil(y0 + Math.max(Math.max(0, by), Math.max(cy, far * (by + cy)))));
            var texture = face.texture;
            float[] u = face.u, v = face.v;
            // The texture pixels the face has, so rounding at its edge never takes one beside them.
            int uLow = 0, uHigh = 0, vLow = 0, vHigh = 0;
            if (texture != null) {
                uLow = low(u, texture.width());
                uHigh = high(u, texture.width(), uLow);
                vLow = low(v, texture.height());
                vHigh = high(v, texture.height(), vLow);
            }
            for (int y = top; y <= bottom; y++) for (int x = left; x <= right; x++) {
                float px = x + 0.5F - x0, py = y + 0.5F - y0, i = (px * cy - py * cx) / det, j = (py * bx - px * by) / det;
                if (i < -1e-4 || j < -1e-4 || (whole ? i > 1.0001 || j > 1.0001 : i + j > 1.0001)) continue;
                float depth = at[a].z + i * (at[b].z - at[a].z) + j * (at[c].z - at[a].z);
                int spot = y * size + x;
                if (depth < near[spot] - 1e-4) continue;
                int color = face.color;
                if (texture != null) color = multiply(color, texture.at(
                    Math.clamp((int) Math.floor((u[a] + i * (u[b] - u[a]) + j * (u[c] - u[a])) * texture.width()), uLow, uHigh),
                    Math.clamp((int) Math.floor((v[a] + i * (v[b] - v[a]) + j * (v[c] - v[a])) * texture.height()), vLow, vHigh)));
                if (color >>> 24 <= CUT) continue;
                argb[spot] = over(argb[spot], dim(color, light));
                near[spot] = depth;
            }
        }

        private static int low(float[] of, int size) {
            float least = of[0];
            for (float each : of) least = Math.min(least, each);
            return (int) Math.floor(least * size + 0.01F);
        }

        private static int high(float[] of, int size, int low) {
            float most = of[0];
            for (float each : of) most = Math.max(most, each);
            return Math.max(low, (int) Math.ceil(most * size - 0.01F) - 1);
        }

        /** Each square of fine by fine pixels as the one between them. */
        int[] shrunk(int fine) {
            int wide = size / fine;
            var out = new int[wide * wide];
            for (int y = 0; y < wide; y++) for (int x = 0; x < wide; x++) {
                int a = 0, r = 0, g = 0, b = 0;
                for (int row = y * fine; row < (y + 1) * fine; row++) for (int col = x * fine; col < (x + 1) * fine; col++) {
                    int pixel = argb[row * size + col], alpha = pixel >>> 24;
                    a += alpha;
                    r += (pixel >> 16 & 0xFF) * alpha;
                    g += (pixel >> 8 & 0xFF) * alpha;
                    b += (pixel & 0xFF) * alpha;
                }
                if (a > 0) out[y * wide + x] = Math.round(a / (float) (fine * fine)) << 24 | Math.round(r / (float) a) << 16 | Math.round(g / (float) a) << 8 | Math.round(b / (float) a);
            }
            return out;
        }

        private static int multiply(int a, int b) {
            if (a == -1) return b;
            int out = 0;
            for (int shift = 0; shift < 32; shift += 8) out |= (a >>> shift & 0xFF) * (b >>> shift & 0xFF) / 255 << shift;
            return out;
        }

        private static int dim(int color, int light) {
            return light == 256 ? color : color & 0xFF000000 | (color >> 16 & 0xFF) * light >> 8 << 16 | (color >> 8 & 0xFF) * light >> 8 << 8 | (color & 0xFF) * light >> 8;
        }

        private static int over(int below, int color) {
            int alpha = color >>> 24, under = (below >>> 24) * (255 - alpha) / 255, all = alpha + under;
            if (under == 0) return color;
            int out = all << 24;
            for (int shift = 0; shift < 24; shift += 8) out |= ((color >> shift & 0xFF) * alpha + (below >> shift & 0xFF) * under) / all << shift;
            return out;
        }
    }
}
