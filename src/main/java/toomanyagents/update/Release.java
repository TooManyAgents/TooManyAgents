package toomanyagents.update;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Path;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipFile;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.VersionRange;
import toomanyagents.Components;
import toomanyagents.Downloads;
import toomanyagents.TooManyAgents;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A signed description of a release. Only a version and a build target go into a download URL. */
record Release(String version, String target, String notes, String size, long bytes, String sha256, String minecraft, String neoForge) {
    private static final String KEY = "too_many_agents/update-key.txt";

    String filename() { return "too-many-agents-" + version + "+" + target + ".jar"; }
    URI url() { return TooManyAgents.github("releases/download/v" + version + "/" + filename()); }

    /** Return null when there is no newer release. Never take an installation path or key from the network. */
    static Release check(String current, String target, String game, String loader, Path home) throws Exception {
        var url = TooManyAgents.github("releases/latest/download/signed-update.json");
        var connection = (HttpURLConnection) url.toURL().openConnection();
        connection.setConnectTimeout(8_000);
        connection.setReadTimeout(12_000);
        connection.setRequestProperty("User-Agent", "Too Many Agents");
        JsonObject feed;
        try (var input = connection.getInputStream()) {
            byte[] data = input.readNBytes(65537);
            if (data.length > 65536) throw new IOException("Unexpected update file size.");
            feed = verify(data);
        } finally { connection.disconnect(); }
        String version = feed.get("version").getAsString();
        if (feed.get("format").getAsInt() != 1 || !version.matches("\\d+\\.\\d+\\.\\d+")) throw new IOException("Unknown update format.");
        if (Components.compare(version, current) <= 0) return null;
        var file = feed.getAsJsonObject("targets").getAsJsonObject(target);
        if (file == null || !range(file, "minecraft").containsVersion(new DefaultArtifactVersion(game)))
            throw new Incompatible("This update isn't available for Minecraft " + game + ".", false);
        var range = range(file, "neoforge");
        if (!range.containsVersion(new DefaultArtifactVersion(loader))) {
            var minimum = range.getRestrictions().getFirst().getLowerBound();
            String reason = minimum != null && range.containsVersion(minimum) && minimum.compareTo(new DefaultArtifactVersion(loader)) > 0
                ? "This update needs NeoForge " + minimum + " or later."
                : "Too Many Agents " + version + " doesn't support NeoForge " + loader + ".";
            throw new Incompatible(reason, true);
        }
        long bytes = file.get("bytes").getAsLong();
        String digest = file.get("sha256").getAsString();
        if (bytes <= 0 || bytes > 256L << 20 || !digest.matches("[0-9a-f]{64}")) throw new IOException("Invalid JAR metadata.");
        return new Release(version, target, feed.get("notes").getAsString(), size(bytes, feed.getAsJsonObject("pins"), home),
            bytes, digest, file.get("minecraft").getAsString(), file.get("neoforge").getAsString());
    }

    static final class Incompatible extends IOException {
        final boolean updateLoader;
        Incompatible(String message, boolean updateLoader) {
            super(message);
            this.updateLoader = updateLoader;
        }
    }

    private static VersionRange range(JsonObject file, String name) throws Exception {
        return VersionRange.createFromVersionSpec(file.get(name).getAsString());
    }

    static boolean signedBuild() { return Release.class.getResource("/" + KEY) != null; }

    private static byte[] publicKey() throws IOException {
        try (var key = Release.class.getResourceAsStream("/" + KEY)) {
            if (key == null) throw new IOException("No update key in this build.");
            return Base64.getDecoder().decode(new String(key.readAllBytes(), UTF_8).strip());
        }
    }

    private static JsonObject verify(byte[] data) throws Exception {
        var envelope = JsonParser.parseString(new String(data, UTF_8)).getAsJsonObject();
        String payload = envelope.get("payload").getAsString();
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(publicKey())));
        verifier.update(payload.getBytes(UTF_8));
        if (!verifier.verify(Base64.getDecoder().decode(envelope.get("signature").getAsString())))
            throw new SignatureException("Unknown update signature.");
        return JsonParser.parseString(payload).getAsJsonObject();
    }

    /** The JAR downloads now. Already approved components download after restart, with npm using its local cache. */
    private static String size(long bytes, JsonObject pins, Path home) {
        String size = Math.round(bytes / 1e6) + " MB";
        if (changes(home, Downloads.Part.AGENTS, pins.get("agents").getAsString())) size += " + agent runtime";
        if (changes(home, Downloads.Part.BROWSER, pins.get("browser").getAsString())) {
            var sizes = pins.getAsJsonObject("browserBytes");
            try {
                String platform = me.friwi.jcefmaven.EnumPlatform.getCurrentPlatform().getIdentifier();
                if (sizes.has(platform)) size += " + " + Math.round(sizes.get(platform).getAsLong() / 1e6) + " MB browser";
            } catch (me.friwi.jcefmaven.UnsupportedPlatformException ignored) { /* No browser for this computer. */ }
        }
        return size;
    }

    private static boolean changes(Path home, Downloads.Part part, String pins) {
        var recorded = Components.recorded(home, part);
        return Downloads.agreed(home, part) && (recorded == null || !recorded.pins().equals(pins));
    }

    /** Check the actual loader metadata as well as the signed digest before arranging a swap. */
    void validate(Path path) throws IOException {
        try (var jar = new ZipFile(path.toFile());
             var input = jar.getInputStream(jar.getEntry("META-INF/neoforge.mods.toml"))) {
            Config metadata = new TomlParser().parse(new InputStreamReader(input, UTF_8));
            List<Config> mods = metadata.get("mods");
            List<Config> dependencies = metadata.get("dependencies.too_many_agents");
            if (mods.size() != 1 || !"too_many_agents".equals(mods.getFirst().get("modId"))
                || !version.equals(mods.getFirst().get("version"))
                || !target.equals(metadata.get("modproperties.too_many_agents.minecraft"))
                || !matches(dependencies, "minecraft", minecraft) || !matches(dependencies, "neoforge", neoForge)
                || jar.getEntry(KEY) == null || jar.getEntry("too_many_agents/bb-plugin.zip") == null)
                throw new IOException("Wrong mod or game version in the downloaded JAR.");
        }
    }

    private static boolean matches(List<Config> dependencies, String id, String range) {
        return dependencies.stream().anyMatch(row -> id.equals(row.get("modId")) && range.equals(row.get("versionRange")));
    }
}
