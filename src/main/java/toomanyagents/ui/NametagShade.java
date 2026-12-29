package toomanyagents.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
//? if >=26.3 {
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
//?} else
//import net.minecraft.client.renderer.LevelRenderer;

/** Draws text and marks as bright as the game draws its own nametags in the same light. */
public final class NametagShade {
    private NametagShade() {}

    /** Draws once in this color and light. */
    public interface Pass { void draw(int color, int light); }

    /** The passes, each over the last, that give what stands in light the look of the game's nametags. */
    public static void draw(int color, int light, Pass pass) {
        //? if >=26.3 {
        // The game draws a name lit, then what shows through walls over it, unlit: its backdrop and a fainter copy.
        pass.draw(ARGB.scaleRGB(color, 1 - backdrop()), LightCoordsUtil.lightCoordsWithEmission(light, 2));
        pass.draw(throughWalls(color), 0xF000F0);
        //?} else
        //pass.draw(color, light);
    }

    /** A color as it shows through walls. */
    static int throughWalls(int color) {
        //? if >=26.3 {
        return ARGB.multiplyAlpha(color, Math.max((backdrop() + 0.75F) * 0.5F, 0.5F));
        //?} else
        //return (color >>> 24) / 8 << 24 | color & 0xFFFFFF;
    }

    //? if >=26.3 {
    private static float backdrop() { return Minecraft.getInstance().options.getBackgroundOpacity(0.25F); }
    //?}

    /** The light at a place in your world. */
    static int light(BlockPos at) {
        var level = Minecraft.getInstance().level;
        //? if >=26.3 {
        return LightCoordsUtil.getLightCoords(level, at);
        //?} else
        //return LevelRenderer.getLightColor(level, at);
    }
}
