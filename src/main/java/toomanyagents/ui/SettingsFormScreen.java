package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.client.gui.screens.Screen;
//? if >=1.21.6
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;
//? if >=1.21.9 {
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
//?}
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
//? if >=1.21.6
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import org.joml.Vector2i;

/**
 * A settings page as a vanilla container: a stone panel with a sunken list of rows, tabs down its left edge when it has
 * several, a search field when it has tabs, and Minecraft's Done under it. A row with a description has a question mark that shows it, and a
 * row with a default has a button that resets it. Subclasses describe their rows in build(); the form lays them out.
 */
public abstract class SettingsFormScreen extends Screen {
    /** A dropdown option; disabled options are shown but cannot be chosen. Hovering one shows its note: why it is disabled, or what it does. */
    protected record Choice(String id, String label, boolean enabled, String reason) {
        Choice(String id, String label) { this(id, label, true, ""); }
        Choice(String id, String label, boolean enabled) { this(id, label, enabled, ""); }
    }

    /** A row's widgets, placed with place(): x and width are the control column's, or the list's for a block; y is their top. */
    @FunctionalInterface protected interface Controls {
        void place(int x, int width, int y);
        default int height(int width) { return 20; }
        /** How much of the control column, from its right, this takes; the row's label can use the rest. */
        default int width(int column) { return column; }
    }

    /** Controls that take only so much of the column's right side. */
    private static Controls narrow(int used, Controls controls) {
        return new Controls() {
            @Override public void place(int x, int width, int y) { controls.place(x, width, y); }
            @Override public int width(int column) { return Math.min(used, column); }
        };
    }

    /** What a row's reset button restores; shown names the default, and the button is greyed out while it holds. */
    protected record Reset(java.util.function.BooleanSupplier atDefault, String shown, Runnable action) {}

    private sealed interface Line {}
    private record Note(String text) implements Line {}
    private record Row(String label, String description, String locked, int light, Controls controls, Reset reset) implements Line {}
    private record Block(int height, Controls controls) implements Line {}
    private record Heading(String text) implements Line {}
    // A whole-width row that opens something: a color swatch, or a plus when color is 0, its name, and dim detail on the right.
    private record Item(String name, String detail, int color, Runnable open) implements Line {}
    private record Section(Panel.Tab tab, List<Line> lines) {}
    // The room a row's question mark takes after its label.
    private static final int HELP = 12;
    private static final String[] QUESTION = {"..#####..", ".#.....#.", "#..###..#", "#....#..#", "#...#...#", "#.......#", "#...#...#", ".#.....#.", "..#####.."};
    private static boolean explains(Row row) { return !row.description().isBlank() || !row.locked().isBlank(); }
    // A line where the list lays it out, in list coordinates.
    private record Placed(Line line, int offset, int height, boolean shaded, List<FormattedCharSequence> label, boolean cut) {}
    private record Widget(AbstractWidget widget, int offset) {}

    private static final int MARGIN = 8, FOOTER = 45, ROW = 24, MAX_HEIGHT = 280,
        TEXT = 0xFFFFFFFF, MUTED = 0xFFD0D0D0, NOTE = 0xFFE0E0E0, SHADE = 0x12FFFFFF;

    private final Runnable back;
    // Set while closing on the way to something else, which runs instead of back.
    private Runnable then;
    protected String feedback = "";
    private int tab;
    // A tab to show once build() has named the tabs.
    private String openTab;
    private String query = "";
    private EditBox search;
    private final List<Section> sections = new ArrayList<>();
    private final List<Placed> placed = new ArrayList<>();
    private final List<Widget> widgets = new ArrayList<>();
    private int panelX, panelY, panelWidth, panelHeight, listX0, listY0, listX1, listY1, contentHeight, scroll;
    private int labelX, labelWidth, controlX, controlWidth, resetX;
    private boolean track, draggingScroll;
    /** Where on the scroller the drag holds it. */
    private double grip;
    // The open dropdown or mob picker, drawn over everything.
    private final List<Button> popupButtons = new ArrayList<>();
    private List<Choice> choices = List.of();
    private Consumer<String> choose;
    private Button anchor;
    private MobPicker mobPicker;
    private int popupX, popupY, popupWidth, popupRows, choiceOffset, choiceIndex;

    /** Back is where Done and Escape go: the screen this opened from, or a block reopening its own container. */
    protected SettingsFormScreen(Component title, Runnable back) {
        super(title);
        this.back = back;
    }

    /** Going back to screen; null is the game. */
    public static Runnable backTo(Screen screen) { return () -> Minecraft.getInstance().gui.setScreen(screen); }
    /** Where this form goes back to, for another form opened in its place. */
    public Runnable back() { return back; }

    // What subclasses describe

    /** Adds this form's rows, in order, with the methods below. Called on every rebuild. */
    protected abstract void build();
    /** The widest this form's panel grows. */
    protected int preferredWidth() { return 300; }
    /** The control column's width when the panel allows it. */
    protected int preferredControlWidth() { return 130; }
    /** The panel's title while there are no tabs. */
    protected String heading() { return title.getString(); }
    /** Lighter text after a tab's title, such as a version. */
    protected String titleNote(String title) { return ""; }
    /** What the panel says while a tab is open; the tab's own title is its tooltip. */
    protected String tabHeading(String tab) { return tab; }
    /** Links along the panel's bottom edge, under the list on every tab. */
    protected List<Link> links() { return List.of(); }
    /** A link, after an icon of 7 by 7 pixels when it has one. */
    protected record Link(String[] icon, String label, java.net.URI uri) {
        Link(String label, java.net.URI uri) { this(null, label, uri); }
        int indent() { return icon == null ? 0 : 11; }
    }
    /** The button under the panel, and what it does: Done closes, saving where the form saves on close. One that does something else gets Cancel beside it. */
    protected String doneLabel() { return "Done"; }
    protected boolean canFinish() { return true; }
    protected void done() { onClose(); }

    /** Shows the tab with this title when the form next lays out. */
    protected void showTab(String title) { openTab = title; }
    protected String shownTab() { return sections.isEmpty() ? "" : sections.get(tab).tab().title(); }

    /** Starts a tab; rows added after it are its own. Forms without tabs don't call it. */
    protected void tab(String title, ItemLike icon, String texture) { sections.add(new Section(new Panel.Tab(title, icon, texture), new ArrayList<>())); }
    /** Explanation that runs the list's width. */
    protected void note(String text) { add(new Note(text)); }
    /** Asks the host whether a world that changed location is the moved original or a separate copy. */
    protected void locationChoice(JsonObject world, boolean busy, Consumer<String> resolve) {
        boolean unreadable = world.has("locationUnreadable") && world.get("locationUnreadable").getAsBoolean();
        note(unreadable ? "This world's location record can't be read. Open it as a separate copy, or restore the record and reopen it."
            : "Is this the original world in a new location, or a separate copy?");
        row("Original save", "", button("Moved original", () -> resolve.accept("move"), !busy && !unreadable));
        row("Copied save", "", button("Separate copy", () -> resolve.accept("copy"), !busy));
        note("A separate copy gets a new world identity. Original agents and history stay with the original world.");
    }
    protected void row(String label, String description, Controls controls) { row(label, description, "", controls, null); }
    protected void row(String label, String description, Controls controls, Reset reset) { row(label, description, "", controls, reset); }
    /** A row this player can't change here says why, after its description. Controls may be null for a label alone. */
    protected void row(String label, String description, String locked, Controls controls, Reset reset) {
        add(new Row(label, description, locked, 0, controls, reset));
    }
    /** A row whose label follows a small colored square, like a status light. */
    protected void status(String label, String description, int light, Controls controls) { add(new Row(label, description, "", light, controls, null)); }
    /** Widgets across the list's width, such as a text box, height tall. */
    protected void block(int height, Controls controls) { add(new Block(height, controls)); }
    /** Starts a group of its own below a tab's settings, such as a list of things. */
    protected void heading(String text) { add(new Heading(text)); }
    /** One of a list's things, opened by clicking anywhere on it. Color 0 draws a plus, for making a new one. */
    protected void item(String name, String detail, int color, Runnable open) { add(new Item(name, detail, color, open)); }

    private void add(Line line) {
        if (sections.isEmpty()) tab(heading(), Items.AIR, "");
        sections.getLast().lines().add(line);
    }

    // Layout

    @Override protected void init() {
        closeDropdown(); mobPicker = null; sections.clear(); placed.clear(); widgets.clear();
        build();
        if (sections.isEmpty()) tab(heading(), Items.AIR, "");
        for (int i = 0; openTab != null && i < sections.size(); i++) if (sections.get(i).tab().title().equals(openTab)) tab = i;
        openTab = null;
        tab = Math.clamp(tab, 0, sections.size() - 1);
        boolean tabbed = sections.size() > 1;
        int reach = tabbed ? Panel.TAB_REACH : 0;
        int sides = MARGIN + reach + InventoryAgents.reserve(this);
        panelWidth = Math.max(Math.min(200, width - MARGIN * 2), Math.min(preferredWidth(), width - sides * 2));
        panelX = (width - panelWidth + reach) / 2;
        // Tabbed forms keep one size and their scrollbar; a single list grows to fit and shows a scrollbar only when it must.
        int available = height - MARGIN - FOOTER, links = links().isEmpty() ? 0 : 10;
        int tabsHeight = tabbed ? 8 + sections.size() * Panel.TAB_STEP : 0;
        track = tabbed;
        columns();
        int tallest = sections.stream().mapToInt(s -> measure(s.lines())).max().orElse(0);
        if (!track && 28 + links + tallest > available) { track = true; columns(); tallest = measure(sections.getFirst().lines()); }
        panelHeight = Math.max(Math.min(Math.max(28 + links + tallest, tabsHeight), Math.min(MAX_HEIGHT, available)), Math.min(available, 80));
        panelY = MARGIN + (available - panelHeight) / 2;
        listY0 = panelY + 18; listY1 = panelY + panelHeight - 8 - links;
        columns();

        if (tabbed) {
            if (search == null) {
                search = new EditBox(font, 0, 0, 0, 9, Component.literal("Search"));
                search.setBordered(false); search.setTextColor(TEXT); search.setMaxLength(50);
                search.setHint(Component.literal("Search").withColor(0xFFC0C0C0));
                search.setResponder(text -> { if (!text.equals(query)) { query = text; scroll = 0; rebuildForm(); } });
            }
            int searchWidth = Math.min(120, panelWidth / 3);
            search.setX(panelX + panelWidth - 8 - searchWidth + 2); search.setY(panelY + 6); search.setWidth(searchWidth - 4);
            addRenderableWidget(search);
        } else search = null;
        boolean closes = doneLabel().equals("Done");
        if (!closes) addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose()).bounds(width / 2 - 113, height - 27, 110, 20).build());
        addRenderableWidget(Button.builder(Component.literal(doneLabel()), b -> done()).bounds(closes ? width / 2 - 95 : width / 2 + 3, height - 27, closes ? 190 : 110, 20).build()).active = canFinish();
        lay(searching() ? results() : sections.get(tab).lines());
        layout();
    }

    /** The list's columns at the panel's width: labels on the left, controls on the right, then any reset buttons. */
    private void columns() {
        listX0 = panelX + 8; listX1 = panelX + panelWidth - 8 - (track ? 17 : 0);
        int x0 = listX0 + 1, x1 = listX1 - 1;
        boolean resets = sections.stream().anyMatch(s -> s.lines().stream().anyMatch(l -> l instanceof Row r && r.reset() != null));
        resetX = x1 - 3 - 20;
        int right = resets ? resetX - 2 : x1 - 3;
        controlWidth = Math.max(Math.min(preferredControlWidth(), (x1 - x0) / 2), Math.min(80, (x1 - x0) / 2));
        controlX = right - controlWidth;
        labelX = x0 + 5;
        labelWidth = controlX - 6 - labelX;
    }

    private int measure(List<Line> lines) {
        int total = 0;
        for (var line : lines) total += height(line);
        return total;
    }

    private int height(Line line) {
        return switch (line) {
            case Note n -> font.split(Component.literal(n.text()), noteWidth()).size() * 10 + 8;
            case Row r -> Math.max(ROW, r.controls() == null ? 0 : r.controls().height(controlWidth) + 4);
            case Block b -> b.height() + 6;
            case Heading h -> 26;
            case Item it -> 22;
        };
    }

    private int noteWidth() { return listX1 - listX0 - 12; }

    private void lay(List<Line> lines) {
        int offset = 0, shade = 0;
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            int h = height(line);
            List<FormattedCharSequence> label = List.of();
            boolean cut = false;
            if (line instanceof Row r) {
                // A label runs up to its own controls, so beside a checkbox it can use most of the row.
                int room = r.controls() == null ? controlWidth : controlWidth - r.controls().width(controlWidth);
                int width = labelWidth + room - (r.light() != 0 ? 11 : 0) - (explains(r) ? HELP : 0);
                var parts = font.getSplitter().splitLines(r.label(), width, net.minecraft.network.chat.Style.EMPTY);
                cut = parts.size() > 2;
                label = cut ? shortened(r.label(), parts.getFirst().getString(/*? if >=26.4 {*/Integer.MAX_VALUE/*?}*/), width) : font.split(Component.literal(r.label()), width);
                // An empty label still takes a line, which its question mark follows.
                if (label.isEmpty()) label = List.of(FormattedCharSequence.EMPTY);
            }
            boolean shaded = line instanceof Row && shade++ % 2 == 1;
            placed.add(new Placed(line, offset, h, shaded, label, cut));
            if (line instanceof Row r && r.controls() != null) {
                int controls = r.controls().height(controlWidth);
                r.controls().place(controlX, controlWidth, offset + (h - controls) / 2);
            }
            if (line instanceof Block b) b.controls().place(listX0 + 5, listX1 - listX0 - 10, offset + 3);
            if (line instanceof Row r && r.reset() != null) place(new ResetButton(r.reset(), r.locked().isBlank()), offset + (h - 20) / 2);
            offset += h;
        }
        contentHeight = offset;
    }

    /** A label too long for two lines ends its second in an ellipsis, and shows in full on hover. */
    private List<FormattedCharSequence> shortened(String label, String first, int width) {
        String rest = label.substring(first.length()).strip();
        return List.of(Component.literal(first).getVisualOrderText(),
            Component.literal(font.plainSubstrByWidth(rest, width - font.width("…")) + "…").getVisualOrderText());
    }

    private boolean searching() { return search != null && !query.isBlank(); }

    /** Rows and items matching every word searched for, by label or description, under their tab's name; what follows a row stays with it. */
    private List<Line> results() {
        var words = query.toLowerCase(Locale.ROOT).strip().split("\\s+");
        var found = new ArrayList<Line>();
        for (var section : sections) {
            boolean keep = false, named = false;
            for (var line : section.lines()) {
                if (line instanceof Heading) keep = false;
                if (line instanceof Row row) keep = !row.label().isBlank() && matches(row.label() + " " + row.description(), words);
                if (!keep && !(line instanceof Item item && matches(item.name() + " " + item.detail(), words))) continue;
                if (!named) { found.add(new Heading(section.tab().title())); named = true; }
                found.add(line);
            }
        }
        if (found.isEmpty()) found.add(new Note("Nothing matches \"" + query.strip() + "\"."));
        return found;
    }

    private static boolean matches(String text, String[] words) {
        return java.util.Arrays.stream(words).allMatch(text.toLowerCase(Locale.ROOT)::contains);
    }

    /** Adds a list widget at a list offset; the list scrolls and clips it. */
    protected <T extends AbstractWidget> T place(T widget, int offset) {
        widgets.add(new Widget(addWidget(widget), offset));
        widget.setY(listY0 + 1 + offset - scroll);
        return widget;
    }

    private int viewHeight() { return listY1 - listY0 - 2; }
    private int maxScroll() { return Math.max(0, contentHeight - viewHeight()); }
    /** The scroller is as long, within its track, as the view is within the list. */
    private int scrollerLength() {
        int track = listY1 - listY0 - 2;
        // A list shorter than the scroller's least length gets a scroller as long as the list.
        return maxScroll() == 0 ? track : Math.clamp(Math.round(track * viewHeight() / (float) contentHeight), Math.min(Panel.SCROLLER_HEIGHT, track), track);
    }
    private int scrollerTop() {
        int travel = listY1 - listY0 - 2 - scrollerLength();
        return listY0 + 1 + (maxScroll() == 0 ? 0 : Math.round(travel * scroll / (float) maxScroll()));
    }

    private void layout() {
        scroll = Math.clamp(scroll, 0, maxScroll());
        for (var w : widgets) {
            var widget = w.widget();
            widget.setY(listY0 + 1 + w.offset() - scroll);
            // Partly visible rows are clipped while drawing; clicks outside the list never reach them.
            widget.visible = widget.getY() + widget.getHeight() > listY0 + 1 && widget.getY() < listY1 - 1;
        }
    }

    /** Rebuilds the rows from build(), keeping the scroll and a focused field that survives the rebuild. */
    protected void rebuildForm() {
        var focused = getFocused();
        rebuildWidgets();
        if (focused != null && children().contains(focused)) setFocused(focused);
    }

    private void selectTab(int index) {
        tab = index; scroll = 0; feedback = "";
        if (search != null) { search.setValue(""); query = ""; }
        rebuildForm();
    }

    /** The panel's left and right edges, tabs included, for what draws beside it. */
    int outerLeft() { return panelX - (sections.size() > 1 ? Panel.TAB_REACH : 0); }
    int outerRight() { return panelX + panelWidth; }

    // Closing

    /** Closes, saving first where the form saves on close, then runs next instead of going back. A failed save stays open. */
    public void closeThen(Runnable next) { then = next; onClose(); }
    /** A save failed, so the form stays open and forgets where it was going. */
    protected void cancelClose() { then = null; }
    /** Goes where closing was headed: back, or what closeThen asked for. */
    protected void leave() {
        var next = then != null ? then : back;
        then = null;
        next.run();
    }
    @Override public void onClose() { leave(); }
    @Override public boolean isPauseScreen() { return false; }

    // Controls

    protected Controls checkbox(boolean checked, Consumer<Boolean> change, boolean enabled) {
        return narrow(20, (x, width, y) -> place(new Tick(x + width - 20, checked, change, enabled), y));
    }

    protected Controls button(String caption, Runnable run, boolean enabled) {
        return (x, width, y) -> place(Button.builder(Component.literal(caption), b -> run.run()).bounds(x, 0, width, 20).build(), y).active = enabled;
    }

    /** Text that can't be changed here; a long value keeps its end, which matters most for paths, and shows in full on hover. */
    protected Controls value(String value) {
        return narrow(font.width(value), (x, width, y) -> place(new AbstractWidget(x, 0, width, 20, Component.literal(value)) {
            {
                active = false;
                if (font.width(value) > width) setTooltip(Tooltip.create(Component.literal(value)));
            }
            @Override protected void /*? if >=26.1 {*/extractWidgetRenderState/*?} else {*//*renderWidget*//*?}*/(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
                String shown = font.width(value) <= getWidth() ? value : "…" + font.plainSubstrByWidth(value, getWidth() - font.width("…"), true);
                g.text(font, shown, getRight() - font.width(shown), getY() + 6, NOTE);
            }
            @Override protected void updateWidgetNarration(NarrationElementOutput output) { defaultButtonNarrationText(output); }
        }, y));
    }

    /** − value + at the control column's right. */
    protected Controls stepper(int value, int min, int max, int step, IntConsumer set, boolean enabled) {
        return narrow(Stepper.WIDTH, (x, width, y) -> new Stepper(font, value, min, max, step, set, enabled).at(x + width - Stepper.WIDTH, 0).widgets().forEach(w -> place(w, y)));
    }

    /** A slider over min to max in steps, labeled by shown. Dragging sets the value once let go; arrow keys set it at once. */
    protected Controls slider(int value, int min, int max, int step, IntFunction<String> shown, IntConsumer set, boolean enabled) {
        return slider(value, min, max, step, shown, set, enabled, null);
    }

    /** The same with a meter behind its handle and label, or null. */
    protected Controls slider(int value, int min, int max, int step, IntFunction<String> shown, IntConsumer set, boolean enabled, MicrophoneMeter meter) {
        int steps = (max - min) / step;
        return (x, width, y) -> place(new AbstractSliderButton(x, 0, width, 20, Component.empty(), (value - min) / (double) (max - min)) {
            private boolean dragging;
            { updateMessage(); active = enabled; }
            private int current() { return min + (int) Math.round(this.value * steps) * step; }
            @Override protected void updateMessage() { setMessage(Component.literal(shown.apply(current()))); }
            @Override protected void applyValue() { if (!dragging) set.accept(current()); }
            @Override public void /*? if >=26.1 {*/extractWidgetRenderState/*?} else {*//*renderWidget*//*?}*/(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
                super./*? if >=26.1 {*/extractWidgetRenderState/*?} else {*//*renderWidget*//*?}*/(g/*? if <26.4 {*//*, mouseX, mouseY, delta*//*?}*/);
                if (meter == null) return;
                // The meter covers the slider's own handle and label, so they are drawn again on top.
                meter.draw(g, getX(), getY(), getWidth(), getHeight());
                Draw.sprite(g, getHandleSprite(), getX() + (int) (this.value * (getWidth() - 8)), getY(), 8, getHeight(), 0xFFFFFFFF);
                g.text(font, getMessage(), getX() + (getWidth() - font.width(getMessage())) / 2, getY() + 6, 0xFFFFFFFF);
            }
            //? if >=1.21.9 {
            @Override public void onClick(MouseButtonEvent event, boolean doubleClick) { dragging = true; super.onClick(event, doubleClick); }
            @Override public void onRelease(MouseButtonEvent event) {
                super.onRelease(event);
            //?} else {
            /*@Override public void onClick(double mouseX, double mouseY) { dragging = true; super.onClick(mouseX, mouseY); }
            @Override public void onRelease(double mouseX, double mouseY) {
                super.onRelease(mouseX, mouseY);
            *///?}
                if (dragging) { dragging = false; set.accept(current()); }
            }
        }, y);
    }

    protected Controls dropdown(String selected, List<Choice> options, Consumer<String> change, boolean enabled) {
        return (x, width, y) -> {
            String text = options.stream().filter(o -> o.id().equals(selected)).map(Choice::label).findFirst().orElse(selected.isBlank() ? "Choose…" : selected);
            var button = Button.builder(Component.literal(font.plainSubstrByWidth(text, width - 24) + " ▾"), b -> openDropdown(b, options, selected, change))
                .bounds(x, 0, width, 20).build();
            if (font.width(text) > width - 24) button.setTooltip(Tooltip.create(Component.literal(text)));
            button.active = enabled && !options.isEmpty();
            place(button, y);
        };
    }

    /** A mob dropdown: portraits and typed search, and a last row that runs changeList. A blank selection is the fallback, labeled as given. */
    protected Controls mobDropdown(String selected, String fallback, List<String> mobs, Consumer<String> change, boolean enabled, Runnable changeList) {
        return (x, width, y) -> {
            var all = new ArrayList<MobPicker.Choice>();
            all.add(new MobPicker.Choice("", fallback));
            for (String mob : mobs) all.add(new MobPicker.Choice(mob, Composer.mobLabel(mob)));
            if (!selected.isBlank() && !mobs.contains(selected)) all.add(new MobPicker.Choice(selected, Composer.mobLabel(selected)));
            String label = selected.isBlank() ? fallback : Composer.mobLabel(selected);
            var button = new LabelButton(x, 0, width, 20, Component.literal(label), b -> {
                closeDropdown();
                mobPicker = new MobPicker(all, selected, v -> { mobPicker = null; change.accept(v); }, MobPicker.EDIT_LIST, changeList,
                    b.getX(), b.getY(), b.getWidth(), height);
            }) {
                @Override public void renderString(GuiGraphicsExtractor g, net.minecraft.client.gui.Font font, int color) {
                    String text = font.plainSubstrByWidth(label, getWidth() - 40) + " ▾";
                    int at = getX() + (getWidth() - 14 - 4 - font.width(text)) / 2;
                    MobPicker.icon(g, selected, at, getY() + (getHeight() - 14) / 2, 14);
                    g.text(font, text, at + 18, getY() + (getHeight() - 8) / 2, color);
                }
            };
            button.active = enabled;
            place(button, y);
        };
    }

    /** A dropdown for choosing several mobs, which saves each change as it happens. None chosen reads as Random. */
    protected Controls mobsDropdown(List<String> selected, List<String> mobs, Consumer<List<String>> change, boolean enabled) {
        return (x, width, y) -> {
            var all = new ArrayList<MobPicker.Choice>();
            for (String mob : mobs) all.add(new MobPicker.Choice(mob, Composer.mobLabel(mob)));
            for (String mob : selected) if (!mobs.contains(mob)) all.add(new MobPicker.Choice(mob, Composer.mobLabel(mob)));
            // The button follows the open list without rebuilding the form.
            var current = new ArrayList<>(selected);
            var button = new LabelButton(x, 0, width, 20, Component.empty(), b -> {
                closeDropdown();
                mobPicker = new MobPicker(all, current, v -> { current.clear(); current.addAll(v); change.accept(v); }, b.getX(), b.getY(), b.getWidth(), height);
            }) {
                @Override public void renderString(GuiGraphicsExtractor g, net.minecraft.client.gui.Font font, int color) {
                    // Up to three portraits, overlapping, then the names when they fit or else a count.
                    int icons = Math.min(3, current.size()), iconsWidth = icons == 0 ? 0 : 14 + (icons - 1) * 8 + 4;
                    String names = current.isEmpty() ? "Random" : String.join(", ", current.stream().map(Composer::mobLabel).toList());
                    String text = (font.width(names) <= getWidth() - 24 - iconsWidth ? names : current.size() + " mobs") + " ▾";
                    int at = getX() + (getWidth() - iconsWidth - font.width(text)) / 2;
                    for (int i = icons - 1; i >= 0; i--) MobPicker.icon(g, current.get(i), at + i * 8, getY() + (getHeight() - 14) / 2, 14);
                    g.text(font, text, at + iconsWidth, getY() + (getHeight() - 8) / 2, color);
                }
            };
            button.active = enabled;
            place(button, y);
        };
    }

    /** Vanilla's checkbox at its sprites' own 20 pixels, where vanilla shrinks it to the font, so it lines up with the reset button. */
    private static final class Tick extends AbstractButton {
        private static final Identifier BOX = Identifier.withDefaultNamespace("widget/checkbox"),
            BOX_HIGHLIGHTED = Identifier.withDefaultNamespace("widget/checkbox_highlighted"),
            TICKED = Identifier.withDefaultNamespace("widget/checkbox_selected"),
            TICKED_HIGHLIGHTED = Identifier.withDefaultNamespace("widget/checkbox_selected_highlighted");
        private boolean checked;
        private final Consumer<Boolean> change;

        Tick(int x, boolean checked, Consumer<Boolean> change, boolean enabled) {
            super(x, 0, 20, 20, Component.empty());
            this.checked = checked;
            this.change = change;
            active = enabled;
            // One that can't be changed is dimmed, as vanilla's own stays bright.
            if (!enabled) setAlpha(0.45F);
        }

        @Override public void onPress(/*? if >=1.21.9 {*/InputWithModifiers input/*?}*/) { checked = !checked; change.accept(checked); }

        @Override protected void /*? if >=26.1 {*/extractContents/*?} else {*//*renderWidget*//*?}*/(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
            boolean lit = isHighlighted() && active;
            var sprite = checked ? (lit ? TICKED_HIGHLIGHTED : TICKED) : (lit ? BOX_HIGHLIGHTED : BOX);
            //? if >=1.21.6 {
            Draw.sprite(g, sprite, getX(), getY(), 20, 20, ARGB.white(alpha));
            //?} else {
            /*com.mojang.blaze3d.systems.RenderSystem.enableBlend();
            g.setColor(1, 1, 1, alpha);
            g.blitSprite(sprite, getX(), getY(), 20, 20);
            g.setColor(1, 1, 1, 1);
            *///?}
        }

        @Override protected void updateWidgetNarration(NarrationElementOutput output) {
            output.add(net.minecraft.client.gui.narration.NarratedElementType.TITLE, Component.translatable(checked ? "options.on" : "options.off"));
        }
    }

    /** A curved arrow back to the start, on a vanilla button. */
    private final class ResetButton extends Button {
        private static final String[] ARROW = {"..#......", ".##......", "#######..", ".##....#.", "..#.....#", "........#", ".......#.", "..#####.."};

        private final Reset reset;
        private final boolean enabled;

        ResetButton(Reset reset, boolean enabled) {
            super(resetX, 0, 20, 20, Component.literal("Reset"), b -> reset.action().run(), n -> n.get());
            this.reset = reset;
            this.enabled = enabled;
            setTooltip(Tooltip.create(Component.literal("Reset to default" + (reset.shown().isBlank() ? "" : ": " + reset.shown()))));
        }

        // A value can change without a rebuild, as while typing in a stepper.
        @Override protected void /*? if >=26.1 {*/extractContents/*?} else {*//*renderWidget*//*?}*/(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
            active = enabled && !reset.atDefault().getAsBoolean();
            Draw.sprite(g, SPRITES.get(active, isHighlighted()), getX(), getY(), getWidth(), getHeight(), -1);
            int color = active ? 0xFFFFFFFF : 0xFF707070;
            Draw.pattern(g, ARROW, getX() + 6, getY() + 6, 1, color);
        }
    }

    // Drawing

    @Override public void extractBackground(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
        //? if >=26.4 {
        int mouseX = g.mouseX(), mouseY = g.mouseY();
        //?}
        // In a world the game dims behind the panel, as behind a container; the title screen keeps its panorama.
        if (minecraft.level == null) super.extractBackground(g/*? if <26.4 {*//*, mouseX, mouseY, delta*//*?}*/);
        else extractTransparentBackground(g);
        var tabs = sections.stream().map(Section::tab).toList();
        Panel.frame(g, tabs, tab, panelX, panelY, panelWidth, panelHeight);
        String title = searching() ? "Search" : sections.size() > 1 ? tabHeading(sections.get(tab).tab().title()) : heading();
        int titleWidth = (search != null ? search.getX() - 6 : panelX + panelWidth - 8) - panelX - 8;
        String shown = font.plainSubstrByWidth(title, titleWidth), note = searching() ? "" : titleNote(title);
        g.text(font, shown, panelX + 8, panelY + 6, Panel.INK, false);
        if (!note.isEmpty() && shown.equals(title))
            g.text(font, font.plainSubstrByWidth(note, titleWidth - font.width(title) - 4), panelX + 8 + font.width(title) + 4, panelY + 6, 0xFF808080, false);
        if (search != null) Panel.field(g, search.getX() - 2, panelY + 4, search.getX() + search.getWidth() + 2, panelY + 16);
        Panel.recess(g, listX0, listY0, listX1, listY1);
        for (var at : placedLinks()) {
            boolean over = anchor == null && mobPicker == null && overLink(at, mouseX, mouseY);
            var link = at.link();
            int color = over ? Panel.INK : 0xFF5A5A5A;
            var label = Component.literal(link.label());
            if (link.icon() != null) Draw.pattern(g, link.icon(), at.x(), listY1 + 3, 1, color);
            g.text(font, over ? label.withStyle(net.minecraft.ChatFormatting.UNDERLINE) : label, at.x() + link.indent(), listY1 + 3, color, false);
        }
        if (track) Panel.scrollbar(g, listX1 + 3, listY0, listY1, scrollerTop(), scrollerLength(), maxScroll() > 0);
    }

    @Override public void /*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
        layout();
        //? if >=26.4
        int mouseX = g.mouseX(), mouseY = g.mouseY(); float delta = g.partialTicks();
        super./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(g/*? if <26.4 {*//*, mouseX, mouseY, delta*//*?}*/);
        boolean popup = anchor != null || mobPicker != null;
        int x0 = listX0 + 1, y0 = listY0 + 1, x1 = listX1 - 1, y1 = listY1 - 1;
        Placed hovered = null;
        int tipX = 0, tipTop = 0, tipBottom = 0;
        g.enableScissor(x0, y0, x1, y1);
        for (var line : placed) {
            int top = y0 + line.offset() - scroll, bottom = top + line.height();
            if (bottom <= y0 || top >= y1) continue;
            boolean over = !popup && mouseX >= x0 && mouseX < x1 && mouseY >= Math.max(top, y0) && mouseY < Math.min(bottom, y1);
            switch (line.line()) {
                case Note n -> {
                    var lines = font.split(Component.literal(n.text()), noteWidth());
                    for (int i = 0; i < lines.size(); i++) g.text(font, lines.get(i), x0 + 5, top + 4 + i * 10, NOTE);
                }
                case Row r -> {
                    if (line.shaded()) g.fill(x0, top, x1, bottom, SHADE);
                    int labelEnd = labelX + (r.light() != 0 ? 11 : 0) + line.label().stream().mapToInt(font::width).max().orElse(0);
                    // A cut label shows in full on hover, and a row that says more has a question mark after its label.
                    if (over && line.cut() && mouseX < labelEnd) {
                        hovered = line; tipX = mouseX; tipTop = top; tipBottom = bottom;
                    }
                    int x = labelX;
                    if (r.light() != 0) {
                        int ly = top + (line.height() - 6) / 2;
                        g.fill(x + 1, ly + 1, x + 7, ly + 7, 0xFF000000 | (r.light() >> 2 & 0x3F3F3F));
                        g.fill(x, ly, x + 6, ly + 6, 0xFF000000 | r.light());
                        x += 11;
                    }
                    int ty = top + (line.height() - line.label().size() * 10 + 2) / 2;
                    for (int i = 0; i < line.label().size(); i++) g.text(font, line.label().get(i), x, ty + i * 10, r.locked().isBlank() ? TEXT : MUTED);
                    if (explains(r)) {
                        int last = line.label().size() - 1, hx = x + font.width(line.label().get(last)) + 4, hy = ty + last * 10;
                        boolean onHelp = over && mouseX >= hx - 2 && mouseX < hx + 9 && mouseY >= hy - 2 && mouseY < hy + 9;
                        if (onHelp) {
                            hovered = line; tipX = hx + 3; tipTop = hy - 2; tipBottom = hy + 9;
                        }
                        Draw.pattern(g, QUESTION, hx, hy - 1, 1, onHelp ? 0xFFFFFFFF : 0xFF404040);
                    }
                }
                case Block b -> {}
                case Heading h -> {
                    g.text(font, h.text(), x0 + 5, bottom - 13, MUTED);
                    g.fill(x0 + 5, bottom - 3, x1 - 5, bottom - 2, 0x40000000);
                }
                case Item it -> {
                    if (over) g.fill(x0 + 2, top + 1, x1 - 2, bottom - 1, 0x30FFFFFF);
                    int ty = top + (line.height() - 8) / 2;
                    if (it.color() != 0) Draw.project(g, it.color(), labelX, ty + 3.5F);
                    else g.text(font, "+", labelX, ty, TEXT);
                    int nameX = labelX + 11, arrow = x1 - 5 - font.width("›");
                    String name = Draw.ellipsis(it.name(), arrow - 8 - nameX);
                    g.text(font, name, nameX, ty, TEXT);
                    int detailX = nameX + font.width(name) + 8;
                    String detail = Draw.ellipsisBefore(it.detail(), arrow - 8 - detailX);
                    g.text(font, detail, arrow - 8 - font.width(detail), ty, MUTED);
                    g.text(font, "›", arrow, ty, over ? TEXT : MUTED);
                }
            }
        }
        for (var w : widgets) if (w.widget().visible) w.widget()./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(g/*? if <26.4 {*//*, mouseX, mouseY, delta*//*?}*/);
        g.disableScissor();
        //? if >=1.21.6 {
        if (hovered != null) g.setTooltipForNextFrame(font, explanation(hovered), below(tipX, tipTop, tipBottom), mouseX, mouseY, true);
        //?} else
        //if (hovered != null) setTooltipForNextRenderPass(explanation(hovered), below(tipX, tipTop, tipBottom), true);
        if (!feedback.isBlank()) {
            String shown = font.plainSubstrByWidth(feedback, width - 16);
            g.centeredText(font, shown, width / 2, height - 40, 0xFFE0E0E0);
            if (!shown.equals(feedback) && mouseY >= height - 42 && mouseY < height - 30) tooltip(g, Component.literal(feedback), mouseX, mouseY);
        }
        if (!popup && sections.size() > 1) {
            int over = Panel.tabAt(sections.stream().map(Section::tab).toList(), panelX, panelY, mouseX, mouseY);
            if (over >= 0) tooltip(g, Component.literal(sections.get(over).tab().title()), mouseX, mouseY);
        }
        if (anchor != null) renderDropdown(g, mouseX, mouseY, delta);
        if (mobPicker != null) mobPicker.render(g, mouseX, mouseY);
        // The mob list's filter isn't a text field, and typing with nothing focused searches, so both ask for typed characters.
        //? if >=26.3
        minecraft.textInputManager().onTextInputFocusChange(this, mobPicker != null || anchor == null && search != null && getFocused() == null);
    }

    /** Shows text wrapped as a tooltip by the pointer, over any other this frame. */
    private void tooltip(GuiGraphicsExtractor g, Component text, int mouseX, int mouseY) {
        //? if >=1.21.6 {
        g.setTooltipForNextFrame(font, Tooltip.splitTooltip(minecraft, text), DefaultTooltipPositioner.INSTANCE, mouseX, mouseY, true);
        //?} else
        //setTooltipForNextRenderPass(text);
    }

    /** Centers a tooltip under what it explains, or above it when there's no room below. */
    private ClientTooltipPositioner below(int x, int top, int bottom) {
        return (screenWidth, screenHeight, mouseX, mouseY, w, h) -> new Vector2i(
            Math.max(4, Math.min(x - w / 2, width - w - 4)),
            bottom + 4 + h + 4 <= height ? bottom + 4 : Math.max(4, top - h - 4));
    }

    /** A row's tooltip: its label when cut short, what it does, and why it can't be changed here. */
    private List<FormattedCharSequence> explanation(Placed line) {
        var row = (Row) line.line();
        var lines = new ArrayList<FormattedCharSequence>();
        int wrap = Math.min(220, width / 2);
        if (line.cut()) lines.addAll(font.split(Component.literal(row.label()), wrap));
        if (!row.description().isBlank()) lines.addAll(font.split(Component.literal(row.description()).withColor(row.locked().isBlank() ? 0xFFFFFF : 0xE0E0E0), wrap));
        if (!row.locked().isBlank()) lines.addAll(font.split(Component.literal(row.locked()).withColor(0xA0A0A0), wrap));
        return lines;
    }

    // Dropdowns

    private void openDropdown(Button button, List<Choice> options, String selected, Consumer<String> change) {
        closeDropdown(); anchor = button; choices = List.copyOf(options); choose = change;
        choiceIndex = 0;
        for (int i = 0; i < choices.size(); i++) if (choices.get(i).id().equals(selected)) choiceIndex = i;
        // As wide as its longest name, growing left from under the button.
        popupWidth = Math.clamp(choices.stream().mapToInt(o -> font.width(o.label()) + 16).max().orElse(0), button.getWidth(), Math.max(button.getWidth(), button.getX() + button.getWidth() - 8));
        popupX = button.getX() + button.getWidth() - popupWidth;
        popupRows = Math.min(Math.max(1, Math.min(7, (height - 40) / 22)), choices.size());
        int h = popupRows * 22 + 4;
        popupY = Math.clamp(button.getY() + 22, 8, Math.max(8, height - h - 8));
        choiceOffset = Math.clamp(choiceIndex - popupRows / 2, 0, choices.size() - popupRows);
        popupWidgets();
    }

    private void popupWidgets() {
        popupButtons.forEach(this::removeWidget); popupButtons.clear();
        for (int i = 0; i < popupRows; i++) {
            int index = choiceOffset + i; var option = choices.get(index);
            var button = addWidget(new Button(popupX + 2, popupY + 2 + i * 22, popupWidth - 4, 22, Component.literal(option.label()), b -> selectChoice(index), n -> n.get()) {
                @Override protected void /*? if >=26.1 {*/extractContents/*?} else {*//*renderWidget*//*?}*/(GuiGraphicsExtractor g/*? if <26.4 {*//*, int x, int y, float delta*//*?}*/) {
                    if (index == choiceIndex || option.enabled() && isHighlighted()) g.fill(getX(), getY(), getX() + getWidth(), getY() + 22, 0xFF505050);
                    g.text(font, font.plainSubstrByWidth(option.label(), getWidth() - 12), getX() + 6, getY() + 7, option.enabled() ? 0xFFFFFFFF : 0xFF777777);
                }
            });
            popupButtons.add(button);
        }
    }

    private void renderDropdown(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        g.pose().pushMatrix(); Draw.lift(g, 300);
        g.fill(popupX - 1, popupY - 1, popupX + popupWidth + 1, popupY + popupRows * 22 + 5, 0xFFAAAAAA);
        g.fill(popupX, popupY, popupX + popupWidth, popupY + popupRows * 22 + 4, 0xFF252525);
        for (var button : popupButtons) button./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(g/*? if <26.4 {*//*, mouseX, mouseY, delta*//*?}*/);
        if (choices.size() > popupRows) g.fill(popupX + popupWidth - 3, popupY + 2 + choiceOffset * popupRows * 22 / choices.size(),
            popupX + popupWidth - 1, popupY + 2 + (choiceOffset + popupRows) * popupRows * 22 / choices.size(), 0xFFB0B0B0);
        g.pose().popMatrix();
        for (int i = 0; i < popupButtons.size(); i++) {
            var option = choices.get(choiceOffset + i);
            if (!option.reason().isEmpty() && popupButtons.get(i).isMouseOver(mouseX, mouseY))
                g.setTooltipForNextFrame(font, Component.literal(option.reason()), mouseX, mouseY);
        }
    }

    private void selectChoice(int index) {
        if (!choices.get(index).enabled()) return;
        String id = choices.get(index).id(); var callback = choose; closeDropdown(); callback.accept(id);
    }

    private void closeDropdown() { popupButtons.forEach(this::removeWidget); popupButtons.clear(); anchor = null; choices = List.of(); }

    // Input

    private record PlacedLink(Link link, int x, int width) {}
    /** The links centered in a row, dropping the first ones where they don't all fit: the last matter most. */
    private List<PlacedLink> placedLinks() {
        var shown = new ArrayList<>(links());
        int room = panelWidth - 16, total = shown.stream().mapToInt(link -> linkWidth(link) + 12).sum() - 12;
        while (total > room && !shown.isEmpty()) total -= linkWidth(shown.removeFirst()) + 12;
        var out = new ArrayList<PlacedLink>();
        int x = panelX + 8 + (room - total) / 2;
        for (var link : shown) {
            out.add(new PlacedLink(link, x, linkWidth(link)));
            x += linkWidth(link) + 12;
        }
        return out;
    }
    private int linkWidth(Link link) { return link.indent() + font.width(link.label()); }
    private boolean overLink(PlacedLink at, double x, double y) { return x >= at.x() - 2 && x < at.x() + at.width() + 2 && y >= listY1 + 1 && y < listY1 + 13; }

    private boolean onScrollbar(double x, double y) { return track && maxScroll() > 0 && x >= listX1 + 3 && x < listX1 + 17 && y >= listY0 && y < listY1; }
    /** Holds the scroller where it was grabbed; a click on the track grabs it by the middle. */
    private void grabScroller(double y) {
        int top = scrollerTop(), length = scrollerLength();
        grip = y >= top && y < top + length ? y - top : length / 2.0;
        draggingScroll = true;
        dragScroll(y);
    }
    private void dragScroll(double y) {
        int travel = listY1 - listY0 - 2 - scrollerLength();
        scroll = (int) Math.round((y - grip - listY0 - 1) / travel * maxScroll());
        layout();
    }

    //? if >=1.21.9 {
    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double x = event.x(), y = event.y();
        int button = event.button();
    //?} else
    //@Override public boolean mouseClicked(double x, double y, int button) {
        if (mobPicker != null) { if (!mobPicker.mouseClicked(x, y)) mobPicker = null; return true; }
        if (anchor != null) {
            for (var item : List.copyOf(popupButtons)) if (item.mouseClicked(/*? if >=1.21.9 {*/event, doubleClick/*?} else {*//*x, y, button*//*?}*/)) return true;
            closeDropdown(); return true;
        }
        int clickedTab = button == InputConstants.MOUSE_BUTTON_LEFT ? Panel.tabAt(sections.stream().map(Section::tab).toList(), panelX, panelY, x, y) : -1;
        if (clickedTab >= 0) {
            if (clickedTab != tab) { UiSound.click(); selectTab(clickedTab); }
            return true;
        }
        if (button == InputConstants.MOUSE_BUTTON_LEFT)
            for (var at : placedLinks()) if (overLink(at, x, y)) {
                UiSound.click();
                com.mojang.blaze3d.Blaze3D.openUri(at.link().uri());
                return true;
            }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && onScrollbar(x, y)) { grabScroller(y); return true; }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && x >= listX0 && x < listX1 && y >= listY0 && y < listY1)
            for (var line : placed) {
                int top = listY0 + 1 + line.offset() - scroll;
                if (line.line() instanceof Item it && y >= top && y < top + line.height()) {
                    UiSound.click();
                    it.open().run();
                    return true;
                }
            }
        if (y < listY0 || y >= listY1) for (var w : widgets) w.widget().visible = false;
        try { return super.mouseClicked(/*? if >=1.21.9 {*/event, doubleClick/*?} else {*//*x, y, button*//*?}*/); } finally { layout(); }
    }

    //? if >=1.21.9 {
    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        double y = event.y();
    //?} else
    //@Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (draggingScroll) { dragScroll(y); return true; }
        return anchor != null || mobPicker != null || super.mouseDragged(/*? if >=1.21.9 {*/event/*?} else {*//*x, y, button*//*?}*/, dx, dy);
    }

    //? if >=1.21.9 {
    @Override public boolean mouseReleased(MouseButtonEvent event) {
    //?} else
    //@Override public boolean mouseReleased(double x, double y, int button) {
        draggingScroll = false;
        return super.mouseReleased(/*? if >=1.21.9 {*/event/*?} else {*//*x, y, button*//*?}*/);
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (mobPicker != null) { mobPicker.scrolled(vertical); return true; }
        if (anchor != null) { choiceOffset = Math.clamp(choiceOffset - (int) Math.signum(vertical), 0, choices.size() - popupRows); popupWidgets(); return true; }
        if (x >= listX0 && x < listX1 + (track ? 17 : 0) && y >= listY0 && y < listY1) { scroll -= (int) (vertical * ROW); layout(); return true; }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    //? if >=1.21.9 {
    @Override public boolean keyPressed(KeyEvent event) {
        int key = event.key();
    //?} else
    //@Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (mobPicker != null) { if (!mobPicker.keyPressed(key)) mobPicker = null; return true; }
        if (anchor != null) {
            if (key == InputConstants.KEY_ESCAPE) { closeDropdown(); return true; }
            if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) { selectChoice(choiceIndex); return true; }
            if (key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN) {
                choiceIndex = Math.clamp(choiceIndex + (key == InputConstants.KEY_UP ? -1 : 1), 0, choices.size() - 1);
                if (choiceIndex < choiceOffset) choiceOffset = choiceIndex;
                if (choiceIndex >= choiceOffset + popupRows) choiceOffset = choiceIndex - popupRows + 1;
                popupWidgets();
            }
            return true;
        }
        boolean typing = getFocused() instanceof EditBox || getFocused() instanceof MultiLineEditBox;
        // The inventory key closes, as it does a container.
        if (!typing && minecraft.options.keyInventory.matches(/*? if >=1.21.9 {*/event/*?} else {*//*key, scan*//*?}*/)) { onClose(); return true; }
        if (key == InputConstants.KEY_PAGEDOWN || key == InputConstants.KEY_PAGEUP) { scroll += (key == InputConstants.KEY_PAGEDOWN ? 1 : -1) * viewHeight(); layout(); return true; }
        return super.keyPressed(/*? if >=1.21.9 {*/event/*?} else {*//*key, scan, modifiers*//*?}*/);
    }

    //? if >=1.21.9 {
    @Override public boolean charTyped(CharacterEvent event) {
        int character = event.codepoint();
    //?} else
    //@Override public boolean charTyped(char character, int modifiers) {
        if (mobPicker != null) { mobPicker.charTyped(character); return true; }
        if (anchor != null) return true;
        // Typing with nothing focused searches, as in the creative inventory.
        if (search != null && getFocused() == null && !Character.isWhitespace(character)) { setFocused(search); return search.charTyped(/*? if >=1.21.9 {*/event/*?} else {*//*character, modifiers*//*?}*/); }
        return super.charTyped(/*? if >=1.21.9 {*/event/*?} else {*//*character, modifiers*//*?}*/);
    }
}
