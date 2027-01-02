package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterHudLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaHudLayers;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.ProjectColor;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * This world's agents as faces on the HUD, a step larger than the panels, up to the game's own GUI scale. The border is the project color:
 * circling while working, breathing while a script of its own runs between turns. Beside it, "?" when it wants you.
 * Hidden while a screen is open, where the sidebar takes over. The agent key shows it even when it's turned off.
 */
public final class AgentAvatars {
    // Faces sit where the sidebar's rows do: a header's room above each group, then a row per agent.
    // The column grows down, stopping short of chat and the hotbar.
    static final int CELL = 18, ROW = 22, HEADER = 15, EDGE = 4, TOP = 28;
    private static final int BOTTOM = 52;
    private static final int PERIMETER = 4 * (CELL - 1);
    private final Supplier<? extends AgentUiAccess> access;
    private List<Face> faces = List.of();
    // Faces shown last frame win ties, so a cut-off strip doesn't reshuffle while nothing changes.
    private Set<String> shown = Set.of();
    // The faces last chosen to fit, and what they were chosen from.
    private List<Face> chosen = List.of(), chosenFrom;
    private int chosenFor;
    private Set<String> chosenShown;
    private int ticks;
    // Set by the agent key: the agent its scroll wheel is on, outlined, and whether to number the faces.
    private String focus;
    private boolean numbered;
    // Set by the locator: this face has left the strip, its slot kept empty.
    private String located;
    private List<String> numberedIds = List.of();
    // While the agent key's choice is a folded agent, the strip scrolls; this is the first face shown.
    private int scroll;

    // headers: how many group headers the sidebar puts directly above this face, counting empty groups.
    // stacked: a collapsed parent, its child threads folded behind it.
    // wanting and unread: the sidebar row's mark, "?" or a dot.
    // vitals: a mortal body's health and food, empty for bodies that can't be hurt.
    // index: where it is in the strip's order.
    private record Face(int index, String id, String group, int headers, JsonObject agent, String activity, int color, boolean stacked, boolean wanting, boolean unread) {}

    public AgentAvatars(IEventBus modBus, Supplier<? extends AgentUiAccess> access) {
        this.access = access;
        modBus.addListener((RegisterHudLayersEvent event) -> event.registerBelow(VanillaHudLayers.CHAT,
            Identifier.fromNamespaceAndPath("too_many_agents", "agent_avatars"), /*? if >=26.4 {*/graphics/*?} else {*//*(graphics, tick)*//*?}*/ -> ContainedDraw.run(graphics, "drawing agent faces", () -> render(graphics))));
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, this::tick);
    }

    private void tick(ClientTickEvent.Post event) {
        var current = access.get();
        if (Minecraft.getInstance().level == null || current == null) { faces = List.of(); ticks = 0; return; }
        if (ticks++ % 10 != 0) return;
        var projects = new HashMap<String, JsonObject>();
        for (var value : AgentModels.array(current.projects(), "projects"))
            projects.put(AgentModels.text(value.getAsJsonObject(), "id"), value.getAsJsonObject());
        var agents = new ArrayList<JsonObject>();
        for (var value : current.worldAgents()) agents.add(value.getAsJsonObject());
        // The sidebar's order, so a face sits where its row does.
        var next = new ArrayList<Face>();
        int headers = 0;
        for (var group : AgentOrder.groups(agents, projects, TooManyAgentsClientSettings.get().sortByStatus())) {
            headers++;
            for (var member : group.members()) {
                var agent = member.agent();
                next.add(new Face(next.size(), AgentModels.text(agent, "id"), group.key(), headers, agent,
                    activity(agent), 0xFF000000 | ProjectColor.rgb(AgentModels.text(agent, "projectColor")),
                    member.parent() && AgentOrder.collapsed(AgentModels.text(agent, "id")),
                    AgentOrder.blocked(agent), !AgentOrder.busy(agent) && AgentModels.unread(agent)));
                headers = 0;
            }
        }
        faces = List.copyOf(next);
    }

    void choosing(String focus, boolean numbered) {
        this.focus = focus;
        this.numbered = numbered;
    }

    void locating(String id) { located = id; }

    /** Draws an agent's face centered on x, y in GUI units at the strip's scale, whether or not the strip shows it. */
    void drawFace(GuiGraphicsExtractor graphics, JsonObject agent, float x, float y) {
        float scale = InventoryAgents.faceScale();
        graphics.pose().pushMatrix();
        Draw.translate(graphics, x, y);
        Draw.scale(graphics, scale);
        face(graphics, agent, activity(agent), 0xFF000000 | ProjectColor.rgb(AgentModels.text(agent, "projectColor")), -CELL / 2, -CELL / 2,
            System.currentTimeMillis());
        graphics.pose().popMatrix();
    }

    /** Every agent in strip order, including those folded into "+N". */
    List<String> order() { return faces.stream().map(Face::id).toList(); }

    /** The faces the unscrolled strip shows, top to bottom; numbers 1-9 belong to these even while scrolled. */
    List<String> numbered() { return numberedIds; }

    static boolean visibleOver(net.minecraft.client.gui.screens.Screen screen) { return screen == null || screen instanceof AgentComposerScreen; }

    private void render(GuiGraphicsExtractor graphics) {
        var client = Minecraft.getInstance();
        numberedIds = List.of();
        if (faces.isEmpty() || client.gui.hud.isHidden() || client.player == null || !visibleOver(client.gui.screen())) return;
        float scale = InventoryAgents.faceScale();
        int available = (int) ((graphics.guiHeight() - BOTTOM) / scale) - TOP;
        // Choosing tries every count of faces, so it runs again only when what it chooses from has changed.
        if (faces != chosenFrom || available != chosenFor || !shown.equals(chosenShown)) {
            chosen = choose(available);
            chosenFrom = faces;
            chosenFor = available;
            chosenShown = shown;
        }
        var visible = chosen;
        // Before the faces show, as a number can come in the same frame as the agent key.
        numberedIds = visible.stream().map(Face::id).toList();
        if (focus == null && !numbered && !TooManyAgentsClientSettings.get().agentFaces()) return;
        int above = 0, below = faces.size() - visible.size(), y = TOP;
        int focusAt = order().indexOf(focus);
        if (focusAt >= 0 && visible.stream().noneMatch(face -> face.id.equals(focus))) {
            // The choice is a folded agent: show a run of the strip around it, with what's above and below folded.
            int start = Math.clamp(scroll, 0, focusAt), end;
            while ((end = fit(start, available)) <= focusAt) start++;
            scroll = start;
            visible = faces.subList(start, end);
            above = start;
            below = faces.size() - end;
        } else {
            scroll = 0;
            shown = new HashSet<>(visible.stream().map(Face::id).toList());
        }
        if (visible.isEmpty() && available < CELL) return;
        graphics.pose().pushMatrix();
        Draw.scale(graphics, scale);
        if (above > 0) { more(graphics, y, above); y += ROW; }
        long now = System.currentTimeMillis();
        Face previous = null;
        for (var face : visible) {
            y += headers(previous, face) * HEADER;
            previous = face;
            if (!face.id.equals(located)) {
                if (face.stacked) stack(graphics, face.color, EDGE, y);
                face(graphics, face.agent, face.activity, face.color, EDGE, y, now);
            }
            if (face.id.equals(focus)) {
                graphics.fill(EDGE - 2, y - 2, EDGE + CELL + 2, y - 1, 0xFFFFFFFF);
                graphics.fill(EDGE - 2, y + CELL + 1, EDGE + CELL + 2, y + CELL + 2, 0xFFFFFFFF);
                graphics.fill(EDGE - 2, y - 1, EDGE - 1, y + CELL + 1, 0xFFFFFFFF);
                graphics.fill(EDGE + CELL + 1, y - 1, EDGE + CELL + 2, y + CELL + 1, 0xFFFFFFFF);
            }
            if (AgentNameTags.hears(face.id)) voice(graphics, EDGE + CELL + 5, y + CELL / 2, AgentNameTags.voice(), now);
            else if (!face.id.equals(located)) mark(graphics, face.wanting, VoiceSlots.with(face.id), face.unread, EDGE + CELL + 4, y + CELL / 2);
            int number = numberedIds.indexOf(face.id) + 1;
            if (numbered && number > 0 && number <= 9) KeyBadge.drawCorner(graphics, String.valueOf(number), EDGE + CELL - 1, y + CELL - 1);
            y += ROW;
        }
        if (below > 0) more(graphics, y, below);
        graphics.pose().popMatrix();
    }

    /** Your voice beside the face of the agent hearing it, as on its nametag; while transcribing, a light running along a flat line. */
    private static void voice(GuiGraphicsExtractor graphics, int x, int middle, float[] levels, long now) {
        int bars = 11, running = (int) (now / 80 % bars);
        for (int i = 0; i < bars; i++) {
            int height = levels == null ? 1 : 1 + Math.round(levels[levels.length - bars + i] * 6);
            int color = levels != null || i == running ? 0xFFFFFFFF : 0x66FFFFFF;
            graphics.fill(x + i * 2, middle - height / 2, x + i * 2 + 1, middle - height / 2 + height, color);
        }
    }

    /** The sidebar row's mark beside a face: "?" when it wants you, a sound wave when you're talking with it, a dot when it has something unread. */
    static void mark(GuiGraphicsExtractor graphics, boolean wanting, boolean talking, boolean unread, int x, int middle) {
        if (wanting) graphics.text(Minecraft.getInstance().font, "?", x, middle - 4, 0xFFFFFFFF, true);
        else if (talking) Draw.pattern(graphics, VoiceSlots.TALK, x, middle - 5, 1, 0xFFFFFFFF);
        else if (unread) {
            // Shadowed as the font shadows white text.
            dot(graphics, x + 1, middle - 1, 0xFF3F3F3F);
            dot(graphics, x, middle - 2, 0xFFFFFFFF);
        }
    }

    /** The unread mark: a 4x4 dot with its corners cut. */
    static void dot(GuiGraphicsExtractor graphics, int x, int y, int color) {
        graphics.fill(x + 1, y, x + 3, y + 4, color);
        graphics.fill(x, y + 1, x + 1, y + 3, color);
        graphics.fill(x + 3, y + 1, x + 4, y + 3, color);
    }

    /** A "+N" cell standing in for folded faces. */
    private static void more(GuiGraphicsExtractor graphics, int y, int count) {
        var font = Minecraft.getInstance().font;
        Draw.shape(graphics, shape -> outline(shape, EDGE, y, 0x66FFFFFF));
        String more = "+" + count;
        graphics.text(font, more, EDGE + (CELL - font.width(more)) / 2 + 1, y + 5, 0xFFDDDDDD, true);
    }

    /** The end of the longest run of faces from start that fits, with a "+N" cell for each folded side. */
    private int fit(int start, int available) {
        int end = start + 1;
        while (end < faces.size() && length(faces.subList(start, end + 1), (start > 0 ? 1 : 0) + (end + 1 < faces.size() ? 1 : 0)) <= available) end++;
        return end;
    }

    /** As many faces as fit: those that want you, then working, then idle; within each, the ones already shown. */
    private List<Face> choose(int available) {
        var ranked = new ArrayList<>(faces);
        ranked.sort(Comparator.comparingInt((Face face) -> switch (face.activity) { case "wants_you" -> 0; case "working" -> 1; default -> 2; })
            .thenComparing(face -> !shown.contains(face.id))
            .thenComparingInt(Face::index));
        for (int count = ranked.size(); count > 0; count--) {
            var picked = new ArrayList<>(ranked.subList(0, count));
            picked.sort(Comparator.comparingInt(Face::index));
            if (length(picked, count < ranked.size() ? 1 : 0) <= available) return picked;
        }
        return List.of();
    }

    private int length(List<Face> shown, int folds) {
        if (shown.size() + folds == 0) return 0;
        int length = folds * ROW - (ROW - CELL);
        Face previous = null;
        for (var face : shown) { length += headers(previous, face) * HEADER + ROW; previous = face; }
        return length;
    }

    /** Header room above a face: the sidebar's own after the face before it, otherwise one header where a group starts. */
    private int headers(Face previous, Face face) {
        int at = face.index;
        if (previous == (at > 0 ? faces.get(at - 1) : null)) return face.headers;
        return previous == null || !previous.group.equals(face.group) ? 1 : 0;
    }

    /** What a face shows: the agent's activity, or "scripted" while it is idle and a script of its own has the body. */
    static String activity(JsonObject agent) {
        String activity = AgentModels.text(agent, "activity");
        return (AgentModels.flag(agent, "idleRunning") || AgentModels.flag(agent, "scriptRunning")) && !activity.equals("working") && !activity.equals("wants_you") ? "scripted" : activity;
    }

    /** A rectangle at an offset from a mark's corner, with its alpha. */
    interface Shade { void at(int x0, int y0, int x1, int y1, int alpha); }

    /** The script mark, seven pixels square: the face's breathing border in miniature. */
    static void scriptMark(long now, Shade out) {
        int alpha = breath(now);
        ring(6, i -> alpha, out);
    }

    /** The working mark, the same square: the face's circling border in miniature. */
    static void workingMark(long now, Shade out) {
        int head = (int) (now / 80 % 24);
        ring(6, i -> {
            int behind = Math.floorMod(head - i, 24);
            return behind < 10 ? 255 - behind * 14 : 110;
        }, out);
    }

    /** A one-pixel border, side + 1 pixels across, whose alpha goes by the place clockwise from the top left. Pixels alike in a row are one rectangle. */
    private static void ring(int side, IntUnaryOperator alpha, Shade out) {
        for (int i = 0; i < 4 * side; ) {
            int first = i, shade = alpha.applyAsInt(i);
            do i++; while (i % side != 0 && alpha.applyAsInt(i) == shade);
            int[] from = perimeter(first, side), to = perimeter(i - 1, side);
            out.at(Math.min(from[0], to[0]), Math.min(from[1], to[1]), Math.max(from[0], to[0]) + 1, Math.max(from[1], to[1]) + 1, shade);
        }
    }

    /** A script's border alpha: a slow breath, never fully dark, so it reads as running on its own rather than loading. */
    private static int breath(long now) { return (int) Math.round(150 + 105 * Math.sin(now % 2600 / 2600.0 * 2 * Math.PI)); }

    /** One face as the strip draws it; the sidebar draws its faces with this too, so they line up exactly. */
    static void face(GuiGraphicsExtractor graphics, JsonObject agent, String activity, int color, int x, int y, long now) {
        int rgb = color & 0xFFFFFF;
        Draw.shape(graphics, shape -> border(shape, activity, rgb, x, y, now));
        AgentPortraits.render(graphics, agent, x + 1, y + 1, CELL - 2);
        Draw.shape(graphics, shape -> vitals(shape, AgentModels.object(agent, "vitals"), x, y));
    }

    /** A face's border in the project's color: circling while it works, breathing while a script runs. */
    private static void border(Draw.Rects shape, String activity, int rgb, int x, int y, long now) {
        if (activity.equals("working")) {
            int head = (int) (now / 40 % PERIMETER);
            ring(CELL - 1, i -> {
                int behind = Math.floorMod(head - i, PERIMETER);
                return behind < 10 ? 255 - behind * 20 : 64;
            }, (x0, y0, x1, y1, alpha) -> shape.fill(x + x0, y + y0, x + x1, y + y1, alpha << 24 | rgb));
        } else if (activity.equals("scripted")) {
            outline(shape, x, y, breath(now) << 24 | rgb);
        } else {
            outline(shape, x, y, 0xFF000000 | rgb);
        }
    }

    /** A mortal body's food as the face's bottom edge, with its health just above. */
    private static void vitals(Draw.Rects shape, JsonObject vitals, int x, int y) {
        if (!vitals.has("health")) return;
        float health = vitals.get("health").getAsFloat() / Math.max(1, vitals.get("maxHealth").getAsFloat());
        float food = vitals.get("food").getAsFloat() / 20;
        shape.fill(x, y + CELL - 2, x + CELL, y + CELL, 0xFF1A1A1A);
        shape.fill(x, y + CELL - 2, x + Math.round(CELL * Math.clamp(health, 0, 1)), y + CELL - 1, 0xFFE0413A);
        shape.fill(x, y + CELL - 1, x + Math.round(CELL * Math.clamp(food, 0, 1)), y + CELL, 0xFFD39B4A);
    }

    /** Two darker cells behind a face, standing for the child threads folded under it. */
    static void stack(GuiGraphicsExtractor graphics, int color, int x, int y) {
        int dim = 0xFF000000 | (color >> 17 & 0x7F) << 16 | (color >> 9 & 0x7F) << 8 | (color >> 1 & 0x7F);
        for (int offset = 4; offset > 0; offset -= 2) {
            graphics.fill(x + offset, y + offset, x + offset + CELL, y + offset + CELL, 0xFF1A1A1A);
            int at = offset;
            Draw.shape(graphics, shape -> outline(shape, x + at, y + at, dim));
        }
    }

    /** Clockwise from the top-left corner around a square's one-pixel border, side + 1 pixels across. */
    private static int[] perimeter(int i, int side) {
        if (i < side) return new int[] {i, 0};
        if (i < 2 * side) return new int[] {side, i - side};
        if (i < 3 * side) return new int[] {side - (i - 2 * side), side};
        return new int[] {0, side - (i - 3 * side)};
    }

    private static void outline(Draw.Rects shape, int x, int y, int color) {
        shape.fill(x, y, x + CELL, y + 1, color);
        shape.fill(x, y + CELL - 1, x + CELL, y + CELL, color);
        shape.fill(x, y + 1, x + 1, y + CELL - 1, color);
        shape.fill(x + CELL - 1, y + 1, x + CELL, y + CELL - 1, color);
    }
}
