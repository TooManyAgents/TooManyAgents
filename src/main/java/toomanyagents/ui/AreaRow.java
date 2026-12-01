package toomanyagents.ui;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;

/** A ward's or station's area: its width and how far it reaches above and below, as captioned steppers side by side. */
final class AreaRow {
    private static final int GAP = 6;
    static final int WIDTH = 3 * Stepper.WIDTH + 2 * GAP, HEIGHT = 30;
    private static final String[] CAPTIONS = {"Width", "Above", "Below"};
    private final int x, y;
    private final List<AbstractWidget> widgets = new ArrayList<>();

    AreaRow(int x, int y, Stepper width, Stepper above, Stepper below) {
        this.x = x; this.y = y;
        var steppers = List.of(width, above, below);
        for (int i = 0; i < 3; i++) widgets.addAll(steppers.get(i).at(x + i * (Stepper.WIDTH + GAP), y + 10).widgets());
    }

    List<AbstractWidget> widgets() { return widgets; }

    void render(GuiGraphicsExtractor g, Font font) {
        for (int i = 0; i < 3; i++) g.text(font, CAPTIONS[i], x + i * (Stepper.WIDTH + GAP) + 1, y, Panel.INK, false);
    }
}
