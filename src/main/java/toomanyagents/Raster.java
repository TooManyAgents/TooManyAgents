package toomanyagents;

import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.joml.Matrix4fc;

/** Triangles drawn into pixels on the CPU: depth-tested, textured and shaded, each mesh projected and each band of rows filled in parallel. */
final class Raster {
    private Raster() {}

    /** One frame of a block texture; translucent textures are blended over what is behind them. */
    record Texture(int[] argb, int width, int frameHeight, boolean translucent) {}
    /** Colors and nearest depths (normalized device z) of each pixel, row by row. */
    record Frame(int width, int height, int[] rgb, float[] depth) {}
    /**
     * Triangles laid out as BlueMap's tiles are: per triangle, three corners' x, y, z, then their u, v, then their ambient
     * occlusion, a red, green and blue tint, and a texture, or -1 for flat color. Offset places the corners relative to the eye.
     */
    record Mesh(int size, float[] positions, float[] uvs, float[] aos, float[] colors, int[] textures, float dx, float dy, float dz, int flags) {}

    /** Face flags: hidden when seen from behind; shaded by which way it faces. */
    static final int CULL = 1, SHADE = 2;
    private static final int BAND = 16, OUT = 7;

    /** Flat-colored quads, gathered into a mesh. */
    static final class Quads {
        private float[] positions = new float[9 * 64], colors = new float[3 * 64];
        private int size;

        /** A quad, corners in order around it, facing where they turn counterclockwise. */
        void add(float r, float g, float b, float[] a, float[] b2, float[] c, float[] d) {
            triangle(r, g, b, a, b2, c);
            triangle(r, g, b, a, c, d);
        }

        private void triangle(float r, float g, float b, float[] a, float[] b2, float[] c) {
            if (size * 3 == colors.length) {
                positions = Arrays.copyOf(positions, positions.length * 2);
                colors = Arrays.copyOf(colors, colors.length * 2);
            }
            System.arraycopy(a, 0, positions, size * 9, 3);
            System.arraycopy(b2, 0, positions, size * 9 + 3, 3);
            System.arraycopy(c, 0, positions, size * 9 + 6, 3);
            colors[size * 3] = r; colors[size * 3 + 1] = g; colors[size * 3 + 2] = b;
            size++;
        }

        Mesh mesh(int flags) {
            var aos = new float[size * 3];
            Arrays.fill(aos, 1);
            var textures = new int[size];
            Arrays.fill(textures, -1);
            return new Mesh(size, positions, new float[size * 6], aos, colors, textures, 0, 0, 0, flags);
        }
    }

    /**
     * A mesh's triangles that reach the screen: corners as screen x, y, depth and the perspective-correct terms 1/w, u/w,
     * v/w, ao/w; tint and texture; and its opaque triangles sorted by band, those of band b from start[b] to start[b + 1].
     */
    private record Projected(int count, float[] corners, float[] tints, int[] textures, int[] start, int[] order, int[] clear, int clearCount) {}

    /** Draws meshes through an eye-relative view-projection matrix over the given background rows. */
    static Frame draw(List<Mesh> meshes, Matrix4fc m, int width, int height, Texture[] atlas, int[] background) {
        int bands = (height + BAND - 1) / BAND;
        var projected = meshes.parallelStream().map(mesh -> project(mesh, m, width, height, bands, atlas)).toList();

        // Far translucent triangles first, so nearer ones blend over them: sorted by depth packed over their place in the list.
        int total = 0;
        for (var p : projected) total += p.clearCount();
        int[] clearMesh = new int[total], clearTriangle = new int[total], clearFirst = new int[total], clearLast = new int[total];
        long[] keys = new long[total];
        for (int i = 0, k = 0; i < projected.size(); i++) {
            var p = projected.get(i);
            for (int c = 0; c < p.clearCount(); c++, k++) {
                clearMesh[k] = i;
                clearTriangle[k] = p.clear()[c];
                clearFirst[k] = first(p.corners(), p.clear()[c]);
                clearLast[k] = last(p.corners(), p.clear()[c], bands);
                keys[k] = (long) -sortable(depth(p.corners(), p.clear()[c])) << 32 | k;
            }
        }
        Arrays.sort(keys);
        // Then into bands, keeping that order within each.
        int[] clearStart = new int[bands + 1];
        for (int k = 0; k < total; k++) for (int b = clearFirst[k]; b <= clearLast[k]; b++) clearStart[b + 1]++;
        for (int b = 0; b < bands; b++) clearStart[b + 1] += clearStart[b];
        int[] clearOrder = new int[clearStart[bands]], next = Arrays.copyOf(clearStart, bands);
        for (long key : keys) for (int k = (int) key, b = clearFirst[k]; b <= clearLast[k]; b++) clearOrder[next[b]++] = k;

        int[] rgb = new int[width * height];
        float[] depth = new float[width * height];
        IntStream.range(0, bands).parallel().forEach(band -> {
            int top = band * BAND, bottom = Math.min(height, top + BAND);
            Arrays.fill(depth, top * width, bottom * width, Float.POSITIVE_INFINITY);
            for (int y = top; y < bottom; y++) Arrays.fill(rgb, y * width, (y + 1) * width, background[y]);
            for (var p : projected) for (int i = p.start()[band]; i < p.start()[band + 1]; i++) fill(p, p.order()[i], atlas, width, top, bottom, rgb, depth, false);
            for (int i = clearStart[band]; i < clearStart[band + 1]; i++) {
                int k = clearOrder[i];
                fill(projected.get(clearMesh[k]), clearTriangle[k], atlas, width, top, bottom, rgb, depth, true);
            }
        });
        return new Frame(width, height, rgb, depth);
    }

    /** Only each pixel's nearest depth, for flat-colored meshes. */
    static float[] depth(Mesh mesh, Matrix4fc m, int width, int height) {
        return draw(List.of(mesh), m, width, height, new Texture[0], new int[height]).depth();
    }

    /** Projects and clips one mesh's triangles against the near plane, keeping those that cover a pixel's center, and bins the opaque ones. */
    private static Projected project(Mesh mesh, Matrix4fc m, int width, int height, int bands, Texture[] atlas) {
        // A triangle clipped by the near plane becomes up to two.
        float[] out = new float[(mesh.size() + 8) * 3 * OUT], tints = new float[(mesh.size() + 8) * 3];
        int[] textures = new int[mesh.size() + 8];
        float[] clip = new float[3 * 8], poly = new float[4 * 8];
        float[] positions = mesh.positions(), uvs = mesh.uvs(), aos = mesh.aos();
        boolean cull = (mesh.flags() & CULL) != 0, shade = (mesh.flags() & SHADE) != 0;
        int count = 0;
        for (int f = 0; f < mesh.size(); f++) {
            int inside = 0;
            for (int c = 0; c < 3; c++) {
                int p = f * 9 + c * 3;
                float x = positions[p] + mesh.dx(), y = positions[p + 1] + mesh.dy(), z = positions[p + 2] + mesh.dz();
                int o = c * 8;
                clip[o] = m.m00() * x + m.m10() * y + m.m20() * z + m.m30();
                clip[o + 1] = m.m01() * x + m.m11() * y + m.m21() * z + m.m31();
                clip[o + 2] = m.m02() * x + m.m12() * y + m.m22() * z + m.m32();
                clip[o + 3] = m.m03() * x + m.m13() * y + m.m23() * z + m.m33();
                clip[o + 4] = uvs[f * 6 + c * 2]; clip[o + 5] = uvs[f * 6 + c * 2 + 1]; clip[o + 6] = aos[f * 3 + c];
                if (clip[o + 2] >= -clip[o + 3]) inside++;
            }
            if (inside == 0 || outside(clip)) continue;
            // In front of the camera, the sign of this determinant is which way the triangle winds on screen: no divide needed to cull it.
            if (cull && inside == 3 && clip[0] * (clip[9] * clip[19] - clip[11] * clip[17]) - clip[1] * (clip[8] * clip[19] - clip[11] * clip[16])
                + clip[3] * (clip[8] * clip[17] - clip[9] * clip[16]) <= 0) continue;
            int n = inside == 3 ? 3 : clipNear(clip, poly);
            float[] verts = inside == 3 ? clip : poly;
            float s = shade ? shade(positions, f) : 1;
            for (int t = 1; t + 1 < n; t++) {
                if (count == textures.length) {
                    out = Arrays.copyOf(out, count * 2 * 3 * OUT);
                    tints = Arrays.copyOf(tints, count * 2 * 3);
                    textures = Arrays.copyOf(textures, count * 2);
                }
                int base = count * 3 * OUT;
                screen(verts, 0, out, base, width, height);
                screen(verts, t, out, base + OUT, width, height);
                screen(verts, t + 1, out, base + 2 * OUT, width, height);
                if (!visible(out, base, cull, width, height)) continue;
                tints[count * 3] = mesh.colors()[f * 3] * s; tints[count * 3 + 1] = mesh.colors()[f * 3 + 1] * s; tints[count * 3 + 2] = mesh.colors()[f * 3 + 2] * s;
                textures[count++] = mesh.textures()[f];
            }
        }
        // Counting sort into bands; translucent triangles are sorted later across meshes.
        int[] start = new int[bands + 1], clear = new int[16];
        int clearCount = 0;
        var translucent = new boolean[count];
        for (int t = 0; t < count; t++) {
            if (textures[t] >= 0 && atlas[textures[t]].translucent()) {
                if (clearCount == clear.length) clear = Arrays.copyOf(clear, clearCount * 2);
                clear[clearCount++] = t;
                translucent[t] = true;
            } else for (int b = first(out, t), to = last(out, t, bands); b <= to; b++) start[b + 1]++;
        }
        for (int b = 0; b < bands; b++) start[b + 1] += start[b];
        int[] order = new int[start[bands]], next = Arrays.copyOf(start, bands);
        for (int t = 0; t < count; t++) if (!translucent[t]) for (int b = first(out, t), to = last(out, t, bands); b <= to; b++) order[next[b]++] = t;
        return new Projected(count, out, tints, textures, start, order, clear, clearCount);
    }

    /** Minecraft's own face shading by direction: tops brightest, then north and south, east and west, bottoms. */
    private static float shade(float[] positions, int f) {
        int i = f * 9;
        float ax = positions[i + 3] - positions[i], ay = positions[i + 4] - positions[i + 1], az = positions[i + 5] - positions[i + 2];
        float bx = positions[i + 6] - positions[i], by = positions[i + 7] - positions[i + 1], bz = positions[i + 8] - positions[i + 2];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        float length = nx * nx + ny * ny + nz * nz;
        if (length == 0) return 1;
        return (nx * nx * 0.6F + nz * nz * 0.8F + ny * ny * (ny > 0 ? 1F : 0.5F)) / length;
    }

    /** Whether all three corners lie beyond one side of the view. */
    private static boolean outside(float[] c) {
        for (int axis = 0; axis < 3; axis++) {
            boolean below = true, above = true;
            for (int v = 0; v < 3; v++) {
                float value = c[v * 8 + axis], w = c[v * 8 + 3];
                below &= value < -w;
                above &= value > w;
            }
            if (above || below && axis < 2) return true;
        }
        return false;
    }

    /** Clips a triangle to the near plane, z >= -w, into a polygon of three or four corners. */
    private static int clipNear(float[] in, float[] out) {
        int n = 0;
        for (int v = 0; v < 3; v++) {
            int a = v * 8, b = (v + 1) % 3 * 8;
            float da = in[a + 2] + in[a + 3], db = in[b + 2] + in[b + 3];
            if (da >= 0) { System.arraycopy(in, a, out, n * 8, 7); n++; }
            if (da >= 0 != db >= 0) {
                float t = da / (da - db);
                for (int k = 0; k < 7; k++) out[n * 8 + k] = in[a + k] + (in[b + k] - in[a + k]) * t;
                n++;
            }
        }
        return n;
    }

    /**
     * Screen x, y, depth, and the perspective-correct terms: 1/w, u/w, v/w, ao/w. Corners snap to sixteenths of a pixel,
     * the grid fill tests edges on, so every bound taken from them agrees with that test.
     */
    private static void screen(float[] c, int v, float[] out, int at, int width, int height) {
        int o = v * 8;
        float w = c[o + 3], iw = 1 / w;
        out[at] = Math.round((c[o] * iw * 0.5F + 0.5F) * width * 16) / 16F;
        out[at + 1] = Math.round((0.5F - c[o + 1] * iw * 0.5F) * height * 16) / 16F;
        out[at + 2] = c[o + 2] * iw;
        out[at + 3] = iw;
        out[at + 4] = c[o + 4] * iw;
        out[at + 5] = c[o + 5] * iw;
        out[at + 6] = c[o + 6] * iw;
    }

    /** Whether a triangle covers any pixel's center and, if culled from behind, faces the camera. */
    private static boolean visible(float[] out, int b, boolean cull, int width, int height) {
        int v1 = b + OUT, v2 = b + 2 * OUT;
        float area = (out[v1] - out[b]) * (out[v2 + 1] - out[b + 1]) - (out[v1 + 1] - out[b + 1]) * (out[v2] - out[b]);
        // Screen y runs down, so a face turned toward the camera winds clockwise here.
        if (Math.abs(area) < 1e-9F || area > 0 && cull) return false;
        float minX = Math.min(out[b], Math.min(out[v1], out[v2])), maxX = Math.max(out[b], Math.max(out[v1], out[v2]));
        float minY = Math.min(out[b + 1], Math.min(out[v1 + 1], out[v2 + 1])), maxY = Math.max(out[b + 1], Math.max(out[v1 + 1], out[v2 + 1]));
        // Pixel centers sit at half coordinates.
        if (Math.max(0, Math.ceil(minX - 0.5F)) > Math.min(width - 1, Math.floor(maxX - 0.5F))) return false;
        return Math.max(0, Math.ceil(minY - 0.5F)) <= Math.min(height - 1, Math.floor(maxY - 0.5F));
    }

    /** The first and last bands of rows a visible triangle's pixel centers fall in. */
    private static int first(float[] out, int t) {
        int b = t * 3 * OUT;
        return Math.max(0, (int) Math.ceil(Math.min(out[b + 1], Math.min(out[b + OUT + 1], out[b + 2 * OUT + 1])) - 0.5F)) / BAND;
    }

    private static int last(float[] out, int t, int bands) {
        int b = t * 3 * OUT;
        return Math.min(bands - 1, (int) Math.floor(Math.max(out[b + 1], Math.max(out[b + OUT + 1], out[b + 2 * OUT + 1])) - 0.5F) / BAND);
    }

    /** A float's bits as an int that sorts the same way. */
    private static int sortable(float value) {
        int bits = Float.floatToIntBits(value);
        return bits < 0 ? bits ^ 0x7FFFFFFF : bits;
    }

    private static float depth(float[] out, int t) {
        int b = t * 3 * OUT;
        return out[b + 2] + out[b + OUT + 2] + out[b + 2 * OUT + 2];
    }

    /** Fills the pixel centers a triangle covers between two rows. */
    private static void fill(Projected p, int t, Texture[] atlas, int width, int top, int bottom, int[] rgb, float[] depth, boolean blend) {
        float[] out = p.corners();
        int v0 = t * 3 * OUT, v1 = v0 + OUT, v2 = v0 + 2 * OUT;
        float x0 = out[v0], y0 = out[v0 + 1], x1 = out[v1], y1 = out[v1 + 1], x2 = out[v2], y2 = out[v2 + 1];
        int minX = Math.max(0, (int) Math.ceil(Math.min(x0, Math.min(x1, x2)) - 0.5F));
        int maxX = Math.min(width - 1, (int) Math.floor(Math.max(x0, Math.max(x1, x2)) - 0.5F));
        int minY = Math.max(top, (int) Math.ceil(Math.min(y0, Math.min(y1, y2)) - 0.5F));
        int maxY = Math.min(bottom - 1, (int) Math.floor(Math.max(y0, Math.max(y1, y2)) - 0.5F));
        if (minX > maxX || minY > maxY) return;
        // Edges are tested exactly in sixteenths of a pixel, so triangles sharing an edge never both skip or both draw a
        // pixel on it: the edge belongs to whichever has it on its top or left.
        long X0 = Math.round(x0 * 16.0), Y0 = Math.round(y0 * 16.0), X1 = Math.round(x1 * 16.0), Y1 = Math.round(y1 * 16.0);
        long X2 = Math.round(x2 * 16.0), Y2 = Math.round(y2 * 16.0);
        long area = (X2 - X1) * (Y0 - Y1) - (Y2 - Y1) * (X0 - X1);
        if (area == 0) return;
        long sign = area > 0 ? 1 : -1, cx = minX * 16L + 8, cy = minY * 16L + 8;
        long row0 = sign * edge(X1, Y1, X2, Y2, cx, cy) + bias(sign, X1, Y1, X2, Y2);
        long row1 = sign * edge(X2, Y2, X0, Y0, cx, cy) + bias(sign, X2, Y2, X0, Y0);
        long row2 = sign * edge(X0, Y0, X1, Y1, cx, cy) + bias(sign, X0, Y0, X1, Y1);
        // Per pixel to the right and per row down.
        long a0 = -sign * (Y2 - Y1) * 16, b0 = sign * (X2 - X1) * 16, a1 = -sign * (Y0 - Y2) * 16, b1 = sign * (X0 - X2) * 16;
        long a2 = -sign * (Y1 - Y0) * 16, b2 = sign * (X1 - X0) * 16;
        float inv = 1F / Math.abs(area);
        int id = p.textures()[t];
        var texture = id < 0 ? null : atlas[id];
        float r = p.tints()[t * 3], g = p.tints()[t * 3 + 1], bl = p.tints()[t * 3 + 2];
        for (int py = minY; py <= maxY; py++, row0 += b0, row1 += b1, row2 += b2) {
            long e0 = row0, e1 = row1, e2 = row2;
            for (int px = minX; px <= maxX; px++, e0 += a0, e1 += a1, e2 += a2) {
                if ((e0 | e1 | e2) < 0) continue;
                float w0 = e0 * inv, w1 = e1 * inv, w2 = 1 - w0 - w1;
                float z = w0 * out[v0 + 2] + w1 * out[v1 + 2] + w2 * out[v2 + 2];
                int pixel = py * width + px;
                if (z >= depth[pixel] || z > 1) continue;
                float iw = 1 / (w0 * out[v0 + 3] + w1 * out[v1 + 3] + w2 * out[v2 + 3]);
                float ao = (w0 * out[v0 + 6] + w1 * out[v1 + 6] + w2 * out[v2 + 6]) * iw;
                int color;
                float alpha = 1;
                if (texture == null) color = 0xFFFFFF;
                else {
                    float u = (w0 * out[v0 + 4] + w1 * out[v1 + 4] + w2 * out[v2 + 4]) * iw;
                    float v = (w0 * out[v0 + 5] + w1 * out[v1 + 5] + w2 * out[v2 + 5]) * iw;
                    int tx = Math.floorMod((int) Math.floor(u * texture.width()), texture.width());
                    int ty = Math.floorMod((int) Math.floor(v * texture.frameHeight()), texture.frameHeight());
                    int argb = texture.argb()[ty * texture.width() + tx];
                    int a = argb >>> 24;
                    if (a <= 2) continue;
                    if (blend) alpha = a / 255F;
                    color = argb;
                }
                int cr = clamp((color >> 16 & 255) * r * ao), cg = clamp((color >> 8 & 255) * g * ao), cb = clamp((color & 255) * bl * ao);
                if (blend) {
                    int under = rgb[pixel];
                    cr = clamp((under >> 16 & 255) * (1 - alpha) + cr * alpha);
                    cg = clamp((under >> 8 & 255) * (1 - alpha) + cg * alpha);
                    cb = clamp((under & 255) * (1 - alpha) + cb * alpha);
                } else depth[pixel] = z;
                rgb[pixel] = cr << 16 | cg << 8 | cb;
            }
        }
    }

    /** Twice the signed area of a, b and p: which side of the edge from a to b the point lies on. */
    private static long edge(long ax, long ay, long bx, long by, long px, long py) { return (bx - ax) * (py - ay) - (by - ay) * (px - ax); }

    /** Zero for a top or left edge, which keeps the pixels exactly on it, and minus one for any other, which gives them up. */
    private static long bias(long sign, long ax, long ay, long bx, long by) {
        long dx = sign * (bx - ax), dy = sign * (by - ay);
        return dy < 0 || dy == 0 && dx > 0 ? 0 : -1;
    }

    private static int clamp(float value) { return Math.max(0, Math.min(255, (int) (value + 0.5F))); }
}
