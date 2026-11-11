package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;
import toomanyagents.BodySettings;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * The keyboard composer shared by spawning and chatting. How the agent works sits in a row of settings below the
 * message; who it is (face, name, behaviors, game mode) the host shows as rows beside the chat through details. Keys
 * type into the message; holding the agent key shows each setting's letter, which opens its list, and 1-9 picks from
 * the list. Esc closes a list, then goes to the host.
 */
final class Composer {
    static final int WHITE = 0xFFFFFFFF, MUTED = 0xFF9A9A9A, DIM = 0xFF6E6E6E, ERROR = 0xFFFF9A9A, SOFT = 0xFFD0D0D0;
    static final int PANEL = 0xC0000000, EDGE = 0x30FFFFFF, HOVER = 0x28FFFFFF, ROW = 12;
    static final AgentPortraits PORTRAITS = new AgentPortraits();

    /** A row in a list. Headings group the choices below them; neither they nor notes can be picked. */
    record Option(String value, String label, int color, boolean isDefault, boolean current, Row row, String note) {
        Option(String value, String label, int color, boolean isDefault, boolean current) { this(value, label, color, isDefault, current, Row.CHOICE, ""); }
        /** A heading's color is its status dot; 0 draws it hollow. */
        static Option heading(String label, int dot, String note) { return new Option("", label, dot, false, false, Row.HEADING, note); }
        static Option note(String label) { return new Option("", label, 0, false, false, Row.NOTE, ""); }
        /** Shown greyed out and never chosen; hovering it gives the reason. */
        static Option disabled(String value, String label, boolean current, String reason) { return new Option(value, label, 0, false, current, Row.DISABLED, reason); }
        boolean choice() { return row == Row.CHOICE; }
    }
    enum Row { CHOICE, HEADING, NOTE, DISABLED }
    enum Mark { NONE, PROJECT, PROVIDER, BODY }

    /** One lettered setting: a list to pick from, a switch, or an action. Locked ones show without a key. */
    static final class Control {
        final String letter, title;
        final int key;
        Supplier<String> label = () -> "";
        // Shown on hover, for a control whose label doesn't say what a click does.
        String tip = "";
        Supplier<List<Option>> options = List::of;
        Consumer<String> choose = value -> {};
        BooleanSupplier shown = () -> true, locked = () -> false, on;
        Runnable action;
        Mark mark = Mark.NONE;
        Supplier<String> markValue = () -> "";
        IntSupplier color = () -> WHITE;

        Control(String letter, int key, String title) { this.letter = letter; this.key = key; this.title = title; }
        /** A control with no key: clicked only, with no badge. */
        Control(String title) { this("", GLFW.GLFW_KEY_UNKNOWN, title); }
        boolean keyed() { return !letter.isEmpty(); }
        Control label(Supplier<String> value) { label = value; return this; }
        Control tip(String value) { tip = value; return this; }
        Control options(Supplier<List<Option>> value, Consumer<String> chosen) { options = value; choose = chosen; return this; }
        Control shown(BooleanSupplier value) { shown = value; return this; }
        Control locked(BooleanSupplier value) { locked = value; return this; }
        /** A switch: the letter flips it. */
        Control toggle(BooleanSupplier value, Runnable flip) { on = value; action = flip; return this; }
        Control action(Runnable value) { action = value; return this; }
        Control mark(Mark kind, Supplier<String> value) { mark = kind; markValue = value; return this; }
        Control color(int value) { color = () -> value; return this; }
        Control color(IntSupplier value) { color = value; return this; }
        boolean list() { return action == null; }
    }

    /** How a body behaves: three states for project agents, one behavior and a game mode for world agents. */
    static final class Behaviors {
        JsonObject states = new JsonObject();
        String behavior = "stand", mode = "survival";
        boolean world, station;
        String stationName = "";

        /** A blank station name is no station. */
        static Behaviors of(JsonObject settings, boolean world, String stationName) {
            var result = new Behaviors();
            result.world = world;
            result.station = !stationName.isBlank();
            result.stationName = stationName;
            if (settings.get("behaviors") instanceof JsonObject all) result.states = all.deepCopy();
            String behavior = AgentModels.text(settings, "behavior"), mode = AgentModels.text(settings, "mode");
            if (!behavior.isBlank()) result.behavior = behavior;
            if (!mode.isBlank()) result.mode = mode;
            return result;
        }

        static Behaviors defaults(boolean world) {
            var settings = TooManyAgentsClientSettings.get();
            var result = new Behaviors();
            result.world = world;
            result.states = settings.behaviors();
            result.behavior = settings.worldBehavior();
            result.mode = settings.newWorldMode();
            return result;
        }

        String state(String state) { return states.get(state) instanceof JsonObject b ? AgentModels.text(b, "type") : "stand"; }

        void set(String state, String type) {
            // Standing is no behavior.
            if (type.equals("stand")) { states.remove(state); return; }
            var behavior = new JsonObject();
            behavior.addProperty("type", type);
            if (type.equals("look")) behavior.addProperty("target", "player");
            states.add(state, behavior);
        }

        /** The settings fields this kind of agent keeps. */
        void write(JsonObject settings) {
            if (world) { settings.addProperty("behavior", behavior); settings.addProperty("mode", mode); settings.remove("behaviors"); }
            else { settings.add("behaviors", states.deepCopy()); settings.remove("behavior"); settings.remove("mode"); }
        }

        boolean defaulted() {
            var settings = TooManyAgentsClientSettings.get();
            return world ? behavior.equals(settings.worldBehavior()) : states.equals(settings.behaviors());
        }

        void makeDefault() {
            var settings = TooManyAgentsClientSettings.get();
            if (world) settings.setWorldBehavior(behavior);
            else settings.setBehaviors(states);
        }

        /** Each state and what the body does in it, as short labels: {"Idle", "Stand"}. A world agent has one. */
        List<String[]> rows() {
            if (station) return List.<String[]>of(new String[] {"", "Stationed at " + stationName});
            if (world) return List.<String[]>of(new String[] {"", label(WORLD_ACTIONS, behavior)});
            var rows = new ArrayList<String[]>();
            for (var state : STATES) rows.add(new String[] {state[3], label(ACTIONS, state(state[0]))});
            return rows;
        }

        private static String label(String[][] actions, String id) {
            for (var action : actions) if (action[0].equals(id)) return action[1];
            return id;
        }

        /** "wanders, jumps when it wants you": only what differs from standing still. */
        String summary() { return String.join(", ", parts()); }

        List<String> parts() {
            if (station) return List.of("stationed at " + stationName);
            if (world) return List.of(switch (behavior) { case "wander" -> "wanders"; case "follow" -> "follows you"; default -> "stands still"; });
            var parts = new ArrayList<String>();
            for (var state : STATES) {
                String type = state(state[0]);
                if (type.equals("stand")) continue;
                parts.add(verb(type) + (state[0].equals("idle") ? "" : " " + state[2]));
            }
            return parts.isEmpty() ? List.of("stands still") : parts;
        }

        private static String verb(String type) {
            return switch (type) { case "wander" -> "wanders"; case "follow" -> "follows you"; case "jump" -> "jumps"; case "spin" -> "spins"; case "look" -> "watches you"; default -> type; };
        }
    }

    private static final String[][] STATES = {{"idle", "When idle", "", "Idle"}, {"working", "While working", "while working", "Working"}, {"wants_you", "Wants you", "when it wants you", "Wants you"}};
    private static final String[][] ACTIONS = {{"stand", "Stand"}, {"wander", "Wander"}, {"follow", "Follow me"}, {"jump", "Jump"}, {"spin", "Spin"}, {"look", "Look at me"}};
    private static final String[][] WORLD_ACTIONS = {{"stand", "Stand"}, {"wander", "Wander"}, {"follow", "Follow me"}};

    private record Hit(int x0, int y0, int x1, int y1, Runnable action, Control control) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }

    private final Font font = Minecraft.getInstance().font;
    private final ChatInput input;
    private final List<Control> left, right;
    final Control body, name, behavior, mode;
    private final Supplier<String> nameValue;
    private final Consumer<String> rename;
    private final Supplier<Behaviors> behaviors;
    private final Runnable behaviorsChanged;
    private final List<Hit> hits = new ArrayList<>();
    private final List<Control> extras = new ArrayList<>();
    boolean editingName, behaviorsOpen;
    /** A name just opened for editing is replaced by the first key, like selected text. */
    private boolean skipChar, mouseMoved, freshName;
    private String nameDraft = "", filter = "";
    private Control open;
    private int highlight, scroll, column, row, identityY, barTop, screenBottom, detailsX1, behaviorX;
    /** Whether who the agent is shows on a line above the message, for hosts without details beside it. */
    private boolean inline;

    /**
     * left and right are the settings row; the details rows edit the body through body's list, the name through
     * rename, and behaviors in place, reporting each change through behaviorsChanged.
     */
    Composer(ChatInput input, List<Control> left, List<Control> right, Control body, Supplier<String> nameValue, Consumer<String> rename,
             Supplier<Behaviors> behaviors, Runnable behaviorsChanged) {
        this.input = input;
        this.left = left;
        this.right = right;
        this.body = body;
        this.nameValue = nameValue;
        this.rename = rename;
        this.behaviors = behaviors;
        this.behaviorsChanged = behaviorsChanged;
        name = new Control("N", GLFW.GLFW_KEY_N, "Name").action(this::editName);
        behavior = new Control("V", GLFW.GLFW_KEY_V, "Behaviors").action(this::toggleBehaviors);
        mode = new Control("C", GLFW.GLFW_KEY_C, "Game mode").shown(() -> behaviors.get().world && !behaviors.get().station)
            .label(() -> BodySettings.mode(behaviors.get().mode).label)
            .options(() -> {
                var cap = toomanyagents.TooManyAgentsClient.modeCap();
                return java.util.Arrays.stream(BodySettings.Mode.values()).map(m -> {
                    boolean current = m.id.equals(behaviors.get().mode);
                    return m.above(cap) ? Option.disabled(m.id, m.label, current, aboveOwnMode(cap)) : new Option(m.id, m.label, 0, false, current);
                }).toList();
            },
                id -> { behaviors.get().mode = id; behaviorsChanged.run(); });
    }

    /** Why a game mode is greyed out: it's above the player's own, which is the most it may be, so cap is theirs. */
    static String aboveOwnMode(BodySettings.Mode cap) {
        return "Higher than your own game mode" + (cap == null ? "" : " (" + cap.label + ")") + " - operators can choose any";
    }

    private Runnable revealDetails = () -> {};

    /** Called when a key reaches for a details row, so the host can show it. */
    void revealDetails(Runnable reveal) { revealDetails = reveal; }

    private BooleanSupplier detailsShown = () -> true;

    /** Whether the host shows the details rows; without them or the inline identity their keys do nothing. */
    void detailsShown(BooleanSupplier shown) { detailsShown = shown; }

    /** Actions after the left settings, like the inventory. */
    void extras(List<Control> controls) { extras.clear(); extras.addAll(controls); }

    private Control stop;
    // Clicked rows under the game mode: a world agent's idle script, which clicking turns off, then archive and its undo.
    private Control idle = new Control("Idle script").shown(() -> false);
    private Control archive = new Control("Archive").shown(() -> false), undo = new Control("Undo").shown(() -> false);
    private static final String ENTER = "\u21B5";

    /** Sits where Enter's hint does, shown while there is nothing to send. */
    void stop(Control control) { stop = control; }
    void undo(Control control) { undo = control; }
    void archive(Control control) { archive = control; }
    void idle(Control control) { idle = control; }

    private Runnable send = () -> {};

    /** What clicking Enter's hint does. */
    void onSend(Runnable action) { send = action; }

    /** The key that brings typing here from elsewhere, shown in the empty bar while the agent key is held. */
    private Supplier<String> typeKey = () -> null;
    void typeKey(Supplier<String> key) { typeKey = key; }

    private List<Control> leftRow() {
        var all = new ArrayList<Control>(left);
        all.addAll(extras);
        return all;
    }

    /** Keeps the identity on a line above the message instead of in the host's details. */
    Composer inline() { inline = true; return this; }

    private Control corner;

    /** An action at the top right of the message, with an arrow. Its key comes before the others'. */
    Composer corner(Control control) { corner = control; return this; }

    private boolean cornerShown() { return corner != null && corner.shown.getAsBoolean(); }

    private static final String[] UP = {"...#...", "..###..", ".#.#.#.", "...#...", "...#...", "...#...", "...#..."};

    private boolean detail(Control control) { return control == body || control == name || control == behavior || control == mode; }

    private BooleanSupplier focused = () -> true;

    /** Whether typed keys reach this composer, rather than another field of its host. */
    void focus(BooleanSupplier value) { focused = value; }
    boolean focused() { return focused.getAsBoolean(); }

    /** While the agent key is held, letters and numbers are commands and their keys show. */
    static boolean keys() { return AgentQuickCard.down(); }

    /** Keys show only where they act: on the composer that has the keyboard. */
    private boolean keysShown() { return keys() && focused(); }

    /** A list, the behaviors or the name is open, and takes Esc. */
    boolean busy() { return open != null || editingName || behaviorsOpen; }
    void close() { open = null; behaviorsOpen = false; if (editingName) commitName(false); }

    private List<Control> controls() {
        var all = new ArrayList<Control>();
        if (corner != null) all.add(corner);
        all.addAll(left);
        all.addAll(right);
        all.add(body);
        all.add(name);
        all.add(behavior);
        all.add(mode);
        all.addAll(extras);
        if (stop != null) all.add(stop);
        return all;
    }

    private boolean usable(Control control) { return control.shown.getAsBoolean() && !control.locked.getAsBoolean(); }

    // --- picking

    private List<Option> visible() {
        if (filter.isEmpty()) return open.options.get();
        String needle = filter.toLowerCase(Locale.ROOT);
        return open.options.get().stream().filter(option -> option.choice() && option.label().toLowerCase(Locale.ROOT).contains(needle)).toList();
    }

    /** Lists longer than the number keys reach take typed letters as a filter instead of setting keys. */
    private boolean searchable(Control control) { return control.options.get().stream().filter(Option::choice).count() > 9; }

    /** The next choice from index in direction, wrapping, skipping headings and notes; -1 when there is none. */
    private static int nextChoice(List<Option> options, int index, int direction) {
        for (int step = 1; step <= options.size(); step++) {
            int at = Math.floorMod(index + step * direction, options.size());
            if (options.get(at).choice()) return at;
        }
        return -1;
    }

    /** The current choice, else the first. */
    private static int currentChoice(List<Option> options) {
        int current = options.stream().map(option -> option.current() && option.choice()).toList().indexOf(true);
        return current >= 0 ? current : Math.max(0, nextChoice(options, -1, 1));
    }

    /** Number keys count only choices, from the top of the visible rows. */
    private int numbered(int key) {
        var options = visible();
        for (int at = scroll, n = 0; at < options.size(); at++)
            if (options.get(at).choice() && n++ == key) return at;
        return -1;
    }

    /** A letter opens its list, flips a switch, or acts. The same letter again closes the list. */
    void press(Control control) {
        if (!usable(control)) return;
        if (detail(control)) revealDetails.run();
        if (editingName && control != name) commitName(true);
        if (control != behavior) behaviorsOpen = false;
        if (!control.list()) { open = null; control.action.run(); return; }
        if (open == control) { open = null; return; }
        var options = control.options.get();
        if (options.isEmpty()) return;
        open = control;
        filter = "";
        mouseMoved = false;
        highlight = currentChoice(options);
        scroll = Math.max(0, highlight - visibleRows(control) + 1);
    }

    private void pick(int index) {
        var options = visible();
        if (index < 0 || index >= options.size() || !options.get(index).choice()) return;
        var control = open;
        open = null;
        control.choose.accept(options.get(index).value());
    }

    /** Scrolling over a setting steps through it without opening the list. */
    private void step(Control control, int direction) {
        if (!usable(control)) return;
        if (!control.list()) { if (control.on != null) control.action.run(); return; }
        var options = control.options.get();
        int next = nextChoice(options, currentChoice(options), direction);
        if (next >= 0) control.choose.accept(options.get(next).value());
    }

    private void editName() {
        if (editingName) { commitName(true); return; }
        editingName = freshName = true;
        nameDraft = nameValue.get();
    }

    private void commitName(boolean keep) {
        editingName = false;
        String next = nameDraft.strip();
        if (keep && !next.isEmpty() && !next.equals(nameValue.get())) rename.accept(next);
    }

    private void toggleBehaviors() {
        if (behaviors.get().station) return;
        behaviorsOpen = !behaviorsOpen;
        if (!behaviorsOpen) return;
        var b = behaviors.get();
        column = 0;
        row = Math.max(0, index(b.world ? WORLD_ACTIONS : ACTIONS, b.world ? b.behavior : b.state(STATES[0][0])));
    }

    private static int index(String[][] actions, String type) {
        for (int i = 0; i < actions.length; i++) if (actions[i][0].equals(type)) return i;
        return -1;
    }

    /** The world panel has one column, its behavior; the project panel's are the three states. */
    private String[][] columnActions(int column) { return behaviors.get().world ? WORLD_ACTIONS : ACTIONS; }

    private int columns() { return behaviors.get().world ? 1 : 3; }

    private String current(int column) {
        var b = behaviors.get();
        return b.world ? b.behavior : b.state(STATES[column][0]);
    }

    private void setBehavior(int column, int index) {
        var actions = columnActions(column);
        if (index < 0 || index >= actions.length) return;
        var b = behaviors.get();
        if (b.world) b.behavior = actions[index][0];
        else b.set(STATES[column][0], actions[index][0]);
        this.column = column;
        row = index;
        behaviorsChanged.run();
    }

    // --- input

    /** Returns false only for an Esc the host should handle: leaving. */
    boolean keyPressed(int key, int scanCode, int modifiers, Runnable submit) {
        // A key that acts never types its character; one that reaches the message, a filter or the name does.
        skipChar = true;
        return command(key, scanCode, modifiers, submit);
    }

    private boolean command(int key, int scanCode, int modifiers, Runnable submit) {
        boolean enter = key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER;
        if (keys()) {
            var control = control(key);
            if (control.isPresent()) { press(control.get()); return true; }
        }
        // An open list or panel stays open for modifiers on their own.
        if ((open != null || behaviorsOpen) && modifier(key)) return true;
        if (editingName) {
            if (enter) commitName(true);
            else if (key == GLFW.GLFW_KEY_ESCAPE) commitName(false);
            else if (key == GLFW.GLFW_KEY_BACKSPACE && !nameDraft.isEmpty()) {
                nameDraft = freshName ? "" : nameDraft.substring(0, nameDraft.length() - 1);
                freshName = false;
            }
            else skipChar = false;
            return true;
        }
        if (open != null) {
            int count = visible().size();
            boolean search = searchable(open);
            if (search && key == GLFW.GLFW_KEY_BACKSPACE && !filter.isEmpty()) refilter(filter.substring(0, filter.length() - 1));
            else if (search && key == GLFW.GLFW_KEY_ESCAPE && !filter.isEmpty()) refilter("");
            else if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9) pick(numbered(key - GLFW.GLFW_KEY_1));
            else if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
                int next = count > 0 ? nextChoice(visible(), highlight, key == GLFW.GLFW_KEY_DOWN ? 1 : -1) : -1;
                if (next >= 0) highlight = next;
                // A heading above the first choice stays in view.
                int top = highlight > 0 && !visible().get(highlight - 1).choice() ? highlight - 1 : highlight;
                scroll = Math.clamp(scroll, Math.max(0, highlight - visibleRows(open) + 1), top);
            }
            else if (enter) pick(highlight);
            else if (key == GLFW.GLFW_KEY_ESCAPE) open = null;
            else if (search) skipChar = false;
            // Typing anything else puts the list away and goes to the message; a held key that isn't a setting does nothing.
            else if (!keys()) { open = null; return type(key, scanCode, modifiers, submit); }
            return true;
        }
        if (behaviorsOpen) {
            var actions = columnActions(column);
            if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
                column = Math.clamp(column + (key == GLFW.GLFW_KEY_RIGHT ? 1 : -1), 0, columns() - 1);
                row = Math.max(0, index(columnActions(column), current(column)));
            }
            else if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) row = Math.floorMod(row + (key == GLFW.GLFW_KEY_DOWN ? 1 : -1), actions.length);
            else if (enter || key == GLFW.GLFW_KEY_SPACE) setBehavior(column, row);
            else if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9) setBehavior(column, key - GLFW.GLFW_KEY_1);
            else if (key == GLFW.GLFW_KEY_D) behaviors.get().makeDefault();
            else if (key == GLFW.GLFW_KEY_ESCAPE) behaviorsOpen = false;
            else if (!keys()) { behaviorsOpen = false; return type(key, scanCode, modifiers, submit); }
            return true;
        }
        return type(key, scanCode, modifiers, submit);
    }

    private static boolean modifier(int key) {
        return key >= GLFW.GLFW_KEY_LEFT_SHIFT && key <= GLFW.GLFW_KEY_RIGHT_SUPER || key == GLFW.GLFW_KEY_CAPS_LOCK;
    }

    /** A key for the message: Enter sends, Shift+Enter adds a line, and Esc is the host's. */
    private boolean type(int key, int scanCode, int modifiers, Runnable submit) {
        boolean enter = key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER;
        if (key == GLFW.GLFW_KEY_ESCAPE) return false;
        if (enter && (modifiers & GLFW.GLFW_MOD_SHIFT) != 0) input.insertText("\n");
        else if (enter) submit.run();
        else { skipChar = false; input.keyPressed(key, scanCode, modifiers); }
        return true;
    }

    private java.util.Optional<Control> control(int key) {
        for (var control : controls()) {
            boolean reachable = !detail(control) || inline || detailsShown.getAsBoolean();
            if (control.keyed() && control.key == key && control.shown.getAsBoolean() && reachable) return java.util.Optional.of(control);
        }
        return java.util.Optional.empty();
    }

    /** The character of a key that acted is dropped, so it isn't typed anywhere. */
    boolean charTyped(char character, int modifiers) {
        boolean skip = skipChar;
        skipChar = false;
        if (skip) return true;
        if (editingName) {
            if (freshName) nameDraft = "";
            freshName = false;
            if (character >= ' ' && nameDraft.length() < 32) nameDraft += character;
            return true;
        }
        if (open != null && searchable(open) && (Character.isLetter(character) || character == ' ' || character == '-')) refilter(filter + character);
        if (open != null || behaviorsOpen) return true;
        return input.charTyped(character, modifiers);
    }

    private void refilter(String text) {
        filter = text;
        highlight = scroll = 0;
    }

    /** Clicks land on the composer's own parts; anything else closes an open list and returns false. */
    boolean mouseClicked(double x, double y, int button) {
        if (button != 0) return false;
        for (int i = hits.size() - 1; i >= 0; i--) {
            var hit = hits.get(i);
            if (hit.contains(x, y)) { hit.action().run(); return true; }
        }
        boolean wasOpen = open != null || behaviorsOpen || editingName;
        close();
        return wasOpen;
    }

    void mouseMoved() { mouseMoved = true; }

    boolean mouseScrolled(double x, double y, double vertical) {
        int direction = vertical > 0 ? -1 : 1;
        if (open != null) {
            scroll = Math.clamp(scroll + direction, 0, Math.max(0, visible().size() - visibleRows(open)));
            return true;
        }
        for (var hit : hits) if (hit.control() != null && hit.contains(x, y)) { step(hit.control(), direction); return true; }
        return false;
    }

    // --- drawing

    /**
     * Draws the composer between x0 and x1, resting on bottom: message bar, then settings row. The input keeps its
     * own height; send names what Enter does, or is blank to show stop instead, and status is a line above everything. Open lists draw later, in
     * renderPopups, so they cover the host's details too.
     */
    void render(GuiGraphics graphics, int x0, int x1, int bottom, String prompt, String send, boolean sendReady,
                String status, boolean error, int mouseX, int mouseY, float partial) {
        hits.clear();
        int chipsY = bottom - ROW - 2, extra = settingsExtraHeight(x1 - x0);
        int barY1 = chipsY - extra - 3, barY0 = barY1 - input.getHeight() - 3;
        barTop = barY0;
        identityY = barY0 - (inline || cornerShown() ? 13 : 1);
        screenBottom = bottom;
        popupX0 = x0;
        popupX1 = x1;

        input.setFocused(focused() && !busy());
        panel(graphics, x0, barY0, x1, barY1, focused() ? 0x90FFFFFF : EDGE);
        boolean stopping = send.isEmpty() && stop != null && stop.shown.getAsBoolean();
        int sendWidth = !send.isEmpty() ? KeyBadge.width(ENTER) + 3 + font.width(send) : stopping ? (usable(stop) ? KeyBadge.width(stop.letter) + 3 : 0) + font.width(stop.label.get()) : 0;
        int sendX = x1 - 6 - sendWidth, textX = x0 + 6;
        input.setX(textX - 4);
        input.setY(barY0 + 2);
        input.setWidth(sendX - 8 - textX + 4);
        if (input.getValue().isEmpty()) {
            int x = textX;
            String typeKey = this.typeKey.get();
            if (typeKey != null && !focused()) x += badgeAnyway(graphics, typeKey, x, barY0 + 5) + 4;
            var chat = input.font();
            graphics.drawString(chat, chat.plainSubstrByWidth(prompt, sendX - 8 - x), x, barY0 + 6, DIM, false);
        }
        if (focused() || !input.getValue().isEmpty()) input.render(graphics, mouseX, mouseY, partial);
        hits.add(new Hit(textX - 2, barY0, sendX - 4, barY1, this::close, null));
        if (!send.isEmpty()) {
            if (sendReady) {
                if (within(mouseX, mouseY, sendX - 3, barY1 - 17, x1 - 3, barY1 - 5)) graphics.fill(sendX - 3, barY1 - 17, x1 - 3, barY1 - 5, 0x70000000);
                hits.add(new Hit(sendX - 3, barY1 - 17, x1 - 3, barY1 - 5, this.send, null));
            }
            KeyBadge.draw(graphics, ENTER, sendX, barY1 - 15);
            graphics.drawString(font, send, sendX + KeyBadge.width(ENTER) + 3, barY1 - 14, sendReady ? MUTED : DIM, false);
        } else if (stopping) {
            if (usable(stop)) {
                if (within(mouseX, mouseY, sendX - 3, barY1 - 17, x1 - 3, barY1 - 5)) graphics.fill(sendX - 3, barY1 - 17, x1 - 3, barY1 - 5, 0x70000000);
                hits.add(new Hit(sendX - 3, barY1 - 17, x1 - 3, barY1 - 5, () -> press(stop), stop));
            }
            int x = sendX;
            if (usable(stop)) x += badge(graphics, stop.letter, x, barY1 - 15) + 3;
            graphics.drawString(font, stop.label.get(), x, barY1 - 14, usable(stop) ? MUTED : DIM, false);
        }

        int identityX1 = x1 - 3;
        if (cornerShown()) {
            int cornerX = x1 - 3 - chipWidth(corner);
            chip(graphics, corner, cornerX, identityY, mouseX, mouseY);
            identityX1 = cornerX - 10;
        }
        if (inline) identityLine(graphics, x0 + 3, identityY, identityX1, mouseX, mouseY);

        // Settings, under the composer: where it works on the left, how it thinks on the right.
        var left = shown(leftRow());
        int x = x0 + 2;
        for (int i = 0; i < left.size(); i++) x = chip(graphics, left.get(i), x + lead(left, i), chipsY - extra, mouseX, mouseY);
        var shown = shown(right);
        x = Math.max(extra > 0 ? x0 + 2 : x + between(shown), x1 - 2 - font.lineHeight - 6 - rowWidth(shown));
        for (int i = 0; i < shown.size(); i++) x = chip(graphics, shown.get(i), x + lead(shown, i), chipsY, mouseX, mouseY);

        var lines = statusLines(status, x1 - x0);
        for (int i = 0; i < lines.size(); i++) graphics.drawString(font, lines.get(i), x0 + 2, identityY - 12 * (lines.size() - i), error ? ERROR : MUTED, true);
    }

    /** The status, wrapped to the composer's width, above everything else. */
    private List<FormattedCharSequence> statusLines(String status, int width) {
        return status.isEmpty() ? List.of() : font.split(Component.literal(status), width - 4);
    }

    /** How much room the status takes above the composer. */
    int statusHeight(String status, int width) { return 12 * statusLines(status, width).size(); }

    private int popupX0, popupX1;

    /** The open list or behaviors panel, over everything else. widest is how far right a details list may reach. */
    void renderPopups(GuiGraphics graphics, int widest, int mouseX, int mouseY) {
        if (open != null) list(graphics, open, widest, mouseX, mouseY);
        if (behaviorsOpen) behaviorPanel(graphics, widest, mouseX, mouseY);
        if (open == null && !behaviorsOpen) {
            // Hovering a control names its keys, which work while this composer has the keyboard.
            if (focused() && !busy()) hits.stream().filter(hit -> hit.control() != null && keyable(hit.control()) && hit.contains(mouseX, mouseY)).findFirst()
                .ifPresent(hit -> KeyBadge.tooltip(graphics, tipName(hit.control()), hit.control().letter, mouseX, mouseY, widest, screenBottom + 2));
            hits.stream().filter(hit -> hit.control() != null && !hit.control().tip.isEmpty() && hit.contains(mouseX, mouseY)).findFirst()
                .ifPresent(hit -> graphics.renderTooltip(font, Component.literal(hit.control().tip), mouseX, mouseY));
            return;
        }
        // Anything the host draws later can't fall through the open panel.
        graphics.flush();
    }

    /** A control's name in its tooltip, left out where the chip already says it. */
    private String tipName(Control control) { return control.title.equals(control.label.get()) ? "" : control.title; }

    /** True when an open list or panel covers this point, so the host leaves it to the composer. */
    boolean covers(double x, double y) {
        if (open == null && !behaviorsOpen) return false;
        return hits.stream().anyMatch(hit -> hit.control() == null && hit.action() == NOTHING && hit.contains(x, y));
    }

    private static final Runnable NOTHING = () -> {};

    /** The station this agent stays at, or blank. */
    String stationName() { return behaviors.get().station ? behaviors.get().stationName : ""; }

    /**
     * Who the agent is, as rows between x and x1 from y: [N] name, [B] face and body, [V] behaviors, [C] game mode, then Archive and Undo.
     * Only rows wholly between clipTop and clipBottom take clicks. Returns where the rows end.
     */
    int details(GuiGraphics graphics, int x, int y, int x1, int clipTop, int clipBottom, int mouseX, int mouseY) {
        detailsX1 = x1;
        // Keys sit in a gutter, shown while the agent key is held.
        int at = x + KeyBadge.width("W") + 5;
        // N: the name.
        int next = detailRow(graphics, name, 10, x, y, x1, editingName, clipTop, clipBottom, mouseX, mouseY);
        if (editingName) {
            int boxW = Math.min(x1 - at + 2, Math.max(font.width(nameDraft), 30) + 6);
            graphics.fill(at - 2, y - 1, at - 2 + boxW, y + 10, 0xFF000000);
            if (freshName) graphics.fill(at - 1, y, at + font.width(nameDraft), y + 9, 0xFF4A4A4A);
            graphics.renderOutline(at - 2, y - 1, boxW, 11, 0x90FFFFFF);
            graphics.drawString(font, nameDraft, at, y + 1, WHITE, false);
            if (System.currentTimeMillis() / 500 % 2 == 0) graphics.drawString(font, "_", at + font.width(nameDraft), y + 1, WHITE, false);
        } else graphics.drawString(font, AgentCard.ellipsis(nameValue.get(), x1 - at), at, y + 1, WHITE, false);
        y = next;
        // B: a text-sized face and the body's name.
        next = detailRow(graphics, body, 10, x, y, x1, open == body, clipTop, clipBottom, mouseX, mouseY);
        PORTRAITS.render(graphics, body.markValue.get(), at, y, 10);
        graphics.drawString(font, AgentCard.ellipsis(bodyLabel(body.markValue.get()), x1 - at - 14), at + 14, y + 1, SOFT, false);
        y = next;
        // V: each state beside what the body does in it. A station's agent follows its station, shown with its environment.
        if (!behaviors.get().station) {
            var rows = behaviors.get().rows();
            next = detailRow(graphics, behavior, rows.size() * 12 - 2, x, y, x1, behaviorsOpen, clipTop, clipBottom, mouseX, mouseY);
            int labels = rows.stream().mapToInt(row -> row[0].isEmpty() ? 0 : font.width(row[0]) + 8).max().orElse(0);
            for (int i = 0; i < rows.size(); i++) {
                int rowY = y + 1 + i * 12;
                graphics.drawString(font, rows.get(i)[0], at, rowY, DIM, false);
                graphics.drawString(font, AgentCard.ellipsis(rows.get(i)[1], x1 - at - labels), at + labels, rowY, SOFT, false);
            }
            y = next;
        }
        // C: a world agent's game mode.
        if (mode.shown.getAsBoolean()) {
            next = detailRow(graphics, mode, 10, x, y, x1, open == mode, clipTop, clipBottom, mouseX, mouseY);
            graphics.drawString(font, AgentCard.ellipsis(mode.label.get(), x1 - at), at, y + 1, SOFT, false);
            y = next;
        }
        y = clickedRow(graphics, idle, STOP, false, x, y, x1, at, clipTop, clipBottom, mouseX, mouseY);
        y = clickedRow(graphics, archive, InventoryAgentSidebar.ARCHIVE, true, x, y, x1, at, clipTop, clipBottom, mouseX, mouseY);
        return clickedRow(graphics, undo, UNDO, true, x, y, x1, at, clipTop, clipBottom, mouseX, mouseY);
    }

    /** A row that's clicked only, so its gutter shows an icon instead of a key. Its label's lines wrap, so a warning can follow it, or are cut short. */
    private int clickedRow(GuiGraphics graphics, Control control, String[] icon, boolean wrap, int x, int y, int x1, int at,
                           int clipTop, int clipBottom, int mouseX, int mouseY) {
        if (!control.shown.getAsBoolean()) return y;
        var lines = new ArrayList<FormattedCharSequence>();
        for (String line : control.label.get().split("\n")) {
            if (wrap) lines.addAll(font.split(Component.literal(line), x1 - at));
            else lines.add(Component.literal(AgentCard.ellipsis(line, x1 - at)).getVisualOrderText());
        }
        int next = detailRow(graphics, control, lines.size() * 12 - 2, x, y, x1, false, clipTop, clipBottom, mouseX, mouseY);
        int color = usable(control) ? control.color.getAsInt() : DIM;
        // Icons are drawn seven pixels wide.
        AgentCard.pattern(graphics, icon, x + 1, y + 1, 7F / icon[0].length(), color);
        for (int i = 0; i < lines.size(); i++) graphics.drawString(font, lines.get(i), at, y + 1 + i * 12, color, false);
        return next;
    }

    private static final String[] STOP = {".......", ".#####.", ".#####.", ".#####.", ".#####.", ".#####.", "......."};
    private static final String[] UNDO = {"..#....", ".##....", "######.", ".##...#", "..#...#", "......#", "..####."};

    /** A details row's key, hover and click; height is its content's. Returns where the next row starts. */
    private int detailRow(GuiGraphics graphics, Control control, int height, int x, int y, int x1, boolean active,
                          int clipTop, int clipBottom, int mouseX, int mouseY) {
        int y0 = y - 3, y1 = y + height + 2;
        boolean editable = usable(control) && !(control == behavior && behaviors.get().station);
        if (editable && y0 >= clipTop && y1 <= clipBottom) {
            if (active || within(mouseX, mouseY, x - 4, y0, x1 + 4, y1)) graphics.fill(x - 4, y0, x1 + 4, y1, active ? 0x18FFFFFF : 0x0CFFFFFF);
            hits.add(new Hit(x - 4, y0, x1 + 4, y1, () -> press(control), control));
        }
        if (keysShown() && editable && control.keyed()) KeyBadge.draw(graphics, control.letter, x, y + (Math.min(height, 12) - KeyBadge.ROW) / 2);
        return y1 + 4;
    }

    /** For hosts without details: [B] face  [N] name  [V] behaviors  [C] game mode on one line above the message. */
    private void identityLine(GuiGraphics graphics, int x, int y, int x1, int mouseX, int mouseY) {
        int key = 3;
        // B: the face.
        int w = KeyBadge.width("B") + key + 10;
        if (usable(body)) {
            if (open == body || within(mouseX, mouseY, x - 2, y - 1, x + w + 2, y + 10)) graphics.fill(x - 2, y - 1, x + w + 2, y + 10, 0x70000000);
            hits.add(new Hit(x - 2, y - 1, x + w + 2, y + 10, () -> press(body), body));
        }
        int at = x;
        if (usable(body)) at += badge(graphics, "B", at, y - 1) + key;
        PORTRAITS.render(graphics, body.markValue.get(), at, y - 1, 10);
        x += w + 8;
        // N: the name, edited in place.
        String shownName = editingName ? nameDraft : nameValue.get();
        w = KeyBadge.width("N") + key + Math.max(font.width(shownName), editingName ? 30 : 0);
        if (within(mouseX, mouseY, x - 2, y - 1, x + w + 2, y + 10) && !editingName) graphics.fill(x - 2, y - 1, x + w + 2, y + 10, 0x70000000);
        hits.add(new Hit(x - 2, y - 1, x + w + 2, y + 10, () -> press(name), name));
        at = x;
        at += badge(graphics, "N", at, y - 1) + key;
        if (editingName) {
            int boxW = Math.max(font.width(nameDraft), 30) + 6;
            graphics.fill(at - 2, y - 1, at - 2 + boxW, y + 10, 0xFF000000);
            if (freshName) graphics.fill(at - 1, y, at + font.width(nameDraft), y + 9, 0xFF4A4A4A);
            graphics.renderOutline(at - 2, y - 1, boxW, 11, 0x90FFFFFF);
            graphics.drawString(font, nameDraft, at, y + 1, WHITE, false);
            if (System.currentTimeMillis() / 500 % 2 == 0) graphics.drawString(font, "_", at + font.width(nameDraft), y + 1, WHITE, false);
        } else graphics.drawString(font, shownName, at, y + 1, WHITE, true);
        x += w + 8;
        // V: behaviors, as a sentence.
        var b = behaviors.get();
        // The game mode's hidden badge goes before it, as in the settings row.
        int modeLead = gapBefore(mode) - 6, extrasWidth = mode.shown.getAsBoolean() ? modeLead + chipWidth(mode) + 10 : 0;
        String summary = font.plainSubstrByWidth(b.summary(), Math.max(0, x1 - extrasWidth - x - 16));
        boolean editable = !b.station;
        w = (!editable ? 0 : KeyBadge.width("V") + key) + font.width(summary);
        if (editable) {
            if (behaviorsOpen || within(mouseX, mouseY, x - 2, y - 1, x + w + 2, y + 10)) graphics.fill(x - 2, y - 1, x + w + 2, y + 10, 0x70000000);
            hits.add(new Hit(x - 2, y - 1, x + w + 2, y + 10, () -> press(behavior), behavior));
        }
        at = x;
        if (editable) at += badge(graphics, "V", at, y - 1) + key;
        behaviorX = at;
        graphics.drawString(font, summary, at, y + 1, MUTED, true);
        // C: a world agent's game mode.
        if (mode.shown.getAsBoolean()) chip(graphics, mode, x + w + 10 + modeLead, y, mouseX, mouseY);
    }

    int chipWidth(Control control) {
        int label = control.mark == Mark.PROVIDER && ProviderIcon.textureFor(control.markValue.get()) != null ? ProviderIcon.SIZE : font.width(control.label.get());
        int mark = control.mark == Mark.PROJECT ? 9 : control.on != null ? 7 : 0;
        return (badged(control) ? KeyBadge.width(control.letter) + 4 : 0) + mark + label + (control == corner ? 3 + UP.length : 0);
    }

    /** A key's badge, drawn only while the agent key is held; its space is kept either way, so nothing moves. */
    private int badge(GuiGraphics graphics, String key, int x, int y) {
        if (keysShown()) KeyBadge.draw(graphics, key, x, y);
        return KeyBadge.width(key);
    }

    /** The same for a key that brings the keyboard here, which acts while this composer doesn't have it. */
    private int badgeAnyway(GuiGraphics graphics, String key, int x, int y) {
        if (keys()) KeyBadge.draw(graphics, key, x, y);
        return KeyBadge.width(key);
    }

    /** Whether a chip has a key: only where its key does this, not where another control takes the key first. */
    private boolean keyable(Control control) {
        return !control.locked.getAsBoolean() && control.keyed() && control(control.key).orElse(null) == control;
    }

    private boolean badged(Control control) { return keysShown() && keyable(control); }

    /** Without the agent key a chip's badge is hidden and its space goes before the chip, so settings keep their places. */
    private int gapBefore(Control control) {
        return 6 + (!keysShown() && keyable(control) ? KeyBadge.width(control.letter) + 4 : 0);
    }


    /** Room for the agent key's cap, in rows that have settings to key. */

    /** The space before the i-th chip of a row; the first has no gap, only its hidden badge's space. */
    private int lead(List<Control> row, int i) { return gapBefore(row.get(i)) - (i == 0 ? 6 : 0); }

    private static List<Control> shown(List<Control> controls) { return controls.stream().filter(control -> control.shown.getAsBoolean()).toList(); }

    private int rowWidth(List<Control> shown) {
        int width = 0;
        for (int i = 0; i < shown.size(); i++) width += chipWidth(shown.get(i)) + lead(shown, i);
        return width;
    }

    /** The least space between the two groups. */
    private int between(List<Control> right) { return right.isEmpty() ? 12 : 18; }

    /** Narrow chats keep all settings reachable by putting the two groups on separate rows. */
    int settingsExtraHeight(int width) {
        var right = shown(this.right);
        return rowWidth(shown(leftRow())) + between(right) + rowWidth(right) > width - 4 - font.lineHeight - 6 ? ROW + 3 : 0;
    }

    private int chip(GuiGraphics graphics, Control control, int x, int y, int mouseX, int mouseY) {
        int width = chipWidth(control), x1 = x + width;
        boolean usable = usable(control);
        if (usable) {
            if (open == control || within(mouseX, mouseY, x - 3, y - 2, x1 + 3, y + ROW)) graphics.fill(x - 3, y - 2, x1 + 3, y + ROW, 0x70000000);
            hits.add(new Hit(x - 3, y - 2, x1 + 3, y + ROW, () -> press(control), control));
        }
        int at = x;
        if (badged(control)) at += KeyBadge.draw(graphics, control.letter, at, y) + 4;
        int color = control.color.getAsInt();
        if (control.mark == Mark.PROJECT) {
            graphics.fill(at, y + 2, at + 6, y + 8, 0xFF000000 | Integer.parseInt(control.markValue.get().isBlank() ? "808080" : control.markValue.get(), 16));
            at += 9;
        } else if (control.on != null) {
            color = control.on.getAsBoolean() ? WHITE : MUTED;
            graphics.fill(at, y + 3, at + 4, y + 7, color);
            at += 7;
        }
        if (control.mark == Mark.PROVIDER && ProviderIcon.textureFor(control.markValue.get()) != null) ProviderIcon.render(graphics, control.markValue.get(), at, y + 1);
        else graphics.drawString(font, control.label.get(), at, y + 1, usable || control.locked.getAsBoolean() ? color : DIM, true);
        if (control == corner) AgentCard.pattern(graphics, UP, x1 - UP.length, y + 1, 1, usable ? color : DIM);
        return x1;
    }

    /** A details control's list drops below its row; the settings' lists rise above the message. */
    private java.util.Optional<Hit> dropsFrom(Control control) {
        return detail(control) && !inline ? hits.stream().filter(hit -> hit.control() == control).findFirst() : java.util.Optional.empty();
    }

    private int visibleRows(Control control) {
        var row = dropsFrom(control);
        int bottom = row.isPresent() ? screenBottom : Math.max(60, identityY - 2), top = row.map(hit -> hit.y1() + 1).orElse(8);
        if (searchable(control)) bottom -= ROW;
        return Math.max(3, (bottom - top - 8) / ROW);
    }

    private void list(GuiGraphics graphics, Control control, int widest, int mouseX, int mouseY) {
        var all = control.options.get();
        if (all.isEmpty()) return;
        var options = visible();
        boolean header = searchable(control);
        int rows = Math.max(1, Math.min(options.size(), visibleRows(control)));
        int labelWidth = font.width("No matches");
        for (var option : all) labelWidth = Math.max(labelWidth, font.width(option.label()) + (option.row() != Row.HEADING || option.note().isEmpty() ? 0 : font.width(option.note()) + 10));
        String reason = null;
        boolean icons = control.mark != Mark.NONE;
        var drop = dropsFrom(control);
        int minX = popupX0, maxX = drop.isPresent() ? Math.max(popupX1, Math.min(widest, detailsX1 + 3)) : popupX1;
        int width = Math.min(maxX - minX, 10 + KeyBadge.width("9") + 5 + (icons ? 13 : 0) + labelWidth + 10 + font.width("default") + 6 + font.width("✔") + 8);
        int height = rows * ROW + 6 + (header ? ROW : 0);
        var anchor = hits.stream().filter(hit -> hit.control() == control).findFirst();
        int x0 = Math.clamp(anchor.map(Hit::x0).orElse(minX), minX, maxX - width);
        int y0 = drop.map(hit -> Math.min(hit.y1() + 1, screenBottom - height)).orElse(identityY - 2 - height);
        int x1 = x0 + width, y1 = y0 + height;
        hits.add(new Hit(x0, y0, x1, y1, NOTHING, null));
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 200);
        // Over the details' own text, a list needs a darker ground to read.
        if (drop.isPresent()) graphics.fill(x0, y0, x1, y1, 0xFF101010);
        panel(graphics, x0, y0, x1, y1, EDGE);
        int y = y0 + 3;
        if (header) {
            graphics.drawString(font, control.title, x0 + 6, y + 2, MUTED, false);
            int at = x0 + 6 + font.width(control.title) + 8;
            if (filter.isEmpty()) graphics.drawString(font, "type to filter", at, y + 2, DIM, false);
            else graphics.drawString(font, filter + "_", at, y + 2, WHITE, false);
            y += ROW;
        }
        if (options.isEmpty()) graphics.drawString(font, "No matches", x0 + 6 + KeyBadge.width("9") + 5, y + 2, DIM, false);
        int number = 0;
        for (int i = 0; i < rows; i++) {
            int index = scroll + i;
            if (index >= options.size()) break;
            var option = options.get(index);
            int rowY = y + i * ROW;
            if (!option.choice()) {
                hits.add(new Hit(x0 + 2, rowY, x1 - 2, rowY + ROW, NOTHING, null));
                if (option.row() == Row.DISABLED) {
                    graphics.drawString(font, font.plainSubstrByWidth(option.label(), x1 - x0 - 24), x0 + 6 + KeyBadge.width("9") + 5, rowY + 2, DIM, false);
                    if (option.current()) graphics.drawString(font, "✔", x1 - 6 - font.width("✔"), rowY + 2, DIM, false);
                    if (within(mouseX, mouseY, x0 + 2, rowY, x1 - 2, rowY + ROW)) reason = option.note();
                    continue;
                }
                if (option.row() == Row.NOTE) {
                    graphics.drawString(font, font.plainSubstrByWidth(option.label(), x1 - x0 - 12), x0 + 6 + KeyBadge.width("9") + 5, rowY + 2, DIM, false);
                    continue;
                }
                // A machine-style heading: a status dot, its name, and a quiet note at the right.
                int dotX = x0 + 7, dotY = rowY + 4;
                if (option.color() != 0) graphics.fill(dotX, dotY, dotX + 4, dotY + 4, option.color());
                else graphics.renderOutline(dotX, dotY, 4, 4, MUTED);
                int noteWidth = option.note().isEmpty() ? 0 : font.width(option.note()) + 6;
                graphics.drawString(font, font.plainSubstrByWidth(option.label(), x1 - x0 - 24 - noteWidth), dotX + 8, rowY + 2, MUTED, false);
                if (noteWidth > 0) graphics.drawString(font, option.note(), x1 - 6 - font.width(option.note()), rowY + 2, DIM, false);
                continue;
            }
            // The mouse takes the highlight only when it moves, so a resting cursor doesn't fight the arrow keys.
            if (mouseMoved && within(mouseX, mouseY, x0 + 2, rowY, x1 - 2, rowY + ROW)) highlight = index;
            if (index == highlight) graphics.fill(x0 + 2, rowY, x1 - 2, rowY + ROW, HOVER);
            hits.add(new Hit(x0 + 2, rowY, x1 - 2, rowY + ROW, () -> pick(index), null));
            int at = x0 + 6;
            if (number < 9) KeyBadge.draw(graphics, String.valueOf(++number), at, rowY + 1);
            at += KeyBadge.width("9") + 5;
            switch (control.mark) {
                case BODY -> { PORTRAITS.render(graphics, option.value(), at, rowY + 1, 10); at += 13; }
                case PROJECT -> { graphics.fill(at + 2, rowY + 3, at + 8, rowY + 9, option.color()); at += 13; }
                case PROVIDER -> { ProviderIcon.render(graphics, option.value(), at, rowY + 2); at += 13; }
                default -> {}
            }
            int end = x1 - 6;
            int room = end - at - font.width("✔") - 6 - (option.isDefault() ? font.width("default") + 6 : 0);
            graphics.drawString(font, font.plainSubstrByWidth(option.label(), room), at, rowY + 2, WHITE, false);
            if (option.current()) graphics.drawString(font, "✔", end - font.width("✔"), rowY + 2, WHITE, false);
            if (option.isDefault()) graphics.drawString(font, "default", end - font.width("✔") - 6 - font.width("default"), rowY + 2, DIM, false);
        }
        if (options.size() > rows) {
            // A thin bar shows where the visible rows sit in a longer list.
            int track = rows * ROW, thumb = Math.max(6, track * rows / options.size()), top = y + (track - thumb) * scroll / Math.max(1, options.size() - rows);
            graphics.fill(x1 - 3, top, x1 - 2, top + thumb, 0x80FFFFFF);
        }
        graphics.pose().popPose();
        if (reason != null && !reason.isEmpty()) graphics.renderTooltip(font, Component.literal(reason), mouseX, mouseY);
    }

    private void behaviorPanel(GuiGraphics graphics, int widest, int mouseX, int mouseY) {
        var b = behaviors.get();
        int columns = columns(), rows = 0, labelWidth = 0;
        for (int c = 0; c < columns; c++) {
            var actions = columnActions(c);
            rows = Math.max(rows, actions.length);
            for (var action : actions) labelWidth = Math.max(labelWidth, font.width(action[1]));
            labelWidth = Math.max(labelWidth, font.width(b.world ? "Behavior" : STATES[c][1]));
        }
        int colW = KeyBadge.width("9") + 4 + labelWidth + 26;
        int footer = Math.max(font.width("These are your defaults"), KeyBadge.width("D") + 4 + font.width("Make these my defaults")) + 12;
        int width = Math.max(footer, 8 + colW * columns + 6), height = 3 + ROW + rows * ROW + 4 + ROW + 3;
        // It opens below its row, its right edge on the details' own.
        var anchor = hits.stream().filter(hit -> hit.control() == behavior).findFirst();
        int right = Math.min(widest, detailsX1 + 3);
        int x0 = Math.max(popupX0, right - width), y0 = anchor.map(hit -> Math.min(hit.y1() + 1, screenBottom - height)).orElse(identityY - 2 - height);
        if (inline) { x0 = Math.clamp(behaviorX - 6, popupX0, popupX1 - width); y0 = identityY - 2 - height; }
        int x1 = x0 + width, y1 = y0 + height;
        hits.add(new Hit(x0, y0, x1, y1, NOTHING, null));
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 200);
        if (!inline) graphics.fill(x0, y0, x1, y1, 0xFF101010);
        panel(graphics, x0, y0, x1, y1, EDGE);
        for (int c = 0; c < columns; c++) {
            int x = x0 + 6 + c * colW;
            String title = b.world ? "Behavior" : STATES[c][1];
            graphics.drawString(font, title, x, y0 + 5, c == column ? WHITE : MUTED, false);
            var actions = columnActions(c);
            for (int r = 0; r < actions.length; r++) {
                int rowY = y0 + 3 + ROW + r * ROW;
                boolean chosen = current(c).equals(actions[r][0]);
                if (mouseMoved && within(mouseX, mouseY, x - 3, rowY, x - 3 + colW - 2, rowY + ROW)) { column = c; row = r; }
                if (c == column && r == row) graphics.fill(x - 3, rowY, x - 3 + colW - 2, rowY + ROW, HOVER);
                int cc = c, rr = r;
                hits.add(new Hit(x - 3, rowY, x - 3 + colW - 2, rowY + ROW, () -> setBehavior(cc, rr), null));
                int at = x;
                if (c == column) { KeyBadge.draw(graphics, String.valueOf(r + 1), at, rowY + 1); }
                at += KeyBadge.width("9") + 4;
                graphics.drawString(font, actions[r][1], at, rowY + 2, chosen ? WHITE : MUTED, false);
                if (chosen) graphics.drawString(font, "✔", x + colW - 18, rowY + 2, WHITE, false);
            }
        }
        int fy = y1 - ROW - 2;
        graphics.fill(x0 + 4, fy - 3, x1 - 4, fy - 2, 0x20FFFFFF);
        if (b.defaulted()) graphics.drawString(font, "These are your defaults", x0 + 6, fy + 2, DIM, false);
        else {
            int at = x0 + 6 + KeyBadge.draw(graphics, "D", x0 + 6, fy + 1) + 4;
            graphics.drawString(font, "Make these my defaults", at, fy + 2, MUTED, false);
            hits.add(new Hit(x0 + 3, fy, at + font.width("Make these my defaults") + 3, fy + 11, b::makeDefault, null));
        }
        graphics.pose().popPose();
    }

    static void panel(GuiGraphics graphics, int x0, int y0, int x1, int y1, int edge) {
        graphics.fill(x0, y0, x1, y1, PANEL);
        graphics.renderOutline(x0, y0, x1 - x0, y1 - y0, edge);
    }

    static boolean within(int x, int y, int x0, int y0, int x1, int y1) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    static String capitalize(String text) { return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1); }
    static String bodyLabel(String id) { return capitalize(id.substring(id.indexOf(':') + 1).replace('_', ' ')); }

    /** What the composer shows and where, for development checks: each control's label and bounds. */
    JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("focused", focused());
        result.addProperty("keys", keys());
        result.addProperty("list", open == null ? "" : open.title.toLowerCase(Locale.ROOT));
        result.addProperty("highlight", highlight);
        result.addProperty("editingName", editingName);
        result.addProperty("behaviorsOpen", behaviorsOpen);
        result.addProperty("summary", behaviors.get().summary());
        result.addProperty("text", input.getValue());
        result.addProperty("nameDraft", nameDraft);
        var behaviorSettings = new JsonObject();
        behaviors.get().write(behaviorSettings);
        result.add("behaviors", behaviorSettings);
        result.addProperty("behaviorsDefaulted", behaviors.get().defaulted());
        var controls = new JsonArray();
        for (var control : controls()) {
            if (!control.shown.getAsBoolean()) continue;
            var row = new JsonObject();
            row.addProperty("letter", control.letter);
            row.addProperty("title", control.title);
            row.addProperty("label", control == name ? nameValue.get() : control.label.get());
            row.addProperty("locked", control.locked.getAsBoolean());
            if (control.on != null) row.addProperty("on", control.on.getAsBoolean());
            for (var hit : hits) if (hit.control() == control) {
                row.addProperty("x", (hit.x0() + hit.x1()) / 2);
                row.addProperty("y", (hit.y0() + hit.y1()) / 2);
            }
            controls.add(row);
        }
        result.add("controls", controls);
        if (open != null) {
            var options = new JsonArray();
            for (var option : visible()) options.add(option.label());
            result.add("options", options);
        }
        return result;
    }
}
