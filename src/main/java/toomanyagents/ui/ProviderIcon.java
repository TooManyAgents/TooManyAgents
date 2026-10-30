package toomanyagents.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** Pixel provider marks sized to Minecraft's 9px text line. */
final class ProviderIcon {
    static final int SIZE = 9;

    private ProviderIcon() {}

    /** Draws the mark for a provider id; y is the top of the text it sits beside. Returns the width drawn. */
    static int render(GuiGraphics g, String providerId, int x, int textY) {
        ResourceLocation icon = textureFor(providerId);
        if (icon == null) return 0;
        draw(g, icon, x, textY - 1);
        return SIZE;
    }

    static void draw(GuiGraphics g, ResourceLocation icon, int x, int y) {
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        g.blit(icon, x, y, 0, 0, SIZE, SIZE, SIZE, SIZE);
        RenderSystem.disableBlend();
    }

    static ResourceLocation textureFor(String providerId) { return texture("provider", providerId); }

    /** The same marks with a dark outline, 11px square, for slots. */
    static ResourceLocation outlinedFor(String providerId) { return texture("provider_outlined", providerId); }

    private static ResourceLocation texture(String folder, String providerId) {
        String name = switch (providerId) {
            case "claude-code" -> "claude";
            case "codex" -> "openai";
            case "acp-hermes-agent" -> "hermes";
            case "acp-cursor" -> "cursor";
            case "pi" -> "pi";
            case "acp-opencode" -> "opencode";
            case "acp-omp" -> "omp";
            case "acp-grok" -> "grok";
            default -> null;
        };
        return name == null ? null : ResourceLocation.fromNamespaceAndPath("too_many_agents", "textures/gui/" + folder + "/" + name + ".png");
    }
}
