package toomanyagents;

import java.util.List;
//? if >=26.3 {
import net.minecraft.util.ARGB;
//?} else
//import net.minecraft.util.FastColor;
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
    /** A project's color for an agent's name over its head: lightened further while it is too dark to read on the tag. */
    public static int nameRgb(String name) {
        int color = 0xFF000000 | rgb(name);
        for (int i = 0; i < 4 && luminance(color) < 0.6F; i++) color = lerp(0.2F, color, 0xFFFFFFFF);
        return color & 0xFFFFFF;
    }
    private static float luminance(int color) {
        //? if >=26.3 {
        return (0.2126F * ARGB.red(color) + 0.7152F * ARGB.green(color) + 0.0722F * ARGB.blue(color)) / 255F;
        //?} else
        //return (0.2126F * FastColor.ARGB32.red(color) + 0.7152F * FastColor.ARGB32.green(color) + 0.0722F * FastColor.ARGB32.blue(color)) / 255F;
    }
    /** A colour delta of the way from one ARGB colour to another. */
    public static int lerp(float delta, int from, int to) {
        //? if >=26.3 {
        return ARGB.srgbLerp(delta, from, to);
        //?} else
        //return FastColor.ARGB32.lerp(delta, from, to);
    }
    /** Text in a project's color, as agent names show in chat. */
    public static net.minecraft.network.chat.MutableComponent tint(String text, String name) {
        return net.minecraft.network.chat.Component.literal(text).withStyle(style -> style.withColor(rgb(name)));
    }
    /** Raw dye color for block models. */
    public static int worldRgb(String name) {
        var dye = dye(name);
        return (dye == null ? DyeColor.LIGHT_GRAY : dye).getTextureDiffuseColor() & 0xFFFFFF;
    }
    public static String of(com.google.gson.JsonObject project) {
        String color = JsonState.text(project, "color");
        return valid(color) ? color : "light_gray";
    }
}
