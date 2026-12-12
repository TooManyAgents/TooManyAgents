package toomanyagents.ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Only the composer, over the world as it goes on: for a new agent where it will stand, or an answer to a question an
 * agent asked in the game chat. The chat key opens the same chat in full; leaving keeps its draft.
 */
final class AgentComposerScreen extends Screen {
    private final String agentId;
    private boolean answering;

    /** A new agent's draft, or agentId's chat; answering, it opens writing the answer to the agent's open question. */
    AgentComposerScreen(String agentId, boolean answering) {
        super(Component.literal("Message"));
        this.agentId = agentId == null ? "" : agentId;
        this.answering = answering;
    }

    String agentId() { return agentId; }

    /** Whether it opens writing an answer, once. */
    boolean takeAnswering() {
        boolean result = answering;
        answering = false;
        return result;
    }

    /** A message went, so the composer gets out of the way. */
    void sent() { onClose(); }

    @Override public void extractBackground(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {}
    @Override public boolean isPauseScreen() { return false; }
}
