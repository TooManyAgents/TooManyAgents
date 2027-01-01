package toomanyagents.ui;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.layouts.FrameLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.layouts.SpacerElement;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import toomanyagents.BbSetup;
import toomanyagents.screens.Screens;
import toomanyagents.stations.Stations;

/** Consent, progress and recovery for one download. Leaving this screen never interrupts an installation. */
public final class DownloadPrompt extends Screen {
    private enum State { ASK, WORKING, FAILED, UPDATE_MOD, READY }

    /** Keep setup out of the way. A title screen opened during a download can show its details. */
    private static boolean offeredAgents;
    private static Button progress;
    private static Runnable details;

    public static void title(net.neoforged.neoforge.client.event.ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof TitleScreen title)) return;
        // Leave the logo, NeoForge's beta warning and the version footer alone, including at large GUI scales.
        progress = null;
        details = null;
        int bottom = 0;
        for (var child : event.getListenersList())
            if (child instanceof Button button && button.getHeight() >= 20)
                bottom = Math.max(bottom, button.getY() + button.getHeight());
        if (bottom == 0 || bottom + 48 > title.height) return;
        progress = Button.builder(CommonComponents.EMPTY, button -> details.run())
            .bounds((title.width - 200) / 2, bottom + 4, 200, 20).build();
        progress.visible = false;
        event.addListener(progress);
    }

    /** Once per launch, even if the player returns to the menu after skipping setup. */
    public static void tickTitle(TitleScreen title) {
        var agents = BbSetup.get().view();
        if (!offeredAgents && agents.action() == BbSetup.Action.DOWNLOAD) {
            agents(title);
            return;
        }
        if (progress == null) return;
        var browser = Screens.browser();
        String label;
        if (agents.busy() && agents.phase() != BbSetup.Phase.STARTING) {
            label = "Setting up agents" + percent(agents.percent());
            details = () -> DownloadPrompt.agents(title);
        } else if (agents.action() == BbSetup.Action.RETRY) {
            label = "Agent setup failed";
            details = () -> agents(title);
        } else if (switch (browser.phase()) { case DOWNLOADING, UNPACKING, WAITING -> true; default -> false; }) {
            label = "Updating browser" + percent(browser.percent());
            details = () -> toomanyagents.screens.ScreenViews.downloadBrowser(title);
        } else {
            progress.visible = false;
            return;
        }
        progress.visible = true;
        if (!label.equals(progress.getMessage().getString())) progress.setMessage(Component.literal(label));
    }

    private static String percent(int value) { return value < 0 ? "…" : " " + value + "%"; }

    private final Screen back;
    private final boolean browser;
    private final Runnable download;
    private ItemStack icon;
    private final String size;
    private State state;
    private String message;
    private Component narration;
    private int percent = -1;
    private LinearLayout menu;
    private MultiLineTextWidget step;
    private SpacerElement meter;
    private int x, y, w, h;
    private List<FormattedCharSequence> lines, note;

    private DownloadPrompt(Screen back, boolean browser, int mb, Runnable download) {
        super(Component.literal(browser ? "Browser for screens" : "Agent runtime").withStyle(ChatFormatting.BOLD));
        this.back = back;
        this.browser = browser;
        this.download = download;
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
        else if (step != null && !message.equals(last)) {
            step.setMessage(Component.literal(message));
            arrangeMenu();
        }
    }

    @Override protected void init() {
        refresh();
        if (!browser && state == State.ASK) offeredAgents = true;
        String body = switch (state) {
            case ASK -> browser ? "The mod downloads Chromium from Maven Central to show web pages on your screens."
                : "To run agents, the mod installs its own copies of Node.js from nodejs.org and BB from npm.";
            case FAILED, UPDATE_MOD -> message;
            case READY -> browser ? "Chromium is ready to show pages on your screens." : readyText();
            case WORKING -> "";
        };
        String action = switch (state) {
            case ASK -> "Install";
            case FAILED -> browser && Screens.browser().phase() == Screens.BrowserPhase.START_FAILED ? null : "Try again";
            case UPDATE_MOD -> "Update…";
            case READY -> back instanceof AgentWorkspaceScreen ? "Open agents" : null;
            case WORKING -> null;
        };
        if (minecraft.level == null) {
            initMenu(body, action);
            return;
        }
        // Item components aren't bound at the title screen.
        icon = new ItemStack(browser ? Screens.ITEM.get() : Stations.STATION_ITEM.get());
        w = Math.min(288, width - 16);
        x = (width - w) / 2;
        String hint = state == State.WORKING ? progressHint() : "";
        narration = title.copy().append(". ").append(state == State.ASK ? size + ". " : "")
            .append(state == State.WORKING ? message : body).append(" ").append(hint);
        lines = wrap(body);
        note = wrap(hint);
        h = 68 + (state == State.WORKING ? 32 : lines.size() * 12) + (note.isEmpty() ? 0 : 7 + note.size() * 12);
        y = (height - h) / 2;
        String close = state == State.ASK ? "Not now" : back instanceof TooManyAgentsSettingsScreen ? "Back"
            : state == State.WORKING || state == State.UPDATE_MOD ? "Keep playing" : "Done";
        int half = (w - 28) / 2;
        if (action != null) button(action, x + 10, half, this::proceed);
        button(close, action == null ? (width - half) / 2 : x + w - 10 - half, half, this::onClose);
    }

    /** Use the same vanilla menu layout as the mod update. In a world keep the compact item panel. */
    private void initMenu(String body, String action) {
        menu = LinearLayout.vertical().spacing(8);
        menu.defaultCellSetting().alignHorizontallyCenter();
        meter = null;
        step = null;
        String title = switch (state) {
            case READY -> browser ? "Browser ready" : "Agents ready";
            case FAILED -> browser ? "Browser setup failed" : "Agent setup failed";
            case UPDATE_MOD -> "Too Many Agents update required";
            default -> browser ? "Browser for screens" : "Set up Too Many Agents";
        };
        Component heading = Component.literal(title).withStyle(ChatFormatting.BOLD);
        menu.addChild(menuText(heading));
        if (state == State.ASK) menu.addChild(menuText(Component.literal(size).withStyle(ChatFormatting.GRAY)));
        Component description = Component.literal(state == State.WORKING ? message : body);
        var line = menu.addChild(menuText(description));
        if (state == State.WORKING) {
            step = line;
            meter = menu.addChild(new SpacerElement(200, 10));
        }
        String hint = state == State.WORKING ? "You can play while setup finishes." : "";
        if (!hint.isEmpty()) menu.addChild(menuText(Component.literal(hint).withStyle(ChatFormatting.GRAY)));
        var buttons = menu.addChild(UpdateScreen.buttonRow(width), s -> s.paddingTop(8));
        if (action != null) buttons.addChild(Button.builder(Component.literal(action), button -> {
            if (state == State.ASK) button.active = false;
            proceed();
        }).build());
        String close = switch (state) {
            case ASK -> browser ? "Not now" : "Continue without agents";
            case FAILED -> back instanceof TitleScreen && !browser ? "Continue without agents" : "Back";
            case WORKING -> back instanceof TitleScreen ? "Continue to menu" : "Back";
            default -> "Done";
        };
        buttons.addChild(Button.builder(Component.literal(close), button -> onClose()).build());
        narration = CommonComponents.joinForNarration(heading, state == State.ASK ? Component.literal(size) : CommonComponents.EMPTY,
            description, Component.literal(hint));
        menu.visitWidgets(this::addRenderableWidget);
        arrangeMenu();
    }

    private MultiLineTextWidget menuText(Component text) {
        return new MultiLineTextWidget(text, font).setMaxWidth(Math.min(300, width - 32)).setCentered(true);
    }

    private void arrangeMenu() {
        menu.arrangeElements();
        FrameLayout.centerInRectangle(menu, getRectangle());
    }

    /** The key it tells the player to press works here too. */
    //? if >=1.21.9 {
    @Override public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
    //?} else {
    /*@Override public boolean keyPressed(int code, int scan, int modifiers) {
    *///?}
        var key = InventoryAgents.workspaceKey();
        if (state == State.READY && !browser && key != null && toomanyagents.TooManyAgentsClient.inWorld()
            && key.matches(/*? if >=1.21.9 {*/event/*?} else {*//*code, scan*//*?}*/)) {
            minecraft.gui.setScreen(new AgentWorkspaceScreen(null));
            return true;
        }
        return super.keyPressed(/*? if >=1.21.9 {*/event/*?} else {*//*code, scan, modifiers*//*?}*/);
    }

    private String readyText() {
        boolean here = toomanyagents.TooManyAgentsClient.inWorld();
        String start = back instanceof AgentWorkspaceScreen ? null : InventoryAgents.startHint(here ? "" : " in a world");
        return start == null ? "BB is connected. You can start using agents now." : start + ".";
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
        else if (state == State.UPDATE_MOD) toomanyagents.update.Updates.open(back instanceof AgentWorkspaceScreen ? null : back);
        else if (state == State.ASK || browser) download.run();
        else BbSetup.get().retry();
    }

    @Override public void onClose() {
        minecraft.gui.setScreen(back instanceof AgentWorkspaceScreen ? null : back);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void extractBackground(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
        super.extractBackground(g/*? if <26.4 {*//*, mouseX, mouseY, delta*//*?}*/);
        if (menu != null) {
            if (meter != null) UpdateScreen.drawProgress(g, meter, percent);
            return;
        }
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
