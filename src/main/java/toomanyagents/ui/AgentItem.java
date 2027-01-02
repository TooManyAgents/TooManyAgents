package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * An agent as an item: its mob's head, as the game shows a block. It bobs while it works, and marks in the corners say
 * the rest, white and shadowed as the game's text is.
 */
final class AgentItem {
    /** The cell it is laid out in. Its marks reach a little past it. */
    static final int CELL = 18;
    private static final int BOB_MS = 2_200, SETTLE_MS = 500;
    private static final float BOB = 1.5F;
    private static final int WHITE = 0xFFFFFFFF, FAINT = 0x73FFFFFF, SHADOW = 0xFF3F3F3F;
    private static final String[] ASKS = {".###.", "#...#", "....#", "...#.", "..#..", ".....", "..#.."}, FAILED = {"#", "#", "#", "#", "#", ".", "#"};
    private static final String[] MIC = {"..###..", "..###..", "..###..", "#.###.#", "#.....#", ".#####.", "...#...", "..###.."};
    private static final String[] PIN = {".#####.", "##...##", "#..#..#", "##...##", ".##.##.", "..###..", "...#..."};
    private static final String[] PROMPT = {"#..", ".#.", "..#", ".#.", "#.."};

    // How much taller the bars of your voice get, lower at the ends so a loud one isn't a block.
    private static final int[] TALL = {2, 5, 7, 4, 2};

    // Of the agents that bob or are still settling.
    private static final Map<String, Bob> BOBS = new HashMap<>();

    private AgentItem() {}

    /** How much of its bob an agent has, from 0 to 1, and when that was. */
    private record Bob(float much, long at) {}

    /**
     * What its place adds: how many child threads are folded under it, the number key that opens it or 0, how picked it
     * is from 0 to 1, and whether it is being located.
     */
    record Extra(int folded, int number, float picked, boolean located) {
        static final Extra NONE = new Extra(0, 0, 0, false);
    }

    static void draw(GuiGraphicsExtractor g, JsonObject agent, int x, int y, long now, Extra extra) {
        float head = y;
        String id = AgentModels.text(agent, "id");
        boolean working = AgentModels.text(agent, "activity").equals("working");
        // Each at a moment of its own, so a few at work don't move as one.
        head -= bob(id, working, now) * (float) (1 - Math.cos((now + Math.floorMod(id.hashCode(), BOB_MS)) % BOB_MS / (double) BOB_MS * 2 * Math.PI)) * BOB / 2;
        var portrait = AgentPortraits.of(agent, Math.round(CELL * Picture.pixels(g)));
        if (portrait != null) {
            if (extra.picked > 0) portrait.outline(g, x, head, Math.round(255 * Math.min(1, extra.picked)) << 24 | 0xFFFFFF);
            portrait.draw(g, x, head, -1);
        }
        g.pose().pushMatrix();
        // Over a spawn egg, which is drawn as an item.
        Draw.lift(g, 170);
        Draw.shape(g, out -> {
            corner(out, agent, id, x + CELL + 2, y - 2, now, extra.located);
            // A script of its own has the body between its turns.
            if (!working && (AgentModels.flag(agent, "idleRunning") || AgentModels.flag(agent, "scriptRunning"))) shadowed(out, mark -> {
                Draw.rows(mark, PROMPT, x - 1, y + 12, WHITE);
                if (now % 1_200 < 850) mark.fill(x + 3, y + 16, x + 6, y + 17, WHITE);
            });
        });
        if (extra.number > 0) KeyBadge.drawCorner(g, String.valueOf(extra.number), x + CELL + 1, y + CELL + 1);
        else if (extra.folded > 0) {
            String count = String.valueOf(extra.folded);
            var font = Minecraft.getInstance().font;
            g.text(font, count, x + CELL + 3 - font.width(count), y + 11, WHITE, true);
        }
        g.pose().popMatrix();
    }

    /** Comes in and goes over SETTLE_MS, so a head never jumps to where the bob is. */
    private static float bob(String id, boolean working, long now) {
        var was = BOBS.getOrDefault(id, new Bob(0, now));
        float step = (now - was.at) / (float) SETTLE_MS, much = Math.clamp(was.much + (working ? step : -step), 0, 1);
        if (working || much > 0) BOBS.put(id, new Bob(much, now));
        else BOBS.remove(id);
        return much;
    }

    /** The one mark at the top right, which matters most: your voice going to it, a question, a failure, its pin, its call, then something unread. */
    private static void corner(Draw.Rects out, JsonObject agent, String id, int right, int top, long now, boolean located) {
        boolean talking = VoiceSlots.with(id);
        if (AgentNameTags.hears(id)) shadowed(out, mark -> voice(mark, AgentNameTags.voice(), right, top + 4, now));
        else if (talking && VoiceSlots.call().hearsYou()) shadowed(out, mark -> voice(mark, VoiceSlots.call().yours(), right, top + 4, now));
        else if (AgentOrder.asks(agent)) shadowed(out, mark -> Draw.rows(mark, ASKS, right - 5, top, WHITE));
        else if (AgentOrder.failed(agent)) shadowed(out, mark -> Draw.rows(mark, FAILED, right - 3, top, WHITE));
        else if (located) shadowed(out, mark -> Draw.rows(mark, PIN, right - 7, top, WHITE));
        else if (talking) shadowed(out, mark -> Draw.rows(mark, MIC, right - 7, top, WHITE));
        else if (!AgentOrder.busy(agent) && AgentModels.unread(agent)) shadowed(out, mark -> {
            mark.fill(right - 4, top + 2, right - 2, top + 6, WHITE);
            mark.fill(right - 5, top + 3, right - 1, top + 5, WHITE);
        });
    }

    /** Your voice's latest levels as five bars, or for null, while it is transcribed, a light running along them. */
    private static void voice(Draw.Rects out, float[] levels, int right, int middle, long now) {
        int bars = TALL.length, left = right - 2 * bars + 1, lit = (int) (now / 90 % bars);
        for (int i = 0; i < bars; i++) {
            int height = levels == null ? 1 : 1 + Math.round(levels[levels.length - bars + i] * TALL[i]), low = middle - height / 2;
            out.fill(left + i * 2, low, left + i * 2 + 1, low + height, levels != null || i == lit ? WHITE : FAINT);
        }
    }

    private static void shadowed(Draw.Rects out, Consumer<Draw.Rects> mark) {
        mark.accept((x0, y0, x1, y1, color) -> out.fill(x0 + 1, y0 + 1, x1 + 1, y1 + 1, SHADOW));
        mark.accept(out);
    }
}
