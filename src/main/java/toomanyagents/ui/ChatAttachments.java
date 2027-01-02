package toomanyagents.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Image copies live in the OS temporary directory, never in the agent's project. */
final class ChatAttachments {
    private static final long MAX_BYTES = 5 * 1024 * 1024;
    private static final boolean MAC = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    static boolean isImage(Path path) {
        var name = path.getFileName();
        return name != null && name.toString().toLowerCase(Locale.ROOT).matches(".*\\.(png|jpe?g|gif|webp)$");
    }

    static Path imagePath(String clipboard) {
        String value = clipboard.strip();
        if (value.length() > 1 && (value.startsWith("\"") && value.endsWith("\"") || value.startsWith("'") && value.endsWith("'")))
            value = value.substring(1, value.length() - 1);
        try {
            Path path = value.startsWith("file:") ? Path.of(java.net.URI.create(value)) : Path.of(value);
            return path.isAbsolute() && isImage(path) && Files.isRegularFile(path) ? path : null;
        } catch (IllegalArgumentException ignored) { return null; }
    }

    /** A Windows path has no quotes in it, and its backslashes are separators the agent should read as written. */
    static String fileText(Path path) {
        String value = path.toAbsolutePath().normalize().toString();
        return "\"" + (WINDOWS ? value : value.replace("\\", "\\\\").replace("\"", "\\\"")) + "\"";
    }

    private static Path temporaryImage(String suffix) throws IOException {
        Path directory = Path.of(System.getProperty("java.io.tmpdir"), "too-many-agents-images");
        Files.createDirectories(directory);
        return Files.createTempFile(directory, "image-", suffix);
    }

    static String copyImage(Path source) throws IOException {
        if (!isImage(source)) throw new Errors.Told("Unsupported image format.");
        if (Files.size(source) > MAX_BYTES) throw new Errors.Told("Image too large (5 MB max).");
        String name = source.getFileName().toString();
        Path copy = temporaryImage(name.substring(name.lastIndexOf('.')).toLowerCase(Locale.ROOT));
        try {
            Files.copy(source, copy, StandardCopyOption.REPLACE_EXISTING);
            validate(copy);
            return copy.toString();
        } catch (IOException failure) { Files.deleteIfExists(copy); throw failure; }
    }

    /** Why attaching failed, as the player reads it: a refusal's reason, else otherwise, with the failure in the log. */
    static String reason(Throwable failure, String otherwise) {
        var cause = Errors.cause(failure);
        if (cause instanceof Errors.Told) return cause.getMessage();
        com.mojang.logging.LogUtils.getLogger().warn("Could not attach an image", failure);
        return otherwise;
    }

    static void removeCopies(List<String> copies) {
        for (String copy : copies) {
            try {
                Path path = Path.of(copy);
                if (!path.getFileName().toString().matches("image-\\d+\\.(png|jpe?g|gif|webp)")) continue;
                Path directory = Path.of(System.getProperty("java.io.tmpdir"), "too-many-agents-images").toRealPath();
                if (path.getParent().toRealPath().equals(directory)) Files.deleteIfExists(path);
            } catch (IOException failure) {
                com.mojang.logging.LogUtils.getLogger().warn("Could not remove a Minecraft temporary image", failure);
            }
        }
    }

    private static void validate(Path path) throws IOException {
        long size = Files.size(path);
        if (size == 0) throw new Errors.Told("Image is empty.");
        if (size > MAX_BYTES) throw new Errors.Told("Image too large (5 MB max).");
        byte[] header;
        try (var stream = Files.newInputStream(path)) { header = stream.readNBytes(12); }
        boolean png = header.length >= 8 && header[0] == (byte)137 && header[1] == 80 && header[2] == 78 && header[3] == 71;
        boolean jpeg = header.length >= 3 && header[0] == (byte)255 && header[1] == (byte)216 && header[2] == (byte)255;
        boolean gif = header.length >= 6 && new String(header, 0, 3, java.nio.charset.StandardCharsets.US_ASCII).equals("GIF");
        boolean webp = header.length >= 12 && new String(header, 0, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF")
            && new String(header, 8, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("WEBP");
        String name = path.toString();
        if (!(name.endsWith(".png") && png || (name.endsWith(".jpg") || name.endsWith(".jpeg")) && jpeg
                || name.endsWith(".gif") && gif || name.endsWith(".webp") && webp))
            throw new Errors.Told("Unsupported image format.");
    }

    /** What the clipboard holds besides text: copied files (Finder, Explorer, Dolphin) or image data (a screenshot, browsers). */
    record Pasted(List<Path> files, String image) {}

    /**
     * Finder, Linux file managers and browsers put bare file names or a URL beside the real files or image; other text is just text.
     * Windows puts no text beside copied files or a screenshot, and reading its clipboard is too slow to try for text.
     */
    static boolean mayHoldFiles(String clipboard) {
        String value = clipboard.strip();
        if (value.isEmpty()) return true;
        if (WINDOWS) return false;
        String[] lines = value.split("\\R");
        if (lines.length > 20) return false;
        for (String line : lines)
            if (!line.strip().matches("(?i)[a-z][a-z0-9+.-]*://\\S+|.*\\.[a-z0-9]{1,5}")) return false;
        return true;
    }

    // Runs in osascript so AWT's macOS event loop never starts inside GLFW's application.
    private static final String PASTEBOARD = """
        ObjC.import('AppKit');
        function run(argv) {
          const pb = $.NSPasteboard.generalPasteboard, items = pb.pasteboardItems, lines = [];
          for (let i = 0; i < items.count; i++) {
            const url = items.objectAtIndex(i).stringForType('public.file-url');
            if (!url.isNil()) lines.push('file\\t' + $.NSURL.URLWithString(url).path.js);
          }
          if (lines.length) return lines.join('\\n');
          let data = pb.dataForType('public.png');
          if (data.isNil()) {
            const image = $.NSImage.alloc.initWithPasteboard(pb);
            if (image.isNil()) return 'none';
            const rep = $.NSBitmapImageRep.imageRepWithData(image.TIFFRepresentation);
            if (rep.isNil()) return 'none';
            data = rep.representationUsingTypeProperties($.NSBitmapImageFileTypePNG, $());
          }
          if (!data.writeToFileAtomically(argv[0], true)) throw new Error('Could not save the clipboard image.');
          return 'image';
        }
        """;

    // Windows PowerShell, which every Windows has, for the same reason. The image's path comes in TMA_IMAGE. A browser's
    // PNG keeps the transparency its bitmap loses.
    private static final String CLIPBOARD = """
        [Console]::OutputEncoding = [Text.Encoding]::UTF8
        Add-Type -AssemblyName System.Windows.Forms
        $files = [Windows.Forms.Clipboard]::GetFileDropList()
        if ($files.Count) { foreach ($file in $files) { 'file' + [char]9 + $file }; exit }
        $png = [Windows.Forms.Clipboard]::GetData('PNG')
        if ($png -is [IO.MemoryStream]) { [IO.File]::WriteAllBytes($env:TMA_IMAGE, $png.ToArray()); 'image'; exit }
        $image = [Windows.Forms.Clipboard]::GetImage()
        if ($image -eq $null) { 'none'; exit }
        $image.Save($env:TMA_IMAGE, [Drawing.Imaging.ImageFormat]::Png)
        'image'
        """;

    //? if >=26.3 {
    /** On Linux only the focused window may read the clipboard, so Minecraft's own does, on the client thread as SDL asks. */
    private static Pasted linuxClipboard() {
        var files = new ArrayList<Path>();
        byte[] list = clipboardData("text/uri-list");
        if (list != null) for (String line : new String(list, java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
            try { if (line.startsWith("file:")) files.add(Path.of(java.net.URI.create(line.strip()))); }
            catch (IllegalArgumentException notHere) { /* A file on another computer. */ }
        }
        byte[] png = files.isEmpty() ? clipboardData("image/png") : null;
        if (png == null) return new Pasted(files, null);
        try {
            Path image = temporaryImage(".png");
            try { validate(Files.write(image, png)); }
            catch (IOException failure) { Files.deleteIfExists(image); throw failure; }
            return new Pasted(files, image.toString());
        } catch (IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
    }

    private static byte[] clipboardData(String type) {
        if (!org.lwjgl.sdl.SDLClipboard.SDL_HasClipboardData(type)) return null;
        var data = org.lwjgl.sdl.SDLClipboard.SDL_GetClipboardData(type);
        if (data == null) return null;
        try {
            byte[] bytes = new byte[data.remaining()];
            data.get(0, bytes); // Keeps its position, which SDL_free frees from.
            return bytes;
        } finally { org.lwjgl.sdl.SDLStdinc.SDL_free(data); }
    }
    //?} else {
    /*/^* GLFW reads only text, so on Linux this runs in a Java of its own, as AWT can't share the game's. It loads nothing else of the mod. ^/
    static final class LinuxClipboard {
        public static void main(String[] image) throws Exception {
            var clipboard = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard();
            var files = java.awt.datatransfer.DataFlavor.javaFileListFlavor;
            var png = new java.awt.datatransfer.DataFlavor("image/png;class=java.io.InputStream");
            if (clipboard.isDataFlavorAvailable(files))
                for (Object file : (List<?>) clipboard.getData(files)) System.out.println("file\t" + file);
            else if (clipboard.isDataFlavorAvailable(png)) {
                try (var data = (java.io.InputStream) clipboard.getData(png)) { Files.copy(data, Path.of(image[0]), StandardCopyOption.REPLACE_EXISTING); }
                System.out.println("image");
            } else System.out.println("none");
        }
    }
    *///?}

    static Pasted pasteboard() throws Exception {
        //? if >=26.3
        if (!MAC && !WINDOWS) return net.minecraft.client.Minecraft.getInstance().submit(ChatAttachments::linuxClipboard).get();
        Path image = temporaryImage(".png");
        Path output = Files.createTempFile("too-many-agents-pasteboard-", ".txt");
        boolean keep = false;
        try {
            // Encoded, since a command line can't carry the script's quotes and line breaks to PowerShell as written.
            var reader =
                //? if <26.3 {
                /*!MAC && !WINDOWS ? new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx128m", "-Dstdout.encoding=UTF-8", "-cp",
                    net.neoforged.fml.ModList.get().getModFileById("too_many_agents").getFile().getFilePath().toString(), LinuxClipboard.class.getName(), image.toString()) :
                *///?}
                MAC ? new ProcessBuilder("/usr/bin/osascript", "-l", "JavaScript", "-e", PASTEBOARD, image.toString())
                : new ProcessBuilder(Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe").toString(),
                    "-NoProfile", "-NonInteractive", "-STA", "-EncodedCommand",
                    java.util.Base64.getEncoder().encodeToString(CLIPBOARD.getBytes(java.nio.charset.StandardCharsets.UTF_16LE)));
            reader.environment().put("TMA_IMAGE", image.toString());
            Process process = reader.redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            // PowerShell waits on an open input.
            process.getOutputStream().close();
            // PowerShell's first start after the computer does can take seconds.
            if (!process.waitFor(MAC ? 5 : 15, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor();
                throw new Errors.Told("Could not read the clipboard.");
            }
            if (process.exitValue() != 0) throw new Errors.Told("Could not read the clipboard.");
            String result = Files.readString(output).strip();
            if (result.equals("image")) {
                validate(image);
                keep = true;
                return new Pasted(List.of(), image.toString());
            }
            var files = new ArrayList<Path>();
            for (String line : result.split("\\R")) if (line.startsWith("file\t")) files.add(Path.of(line.substring(5)));
            return new Pasted(files, null);
        } finally {
            if (!keep) Files.deleteIfExists(image);
            Files.deleteIfExists(output);
        }
    }
}
