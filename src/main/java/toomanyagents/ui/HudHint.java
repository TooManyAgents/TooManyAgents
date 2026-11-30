package toomanyagents.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The hint lines above the hotbar, such as "Showing areas, press Esc to hide". Each frame, whatever wants a hint adds
 * it, and they draw together as plain shadowed text where a held item's name goes, stacking upward. While any show,
 * the item's name doesn't.
 */
public final class HudHint {
    /** Lower orders sit nearer the hotbar. */
    public static final int INTERACTION = 0, AREAS = 1, LOCATING = 2;
    private record Line(int order, String text) {}
    private static final List<Line> LINES = new ArrayList<>();
    // Whether hints showed last frame: the item's name draws before this frame's hints are known.
    private static boolean shown;

    private HudHint() {}

    public static void register() {
        toomanyagents.Contained.listen(EventPriority.LOWEST, false, RenderGuiEvent.Post.class, event -> draw(event.getGuiGraphics()));
        toomanyagents.Contained.listen(RenderGuiLayerEvent.Pre.class, event -> {
            if (shown && event.getName().equals(VanillaGuiLayers.SELECTED_ITEM_NAME)) event.setCanceled(true);
        });
    }

    /** Shows text this frame. */
    public static void add(int order, String text) { LINES.add(new Line(order, text)); }

    private static void draw(GuiGraphicsExtractor graphics) {
        var mc = Minecraft.getInstance();
        shown = !LINES.isEmpty() && !/*? if >=26.2 {*/mc.gui.hud.isHidden()/*?} else {*//*mc.options.hideGui*//*?}*/;
        if (shown) {
            var font = mc.font;
            // As the game places a held item's name: above the health and food bars, lower when they aren't drawn.
            int y = graphics.guiHeight() - Math.max(Math.max(mc.gui/*? if >=26.2 {*/.hud/*?}*/.leftHeight, mc.gui/*? if >=26.2 {*/.hud/*?}*/.rightHeight), 59)
                + (mc.gameMode != null && !mc.gameMode.canHurtPlayer() ? 14 : 0);
            for (var line : LINES.stream().sorted(Comparator.comparingInt(Line::order)).toList()) {
                graphics.text(font, line.text(), (graphics.guiWidth() - font.width(line.text())) / 2, y, 0xFFFFFFFF, true);
                y -= 12;
            }
        }
        LINES.clear();
    }
}
