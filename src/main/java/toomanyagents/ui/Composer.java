package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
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
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import toomanyagents.BodySettings;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * The keyboard composer shared by spawning and chatting. How the agent thinks and where it works sit in rows of
 * settings below the message; who it is (face, name, behaviors, game mode) the host shows as rows beside the chat through details. Keys
 * type into the message; holding the agent key shows each setting's letter, which opens its list, and 1-9 picks from
 * the list. Esc closes a list, then goes to the host.
 */
final class Composer {
    static final int WHITE = 0xFFFFFFFF, MUTED = 0xFF9A9A9A, DIM = 0xFF6E6E6E, ERROR = 0xFFFF9A9A, SOFT = 0xFFD0D0D0;
    static final int PANEL = 0xC0000000, EDGE = 0x30FFFFFF, HOVER = 0x28FFFFFF, ROW = 12;
    // Where the message's text starts; the identity and settings rows start their labels there too.
    private static final int TEXT = 6;

    /** A row in a list. Headings group the choices below them; neither they nor notes can be picked. */
    record Option(String value, String label, int color, boolean isDefault, boolean current, Row row, String note) {
        Option(String value, String label, int color, boolean isDefault, boolean current) { this(value, label, color, isDefault, current, Row.CHOICE, ""); }
        /** A heading's color is its status dot; 0 draws it hollow. */
        static Option heading(String label, int dot, String note) { return new Option("", label, dot, false, false, Row.HEADING, note); }
        static Option note(String label) { return new Option("", label, 0, false, false, Row.NOTE, ""); }
        /** A choice whose note shows when it is hovered, such as what it does. */
        static Option described(String value, String label, boolean current, String note) { return new Option(value, label, 0, false, current, Row.CHOICE, note); }
        /** Shown greyed out and never chosen; hovering it gives the reason. */
        static Option disabled(String value, String label, boolean current, String reason) { return new Option(value, label, 0, false, current, Row.DISABLED, reason); }
        boolean choice() { return row == Row.CHOICE; }
    }
    enum Row { CHOICE, HEADING, NOTE, DISABLED }
    private record Footer(String label, Runnable run) {}
    enum Mark { NONE, PROJECT, PROVIDER, MOB }

    /** One lettered setting: a list to pick from, a switch, or an action. Locked ones show without a key. */
    static final class Control {
        final String letter, title;
        final int key;
        Supplier<String> label = () -> "";
        // Shown on hover, also while locked, such as why it is.
        Supplier<String> tip = () -> "";
        Supplier<List<Option>> options = List::of;
        Consumer<String> choose = value -> {};
        BooleanSupplier shown = () -> true, locked = () -> false, on;
        Runnable action;
        /** Whether the host has placed it above the chat, where its list opens below it; it has no chip then. */
        BooleanSupplier placed = () -> false;
        // Rows under the list that lead elsewhere; clicked only, never keyed.
        final List<Footer> footers = new ArrayList<>();
        Mark mark = Mark.NONE;
        Supplier<String> markValue = () -> "";
        IntSupplier color = () -> WHITE;

        Control(String letter, int key, String title) { this.letter = letter; this.key = key; this.title = title; }
        /** A control with no key: clicked only, with no badge. */
        Control(String title) { this("", InputConstants.UNKNOWN.getValue(), title); }
        boolean keyed() { return !letter.isEmpty(); }
        Control label(Supplier<String> value) { label = value; return this; }
        Control tip(Supplier<String> value) { tip = value; return this; }
        Control options(Supplier<List<Option>> value, Consumer<String> chosen) { options = value; choose = chosen; return this; }
        Control footer(String label, Runnable run) { footers.add(new Footer(label, run)); return this; }
        Control shown(BooleanSupplier value) { shown = value; return this; }
        Control locked(BooleanSupplier value) { locked = value; return this; }
        Control placed(BooleanSupplier value) { placed = value; return this; }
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

        /** "wanders, follows you while working, jumps when it wants you". */
        String summary() {
            if (station) return "stationed at " + stationName;
            if (world) return phrase(behavior);
            var parts = new ArrayList<String>();
            for (var state : STATES) parts.add(phrase(state(state[0])) + (state[2].isEmpty() ? "" : " " + state[2]));
            return String.join(", ", parts);
        }

        /** One word for each state, idle, working and wanting you in that order: {"wanders", "follows", "jumps"}. */
        List<String> verbs() {
            var verbs = new ArrayList<String>();
            for (var state : STATES) verbs.add(switch (state(state[0])) { case "wander" -> "wanders"; case "follow" -> "follows"; case "jump" -> "jumps"; case "spin" -> "spins"; case "look" -> "watches"; default -> "stands"; });
            return verbs;
        }

        private static String phrase(String type) {
            return switch (type) { case "wander" -> "wanders"; case "follow" -> "follows you"; case "jump" -> "jumps"; case "spin" -> "spins"; case "look" -> "watches you"; default -> "stands still"; };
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
    private final List<Control> thinks, works;
    final Control mob, name, behavior, mode;
    private final Supplier<String> nameValue;
    private final Consumer<String> rename;
    private final Supplier<Behaviors> behaviors;
    private final Runnable behaviorsChanged;
    private final List<Hit> hits = new ArrayList<>();
    boolean editingName, behaviorsOpen;
    /** A name just opened for editing is replaced by the first key, like selected text. */
    private boolean skipChar, mouseMoved, freshName;
    private String nameDraft = "", filter = "";
    private Control open;
    private int highlight, scroll, column, row, identityY, barTop, screenBottom, detailsX1, behaviorX;
    /** Whether who the agent is shows on a line above the message, for hosts without details beside it. */
    private BooleanSupplier inline = () -> false;
    interface Portrait { void draw(GuiGraphicsExtractor graphics, int x, int y, int size); }
    private final Portrait portrait;

    /**
     * thinks (model, reasoning, permissions) is the settings row under the message and works (project, folder) the
     * one below it; the details rows edit the mob through mob's list, the name through
     * rename, and behaviors in place, reporting each change through behaviorsChanged.
     */
    Composer(ChatInput input, List<Control> thinks, List<Control> works, Control mob, Portrait portrait, Supplier<String> nameValue, Consumer<String> rename,
             Supplier<Behaviors> behaviors, Runnable behaviorsChanged) {
        this.input = input;
        this.thinks = thinks;
        this.works = works;
        this.mob = mob;
        this.portrait = portrait;
        this.nameValue = nameValue;
        this.rename = rename;
        this.behaviors = behaviors;
        this.behaviorsChanged = behaviorsChanged;
        name = new Control("N", InputConstants.KEY_N, "Name").action(this::editName);
        behavior = new Control("V", InputConstants.KEY_V, "Behaviors").action(this::toggleBehaviors);
        mode = new Control("C", InputConstants.KEY_C, "Game mode").shown(() -> behaviors.get().world && !behaviors.get().station)
            .label(() -> BodySettings.mode(behaviors.get().mode).label)
            .options(() -> {
                var cap = toomanyagents.TooManyAgentsClient.modeCap();
                return java.util.Arrays.stream(BodySettings.Mode.values()).map(m -> {
                    boolean current = m.id.equals(behaviors.get().mode);
                    return m.above(cap) ? Option.disabled(m.id, m.label, current, BodySettings.aboveOwnMode(cap)) : new Option(m.id, m.label, 0, false, current);
                }).toList();
            },
                id -> { behaviors.get().mode = id; behaviorsChanged.run(); });
    }

    private Runnable revealDetails = () -> {};

    /** Called when a key reaches for a details row, so the host can show it. */
    void revealDetails(Runnable reveal) { revealDetails = reveal; }

    private BooleanSupplier detailsShown = () -> true;

    /** Whether the host shows the details rows; without them or the inline identity their keys do nothing. */
    void detailsShown(BooleanSupplier shown) { detailsShown = shown; }

    private Control stop;
    // Clicked rows under the game mode: whether it is a modder, archive and its undo.
    private Control modder = new Control("Modder").shown(() -> false), archive = new Control("Archive").shown(() -> false), undo = new Control("Undo").shown(() -> false);
    private static final String ENTER = "\u21B5";

    /** Sits where Enter's hint does, shown while there is nothing to send. */
    void stop(Control control) { stop = control; }
    void undo(Control control) { undo = control; }
    void archive(Control control) { archive = control; }
    void modder(Control control) { modder = control; }

    private Runnable send = () -> {};

    /** What clicking Enter's hint does. */
    void onSend(Runnable action) { send = action; }

    /** The key that brings typing here from elsewhere, shown in the empty bar while the agent key is held. */
    private Supplier<String> typeKey = () -> null;
    void typeKey(Supplier<String> key) { typeKey = key; }

    /** Your words on a call that the agent hasn't been given yet: they fill in the empty message as they are heard. */
    private Supplier<String> heard = () -> "";
    void heard(Supplier<String> words) { heard = words; }

    /** The heard words, wrapped to the message, while it has none of your own. */
    List<FormattedCharSequence> heardLines() {
        String words = input.getValue().isEmpty() ? heard.get() : "";
        return words.isBlank() ? List.of() : input.font().split(Component.literal(words).withStyle(net.minecraft.ChatFormatting.ITALIC), input.getWidth() - 8);
    }

    /** When to keep the identity on a line above the message instead of in the host's details or page. */
    Composer inline(BooleanSupplier value) { inline = value; return this; }

    private Control corner;

    /** An action at the top right of the message, with an arrow. Its key comes before the others'. */
    Composer corner(Control control) { corner = control; return this; }

    // Whether the host draws the corner control itself, among its own.
    private BooleanSupplier cornerPlaced = () -> false;
    void cornerPlaced(BooleanSupplier value) { cornerPlaced = value; }
    /** Draws the corner control ending at right, on the row with its top at y, where there is one. Returns where it starts. */
    int corner(GuiGraphicsExtractor graphics, int right, int y, int mouseX, int mouseY) {
        if (!cornerShown()) return right;
        int x = right - chipWidth(corner);
        chip(graphics, corner, x, y + 1, mouseX, mouseY);
        return x - 10;
    }
    /** The top of the row over the message that the corner control is on. */
    int cornerY() { return identityY - 1; }
    private boolean cornerShown() { return corner != null && corner.shown.getAsBoolean(); }

    private static final String[] UP = {"...#...", "..###..", ".#.#.#.", "...#...", "...#...", "...#...", "...#..."};

    private boolean detail(Control control) { return control == mob || control == name || control == behavior || control == mode; }

    private BooleanSupplier focused = () -> true;

    /** Whether typed keys reach this composer, rather than another field of its host. */
    void focus(BooleanSupplier value) { focused = value; }
    boolean focused() { return focused.getAsBoolean(); }

    /** While the agent key is held, letters and numbers are commands and their keys show. */
    static boolean keys() { return AgentKey.down(); }

    /** Keys show only where they act: on the composer that has the keyboard. */
    private boolean keysShown() { return keys() && focused(); }

    /** A list, the behaviors or the name is open, and takes Esc. */
    boolean busy() { return open != null || editingName || behaviorsOpen; }
    /** Puts away what is open. A name being edited is kept, as Enter keeps it; only Esc drops it. */
    void close() { open = null; behaviorsOpen = false; if (editingName) commitName(true); }

    private List<Control> controls() {
        var all = new ArrayList<Control>();
        if (corner != null) all.add(corner);
        all.addAll(thinks);
        all.addAll(works);
        all.add(mob);
        all.add(name);
        all.add(behavior);
        all.add(mode);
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
        // Making an agent a modder takes a click.
        if (!usable(control) || control == modder) return;
        if (!control.list()) { if (control.on != null) control.action.run(); return; }
        var options = control.options.get();
        int next = nextChoice(options, currentChoice(options), direction);
        if (next >= 0) control.choose.accept(options.get(next).value());
    }

    private void editName() {
        // A click in the box only ends its selection.
        if (editingName) { freshName = false; return; }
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

    /** What each column can choose: a world agent's one behavior, or a project agent's three states alike. */
    private String[][] columnActions() { return behaviors.get().world ? WORLD_ACTIONS : ACTIONS; }

    private int columns() { return behaviors.get().world ? 1 : 3; }

    private String current(int column) {
        var b = behaviors.get();
        return b.world ? b.behavior : b.state(STATES[column][0]);
    }

    private void setBehavior(int column, int index) {
        var actions = columnActions();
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
        boolean enter = key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER;
        if (keys()) {
            var control = control(key);
            if (control.isPresent()) { press(control.get()); return true; }
        }
        // An open list or panel stays open for modifiers on their own.
        if ((open != null || behaviorsOpen) && modifier(key)) return true;
        if (editingName) {
            if (enter) commitName(true);
            else if (key == InputConstants.KEY_ESCAPE) commitName(false);
            else if (key == InputConstants.KEY_BACKSPACE && !nameDraft.isEmpty()) {
                nameDraft = freshName ? "" : nameDraft.substring(0, nameDraft.length() - 1);
                freshName = false;
            }
            else skipChar = false;
            return true;
        }
        // A list whose options went away while it was open (BB gone, a catalog cleared) is closed.
        if (open != null && open.options.get().isEmpty()) open = null;
        if (open != null) {
            boolean search = searchable(open);
            if (search && key == InputConstants.KEY_BACKSPACE && !filter.isEmpty()) refilter(filter.substring(0, filter.length() - 1));
            else if (search && key == InputConstants.KEY_ESCAPE && !filter.isEmpty()) refilter("");
            // Once a filter is typed, digits extend it, as in "gpt-5".
            else if (key >= InputConstants.KEY_1 && key <= InputConstants.KEY_9 && filter.isEmpty()) pick(numbered(key - InputConstants.KEY_1));
            else if (key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN) {
                highlight = Math.max(0, nextChoice(visible(), highlight, key == InputConstants.KEY_DOWN ? 1 : -1));
                // A heading above the first choice stays in view.
                int top = highlight > 0 && !visible().get(highlight - 1).choice() ? highlight - 1 : highlight;
                scroll = Math.clamp(scroll, Math.max(0, highlight - visibleRows(open) + 1), top);
            }
            else if (enter) pick(highlight);
            else if (key == InputConstants.KEY_ESCAPE) open = null;
            else if (search) skipChar = false;
            // Typing anything else puts the list away and goes to the message; a held key that isn't a setting does nothing.
            else if (!keys()) { open = null; return type(key, scanCode, modifiers, submit); }
            return true;
        }
        if (behaviorsOpen) {
            var actions = columnActions();
            if (key == InputConstants.KEY_LEFT || key == InputConstants.KEY_RIGHT) {
                column = Math.clamp(column + (key == InputConstants.KEY_RIGHT ? 1 : -1), 0, columns() - 1);
                row = Math.max(0, index(columnActions(), current(column)));
            }
            else if (key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN) row = Math.floorMod(row + (key == InputConstants.KEY_DOWN ? 1 : -1), actions.length);
            else if (enter || key == InputConstants.KEY_SPACE) setBehavior(column, row);
            else if (key >= InputConstants.KEY_1 && key <= InputConstants.KEY_9) setBehavior(column, key - InputConstants.KEY_1);
            else if (key == InputConstants.KEY_D) behaviors.get().makeDefault();
            else if (key == InputConstants.KEY_ESCAPE) behaviorsOpen = false;
            else if (!keys()) { behaviorsOpen = false; return type(key, scanCode, modifiers, submit); }
            return true;
        }
        return type(key, scanCode, modifiers, submit);
    }

    private static boolean modifier(int key) {
        return key == InputConstants.KEY_LSHIFT || key == InputConstants.KEY_RSHIFT || key == InputConstants.KEY_LCONTROL || key == InputConstants.KEY_RCONTROL
            || key == InputConstants.KEY_LALT || key == InputConstants.KEY_RALT || key == Keys.KEY_LSUPER || key == Keys.KEY_RSUPER || key == InputConstants.KEY_CAPSLOCK;
    }

    /** A key for the message: Enter sends, Shift+Enter adds a line, and Esc is the host's. */
    private boolean type(int key, int scanCode, int modifiers, Runnable submit) {
        boolean enter = key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER;
        if (key == InputConstants.KEY_ESCAPE) return false;
        if (enter && (modifiers & Keys.MOD_SHIFT) != 0) input.insertText("\n");
        else if (enter) submit.run();
        else { skipChar = false; input.keyPressed(key, scanCode, modifiers); }
        return true;
    }

    private java.util.Optional<Control> control(int key) {
        for (var control : controls()) {
            boolean reachable = !detail(control) || inline.getAsBoolean() || detailsShown.getAsBoolean();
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
        boolean filterChar = Character.isLetter(character) || character == ' ' || character == '-' || !filter.isEmpty() && (Character.isDigit(character) || character == '.');
        if (open != null && searchable(open) && filterChar) refilter(filter + character);
        if (open != null || behaviorsOpen) return true;
        return input.charTyped(character, modifiers);
    }

    private void refilter(String text) {
        filter = text;
        highlight = scroll = 0;
    }

    /** Clicks land on the composer's own parts; anything else closes an open list and returns false. */
    boolean mouseClicked(double x, double y, int button) {
        if (button != InputConstants.MOUSE_BUTTON_LEFT) return false;
        for (int i = hits.size() - 1; i >= 0; i--) {
            var hit = hits.get(i);
            if (hit.contains(x, y)) { hit.action().run(); return true; }
        }
        // A click away from a name being edited keeps it and still lands where it was aimed.
        boolean wasOpen = open != null || behaviorsOpen;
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
     * own height; send names what Enter does, or is blank to show stop instead, and status wraps above everything. Open lists draw later, in
     * renderPopups, so they cover the host's details too.
     */
    void render(GuiGraphicsExtractor graphics, int x0, int x1, int bottom, String prompt, String send, boolean sendReady,
                String status, boolean error, int mouseX, int mouseY, float partial) {
        hits.clear();
        var rows = settingsRows(x1 - x0);
        int chipsY = bottom - ROW - 2, extra = extraHeight(rows);
        int barY1 = chipsY - extra - 3, barY0 = barY1 - input.getHeight() - 3;
        barTop = barY0;
        boolean inline = this.inline.getAsBoolean();
        identityY = barY0 - (inline || cornerShown() ? 13 : 1);
        screenBottom = bottom;
        popupX0 = x0;
        popupX1 = x1;

        input.setFocused(focused() && !busy());
        // A filter and the name aren't text fields, so they ask for typed characters themselves.
        //? if >=26.3
        Minecraft.getInstance().textInputManager().onTextInputFocusChange(this, focused() && (editingName || open != null && searchable(open)));
        panel(graphics, x0, barY0, x1, barY1, focused() ? 0x90FFFFFF : EDGE);
        boolean stopping = send.isEmpty() && stop != null && stop.shown.getAsBoolean();
        int sendWidth = !send.isEmpty() ? KeyBadge.width(ENTER) + 3 + font.width(send) : stopping ? (usable(stop) ? KeyBadge.width(stop.letter) + 3 : 0) + font.width(stop.label.get()) : 0;
        int sendX = x1 - 6 - sendWidth, textX = x0 + TEXT;
        input.setX(textX - 4);
        input.setY(barY0 + 2);
        input.setWidth(sendX - 8 - textX + 4);
        var heard = heardLines();
        if (!heard.isEmpty()) {
            // Said, not typed: the latest lines, as many as the message has room for.
            int shown = Math.clamp((input.getHeight() - 8) / 9, 1, heard.size());
            for (int i = 0; i < shown; i++) graphics.text(input.font(), heard.get(heard.size() - shown + i), textX, barY0 + 6 + i * 9, MUTED, false);
        } else if (input.getValue().isEmpty()) {
            int x = textX;
            String typeKey = this.typeKey.get();
            if (typeKey != null && !focused()) x += badgeAnyway(graphics, typeKey, x, barY0 + 5) + 4;
            var chat = input.font();
            graphics.text(chat, chat.plainSubstrByWidth(prompt, sendX - 8 - x), x, barY0 + 6, DIM, false);
        }
        // Without its caret while heard words fill it, so they don't read as typed.
        if (heard.isEmpty() && (focused() || !input.getValue().isEmpty())) input./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(graphics/*? if <26.4 {*//*, mouseX, mouseY, partial*//*?}*/);
        hits.add(new Hit(textX - 2, barY0, sendX - 4, barY1, this::close, null));
        if (!send.isEmpty()) {
            if (sendReady) {
                if (within(mouseX, mouseY, sendX - 3, barY1 - 17, x1 - 3, barY1 - 5)) graphics.fill(sendX - 3, barY1 - 17, x1 - 3, barY1 - 5, 0x70000000);
                hits.add(new Hit(sendX - 3, barY1 - 17, x1 - 3, barY1 - 5, this.send, null));
            }
            KeyBadge.draw(graphics, ENTER, sendX, barY1 - 15);
            graphics.text(font, send, sendX + KeyBadge.width(ENTER) + 3, barY1 - 14, sendReady ? MUTED : DIM, false);
        } else if (stopping) {
            if (usable(stop)) {
                if (within(mouseX, mouseY, sendX - 3, barY1 - 17, x1 - 3, barY1 - 5)) graphics.fill(sendX - 3, barY1 - 17, x1 - 3, barY1 - 5, 0x70000000);
                hits.add(new Hit(sendX - 3, barY1 - 17, x1 - 3, barY1 - 5, () -> press(stop), stop));
            }
            int x = sendX;
            if (usable(stop)) x += badge(graphics, stop.letter, x, barY1 - 15) + 3;
            graphics.text(font, stop.label.get(), x, barY1 - 14, usable(stop) ? MUTED : DIM, false);
        }

        int identityX1 = x1 - 3;
        if (!cornerPlaced.getAsBoolean()) identityX1 = corner(graphics, identityX1, cornerY(), mouseX, mouseY);
        if (inline) identityLine(graphics, x0 + TEXT, identityY, identityX1, mouseX, mouseY);

        int y = chipsY - extra;
        for (var row : rows) {
            int x = x0 + TEXT;
            for (int i = 0; i < row.size(); i++) {
                var control = row.get(i);
                x = chip(graphics, control, i == 0 ? x - hang(control) : x + gapBefore(control), y, mouseX, mouseY);
            }
            y += ROW + 3;
        }

        var lines = statusLines(status, x1 - x0);
        for (int i = 0; i < lines.size(); i++) graphics.text(font, lines.get(i), x0 + 2, identityY - 12 * (lines.size() - i), error ? ERROR : MUTED, true);
    }

    /** The status, wrapped to the composer's width, above everything else. */
    private List<FormattedCharSequence> statusLines(String status, int width) {
        return status.isEmpty() ? List.of() : font.split(Component.literal(status), width - 4);
    }

    /** How much room the status takes above the composer. */
    int statusHeight(String status, int width) { return 12 * statusLines(status, width).size(); }

    private int popupX0, popupX1, behaviorsX0;

    /** Where the open behaviors panel begins, below 0 when it reaches over the sidebar. */
    int reach() { return behaviorsOpen ? Math.min(0, behaviorsX0) : 0; }

    /** The open list or behaviors panel, over everything else. widest is how far right a details list may reach. */
    void renderPopups(GuiGraphicsExtractor graphics, int widest, int mouseX, int mouseY) {
        if (open != null) list(graphics, open, widest, mouseX, mouseY);
        if (behaviorsOpen) behaviorPanel(graphics, widest, mouseX, mouseY);
        if (open == null && !behaviorsOpen) {
            // Hovering a control names its keys, which work while this composer has the keyboard.
            if (focused() && !busy()) hits.stream().filter(hit -> hit.control() != null && keyable(hit.control()) && hit.contains(mouseX, mouseY)).findFirst()
                .ifPresent(hit -> KeyBadge.tooltip(graphics, tipName(hit.control()), hit.control().letter, mouseX, mouseY, widest, screenBottom + 2));
            hits.stream().filter(hit -> hit.control() != null && !hit.control().tip.get().isEmpty() && hit.contains(mouseX, mouseY)).findFirst()
                .ifPresent(hit -> graphics.setTooltipForNextFrame(font, font.split(Component.literal(hit.control().tip.get()), 220), mouseX, mouseY));
            return;
        }
        // Anything the host draws later can't fall through the open panel.
        Draw.flush(graphics);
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
     * Who the agent is, as rows between x and x1 from y: [N] name, [B] face and mob, [V] behaviors, [C] game mode, then whether it is a modder, Archive and Undo.
     * Only rows wholly between clipTop and clipBottom take clicks. Returns where the rows end.
     */
    int details(GuiGraphicsExtractor graphics, int x, int y, int x1, int clipTop, int clipBottom, int mouseX, int mouseY) {
        detailsX1 = x1;
        // Keys sit in a gutter, shown while the agent key is held.
        int at = x + KeyBadge.width("W") + 5;
        // N: the name.
        int next = detailRow(graphics, name, 10, x, y, x1, editingName, clipTop, clipBottom, mouseX, mouseY);
        nameText(graphics, at, y, x1, false);
        y = next;
        // B: a text-sized face and the mob's name.
        next = detailRow(graphics, mob, 10, x, y, x1, open == mob, clipTop, clipBottom, mouseX, mouseY);
        portrait.draw(graphics, at, y, 10);
        graphics.text(font, Draw.ellipsis(mobLabel(mob.markValue.get()), x1 - at - 14), at + 14, y + 1, SOFT, false);
        y = next;
        // V: each state beside what the body does in it. A station's agent follows its station, shown with its environment.
        if (!behaviors.get().station) {
            var rows = behaviors.get().rows();
            next = detailRow(graphics, behavior, rows.size() * 12 - 2, x, y, x1, behaviorsOpen, clipTop, clipBottom, mouseX, mouseY);
            int labels = rows.stream().mapToInt(row -> row[0].isEmpty() ? 0 : font.width(row[0]) + 8).max().orElse(0);
            for (int i = 0; i < rows.size(); i++) {
                int rowY = y + 1 + i * 12;
                graphics.text(font, rows.get(i)[0], at, rowY, DIM, false);
                graphics.text(font, Draw.ellipsis(rows.get(i)[1], x1 - at - labels), at + labels, rowY, SOFT, false);
            }
            y = next;
        }
        // C: a world agent's game mode.
        if (mode.shown.getAsBoolean()) {
            next = detailRow(graphics, mode, 10, x, y, x1, open == mode, clipTop, clipBottom, mouseX, mouseY);
            graphics.text(font, Draw.ellipsis(mode.label.get(), x1 - at), at, y + 1, SOFT, false);
            y = next;
        }
        y = clickedRow(graphics, modder, MODDER, x, y, x1, at, clipTop, clipBottom, mouseX, mouseY);
        y = clickedRow(graphics, archive, InventoryAgentSidebar.ARCHIVE, x, y, x1, at, clipTop, clipBottom, mouseX, mouseY);
        return clickedRow(graphics, undo, UNDO, x, y, x1, at, clipTop, clipBottom, mouseX, mouseY);
    }

    /** The name, or the box it is edited in, no further than x1. */
    private void nameText(GuiGraphicsExtractor graphics, int x, int y, int x1, boolean shadow) {
        if (!editingName) { graphics.text(font, Draw.ellipsis(nameValue.get(), x1 - x), x, y + 1, WHITE, shadow); return; }
        int boxW = Math.min(x1 - x + 2, Math.max(font.width(nameDraft), 30) + 10);
        graphics.fill(x - 2, y - 1, x - 2 + boxW, y + 10, 0xFF000000);
        // Of a name longer than the box, the end that is being typed shows.
        String shown = font.plainSubstrByWidth(nameDraft, boxW - 10, true);
        if (freshName) graphics.fill(x - 1, y, x + font.width(shown), y + 9, 0xFF4A4A4A);
        graphics.outline(x - 2, y - 1, boxW, 11, 0x90FFFFFF);
        graphics.text(font, shown, x, y + 1, WHITE, false);
        if (System.currentTimeMillis() / 500 % 2 == 0) graphics.text(font, "_", x + font.width(shown), y + 1, WHITE, false);
    }

    /**
     * A new agent on its page, after its body: its name, and beside it what it does, in lines step apart.
     * They fill three lines from y, whichever kind of agent it is.
     */
    void page(GuiGraphicsExtractor graphics, int x, int y, int x1, int step, int mouseX, int mouseY) {
        detailsX1 = x1;
        var rows = new ArrayList<String[]>();
        boolean world = behaviors.get().world;
        for (var row : behaviors.get().rows()) rows.add(world ? new String[] {"Behavior", row[1]} : row);
        int behaviorRows = rows.size();
        // Each on a line of its own, a modder's with a box to tick.
        var settings = new ArrayList<Control>();
        if (mode.shown.getAsBoolean()) { settings.add(mode); rows.add(new String[] {"Mode", mode.label.get()}); }
        if (modder.shown.getAsBoolean()) { settings.add(modder); rows.add(new String[] {modder.label.get(), ""}); }
        int labels = rows.stream().mapToInt(row -> font.width(row[0])).max().orElse(0) + 8, values = rows.stream().mapToInt(row -> font.width(row[1])).max().orElse(0);
        // In a narrow chat the name keeps some room.
        int at = Math.max(x + 44, Math.min(x + 116, x1 - labels - values));
        int top = y + (3 - rows.size()) * step / 2;
        part(graphics, behavior, at, top, Math.min(x1, at + labels + values), top + behaviorRows * step, behaviorsOpen, mouseX, mouseY);
        for (int i = 0; i < rows.size(); i++) {
            int rowTop = top + i * step, rowY = rowTop + (step - 8) / 2;
            var setting = i < behaviorRows ? null : settings.get(i - behaviorRows);
            if (setting != null) part(graphics, setting, at, rowTop, Math.min(x1, at + labels + (setting == modder ? 6 : values)), rowTop + step, open == setting, mouseX, mouseY);
            if (setting == modder) checkbox(graphics, at + labels, rowY + 1, modder.on.getAsBoolean(), modder.on.getAsBoolean() ? WHITE : MUTED);
            graphics.text(font, rows.get(i)[0], at, rowY, DIM, false);
            graphics.text(font, Draw.ellipsis(font, rows.get(i)[1], x1 - at - labels), at + labels, rowY, WHITE, false);
        }
        int room = at - 10 - x, width = Math.min(room, font.width(editingName ? nameDraft : nameValue.get())), nameY = y + (3 * step - 10) / 2;
        part(graphics, name, x, nameY, x + width, nameY + 10, editingName, mouseX, mouseY);
        if (!editingName && usable(name)) for (int dash = x; dash < x + width - 2; dash += 4) graphics.fill(dash, nameY + 11, dash + 2, nameY + 12, DIM);
        nameText(graphics, x, nameY, x + room, false);
    }

    /** A part of the page that edits a setting. */
    private void part(GuiGraphicsExtractor graphics, Control control, int x0, int y0, int x1, int y1, boolean active, int mouseX, int mouseY) {
        if (usable(control) && (active || within(mouseX, mouseY, x0 - 4, y0, x1 + 4, y1))) graphics.fill(x0 - 4, y0, x1 + 4, y1, 0x18FFFFFF);
        place(graphics, control, x0 - 4, y0, x1 + 4, y1, () -> press(control));
    }

    /** Takes clicks for a control its host draws, and shows its key to its left. */
    void place(GuiGraphicsExtractor graphics, Control control, int x0, int y0, int x1, int y1, Runnable click) {
        if (!usable(control)) { tipOnly(control, x0, y0, x1, y1); return; }
        hits.add(new Hit(x0, y0, x1, y1, click, control));
        if (badged(control)) KeyBadge.draw(graphics, control.letter, x0 - KeyBadge.width(control.letter) - 2, (y0 + y1 - KeyBadge.ROW) / 2);
    }

    /** A row that's clicked only, so its gutter shows an icon instead of a key. Its label's lines wrap, so a warning can follow it. */
    private int clickedRow(GuiGraphicsExtractor graphics, Control control, String[] icon, int x, int y, int x1, int at,
                           int clipTop, int clipBottom, int mouseX, int mouseY) {
        if (!control.shown.getAsBoolean()) return y;
        var lines = new ArrayList<FormattedCharSequence>();
        for (String line : control.label.get().split("\n")) lines.addAll(font.split(Component.literal(line), x1 - at));
        int next = detailRow(graphics, control, lines.size() * 12 - 2, x, y, x1, false, clipTop, clipBottom, mouseX, mouseY);
        int color = usable(control) ? control.color.getAsInt() : DIM;
        // Icons are drawn seven pixels wide.
        Draw.pattern(graphics, icon, x + 1, y + 1, 7F / icon[0].length(), color);
        for (int i = 0; i < lines.size(); i++) graphics.text(font, lines.get(i), at, y + 1 + i * 12, color, false);
        return next;
    }

    private static final String[] MODDER = {"#.#....", "###....", ".###...", "..###..", "...###.", "....###", ".....##"};
    private static final String[] UNDO = {"..#....", ".##....", "######.", ".##...#", "..#...#", "......#", "..####."};

    /** A locked control with a tip still shows it on hover, though a click does nothing. */
    private void tipOnly(Control control, int x0, int y0, int x1, int y1) {
        if (control.shown.getAsBoolean() && !control.tip.get().isEmpty()) hits.add(new Hit(x0, y0, x1, y1, () -> {}, control));
    }

    /** A details row's key, hover and click; height is its content's. Returns where the next row starts. */
    private int detailRow(GuiGraphicsExtractor graphics, Control control, int height, int x, int y, int x1, boolean active,
                          int clipTop, int clipBottom, int mouseX, int mouseY) {
        int y0 = y - 3, y1 = y + height + 2;
        boolean editable = usable(control) && !(control == behavior && behaviors.get().station);
        if (editable && y0 >= clipTop && y1 <= clipBottom) {
            if (active || within(mouseX, mouseY, x - 4, y0, x1 + 4, y1)) graphics.fill(x - 4, y0, x1 + 4, y1, active ? 0x18FFFFFF : 0x0CFFFFFF);
            hits.add(new Hit(x - 4, y0, x1 + 4, y1, () -> press(control), control));
        } else if (y0 >= clipTop && y1 <= clipBottom) tipOnly(control, x - 4, y0, x1 + 4, y1);
        if (keysShown() && editable && control.keyed()) KeyBadge.draw(graphics, control.letter, x, y + (Math.min(height, 12) - KeyBadge.ROW) / 2);
        return y1 + 4;
    }

    /** For hosts without details: [B] face  [N] name  [V] behaviors  [C] game mode  and whether it is a modder, on one line above the message. */
    private void identityLine(GuiGraphicsExtractor graphics, int x, int y, int x1, int mouseX, int mouseY) {
        int key = 3;
        // B: the face, its badge left of where the message's text starts.
        int w = 10, hang = keysShown() && usable(mob) ? KeyBadge.width("B") + key : 0;
        if (usable(mob)) {
            if (open == mob || within(mouseX, mouseY, x - hang - 2, y - 1, x + w + 2, y + 10)) graphics.fill(x - hang - 2, y - 1, x + w + 2, y + 10, 0x70000000);
            hits.add(new Hit(x - hang - 2, y - 1, x + w + 2, y + 10, () -> press(mob), mob));
        } else tipOnly(mob, x - 2, y - 1, x + w + 2, y + 10);
        if (hang > 0) badge(graphics, "B", x - hang, y - 1);
        portrait.draw(graphics, x, y - 1, 10);
        x += w + 8;
        int at;
        // The game mode and modder keep their room at the end. The game mode's hidden badge goes before it, as in the settings row.
        int modeLead = gapBefore(mode) - 6, modderLead = gapBefore(modder);
        int extrasWidth = (mode.shown.getAsBoolean() ? modeLead + chipWidth(mode) + 10 : 0) + (modder.shown.getAsBoolean() ? modderLead + chipWidth(modder) : 0);
        // N: the name, edited in place.
        int nameX1 = Math.max(x + KeyBadge.width("N") + key + 30, x1 - extrasWidth - KeyBadge.width("V") - key - 24);
        String shownName = editingName ? nameDraft : nameValue.get();
        w = Math.min(nameX1 - x, KeyBadge.width("N") + key + Math.max(font.width(shownName), editingName ? 30 : 0));
        if (within(mouseX, mouseY, x - 2, y - 1, x + w + 2, y + 10) && !editingName && usable(name)) graphics.fill(x - 2, y - 1, x + w + 2, y + 10, 0x70000000);
        hits.add(new Hit(x - 2, y - 1, x + w + 2, y + 10, () -> press(name), name));
        at = x;
        at += badge(graphics, "N", at, y - 1) + key;
        nameText(graphics, at, y, nameX1, true);
        x += w + 8;
        // V: behaviors, a world agent's as a phrase and any other's as each state's icon and word.
        var b = behaviors.get();
        int room = Math.max(0, x1 - extrasWidth - x - 16);
        List<String> words = b.world || b.station ? List.of(b.summary()) : b.verbs();
        boolean icons = words.size() == STATE_ICONS.length;
        int full = 0;
        for (int i = 0; i < words.size(); i++) full += (i > 0 ? 8 : 0) + (icons ? 10 : 0) + font.width(words.get(i));
        boolean editable = !b.station;
        w = (!editable ? 0 : KeyBadge.width("V") + key) + Math.min(full, room);
        if (editable) {
            if (behaviorsOpen || within(mouseX, mouseY, x - 2, y - 1, x + w + 2, y + 10)) graphics.fill(x - 2, y - 1, x + w + 2, y + 10, 0x70000000);
            hits.add(new Hit(x - 2, y - 1, x + w + 2, y + 10, () -> press(behavior), behavior));
        }
        at = x;
        if (editable) at += badge(graphics, "V", at, y - 1) + key;
        behaviorX = at;
        int end = at + room;
        for (int i = 0; i < words.size() && at < end; i++) {
            if (i > 0) at += 8;
            if (icons) { stateIcon(graphics, STATE_ICONS[i], at, y + 1); at += 10; }
            String word = words.get(i);
            if (at + font.width(word) > end) word = font.plainSubstrByWidth(word, Math.max(0, end - at - font.width("…"))).stripTrailing() + "…";
            graphics.text(font, word, at, y + 1, MUTED, true);
            at += font.width(word);
        }
        // C: a world agent's game mode, then whether it is a modder.
        at = x + w + 10 + modeLead;
        if (mode.shown.getAsBoolean()) at = chip(graphics, mode, at, y, mouseX, mouseY) + modderLead;
        if (modder.shown.getAsBoolean()) chip(graphics, modder, at, y, mouseX, mouseY);
    }

    /** Idle, working and wanting you, as the faces show them: a still frame, a frame with its light running, a call. */
    private static final String[][] STATE_ICONS = {
        {"+++++++", "+.....+", "+.....+", "+.....+", "+.....+", "+.....+", "+++++++"},
        {"####+++", "#.....+", "#.....+", "+.....+", "+.....+", "+.....+", "+++++++"},
        {"+++++++", "+..#..+", "+..#..+", "+..#..+", "+.....+", "+..#..+", "+++++++"}};

    /** '#' is drawn solid, with the text's shadow, and '+' faint. */
    private static void stateIcon(GuiGraphicsExtractor graphics, String[] icon, int x, int y) {
        for (int row = 0; row < icon.length; row++)
            for (int col = 0; col < icon[row].length(); col++) if (icon[row].charAt(col) == '#') graphics.fill(x + col + 1, y + row + 1, x + col + 2, y + row + 2, 0xFF3F3F3F);
        for (int row = 0; row < icon.length; row++)
            for (int col = 0; col < icon[row].length(); col++) {
                char c = icon[row].charAt(col);
                if (c != '.') graphics.fill(x + col, y + row, x + col + 1, y + row + 1, c == '#' ? WHITE : 0x50FFFFFF);
            }
    }

    // The room a row of settings has.
    private int rowRoom = Integer.MAX_VALUE;

    /** What a chip says. One longer than a row, such as a deep folder, keeps its end. */
    private String chipLabel(Control control) {
        String label = control.label.get();
        return font.width(label) <= rowRoom ? label : "…" + font.plainSubstrByWidth(label, rowRoom - font.width("…"), true);
    }

    int chipWidth(Control control) {
        int label = control.mark == Mark.PROVIDER && ProviderIcon.hasOwn(control.markValue.get()) ? ProviderIcon.SIZE : font.width(chipLabel(control));
        int mark = control.mark == Mark.PROJECT || control.on != null ? 9 : 0;
        return (badged(control) ? KeyBadge.width(control.letter) + 4 : 0) + mark + label + (control == corner ? 3 + UP.length : 0);
    }

    /** A key's badge, drawn only while the agent key is held; its space is kept either way, so nothing moves. */
    private int badge(GuiGraphicsExtractor graphics, String key, int x, int y) {
        if (keysShown()) KeyBadge.draw(graphics, key, x, y);
        return KeyBadge.width(key);
    }

    /** The same for a key that brings the keyboard here, which acts while this composer doesn't have it. */
    private int badgeAnyway(GuiGraphicsExtractor graphics, String key, int x, int y) {
        if (keys()) KeyBadge.draw(graphics, key, x, y);
        return KeyBadge.width(key);
    }

    /** Whether a chip has a key: only where its key does this, not where another control takes the key first. */
    private boolean keyable(Control control) {
        return !control.locked.getAsBoolean() && control.keyed() && control(control.key).orElse(null) == control;
    }

    private boolean badged(Control control) { return keysShown() && keyable(control); }

    /**
     * A chip whose badge isn't drawn keeps its space before it, so settings keep their places with or without the agent
     * key. A chip without a key, or locked, keeps a one-letter badge's space, so labels sit evenly apart.
     */
    private int gapBefore(Control control) {
        return 6 + (badged(control) ? 0 : KeyBadge.width(control.keyed() ? control.letter : "F") + 4);
    }

    /** How far a row's first chip reaches left of the message's text: its badge, while shown. */
    private int hang(Control control) { return badged(control) ? KeyBadge.width(control.letter) + 4 : 0; }

    /** How far badges reach left of the composer, for a host that backs it with a panel. */
    static int gutter() { return KeyBadge.width("W") + 4 - TEXT; }

    private static List<Control> shown(List<Control> controls) { return controls.stream().filter(control -> control.shown.getAsBoolean()).toList(); }

    /**
     * The settings under the message, left aligned: how it thinks, then where it works on a row of its own. A row too
     * long for the chat carries on below. The context meter keeps the right end.
     */
    private List<List<Control>> settingsRows(int width) {
        int room = rowRoom = width - TEXT - 2 - font.lineHeight - 6;
        var rows = new ArrayList<List<Control>>();
        for (var group : List.of(thinks, works)) {
            List<Control> row = new ArrayList<>();
            int used = 0;
            for (var control : shown(group)) if (!control.placed.getAsBoolean()) {
                int step = gapBefore(control) + chipWidth(control);
                if (!row.isEmpty() && used + step > room) {
                    rows.add(row);
                    row = new ArrayList<>();
                    used = 0;
                }
                used += row.isEmpty() ? chipWidth(control) - hang(control) : step;
                row.add(control);
            }
            if (!row.isEmpty()) rows.add(row);
        }
        return rows;
    }

    /** The height of the settings rows past the first. */
    int settingsExtraHeight(int width) { return extraHeight(settingsRows(width)); }

    private static int extraHeight(List<List<Control>> rows) { return Math.max(0, rows.size() - 1) * (ROW + 3); }

    /** Draws a control and takes its clicks. A host may place one of its own elsewhere, once this composer is drawn. */
    int chip(GuiGraphicsExtractor graphics, Control control, int x, int y, int mouseX, int mouseY) {
        int width = chipWidth(control), x1 = x + width;
        boolean usable = usable(control);
        if (usable) {
            if (open == control || within(mouseX, mouseY, x - 3, y - 2, x1 + 3, y + ROW)) graphics.fill(x - 3, y - 2, x1 + 3, y + ROW, 0x70000000);
            hits.add(new Hit(x - 3, y - 2, x1 + 3, y + ROW, () -> press(control), control));
        } else tipOnly(control, x - 3, y - 2, x1 + 3, y + ROW);
        int at = x;
        if (badged(control)) at += KeyBadge.draw(graphics, control.letter, at, y) + 4;
        int color = control.color.getAsInt();
        if (control.mark == Mark.PROJECT) {
            Draw.project(graphics, 0xFF000000 | Integer.parseInt(control.markValue.get().isBlank() ? "808080" : control.markValue.get(), 16), at, y + 2);
            at += 9;
        } else if (control.on != null) {
            // Unlike the project's solid mark. Its label dims with it when off.
            boolean on = control.on.getAsBoolean();
            if (!on) color = MUTED;
            checkbox(graphics, at, y + 2, on, color);
            at += 9;
        }
        if (control.mark == Mark.PROVIDER && ProviderIcon.hasOwn(control.markValue.get())) ProviderIcon.render(graphics, control.markValue.get(), at, y + 1);
        else graphics.text(font, chipLabel(control), at, y + 1, usable || control.locked.getAsBoolean() ? color : DIM, true);
        if (control == corner) Draw.pattern(graphics, UP, x1 - UP.length, y + 1, 1, usable ? color : DIM);
        return x1;
    }

    /** A switch's box, six pixels across: hollow when off, with a filled centre when on. */
    private static void checkbox(GuiGraphicsExtractor graphics, int x, int y, boolean on, int color) {
        graphics.fill(x, y, x + 6, y + 1, color);
        graphics.fill(x, y + 5, x + 6, y + 6, color);
        graphics.fill(x, y + 1, x + 1, y + 5, color);
        graphics.fill(x + 5, y + 1, x + 6, y + 5, color);
        if (on) graphics.fill(x + 2, y + 2, x + 4, y + 4, color);
    }

    /** A details control's list drops below its row; the settings' lists rise above the message. */
    private java.util.Optional<Hit> dropsFrom(Control control) {
        return control.placed.getAsBoolean() || detail(control) && !inline.getAsBoolean() ? hits.stream().filter(hit -> hit.control() == control).findFirst() : java.util.Optional.empty();
    }

    /** Where a list that rises ends: over the identity line, or over a control the host placed higher. */
    private int riseFrom(Control control) {
        return hits.stream().filter(hit -> hit.control() == control).mapToInt(Hit::y0).reduce(identityY, Math::min) - 2;
    }

    private int visibleRows(Control control) {
        var row = dropsFrom(control);
        int bottom = row.isPresent() ? screenBottom : Math.max(60, riseFrom(control)), top = row.map(hit -> hit.y1() + 1).orElse(8);
        if (searchable(control)) bottom -= ROW;
        bottom -= control.footers.size() * ROW;
        // One the host placed covers what is below it, so it stays short.
        return Math.clamp((bottom - top - 8) / ROW, 3, control.placed.getAsBoolean() ? 9 : Integer.MAX_VALUE);
    }

    private void list(GuiGraphicsExtractor graphics, Control control, int widest, int mouseX, int mouseY) {
        var all = control.options.get();
        if (all.isEmpty()) return;
        var options = visible();
        boolean header = searchable(control);
        int rows = Math.max(1, Math.min(options.size(), visibleRows(control)));
        int labelWidth = font.width("No matches");
        for (var option : all) labelWidth = Math.max(labelWidth, font.width(option.label()) + (option.row() != Row.HEADING || option.note().isEmpty() ? 0 : font.width(option.note()) + 10));
        for (var footer : control.footers) labelWidth = Math.max(labelWidth, font.width(footer.label()));
        String reason = null;
        boolean icons = control.mark != Mark.NONE;
        var drop = dropsFrom(control);
        int minX = popupX0, maxX = drop.isPresent() ? Math.max(popupX1, Math.min(widest, detailsX1 + 3)) : popupX1;
        int width = Math.min(maxX - minX, 10 + KeyBadge.width("9") + 5 + (icons ? 13 : 0) + labelWidth + 10 + font.width("default") + 6 + font.width("✔") + 8);
        if (control.placed.getAsBoolean()) width = drop.map(hit -> hit.x1() - hit.x0()).orElse(width);
        int height = rows * ROW + 6 + (header ? ROW : 0) + control.footers.size() * ROW;
        var anchor = hits.stream().filter(hit -> hit.control() == control).findFirst();
        int x0 = Math.clamp(anchor.map(Hit::x0).orElse(minX), minX, maxX - width);
        int y0 = drop.map(hit -> Math.min(hit.y1() + 1, screenBottom - height)).orElse(riseFrom(control) - height);
        int x1 = x0 + width, y1 = y0 + height;
        hits.add(new Hit(x0, y0, x1, y1, NOTHING, null));
        graphics.pose().pushMatrix();
        Draw.lift(graphics, 400);
        // A list covers text, the transcript's or the details', so it needs a solid ground to read.
        graphics.fill(x0, y0, x1, y1, 0xFF101010);
        panel(graphics, x0, y0, x1, y1, EDGE);
        int y = y0 + 3;
        if (header) {
            graphics.text(font, control.title, x0 + 6, y + 2, MUTED, false);
            int at = x0 + 6 + font.width(control.title) + 8;
            if (filter.isEmpty()) graphics.text(font, Draw.ellipsis(font, "type to filter", x1 - 6 - at), at, y + 2, DIM, false);
            else graphics.text(font, font.plainSubstrByWidth(filter + "_", x1 - 6 - at, true), at, y + 2, WHITE, false);
            y += ROW;
        }
        if (options.isEmpty()) graphics.text(font, "No matches", x0 + 6 + KeyBadge.width("9") + 5, y + 2, DIM, false);
        int number = 0;
        for (int i = 0; i < rows; i++) {
            int index = scroll + i;
            if (index >= options.size()) break;
            var option = options.get(index);
            int rowY = y + i * ROW;
            if (!option.choice()) {
                hits.add(new Hit(x0 + 2, rowY, x1 - 2, rowY + ROW, NOTHING, null));
                if (option.row() == Row.DISABLED) {
                    graphics.text(font, font.plainSubstrByWidth(option.label(), x1 - x0 - 24), x0 + 6 + KeyBadge.width("9") + 5, rowY + 2, DIM, false);
                    if (option.current()) graphics.text(font, "✔", x1 - 6 - font.width("✔"), rowY + 2, DIM, false);
                    if (within(mouseX, mouseY, x0 + 2, rowY, x1 - 2, rowY + ROW)) reason = option.note();
                    continue;
                }
                if (option.row() == Row.NOTE) {
                    graphics.text(font, font.plainSubstrByWidth(option.label(), x1 - x0 - 12), x0 + 6 + KeyBadge.width("9") + 5, rowY + 2, DIM, false);
                    continue;
                }
                // A machine-style heading: a status dot, its name, and a quiet note at the right.
                int dotX = x0 + 7, dotY = rowY + 4;
                if (option.color() != 0) graphics.fill(dotX, dotY, dotX + 4, dotY + 4, option.color());
                else graphics.outline(dotX, dotY, 4, 4, MUTED);
                int noteWidth = option.note().isEmpty() ? 0 : font.width(option.note()) + 6;
                graphics.text(font, font.plainSubstrByWidth(option.label(), x1 - x0 - 24 - noteWidth), dotX + 8, rowY + 2, MUTED, false);
                if (noteWidth > 0) graphics.text(font, option.note(), x1 - 6 - font.width(option.note()), rowY + 2, DIM, false);
                continue;
            }
            // The mouse takes the highlight only when it moves, so a resting cursor doesn't fight the arrow keys.
            if (within(mouseX, mouseY, x0 + 2, rowY, x1 - 2, rowY + ROW)) {
                if (mouseMoved) highlight = index;
                reason = option.note();
            }
            if (index == highlight) graphics.fill(x0 + 2, rowY, x1 - 2, rowY + ROW, HOVER);
            hits.add(new Hit(x0 + 2, rowY, x1 - 2, rowY + ROW, () -> pick(index), null));
            int at = x0 + 6;
            // Number keys pick only until a filter is typed.
            if (filter.isEmpty() && number < 9) KeyBadge.draw(graphics, String.valueOf(++number), at, rowY + 1);
            at += KeyBadge.width("9") + 5;
            switch (control.mark) {
                case MOB -> { AgentPortraits.render(graphics, option.value(), at, rowY + 1, 10); at += 13; }
                case PROJECT -> { Draw.project(graphics, option.color(), at + 2, rowY + 3); at += 13; }
                case PROVIDER -> { ProviderIcon.render(graphics, option.value(), at, rowY + 2); at += 13; }
                default -> {}
            }
            int end = x1 - 6;
            int room = end - at - font.width("✔") - 6 - (option.isDefault() ? font.width("default") + 6 : 0);
            graphics.text(font, font.plainSubstrByWidth(option.label(), room), at, rowY + 2, WHITE, false);
            if (option.current()) graphics.text(font, "✔", end - font.width("✔"), rowY + 2, WHITE, false);
            if (option.isDefault()) graphics.text(font, "default", end - font.width("✔") - 6 - font.width("default"), rowY + 2, DIM, false);
        }
        for (int i = 0; i < control.footers.size(); i++) {
            var footer = control.footers.get(i);
            int rowY = y + (rows + i) * ROW;
            boolean over = within(mouseX, mouseY, x0 + 2, rowY, x1 - 2, rowY + ROW);
            if (i == 0) graphics.fill(x0 + 2, rowY, x1 - 2, rowY + 1, EDGE);
            if (over) graphics.fill(x0 + 2, rowY + 1, x1 - 2, rowY + ROW, HOVER);
            int textX = x0 + 6 + KeyBadge.width("9") + 5;
            graphics.text(font, font.plainSubstrByWidth(footer.label(), x1 - 6 - textX), textX, rowY + 3, over ? WHITE : MUTED, false);
            hits.add(new Hit(x0 + 2, rowY, x1 - 2, rowY + ROW, () -> { close(); footer.run().run(); }, null));
        }
        if (options.size() > rows) {
            // A thin bar shows where the visible rows sit in a longer list.
            int track = rows * ROW, thumb = Math.max(6, track * rows / options.size()), top = y + (track - thumb) * scroll / Math.max(1, options.size() - rows);
            graphics.fill(x1 - 3, top, x1 - 2, top + thumb, 0x80FFFFFF);
        }
        graphics.pose().popMatrix();
        if (reason != null && !reason.isEmpty()) graphics.setTooltipForNextFrame(font, font.split(Component.literal(reason), 220), mouseX, mouseY);
    }

    private void behaviorPanel(GuiGraphicsExtractor graphics, int widest, int mouseX, int mouseY) {
        var b = behaviors.get();
        int columns = columns(), rows = 0, labelWidth = 0;
        for (int c = 0; c < columns; c++) {
            var actions = columnActions();
            rows = Math.max(rows, actions.length);
            for (var action : actions) labelWidth = Math.max(labelWidth, font.width(action[1]));
            labelWidth = Math.max(labelWidth, font.width(b.world ? "Behavior" : STATES[c][1]));
        }
        int colW = KeyBadge.width("9") + 4 + labelWidth + 26;
        int footer = Math.max(font.width("These are your defaults"), KeyBadge.width("D") + 4 + font.width("Make these my defaults")) + 12;
        int width = Math.max(footer, 14 + colW * columns), height = 3 + ROW + rows * ROW + 4 + ROW + 3;
        // It opens below its row, its right edge on the details' own. Without the room, it goes on to the chat's edge, then over the sidebar.
        var anchor = hits.stream().filter(hit -> hit.control() == behavior).findFirst();
        int right = Math.min(widest, Math.max(detailsX1 + 3, popupX0 + width)), x0 = right - width, y0 = anchor.map(hit -> Math.min(hit.y1() + 1, screenBottom - height)).orElse(identityY - 2 - height);
        boolean inline = this.inline.getAsBoolean();
        if (inline) { x0 = Math.max(popupX0, Math.min(behaviorX - 6, popupX1 - width)); y0 = identityY - 2 - height; }
        int x1 = x0 + width, y1 = y0 + height;
        behaviorsX0 = x0;
        hits.add(new Hit(x0, y0, x1, y1, NOTHING, null));
        graphics.pose().pushMatrix();
        Draw.lift(graphics, 400);
        if (!inline) graphics.fill(x0, y0, x1, y1, 0xFF101010);
        panel(graphics, x0, y0, x1, y1, EDGE);
        for (int c = 0; c < columns; c++) {
            int x = x0 + 6 + c * colW;
            String title = b.world ? "Behavior" : STATES[c][1];
            graphics.text(font, title, x, y0 + 5, c == column ? WHITE : MUTED, false);
            var actions = columnActions();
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
                graphics.text(font, actions[r][1], at, rowY + 2, chosen ? WHITE : MUTED, false);
                if (chosen) graphics.text(font, "✔", x + colW - 18, rowY + 2, WHITE, false);
            }
        }
        int fy = y1 - ROW - 2;
        graphics.fill(x0 + 4, fy - 3, x1 - 4, fy - 2, 0x20FFFFFF);
        if (b.defaulted()) graphics.text(font, "These are your defaults", x0 + 6, fy + 2, DIM, false);
        else {
            int at = x0 + 6 + KeyBadge.draw(graphics, "D", x0 + 6, fy + 1) + 4;
            graphics.text(font, "Make these my defaults", at, fy + 2, MUTED, false);
            hits.add(new Hit(x0 + 3, fy, at + font.width("Make these my defaults") + 3, fy + 11, b::makeDefault, null));
        }
        graphics.pose().popMatrix();
    }

    static void panel(GuiGraphicsExtractor graphics, int x0, int y0, int x1, int y1, int edge) {
        graphics.fill(x0, y0, x1, y1, PANEL);
        graphics.outline(x0, y0, x1 - x0, y1 - y0, edge);
    }

    static boolean within(int x, int y, int x0, int y0, int x1, int y1) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    static String capitalize(String text) { return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1); }
    static String mobLabel(String id) { return capitalize(id.substring(id.indexOf(':') + 1).replace('_', ' ')); }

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
