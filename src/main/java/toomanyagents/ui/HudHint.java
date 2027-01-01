package toomanyagents.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderHudEvent;
import net.neoforged.neoforge.client.event.RenderHudLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaHudLayers;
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
    public static final int INTERACTION = 0, AREAS = 1, LOCATING = 2, START_AGENT = 3;
    private record Line(int order, String text) {}
    private static final List<Line> LINES = new ArrayList<>();
    // Whether hints showed last frame: the item's name draws before this frame's hints are known.
    private static boolean shown;

    private HudHint() {}

    public static void register() {
        toomanyagents.Contained.listen(EventPriority.LOWEST, false, RenderHudEvent.Post.class, event -> draw(event.getGuiGraphics()));
        toomanyagents.Contained.listen(RenderHudLayerEvent.Pre.class, event -> {
            if (shown && event.getName().equals(VanillaHudLayers.SELECTED_ITEM_NAME)) event.setCanceled(true);
        });
    }

    /** Shows text this frame. */
    public static void add(int order, String text) { LINES.add(new Line(order, text)); }

    /** How far above the bottom of the screen the game would draw one more row over the health and food bars. */
    private static int nextRow() {
        var hud = Minecraft.getInstance().gui/*? if >=26.2 {*/.hud/*?}*/;
        return Math.max(hud.leftHeight, hud.rightHeight);
    }

    /** How far the hotbar, and the bars over it that the player's game mode has, reach up from the bottom of the screen. */
    static int barsHeight() {
        var mode = Minecraft.getInstance().gameMode;
        return mode != null && mode.canHurtPlayer() ? nextRow() - 10 : 24;
    }

    private static void draw(GuiGraphicsExtractor graphics) {
        var mc = Minecraft.getInstance();
        shown = !LINES.isEmpty() && !mc.gui.hud.isHidden();
        if (shown) {
            var font = mc.font;
            // As the game places a held item's name: above the health and food bars, lower when they aren't drawn.
            int y = graphics.guiHeight() - Math.max(nextRow(), 59)
                + (mc.gameMode != null && !mc.gameMode.canHurtPlayer() ? 14 : 0);
            for (var line : LINES.stream().sorted(Comparator.comparingInt(Line::order)).toList()) {
                graphics.text(font, line.text(), (graphics.guiWidth() - font.width(line.text())) / 2, y, 0xFFFFFFFF, true);
                y -= 12;
            }
        }
        LINES.clear();
    }
}
