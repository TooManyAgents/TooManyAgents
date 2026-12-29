package toomanyagents;

import java.util.List;
import net.minecraft.util.Mth;
import net.minecraft.world.item.DyeColor;

/** Project colors are Minecraft dye names. The world's own project is white and "No project" is light gray, as is an unknown color; BB picks the rest. */
public final class ProjectColor {
    private ProjectColor() {}
    public static final List<DyeColor> CHOICES = List.of(DyeColor.RED, DyeColor.ORANGE, DyeColor.YELLOW, DyeColor.LIME, DyeColor.GREEN,
        DyeColor.CYAN, DyeColor.LIGHT_BLUE, DyeColor.BLUE, DyeColor.PURPLE, DyeColor.MAGENTA, DyeColor.PINK);
    private static DyeColor dye(String name) {
        var dye = DyeColor.byName(name == null ? "" : name, null);
        return dye != null && (dye == DyeColor.WHITE || dye == DyeColor.LIGHT_GRAY || CHOICES.contains(dye)) ? dye : null;
    }
    public static boolean valid(String name) { return dye(name) != null; }
    /** Dye colors lightened a little so they read on the game's dark UI. */
    public static int rgb(String name) {
        return lerp(0.3F, 0xFF000000 | worldRgb(name), 0xFFFFFFFF) & 0xFFFFFF;
    }
    /** A project's color for a name in the world: lightened further while it is too dark to read on the tag, and white without a project. */
    public static int nameRgb(String name) {
        if (dye(name) == null) return 0xFFFFFF;
        int color = 0xFF000000 | rgb(name);
        for (int i = 0; i < 4 && luminance(color) < 0.6F; i++) color = lerp(0.2F, color, 0xFFFFFFFF);
        return color & 0xFFFFFF;
    }
    private static float luminance(int color) {
        return (0.2126F * (color >> 16 & 0xFF) + 0.7152F * (color >> 8 & 0xFF) + 0.0722F * (color & 0xFF)) / 255F;
    }
    /** A colour delta of the way from one ARGB colour to another, each channel on its own. */
    public static int lerp(float delta, int from, int to) {
        int color = 0;
        for (int shift = 0; shift < 32; shift += 8) color |= Mth.lerpInt(delta, from >>> shift & 0xFF, to >>> shift & 0xFF) << shift;
        return color;
    }
    /** Text in a project's color, as agent names show in chat. */
    public static net.minecraft.network.chat.MutableComponent tint(String text, String name) {
        return net.minecraft.network.chat.Component.literal(text).withStyle(style -> style.withColor(rgb(name)));
    }
    /** Raw dye color for block models. */
    public static int worldRgb(String name) {
        var dye = dye(name);
        var color = dye == null ? DyeColor.LIGHT_GRAY : dye;
        return /*? if >=26.4 {*/net.minecraft.util.CommonColors.TEXTURE_TINT_COLORS.pick(color)/*?} else {*//*color.getTextureDiffuseColor()*//*?}*/ & 0xFFFFFF;
    }
    public static String of(com.google.gson.JsonObject project) {
        String color = JsonState.text(project, "color");
        return valid(color) ? color : "light_gray";
    }
}
