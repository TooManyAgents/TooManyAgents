package toomanyagents.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
//? if >=26.3 {
import org.lwjgl.sdl.SDLDialog;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDL_DialogFileCallback;
import org.lwjgl.system.MemoryUtil;
//?} else
//import org.lwjgl.util.tinyfd.TinyFileDialogs;

/** The system's folder dialog. */
final class FolderDialog {
    private FolderDialog() {}

    /** Asks for a folder, starting from the nearest one to start that exists. Completes on the render thread, with null when cancelled. */
    static CompletableFuture<String> choose(String title, String start) {
        // The dialog won't open on a missing folder.
        var existing = Path.of(start.isBlank() ? System.getProperty("user.home") : start);
        while (existing != null && !Files.isDirectory(existing)) existing = existing.getParent();
        String folder = existing == null ? System.getProperty("user.home") : existing.toString();
        // Ending in a separator opens the dialog inside the folder.
        String from = folder.endsWith(java.io.File.separator) ? folder : folder + java.io.File.separator;
        var chosen = new CompletableFuture<String>();
        //? if >=26.3 {
        // The system's dialog answers later, with no folder when it is cancelled or fails.
        var picked = new CompletableFuture<String>();
        var answer = SDL_DialogFileCallback.create((userdata, files, filter) -> {
            long first = files == 0 ? 0 : MemoryUtil.memGetAddress(files);
            picked.complete(first == 0 ? null : MemoryUtil.memUTF8(first));
        });
        // Titled, with a Choose button, and attached to the game's window so it can't open behind it.
        int properties = SDLProperties.SDL_CreateProperties();
        SDLProperties.SDL_SetStringProperty(properties, SDLDialog.SDL_PROP_FILE_DIALOG_TITLE_STRING, title);
        SDLProperties.SDL_SetStringProperty(properties, SDLDialog.SDL_PROP_FILE_DIALOG_ACCEPT_STRING, "Choose");
        SDLProperties.SDL_SetStringProperty(properties, SDLDialog.SDL_PROP_FILE_DIALOG_LOCATION_STRING, from);
        SDLProperties.SDL_SetPointerProperty(properties, SDLDialog.SDL_PROP_FILE_DIALOG_WINDOW_POINTER, Minecraft.getInstance().getWindow().handle());
        SDLDialog.SDL_ShowFileDialogWithProperties(SDLDialog.SDL_FILEDIALOG_OPENFOLDER, answer, 0, properties);
        // Queued, so the dialog has returned from its callback before the callback and properties are freed.
        picked.whenComplete((path, error) -> Minecraft.getInstance().schedule(() -> {
            answer.free();
            SDLProperties.SDL_DestroyProperties(properties);
            chosen.complete(path);
        }));
        //?} else {
        /*// The native dialog blocks until closed, so it runs off the render thread.
        CompletableFuture.supplyAsync(() -> TinyFileDialogs.tinyfd_selectFolderDialog(title, from))
            .whenComplete((path, error) -> Minecraft.getInstance().execute(() -> chosen.complete(error == null ? path : null)));
        *///?}
        return chosen;
    }
}
