package toomanyagents.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** A text box inside the quick card. Movement pauses only while you type; Esc goes back to the card. */
final class QuickReplyScreen extends Screen {
    private final AgentQuickCard card;
    private final boolean answer;
    private EditBox input;

    QuickReplyScreen(AgentQuickCard card, boolean answer) {
        super(Component.literal("Reply"));
        this.card = card;
        this.answer = answer;
    }

    boolean answer() { return answer; }

    @Override protected void init() {
        String hint = answer ? "Your answer" : card.pendingPrompt() ? "Message " + card.agentName() + " instead" : "Message " + card.agentName();
        input = addRenderableWidget(new EditBox(font, card.inputX(), card.inputY(), Math.max(40, card.inputWidth()), 14, Component.literal(hint)));
        input.setMaxLength(4000);
        input.setHint(Component.literal(hint));
        setInitialFocus(input);
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            String text = input.getValue().strip();
            onClose();
            card.submit(text, answer);
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // The card draws on the HUD underneath; keep the box where the card left room for it.
        input.setX(card.inputX());
        input.setY(card.inputY());
        input.setWidth(Math.max(40, card.inputWidth()));
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {}
    @Override public boolean isPauseScreen() { return false; }
}
