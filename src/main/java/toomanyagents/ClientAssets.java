package toomanyagents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import net.minecraft.SharedConstants;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.slf4j.Logger;
import toomanyagents.screens.ScreenStream;

/**
 * Minecraft's own textures and models for the camera on a dedicated server, which ships without them. As BlueMap does,
 * the server downloads Minecraft's client from Mojang only once its operator turns that on, and reads the assets
 * straight from the file.
 */
final class ClientAssets {
    private static final Logger LOG = LogUtils.getLogger();
    static final String FILE = "too_many_agents-server.toml", SETTING = "downloadMinecraftClient";
    static final String OFF = "The camera is off on this server. Its operator can turn it on in config/" + FILE + ": " + SETTING + ".";
    private static final String MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest.json";
    private static final ModConfigSpec.BooleanValue DOWNLOAD;
    private static final ModConfigSpec.EnumValue<ScreenStream.Level> RELAY;
    private static final ModConfigSpec SPEC;
    static {
        var builder = new ModConfigSpec.Builder();
        DOWNLOAD = builder.comment(
                "Agents' camera images need Minecraft's own textures and models, which a server doesn't have. The camera is off unless this is true.",
                "Setting this to true means you, this server's operator, accept Minecraft's EULA (https://aka.ms/MinecraftEULA),",
                "own a Minecraft licence, and agree that Too Many Agents downloads the Minecraft client file for this game",
                "version from Mojang's servers into too-many-agents/ in the server's folder. That file must not be redistributed.")
            .define(SETTING, false);
        // The server's settings file holds this one too, though it isn't about the camera.
        RELAY = builder.comment(
                "The most a player's screen shared live, its page's picture and sound streamed to the players near it, may send",
                "through this server: OFF, or LOW, NORMAL or HIGH, about 80, 160 or 480 KB a second for each shared screen and",
                "each player watching it. Screens shared as a link don't pass through: each player's own game loads the page.")
            .defineEnum("relayLiveScreens", ScreenStream.Level.OFF);
        SPEC = builder.build();
    }
    private static FileSystem jar;

    private ClientAssets() {}

    static void register(ModContainer container) { container.registerConfig(ModConfig.Type./*? if >=26.3 {*/LOCAL/*?} else {*//*COMMON*//*?}*/, SPEC, FILE); }

    private static Path file() {
        return FMLPaths.GAMEDIR.get().resolve("too-many-agents/minecraft-client-" + SharedConstants.getCurrentVersion()./*? if >=1.21.6 {*/id/*?} else {*//*getId*//*?}*/() + ".jar");
    }

    static ScreenStream.Level relayLiveScreens() { return RELAY.get(); }

    /** Whether the camera is off: on a dedicated server, until its operator turns the setting on. */
    static boolean off() { return FMLEnvironment.getDist().isDedicatedServer() && !DOWNLOAD.get(); }

    /** The client file's root, downloading it first if needed. Slow: never on a game thread. Fails with OFF when it can't. */
    static synchronized Path root() throws IOException {
        if (jar != null) return jar.getPath("/");
        var file = file();
        if (!Files.isRegularFile(file)) {
            if (!DOWNLOAD.get()) throw new IllegalStateException(OFF);
            download(file);
        }
        jar = FileSystems.newFileSystem(file);
        return jar.getPath("/");
    }

    private static void download(Path file) throws IOException {
        String version = SharedConstants.getCurrentVersion()./*? if >=1.21.6 {*/id/*?} else {*//*getId*//*?}*/();
        LOG.info("Downloading the Minecraft {} client from Mojang for the camera, as {} allows", version, FILE);
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build();
        String details = null;
        for (var row : json(http, MANIFEST).getAsJsonArray("versions"))
            if (row.getAsJsonObject().get("id").getAsString().equals(version)) details = row.getAsJsonObject().get("url").getAsString();
        if (details == null) throw new IOException("Mojang's version list has no " + version + ".");
        if (!details.startsWith("https://piston-meta.mojang.com/")) throw new IOException("Mojang's version list points elsewhere: " + details);
        var client = json(http, details).getAsJsonObject("downloads").getAsJsonObject("client");
        String url = client.get("url").getAsString(), sha1 = client.get("sha1").getAsString();
        if (!url.startsWith("https://")) throw new IOException("The client download isn't over HTTPS: " + url);
        Files.createDirectories(file.getParent());
        var unverified = file.resolveSibling(file.getFileName() + ".unverified");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (InputStream in = send(http, url, HttpResponse.BodyHandlers.ofInputStream(), Duration.ofMinutes(10)).body();
                 var out = Files.newOutputStream(unverified)) {
                byte[] buffer = new byte[1 << 16];
                for (int read; (read = in.read(buffer)) > 0; ) {
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }
            if (!HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(sha1)) throw new IOException("The downloaded client doesn't match Mojang's checksum.");
            Files.move(unverified, file, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } finally {
            Files.deleteIfExists(unverified);
        }
        LOG.info("Downloaded the Minecraft {} client to {}", version, file);
    }

    private static JsonObject json(HttpClient http, String url) throws IOException {
        return JsonParser.parseString(send(http, url, HttpResponse.BodyHandlers.ofString(), Duration.ofSeconds(30)).body()).getAsJsonObject();
    }

    private static <T> HttpResponse<T> send(HttpClient http, String url, HttpResponse.BodyHandler<T> body, Duration timeout) throws IOException {
        try {
            var response = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(timeout).GET().build(), body);
            if (response.statusCode() != 200) throw new IOException(url + " answered " + response.statusCode() + ".");
            return response;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading " + url, interrupted);
        }
    }
}
