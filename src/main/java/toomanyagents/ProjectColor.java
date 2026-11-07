package toomanyagents;

import java.util.List;
import net.minecraft.util.FastColor;
import net.minecraft.world.item.DyeColor;

/** Project colors are Minecraft dye names. "No project" is white and the world's own project is light gray; BB picks the rest. */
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
        var dye = dye(name);
        int color = dye == null ? 0xFFFFFF : dye.getTextureDiffuseColor();
        return FastColor.ARGB32.lerp(0.3F, color, 0xFFFFFFFF) & 0xFFFFFF;
    }
    /** Text in a project's color, as agent names show in chat. */
    public static net.minecraft.network.chat.MutableComponent tint(String text, String name) {
        return net.minecraft.network.chat.Component.literal(text).withStyle(style -> style.withColor(rgb(name)));
    }
    /** Raw dye color for block models. */
    public static int worldRgb(String name) {
        var dye = dye(name);
        return dye == null ? 0xFFFFFF : dye.getTextureDiffuseColor() & 0xFFFFFF;
    }
    public static String of(com.google.gson.JsonObject project) {
        String color = JsonState.text(project, "color");
        return valid(color) ? color : "white";
    }
}
