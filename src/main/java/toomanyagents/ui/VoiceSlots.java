package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
//? if >=26.1 {
import net.minecraft.client.gui.components.PlayerFaceExtractor;
//?} else
//import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ScreenEvent;
import toomanyagents.Calls;
import toomanyagents.Contained;

/**
 * Voices, as slots of the game's own hotbar to its left: your microphone nearest it, then the agent you talk with, then
 * players while they talk. The white frame is on whoever's turn it is, and a bar along the bottom of a slot is how loud
 * they are. Everything normal is white, and red means you aren't heard. They stay behind an open
 * screen as the hotbar does, except that some menus bring them forward to be clicked. The agent chat has a row of words too.
 */
public final class VoiceSlots {
    /** Your microphone: open, shut for now (its key is up, or it waits its turn), or muted by you. */
    public enum Mic { OPEN, SHUT, MUTED }

    /**
     * Someone beside your microphone: an agent, or else a player. loud: 0 to 1. turn: they have the frame. dots: they are
     * thinking, or not there yet. dark: they can't hear you. calling, ending: how far the hold that starts or stops
     * talking has got, 0 to 1. silenced: you don't hear them. click: what a click on them does in a menu, and doing: that in words.
     */
    public record Someone(JsonObject agent, UUID player, float loud, boolean turn, boolean dots, boolean dark, float calling, float ending,
                          boolean silenced, String doing, Runnable click) {
        /** The agent a hold is starting to talk with. */
        public static Someone calling(JsonObject agent, float hold) { return new Someone(agent, null, 0, false, false, false, hold, 0, false, "", null); }
        /** The agent you talk with. ending: how far the hold that stops has got, or 0. */
        public static Someone talking(JsonObject agent, float loud, boolean turn, boolean dots, boolean dark, float ending, String doing, Runnable click) {
            return new Someone(agent, null, loud, turn, dots, dark, 0, ending, false, doing, click);
        }
        /** An agent that hears a dictation, or whose words are being worked out. */
        public static Someone listener(JsonObject agent, boolean dots) { return new Someone(agent, null, 0, false, dots, false, 0, 0, false, "", null); }
        public static Someone player(UUID player, float loud, boolean silenced, String doing, Runnable click) {
            return new Someone(null, player, loud, false, false, silenced, 0, 0, silenced, doing, click);
        }
    }

    /**
     * mic: null for words alone. words: what the picture can't say, or empty. wrong: they say why you aren't heard.
     * click: what a click on the microphone does, and doing: that in words.
     */
    public record Row(Mic mic, float loud, List<Someone> others, String words, boolean wrong, String doing, Runnable click) {}

    /**
     * Talking with an agent, for the agent chat: its id, itself as its face is drawn, and its name. heard: your words the
     * agent hasn't been given yet. yours: your voice's latest levels, oldest first. With no agent, your microphone for the
     * players near you, with nothing to hang up.
     */
    public record Call(String agentId, JsonObject agent, String name, boolean live, String heard, Mic mic, float[] yours, float theirs, String words, boolean wrong,
                       String doing, Runnable micClick, Runnable hangUp) {
        /** Whether you're heard now, or were just before. */
        boolean hearsYou() {
            if (mic == Mic.OPEN) for (float level : yours) if (level > 0) return true;
            return false;
        }
    }

    private static final Identifier HOTBAR = Identifier.withDefaultNamespace("hud/hotbar"), SELECTION = Identifier.withDefaultNamespace("hud/hotbar_selection");
    // The hotbar's size, a slot's step in it, an offhand slot's width and the attack indicator's beside it, and the gap before the hotbar.
    private static final int WIDTH = 182, HEIGHT = 22, STEP = 20, OFFHAND = 29, INDICATOR = 24, GAP = 7;
    // How far up the slots sit over vanilla chat, between its message box and its last line.
    private static final int OVER_CHAT = 16;
    private static final int WHITE = 0xFFFFFFFF, RED = 0xFFFF6B6B, SOFT = 0xFFD0D0D0, GREY = 0xFF8A8A8A;
    private static final String[] MIC = {
        "...###...", "..#####..", "..#####..", "..#####..", "..#####..", "#.#####.#",
        "#.#####.#", "#..###..#", ".#.....#.", "..#####..", "....#....", "..#####.."
    };
    static final String[] SMALL_MIC = {"..###..", "..###..", "..###..", "#.###.#", "#.###.#", ".#...#.", "..###..", "...#...", "..###.."};
    // Talking with an agent, as sound.
    static final String[] TALK = {
        "....#....", "..#.#....", "..#.#.#..", "#.#.#.#.#", "#.#.#.#.#", "#.#.#.#.#", "..#.#.#..", "..#.#....", "....#...."
    };
    /** The agent chat's row, as tall as the composer's own. */
    static final int ROW = Composer.ROW;
    static final int TALK_WIDTH = 9;

    private static Row row;
    private static Call call;
    // What a click does where the slots were last drawn in a menu, and whether the mouse is still down from one.
    private static List<Button> buttons = List.of();
    private static boolean pressed;

    private VoiceSlots() {}

    public static void register() {
        Contained.listen(ScreenEvent.Render.Post.class, event ->
            /*? if >=26.4 {*/menu(event.getGuiGraphics(), event.getGuiGraphics().mouseX(), event.getGuiGraphics().mouseY())/*?} else {*//*menu(event.getGuiGraphics(), event.getMouseX(), event.getMouseY())*//*?}*/);
        // Before the agent panels, which the slots are drawn over.
        Contained.listen(EventPriority.HIGH, false, ScreenEvent.MouseButtonPressed.Pre.class, event -> {
            if (event.getButton() != InputConstants.MOUSE_BUTTON_LEFT || !overMenu()) return;
            for (var button : buttons) if (button.contains(event.getMouseX(), event.getMouseY())) {
                button.action().run();
                pressed = true;
                event.setCanceled(true);
                return;
            }
        });
        // The container never sees this click end either, which would drop the item on the pointer.
        Contained.listen(EventPriority.HIGH, false, ScreenEvent.MouseButtonReleased.Pre.class, event -> {
            if (event.getButton() != InputConstants.MOUSE_BUTTON_LEFT || !pressed) return;
            pressed = false;
            event.setCanceled(true);
        });
    }

    /** What to show, each tick; null for nothing. */
    public static void show(Row row, Call call) { VoiceSlots.row = row; VoiceSlots.call = call; }
    /** The call once it has started; null for none. */
    static Call call() { return call; }
    /** Whether this is the agent you're talking with. */
    static boolean with(String agent) { return call != null && !agent.isEmpty() && call.agentId().equals(agent); }

    /**
     * The slots sit with the hotbar, behind whatever is open. Only in these menus do they come to the front instead, to be
     * clicked: your inventory and other containers unless an agent panel is there, the pause menu, and vanilla chat
     * until you type a command or a mention, whose suggestions go there.
     */
    private static boolean overMenu() {
        var client = Minecraft.getInstance();
        var screen = client.gui.screen();
        if (row == null || client.player == null) return false;
        if (screen instanceof ChatScreen) return !(screen.getFocused() instanceof EditBox box && (box.getValue().startsWith("/") || box.getValue().startsWith("@")));
        return screen instanceof PauseScreen
            || screen instanceof AbstractContainerScreen<?> && !InventoryAgents.covers((screen.width - WIDTH) / 2F - STEP, screen.height - HEIGHT / 2F);
    }

    public static void hud(GuiGraphicsExtractor graphics) {
        var client = Minecraft.getInstance();
        if (row != null && client.player != null && !overMenu() && !client.gui.hud.isHidden())
            draw(graphics, graphics.guiHeight() - HEIGHT, null, -1, -1);
    }

    private static void menu(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        var drawn = new ArrayList<Button>();
        if (overMenu()) {
            graphics.pose().pushMatrix();
            Draw.lift(graphics, 300);
            draw(graphics, graphics.guiHeight() - HEIGHT - (Minecraft.getInstance().gui.screen() instanceof ChatScreen ? OVER_CHAT : 0), drawn, mouseX, mouseY);
            graphics.pose().popMatrix();
        }
        buttons = drawn;
    }

    /** The slots with their top at y. In a menu, clicks collects what each does, and the one under the pointer says so. */
    private static void draw(GuiGraphicsExtractor graphics, int y, List<Button> clicks, int mouseX, int mouseY) {
        var client = Minecraft.getInstance();
        var row = VoiceSlots.row;
        // Left of the hotbar sits an offhand item's slot, or for a left-handed player the attack indicator.
        int taken = client.player.getMainArm() == HumanoidArm.RIGHT ? client.player.getOffhandItem().isEmpty() ? 0 : OFFHAND
            : client.options.attackIndicator().get() == AttackIndicatorStatus.HOTBAR ? INDICATOR : 0;
        int room = (graphics.guiWidth() - WIDTH) / 2 - taken;
        // The gap goes first where there is little room, so the agent you talk with always fits.
        int x = Math.max(room - GAP - HEIGHT, Math.min(STEP, room - HEIGHT + 2));
        String words = row.words();
        boolean wrong = row.wrong();
        if (row.mic() != null) {
            // The hotbar's picture has nine slots, one of them your microphone's.
            int fits = Math.clamp(x / STEP, 1, 8), all = row.others().size(), shown = all > fits ? fits - 1 : all, slots = Math.min(all, fits);
            if (fits == 1) shown = slots;
            int left = x - STEP * slots, width = STEP * (slots + 1) + 1;
            Draw.region(graphics, HOTBAR, WIDTH, HEIGHT, 0, 0, left, y, width, HEIGHT);
            Draw.region(graphics, HOTBAR, WIDTH, HEIGHT, WIDTH - 1, 0, left + width, y, 1, HEIGHT);
            int turn = row.mic() == Mic.OPEN ? x : -1;
            microphone(graphics, x, y, row);
            for (int i = 0; i < shown; i++) {
                int at = x - STEP * (i + 1);
                someone(graphics, row.others().get(i), at, y);
                if (row.others().get(i).turn()) turn = at;
            }
            if (shown < slots) {
                String more = "+" + (all - shown);
                graphics.text(client.font, more, left + (HEIGHT - client.font.width(more)) / 2 + 1, y + 7, WHITE, true);
            }
            if (turn >= 0) Draw.sprite(graphics, SELECTION, turn - 1, y - 1, 24, 23, -1);
            if (clicks != null) {
                for (int i = -1; i < shown; i++) {
                    var who = i < 0 ? null : row.others().get(i);
                    var click = who == null ? row.click() : who.click();
                    if (click == null) continue;
                    int at = x - STEP * (i + 1);
                    var button = new Button(at + 1, y, at + 1 + STEP, y + HEIGHT, click);
                    clicks.add(button);
                    if (!button.contains(mouseX, mouseY)) continue;
                    graphics.fill(at + 3, y + 3, at + 19, y + 19, 0x50FFFFFF);
                    words = who == null ? row.doing() : who.doing();
                    wrong = false;
                }
            }
        }
        if (!words.isEmpty()) words(graphics, words, x + HEIGHT, y - 11, wrong ? RED : WHITE, clicks != null);
    }

    private static void microphone(GuiGraphicsExtractor graphics, int x, int y, Row row) {
        Draw.pattern(graphics, MIC, x + 7, y + 4, 1, row.mic() == Mic.OPEN ? WHITE : GREY);
        if (row.mic() == Mic.MUTED) slash(graphics, x + 5, y + 4, 12);
        if (row.mic() == Mic.OPEN) meter(graphics, x + 4, y + 17, row.loud());
    }

    private static void someone(GuiGraphicsExtractor graphics, Someone who, int x, int y) {
        int left = x + 3, top = y + 3;
        if (who.agent() != null) AgentPortraits.render(graphics, who.agent(), left, top, 16);
        else {
            var info = Minecraft.getInstance().getConnection() == null ? null : Minecraft.getInstance().getConnection().getPlayerInfo(who.player());
            if (info != null) /*? if >=26.1 {*/PlayerFaceExtractor.extractRenderState/*?} else {*//*PlayerFaceRenderer.draw*//*?}*/(graphics, info.getSkin(), left, top, 16);
        }
        // The face comes clear from the bottom as the hold that calls it goes on.
        if (who.calling() > 0) graphics.fill(left, top, left + 16, top + Math.round(16 * (1 - Math.min(1, who.calling()))), 0xB0141414);
        else if (who.dots() || who.dark()) graphics.fill(left, top, left + 16, top + 16, 0x90141414);
        if (who.ending() > 0) graphics.fill(left, top + 16 - Math.round(16 * Math.min(1, who.ending())), left + 16, top + 16, 0xB0FF6B6B);
        else if (who.dots() && who.calling() <= 0) {
            long now = System.currentTimeMillis();
            for (int i = 0; i < 3; i++) {
                int at = top + 7 - (now / 160 % 4 == i ? 2 : 0);
                graphics.fill(left + 3 + i * 4, at, left + 5 + i * 4, at + 2, WHITE);
            }
        }
        if (who.silenced()) slash(graphics, left + 1, top + 2, 12);
        meter(graphics, x + 4, y + 17, who.loud());
    }

    /** A red stroke from the top left, size pixels each way. */
    private static void slash(GuiGraphicsExtractor graphics, int x, int y, int size) {
        Draw.shape(graphics, shape -> {
            for (int i = 0; i < size; i++) {
                shape.fill(x + i + 2, y + i, x + i + 3, y + i + 1, 0xFF1A1A1A);
                shape.fill(x + i, y + i, x + i + 2, y + i + 1, RED);
            }
        });
    }

    /** How loud, as an item's durability is drawn; nothing while quiet. */
    private static void meter(GuiGraphicsExtractor graphics, int x, int y, float loud) {
        int width = Math.round(14 * loud);
        if (width == 0) return;
        graphics.fill(x, y, x + 14, y + 2, 0xFF000000);
        graphics.fill(x, y, x + width, y + 1, WHITE);
    }

    /** Words ending at right, full size or as small as fits. */
    private static void words(GuiGraphicsExtractor graphics, String words, int right, int y, int color, boolean backed) {
        var font = Minecraft.getInstance().font;
        float scale = Math.min(1, (right - 4) / (float) font.width(words));
        graphics.pose().pushMatrix();
        Draw.translate(graphics, right - font.width(words) * scale, y);
        Draw.scale(graphics, scale);
        if (backed) graphics.fill(-2, -2, font.width(words) + 1, 9, 0xD0000000);
        graphics.text(font, words, 0, 0, color, true);
        graphics.pose().popMatrix();
    }

    /** Where a click does something. */
    record Button(int x0, int y0, int x1, int y1, Runnable action) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }

    /**
     * The agent chat's row, from x0 to x1 with its top at y: your microphone, whom you talk with and how loud either of
     * you is, then its voice, unless that is null, and what to click to mute, or hold to speak, and to stop. In another
     * agent's chat, away, the face of the one you talk with shows, and open goes to its chat, unless that is null.
     * The composer's corner control goes before them where the row is on its line.
     */
    static void chat(GuiGraphicsExtractor graphics, List<Button> buttons, Call call, Composer composer, Composer.Control voice, boolean away, Runnable open,
                     boolean corner, int x0, int x1, int y, int mouseX, int mouseY) {
        var font = Minecraft.getInstance().font;
        int right = x1 - 3;
        if (call.hangUp() != null) right = button(graphics, buttons, "Stop", right, y, mouseX, mouseY, call.hangUp()) - 10;
        if (call.live()) right = button(graphics, buttons, call.doing(), right, y, mouseX, mouseY, call.micClick()) - 10;
        int x = x0 + 5, at = x + (away ? 25 : 12);
        String words = call.words().isEmpty() ? (away ? "Still talking with " : "Talking with ") + call.name() : call.words();
        // The voice only where it leaves room for the words, and the meter after them.
        if (voice != null && voice.shown.getAsBoolean() && right - composer.chipWidth(voice) - 10 - 18 - at >= font.width(words)) {
            right -= composer.chipWidth(voice);
            composer.chip(graphics, voice, right, y + 1, mouseX, mouseY);
            right -= 10;
        }
        if (corner) right = composer.corner(graphics, right, y, mouseX, mouseY);
        Draw.pattern(graphics, SMALL_MIC, x, y + 1, 1, call.mic() == Mic.OPEN ? WHITE : GREY);
        if (call.mic() == Mic.MUTED) slash(graphics, x - 1, y + 1, 9);
        x += 12;
        words = Draw.ellipsis(font, words, right - 18 - at);
        boolean hover = false;
        if (away) {
            if (open != null) {
                var button = new Button(x - 2, y, at + font.width(words) + 3, y + ROW, open);
                hover = button.contains(mouseX, mouseY);
                if (hover) graphics.fill(button.x0(), y, button.x1(), y + ROW, 0x70000000);
                buttons.add(button);
            }
            AgentPortraits.render(graphics, call.agent(), x, y + 1, 10);
        }
        x = at;
        graphics.text(font, words, x, y + 2, call.wrong() ? RED : !away || hover ? WHITE : SOFT, true);
        meter(graphics, x + font.width(words) + 5, y + 5, Math.max(call.theirs(), call.mic() == Mic.OPEN ? call.yours()[call.yours().length - 1] : 0));
    }

    /**
     * The same row before you talk: with whom and in which voice, then what to click to start, or what is in the way.
     */
    static void ask(GuiGraphicsExtractor graphics, List<Button> buttons, String name, String problem, Runnable start, Runnable cancel,
                    Composer composer, Composer.Control voice, boolean corner, int x0, int x1, int y, int mouseX, int mouseY) {
        var font = Minecraft.getInstance().font;
        int right = x1 - 3, x = x0 + 5;
        if (problem.isEmpty()) right = button(graphics, buttons, "Start", right, y, mouseX, mouseY, start) - 10;
        right = button(graphics, buttons, "Cancel", right, y, mouseX, mouseY, cancel) - 10;
        if (corner) right = composer.corner(graphics, right, y, mouseX, mouseY);
        boolean voiced = problem.isEmpty() && voice.shown.getAsBoolean();
        int chosen = voiced ? font.width("Voice ") + composer.chipWidth(voice) + 12 : 0;
        String words = Draw.ellipsis(font, problem.isEmpty() ? "Talk with " + name : problem, right - chosen - x);
        graphics.text(font, words, x, y + 2, problem.isEmpty() || problem.equals(Calls.TOO_FAR) ? WHITE : RED, true);
        if (!voiced) return;
        x += font.width(words) + 12;
        graphics.text(font, "Voice", x, y + 2, GREY, true);
        composer.chip(graphics, voice, x + font.width("Voice "), y + 1, mouseX, mouseY);
    }

    /** The button that offers to talk, ending at right. Returns whether the pointer is on it. */
    static boolean talk(GuiGraphicsExtractor graphics, List<Button> buttons, int right, int y, int mouseX, int mouseY, Runnable action) {
        int x = right - TALK_WIDTH;
        boolean hover = clickable(graphics, buttons, x, right, y, mouseX, mouseY, action);
        Draw.pattern(graphics, TALK, x, y + 1, 1, hover ? WHITE : SOFT);
        return hover;
    }

    /** A button of words ending at right, like the composer's settings. Returns where it starts. */
    private static int button(GuiGraphicsExtractor graphics, List<Button> buttons, String label, int right, int y, int mouseX, int mouseY, Runnable action) {
        var font = Minecraft.getInstance().font;
        int x = right - font.width(label);
        graphics.text(font, label, x, y + 2, clickable(graphics, buttons, x, right, y, mouseX, mouseY, action) ? WHITE : SOFT, true);
        return x;
    }

    /** Takes clicks on what the row is about to show from x to right, and lights it under the pointer. Returns whether the pointer is on it. */
    private static boolean clickable(GuiGraphicsExtractor graphics, List<Button> buttons, int x, int right, int y, int mouseX, int mouseY, Runnable action) {
        var button = new Button(x - 3, y, right + 3, y + ROW, action);
        buttons.add(button);
        boolean hover = button.contains(mouseX, mouseY);
        if (hover) graphics.fill(button.x0(), y, button.x1(), y + ROW, 0x70000000);
        return hover;
    }
}
