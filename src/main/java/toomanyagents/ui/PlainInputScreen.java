package toomanyagents.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
//? if >=1.21.9 {
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
//?}

/**
 * A screen that takes clicks, drags and keys as plain numbers, as screens did before 1.21.9, on every version. A click
 * loses its modifiers and whether it was a double click on the way.
 */
abstract class PlainInputScreen extends Screen {
    PlainInputScreen(Component title) { super(title); }

    //? if >=1.21.9 {
    @Override public final boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) { return mouseClicked(event.x(), event.y(), event.button()); }
    @Override public final boolean mouseDragged(MouseButtonEvent event, double dx, double dy) { return mouseDragged(event.x(), event.y(), event.button(), dx, dy); }
    @Override public final boolean mouseReleased(MouseButtonEvent event) { return mouseReleased(event.x(), event.y(), event.button()); }
    @Override public final boolean keyPressed(KeyEvent event) { return keyPressed(event.key(), event.keycode(), event.modifiers()); }

    public boolean mouseClicked(double x, double y, int button) { return super.mouseClicked(click(x, y, button), false); }
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) { return super.mouseDragged(click(x, y, button), dx, dy); }
    public boolean mouseReleased(double x, double y, int button) { return super.mouseReleased(click(x, y, button)); }
    public boolean keyPressed(int key, int keycode, int modifiers) { return super.keyPressed(new KeyEvent(key, keycode, modifiers/*? if >=26.4 {*/, false/*?}*/)); }

    private static MouseButtonEvent click(double x, double y, int button) { return new MouseButtonEvent(x, y, new MouseButtonInfo(button, 0)); }
    //?}
}
