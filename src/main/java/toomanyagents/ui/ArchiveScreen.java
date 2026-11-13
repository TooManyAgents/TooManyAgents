package toomanyagents.ui;

import net.minecraft.network.chat.Component;

/** This world's archived agents, each restorable. */
public final class ArchiveScreen extends SettingsFormScreen {
    private final AgentUiAccess access;
    private boolean busy;

    public ArchiveScreen(AgentUiAccess access, Runnable back) {
        super(Component.literal("Archive"), back);
        this.access = access;
    }

    @Override protected int preferredControlWidth() { return 80; }

    @Override protected void build() {
        int count = 0;
        for (var value : access.list()) {
            var agent = value.getAsJsonObject();
            if (!AgentModels.text(agent, "conversation").equals("archived") || !flag(agent, "currentWorld")) continue;
            String title = AgentModels.text(agent, "taskTitle");
            String id = AgentModels.text(agent, "id");
            row(AgentModels.text(agent, "name") + (title.isBlank() ? "" : " - " + title), "", button("Restore", () -> restore(id), !busy));
            count++;
        }
        if (count == 0) note("No archived agents in this world.");
    }

    private void restore(String id) {
        busy = true;
        feedback = "Restoring…";
        rebuildForm();
        access.archiveConversation(id, false).whenComplete((done, failure) -> minecraft.execute(() -> {
            busy = false;
            feedback = failure == null ? "" : "Could not restore: " + Errors.sentence(failure);
            rebuildForm();
        }));
    }

    private static boolean flag(com.google.gson.JsonObject agent, String key) {
        return agent.has(key) && agent.get(key).isJsonPrimitive() && agent.get(key).getAsBoolean();
    }
}
