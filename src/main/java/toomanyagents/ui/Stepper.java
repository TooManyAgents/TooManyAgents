package toomanyagents.ui;

import java.util.List;
import java.util.function.IntConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/** − value +, clamped so only valid values can be reached. The value can also be typed. */
final class Stepper {
    static final int WIDTH = 68;
    private final Button minus, plus;
    private final EditBox field;

    Stepper(Font font, int value, int min, int max, int step, IntConsumer set, boolean enabled) {
        var current = new int[] {value};
        field = new EditBox(font, 0, 0, 26, 20, Component.literal(Integer.toString(value))) {
            // Leaving the field shows the nearest valid value, which is what was stored.
            @Override public void setFocused(boolean focused) {
                super.setFocused(focused);
                if (!focused) setValue(Integer.toString(current[0]));
            }
            //? if >=26.3 {
            // Typing that would leave something other than allowed digits is undone.
            @Override public void insertText(String text) {
                String before = getValue();
                int cursor = getCursorPosition();
                super.insertText(text);
                if (!allowed(getValue(), max)) { setValue(before); moveCursorTo(cursor, false); }
            }
            //?}
        };
        minus = Button.builder(Component.literal("-"), b -> field.setValue(Integer.toString(Math.max(min, current[0] - step)))).size(20, 20).build();
        plus = Button.builder(Component.literal("+"), b -> field.setValue(Integer.toString(Math.min(max, current[0] + step)))).size(20, 20).build();
        //? if <26.3
        /*field.setFilter(text -> allowed(text, max));*/
        field.setValue(Integer.toString(value)); field.setEditable(enabled);
        // Only a new value is set, so leaving the field never sets again a value that has since changed elsewhere.
        field.setResponder(text -> {
            //? if >=26.3
            if (!allowed(text, max)) return;
            int next = text.isEmpty() ? current[0] : valid(Integer.parseInt(text), min, max, step);
            if (next != current[0]) set.accept(current[0] = next);
            minus.active = enabled && current[0] > min; plus.active = enabled && current[0] < max;
        });
        minus.active = enabled && value > min; plus.active = enabled && value < max;
    }

    Stepper at(int x, int y) {
        minus.setPosition(x, y); field.setPosition(x + 21, y); plus.setPosition(x + 48, y);
        return this;
    }

    List<AbstractWidget> widgets() { return List.of(minus, field, plus); }

    /** Only digits, and never more than the maximum. */
    private static boolean allowed(String text, int max) {
        return text.isEmpty() || text.matches("\\d+") && text.length() <= Integer.toString(max).length() && Integer.parseInt(text) <= max;
    }

    private static int valid(int value, int min, int max, int step) { return Math.clamp(min + Math.round((value - min) / (float) step) * step, min, max); }
}
