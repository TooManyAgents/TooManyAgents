package toomanyagents.screens;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import toomanyagents.LocalState;
import toomanyagents.stations.StationIndex;

/** Where the player can show an agent's visualization, among their own screens, and showing it there. Client thread. */
public final class ScreenChoices {
    /** A screen to offer: what it shows now, whether it is the agent's (by station or by having opened it), and how far it is. */
    public record Choice(String id, String name, String showing, boolean station, boolean opened, Integer distance) {}

    private static final Logger LOG = LogUtils.getLogger();
    private static final Path SAVED = LocalState.root().resolve("visualizations");

    private ScreenChoices() {}

    private record Row(ScreenIndex.Entry entry, boolean station, boolean opened, Double distance) {}

    /**
     * The player's own screens near enough to be loaded, which they could see: the agent's station screens first, then
     * those it opened, then nearest.
     */
    public static CompletableFuture<List<Choice>> list(String agentId, String threadId, int limit) {
        var mc = Minecraft.getInstance();
        var server = mc.getSingleplayerServer();
        if (mc.player == null || mc.level == null) return CompletableFuture.completedFuture(List.of());
        var playerId = mc.player.getUUID();
        CompletableFuture<List<Row>> rows;
        if (server == null) {
            // A guest's own, with their pages here.
            var player = mc.player;
            var found = new ArrayList<Row>();
            for (var entry : GuestScreens.records().values()) {
                String agent = GuestScreens.agent(entry.screen().id());
                found.add(new Row(entry, !agentId.isBlank() && agent.equals(agentId), !threadId.isBlank() && threadId.equals(entry.screen().openedBy()),
                    distance(player, entry)));
            }
            rows = CompletableFuture.completedFuture(found);
        } else rows = server.submit(() -> {
            var stations = StationIndex.get(server);
            var player = server.getPlayerList().getPlayer(playerId);
            var found = new ArrayList<Row>();
            for (var entry : ScreenIndex.get(server).entries()) {
                if (!ScreenIndex.hosts(server, entry)) continue;
                var linked = ScreenTools.linked(server, stations, entry);
                found.add(new Row(entry, linked != null && !agentId.isBlank() && linked.station().agentId().equals(agentId),
                    !threadId.isBlank() && threadId.equals(entry.screen().openedBy()), distance(player, entry)));
            }
            return found;
        });
        return rows.thenApplyAsync(found -> found.stream()
            .sorted(Comparator.<Row>comparingInt(row -> row.station ? 0 : row.opened ? 1 : 2)
                .thenComparingDouble(row -> row.distance == null ? Double.MAX_VALUE : row.distance)
                .thenComparing(row -> row.entry.screen().name(), String.CASE_INSENSITIVE_ORDER))
            .filter(row -> loaded(row.entry) != null).limit(limit).map(row -> new Choice(row.entry.screen().id(), row.entry.screen().name(),
                showing(row.entry), row.station, row.opened, row.distance == null ? null : (int) Math.round(row.distance))).toList(), mc);
    }

    private static Double distance(net.minecraft.world.entity.player.Player player, ScreenIndex.Entry entry) {
        return player != null && player.level().dimension().identifier().toString().equals(entry.dimension())
            ? player.position().distanceTo(ScreenTools.panel(entry).getCenter()) : null;
    }

    /** The screen as this client has it loaded, or null when it is too far away to see. */
    private static ScreenEntity loaded(ScreenIndex.Entry entry) {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        for (var entity : level.entitiesForRendering())
            if (entity instanceof ScreenEntity screen && screen.getUUID().equals(entry.entity()) && !screen.isRemoved()) return screen;
        return null;
    }

    /** A short description of a screen's page: its title when known, otherwise from its address. */
    private static String showing(ScreenIndex.Entry entry) {
        String url = entry.screen().url();
        if (url.isBlank()) return "Blank";
        var view = ScreenViews.existing(entry.entity());
        if (view != null && url.equals(view.url) && !view.title.isBlank()) return view.title;
        if (HtmlPages.location(url) || FilePages.location(url)) {
            // An address this computer can't hold as a path still gets a label.
            try {
                var name = FilePages.path(url).getFileName();
                return name == null ? "Files" : name.toString();
            } catch (IllegalArgumentException unusable) { return "Files"; }
        }
        if (TerminalPages.location(url)) return "Terminal";
        try { var host = URI.create(url).getHost(); return host == null ? url : host; }
        catch (IllegalArgumentException invalid) { return url; }
    }

    /** Saves a visualization written in a reply, each in a folder of its own, named by its content. */
    public static Path save(String html) throws IOException {
        String digest;
        try {
            digest = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(html.getBytes(StandardCharsets.UTF_8))).substring(0, 32);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        var file = SAVED.resolve(digest).resolve("index.html");
        if (!Files.exists(file)) {
            Files.createDirectories(file.getParent());
            var temporary = Files.createTempFile(file.getParent(), "index", ".tmp");
            Files.writeString(temporary, html, StandardCharsets.UTF_8);
            Files.move(temporary, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } else Files.setLastModifiedTime(file, FileTime.from(Instant.now()));
        CompletableFuture.runAsync(ScreenChoices::prune);
        return file;
    }

    /** Removes visualizations unused for a month that no screen shows in any world. A reply can always save its own again. */
    private static void prune() {
        LocalState.flush();
        var cutoff = Instant.now().minus(Duration.ofDays(30));
        try (var folders = Files.list(SAVED)) {
            var screens = new StringBuilder();
            // Your screens in every world, hosted or joined.
            var worlds = LocalState.root().resolve("worlds");
            if (Files.isDirectory(worlds)) try (var each = Files.list(worlds)) {
                for (var world : each.toList()) {
                    var file = world.resolve("screens.json");
                    if (Files.isRegularFile(file)) screens.append(Files.readString(file));
                }
            }
            for (var folder : folders.toList()) {
                var file = folder.resolve("index.html");
                if (!Files.isRegularFile(file) || Files.getLastModifiedTime(file).toInstant().isAfter(cutoff)
                    || screens.indexOf(folder.getFileName().toString()) >= 0) continue;
                Files.delete(file);
                Files.deleteIfExists(folder);
            }
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Could not remove old visualizations", failure);
        }
    }

    /** The player's own choice: shows the file as a page on that screen of theirs, like typing its address there. */
    public static CompletableFuture<Void> show(String screenId, Path file) { return open(screenId, HtmlPages.url(file)); }

    /**
     * The player's own choice: opens a web address or a files location on that screen of theirs, like typing it there.
     * Completes once a files location is shown; a web page goes on loading after.
     */
    public static CompletableFuture<Void> open(String screenId, String address) {
        var mc = Minecraft.getInstance();
        return CompletableFuture.supplyAsync(() -> {
            var entry = ScreenViews.records().get(java.util.UUID.fromString(screenId));
            if (entry == null) throw new IllegalStateException("That screen is gone.");
            var screen = loaded(entry);
            if (screen == null) throw new IllegalStateException("That screen is too far away.");
            if (!ScreenViews.owned(screen)) throw new IllegalStateException("That screen is another player's.");
            var view = ScreenViews.view(screen);
            if (FilePages.location(address) || HtmlPages.location(address)) {
                try { return view.showPage(address); }
                catch (ScreenTools.ScreenError error) { throw new IllegalStateException(error.getMessage()); }
            }
            view.navigate(address);
            return CompletableFuture.<Void>completedFuture(null);
        }, mc).thenCompose(shown -> shown);
    }

    /** A file's files location, on machine when it isn't this computer, at line when it's above 0. */
    public static String fileAddress(String path, String machine, int line) {
        return RemoteFiles.address(machine, path) + (line > 0 ? "#L" + line : "");
    }
}
