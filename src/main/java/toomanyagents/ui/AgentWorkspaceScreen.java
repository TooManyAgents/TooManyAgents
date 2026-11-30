package toomanyagents.ui;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** A game-scaled shell for the shared agent sidebar and conversation panes. */
public final class AgentWorkspaceScreen extends Screen {
    private final String initialAgentId;
    private Consumer<List<Path>> fileDropHandler;
    private boolean shown, offeredSetup;

    public AgentWorkspaceScreen(String agentId) {
        super(Component.literal("Agents"));
        initialAgentId = agentId == null ? "" : agentId;
    }

    /** Until BB is connected, the agent view first offers its setup, in the mod settings, which come back here. */
    @Override protected void init() {
        if (offeredSetup || toomanyagents.BbSetup.get().view().ready()) return;
        offeredSetup = true;
        minecraft.gui.setScreen(new TooManyAgentsSettingsScreen(InventoryAgents.access(), SettingsFormScreen.backTo(this)));
    }
    public String initialAgentId() { return initialAgentId; }
    /** True the first time the agent panels take this screen, which then opens on its initial agent; later it keeps theirs. */
    boolean firstShown() {
        boolean first = !shown;
        shown = true;
        return first;
    }
    public void setFileDropHandler(Consumer<List<Path>> handler) { fileDropHandler = handler; }

    /** The world blurs behind the workspace, by Minecraft's own menu blur setting, then darkens. */
    @Override public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        //? if >=26.1 {
        extractBlurredBackground(graphics);
        extractTransparentBackground(graphics);
        //?} else {
        /*renderBlurredBackground(partialTick);
        renderTransparentBackground(graphics);
        *///?}
    }

    @Override public void onFilesDrop(List<Path> paths) {
        if (fileDropHandler != null) fileDropHandler.accept(paths);
    }

    @Override public boolean isPauseScreen() { return false; }
}
