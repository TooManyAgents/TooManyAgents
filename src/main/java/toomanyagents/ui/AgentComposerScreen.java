package toomanyagents.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Only the composer, over the world as it goes on: for a new agent where it will stand, or a reply from the quick
 * card. The chat key opens the same chat in full; leaving keeps its draft.
 */
final class AgentComposerScreen extends Screen {
    private final String agentId;
    private final Runnable sent;
    private final boolean typing;
    private boolean answering;

    /** A new agent's draft, or agentId's chat; answering, it opens writing the answer to the agent's open question. */
    AgentComposerScreen(String agentId, boolean answering, Runnable sent) {
        super(Component.literal("Message"));
        this.agentId = agentId == null ? "" : agentId;
        this.answering = answering;
        this.sent = sent;
        // It opens ready to type, and leaves the chats' own mode as it found it.
        typing = Composer.lastTyping;
        Composer.lastTyping = true;
    }

    String agentId() { return agentId; }

    /** Whether it opens writing an answer, once. */
    boolean takeAnswering() {
        boolean result = answering;
        answering = false;
        return result;
    }

    /** A message went, so the composer gets out of the way. */
    void sent() {
        sent.run();
        onClose();
    }

    @Override public void removed() { Composer.lastTyping = typing; }
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {}
    @Override public boolean isPauseScreen() { return false; }
}
