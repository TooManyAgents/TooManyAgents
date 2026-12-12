package toomanyagents.ui;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import toomanyagents.BbSetup;
import toomanyagents.screens.Screens;
import toomanyagents.stations.Stations;

/** Consent, progress and recovery for one download. Leaving this screen never interrupts an installation. */
public final class DownloadPrompt extends Screen {
    private enum State { ASK, WORKING, FAILED, UPDATE_MOD, READY }

    private final Screen back;
    private final boolean browser;
    private final Runnable download;
    private final ItemStack icon;
    private final String size;
    private State state;
    private String message;
    private Component narration;
    private int percent = -1;
    private int x, y, w, h;
    private List<FormattedCharSequence> lines, note;

    private DownloadPrompt(Screen back, boolean browser, int mb, Runnable download) {
        super(Component.literal(browser ? "Browser for screens" : "Agent runtime").withStyle(ChatFormatting.BOLD));
        this.back = back;
        this.browser = browser;
        this.download = download;
        icon = new ItemStack(browser ? Screens.ITEM.get() : Stations.STATION_ITEM.get());
        size = "About " + mb + " MB";
    }

    static void agents(Screen back) {
        Minecraft.getInstance().gui.setScreen(new DownloadPrompt(back, false, BbSetup.DOWNLOAD_MB, BbSetup.get()::agree));
    }

    public static void browser(Screen back, int megabytes, Runnable yes) {
        Minecraft.getInstance().gui.setScreen(new DownloadPrompt(back, true, megabytes, yes));
    }

    /** A request from a block or key in the world, without the agent workspace open. */
    static void fromWorld() {
        if (!BbSetup.get().view().ready() && Minecraft.getInstance().player != null) agents(null);
    }

    private void refresh() {
        if (browser) {
            var view = Screens.browser();
            state = switch (view.phase()) {
                case NOT_DOWNLOADED, UPDATE -> State.ASK;
                case UPDATE_MOD -> State.UPDATE_MOD;
                case DOWNLOADED, RUNNING -> State.READY;
                case START_FAILED, DOWNLOAD_FAILED -> State.FAILED;
                default -> State.WORKING;
            };
            message = view.phase() == Screens.BrowserPhase.START_FAILED
                ? "Chromium couldn't start. See browser.log for details." : view.state();
            percent = view.percent();
        } else {
            var view = BbSetup.get().view();
            state = view.ready() ? State.READY : view.busy() ? State.WORKING : switch (view.action()) {
                case DOWNLOAD -> State.ASK;
                case UPDATE_MOD -> State.UPDATE_MOD;
                default -> State.FAILED;
            };
            message = view.message();
            percent = view.percent();
        }
    }

    @Override public void tick() {
        var previous = state;
        String last = message;
        refresh();
        if (previous != state || state == State.FAILED && !message.equals(last)) rebuildWidgets();
    }

    @Override protected void init() {
        refresh();
        w = Math.min(288, width - 16);
        x = (width - w) / 2;
        String body = switch (state) {
            case ASK -> browser ? "The mod downloads Chromium from Maven Central to show web pages on your screens."
                : "To run agents, the mod installs its own copies of Node.js from nodejs.org and BB from npm.";
            case FAILED, UPDATE_MOD -> message;
            case READY -> browser ? "Chromium is ready to show pages on your screens." : "BB is connected. You can start using agents now.";
            case WORKING -> "";
        };
        String hint = switch (state) {
            case ASK -> "Allow this download and future updates? Only versions required by the mod will install at startup.";
            case WORKING -> progressHint();
            default -> "";
        };
        narration = title.copy().append(". ").append(state == State.ASK ? size + ". " : "")
            .append(state == State.WORKING ? message : body).append(" ").append(hint);
        lines = wrap(body);
        note = wrap(hint);
        h = 68 + (state == State.WORKING ? 32 : lines.size() * 12) + (note.isEmpty() ? 0 : 7 + note.size() * 12);
        y = (height - h) / 2;
        String action = switch (state) {
            case ASK -> "Download";
            case FAILED -> browser && Screens.browser().phase() == Screens.BrowserPhase.START_FAILED ? null
                : !browser && BbSetup.get().view().action() == BbSetup.Action.REPLACE ? "Mod settings" : "Try again";
            case READY -> back instanceof AgentWorkspaceScreen ? "Open agents" : null;
            case WORKING, UPDATE_MOD -> null;
        };
        String close = state == State.ASK ? "Not now" : back instanceof TooManyAgentsSettingsScreen ? "Back"
            : state == State.WORKING || state == State.UPDATE_MOD ? "Keep playing" : "Done";
        int half = (w - 28) / 2;
        button(close, action == null ? (width - half) / 2 : x + 10, half, this::onClose);
        if (action != null) button(action, x + w - 10 - half, half, this::proceed);
    }

    private String progressHint() {
        var key = InventoryAgents.workspaceKey();
        if (!browser && !(back instanceof TooManyAgentsSettingsScreen) && key != null && !key.isUnbound())
            return "Press " + key.getTranslatedKeyMessage().getString() + " in game to check progress.";
        return "Setup will continue in the background.";
    }

    @Override public Component getNarrationMessage() { return narration == null ? title : narration; }

    private List<FormattedCharSequence> wrap(String text) {
        return text.isEmpty() ? List.of() : font.split(Component.literal(text), w - 24);
    }

    private void button(String label, int left, int width, Runnable action) {
        addRenderableWidget(Button.builder(Component.literal(label), button -> action.run())
            .bounds(left, y + h - 30, width, 20).build());
    }

    private void proceed() {
        if (state == State.READY) minecraft.gui.setScreen(back);
        else if (state == State.ASK || browser) download.run();
        else if (BbSetup.get().view().action() == BbSetup.Action.REPLACE)
            minecraft.gui.setScreen(TooManyAgentsSettingsScreen.open(back));
        else BbSetup.get().retry();
    }

    @Override public void onClose() {
        minecraft.gui.setScreen(back instanceof AgentWorkspaceScreen ? null : back);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void extractBackground(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
        super.extractBackground(g/*? if <26.4 {*//*, mouseX, mouseY, delta*//*?}*/);
        Panel.frame(g, x, y, w, h);
        Panel.slot(g, x + 11, y + 10);
        g.item(icon, x + 11, y + 10);
        g.text(font, title, x + 34, y + 14, Panel.INK, false);
        String tag = switch (state) {
            case ASK -> size;
            case WORKING -> percent >= 0 ? percent + "%" : "";
            case READY -> "Ready";
            case UPDATE_MOD -> "Update required";
            case FAILED -> "Setup failed";
        };
        int color = switch (state) {
            case FAILED -> 0xFF8E2525;
            case UPDATE_MOD -> 0xFF754000;
            case READY -> 0xFF285321;
            default -> 0xFF535353;
        };
        g.text(font, tag, x + w - 11 - font.width(tag), y + 14, color, false);
        int top = y + 32;
        if (state == State.WORKING) {
            var text = message;
            if (percent >= 0) text = text.replace(" " + percent + "%", "");
            g.text(font, font.plainSubstrByWidth(text, w - 24), x + 12, top + 3, Panel.INK, false);
            bar(g, x + 11, top + 18, w - 22);
            top += 32;
        }
        for (var line : lines) { g.text(font, line, x + 12, top, Panel.INK, false); top += 12; }
        for (var line : note) { g.text(font, line, x + 12, top + 7, Panel.INK, false); top += 12; }
    }

    /** A recessed meter, with a travelling light for steps whose length we don't know. */
    private void bar(GuiGraphicsExtractor g, int x, int y, int width) {
        Panel.recess(g, x, y, x + width, y + 8);
        int length = width - 2;
        g.fill(x + 1, y + 1, x + 1 + length, y + 7, 0xFF353535);
        int from = 0, to = length * percent / 100;
        if (percent < 0) {
            int range = length - 36;
            from = Math.abs(Math.floorMod(System.nanoTime() / 5_000_000, range * 2) - range);
            to = from + 36;
        }
        if (to <= from) return;
        int left = x + 1 + from, right = x + 1 + to;
        g.fill(left, y + 1, right, y + 7, 0xFF447828);
        g.fill(left, y + 1, right, y + 5, 0xFF89C844);
        g.fill(left, y + 1, right, y + 2, 0xFFC1ED76);
    }
}
