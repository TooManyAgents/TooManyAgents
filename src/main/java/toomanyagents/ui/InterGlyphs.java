package toomanyagents.ui;

import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.font.SheetGlyphInfo;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.function.Function;
import net.minecraft.client.gui.font.GlyphRenderTypes;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.client.gui.font.glyphs.EmptyGlyph;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.freetype.FT_Vector;
import org.lwjgl.util.freetype.FreeType;

/**
 * Inter at its designed widths, each letter placed to a quarter pixel. Minecraft's own TrueType glyphs round every
 * width to a whole pixel and land on whole pixels, which spaces small text unevenly; here each glyph has four
 * bitmaps a quarter pixel apart, and drawing picks the one nearest where the letter falls.
 */
final class InterGlyphs implements GlyphProvider {
    private static final int PHASES = 4;
    // Hints only vertically, so the baseline and x-height stay crisp while horizontal positions stay exact.
    private static final int LIGHT = 1 << 16;
    private final TrueTypeGlyphProvider font;
    private final int scale;
    private final float tracking;

    /** font is Minecraft's own provider for the file, which keeps the face open; scale is screen pixels per unit. */
    InterGlyphs(TrueTypeGlyphProvider font, int scale, float tracking) {
        this.font = font;
        this.scale = scale;
        this.tracking = tracking;
    }

    @Override public IntSet getSupportedGlyphs() { return font.getSupportedGlyphs(); }

    @Override public GlyphInfo getGlyph(int codePoint) {
        var face = font.face;
        if (face == null) return null;
        int index = FreeType.FT_Get_Char_Index(face, codePoint);
        if (index == 0) return null;
        float advance;
        try (var stack = MemoryStack.stackPush()) {
            var out = stack.mallocCLong(1);
            if (FreeType.FT_Get_Advance(face, index, FreeType.FT_LOAD_NO_HINTING, out) != 0) return null;
            advance = out.get(0) / 65536F / scale - tracking;
        }
        return new GlyphInfo() {
            @Override public float getAdvance() { return advance; }
            @Override public BakedGlyph bake(Function<SheetGlyphInfo, BakedGlyph> baker) { return InterGlyphs.this.bake(index, baker); }
        };
    }

    private record Bitmap(int left, int top, int width, int height, byte[] pixels) {}

    private BakedGlyph bake(int index, Function<SheetGlyphInfo, BakedGlyph> baker) {
        var face = font.face;
        if (face == null) return EmptyGlyph.INSTANCE;
        var phases = new Bitmap[PHASES];
        try (var stack = MemoryStack.stackPush()) {
            var shift = FT_Vector.malloc(stack);
            for (int k = 0; k < PHASES; k++) {
                // In 26.6 fixed point: k quarters of a pixel.
                FreeType.FT_Set_Transform(face, null, shift.x(k * 64L / PHASES).y(0));
                if (FreeType.FT_Load_Glyph(face, index, FreeType.FT_LOAD_RENDER | LIGHT) != 0) return EmptyGlyph.INSTANCE;
                var slot = face.glyph();
                var bitmap = slot.bitmap();
                int width = bitmap.width(), height = bitmap.rows(), pitch = bitmap.pitch();
                var pixels = new byte[width * height];
                if (width > 0 && height > 0) {
                    var source = bitmap.buffer(Math.abs(pitch) * height);
                    for (int row = 0; row < height; row++) source.get(row * pitch, pixels, row * width, width);
                }
                phases[k] = new Bitmap(slot.bitmap_left(), slot.bitmap_top(), width, height, pixels);
            }
        } finally {
            FreeType.FT_Set_Transform(face, null, null);
        }
        // One cell fits every phase; the four cells share a sheet, two by two.
        int left = Integer.MAX_VALUE, top = Integer.MIN_VALUE, right = Integer.MIN_VALUE, below = Integer.MIN_VALUE;
        for (var p : phases) {
            if (p.width == 0 || p.height == 0) continue;
            left = Math.min(left, p.left);
            top = Math.max(top, p.top);
            right = Math.max(right, p.left + p.width);
            below = Math.max(below, p.height - p.top);
        }
        if (left == Integer.MAX_VALUE) return EmptyGlyph.INSTANCE;
        int cellW = right - left, cellH = top + below, sheetW = 2 * (cellW + 1), sheetH = 2 * (cellH + 1);
        int cellLeft = left, cellTop = top;
        var sheet = baker.apply(new SheetGlyphInfo() {
            @Override public int getPixelWidth() { return sheetW; }
            @Override public int getPixelHeight() { return sheetH; }
            @Override public float getOversample() { return scale; }
            @Override public boolean isColored() { return false; }
            @Override public void upload(int x, int y) {
                var image = new NativeImage(NativeImage.Format.LUMINANCE, sheetW, sheetH, true);
                for (int k = 0; k < PHASES; k++) {
                    var p = phases[k];
                    int x0 = k % 2 * (cellW + 1) + p.left - cellLeft, y0 = k / 2 * (cellH + 1) + cellTop - p.top;
                    for (int row = 0; row < p.height; row++)
                        for (int column = 0; column < p.width; column++) image.setPixelLuminance(x0 + column, y0 + row, p.pixels[row * p.width + column]);
                }
                image.upload(0, x, y, 0, 0, sheetW, sheetH, false, true);
            }
        });
        if (sheet instanceof EmptyGlyph) return sheet;
        // The sheet's corner in texels, without the inset FontTexture gives its edges.
        float sheetX = sheet.u0 * 256 - 0.01F, sheetY = sheet.v0 * 256 - 0.01F;
        float x0 = (float) cellLeft / scale, x1 = x0 + (float) cellW / scale, y0 = 7 - (float) cellTop / scale, y1 = y0 + (float) cellH / scale;
        var baked = new BakedGlyph[PHASES];
        for (int k = 0; k < PHASES; k++) {
            float u = sheetX + k % 2 * (cellW + 1), v = sheetY + k / 2 * (cellH + 1);
            baked[k] = new BakedGlyph(sheet.renderTypes, (u + 0.01F) / 256, (u + cellW - 0.01F) / 256, (v + 0.01F) / 256, (v + cellH - 0.01F) / 256, x0, x1, y0, y1);
        }
        return new Placed(sheet.renderTypes, baked, scale);
    }

    /** Draws whichever phase is nearest where the letter falls, from the whole pixel before it. */
    private static final class Placed extends BakedGlyph {
        private final BakedGlyph[] phases;
        private final int scale;

        Placed(GlyphRenderTypes types, BakedGlyph[] phases, int scale) {
            super(types, 0, 0, 0, 0, 0, 0, 0, 0);
            this.phases = phases;
            this.scale = scale;
        }

        @Override public void render(boolean italic, float x, float y, Matrix4f pose, VertexConsumer buffer, float r, float g, float b, float a, int light) {
            float pixels = x * scale;
            int whole = (int) Math.floor(pixels), phase = Math.round((pixels - whole) * PHASES);
            if (phase == PHASES) { whole++; phase = 0; }
            phases[phase].render(italic, (float) whole / scale, y, pose, buffer, r, g, b, a, light);
        }
    }
}
