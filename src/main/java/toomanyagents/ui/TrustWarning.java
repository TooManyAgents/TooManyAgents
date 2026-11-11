package toomanyagents.ui;

import java.io.IOException;
import java.nio.file.Files;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.Layout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.WarningScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import toomanyagents.LocalState;

/** Shown once per world a player joins, before their agents are brought into it: vanilla's own warning screen. */
public final class TrustWarning extends WarningScreen {
    private static final Component TITLE = Component.literal("Play only with people you trust").withStyle(ChatFormatting.BOLD);
    private static final Component MESSAGE = Component.literal(
        "Your agents have access to your computer, and other players here may be able to interact with them.\n\n"
        + "Only bring them into worlds and servers you trust.");

    // A test client's next join is taken as accepted, so scripted joins don't stop here.
    public static volatile boolean acceptNext;
    private static volatile boolean asking;

    private final String world, secret;
    private final Runnable proceed;
    private boolean decided;

    private TrustWarning(String world, String secret, Runnable proceed) {
        super(TITLE, MESSAGE, TITLE.copy().append("\n").append(MESSAGE));
        this.world = world;
        this.secret = secret;
        this.proceed = proceed;
    }

    /** Runs proceed once this player has accepted the warning for this host's world: now, or when they choose Proceed. Any thread. */
    public static void ask(String world, String secret, Runnable proceed) {
        if (accepted(world, secret)) { proceed.run(); return; }
        if (acceptNext) { accept(world, secret); proceed.run(); return; }
        if (asking) return;
        asking = true;
        var client = Minecraft.getInstance();
        client.execute(() -> client.setScreen(new TrustWarning(world, secret, proceed)));
    }

    private static boolean accepted(String world, String secret) {
        try { return Files.exists(LocalState.joined(world, secret).resolve("trusted")); }
        catch (IOException | IllegalArgumentException unknown) { return false; }
    }

    private static void accept(String world, String secret) {
        acceptNext = false;
        try { Files.writeString(LocalState.joined(world, secret).resolve("trusted"), ""); }
        catch (IOException | IllegalArgumentException failed) { /* Asked again next time. */ }
    }

    @Override protected Layout addFooterButtons() {
        var buttons = LinearLayout.horizontal().spacing(8);
        buttons.addChild(Button.builder(CommonComponents.GUI_PROCEED, button -> {
            decided = true;
            accept(world, secret);
            minecraft.setScreen(null);
            proceed.run();
        }).build());
        buttons.addChild(Button.builder(CommonComponents.GUI_DISCONNECT, button -> {
            decided = true;
            if (minecraft.level != null) minecraft.level.disconnect();
            minecraft.disconnect();
            minecraft.setScreen(new JoinMultiplayerScreen(new TitleScreen()));
        }).build());
        return buttons;
    }

    @Override public boolean shouldCloseOnEsc() { return false; }

    @Override public boolean isPauseScreen() { return false; }

    // Closed some other way, as by the connection ending: asked again on the next join.
    @Override public void removed() {
        asking = false;
        super.removed();
    }
}
