package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeCocoa;
import org.lwjgl.system.JNI;
import org.lwjgl.system.macosx.ObjCRuntime;

/**
 * Answer agents without leaving the game. Tap the agent key for the agent that most needs you, or hold it
 * and press a number or scroll; hold it and right-click a block to spawn an agent there, or hit an agent twice to archive it. In the
 * chats, holding it turns letters and numbers into commands. The card sits beside
 * the agent's face as a speech bubble and takes only the keys it uses, so you can keep walking. A one-line pill
 * pops out when an agent starts wanting you.
 */
public final class AgentQuickCard {
    private static final int WIDTH = 200, PAD_X = 5, PAD_Y = 4, LINE = 10, FOLD = 5, MARGIN = 6, HINT_LINE = 12, HINT_GAP = 8;
    private static final int WHITE = 0xFFFFFFFF, MUTED = 0xFFB0B0B0;
    // Minecraft's gold: the border of a bubble whose agent is waiting on you.
    static final int GOLD = 0xFFFFAA00;
    private static final long TAP_MS = 300, RESULT_MS = 700, PILL_MS = 4000;
    private static AgentQuickCard instance;

    private final Supplier<? extends AgentUiAccess> access;
    private final AgentAvatars avatars;
    private final AgentLocator locator;
    private final KeyMapping chatKey, talkKey;
    private final KeyMapping key = new KeyMapping("Agent key", KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_ALT, "Too Many Agents");

    // The agent key in game: a tap, or held while choosing with numbers or the scroll wheel.
    private boolean held, other;
    // The agent key as it was pressed, until it's released; screens included. A key rebound while held no longer counts.
    private InputConstants.Key down;
    // Whether another key went down while it was held, which on a Mac may have started an accent.
    private boolean chorded;
    // Archiving takes X twice: the first press arms it for this agent, until another key or a few seconds pass.
    private long pressedAt;
    private String choosing;

    // The open card.
    private String open;
    // The agent whose card made way for your voice, kept on the strip while it hears you.
    private String talking;
    // What answering the open request came to, shown a moment before the card moves on.
    private String result;
    private long resultAt;

    // The pill: who, what, and until when.
    private String pill, pillText;
    private long pillUntil;
    private final Map<String, String> activities = new HashMap<>();
    private boolean primed;
    private int ticks;

    public AgentQuickCard(IEventBus modBus, Supplier<? extends AgentUiAccess> access, AgentAvatars avatars, AgentLocator locator, KeyMapping chatKey, KeyMapping talkKey) {
        this.access = access;
        this.avatars = avatars;
        this.locator = locator;
        this.chatKey = chatKey;
        this.talkKey = talkKey;
        instance = this;
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key));
        modBus.addListener((RegisterGuiLayersEvent event) -> event.registerAbove(VanillaGuiLayers.CHAT,
            ResourceLocation.fromNamespaceAndPath("too_many_agents", "agent_quick_card"), (graphics, tick) -> render(graphics)));
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::scroll);
        NeoForge.EVENT_BUS.addListener(this::use);
        NeoForge.EVENT_BUS.addListener(this::mouse);
    }

    /** You started talking with a card open: its agent hears you, and the card closes for your voice to show beside its face. Null when none is open. */
    public static String talk() {
        if (instance == null || instance.open == null) return null;
        String id = instance.open;
        instance.close();
        instance.talking = id;
        return id;
    }

    /** Called before Minecraft handles a key; true keeps the key from the game. */
    public static boolean keyPress(long window, int key, int scanCode, int action, int modifiers) {
        return instance != null && instance.key(window, key, scanCode, action, modifiers);
    }

    /** Sees every key, before anything can take it, so a release is never missed. */
    public static void track(long window, int key, int scanCode, int action) {
        if (instance == null || window != Minecraft.getInstance().getWindow().getWindow()) return;
        if (instance.key.matches(key, scanCode)) {
            if (action == GLFW.GLFW_PRESS) instance.chorded = false;
            if (action == GLFW.GLFW_RELEASE && instance.chorded) dropAccent(window);
            instance.down = action == GLFW.GLFW_RELEASE ? null : instance.key.getKey();
        } else if (action == GLFW.GLFW_PRESS && down()) instance.chorded = true;
    }

    /**
     * On a Mac, Option with N, E, I, U or ` starts an accent for the next letter: Option-U then A types ä. A key pressed
     * with the agent key was a command, so its accent is dropped when the agent key goes up.
     */
    private static void dropAccent(long window) {
        if (!Minecraft.ON_OSX) return;
        long send = ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend");
        long view = JNI.invokePPP(GLFWNativeCocoa.glfwGetCocoaWindow(window), ObjCRuntime.sel_getUid("contentView"), send);
        long input = view == 0 ? 0 : JNI.invokePPP(view, ObjCRuntime.sel_getUid("inputContext"), send);
        if (input != 0) JNI.invokePPV(input, ObjCRuntime.sel_getUid("discardMarkedText"), send);
    }

    /** Whether the agent key is held, in game or in a screen. Any key can be bound; while it's held it types nothing in the chats. */
    public static boolean down() { return instance != null && instance.key.getKey().equals(instance.down); }

    /** The agent key's name for a key cap: Option's symbol on a Mac, else as bound; blank when unbound. */
    public static String keyName() {
        if (instance == null || instance.key.isUnbound()) return "";
        var bound = instance.key.getKey();
        boolean alt = bound.getType() == InputConstants.Type.KEYSYM && (bound.getValue() == GLFW.GLFW_KEY_LEFT_ALT || bound.getValue() == GLFW.GLFW_KEY_RIGHT_ALT);
        return alt ? Minecraft.ON_OSX ? KeyBadge.OPTION : "Alt" : instance.key.getTranslatedKeyMessage().getString();
    }

    // --- input

    private boolean key(long window, int code, int scanCode, int action, int modifiers) {
        var client = Minecraft.getInstance();
        if (window != client.getWindow().getWindow() || !playing()) return false;
        if (key.matches(code, scanCode)) {
            quickKey(action);
            return false;
        }
        if (action == GLFW.GLFW_RELEASE) return false;
        int slot = hotbarSlot(client, code, scanCode);
        // Other keys, like walking, pass through while the agent key is down; only a number makes it more than a tap.
        if (held) {
            if (slot < 0) return false;
            other = true;
            var faces = avatars.numbered();
            if (action == GLFW.GLFW_PRESS && slot < faces.size()) { choosing = null; show(faces.get(slot)); }
            return true;
        }
        if (open == null) return false;
        if (code == GLFW.GLFW_KEY_ESCAPE) { close(); return true; }
        if (code == GLFW.GLFW_KEY_LEFT || code == GLFW.GLFW_KEY_RIGHT) { show(step(open, code == GLFW.GLFW_KEY_RIGHT ? 1 : -1)); return true; }
        if (code == GLFW.GLFW_KEY_TAB) { nextWaiting((modifiers & GLFW.GLFW_MOD_SHIFT) != 0 ? -1 : 1); return true; }
        if (code == GLFW.GLFW_KEY_R && finished(access.get().snapshot(open))) { markRead(); return true; }
        var request = request(access.get().snapshot(open));
        boolean enter = code == GLFW.GLFW_KEY_ENTER || code == GLFW.GLFW_KEY_KP_ENTER;
        if (request != null && request.sending() || result != null) return enter || slot >= 0;
        // The chat key replies, or writes the answer when the question asks for one.
        if (client.options.keyChat.matches(code, scanCode)) { compose(request != null && request.writing()); return true; }
        if (request == null) {
            if (enter) compose(false);
            return enter;
        }
        var choices = request.choices();
        if (slot >= 0 && !choices.isEmpty()) {
            if (slot < choices.size()) pick(request, choices.get(slot));
            return true;
        }
        if (enter) { request.next(); return true; }
        if (code == GLFW.GLFW_KEY_BACKSPACE && request.canGoBack()) { request.back(); return true; }
        return false;
    }

    /** The agent key may be a mouse button, which Minecraft would only count as clicks. */
    private void mouse(InputEvent.MouseButton.Pre event) {
        if (!key.matchesMouse(event.getButton())) return;
        down = event.getAction() == GLFW.GLFW_RELEASE ? null : key.getKey();
        if (playing()) quickKey(event.getAction());
    }

    /** In game with agents; otherwise the agent key lets go. */
    private boolean playing() {
        var client = Minecraft.getInstance();
        if (client.level != null && client.screen == null && access.get() != null) return true;
        held = false;
        choosing = null;
        return false;
    }

    private void quickKey(int action) {
        long now = System.currentTimeMillis();
        if (action == GLFW.GLFW_PRESS) { held = true; other = false; pressedAt = now; }
        else if (action == GLFW.GLFW_RELEASE && held) {
            held = false;
            if (choosing != null) { show(choosing); choosing = null; }
            // Losing the window, as Alt-Tab does, lets go of the key without it being a tap.
            else if (!other && now - pressedAt < TAP_MS && Minecraft.getInstance().isWindowActive()) tap();
        }
    }

    /** The agent the card is open on, which the chat key opens instead of the selected one. */
    public static String openAgent() { return instance == null ? null : instance.open; }

    private static int hotbarSlot(Minecraft client, int code, int scanCode) {
        var slots = client.options.keyHotbarSlots;
        for (int i = 0; i < slots.length; i++) if (slots[i].matches(code, scanCode)) return i;
        return -1;
    }

    private void scroll(InputEvent.MouseScrollingEvent event) {
        var client = Minecraft.getInstance();
        // Without the agent key the wheel stays the hotbar's, even with a card open.
        if (client.screen != null || client.level == null || !held) return;
        event.setCanceled(true);
        int direction = event.getScrollDeltaY() > 0 ? -1 : 1;
        other = true;
        String from = choosing != null ? choosing : open != null ? open : first();
        choosing = from == null ? null : choosing == null && open == null ? from : step(from, direction);
    }

    /** The agent key + right-click a block within reach spawns an agent there instead of using the held item. A hit counts as using the key too: it may archive an agent. */
    private void use(InputEvent.InteractionKeyMappingTriggered event) {
        var client = Minecraft.getInstance();
        var current = access.get();
        if (!held || client.screen != null || current == null) return;
        if (event.isAttack()) other = true;
        if (!event.isUseItem()) return;
        event.setCanceled(true);
        event.setSwingHand(false);
        other = true;
        choosing = null;
        close();
        var spot = SpawnGhost.inReach();
        if (spot != null && AgentModels.bbConnected(current)) SpawnGhost.place(InventoryAgents.projectSettings("world"), spot);
    }

    // --- navigation

    /** Opens the agent that most needs you; the rest open with the agent key and a number, or the agent key and scroll. */
    private void tap() {
        if (open != null) { close(); return; }
        var waiting = waiting();
        if (!waiting.isEmpty()) show(waiting.getFirst());
    }

    /** Where the agent key and scroll starts: the agent that most needs you, else the top of the strip. */
    private String first() {
        var waiting = waiting();
        if (!waiting.isEmpty()) return waiting.getFirst();
        var order = avatars.order();
        return order.isEmpty() ? null : order.getFirst();
    }

    /** Agents that want you, the one that most needs you first. */
    private List<String> waiting() {
        var current = access.get();
        if (current == null) return List.of();
        var rows = new ArrayList<JsonObject>();
        // Not child threads folded under a collapsed parent.
        var shown = avatars.order();
        for (var value : current.worldAgents()) {
            var agent = value.getAsJsonObject();
            if (AgentModels.text(agent, "activity").equals("wants_you") && shown.contains(AgentModels.text(agent, "id"))) rows.add(agent);
        }
        rows.sort(AgentOrder.NEEDS_YOU);
        return rows.stream().map(agent -> AgentModels.text(agent, "id")).toList();
    }

    private void nextWaiting(int direction) {
        var waiting = waiting();
        // With nobody waiting, Tab steps through everyone in strip order.
        if (waiting.isEmpty()) { show(step(open, direction)); return; }
        int at = waiting.indexOf(open);
        String next = at < 0 ? waiting.getFirst() : waiting.get(Math.floorMod(at + direction, waiting.size()));
        if (!next.equals(open)) show(next);
    }

    private String step(String from, int direction) {
        var order = avatars.order();
        if (order.isEmpty()) return from;
        int at = order.indexOf(from);
        // Stops at either end rather than wrapping around.
        return order.get(Math.clamp((at < 0 ? 0 : at) + direction, 0, order.size() - 1));
    }

    private void show(String id) {
        if (id == null) return;
        if (!id.equals(open)) leave();
        open = id;
        if (id.equals(pill)) pill = null;
    }

    private void close() {
        leave();
        open = null;
    }

    /** Clears a finished agent from what wants you, then moves on to the next one, if any. */
    private void markRead() {
        String id = open;
        access.get().markRead(id, 0);
        var rest = waiting().stream().filter(other -> !other.equals(id)).toList();
        if (rest.isEmpty()) close(); else show(rest.getFirst());
    }

    /** Finished with a reply you haven't read, rather than blocked on you. */
    private static boolean finished(JsonObject agent) {
        return AgentModels.text(agent, "activity").equals("wants_you") && !AgentOrder.blocked(agent);
    }

    /** A glance isn't reading: a finished reply stays unread until you answer it or open the full chat. */
    private void leave() {
        result = null;
    }

    // --- requests

    /** The approval or question the agent waits on, shared with its chat; null when there's none. */
    private AgentRequest request(JsonObject agent) {
        var interaction = AgentInteractions.pending(agent);
        return interaction == null ? null : AgentRequest.of(interaction, this::respond, () -> {});
    }

    private void pick(AgentRequest request, AgentRequest.Choice choice) {
        request.pick(choice);
        // Other is written in the agent's composer, which shows the same question.
        if (choice.label().equals("Other") && request.writing()) compose(true);
    }

    /** Sends a resolution; once it lands, the card says how it went and moves on. */
    private CompletableFuture<Void> respond(JsonObject interaction, JsonObject resolution) {
        String id = open;
        String done = !resolution.has("decision") ? "Answered" : AgentModels.text(resolution, "decision").equals("deny") ? "Denied" : "Allowed";
        return AgentInteractions.respond(access.get(), id, interaction, resolution).thenRun(() -> Minecraft.getInstance().execute(() -> {
            if (!id.equals(open)) return;
            result = done;
            resultAt = System.currentTimeMillis();
        }));
    }

    /**
     * The agent's composer under the card, over the world; answering, it opens writing the answer to the agent's question. Esc
     * comes back to the card, and a sent message closes both.
     */
    private void compose(boolean answering) {
        String id = open;
        // Open after this input poll, so the character of the key that opened it isn't typed into the box.
        var client = Minecraft.getInstance();
        client.tell(() -> client.setScreen(new AgentComposerScreen(id, answering, () -> { if (id.equals(open)) close(); })));
    }

    /** While the card's composer is open, it takes the choices; the card keeps what the agent said. */
    private boolean composing() {
        return Minecraft.getInstance().screen instanceof AgentComposerScreen composer && composer.agentId().equals(open);
    }

    // --- tick

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        while (key.consumeClick()) {}
        var current = access.get();
        if (client.level == null || current == null) { open = null; choosing = null; pill = null; held = false; activities.clear(); primed = false; avatars.quick(null, false, false, false); return; }
        if (open != null && !AgentAvatars.visibleOver(client.screen)) close();
        if (open != null && AgentModels.text(current.snapshot(open), "status").equals("unavailable")) close();
        if (result != null && System.currentTimeMillis() - resultAt > RESULT_MS) {
            String done = open;
            leave();
            var next = waiting().stream().filter(id -> !id.equals(done)).findFirst().orElse(null);
            if (next != null) show(next);
            else open = null;
        }
        if (pill != null && System.currentTimeMillis() > pillUntil) pill = null;
        // The card leaves the locate key to the game, so a mouse button bound to it works too.
        while (locator.key.consumeClick()) {
            if (open == null) locator.stop();
            else if (AgentLocator.locatable(current.snapshot(open))) {
                // Locating is for going to look, so the card gets out of the way.
                locator.toggle(open);
                close();
            }
        }
        if (talking != null && !talking.equals(OverheadAgentCards.listeningAgent())) talking = null;
        avatars.quick(choosing != null ? choosing : open != null ? open : pill != null ? pill : talking, choosing != null, held, open != null || choosing != null);
        if (ticks++ % 5 == 0) watch(current);
    }

    /** Pop a pill when an agent starts wanting you. */
    private void watch(AgentUiAccess current) {
        var seen = new HashMap<String, String>();
        for (var value : current.worldAgents()) {
            var agent = value.getAsJsonObject();
            String id = AgentModels.text(agent, "id"), activity = AgentModels.text(agent, "activity");
            seen.put(id, activity);
            if (primed && activity.equals("wants_you") && !"wants_you".equals(activities.get(id)) && !id.equals(open)) {
                pill = id;
                pillText = reason(agent);
                pillUntil = System.currentTimeMillis() + PILL_MS;
            }
        }
        activities.clear();
        activities.putAll(seen);
        primed = true;
    }

    private static String reason(JsonObject agent) {
        var interaction = AgentInteractions.pending(agent);
        if (interaction != null) return AgentInteractions.kind(interaction).equals("approval") ? "needs approval" : "has a question";
        return AgentModels.text(agent, "status").equals("error") ? "stopped with an error" : "finished";
    }

    // --- drawing

    private void render(GuiGraphics graphics) {
        var client = Minecraft.getInstance();
        var current = access.get();
        if (current == null || client.options.hideGui || client.player == null || !AgentAvatars.visibleOver(client.screen)) return;
        if (open != null) card(graphics, client.font, current.snapshot(open));
        else if (pill != null && avatars.center(pill) >= 0) {
            var agent = current.snapshot(pill);
            String name = AgentModels.text(agent, "name");
            int x0 = AgentAvatars.right(), center = avatars.center(pill);
            int x1 = x0 + PAD_X * 2 + client.font.width(name + " " + pillText) - 1;
            bubble(graphics, x0, center - 6, x1, center + 6, center - 3, 0, AgentInteractions.pending(agent) != null ? GOLD : WHITE);
            graphics.drawString(client.font, name, x0 + PAD_X, center - 4, WHITE, true);
            graphics.drawString(client.font, pillText, x0 + PAD_X + client.font.width(name + " "), center - 4, MUTED, true);
        }
    }

    private void card(GuiGraphics graphics, Font font, JsonObject agent) {
        int x0 = AgentAvatars.right(), width = Math.min(WIDTH, graphics.guiWidth() - x0 - MARGIN), inner = width - PAD_X * 2;
        boolean composing = composing();
        var request = request(agent);
        // While its composer is open, the composer shows the request; the card keeps what's asked.
        var choices = request == null || request.sending() || result != null || composing ? List.<AgentRequest.Choice>of() : request.choices();
        int labelX = KeyBadge.width("9") + 4;

        // Measure first, so the bubble fits on screen and its tail still points at the face.
        var said = request != null ? request.line() : spoken(agent);
        var body = font.split(Component.literal(body(agent, said)), inner);
        var note = request == null || request.note() == null || composing ? List.<FormattedCharSequence>of() : font.split(Component.literal(request.note()), inner);
        var rows = new ArrayList<List<FormattedCharSequence>>();
        for (var choice : choices) {
            var lines = new ArrayList<>(font.split(Component.literal(choice.label()), inner - labelX - (choice.checked() ? 10 : 0)));
            if (!choice.description().isBlank()) lines.addAll(font.split(Component.literal(choice.description()), inner - labelX).stream().limit(2).toList());
            rows.add(lines);
        }
        String status = result != null ? result : request == null ? null : request.sending() ? "Sending…" : request.error();
        var footer = composing ? List.<List<Hint>>of() : lines(font, hints(request, choices, agent), inner);
        int height = PAD_Y + LINE + 2 + (body.size() + note.size()) * LINE + rows.stream().mapToInt(lines -> lines.size() * LINE + 1).sum()
            + (rows.isEmpty() ? 0 : 3) + (status != null ? LINE + 2 : 0) + (footer.isEmpty() ? 0 : 4 + footer.size() * HINT_LINE) + PAD_Y;
        int center = avatars.center(open);
        if (center < 0) center = 28 + 9;
        int y0 = Math.clamp(center - 12, MARGIN, Math.max(MARGIN, graphics.guiHeight() - height - MARGIN)), y1 = y0 + height;
        bubble(graphics, x0, y0, x0 + width, y1, Math.clamp(center - 3, y0 + 1, y1 - 7), said.more() ? FOLD : 0, request != null ? GOLD : WHITE);

        int x = x0 + PAD_X, y = y0 + PAD_Y;
        String name = AgentModels.text(agent, "name"), project = AgentModels.text(agent, "projectName");
        String state = request != null ? request.heading().toLowerCase(java.util.Locale.ROOT) : state(agent);
        graphics.drawString(font, name, x, y, WHITE, true);
        int projectX = x + font.width(name) + 6, stateX = x0 + width - PAD_X - font.width(state);
        if (!project.isBlank() && projectX < stateX - 12)
            graphics.drawString(font, font.plainSubstrByWidth(project, stateX - projectX - 6), projectX, y, 0xFF000000 | toomanyagents.ProjectColor.rgb(AgentModels.text(agent, "projectColor")), true);
        graphics.drawString(font, state, stateX, y, MUTED, true);
        y += LINE + 2;
        for (var line : body) { graphics.drawString(font, line, x, y, WHITE, true); y += LINE; }
        for (var line : note) { graphics.drawString(font, line, x, y, MUTED, true); y += LINE; }
        if (!rows.isEmpty()) y += 3;
        for (int i = 0; i < rows.size(); i++) {
            var lines = rows.get(i);
            if (i < 9) KeyBadge.draw(graphics, String.valueOf(i + 1), x, y - 1);
            for (int j = 0; j < lines.size(); j++) graphics.drawString(font, lines.get(j), x + labelX, y + j * LINE, j == 0 ? WHITE : MUTED, true);
            if (choices.get(i).checked()) graphics.drawString(font, "✔", x0 + width - PAD_X - font.width("✔"), y, WHITE, true);
            y += lines.size() * LINE + 1;
        }
        if (status != null) { graphics.drawString(font, font.plainSubstrByWidth(status, inner), x, y + 2, request != null && status.equals(request.error()) ? 0xFFFFAAAA : MUTED, true); y += LINE + 2; }
        if (footer.isEmpty()) return;
        y += 2;
        graphics.fill(x, y, x0 + width - PAD_X, y + 1, 0x60FFFFFF);
        y += 2;
        for (var line : footer) {
            int at = x;
            for (var hint : line) {
                at += KeyBadge.draw(graphics, hint.key(), at, y + 1) + 3;
                graphics.drawString(font, hint.label(), at, y + 2, MUTED, true);
                at += font.width(hint.label()) + HINT_GAP;
            }
            y += HINT_LINE;
        }
    }

    /** What the agent said in its turn, as overhead says it. */
    private static toomanyagents.Speech.Line spoken(JsonObject agent) {
        var speech = AgentModels.object(agent, "speech");
        return toomanyagents.Speech.said(AgentModels.text(speech, "kind"), AgentModels.text(speech, "text"));
    }

    private static String body(JsonObject agent, toomanyagents.Speech.Line said) {
        if (!said.text().isBlank()) return said.text();
        String error = AgentModels.text(agent, "error");
        if (AgentModels.text(agent, "status").equals("error")) return error.isBlank() ? "Stopped with an error." : error;
        return AgentModels.fullTask(agent);
    }

    private static String state(JsonObject agent) {
        return switch (AgentModels.text(agent, "activity")) {
            case "wants_you" -> reason(agent);
            case "working" -> "working";
            default -> AgentModels.held(agent) ? "waiting" : "idle";
        };
    }

    private record Hint(String key, String label) {}

    private List<Hint> hints(AgentRequest request, List<AgentRequest.Choice> choices, JsonObject agent) {
        var hints = new ArrayList<Hint>();
        // Questions move on with Enter once answered, and back with Backspace.
        if (request != null && request.ready() && !choices.isEmpty()) hints.add(new Hint("↵", request.last() ? "submit" : "next"));
        if (request != null && request.canGoBack() && !choices.isEmpty()) hints.add(new Hint("⌫", "back"));
        String chat = Minecraft.getInstance().options.keyChat.getTranslatedKeyMessage().getString();
        hints.add(new Hint(chat, request != null && request.writing() ? "answer" : choices.isEmpty() ? "reply" : "say something else"));
        if (!talkKey.isUnbound()) hints.add(new Hint(talkKey.getTranslatedKeyMessage().getString(), "talk"));
        hints.add(new Hint(chatKey.getTranslatedKeyMessage().getString(), "chat"));
        if (finished(agent)) hints.add(new Hint("R", "mark read"));
        if (!locator.key.isUnbound() && AgentLocator.locatable(agent))
            hints.add(new Hint(locator.key.getTranslatedKeyMessage().getString(), open.equals(locator.target()) ? "stop locating" : "locate"));
        hints.add(new Hint("Tab", "next"));
        hints.add(new Hint("Esc", "close"));
        return hints;
    }

    /** Hints in lines that fit the width, each a key badge and what it does. */
    private static List<List<Hint>> lines(Font font, List<Hint> hints, int width) {
        var lines = new ArrayList<List<Hint>>();
        var line = new ArrayList<Hint>();
        int used = 0;
        for (var hint : hints) {
            int hintWidth = KeyBadge.width(hint.key()) + 3 + font.width(hint.label());
            if (!line.isEmpty() && used + HINT_GAP + hintWidth > width) { lines.add(line); line = new ArrayList<>(); used = 0; }
            used += (line.isEmpty() ? 0 : HINT_GAP) + hintWidth;
            line.add(hint);
        }
        if (!line.isEmpty()) lines.add(line);
        return lines;
    }

    /** The mod's speech bubble: a text background, a border without corners, and a stepped tail pointing left. */
    static void bubble(GuiGraphics graphics, int x0, int y0, int x1, int y1, int tail, int fold, int border) {
        frame(graphics, x0, y0, x1, y1, fold, border);
        graphics.fill(x0 - 3, tail, x0 - 1, tail + 6, border);
        graphics.fill(x0 - 5, tail, x0 - 3, tail + 4, border);
        graphics.fill(x0 - 7, tail, x0 - 5, tail + 2, border);
    }

    /** The bubble without its tail, its bottom right corner folded over when there's more to read in chat. */
    static void frame(GuiGraphics graphics, int x0, int y0, int x1, int y1, int fold, int border) {
        // Darker than the in-world bubble, like vanilla chat, so it reads over a bright sky.
        int background = Minecraft.getInstance().options.getBackgroundColor(0.5F);
        graphics.fill(x0, y0, x1, y1 - fold, background);
        graphics.fill(x0, y1 - fold, x1 - fold, y1, background);
        graphics.fill(x0, y0 - 1, x1, y0, border);
        graphics.fill(x0, y1, x1 - fold, y1 + 1, border);
        graphics.fill(x0 - 1, y0, x0, y1, border);
        graphics.fill(x1, y0, x1 + 1, y1 - fold, border);
        for (int row = 0; row <= fold && fold > 0; row++) graphics.fill(x1 - fold, y1 - fold + row, x1 + 1 - row, y1 - fold + row + 1, border);
    }

    // --- diagnostics

    public JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("open", open);
        result.addProperty("choosing", choosing);
        result.addProperty("held", held);
        result.addProperty("down", down());
        result.addProperty("pill", pill);
        result.addProperty("result", this.result);
        var waiting = new JsonArray();
        waiting().forEach(waiting::add);
        result.add("waiting", waiting);
        result.add("locate", locator.diagnostics());
        var request = open == null ? null : request(access.get().snapshot(open));
        if (request != null) {
            var choices = new JsonArray();
            request.choices().forEach(choice -> choices.add(choice.label()));
            result.add("choices", choices);
            result.addProperty("sending", request.sending());
            result.addProperty("failure", request.error());
        }
        return result;
    }

    /** Whether the agent key is held in game. */
    static boolean held() { return instance != null && instance.held; }

    /** While the agent key is held in game, the access a right-click would spawn with. */
    static AgentUiAccess spawnAccess() { return instance != null && instance.held ? instance.access.get() : null; }

    public static JsonObject currentDiagnostics() { return instance == null ? new JsonObject() : instance.diagnostics(); }
}
