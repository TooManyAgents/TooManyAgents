package toomanyagents.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Imports git repositories on this computer as projects, from the settings. */
public final class ImportProjectsScreen extends SettingsFormScreen {
    private final ProjectImport projects;

    public ImportProjectsScreen(AgentUiAccess access, Runnable back) {
        super(Component.literal("Import projects"), back);
        projects = new ProjectImport(access, this::changed);
    }

    private void changed() {
        if (Minecraft.getInstance().gui.screen() != this) return;
        if (projects.done()) leave();
        else rebuildForm();
    }

    @Override protected String doneLabel() { return projects.action().isEmpty() ? "Done" : projects.action(); }
    // Importing is Done's; Escape leaves without it.
    @Override protected void done() {
        if (projects.action().isEmpty()) { onClose(); return; }
        projects.add();
        rebuildForm();
    }

    @Override protected void build() {
        // Beside the button, where it shows however far the list is scrolled.
        feedback = projects.repos().isEmpty() ? "" : projects.note();
        if (feedback.isEmpty() && !projects.note().isEmpty()) note(projects.note());
        for (var repo : projects.repos())
            row(ProjectScreen.home(repo.path()) + (projects.failure(repo).isEmpty() ? "" : ": " + projects.failure(repo)), "", checkbox(projects.ticked(repo), on -> { projects.toggle(repo); rebuildForm(); }, !projects.busy()));
        if (projects.lookFailed()) row("", "", button("Try again", () -> { projects.look(); rebuildForm(); }, true));
    }
}
