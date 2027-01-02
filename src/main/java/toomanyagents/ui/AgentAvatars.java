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
import toomanyagents.TooManyAgentsClientSettings;

/**
 * This world's agents as items on the HUD, a step larger than the panels, up to the game's own GUI scale.
 * Hidden while a screen is open, where the sidebar takes over. The agent key shows it even when it's turned off.
 */
public final class AgentAvatars {
    // Faces sit where the sidebar's rows do: a header's room above each group, then a row per agent.
    // The column grows down, stopping short of chat and the hotbar.
    static final int CELL = AgentItem.CELL, ROW = 22, HEADER = 17, EDGE = 4, TOP = 26;
    private static final int BOTTOM = 52;
    private final Supplier<? extends AgentUiAccess> access;
    private List<Face> faces = List.of();
    // Faces shown last frame win ties, so a cut-off strip doesn't reshuffle while nothing changes.
    private Set<String> shown = Set.of();
    // The faces last chosen to fit, and what they were chosen from.
    private List<Face> chosen = List.of(), chosenFrom;
    private int chosenFor;
    private Set<String> chosenShown;
    private int ticks;
    // Set by the agent key: the agent its scroll wheel is on, picked, and whether to number the faces.
    private String focus;
    private boolean numbered;
    // Set by the locator: this face has left the strip, its slot kept empty.
    private String located;
    private List<String> numberedIds = List.of();
    // While the agent key's choice is a folded agent, the strip scrolls; this is the first face shown.
    private int scroll;

    // headers: how many group headers the sidebar puts directly above this face, counting empty groups.
    // folded: how many child threads are hidden under it.
    // index: where it is in the strip's order.
    private record Face(int index, String id, String group, int headers, JsonObject agent, int folded) {}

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
                next.add(new Face(next.size(), AgentModels.text(agent, "id"), group.key(), headers, agent, member.folded()));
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
        AgentItem.draw(graphics, agent, -CELL / 2, -CELL / 2, System.currentTimeMillis(), AgentItem.Extra.NONE);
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
            int number = numbered ? numberedIds.indexOf(face.id) + 1 : 0;
            // While the agent key picks, a face that left is back to show its number and whether it is picked.
            if (numbered || !face.id.equals(located)) AgentItem.draw(graphics, face.agent, EDGE, y, now,
                new AgentItem.Extra(face.folded, number > 9 ? 0 : number, face.id.equals(focus) ? 1 : 0, false));
            y += ROW;
        }
        if (below > 0) more(graphics, y, below);
        graphics.pose().popMatrix();
    }

    /** "+N" standing in for the faces that don't fit. */
    private static void more(GuiGraphicsExtractor graphics, int y, int count) {
        String more = "+" + count;
        var font = Minecraft.getInstance().font;
        graphics.text(font, more, EDGE + (CELL - font.width(more)) / 2 + 1, y + 5, 0xFFFFFFFF, true);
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
        ranked.sort(Comparator.comparingInt((Face face) -> switch (AgentModels.text(face.agent, "activity")) { case "wants_you" -> 0; case "working" -> 1; default -> 2; })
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

    /** A rectangle at an offset from a mark's corner, with its alpha. */
    interface Shade { void at(int x0, int y0, int x1, int y1, int alpha); }

    /** The script mark on a nametag, seven pixels square: a breathing border. */
    static void scriptMark(long now, Shade out) {
        int alpha = breath(now);
        ring(6, i -> alpha, out);
    }

    /** The working mark, the same square: a light circling it. */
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

    /** Clockwise from the top-left corner around a square's one-pixel border, side + 1 pixels across. */
    private static int[] perimeter(int i, int side) {
        if (i < side) return new int[] {i, 0};
        if (i < 2 * side) return new int[] {side, i - side};
        if (i < 3 * side) return new int[] {side - (i - 2 * side), side};
        return new int[] {0, side - (i - 3 * side)};
    }
}
