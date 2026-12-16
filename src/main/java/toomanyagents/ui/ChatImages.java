package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
//? if <1.21.6
//import com.mojang.blaze3d.systems.RenderSystem;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.function.IntSupplier;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/** Screen-owned image cache. Decode off-thread; upload and release on Minecraft's render thread. */
final class ChatImages implements AutoCloseable {
    private static final java.util.concurrent.ExecutorService DECODER = Executors.newFixedThreadPool(2, runnable -> {
        var thread = new Thread(runnable, "Chat image decoder"); thread.setDaemon(true); return thread;
    });
    // Loads in flight across every chat, freed as each completes so a dropped upload task can't hold its slot.
    private static final java.util.concurrent.atomic.AtomicInteger pending = new java.util.concurrent.atomic.AtomicInteger();
    private static int liveTextures, uploads;
    private static long liveBytes;
    static final class Image {
        Identifier texture;
        String error = "";
        int width, height;
        boolean loading = true;
    }
    /** Diagrams carry their texels per chat unit; images have none. The image is null when there was no memory for it. */
    private record Pixels(NativeImage image, int density) {}
    private final LinkedHashMap<String, Image> images = new LinkedHashMap<>(16, 0.75f, true);
    private final java.util.Map<String, Size> dimensions = new java.util.HashMap<>();
    private int layoutVersion;
    private final AgentChatScreen.AssetLoader load;
    private final IntSupplier pixels;
    private int generation;
    private long textureBytes;

    /** Diagrams render for the chat's screen pixels per unit, so their texels land 1:1 on the screen. */
    ChatImages(AgentChatScreen.AssetLoader load, IntSupplier pixels) { this.load = load; this.pixels = pixels; }

    record Size(int width, int height) {}

    /** Images shrink to fit. Diagrams keep their size in chat units; the chat scrolls those wider than it. */
    Size size(String kind, String source, int width, int maxHeight) {
        var size = dimensions.get(key(kind, source));
        if (size == null) return new Size(width, 2 * ChatMarkdown.LINE_HEIGHT);
        if (kind.equals("mermaid")) return size;
        double scale = Math.min((double)width / size.width(), (double)maxHeight / size.height());
        return new Size(Math.max(1, (int)(size.width() * scale)), Math.max(1, (int)(size.height() * scale)));
    }

    boolean rendered(String kind, String source) { return dimensions.containsKey(key(kind, source)); }

    private String key(String kind, String source) {
        return (kind.equals("mermaid") ? kind + "@" + pixels.getAsInt() : kind) + "\n" + source;
    }

    int layoutVersion() { return layoutVersion; }

    Image get(String kind, String source) {
        String key = key(kind, source);
        Image image = images.get(key);
        if (image != null) return image;
        image = new Image();
        // Visible assets start as slots free up; off-screen messages never initiate downloads.
        if (pending.get() >= 2) return image;
        images.put(key, image);
        pending.incrementAndGet();
        int requestedGeneration = generation;
        Image target = image;
        CompletableFuture<JsonObject> request;
        try { request = load.load(kind, source, pixels.getAsInt()); }
        catch (Exception failure) { request = CompletableFuture.failedFuture(failure); }
        request.thenApplyAsync(ChatImages::decode, DECODER).whenComplete((pixels, failure) -> { pending.decrementAndGet(); Minecraft.getInstance().execute(() -> {
            var nativeImage = pixels == null ? null : pixels.image();
            if (generation != requestedGeneration) { if (nativeImage != null) nativeImage.close(); return; }
            target.loading = false;
            if (failure != null) { target.error = reason(failure); trim(target); return; }
            // Filling it failed, as logged: the slot stays empty.
            if (nativeImage == null) return;
            try {
                try {
                    var texture = Identifier.fromNamespaceAndPath("too_many_agents", "chat_image_" + ++uploads);
                    Textures.register(texture, nativeImage);
                    target.texture = texture;
                    target.width = nativeImage.getWidth(); target.height = nativeImage.getHeight();
                    int density = Math.max(1, pixels.density());
                    dimensions.put(key, new Size(target.width / density, target.height / density));
                    layoutVersion++;
                    textureBytes += (long)target.width * target.height * 4;
                    liveTextures++;liveBytes+=(long)target.width*target.height*4;
                } catch (Throwable error) { nativeImage.close(); throw error; }
                trim(target);
            } catch (Exception error) {
                // Out of texture memory, say: the slot stays empty.
                com.mojang.logging.LogUtils.getLogger().warn("Could not upload a chat image", error);
            }
        }); });
        return image;
    }

    void retry(String kind, String source) {
        var image = images.remove(key(kind, source));
        if (image != null) release(image);
    }

    private void trim(Image newest) {
        var iterator = images.entrySet().iterator();
        while ((images.size() > 24 || textureBytes > 64L * 1024 * 1024) && iterator.hasNext()) {
            var image = iterator.next().getValue();
            if (image == newest || image.loading) continue;
            iterator.remove(); release(image);
        }
    }

    private void release(Image image) {
        if (image.texture != null) {
            Textures.release(image.texture);
            textureBytes -= (long)image.width * image.height * 4;
            liveTextures--;liveBytes-=(long)image.width*image.height*4;
            image.texture = null;
        }
    }

    static JsonObject resources() {
        var result=new JsonObject();result.addProperty("textures",liveTextures);result.addProperty("bytes",liveBytes);result.addProperty("pending",pending.get());return result;
    }

    @Override public void close() {
        generation++;
        images.values().forEach(this::release); images.clear(); dimensions.clear(); textureBytes = 0;
        layoutVersion++;
    }

    static void draw(GuiGraphicsExtractor graphics, Image image, int x, int y, int width, int height) {
        double scale = Math.min((double)width / image.width, (double)height / image.height);
        int w = Math.max(1, (int)(image.width * scale)), h = Math.max(1, (int)(image.height * scale));
        //? if <1.21.6 {
        /*// Blit doesn't blend by default; without it, translucent texels draw at full strength.
        RenderSystem.enableBlend();
        *///?}
        Draw.blit(graphics, image.texture, x + (width-w)/2, y + (height-h)/2, w, h, 0, 0,
            image.width, image.height, image.width, image.height, -1);
        //? if <1.21.6
        //RenderSystem.disableBlend();
    }

    /** Squishes nearly square images to fill a square; letterboxes the rest on black. */
    static void thumbnail(GuiGraphicsExtractor graphics, Image image, int x, int y, int size) {
        double ratio = (double)Math.max(image.width, image.height) / Math.min(image.width, image.height);
        graphics.fill(x, y, x + size, y + size, 0xFF000000);
        if (ratio > 1.25) { draw(graphics, image, x, y, size, size); return; }
        Draw.blit(graphics, image.texture, x, y, size, size, 0, 0, image.width, image.height, image.width, image.height, -1);
    }

    /** Why an image isn't shown: its own reason, or the plugin's, or BB's, which say what failed. */
    private static String reason(Throwable failure) {
        if (!(Errors.cause(failure) instanceof Errors.Told)) com.mojang.logging.LogUtils.getLogger().warn("Could not load a chat image", failure);
        return Errors.reasonOr(failure, "Could not load image.");
    }

    /** Fills the texture's image here, off the render thread, which only uploads it: ABGR, from Java's ARGB. */
    private static NativeImage filled(int width, int height, int[] argb) {
        try {
            var image = new NativeImage(width, height, false);
            try {
                for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                    int color = argb[y * width + x];
                    image.setPixelABGR(x, y, color & 0xFF00FF00 | (color >>> 16 & 255) | (color & 255) << 16);
                }
                return image;
            } catch (Throwable error) { image.close(); throw error; }
        } catch (Exception error) {
            // Out of memory, say.
            com.mojang.logging.LogUtils.getLogger().warn("Could not upload a chat image", error);
            return null;
        }
    }

    private static Pixels decode(JsonObject result) {
        try {
            String encoded = AgentModels.text(result, "base64");
            if (encoded.length() > 7 * 1024 * 1024) throw new Errors.Told("Image too large (5 MB max).");
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (bytes.length == 0) throw new Errors.Told("Image is empty.");
            if (bytes.length > 5 * 1024 * 1024) throw new Errors.Told("Image too large (5 MB max).");
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                boolean webp = bytes.length > 12 && bytes[0]=='R' && bytes[1]=='I' && bytes[8]=='W' && bytes[9]=='E';
                javax.imageio.ImageReader reader;
                if (webp) reader = new com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi().createReaderInstance();
                else {
                    var readers = ImageIO.getImageReaders(input);
                    if (!readers.hasNext()) throw new Errors.Told("Unsupported image format.");
                    reader = readers.next();
                }
                try {
                    if(!java.util.Set.of("png","jpeg","jpg","gif","webp").contains(reader.getFormatName().toLowerCase(java.util.Locale.ROOT)))
                        throw new Errors.Told("Unsupported image format.");
                    reader.setInput(input, true, true);
                    int width = reader.getWidth(0), height = reader.getHeight(0);
                    if (width < 1 || height < 1 || width > 4096 || height > 4096 || (long)width * height > 4_000_000)
                        throw new Errors.Told("Image too large to show.");
                    var buffered = reader.read(0); // Animated images display their first frame.
                    int[] pixels = buffered.getRGB(0,0,width,height,null,0,width);
                    buffered.flush();
                    int density = result.has("density") ? result.get("density").getAsInt() : 1;
                    return new Pixels(filled(width,height,pixels),density);
                } finally { reader.dispose(); }
            }
        } catch (Errors.Told refused) { throw new java.util.concurrent.CompletionException(refused); }
        catch (Exception failure) {
            com.mojang.logging.LogUtils.getLogger().warn("Could not decode a chat image", failure);
            throw new java.util.concurrent.CompletionException(new Errors.Told("Unsupported image format."));
        }
    }
}
