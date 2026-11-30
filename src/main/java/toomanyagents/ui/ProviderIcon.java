package toomanyagents.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/** Pixel provider marks sized to Minecraft's 9px text line. */
final class ProviderIcon {
    static final int SIZE = 9;

    private ProviderIcon() {}

    /** Draws the mark for a provider id, a generic one for providers without their own; textY is the top of the text it sits beside. */
    static void render(GuiGraphicsExtractor g, String providerId, int x, int textY) {
        Identifier icon = textureFor(providerId);
        if (icon != null) draw(g, icon, x, textY - 1);
    }

    static void draw(GuiGraphicsExtractor g, Identifier icon, int x, int y) {
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        g.blit(icon, x, y, 0, 0, SIZE, SIZE, SIZE, SIZE);
        RenderSystem.disableBlend();
    }

    static Identifier textureFor(String providerId) { return texture("provider", providerId); }

    /** Whether the provider has a mark of its own rather than the generic one. */
    static boolean hasOwn(String providerId) { return toomanyagents.ProviderMarks.of(providerId) != null; }

    private static Identifier texture(String folder, String providerId) {
        if (providerId.isEmpty()) return null;
        return Identifier.fromNamespaceAndPath("too_many_agents", "textures/gui/" + folder + "/" + toomanyagents.ProviderMarks.mark(providerId) + ".png");
    }
}
