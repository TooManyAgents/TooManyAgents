package toomanyagents.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import toomanyagents.TooManyAgents;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * Asks once, after your agents have finished a few turns you asked for, for your support.
 * It sits above the composer of whichever chat is open, the same in every chat, until you answer it.
 */
final class SupportCard {
    private static final int TURNS = 10;
    // How long the chat stays quiet, its agent done and nothing typed, before the card shows.
    private static final long QUIET_MS = 10_000;
    private static final int PAD = 7, BUTTON = 14, CLOSE = 12, ICON = 7;
    private static final String TITLE = "Having fun?",
        BODY = "This is an unfunded passion project, and a great deal of thought and tokens go into making it work well. Should you wish to indulge e-begging, you can give me money.";
    // Shared by every chat, so it's one card for the game rather than one per conversation.
    private static boolean open;
    // Set once BB counts enough of your turns, which only grows.
    private static volatile boolean earned;
    // The count BB is making, so chats don't ask again while it's under way.
    private static CompletableFuture<?> counting = CompletableFuture.completedFuture(null);

    private record Hit(int x0, int y0, int x1, int y1, Runnable action) {}
    private record Choice(String[] icon, String label, int color, Runnable action) {}
    // Each choice's place: x from the row's start, and its row.
    private record Layout(List<FormattedCharSequence> body, int[][] at, int rows, int height) {}
    private final List<Choice> choices = List.of(
        new Choice(AboutPopup.HEART, "Support development on Ko-fi", AboutPopup.HEART_COLOR, this::support),
        new Choice(null, "No, shut up", Composer.MUTED, this::close));
    private final List<Hit> hits = new ArrayList<>();
    private boolean asked;
    private long quietSince;

    /** Opens the card once this chat has stayed quiet a while, if your agents have finished enough of your turns. */
    void tick(AgentUiAccess access, boolean quiet) {
        if (open || TooManyAgentsClientSettings.get().supportAnswered()) return;
        if (!quiet) { quietSince = 0; asked = false; return; }
        long now = System.currentTimeMillis();
        if (quietSince == 0) quietSince = now;
        if (now - quietSince < QUIET_MS) return;
        if (earned) { open = true; return; }
        if (asked || !counting.isDone()) return;
        // Once each quiet spell. A failed count just waits for the next one.
        asked = true;
        counting = access.finishedTurns(TURNS).thenAccept(count -> { if (count >= TURNS) earned = true; });
    }

    /** The room it takes above the composer at this width, nothing while it's closed. */
    int height(Font font, int width) { return open ? layout(font, width).height() : 0; }

    /** Fills x0..x1 from top down by its height. */
    void render(GuiGraphicsExtractor g, Font font, int x0, int x1, int top, int mouseX, int mouseY) {
        hits.clear();
        if (!open) return;
        var layout = layout(font, x1 - x0);
        int y1 = top + layout.height();
        g.fill(x0, top, x1, y1, 0xFF101010);
        Composer.panel(g, x0, top, x1, y1, Composer.EDGE);
        g.text(font, TITLE, x0 + PAD, top + PAD, Composer.WHITE, false);
        for (int i = 0; i < layout.body().size(); i++)
            g.text(font, layout.body().get(i), x0 + PAD, top + PAD + 13 + i * 10, Composer.SOFT, false);
        int closeX = x1 - PAD - 5;
        boolean overClose = Composer.within(mouseX, mouseY, closeX - 3, top + 3, x1 - 3, top + PAD + 10);
        g.text(font, "×", closeX, top + PAD, overClose ? Composer.WHITE : Composer.MUTED, false);
        hits.add(new Hit(closeX - 3, top + 3, x1 - 3, top + PAD + 10, this::close));
        // Along the bottom, the first icon in line with the words above.
        int top0 = y1 - PAD - buttonsHeight(layout.rows());
        for (int i = 0; i < choices.size(); i++)
            button(g, font, x0 + PAD - 5 + layout.at()[i][0], top0 + layout.at()[i][1] * (BUTTON + 2), choices.get(i), mouseX, mouseY);
    }

    /** A click on one of its buttons. */
    boolean click(double mouseX, double mouseY) {
        for (var hit : List.copyOf(hits))
            if (mouseX >= hit.x0() && mouseX < hit.x1() && mouseY >= hit.y0() && mouseY < hit.y1()) { hit.action().run(); return true; }
        return false;
    }

    /** The words wrap to the width, and the choices onto another row where the next one won't fit. */
    private Layout layout(Font font, int width) {
        var body = font.split(Component.literal(BODY), width - 2 * PAD - CLOSE);
        int[][] at = new int[choices.size()][];
        // Their text keeps PAD from both sides; the hover backing reaches past it.
        int room = width - 2 * PAD + 11, x = 0, row = 0;
        for (int i = 0; i < choices.size(); i++) {
            int w = buttonWidth(font, choices.get(i));
            if (x > 0 && x + w > room) { x = 0; row++; }
            at[i] = new int[]{x, row};
            x += w + 4;
        }
        int rows = row + 1;
        return new Layout(body, at, rows, PAD + 13 + body.size() * 10 - 1 + 6 + buttonsHeight(rows) + PAD);
    }

    private static int buttonsHeight(int rows) { return rows * BUTTON + (rows - 1) * 2; }
    private static int buttonWidth(Font font, Choice choice) { return (choice.icon() == null ? 5 : 5 + ICON + 4) + font.width(choice.label()) + 6; }

    /** One choice in its own color, backed only under the mouse. */
    private void button(GuiGraphicsExtractor g, Font font, int x, int y, Choice choice, int mouseX, int mouseY) {
        int right = x + buttonWidth(font, choice), text = choice.icon() == null ? x + 5 : x + 5 + ICON + 4;
        boolean over = Composer.within(mouseX, mouseY, x, y, right, y + BUTTON);
        if (over) g.fill(x, y, right, y + BUTTON, Composer.HOVER);
        if (choice.icon() != null) Draw.pattern(g, choice.icon(), x + 5, y + 3, 1, choice.color());
        g.text(font, choice.label(), text, y + 3, choice.color(), false);
        hits.add(new Hit(x, y, right, y + BUTTON, choice.action()));
    }

    private void support() {
        com.mojang.blaze3d.Blaze3D.openUri(TooManyAgents.SUPPORT);
        close();
    }

    private void close() {
        TooManyAgentsClientSettings.get().answerSupport();
        open = false;
    }
}
