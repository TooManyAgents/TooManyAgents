package toomanyagents.ui;

//? if >=26.3 {
import com.mojang.blaze3d.platform.InputConstants;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractScrollArea;
import net.minecraft.client.gui.components.AbstractTextAreaWidget;
import net.minecraft.client.gui.components.MultilineTextField;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringUtil;

/**
 * The multiline editing ChatInput builds on, as Minecraft's MultiLineEditBox (whose constructor is private) does it:
 * input in key, scan code and modifier numbers, and a scroll bar drawn only by the subclass. Its hosts pass on only
 * clicks over the text, so the bar isn't dragged: the wheel and the cursor scroll it.
 */
abstract class TextArea extends AbstractTextAreaWidget {
    private final Font font;
    private final Component placeholder;
    final MultilineTextField textField;

    TextArea(Font font, int x, int y, int width, int height, Component placeholder, Component narration) {
        super(x, y, width, height, narration, AbstractScrollArea.defaultSettings(4));
        this.font = font;
        this.placeholder = placeholder;
        textField = new MultilineTextField(font, width - totalInnerPadding());
        textField.setCursorListener(this::scrollToCursor);
    }

    void setCharacterLimit(int limit) { textField.setCharacterLimit(limit); }

    void setValueListener(Consumer<String> listener) { textField.setValueListener(listener); }

    public void setValue(String value) { textField.setValue(value); }

    public String getValue() { return textField.value(); }

    @Override public void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, Component.translatable("gui.narrate.editBox", getMessage(), getValue()));
    }

    // Events go to the numbered methods below, which subclasses override.
    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) { return mouseClicked(event.x(), event.y(), event.button()); }
    @Override public boolean mouseReleased(MouseButtonEvent event) { return mouseReleased(event.x(), event.y(), event.button()); }
    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) { return mouseDragged(event.x(), event.y(), event.button(), dx, dy); }
    @Override public boolean keyPressed(KeyEvent event) { return keyPressed(event.key(), event.keycode(), event.modifiers()); }
    @Override public boolean charTyped(CharacterEvent event) {
        boolean handled = false;
        for (char character : Character.toChars(event.codepoint())) handled |= charTyped(character, 0);
        return handled;
    }

    public boolean mouseClicked(double x, double y, int button) {
        if (withinContentAreaPoint(x, y) && button == InputConstants.MOUSE_BUTTON_LEFT) {
            textField.setSelecting(Minecraft.getInstance().hasShiftDown());
            seekCursorScreen(x, y);
            return true;
        }
        return visible && withinContentAreaPoint(x, y);
    }

    public boolean mouseReleased(double x, double y, int button) { return button == InputConstants.MOUSE_BUTTON_LEFT; }

    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (withinContentAreaPoint(x, y) && button == InputConstants.MOUSE_BUTTON_LEFT) {
            textField.setSelecting(true);
            seekCursorScreen(x, y);
            textField.setSelecting(Minecraft.getInstance().hasShiftDown());
            return true;
        }
        return false;
    }

    public boolean keyPressed(int key, int scanCode, int modifiers) { return textField.keyPressed(new KeyEvent(key, scanCode, modifiers/*? if >=26.4 {*/, false/*?}*/)); }

    public boolean charTyped(char character, int modifiers) {
        if (!visible || !isFocused() || !StringUtil.isAllowedChatCharacter(character)) return false;
        textField.insertText(Character.toString(character));
        return true;
    }

    // Typed keys are text while it has focus, so the screen's own keys and keyboard navigation leave them alone.
    @Override public boolean capturesInput() { return visible && isFocused(); }

    @Override public void setFocused(boolean focused) {
        super.setFocused(focused);
        // Typed characters reach a focused text field only while it holds the system's text input.
        Minecraft.getInstance().onTextInputFocusChange(this, focused);
    }

    @Override public boolean isMouseOver(double x, double y) {
        return active && visible && x >= getX() && y >= getY() && x < getX() + width && y < getY() + height;
    }

    @Override protected final void extractContents(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {
        //? if >=26.4
        int mouseX = graphics.mouseX(), mouseY = graphics.mouseY(); float partialTick = graphics.partialTicks();
        renderContents(graphics, mouseX, mouseY, partialTick);
    }

    protected abstract void renderContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick);

    /** The grey hint shown while the field is empty and unfocused. */
    protected void renderPlaceholder(GuiGraphicsExtractor graphics) {
        graphics.textWithWordWrap(font, placeholder, getX() + innerPadding(), getY() + innerPadding(), width - totalInnerPadding(), 0xCCE0E0E0);
    }

    // The subclass draws the scroll bar, with the other decorations.
    @Override protected void extractScrollbar(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY*//*?}*/) {}

    @Override protected final void extractDecorations(GuiGraphicsExtractor graphics) { renderDecorations(graphics); }

    protected abstract void renderDecorations(GuiGraphicsExtractor graphics);

    @Override public int getInnerHeight() { return 9 * textField.getLineCount(); }

    @Override protected double scrollRate() { return 9.0 / 2.0; }

    protected int getMaxScrollAmount() { return maxScrollAmount(); }

    protected boolean scrollbarVisible() { return getInnerHeight() > getHeight(); }

    protected boolean withinContentAreaPoint(double x, double y) {
        return x >= getX() && x < getX() + width && y >= getY() && y < getY() + height;
    }

    private void scrollToCursor() {
        double amount = scrollAmount();
        var first = textField.getLineView((int) (amount / 9.0));
        if (textField.cursor() <= first.beginIndex()) amount = textField.getLineAtCursor() * 9;
        else {
            var last = textField.getLineView((int) ((amount + height) / 9.0) - 1);
            if (textField.cursor() > last.endIndex()) amount = textField.getLineAtCursor() * 9 - height + 9 + totalInnerPadding();
        }
        setScrollAmount(amount);
    }

    private void seekCursorScreen(double x, double y) {
        textField.seekCursorToPoint(x - getX() - innerPadding(), y - getY() - innerPadding() + scrollAmount());
    }
}
//?}
