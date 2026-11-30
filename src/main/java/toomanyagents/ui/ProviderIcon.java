package toomanyagents.ui;

//? if <26.3
/*import com.mojang.blaze3d.systems.RenderSystem;*/
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/** Pixel provider marks sized to Minecraft's 9px text line. */
final class ProviderIcon {
    static final int SIZE = 9;

    private ProviderIcon() {}

    /** Draws the mark for a provider id, a generic one for providers without their own; textY is the top of the text it sits beside. */
    static void render(GuiGraphicsExtractor g, String providerId, int x, int textY) { render(g, providerId, x, textY, -1); }

    /** The mark tinted by argb, -1 for none. */
    static void render(GuiGraphicsExtractor g, String providerId, int x, int textY, int argb) {
        Identifier icon = textureFor(providerId);
        if (icon != null) draw(g, icon, x, textY - 1, argb);
    }

    static void draw(GuiGraphicsExtractor g, Identifier icon, int x, int y) { draw(g, icon, x, y, -1); }

    private static void draw(GuiGraphicsExtractor g, Identifier icon, int x, int y, int argb) {
        //? if <26.3 {
        /*RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        *///?}
        Draw.blit(g, icon, x, y, SIZE, SIZE, 0, 0, SIZE, SIZE, SIZE, SIZE, argb);
        //? if <26.3
        /*RenderSystem.disableBlend();*/
    }

    static Identifier textureFor(String providerId) { return texture("provider", providerId); }

    /** Whether the provider has a mark of its own rather than the generic one. */
    static boolean hasOwn(String providerId) { return toomanyagents.ProviderMarks.of(providerId) != null; }

    private static Identifier texture(String folder, String providerId) {
        if (providerId.isEmpty()) return null;
        return Identifier.fromNamespaceAndPath("too_many_agents", "textures/gui/" + folder + "/" + toomanyagents.ProviderMarks.mark(providerId) + ".png");
    }
}
