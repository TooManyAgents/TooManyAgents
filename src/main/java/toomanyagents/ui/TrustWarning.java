package toomanyagents.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.Layout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.WarningScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import toomanyagents.LocalState;

/** Shown once for each host of a world a player joins, before their agents are brought into it: vanilla's own warning screen. */
public final class TrustWarning extends WarningScreen {
    private static final Component TITLE = Component.literal("Play only with people you trust").withStyle(ChatFormatting.BOLD);
    private static final Component MESSAGE = Component.literal(
        "Your agents have access to your computer, and other players here may be able to interact with them.\n\n"
        + "Only bring them into worlds and servers you trust.");

    // A test client's next join is taken as accepted, so scripted joins don't stop here.
    public static volatile boolean acceptNext;
    // The warning still waiting for an answer. Render thread.
    private static TrustWarning pending;

    private final String world, secret;
    private final Runnable proceed;
    // The connection it was asked on; a later one asks again.
    private final ClientPacketListener connection;

    private TrustWarning(String world, String secret, Runnable proceed, ClientPacketListener connection) {
        super(TITLE, MESSAGE, TITLE.copy().append("\n").append(MESSAGE));
        this.world = world;
        this.secret = secret;
        this.proceed = proceed;
        this.connection = connection;
    }

    /**
     * Runs proceed once this player has accepted the warning for this host of the world: now, or when they choose Proceed.
     * A host is known by its proof (WorldServer.hello), so another host claiming the same world's id is asked about again.
     * Any thread.
     */
    public static void ask(String world, String secret, Runnable proceed) {
        if (accepted(world, secret)) { proceed.run(); return; }
        if (acceptNext) { accept(world, secret); proceed.run(); return; }
        var client = Minecraft.getInstance();
        // Decided on the render thread, so a task dropped by a disconnect leaves nothing behind.
        client.execute(() -> {
            var connection = client.getConnection();
            if (connection == null) return;
            if (pending == null || pending.connection != connection) pending = new TrustWarning(world, secret, proceed, connection);
            if (client.gui.screen() != pending) client.gui.setScreen(pending);
        });
    }

    /**
     * Render thread, each tick while joined to another player's world: a warning replaced by another screen, such as the
     * death screen, shows again once that closes. One asked on an earlier connection is dropped.
     */
    public static void showAgain() {
        if (pending == null) return;
        var client = Minecraft.getInstance();
        if (pending.connection != client.getConnection()) pending = null;
        else if (client.gui.screen() == null) client.gui.setScreen(pending);
    }

    /** A warning that failed and was closed is not shown again, and the host stays unaccepted. */
    static void failed(net.minecraft.client.gui.screens.Screen screen) { if (screen == pending) pending = null; }

    // The hosts accepted for a world, one hash of each proof per line, kept with this player's records for it.
    private static Path acceptedHosts(String world) { return LocalState.world(world).resolve("trusted-hosts"); }

    private static String hash(String secret) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static boolean accepted(String world, String secret) {
        try {
            var file = acceptedHosts(world);
            return Files.exists(file) && Files.readAllLines(file).contains(hash(secret));
        } catch (IOException | IllegalArgumentException unknown) { return false; }
    }

    private static void accept(String world, String secret) {
        acceptNext = false;
        try {
            Files.createDirectories(acceptedHosts(world).getParent());
            Files.writeString(acceptedHosts(world), hash(secret) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | IllegalArgumentException failed) { /* Asked again next time. */ }
    }

    @Override protected Layout addFooterButtons() {
        var buttons = LinearLayout.horizontal().spacing(8);
        buttons.addChild(Button.builder(CommonComponents.GUI_PROCEED, button -> {
            pending = null;
            accept(world, secret);
            minecraft.gui.setScreen(null);
            proceed.run();
        }).build());
        buttons.addChild(Button.builder(CommonComponents.GUI_DISCONNECT, button -> {
            pending = null;
            //? if >=26.3 {
            if (minecraft.level != null) minecraft.level.disconnect(net.minecraft.client.multiplayer.ClientLevel.DEFAULT_QUIT_MESSAGE);
            minecraft.disconnectWithProgressScreen();
            //?} else {
            /*if (minecraft.level != null) minecraft.level.disconnect();
            minecraft.disconnect();
            *///?}
            minecraft.gui.setScreen(new JoinMultiplayerScreen(new TitleScreen()));
        }).build());
        return buttons;
    }

    @Override public boolean shouldCloseOnEsc() { return false; }

    @Override public boolean isPauseScreen() { return false; }
}
