package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
//? if >=1.21.9 {
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
//?}
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.NeoForge;
//? if >=26.3 {
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;
//?} else
//import org.lwjgl.glfw.GLFWNativeCocoa;
import org.lwjgl.system.JNI;
import org.lwjgl.system.macosx.ObjCRuntime;

/**
 * The agent key. Hold it and press a number to open that agent's chat, or scroll to one and let go; hold it and
 * right-click a block or your station to spawn an agent there, or hit an agent twice to archive it, which its nametag shows it would.
 * In the chats, holding it turns letters and numbers into commands. It takes only the keys it uses, so you can keep
 * walking.
 */
public final class AgentKey {
    private static AgentKey instance;

    private final Supplier<? extends AgentUiAccess> access;
    private final AgentAvatars avatars;
    private final Consumer<String> open;
    private final KeyMapping key = new KeyMapping("Agent key", KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYBOARD, InputConstants.KEY_LALT, Keys.CATEGORY);

    // The agent key held in game, while choosing with numbers or the scroll wheel.
    private boolean held;
    // The agent key as it was pressed, until it's released; screens included. A key rebound while held no longer counts.
    private InputConstants.Key down;
    // Whether another key went down while it was held, which on a Mac may have started an accent.
    private boolean chorded;
    // The agent the scroll wheel is on, whose chat opens when the key goes up.
    private String choosing;

    /** open shows an agent's chat. */
    public AgentKey(IEventBus modBus, Supplier<? extends AgentUiAccess> access, AgentAvatars avatars, Consumer<String> open) {
        this.access = access;
        this.avatars = avatars;
        this.open = open;
        instance = this;
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key));
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, this::tick);
        toomanyagents.Contained.listen(InputEvent.MouseScrollingEvent.class, this::scroll);
        toomanyagents.Contained.listen(InputEvent.InteractionKeyMappingTriggered.class, this::use);
        toomanyagents.Contained.listen(InputEvent.MouseButton.Pre.class, this::mouse);
    }

    /** Called before Minecraft handles a key; true keeps the key from the game. */
    public static boolean keyPress(long window, int key, int scanCode, int action) {
        return instance != null && instance.key(window, key, scanCode, action);
    }

    /** Sees every key, before anything can take it, so a release is never missed. */
    public static void track(long window, int key, int scanCode, int action) {
        if (instance == null || window != Minecraft.getInstance().getWindow().handle()) return;
        if (matches(instance.key, key, scanCode)
                || instance.rightAlt(key) && (action == InputConstants.RELEASE ? down() : Minecraft.getInstance().gui.screen() == null && !toomanyagents.screens.ScreenInput.typing())) {
            if (action == InputConstants.PRESS) instance.chorded = false;
            if (action == InputConstants.RELEASE && instance.chorded) dropAccent(window);
            instance.down = action == InputConstants.RELEASE ? null : instance.key.getKey();
        } else if (action == InputConstants.PRESS && down()) instance.chorded = true;
    }

    /**
     * On a Mac, Option with N, E, I, U or ` starts an accent for the next letter: Option-U then A types ä. A key pressed
     * with the agent key was a command, so its accent is dropped when the agent key goes up.
     */
    private static void dropAccent(long window) {
        if (!net.minecraft.client.input.InputQuirks.ON_OSX) return;
        //? if >=26.3 {
        long cocoa = SDLProperties.SDL_GetPointerProperty(SDLVideo.SDL_GetWindowProperties(window), SDLVideo.SDL_PROP_WINDOW_COCOA_WINDOW_POINTER, 0);
        //?} else
        //long cocoa = GLFWNativeCocoa.glfwGetCocoaWindow(window);
        long send = ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend");
        long view = JNI.invokePPP(cocoa, ObjCRuntime.sel_getUid("contentView"), send);
        long input = view == 0 ? 0 : JNI.invokePPP(view, ObjCRuntime.sel_getUid("inputContext"), send);
        if (input != 0) JNI.invokePPV(input, ObjCRuntime.sel_getUid("discardMarkedText"), send);
    }

    /** Whether the agent key is held, in game or in a screen. Any key can be bound; while it's held it types nothing in the chats. */
    public static boolean down() { return instance != null && instance.key.getKey().equals(instance.down); }

    /** The agent key's name for a key cap: Option's symbol on a Mac, else as bound; blank when unbound. */
    public static String keyName() {
        if (instance == null || instance.key.isUnbound()) return "";
        var bound = instance.key.getKey();
        boolean alt = bound.getType() == InputConstants.Type.KEYBOARD && (bound.getValue() == InputConstants.KEY_LALT || bound.getValue() == InputConstants.KEY_RALT);
        return alt ? net.minecraft.client.input.InputQuirks.ON_OSX ? KeyBadge.OPTION : "Alt" : instance.key.getTranslatedKeyMessage().getString();
    }

    /** The agent key's name for a sentence, where a Mac's symbol is too small to read. */
    public static String word() {
        String name = keyName();
        return name.equals(KeyBadge.OPTION) ? "Option" : name;
    }

    private boolean key(long window, int code, int scanCode, int action) {
        var client = Minecraft.getInstance();
        if (window != client.getWindow().handle() || !playing()) return false;
        if (matches(key, code, scanCode) || rightAlt(code)) {
            agentKey(action);
            return false;
        }
        if (action == InputConstants.RELEASE || !held) return false;
        // Other keys, like walking, pass through while the agent key is down; it takes only the numbers.
        int slot = hotbarSlot(client, code, scanCode);
        if (slot < 0) return false;
        var faces = avatars.numbered();
        if (action == InputConstants.PRESS && slot < faces.size()) { choosing = null; open.accept(faces.get(slot)); }
        return true;
    }

    /** The agent key may be a mouse button, which Minecraft would only count as clicks. */
    private void mouse(InputEvent.MouseButton.Pre event) {
        if (!key.matchesMouse(/*? if >=1.21.9 {*/new MouseButtonEvent(0, 0, event.getMouseButtonInfo())/*?} else {*//*event.getButton()*//*?}*/)) return;
        down = event.getAction() == InputConstants.RELEASE ? null : key.getKey();
        if (playing()) agentKey(event.getAction());
    }

    /** In game with agents; otherwise the agent key lets go. */
    private boolean playing() {
        var client = Minecraft.getInstance();
        if (client.level != null && client.gui.screen() == null && access.get() != null) return true;
        held = false;
        choosing = null;
        return false;
    }

    private void agentKey(int action) {
        if (action == InputConstants.PRESS) held = true;
        else if (action == InputConstants.RELEASE && held) {
            held = false;
            if (choosing != null) { open.accept(choosing); choosing = null; }
        }
    }

    /**
     * Whether this is Right Alt standing in for Left Alt, unless it has a use of its own. Some key remappers, such as
     * Toshy, hold it in place of Left Alt while a letter is down. Only while playing: in chats and on screens it types characters like @.
     */
    private boolean rightAlt(int code) {
        var right = InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_RALT);
        return code == InputConstants.KEY_RALT && key.getKey().equals(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_LALT))
            && java.util.Arrays.stream(Minecraft.getInstance().options.keyMappings).noneMatch(mapping -> mapping.getKey().equals(right));
    }

    private static boolean matches(KeyMapping mapping, int code, int scanCode) {
        return mapping.matches(/*? if >=1.21.9 {*/new KeyEvent(code, scanCode, 0/*? if >=26.4 {*/, false/*?}*/)/*?} else {*//*code, scanCode*//*?}*/);
    }

    private static int hotbarSlot(Minecraft client, int code, int scanCode) {
        var slots = client.options.keyHotbarSlots;
        for (int i = 0; i < slots.length; i++) if (matches(slots[i], code, scanCode)) return i;
        return -1;
    }

    private void scroll(InputEvent.MouseScrollingEvent event) {
        var client = Minecraft.getInstance();
        // Without the agent key the wheel stays the hotbar's.
        if (client.gui.screen() != null || client.level == null || !held) return;
        event.setCanceled(true);
        var order = avatars.order();
        if (order.isEmpty()) return;
        // The first notch lands on the agent that most needs you, else the top of the strip; the ends don't wrap around.
        if (choosing == null) {
            var waiting = waiting();
            choosing = waiting.isEmpty() ? order.getFirst() : waiting.getFirst();
        } else choosing = order.get(Math.clamp(Math.max(0, order.indexOf(choosing)) + (event.getScrollDeltaY() > 0 ? -1 : 1), 0, order.size() - 1));
    }

    /** The agent key + right-click a block within reach spawns an agent there instead of using the held item; on your station with a project, at the station. */
    private void use(InputEvent.InteractionKeyMappingTriggered event) {
        var client = Minecraft.getInstance();
        var current = access.get();
        if (!held || client.gui.screen() != null || current == null) return;
        // On one of your agents or the waiting ghost, the click is theirs.
        if (!event.isUseItem() || BowCasting.hovering() || SpawnGhost.aimed()) return;
        event.setCanceled(true);
        event.setSwingHand(false);
        choosing = null;
        if (AgentModels.bbConnected(current)) SpawnGhost.placeHeld();
        else DownloadPrompt.fromWorld();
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

    private void tick(ClientTickEvent.Post event) {
        while (key.consumeClick()) {}
        if (Minecraft.getInstance().level == null || access.get() == null) { choosing = null; held = false; }
        avatars.choosing(choosing, held);
    }

    /** Whether the agent key is held in game. */
    static boolean held() { return instance != null && instance.held; }

    /** While the agent key is held in game, the access a right-click would spawn with. */
    static AgentUiAccess spawnAccess() { return instance != null && instance.held ? instance.access.get() : null; }

    public static JsonObject diagnostics() {
        var result = new JsonObject();
        if (instance == null) return result;
        result.addProperty("choosing", instance.choosing);
        result.addProperty("held", instance.held);
        result.addProperty("down", down());
        var waiting = new JsonArray();
        instance.waiting().forEach(waiting::add);
        result.add("waiting", waiting);
        return result;
    }
}
