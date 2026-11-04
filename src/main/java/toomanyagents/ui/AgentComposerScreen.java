package toomanyagents.ui;

import com.google.gson.JsonObject;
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
    private JsonObject answers;

    /**
     * A new agent's draft, or agentId's chat. answers, when given, are the card's answers so far to the agent's
     * question; it opens writing the answer to the next.
     */
    AgentComposerScreen(String agentId, JsonObject answers, Runnable sent) {
        super(Component.literal("Message"));
        this.agentId = agentId == null ? "" : agentId;
        this.answers = answers;
        this.sent = sent;
        // It opens ready to type, and leaves the chats' own mode as it found it.
        typing = Composer.lastTyping;
        Composer.lastTyping = true;
    }

    String agentId() { return agentId; }

    /** The answers it opens writing after, once; null when it isn't answering. */
    JsonObject takeAnswers() {
        var result = answers;
        answers = null;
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
