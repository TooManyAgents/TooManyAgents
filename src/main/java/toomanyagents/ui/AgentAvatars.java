package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.ProjectColor;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * This world's agents as faces on the HUD, a step larger than the panels, up to the game's own GUI scale. The border is the project color:
 * circling while working, dashes crawling round it while the idle script runs. Beside it, "?" when it wants you.
 * Hidden while a screen is open, where the sidebar takes over. The agent key shows it even when it's turned off.
 */
public final class AgentAvatars {
    // Faces sit where the sidebar's rows do: a header's room above each group, then a row per agent.
    // The column grows down, stopping short of chat and the hotbar.
    static final int CELL = 18, ROW = 22, HEADER = 15, EDGE = 4, TOP = 28;
    private static final int BOTTOM = 52;
    private static final int PERIMETER = 4 * (CELL - 1);
    private final Supplier<? extends AgentUiAccess> access;
    private final AgentPortraits portraits = new AgentPortraits();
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
    private record Face(int index, String id, String group, int headers, String body, String activity, int color, boolean stacked, boolean wanting, boolean unread, JsonObject vitals) {}

    public AgentAvatars(IEventBus modBus, Supplier<? extends AgentUiAccess> access) {
        this.access = access;
        modBus.addListener((RegisterGuiLayersEvent event) -> event.registerBelow(VanillaGuiLayers.CHAT,
            ResourceLocation.fromNamespaceAndPath("too_many_agents", "agent_avatars"), (graphics, tick) -> render(graphics)));
        NeoForge.EVENT_BUS.addListener(this::tick);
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
                next.add(new Face(next.size(), AgentModels.text(agent, "id"), group.key(), headers, AgentModels.text(agent, "bodyType"),
                    activity(agent), 0xFF000000 | ProjectColor.rgb(AgentModels.text(agent, "projectColor")),
                    member.parent() && AgentOrder.collapsed(AgentModels.text(agent, "id")),
                    AgentOrder.blocked(agent), !AgentOrder.busy(agent) && AgentModels.unread(agent), AgentModels.object(agent, "vitals")));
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
    void drawFace(GuiGraphics graphics, JsonObject agent, float x, float y) {
        float scale = InventoryAgents.faceScale();
        graphics.pose().pushPose();
        graphics.pose().translate(x, y, 0);
        graphics.pose().scale(scale, scale, 1);
        face(graphics, portraits, AgentModels.text(agent, "bodyType"), activity(agent),
            0xFF000000 | ProjectColor.rgb(AgentModels.text(agent, "projectColor")), AgentModels.object(agent, "vitals"), -CELL / 2, -CELL / 2, System.currentTimeMillis());
        graphics.pose().popPose();
    }

    /** Every agent in strip order, including those folded into "+N". */
    List<String> order() { return faces.stream().map(Face::id).toList(); }

    /** The faces the unscrolled strip shows, top to bottom; numbers 1-9 belong to these even while scrolled. */
    List<String> numbered() { return numberedIds; }

    static boolean visibleOver(net.minecraft.client.gui.screens.Screen screen) { return screen == null || screen instanceof AgentComposerScreen; }

    private void render(GuiGraphics graphics) {
        var client = Minecraft.getInstance();
        numberedIds = List.of();
        if (faces.isEmpty() || client.options.hideGui || client.player == null || !visibleOver(client.screen)
            || focus == null && !numbered && !TooManyAgentsClientSettings.get().agentFaces()) return;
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
        numberedIds = visible.stream().map(Face::id).toList();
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
        graphics.pose().pushPose();
        graphics.pose().scale(scale, scale, 1);
        if (above > 0) { more(graphics, y, above); y += ROW; }
        long now = System.currentTimeMillis();
        Face previous = null;
        for (var face : visible) {
            y += headers(previous, face) * HEADER;
            previous = face;
            if (!face.id.equals(located)) {
                if (face.stacked) stack(graphics, face.color, EDGE, y);
                face(graphics, portraits, face.body, face.activity, face.color, face.vitals, EDGE, y, now);
            }
            if (face.id.equals(focus)) {
                graphics.fill(EDGE - 2, y - 2, EDGE + CELL + 2, y - 1, 0xFFFFFFFF);
                graphics.fill(EDGE - 2, y + CELL + 1, EDGE + CELL + 2, y + CELL + 2, 0xFFFFFFFF);
                graphics.fill(EDGE - 2, y - 1, EDGE - 1, y + CELL + 1, 0xFFFFFFFF);
                graphics.fill(EDGE + CELL + 1, y - 1, EDGE + CELL + 2, y + CELL + 1, 0xFFFFFFFF);
            }
            if (face.id.equals(AgentNameTags.listeningAgent())) voice(graphics, EDGE + CELL + 5, y + CELL / 2, AgentNameTags.voice(), now);
            else if (!face.id.equals(located)) mark(graphics, face.wanting, face.unread, EDGE + CELL + 4, y + CELL / 2);
            int number = numberedIds.indexOf(face.id) + 1;
            if (numbered && number > 0 && number <= 9) KeyBadge.drawCorner(graphics, String.valueOf(number), EDGE + CELL - 1, y + CELL - 1);
            y += ROW;
        }
        if (below > 0) more(graphics, y, below);
        graphics.pose().popPose();
    }

    /** Your voice beside the face of the agent hearing it, as under the crosshair; while transcribing, a light running along a flat line. */
    private static void voice(GuiGraphics graphics, int x, int middle, float[] levels, long now) {
        int bars = 11, running = (int) (now / 80 % bars);
        for (int i = 0; i < bars; i++) {
            int height = levels == null ? 1 : 1 + Math.round(levels[levels.length - bars + i] * 6);
            int color = levels != null || i == running ? 0xFFFFFFFF : 0x66FFFFFF;
            graphics.fill(x + i * 2, middle - height / 2, x + i * 2 + 1, middle - height / 2 + height, color);
        }
    }

    /** The sidebar row's mark beside a face: "?" when it wants you, a dot when it has something unread. */
    static void mark(GuiGraphics graphics, boolean wanting, boolean unread, int x, int middle) {
        if (wanting) graphics.drawString(Minecraft.getInstance().font, "?", x, middle - 4, 0xFFFFFFFF, true);
        else if (unread) {
            // Shadowed as the font shadows white text.
            dot(graphics, x + 1, middle - 1, 0xFF3F3F3F);
            dot(graphics, x, middle - 2, 0xFFFFFFFF);
        }
    }

    /** The unread mark: a 4x4 dot with its corners cut. */
    static void dot(GuiGraphics graphics, int x, int y, int color) {
        graphics.fill(x + 1, y, x + 3, y + 4, color);
        graphics.fill(x, y + 1, x + 1, y + 3, color);
        graphics.fill(x + 3, y + 1, x + 4, y + 3, color);
    }

    /** A "+N" cell standing in for folded faces. */
    private static void more(GuiGraphics graphics, int y, int count) {
        var font = Minecraft.getInstance().font;
        outline(graphics, EDGE, y, 0x66FFFFFF);
        String more = "+" + count;
        graphics.drawString(font, more, EDGE + (CELL - font.width(more)) / 2 + 1, y + 5, 0xFFDDDDDD, true);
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

    /** A pixel drawn at an offset from a mark's corner. */
    interface Pixel { void at(int x, int y); }

    /** The idle script's mark, seven pixels square: the face's crawling dashes in miniature. */
    static void scriptMark(long now, Pixel pixel) {
        for (int i = 0; i < 24; i++) if (dash(i, now)) { int[] point = perimeter(i, 6); pixel.at(point[0], point[1]); }
    }

    interface Shade { void at(int x, int y, int alpha); }

    /** The working mark, the same square: the face's circling border in miniature. */
    static void workingMark(long now, Shade pixel) {
        int head = (int) (now / 80 % 24);
        for (int i = 0; i < 24; i++) {
            int behind = Math.floorMod(head - i, 24);
            int[] point = perimeter(i, 6);
            pixel.at(point[0], point[1], behind < 10 ? 255 - behind * 14 : 110);
        }
    }

    /** Whether a border's pixel is lit while an idle script runs: two on, two off, crawling clockwise. */
    private static boolean dash(int i, long now) { return Math.floorMod(i - (int) (now / 180), 4) < 2; }

    /** One face as the strip draws it; the sidebar draws its faces with this too, so they line up exactly. */
    static void face(GuiGraphics graphics, AgentPortraits portraits, String body, String activity, int color, JsonObject vitals, int x, int y, long now) {
        int rgb = color & 0xFFFFFF;
        // The border pixel by pixel, drawn together rather than a draw each.
        graphics.drawManaged(() -> {
            if (activity.equals("working")) {
                int head = (int) (now / 40 % PERIMETER);
                for (int i = 0; i < PERIMETER; i++) {
                    int behind = Math.floorMod(head - i, PERIMETER);
                    int alpha = behind < 10 ? 255 - behind * 20 : 64;
                    int[] point = perimeter(i, CELL - 1);
                    graphics.fill(x + point[0], y + point[1], x + point[0] + 1, y + point[1] + 1, alpha << 24 | rgb);
                }
            } else if (activity.equals("scripted")) {
                for (int i = 0; i < PERIMETER; i++) {
                    int[] point = perimeter(i, CELL - 1);
                    graphics.fill(x + point[0], y + point[1], x + point[0] + 1, y + point[1] + 1, (dash(i, now) ? 255 : 64) << 24 | rgb);
                }
            } else {
                outline(graphics, x, y, 0xFF000000 | rgb);
            }
        });
        var icon = faceIcon(body);
        if (icon == null) portraits.render(graphics, body, x + 1, y + 1, CELL - 2);
        else {
            graphics.fill(x + 1, y + 1, x + CELL - 1, y + CELL - 1, 0xFF111719);
            graphics.blit(icon, x + 1, y + 1, CELL - 2, CELL - 2, 0, 0, 8, 8, 8, 8);
        }
        graphics.drawManaged(() -> vitals(graphics, vitals, x, y));
    }

    private static final Map<String, Optional<ResourceLocation>> FACE_ICONS = new HashMap<>();

    /** A body's 8x8 face icon, or null for a body without one. */
    private static ResourceLocation faceIcon(String body) {
        return FACE_ICONS.computeIfAbsent(body, key -> {
            var id = ResourceLocation.tryParse(key);
            if (id == null) return Optional.empty();
            var icon = ResourceLocation.fromNamespaceAndPath("too_many_agents", "textures/gui/mob_face/" + id.getPath() + ".png");
            return Minecraft.getInstance().getResourceManager().getResource(icon).map(found -> icon);
        }).orElse(null);
    }

    /** A mortal body's food as the face's bottom edge, with its health just above. */
    private static void vitals(GuiGraphics graphics, JsonObject vitals, int x, int y) {
        if (!vitals.has("health")) return;
        float health = vitals.get("health").getAsFloat() / Math.max(1, vitals.get("maxHealth").getAsFloat());
        float food = vitals.get("food").getAsFloat() / 20;
        graphics.fill(x, y + CELL - 2, x + CELL, y + CELL, 0xFF1A1A1A);
        graphics.fill(x, y + CELL - 2, x + Math.round(CELL * Math.clamp(health, 0, 1)), y + CELL - 1, 0xFFE0413A);
        graphics.fill(x, y + CELL - 1, x + Math.round(CELL * Math.clamp(food, 0, 1)), y + CELL, 0xFFD39B4A);
    }

    /** Two darker cells behind a face, standing for the child threads folded under it. */
    static void stack(GuiGraphics graphics, int color, int x, int y) {
        int dim = 0xFF000000 | (color >> 17 & 0x7F) << 16 | (color >> 9 & 0x7F) << 8 | (color >> 1 & 0x7F);
        for (int offset = 4; offset > 0; offset -= 2) {
            graphics.fill(x + offset, y + offset, x + offset + CELL, y + offset + CELL, 0xFF1A1A1A);
            outline(graphics, x + offset, y + offset, dim);
        }
    }

    /** Clockwise from the top-left corner around a square's one-pixel border, side + 1 pixels across. */
    private static int[] perimeter(int i, int side) {
        if (i < side) return new int[] {i, 0};
        if (i < 2 * side) return new int[] {side, i - side};
        if (i < 3 * side) return new int[] {side - (i - 2 * side), side};
        return new int[] {0, side - (i - 3 * side)};
    }

    private static void outline(GuiGraphics graphics, int x, int y, int color) {
        graphics.fill(x, y, x + CELL, y + 1, color);
        graphics.fill(x, y + CELL - 1, x + CELL, y + CELL, color);
        graphics.fill(x, y + 1, x + 1, y + CELL - 1, color);
        graphics.fill(x + CELL - 1, y + 1, x + CELL, y + CELL - 1, color);
    }
}
