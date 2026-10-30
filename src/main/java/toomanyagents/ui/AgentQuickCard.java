package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

/**
 * Answer agents without leaving the game. Tap the quick key for the agent that most needs you, or hold it
 * and press a number or scroll; hold it and right-click a block to spawn an agent there. The card sits beside
 * the agent's face as a speech bubble and takes only the keys it uses, so you can keep walking. A one-line pill
 * pops out when an agent starts wanting you.
 */
public final class AgentQuickCard {
    private static final int WIDTH = 200, PAD_X = 5, PAD_Y = 4, LINE = 10, BODY_LINES = 6, MARGIN = 6;
    private static final int WHITE = 0xFFFFFFFF, MUTED = 0xFFB0B0B0, HIGHLIGHT = 0x30FFFFFF;
    private static final long TAP_MS = 300, RESULT_MS = 700, PILL_MS = 4000, ARCHIVE_MS = 3000;
    private static final String TYPE = "Type something.", SUBMIT = "Submit";
    private static AgentQuickCard instance;

    private final Supplier<? extends AgentUiAccess> access;
    private final AgentAvatars avatars;
    private final AgentLocator locator;
    private final KeyMapping chatKey;
    private final KeyMapping key = new KeyMapping("Quick actions", KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_GRAVE_ACCENT, "Too Many Agents");

    // The quick key: a tap, or held while choosing with numbers or the scroll wheel.
    private boolean held, other;
    // Archiving takes X twice: the first press arms it for this agent, until another key or a few seconds pass.
    private String archiving;
    private long archivingAt;
    private long pressedAt;
    private String choosing;

    // The open card.
    private String open;
    private int highlight;
    private String failure, result;
    private long resultAt;
    private boolean busy;
    // Answers to a question interaction, gathered one question at a time.
    private String answering;
    private int question;
    private JsonObject answers = new JsonObject();
    private final Set<String> picked = new LinkedHashSet<>();
    // Where the composer's text box goes, measured when the card was last drawn.
    private int inputX, inputY, inputWidth;

    // The pill: who, what, and until when.
    private String pill, pillText;
    private long pillUntil;
    private final Map<String, String> activities = new HashMap<>();
    private boolean primed;
    private int ticks;

    private record Choice(String label, String detail, Runnable pick) {}

    public AgentQuickCard(IEventBus modBus, Supplier<? extends AgentUiAccess> access, AgentAvatars avatars, AgentLocator locator, KeyMapping chatKey) {
        this.access = access;
        this.avatars = avatars;
        this.locator = locator;
        this.chatKey = chatKey;
        instance = this;
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key));
        modBus.addListener((RegisterGuiLayersEvent event) -> event.registerAbove(VanillaGuiLayers.CHAT,
            ResourceLocation.fromNamespaceAndPath("too_many_agents", "agent_quick_card"), (graphics, tick) -> render(graphics)));
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::scroll);
        NeoForge.EVENT_BUS.addListener(this::use);
        NeoForge.EVENT_BUS.addListener(this::mouse);
    }

    /** Called before Minecraft handles a key; true keeps the key from the game. */
    public static boolean keyPress(long window, int key, int scanCode, int action, int modifiers) {
        return instance != null && instance.key(window, key, scanCode, action, modifiers);
    }

    // --- input

    private boolean key(long window, int code, int scanCode, int action, int modifiers) {
        var client = Minecraft.getInstance();
        if (window != client.getWindow().getWindow() || !playing()) return false;
        long now = System.currentTimeMillis();
        if (key.matches(code, scanCode)) {
            quickKey(action);
            return false;
        }
        if (action == GLFW.GLFW_RELEASE) return false;
        int slot = hotbarSlot(client, code, scanCode);
        // Other keys, like walking, pass through while the quick key is down; only a number makes it more than a tap.
        if (held) {
            if (slot < 0) return false;
            other = true;
            var faces = avatars.numbered();
            if (action == GLFW.GLFW_PRESS && slot < faces.size()) { choosing = null; show(faces.get(slot)); }
            return true;
        }
        if (open == null) return false;
        if (armed()) {
            archiving = null;
            if (code == GLFW.GLFW_KEY_X) archive();
            return true;
        }
        if (code == GLFW.GLFW_KEY_X && archivable(access.get().snapshot(open))) { archiving = open; archivingAt = now; return true; }
        if (code == GLFW.GLFW_KEY_ESCAPE) { close(); return true; }
        if (code == GLFW.GLFW_KEY_LEFT || code == GLFW.GLFW_KEY_RIGHT) { show(step(open, code == GLFW.GLFW_KEY_RIGHT ? 1 : -1)); return true; }
        if (code == GLFW.GLFW_KEY_TAB) { nextWaiting((modifiers & GLFW.GLFW_MOD_SHIFT) != 0 ? -1 : 1); return true; }
        if (code == GLFW.GLFW_KEY_R && finished(access.get().snapshot(open))) { markRead(); return true; }
        if (busy || result != null) return code == GLFW.GLFW_KEY_ENTER || code == GLFW.GLFW_KEY_KP_ENTER || slot >= 0;
        var choices = choices(access.get().snapshot(open));
        if (client.options.keyChat.matches(code, scanCode)) { compose(false); return true; }
        if (slot >= 0 && !choices.isEmpty()) { if (slot < choices.size()) choices.get(slot).pick().run(); return true; }
        if ((code == GLFW.GLFW_KEY_UP || code == GLFW.GLFW_KEY_DOWN) && !choices.isEmpty()) {
            highlight = Math.floorMod(highlight + (code == GLFW.GLFW_KEY_DOWN ? 1 : -1), choices.size());
            return true;
        }
        if (code == GLFW.GLFW_KEY_ENTER || code == GLFW.GLFW_KEY_KP_ENTER) {
            if (choices.isEmpty()) compose(false);
            else choices.get(Math.min(highlight, choices.size() - 1)).pick().run();
            return true;
        }
        return false;
    }

    /** The quick key may be a mouse button, which Minecraft would only count as clicks. */
    private void mouse(InputEvent.MouseButton.Pre event) {
        if (key.matchesMouse(event.getButton()) && playing()) quickKey(event.getAction());
    }

    /** In game with agents; otherwise the quick key lets go. */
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
            else if (!other && now - pressedAt < TAP_MS) tap();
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
        // Without the quick key the wheel stays the hotbar's, even with a card open.
        if (client.screen != null || client.level == null || !held) return;
        event.setCanceled(true);
        int direction = event.getScrollDeltaY() > 0 ? -1 : 1;
        other = true;
        String from = choosing != null ? choosing : open != null ? open : first();
        choosing = from == null ? null : choosing == null && open == null ? from : step(from, direction);
    }

    /** The quick key + right-click a block spawns an agent there instead of using the held item. */
    private void use(InputEvent.InteractionKeyMappingTriggered event) {
        var client = Minecraft.getInstance();
        var current = access.get();
        if (!held || !event.isUseItem() || client.screen != null || current == null) return;
        event.setCanceled(true);
        event.setSwingHand(false);
        other = true;
        choosing = null;
        close();
        if (SpawnGhost.lookedAt() != null && AgentModels.bbConnected(current)) InventoryAgents.spawn(InventoryAgents.projectSettings(""));
    }

    // --- navigation

    /** Opens the agent that most needs you; the rest open with the quick key and a number, or the quick key and scroll. */
    private void tap() {
        if (open != null) { close(); return; }
        var waiting = waiting();
        if (!waiting.isEmpty()) show(waiting.getFirst());
    }

    /** Where the quick key and scroll starts: the agent that most needs you, else the top of the strip. */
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

    private boolean armed() { return open != null && open.equals(archiving) && System.currentTimeMillis() - archivingAt < ARCHIVE_MS; }

    /** Like the chat's Archive button: an agent with a thread that isn't mid-turn. */
    private static boolean archivable(JsonObject agent) {
        return !AgentModels.text(agent, "threadId").isBlank() && !AgentModels.text(agent, "activity").equals("working");
    }

    /** Archives the agent and its BB thread, then moves on as marking read does. Restore lives in Mod settings. */
    private void archive() {
        String id = open;
        busy = true;
        failure = null;
        access.get().archiveConversation(id, true).whenComplete((unused, error) -> Minecraft.getInstance().execute(() -> {
            if (!id.equals(open)) return;
            busy = false;
            if (error != null) { failure = "Could not archive: " + AgentModels.error(error); return; }
            var rest = waiting().stream().filter(other -> !other.equals(id)).toList();
            if (rest.isEmpty()) close(); else show(rest.getFirst());
        }));
    }

    /** Finished with a reply you haven't read, rather than blocked on you. */
    private static boolean finished(JsonObject agent) {
        return AgentModels.text(agent, "activity").equals("wants_you") && !AgentOrder.blocked(agent);
    }

    /** A glance isn't reading: a finished reply stays unread until you answer it or open the full chat. */
    private void leave() {
        highlight = 0;
        failure = null;
        result = null;
        busy = false;
    }

    // --- choices

    private static JsonObject pending(JsonObject agent) {
        JsonObject first = null;
        for (var value : AgentModels.interactions(agent)) {
            var item = value.getAsJsonObject();
            if (!AgentModels.text(item, "status").equals("pending")) continue;
            if (AgentModels.text(AgentModels.object(item, "payload"), "kind").equals("approval")) return item;
            if (first == null) first = item;
        }
        return first;
    }

    private List<Choice> choices(JsonObject agent) {
        var interaction = pending(agent);
        if (interaction == null) return List.of();
        var payload = AgentModels.object(interaction, "payload");
        String kind = AgentModels.text(payload, "kind");
        var choices = new ArrayList<Choice>();
        if (kind.equals("approval")) {
            var decisions = AgentModels.array(payload, "availableDecisions");
            if (decisions.isEmpty()) for (String decision : new String[] {"allow_once", "allow_for_session", "deny"}) decisions.add(decision);
            for (var value : decisions) {
                String decision = value.getAsString();
                choices.add(new Choice(AgentInteractions.decisionLabel(decision), "", () ->
                    respond(interaction, AgentInteractions.approvalResolution(interaction, decision), decision.equals("deny") ? "Denied" : "Allowed")));
            }
        } else {
            var current = currentQuestion(interaction);
            if (current == null) return List.of();
            boolean multi = flag(current, "multiSelect");
            for (var value : AgentModels.array(current, "options")) {
                var option = value.getAsJsonObject();
                String optionValue = AgentModels.text(option, "value");
                String label = AgentModels.text(option, "label");
                choices.add(new Choice(multi ? (picked.contains(optionValue) ? "[x] " : "[ ] ") + label : label, AgentModels.text(option, "description"), () -> {
                    if (!multi) { answer(interaction, current, List.of(optionValue), null); return; }
                    if (!picked.remove(optionValue)) picked.add(optionValue);
                }));
            }
            if (flag(current, "allowFreeText") || AgentModels.array(current, "options").isEmpty()) choices.add(new Choice(TYPE, "", () -> compose(true)));
            if (multi) choices.add(new Choice(SUBMIT, "", () -> { if (!picked.isEmpty()) answer(interaction, current, List.copyOf(picked), null); }));
        }
        return choices;
    }

    private JsonObject currentQuestion(JsonObject interaction) {
        String id = AgentModels.text(interaction, "id");
        if (!id.equals(answering)) { answering = id; question = 0; answers = new JsonObject(); picked.clear(); }
        var questions = AgentInteractions.questions(interaction);
        return question < questions.size() ? questions.get(question).getAsJsonObject() : null;
    }

    private void answer(JsonObject interaction, JsonObject current, List<String> selected, String text) {
        var answer = new JsonObject();
        var values = new JsonArray();
        selected.forEach(values::add);
        answer.add("selected", values);
        if (text != null) answer.addProperty("freeText", text);
        answers.add(AgentModels.text(current, "id"), answer);
        question++;
        picked.clear();
        highlight = 0;
        if (question < AgentInteractions.questions(interaction).size()) return;
        respond(interaction, AgentInteractions.questionAnswer(interaction, answers), "Answered");
    }

    private void respond(JsonObject interaction, JsonObject resolution, String done) {
        String id = open;
        busy = true;
        failure = null;
        CompletableFuture<Void> operation;
        try { operation = AgentInteractions.respond(access.get(), id, interaction, resolution); }
        catch (RuntimeException error) { operation = CompletableFuture.failedFuture(error); }
        operation.whenComplete((unused, error) -> Minecraft.getInstance().execute(() -> {
            if (!id.equals(open)) return;
            busy = false;
            if (error != null) { failure = AgentModels.error(error); answering = null; }
            else { result = done; resultAt = System.currentTimeMillis(); }
        }));
    }

    private void compose(boolean answer) {
        // Open after this input poll, so the character of the key that opened it isn't typed into the box.
        var client = Minecraft.getInstance();
        client.tell(() -> client.setScreen(new QuickReplyScreen(this, answer)));
    }

    /** The composer's text, as a free-text answer or a message that sets the pending prompt aside. */
    void submit(String text, boolean answer) {
        var agent = access.get().snapshot(open);
        var interaction = pending(agent);
        if (answer) {
            var current = interaction == null ? null : currentQuestion(interaction);
            if (current != null && !text.isBlank()) answer(interaction, current, List.of(), text);
            return;
        }
        if (text.isBlank()) return;
        String id = open;
        var api = access.get();
        busy = true;
        var message = new JsonObject();
        message.addProperty("text", text);
        message.addProperty("delivery", "queue");
        // BB holds a message while a provider prompt is pending and can't cancel one; stopping the turn interrupts it.
        // A plugin's form, such as a Codex question, doesn't hold the turn and is cancelled on its own.
        var dismissed = interaction == null ? CompletableFuture.<Void>completedFuture(null)
            : AgentModels.text(AgentModels.object(interaction, "payload"), "kind").equals("plugin") ? api.cancelForm(id, AgentModels.text(interaction, "id"))
            : api.interrupt(id);
        dismissed.thenCompose(unused -> api.send(id, message)).whenComplete((unused, error) -> Minecraft.getInstance().execute(() -> {
            if (!id.equals(open)) return;
            busy = false;
            if (error != null) failure = AgentModels.error(error);
            else close();
        }));
    }

    String agentName() { return open == null ? "" : AgentModels.text(access.get().snapshot(open), "name"); }
    boolean pendingPrompt() { return open != null && pending(access.get().snapshot(open)) != null; }
    int inputX() { return inputX; }
    int inputY() { return inputY; }
    int inputWidth() { return inputWidth; }

    // --- tick

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        while (key.consumeClick()) {}
        var current = access.get();
        if (client.level == null || current == null) { open = null; choosing = null; pill = null; held = false; activities.clear(); primed = false; avatars.quick(null, false, false); return; }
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
        avatars.quick(choosing != null ? choosing : open != null ? open : pill, choosing != null, held);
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
        var interaction = pending(agent);
        if (interaction != null) return AgentModels.text(AgentModels.object(interaction, "payload"), "kind").equals("approval") ? "needs approval" : "has a question";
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
            bubble(graphics, x0, center - 6, x1, center + 6, center - 3);
            graphics.drawString(client.font, name, x0 + PAD_X, center - 4, WHITE, true);
            graphics.drawString(client.font, pillText, x0 + PAD_X + client.font.width(name + " "), center - 4, MUTED, true);
        }
    }

    private void card(GuiGraphics graphics, Font font, JsonObject agent) {
        int x0 = AgentAvatars.right(), width = Math.min(WIDTH, graphics.guiWidth() - x0 - MARGIN), inner = width - PAD_X * 2;
        var choices = busy || result != null ? List.<Choice>of() : choices(agent);
        var interaction = pending(agent);

        // Measure first, so the bubble fits on screen and its tail still points at the face.
        var body = new ArrayList<FormattedCharSequence>();
        for (String text : body(agent, interaction)) body.addAll(font.split(Component.literal(text), inner));
        if (body.size() > BODY_LINES) { body = new ArrayList<>(body.subList(0, BODY_LINES)); }
        var rows = new ArrayList<List<FormattedCharSequence>>();
        for (int i = 0; i < choices.size(); i++) {
            var choice = choices.get(i);
            var lines = new ArrayList<>(font.split(Component.literal(choice.label()), inner - 10));
            if (!choice.detail().isBlank()) lines.addAll(font.split(Component.literal(choice.detail()), inner - 10).stream().limit(2).toList());
            rows.add(lines);
        }
        boolean composing = Minecraft.getInstance().screen instanceof QuickReplyScreen;
        // A free-text answer types into its own row; a message gets a row below the choices.
        boolean messageRow = composing && !pendingFreeText(choices);
        String status = busy ? "Sending…" : result != null ? result : failure;
        var footer = font.split(Component.literal(footer(choices, agent)), inner);
        int height = PAD_Y + LINE + 2 + body.size() * LINE + rows.stream().mapToInt(lines -> lines.size() * LINE + 1).sum()
            + (rows.isEmpty() ? 0 : 3) + (messageRow ? 16 : 0) + (status != null ? LINE + 2 : 0) + 4 + footer.size() * LINE + PAD_Y;
        int center = avatars.center(open);
        if (center < 0) center = 28 + 9;
        int y0 = Math.clamp(center - 12, MARGIN, Math.max(MARGIN, graphics.guiHeight() - height - MARGIN)), y1 = y0 + height;
        bubble(graphics, x0, y0, x0 + width, y1, Math.clamp(center - 3, y0 + 1, y1 - 7));

        int x = x0 + PAD_X, y = y0 + PAD_Y;
        String name = AgentModels.text(agent, "name"), project = AgentModels.text(agent, "projectName"), state = state(agent);
        graphics.drawString(font, name, x, y, WHITE, true);
        int projectX = x + font.width(name) + 6, stateX = x0 + width - PAD_X - font.width(state);
        if (!project.isBlank() && projectX < stateX - 12)
            graphics.drawString(font, font.plainSubstrByWidth(project, stateX - projectX - 6), projectX, y, 0xFF000000 | toomanyagents.ProjectColor.rgb(AgentModels.text(agent, "projectColor")), true);
        graphics.drawString(font, state, stateX, y, MUTED, true);
        y += LINE + 2;
        for (var line : body) { graphics.drawString(font, line, x, y, WHITE, true); y += LINE; }
        if (!rows.isEmpty()) y += 3;
        for (int i = 0; i < rows.size(); i++) {
            var lines = rows.get(i);
            if (i == highlight) graphics.fill(x - 2, y - 1, x0 + width - PAD_X + 2, y + lines.size() * LINE, HIGHLIGHT);
            graphics.drawString(font, String.valueOf(i + 1), x, y, MUTED, true);
            for (int j = 0; j < lines.size(); j++) graphics.drawString(font, lines.get(j), x + 10, y + j * LINE, j == 0 ? WHITE : MUTED, true);
            if (composing && choices.get(i).label().equals(TYPE)) { inputX = x + 10; inputY = y - 2; inputWidth = inner - 10; }
            y += lines.size() * LINE + 1;
        }
        if (messageRow) { inputX = x; inputY = y + 2; inputWidth = inner; y += 16; }
        if (status != null) { graphics.drawString(font, font.plainSubstrByWidth(status, inner), x, y + 2, failure != null && status.equals(failure) ? 0xFFFFAAAA : MUTED, true); y += LINE + 2; }
        y += 2;
        graphics.fill(x, y, x0 + width - PAD_X, y + 1, 0x60FFFFFF);
        y += 2;
        for (var line : footer) { graphics.drawString(font, line, x, y, MUTED, true); y += LINE; }
    }

    private boolean pendingFreeText(List<Choice> choices) {
        return Minecraft.getInstance().screen instanceof QuickReplyScreen reply && reply.answer() && choices.stream().anyMatch(choice -> choice.label().equals(TYPE));
    }

    private List<String> body(JsonObject agent, JsonObject interaction) {
        if (interaction != null) {
            var payload = AgentModels.object(interaction, "payload");
            if (AgentModels.text(payload, "kind").equals("approval")) return List.of(AgentInteractions.approvalSummary(interaction).split("\n"));
            var questions = AgentInteractions.questions(interaction);
            var current = currentQuestion(interaction);
            if (current != null) {
                String prompt = AgentModels.text(current, "prompt");
                return List.of(questions.size() > 1 ? "(" + (question + 1) + " of " + questions.size() + ") " + prompt : prompt);
            }
            return List.of(AgentModels.text(payload, "title"));
        }
        var speech = AgentModels.object(agent, "speech");
        String said = AgentModels.text(speech, "text");
        if (!said.isBlank()) return List.of(said);
        String error = AgentModels.text(agent, "error");
        if (AgentModels.text(agent, "status").equals("error")) return List.of(error.isBlank() ? "Stopped with an error." : error);
        return List.of(AgentModels.text(agent, "taskTitle"));
    }

    private static String state(JsonObject agent) {
        return switch (AgentModels.text(agent, "activity")) {
            case "wants_you" -> reason(agent);
            case "working" -> "working";
            default -> "idle";
        };
    }

    private String footer(List<Choice> choices, JsonObject agent) {
        var client = Minecraft.getInstance();
        if (client.screen instanceof QuickReplyScreen) return "Enter send - Esc back";
        if (armed()) return "X again to archive " + AgentModels.text(agent, "name") + " - any other key cancels";
        String talk = client.options.keyChat.getTranslatedKeyMessage().getString();
        String chat = chatKey.getTranslatedKeyMessage().getString();
        String locate = locator.key.isUnbound() || !AgentLocator.locatable(agent) ? ""
            : " - " + locator.key.getTranslatedKeyMessage().getString() + (open.equals(locator.target()) ? " stop locating" : " locate");
        return talk + (choices.isEmpty() ? " reply" : " say something else") + " - " + chat + " chat"
            + (finished(agent) ? " - R mark read" : "") + (archivable(agent) ? " - X archive" : "") + locate + " - Tab next - Esc close";
    }

    /** The mod's speech bubble: a text background, a white border without corners, and a stepped tail pointing left. */
    static void bubble(GuiGraphics graphics, int x0, int y0, int x1, int y1, int tail) {
        // Darker than the in-world bubble, like vanilla chat, so it reads over a bright sky.
        graphics.fill(x0, y0, x1, y1, Minecraft.getInstance().options.getBackgroundColor(0.5F));
        graphics.fill(x0, y0 - 1, x1, y0, WHITE);
        graphics.fill(x0, y1, x1, y1 + 1, WHITE);
        graphics.fill(x0 - 1, y0, x0, y1, WHITE);
        graphics.fill(x1, y0, x1 + 1, y1, WHITE);
        graphics.fill(x0 - 3, tail, x0 - 1, tail + 6, WHITE);
        graphics.fill(x0 - 5, tail, x0 - 3, tail + 4, WHITE);
        graphics.fill(x0 - 7, tail, x0 - 5, tail + 2, WHITE);
    }

    private static boolean flag(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsBoolean();
    }

    // --- diagnostics

    public JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("open", open);
        result.addProperty("choosing", choosing);
        result.addProperty("held", held);
        result.addProperty("highlight", highlight);
        result.addProperty("pill", pill);
        result.addProperty("busy", busy);
        result.addProperty("result", this.result);
        result.addProperty("failure", failure);
        var waiting = new JsonArray();
        waiting().forEach(waiting::add);
        result.add("waiting", waiting);
        result.add("locate", locator.diagnostics());
        if (open != null) {
            var choices = new JsonArray();
            choices(access.get().snapshot(open)).forEach(choice -> choices.add(choice.label()));
            result.add("choices", choices);
        }
        return result;
    }

    /** While the quick key is held in game, the access a right-click would spawn with. */
    static AgentUiAccess spawnAccess() { return instance != null && instance.held ? instance.access.get() : null; }

    public static JsonObject currentDiagnostics() { return instance == null ? new JsonObject() : instance.diagnostics(); }
}
