package toomanyagents.ui;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;

/** A texture's pixels as ARGB, row by row from the top. */
record Pixels(int width, int height, int[] argb) {
    /** Reads a texture as the player's resource packs have it. */
    static Pixels read(Identifier texture) throws IOException {
        try (var in = Minecraft.getInstance().getResourceManager().open(texture); var image = NativeImage.read(in)) { return of(image); }
    }

    static Pixels of(NativeImage image) {
        int[] pixels = image./*? if >=26.3 {*/getPixelsABGR/*?} else {*//*getPixelsRGBA*//*?}*/();
        for (int i = 0; i < pixels.length; i++) pixels[i] = swapped(pixels[i]);
        return new Pixels(image.getWidth(), image.getHeight(), pixels);
    }

    /** A sprite's first frame. */
    static Pixels of(TextureAtlasSprite sprite) {
        int width = sprite.contents().width(), height = sprite.contents().height();
        var pixels = new int[width * height];
        for (int i = 0; i < pixels.length; i++)
            pixels[i] = /*? if >=26.3 {*/sprite.getPixelARGB(0, i % width, i / width)/*?} else {*//*swapped(sprite.getPixelRGBA(0, i % width, i / width))*//*?}*/;
        return new Pixels(width, height, pixels);
    }

    NativeImage image() {
        var image = new NativeImage(width, height, false);
        for (int i = 0; i < argb.length; i++) image.setPixelABGR(i % width, i / width, swapped(argb[i]));
        return image;
    }

    /** The pixel there, or the one it repeats as outside the texture. */
    int at(int x, int y) { return argb[Math.floorMod(y, height) * width + Math.floorMod(x, width)]; }

    /** ARGB to ABGR, and back. */
    private static int swapped(int color) { return color & 0xFF00FF00 | color >> 16 & 0xFF | (color & 0xFF) << 16; }
}
