package toomanyagents.screens;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import toomanyagents.Compat;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * Files pages on your own screens download, saved in the folder the Screens settings choose. Chat says where each went,
 * and the screen tells the agent using it on its next call. Other players' pages download nothing.
 */
final class ScreenDownloads {
    private ScreenDownloads() {}

    /** Where a download named name saves: the downloads folder, under a name no file there, or download under way, has yet. */
    static Path target(String name, java.util.function.Predicate<Path> taken) throws IOException {
        var folder = Files.createDirectories(TooManyAgentsClientSettings.get().downloadsFolder());
        String safe = Path.of(name.isBlank() ? "download" : name).getFileName().toString();
        int dot = safe.lastIndexOf('.');
        String stem = dot > 0 ? safe.substring(0, dot) : safe, extension = dot > 0 ? safe.substring(dot) : "";
        var file = folder.resolve(safe);
        for (int n = 1; Files.exists(file) || taken.test(file); n++) file = folder.resolve(stem + " (" + n + ")" + extension);
        return file;
    }

    /** Says in chat that file saved, or that name couldn't, and keeps it for the next agent call on the view's screen. */
    static void finished(ScreenView view, String name, Path file) {
        Minecraft.getInstance().schedule(() -> {
            if (view != null) view.downloads.add(file == null ? "Couldn't download " + name + "." : file.toString());
            var player = Minecraft.getInstance().player;
            if (player == null) return;
            Component message;
            if (file == null) message = Component.literal("Couldn't download " + name + ".");
            else {
                var folder = file.getParent();
                String shown = folder.getFileName() == null ? folder.toString() : folder.getFileName().toString();
                message = Component.literal("Downloaded " + file.getFileName() + " to ").append(Component.literal(shown)
                    .withStyle(style -> style.withUnderlined(true).withClickEvent(Compat.openFile(folder)))).append(".");
            }
            Minecraft.getInstance().gui.hud.getChat().addClientSystemMessage(message.copy().withStyle(ChatFormatting.GRAY));
        });
    }
}
