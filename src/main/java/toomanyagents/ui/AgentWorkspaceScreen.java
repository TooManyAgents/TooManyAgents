package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** A game-scaled shell for the shared agent sidebar and conversation panes. */
public final class AgentWorkspaceScreen extends Screen {
    private final String initialAgentId;
    private final JsonObject pointing;
    private Consumer<List<Path>> fileDropHandler;
    private boolean modSettings;
    private java.util.function.BiFunction<AgentUiAccess, Screen, SettingsFormScreen> form;
    // Where leaving returns to, such as the project block this was opened from.
    private Runnable back;
    private boolean offeredSetup;

    public AgentWorkspaceScreen(String agentId, JsonObject pointing) {
        super(Component.literal("Agents"));
        initialAgentId = agentId == null ? "" : agentId;
        this.pointing = pointing == null ? null : pointing.deepCopy();
    }

    /** Opens with the mod settings in the chat's place. */
    public static AgentWorkspaceScreen modSettings() {
        var screen = new AgentWorkspaceScreen(null, null);
        screen.modSettings = true;
        return screen;
    }

    /** Opens with a block's settings form in the chat's place; leaving runs back. */
    public static AgentWorkspaceScreen form(java.util.function.BiFunction<AgentUiAccess, Screen, SettingsFormScreen> form, Runnable back) {
        var screen = new AgentWorkspaceScreen(null, null);
        screen.form = form;
        screen.back = back;
        return screen;
    }
    public boolean returns() { return back != null; }
    /** Going on to something else in the workspace keeps the player here. */
    public void stay() { back = null; }

    public boolean opensModSettings() { return modSettings; }
    public java.util.function.BiFunction<AgentUiAccess, Screen, SettingsFormScreen> opensForm() { return form; }
    @Override protected void init() {
        if (!offeredSetup && !modSettings && !toomanyagents.BbSetup.get().view().ready()) {
            offeredSetup = true;
            modSettings = true;
        }
    }
    public String initialAgentId() { return initialAgentId; }
    public JsonObject pointingContext() { return pointing == null ? null : pointing.deepCopy(); }
    public void setFileDropHandler(Consumer<List<Path>> handler) { fileDropHandler = handler; }

    /** The world blurs behind the workspace, by Minecraft's own menu blur setting, then darkens. */
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBlurredBackground(partialTick);
        renderTransparentBackground(graphics);
    }

    @Override public void onFilesDrop(List<Path> paths) {
        if (fileDropHandler != null) fileDropHandler.accept(paths);
    }

    @Override public boolean isPauseScreen() { return false; }

    // Queued, since the next screen is set only after this one is removed. Only leaving to the game returns.
    @Override public void removed() {
        if (back != null) minecraft.tell(() -> { if (minecraft.screen == null && minecraft.player != null) back.run(); });
    }
}
