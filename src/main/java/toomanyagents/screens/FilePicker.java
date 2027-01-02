package toomanyagents.screens;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.io.InterruptedIOException;
import com.google.gson.JsonObject;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.resources.Identifier;
import toomanyagents.ui.Keys;
//? if >=26.3 {
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;
//?} else {
/*import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
*///?}

/**
 * The page a screen shows for a files location ending in ?pick: the machine, Parent and the folder's path, the folder's
 * contents with folders first, each folder offering Files and Terminal, then Show hidden files, Open this folder and Open
 * terminal. The machine control appears once BB has other machines. It lists only the folder its pinned human grant names;
 * every choice goes back through the view's native grant and history. Drawn with Minecraft's font into one texture that
 * both the panel and screenshots use, redrawn only when what it shows changes. Render thread only, except listing.
 */
final class FilePicker {
    /** The most names one folder lists; the rest are reached by typing a path. */
    static final int MAX_NAMES = 50_000;
    /** The path field's longest text, which keeps measuring it cheap. */
    private static final int MAX_FIELD = 4096;
    private static final long REFRESH_NANOS = 2_000_000_000L, REMOTE_REFRESH_NANOS = 3_000_000_000L, TYPE_AHEAD_NANOS = 1_000_000_000L;
    private static final String PARENT_LABEL = "Parent", HIDDEN_LABEL = "Show hidden files", OPEN_LABEL = "Open this folder",
        TERMINAL_LABEL = "Open terminal", LOCAL_LABEL = "This computer", GONE = "This folder no longer exists.", NO_MATCH = "No matching names.";
    /** Sizes in the picker's own units, each scale() pixels of the page. Text is the font's 9 units tall. */
    private static final int BAR = 15, ROW = 12, MAX_WIDTH = 360, TRACK = 5;
    private static final int HOVER = 0xFF1C1C1C, CHOSEN = 0xFF2E2E2E, BUTTON_HOVER = 0xFF333333, FILE = 0xFF9A9A9A;
    //? if <26.3
    //private static final MultiBufferSource.BufferSource BUFFERS = MultiBufferSource.immediate(new ByteBufferBuilder(1 << 16));
    //? if <26.3
    //private static int nextId;

    enum Control { MACHINE, BACK, PATH, HIDDEN, OPEN_FOLDER, TERMINAL }
    /** A folder row's own buttons: open it in the files view, or open a terminal there. */
    enum Action {
        FILES("Files", FILES_ICON), TERMINAL("Terminal", TERMINAL_ICON);

        final String label;
        final String[] icon;
        Action(String label, String[] icon) { this.label = label; this.icon = icon; }
    }
    /** 9x9 icons, also drawn on the blank page's buttons. */
    static final String[] FILES_ICON = {
        ".###.....",
        "#...###..",
        "#......#.",
        "#..######",
        "#.#.....#",
        "#.#.....#",
        "##.....#.",
        "##.....#.",
        ".######.."};
    static final String[] TERMINAL_ICON = {
        ".#######.",
        "#.......#",
        "#.#.....#",
        "#..#....#",
        "#...#...#",
        "#..#....#",
        "#.#.###.#",
        "#.......#",
        ".#######."};
    enum Focus { NONE, PATH, LIST }
    /** A link is one that leads outside this folder, so its kind is unknown here. */
    record Row(String name, boolean directory, boolean link, boolean hidden) {
        Row(String name, boolean directory, boolean link) { this(name, directory, link, name.startsWith(".")); }
    }
    record Box(int x, int y, int width, int height) {
        boolean contains(double px, double py) { return px >= x && py >= y && px < x + width && py < y + height; }
    }
    record Layout(int scale, int width, int height, Box machine, Box back, Box path, Box list, Box track, Box status, Box hidden, Box open, Box terminal, int rows) {
        Box control(Control control) {
            return switch (control) {
                case MACHINE -> machine; case BACK -> back; case PATH -> path; case HIDDEN -> hidden; case OPEN_FOLDER -> open; case TERMINAL -> terminal;
            };
        }
    }
    private record Listing(List<Row> rows, boolean truncated) {}
    /** Everything drawn; the texture is redrawn only when this changes. */
    private record Look(Control over, int overRow, Action overAction, Action action, Focus focus, boolean typing, boolean caretOn, boolean back, String fileError,
                        List<Row> shown, int scroll, int selected, String field, int caret, int anchor, boolean loading,
                        String error, String notice, boolean truncated, boolean hidden, boolean menu, List<JsonObject> machines, String machine) {}

    private final ScreenView view;
    ConfinedFiles.Root root;
    /** The machine and folder shown when it isn't this computer; root is then null. */
    RemoteFiles.Root remote;
    /** BB's machines, this computer first, and whether their menu covers the list. */
    List<JsonObject> machines = List.of();
    boolean menu;
    String folder = "";
    boolean hidden, loading, truncated;
    private List<Row> all = List.of();
    List<Row> shown = List.of();
    String error = "", notice = "";
    int scroll, selected = -1;
    Focus focus = Focus.LIST;
    /** The selected folder's button the keyboard is on, or null for the row itself. */
    Action action;
    /** The path field, its caret, and the other end of its selection. */
    final StringBuilder field = new StringBuilder();
    int caret, anchor;
    private int fieldStart;
    private long loads, completions, listedAt, typedAt;
    private boolean refreshing, closed;
    /** Whether the latest listing still runs. A hung mount can hold it past its timeout, and refreshing waits for it rather than take another worker. */
    private AtomicBoolean listingRuns = new AtomicBoolean();
    private CompletableFuture<?> listing, completing;
    private String typeAhead = "";
    /** Where the scrollbar's thumb was grabbed, in units below its top, while it is dragged. */
    private double grabbed = -1;

    //? if >=26.3 {
    private ScreenView.Texture target;
    private GpuTexture depth;
    private GpuTextureView depthView;
    //?} else {
    /*private final Identifier location = Identifier.fromNamespaceAndPath("too_many_agents", "screen/picker/" + nextId++);
    private TextureTarget target;
    *///?}
    private Look drawn;

    FilePicker(ScreenView view) { this.view = view; }

    /** Shows a folder the view has just granted, from its top, with the keyboard on its list. */
    void open(ConfinedFiles.Root root, RemoteFiles.Root remote, boolean hidden) {
        this.root = root;
        this.remote = remote;
        this.hidden = hidden;
        folder = remote != null ? remote.path() : root.path();
        menu = false;
        all = shown = List.of();
        scroll = 0;
        selected = -1;
        action = null;
        grabbed = -1;
        error = notice = "";
        truncated = false;
        focus = Focus.LIST;
        setField(folder.endsWith(separator()) ? folder : folder + separator());
        load(false);
        FilePages.submit(RemoteFiles::machines).whenComplete((rows, failure) -> onRender(() -> {
            if (closed || failure != null) return;
            var list = new ArrayList<JsonObject>();
            rows.forEach(row -> list.add(row.getAsJsonObject()));
            machines = List.copyOf(list);
        }));
    }

    private String separator() { return remote != null ? "/" : java.io.File.separator; }

    /** Lists the folder again, keeping the selection, scroll and focus where they still apply. */
    void reload() { load(true); }

    void close() {
        closed = true;
        loads++;
        completions++;
        if (listing != null) listing.cancel(true);
        if (completing != null) completing.cancel(true);
        releaseTexture();
    }

    private void load(boolean keep) {
        long id = ++loads;
        if (listing != null) listing.cancel(true);
        loading = !keep;
        refreshing = true;
        var granted = root;
        var far = remote;
        var runs = listingRuns = new AtomicBoolean();
        var task = FilePages.submit(() -> {
            runs.set(true);
            try { return far != null ? new Listing(RemoteFiles.list(far, ""), false) : list(granted); }
            finally { runs.set(false); }
        });
        listing = task;
        task.whenComplete((result, failure) -> onRender(() -> {
            if (id != loads || closed) return;
            loading = refreshing = false;
            listedAt = System.nanoTime();
            if (failure != null) {
                String reason = message(failure);
                // A failed refresh quietly keeps the names already shown, unless the folder is gone.
                if (keep && !reason.equals(GONE)) return;
                error = reason;
                all = List.of();
                truncated = false;
            } else {
                error = "";
                all = result.rows();
                truncated = result.truncated();
            }
            filter();
        }));
    }

    private static Listing list(ConfinedFiles.Root root) throws IOException {
        var rows = new ArrayList<Row>();
        boolean truncated = false;
        try (var directory = ConfinedFiles.directory(root, "")) {
            while (true) {
                var batch = directory.next(1000);
                for (var entry : batch.entries()) {
                    if (rows.size() == MAX_NAMES) { truncated = true; break; }
                    rows.add(row(root, entry));
                }
                if (truncated || batch.done()) break;
            }
        }
        rows.sort(Comparator.comparing((Row row) -> !row.directory()).thenComparing(Row::name, String.CASE_INSENSITIVE_ORDER));
        return new Listing(rows, truncated);
    }

    /** A link within the folder lists as what it leads to. Others stay links, opened only if the player chooses them. */
    private static Row row(ConfinedFiles.Root root, ConfinedFiles.Entry entry) throws InterruptedIOException {
        if (entry.kind() != ConfinedFiles.Kind.LINK) return new Row(entry.name(), entry.kind() == ConfinedFiles.Kind.DIRECTORY, false, entry.hidden());
        try { return new Row(entry.name(), ConfinedFiles.info(root, entry.name()).kind() == ConfinedFiles.Kind.DIRECTORY, false, entry.hidden()); }
        catch (InterruptedIOException cancelled) { throw cancelled; }
        catch (IOException outside) { return new Row(entry.name(), false, true, entry.hidden()); }
    }

    /** Applies Show hidden files, keeping the chosen row if it is still shown. */
    private void filter() {
        String chosen = selected >= 0 && selected < shown.size() ? shown.get(selected).name() : null;
        shown = hidden ? all : all.stream().filter(row -> !row.hidden()).toList();
        selected = -1;
        if (chosen != null) for (int i = 0; i < shown.size(); i++) if (shown.get(i).name().equals(chosen)) selected = i;
        if (selected < 0 || !shown.get(selected).directory()) action = null;
        scroll = Math.clamp(scroll, 0, maxScroll(layout()));
    }

    // What the player does.

    /** A press on the page, in blocks from its top-left. True when the path or list takes the keyboard. */
    boolean press(double x, double y) {
        var layout = layout();
        double[] at = units(x, y);
        view.fileError = "";
        notice = "";
        if (menu) {
            menu = false;
            int row = menuRowAt(layout, at[0], at[1]);
            if (row >= 0) chooseMachine(machines.get(row));
            return false;
        }
        if (layout.machine.contains(at[0], at[1])) menu = true;
        else if (layout.back.contains(at[0], at[1])) parent();
        else if (layout.path.contains(at[0], at[1])) {
            focus = Focus.PATH;
            caret = anchor = caretAt(layout, at[0]);
            return true;
        } else if (layout.hidden.contains(at[0], at[1])) toggleHidden();
        else if (layout.open.contains(at[0], at[1])) view.choose(address(Path.of(folder)));
        else if (layout.terminal.contains(at[0], at[1])) view.terminal(Path.of(folder));
        else if (layout.track.contains(at[0], at[1]) && maxScroll(layout) > 0) {
            // The thumb drags; the track above or below it pages.
            var thumb = thumb(layout);
            if (at[1] < thumb.y()) scroll = Math.max(0, scroll - layout.rows);
            else if (at[1] >= thumb.y() + thumb.height()) scroll = Math.min(maxScroll(layout), scroll + layout.rows);
            else grabbed = at[1] - thumb.y();
        } else {
            int row = rowAt(layout, at[0], at[1]);
            if (row >= 0) {
                focus = Focus.LIST;
                selected = row;
                var chosen = actionAt(layout, row, at[0], at[1]);
                action = chosen;
                if (chosen != null) act(row, chosen);
                else activate(row);
                return true;
            } else if (layout.list.contains(at[0], at[1])) {
                focus = Focus.LIST;
                return true;
            }
        }
        return false;
    }

    /** The held pointer moved, in blocks from the page's top-left, perhaps past its edge. */
    void drag(double x, double y) {
        if (grabbed < 0) return;
        var layout = layout();
        var thumb = thumb(layout);
        double travel = layout.list.height() - thumb.height();
        if (travel <= 0) return;
        double top = units(x, y)[1] - grabbed - layout.list.y();
        scroll = (int) Math.round(Math.clamp(top / travel, 0, 1) * maxScroll(layout));
    }

    void release() { grabbed = -1; }

    void scroll(double notches) {
        scroll = Math.clamp(scroll - Math.round(notches * 3), 0, maxScroll(layout()));
    }

    /** A key while the picker has the keyboard: the path field's editing keys, or the list's movement keys. */
    void key(int key, int mods) {
        view.fileError = "";
        menu = false;
        if (focus == Focus.PATH) { fieldKey(key, mods); return; }
        int page = Math.max(1, layout().rows - 1);
        boolean shift = (mods & Keys.MOD_SHIFT) != 0;
        switch (key) {
            case InputConstants.KEY_UP -> { if (selected <= 0) focusPath(); else select(selected - 1); }
            case InputConstants.KEY_DOWN -> select(selected + 1);
            case InputConstants.KEY_PAGEUP -> select(selected - page);
            case InputConstants.KEY_PAGEDOWN -> select(Math.max(0, selected) + page);
            case InputConstants.KEY_HOME -> select(0);
            case InputConstants.KEY_END -> select(shown.size() - 1);
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                if (selected >= 0 && action != null) act(selected, action);
                else if (selected >= 0) activate(selected);
            }
            case InputConstants.KEY_BACKSPACE -> parent();
            case InputConstants.KEY_TAB -> tab(shift);
            default -> {}
        }
    }

    /** Tab steps from a selected folder to its Files and Terminal buttons, then to the path; Shift-Tab steps back. */
    private void tab(boolean back) {
        boolean folder = selected >= 0 && selected < shown.size() && shown.get(selected).directory();
        if (!folder) { action = null; focusPath(); return; }
        if (back) {
            if (action == Action.TERMINAL) action = Action.FILES;
            else if (action == Action.FILES) action = null;
            else focusPath();
        } else if (action == null) action = Action.FILES;
        else if (action == Action.FILES) action = Action.TERMINAL;
        else { action = null; focusPath(); }
    }

    /** Typed text: into the path field, or in the list, a jump to the next name starting with what was typed. */
    void typed(int codePoint) {
        if (focus != Focus.PATH) {
            long now = System.nanoTime();
            typeAhead = (now - typedAt < TYPE_AHEAD_NANOS ? typeAhead : "") + new String(Character.toChars(codePoint));
            typedAt = now;
            for (int i = 0; i < shown.size(); i++)
                if (shown.get(i).name().regionMatches(true, 0, typeAhead, 0, typeAhead.length())) { select(i); return; }
            return;
        }
        insert(new String(Character.toChars(codePoint)));
    }

    private void fieldKey(int key, int mods) {
        boolean shift = (mods & Keys.MOD_SHIFT) != 0;
        var keyboard = Minecraft.getInstance().keyboardHandler;
        if (ScreenInput.shortcut(mods)) {
            switch (key) {
                case InputConstants.KEY_A -> { anchor = 0; caret = field.length(); }
                case InputConstants.KEY_C -> keyboard.setClipboard(selection().isEmpty() ? field.toString() : selection());
                case InputConstants.KEY_X -> { keyboard.setClipboard(selection()); insert(""); }
                case InputConstants.KEY_V -> insert(keyboard.getClipboard().replaceAll("[\\r\\n]+", "").strip());
                case InputConstants.KEY_LEFT -> moveCaret(0, shift);
                case InputConstants.KEY_RIGHT -> moveCaret(field.length(), shift);
                default -> {}
            }
            return;
        }
        int low = Math.min(caret, anchor), high = Math.max(caret, anchor);
        switch (key) {
            case InputConstants.KEY_LEFT -> moveCaret(low != high && !shift ? low : step(caret, -1), shift);
            case InputConstants.KEY_RIGHT -> moveCaret(low != high && !shift ? high : step(caret, 1), shift);
            case InputConstants.KEY_HOME -> moveCaret(0, shift);
            case InputConstants.KEY_END -> moveCaret(field.length(), shift);
            case InputConstants.KEY_BACKSPACE -> { if (low == high) anchor = step(caret, -1); insert(""); }
            case InputConstants.KEY_DELETE -> { if (low == high) anchor = step(caret, 1); insert(""); }
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> go();
            case InputConstants.KEY_TAB -> {
                if (shift) { focus = Focus.LIST; select(Math.max(selected, 0)); }
                else complete();
            }
            case InputConstants.KEY_DOWN -> { focus = Focus.LIST; select(Math.max(selected, 0)); }
            default -> {}
        }
    }

    /** One whole code point from index, staying within the field. */
    private int step(int index, int by) {
        if (by < 0 ? index == 0 : index == field.length()) return index;
        return field.offsetByCodePoints(index, by);
    }

    private void moveCaret(int to, boolean extend) {
        caret = Math.clamp(to, 0, field.length());
        if (!extend) anchor = caret;
    }

    private String selection() { return field.substring(Math.min(caret, anchor), Math.max(caret, anchor)); }

    /** Replaces the selection with text, as much as fits. */
    private void insert(String text) {
        int low = Math.min(caret, anchor), high = Math.max(caret, anchor);
        int room = MAX_FIELD - (field.length() - (high - low));
        if (text.length() > room) text = text.substring(0, Character.isHighSurrogate(text.charAt(Math.max(0, room - 1))) ? Math.max(0, room - 1) : room);
        field.replace(low, high, text);
        caret = anchor = low + text.length();
        completions++;
        notice = "";
    }

    private void setField(String text) {
        field.setLength(0);
        field.append(text, 0, Math.min(text.length(), MAX_FIELD));
        caret = anchor = field.length();
        fieldStart = 0;
        completions++;
    }

    private void focusPath() {
        focus = Focus.PATH;
        anchor = 0;
        caret = field.length();
    }

    private void select(int index) {
        if (shown.isEmpty()) return;
        selected = Math.clamp(index, 0, shown.size() - 1);
        action = null;
        int rows = Math.max(1, layout().rows);
        if (selected < scroll) scroll = selected;
        else if (selected >= scroll + rows) scroll = selected - rows + 1;
    }

    private void toggleHidden() {
        hidden = !hidden;
        filter();
        view.pickerHidden(hidden);
    }

    /** A folder opens here; a file, or a link the player follows, opens through the same grant as a typed path. */
    private void activate(int index) {
        var row = shown.get(index);
        var path = child(row.name());
        if (path == null) return;
        String target = address(path);
        view.choose(row.directory() || row.link() ? target + query() : target);
    }

    /** A folder row's button, only ever from the player's own click or key. */
    private void act(int index, Action chosen) {
        var path = child(shown.get(index).name());
        if (path == null) return;
        if (chosen == Action.FILES) view.choose(address(path));
        else view.terminal(path);
    }

    /**
     * A listed name in this folder, or null when this computer's paths can't hold it: another machine's name can have
     * characters, a drive or a separator that aren't one name here.
     */
    private Path child(String name) {
        try {
            Path base = Path.of(folder), path = base.resolve(name);
            if (base.equals(path.getParent())) return path;
        } catch (InvalidPathException invalid) {}
        notice = "This name can't be opened from this computer.";
        return null;
    }

    private String query() { return (remote != null ? "&" : "?") + (hidden ? "pick&hidden" : "pick"); }

    /** A files address on the machine shown. */
    private String address(Path path) { return remote == null ? Builtin.files(path) : RemoteFiles.address(remote.machine(), path.toString()); }

    /** Opens the home folder of a machine chosen from the menu. */
    private void chooseMachine(JsonObject machine) {
        boolean local = machine.get("local").getAsBoolean();
        String name = machine.get("name").getAsString();
        if (local) { view.choose(Builtin.files(Path.of(System.getProperty("user.home"))) + "?pick"); return; }
        // The menu already shows an offline machine dimmed.
        if (!machine.get("connected").getAsBoolean()) return;
        notice = "Opening " + name + "…";
        String id = machine.get("id").getAsString();
        // Its home may be a path this computer can't represent, which fails as the request does.
        FilePages.submit(() -> RemoteFiles.address(name, RemoteFiles.home(id))).whenComplete((home, failure) -> onRender(() -> {
            if (closed) return;
            if (failure != null) { notice = FilePages.reason(failure, ScreenView.OPEN_FAILED); return; }
            notice = "";
            view.choose(home + "&pick");
        }));
    }

    String machineLabel() { return remote == null ? LOCAL_LABEL : remote.machine(); }

    boolean hasParent() { return Path.of(folder).getParent() != null; }

    /** Opens the containing folder through the same human grant as a typed path. */
    private void parent() {
        Path parent = Path.of(folder).getParent();
        if (parent != null) view.choose(address(parent) + query());
    }

    /** Opens the typed path: a folder here, a file in the viewer. */
    private void go() {
        var path = typedPath(field.toString());
        if (path == null) { notice = "Type a folder or file path."; return; }
        view.choose(address(path) + query());
    }

    private Path typedPath(String text) {
        String value = FilePages.unquoted(text);
        if (value.isEmpty()) return null;
        // Home is only known here for this computer.
        if (remote == null && (value.equals("~") || value.startsWith("~/") || value.startsWith("~" + java.io.File.separator)))
            value = System.getProperty("user.home") + value.substring(1);
        // On Windows a drive that isn't there, as in E:, can't be made absolute.
        try { return Path.of(folder).resolve(value).toAbsolutePath().normalize(); }
        catch (InvalidPathException | java.io.IOError invalid) { return null; }
    }

    /**
     * Completes the last name in the path field from that folder's listing. Hidden names complete when shown or when
     * the typed name starts with a dot, and Windows' hidden ones such as AppData once any of the name is typed. The
     * player's own typing is the intent to look there.
     */
    private void complete() {
        String text = field.toString();
        int cut = Math.max(text.lastIndexOf('/'), java.io.File.separatorChar == '\\' ? text.lastIndexOf('\\') : -1);
        String head = text.substring(0, cut + 1), prefix = text.substring(cut + 1);
        var directory = typedPath(head.isEmpty() ? "." : head);
        if (directory == null) { notice = "Type a folder path first."; return; }
        long id = ++completions;
        boolean includeHidden = hidden || prefix.startsWith(".");
        if (completing != null) completing.cancel(true);
        notice = "Completing names…";
        var far = remote;
        var task = FilePages.submit(() -> far != null
            ? new Listing(RemoteFiles.list(new RemoteFiles.Root(far.hostId(), far.machine(), directory.toString()), ""), false)
            : list(ConfinedFiles.grant(directory)));
        completing = task;
        task.whenComplete((result, failure) -> onRender(() -> {
            if (id != completions || closed) return;
            // A folder that can't be listed has nothing to complete.
            if (failure != null) { notice = NO_MATCH; return; }
            String shared = null;
            Row only = null;
            int count = 0;
            for (var row : result.rows()) {
                if (!includeHidden && row.hidden() && (row.name().startsWith(".") || prefix.isEmpty())) continue;
                if (!row.name().regionMatches(true, 0, prefix, 0, prefix.length())) continue;
                if (count++ == 0) { shared = row.name(); only = row; }
                else while (!row.name().startsWith(shared)) shared = shared.substring(0, shared.length() - 1);
            }
            if (count == 0) { notice = NO_MATCH; return; }
            // A case-insensitive match with differing case may share no spelling; keep the typed name then.
            String name = shared.isEmpty() ? prefix : shared;
            setField(head + name + (count == 1 && only.directory() ? separator() : ""));
            notice = count > 1 ? count + " matching names." : result.truncated() ? "Type more of the name." : "";
        }));
    }

    private static String message(Throwable failure) {
        var cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
        return cause instanceof NoSuchFileException ? GONE : FilePages.reason(cause, "Could not read this folder.");
    }

    // Layout, in the picker's units.

    /** Font pixels follow the screen's size, at a whole number of page pixels so the font stays crisp. */
    int scale() {
        double pixelsPerBlock = view.pixelHeight / view.pageHeight;
        return Math.max(1, (int) Math.round(view.chin * 0.24 * pixelsPerBlock / 8));
    }

    /** A centred column: Parent and the path, the names, a status line, then the options, stacked when they don't fit side by side. */
    Layout layout() {
        int s = scale(), w = view.pixelWidth / s, h = view.pixelHeight / s;
        int margin = Math.clamp(h / 14, 4, 18), width = Math.min(w - 2 * margin, MAX_WIDTH), x = (w - width) / 2;
        var font = Minecraft.getInstance().font;
        int hiddenWidth = Math.min(width, 13 + font.width(HIDDEN_LABEL));
        int openWidth = Math.min(width, font.width(OPEN_LABEL) + 25), terminalWidth = Math.min(width, font.width(TERMINAL_LABEL) + 25);
        // One footer row when everything fits; otherwise the buttons share a row below the checkbox, or each takes its own.
        int last = h - margin - BAR, step = BAR + 2;
        boolean pair = openWidth + 4 + terminalWidth <= width, single = pair && hiddenWidth + 8 + openWidth + 4 + terminalWidth <= width;
        Box open, terminal, hiddenBox;
        if (single) {
            terminal = new Box(x + width - terminalWidth, last, terminalWidth, BAR);
            open = new Box(terminal.x() - 4 - openWidth, last, openWidth, BAR);
            hiddenBox = new Box(x, last, hiddenWidth, BAR);
        } else if (pair) {
            open = new Box(x, last, openWidth, BAR);
            terminal = new Box(x + openWidth + 4, last, terminalWidth, BAR);
            hiddenBox = new Box(x, last - step, hiddenWidth, BAR);
        } else {
            terminal = new Box(x, last, terminalWidth, BAR);
            open = new Box(x, last - step, openWidth, BAR);
            hiddenBox = new Box(x, last - 2 * step, hiddenWidth, BAR);
        }
        // The machine control shows only once BB has another machine.
        int machineWidth = machines.size() > 1 ? Math.min(width / 3, font.width(machineLabel()) + 17) : 0;
        var machine = new Box(x, margin, machineWidth, BAR);
        int parentX = x + (machineWidth > 0 ? machineWidth + 4 : 0), parentWidth = font.width(PARENT_LABEL) + 27;
        var back = new Box(parentX, margin, parentWidth, BAR);
        var path = new Box(parentX + parentWidth + 4, margin, x + width - parentX - parentWidth - 4, BAR);
        var status = new Box(x, hiddenBox.y() - 13, width, 11);
        int top = margin + BAR + 6;
        var list = new Box(x, top, width, Math.max(0, status.y() - 2 - top));
        var track = new Box(list.x() + list.width() - TRACK, list.y(), TRACK, list.height());
        return new Layout(s, w, h, machine, back, path, list, track, status, hiddenBox, open, terminal, list.height() / ROW);
    }

    /** Whether a row shows its Files and Terminal buttons: a folder under the pointer or chosen. */
    boolean showsActions(int row, int hoveredRow) {
        return row >= 0 && row < shown.size() && shown.get(row).directory() && (row == selected || row == hoveredRow);
    }

    /** A folder row's button box, right-aligned in the row. Icons only when labels would crowd the name. */
    Box actionBox(Layout layout, int row, Action action) {
        var box = rowBox(layout, row);
        var font = Minecraft.getInstance().font;
        boolean labels = box.width() - labelledWidth(font) >= 40;
        int right = box.x() + box.width();
        for (int i = Action.values().length - 1; i >= 0; i--) {
            var each = Action.values()[i];
            int width = labels ? font.width(each.label) + 18 : 15;
            if (each == action) return new Box(right - width, box.y(), width, ROW);
            right -= width + 2;
        }
        throw new IllegalArgumentException();
    }

    /** The width a row's buttons take with their labels. */
    private static int labelledWidth(Font font) {
        int width = 0;
        for (var action : Action.values()) width += font.width(action.label) + 18 + 2;
        return width;
    }

    /** The folder row button under a point, or null. Any folder row under the pointer is showing its buttons. */
    private Action actionAt(Layout layout, int row, double x, double y) {
        if (!shown.get(row).directory()) return null;
        for (var each : Action.values()) if (actionBox(layout, row, each).contains(x, y)) return each;
        return null;
    }

    Action hoveredAction() {
        var at = pointer();
        if (at == null) return null;
        var layout = layout();
        int row = rowAt(layout, at[0], at[1]);
        return row < 0 ? null : actionAt(layout, row, at[0], at[1]);
    }

    private int maxScroll(Layout layout) { return Math.max(0, shown.size() - layout.rows); }

    private Box thumb(Layout layout) {
        var list = layout.list;
        int height = Math.max(6, list.height() * layout.rows / Math.max(1, shown.size()));
        int y = list.y() + (list.height() - height) * scroll / Math.max(1, maxScroll(layout));
        return new Box(layout.track.x(), y, TRACK, height);
    }

    private double[] units(double x, double y) {
        int s = scale();
        return new double[] {x / view.pageWidth * view.pixelWidth / s, y / view.pageHeight * view.pixelHeight / s};
    }

    /** The machine menu's row under a point in units, or -1. */
    private int menuRowAt(Layout layout, double x, double y) {
        if (!layout.list.contains(x, y)) return -1;
        int row = (int) ((y - layout.list.y()) / ROW);
        return row < machines.size() && row < layout.rows ? row : -1;
    }

    /** The shown row under a point in units, or -1. */
    private int rowAt(Layout layout, double x, double y) {
        if (menu) return -1;
        if (!layout.list.contains(x, y) || x >= layout.track.x()) return -1;
        int row = scroll + (int) ((y - layout.list.y()) / ROW);
        return row < shown.size() && row < scroll + layout.rows ? row : -1;
    }

    /** A visible row's box, for drawing and checks. */
    Box rowBox(Layout layout, int row) {
        return new Box(layout.list.x(), layout.list.y() + (row - scroll) * ROW, layout.list.width() - TRACK - 2, ROW);
    }

    /** Converts a box in units to page blocks: left, top, width, height. */
    double[] blocks(Box box) {
        double s = scale(), sx = view.pageWidth / view.pixelWidth * s, sy = view.pageHeight / view.pixelHeight * s;
        return new double[] {box.x() * sx, box.y() * sy, box.width() * sx, box.height() * sy};
    }

    /** The player's pointer on this page, in units, or null. */
    private double[] pointer() {
        var at = ScreenInput.pagePoint(view);
        return at == null ? null : units(at[0], at[1]);
    }

    Control hovered() {
        var at = pointer();
        if (at == null) return null;
        var layout = layout();
        for (var control : Control.values()) if (layout.control(control).contains(at[0], at[1])) return control;
        return null;
    }

    int hoveredRow() {
        var at = pointer();
        if (at == null) return -1;
        return menu ? menuRowAt(layout(), at[0], at[1]) : rowAt(layout(), at[0], at[1]);
    }

    /** Whether the pointer is over something that acts when clicked. */
    boolean overAction() {
        var at = pointer();
        if (at == null) return false;
        var layout = layout();
        return hovered() != null || rowAt(layout, at[0], at[1]) >= 0 || (menu && menuRowAt(layout, at[0], at[1]) >= 0) || (layout.track.contains(at[0], at[1]) && maxScroll(layout) > 0);
    }

    private int caretAt(Layout layout, double x) {
        var font = Minecraft.getInstance().font;
        double offset = x - layout.path.x() - 4, left = 0;
        for (int i = Math.min(fieldStart, field.length()); i < field.length(); ) {
            int next = field.offsetByCodePoints(i, 1);
            double width = font.width(field.substring(i, next));
            if (offset < left + width / 2) return i;
            left += width;
            i = next;
        }
        return field.length();
    }

    // Drawing.

    boolean painted() { return drawn != null && target != null; }
    //? if >=26.3 {
    Identifier texture() { return target.location; }
    //?} else
    //Identifier texture() { return location; }

    /**
     * Draws the picker into its texture when what it shows has changed, or when forced for a screenshot. Called before
     * the world renders, while the main target is bound. Folders are listed again every few seconds while watched.
     */
    boolean render(boolean force) {
        if (closed) return false;
        if (!refreshing && !listingRuns.get() && view.live() && System.nanoTime() - listedAt > (remote != null ? REMOTE_REFRESH_NANOS : REFRESH_NANOS)) load(true);
        boolean typing = ScreenInput.pageTyping(view);
        var look = new Look(hovered(), hoveredRow(), hoveredAction(), action, focus, typing, typing && focus == Focus.PATH && Util.getMillis() / 530 % 2 == 0,
            hasParent(), view.fileError, shown, scroll, selected, field.toString(), caret, anchor, loading, error, notice, truncated, hidden, menu, machines, machineLabel());
        if (!force && look.equals(drawn) && target != null) {
            // Keep the latest list reference so an unchanged refresh is compared only once.
            drawn = look;
            return false;
        }
        int w = view.pixelWidth, h = view.pixelHeight;
        //? if >=26.3 {
        if (target == null) {
            target = new ScreenView.Texture("picker");
            target.fit(w, h);
        }
        paint(w, h, look);
        //?} else {
        /*var mc = Minecraft.getInstance();
        if (target == null) {
            target = new TextureTarget(w, h, false, Minecraft.ON_OSX);
            mc.getTextureManager().register(location, new Canvas(target.getColorTextureId()));
        }
        target.setClearColor(0, 0, 0, 0);
        target.clear(Minecraft.ON_OSX);
        target.bindWrite(true);
        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, w, h, 0, 1000, 21000), VertexSorting.ORTHOGRAPHIC_Z);
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        modelView.translation(0, 0, -11000);
        RenderSystem.applyModelViewMatrix();
        try {
            var graphics = new GuiGraphicsExtractor(mc, BUFFERS);
            var layout = layout();
            graphics.pose().scale(layout.scale, layout.scale, 1);
            draw(new Gui(graphics), layout, look);
            graphics.flush();
        } finally {
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
            mc.getMainRenderTarget().bindWrite(true);
        }
        GlStateManager._bindTexture(target.getColorTextureId());
        GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        *///?}
        drawn = look;
        return true;
    }

    /** The last drawn picker, top row first. Owned by the caller. */
    CompletableFuture<NativeImage> read() {
        //? if >=26.3 {
        return target.read().thenApply(FilePicker::flipped);
        //?} else {
        /*var image = new NativeImage(target.width, target.height, false);
        GlStateManager._bindTexture(target.getColorTextureId());
        image.downloadTexture(0, false);
        image.flipY();
        return CompletableFuture.completedFuture(image);
        *///?}
    }

    private void releaseTexture() {
        if (target == null) return;
        //? if >=26.3 {
        target.release();
        // None yet if the first paint failed.
        if (depthView != null) depthView.close();
        if (depth != null) depth.close();
        depthView = null;
        depth = null;
        //?} else {
        /*Minecraft.getInstance().getTextureManager().release(location);
        target.destroyBuffers();
        *///?}
        target = null;
        drawn = null;
    }

    /** Where the picker draws: fills and text in its own units, each over what came before. */
    private interface Paint {
        void fill(int x0, int y0, int x1, int y1, int color);
        void text(Font font, String text, int x, int y, int color);

        /** A one-unit frame inside the box, as vanilla draws one. */
        default void outline(int x, int y, int width, int height, int color) {
            fill(x, y, x + width, y + 1, color);
            fill(x, y + height - 1, x + width, y + height, color);
            fill(x, y + 1, x + 1, y + height - 1, color);
            fill(x + width - 1, y + 1, x + width, y + height - 1, color);
        }

        /** An icon, one unit for each # in its rows. */
        default void icon(String[] mask, int x, int y, int color) {
            for (int j = 0; j < mask.length; j++) for (int i = 0; i < mask[j].length(); i++)
                if (mask[j].charAt(i) == '#') fill(x + i, y + j, x + i + 1, y + j + 1, color);
        }
    }

    //? if >=26.3 {
    private static final Projection PROJECTION = new Projection();
    private static ProjectionMatrixBuffer projectionBuffer;

    /**
     * Draws the picker into its texture's full-size level, as a picture-in-picture renderer draws into its own: y down
     * from the top, so the texture's first row is the picker's bottom.
     */
    private void paint(int w, int h, Look look) {
        var device = RenderSystem.getDevice();
        if (depth == null) {
            var format = Minecraft.getInstance().gameRenderer.mainRenderTarget().getDepthTexture().getFormat();
            depth = device.createTexture(() -> target.location + " depth", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_RENDER_ATTACHMENT, format, target.width, target.height, 1, 1);
            depthView = device.createTextureView(depth);
        }
        // Apart, as the texture has mip levels and its depth none.
        var encoder = device.createCommandEncoder();
        encoder.clearColorTexture(target.getTexture(), new Vector4f(0, 0, 0, 0));
        encoder.clearDepthTexture(depth, 0);
        if (projectionBuffer == null) projectionBuffer = new ProjectionMatrixBuffer("Screen file picker");
        PROJECTION.setupOrtho(-1000, 1000, w, h, true);
        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(projectionBuffer.getBuffer(PROJECTION), ProjectionType.ORTHOGRAPHIC);
        try {
            var layout = layout();
            var pose = new PoseStack();
            pose.scale(layout.scale, layout.scale, 1);
            var submits = new Submits(pose);
            draw(submits, layout, look);
            try (var frame = Minecraft.getInstance().gameRenderer.featureRenderDispatcher().prepareFrame(submits.storage);
                 var pass = device.createCommandEncoder().createRenderPass(() -> "Screen file picker", /*? if >=26.4 {*/net.minecraft.client.renderer.RenderPassLayouts.COLOR_DEPTH, /*?}*/target.top(), Optional.empty(), depthView, OptionalDouble.empty())) {
                RenderSystem.bindDefaultUniforms(pass);
                FeatureRenderDispatcher.renderAllFeatures(pass, frame);
            }
        } finally {
            RenderSystem.restoreProjectionMatrix();
        }
        target.drawn();
        target.updateMipmaps();
    }

    /** Fills and text submitted each in an order of its own, so each lands over what came before, as on a GUI. */
    private static final class Submits implements Paint {
        final SubmitNodeStorage storage = new SubmitNodeStorage();
        private final PoseStack pose;
        private int next;

        Submits(PoseStack pose) { this.pose = pose; }

        @Override public void fill(int x0, int y0, int x1, int y1, int color) {
            storage.order(next++).submitCustomGeometry(pose, RenderTypes.debugQuads(), (p, out) -> quad(p, out, x0, y0, x1, y1, color));
        }

        // An icon's units never overlap, so they share one order.
        @Override public void icon(String[] mask, int x, int y, int color) {
            storage.order(next++).submitCustomGeometry(pose, RenderTypes.debugQuads(), (p, out) -> {
                for (int j = 0; j < mask.length; j++) for (int i = 0; i < mask[j].length(); i++)
                    if (mask[j].charAt(i) == '#') quad(p, out, x + i, y + j, x + i + 1, y + j + 1, color);
            });
        }

        private static void quad(PoseStack.Pose p, VertexConsumer out, int x0, int y0, int x1, int y1, int color) {
            out.addVertex(p, x0, y0, 0).setColor(color);
            out.addVertex(p, x0, y1, 0).setColor(color);
            out.addVertex(p, x1, y1, 0).setColor(color);
            out.addVertex(p, x1, y0, 0).setColor(color);
        }

        @Override public void text(Font font, String text, int x, int y, int color) {
            storage.order(next++).submitText(pose, x, y, FormattedCharSequence.forward(text, Style.EMPTY), false, Font.DisplayMode.NORMAL, 0xF000F0, color, 0, 0);
        }
    }

    /** The image upside down. */
    private static NativeImage flipped(NativeImage image) {
        try (image) {
            var flipped = new NativeImage(image.getWidth(), image.getHeight(), false);
            long row = image.getWidth() * 4L;
            for (int y = 0; y < image.getHeight(); y++)
                MemoryUtil.memCopy(image.getPointer() + y * row, flipped.getPointer() + (image.getHeight() - 1 - y) * row, row);
            return flipped;
        }
    }
    //?} else {
    /*private record Gui(GuiGraphicsExtractor g) implements Paint {
        @Override public void fill(int x0, int y0, int x1, int y1, int color) { g.fill(x0, y0, x1, y1, color); }
        @Override public void text(Font font, String text, int x, int y, int color) { g.text(font, text, x, y, color, false); }
    }
    *///?}

    private void draw(Paint paint, Layout l, Look look) {
        var font = Minecraft.getInstance().font;
        paint.fill(0, 0, l.width, l.height, ScreenRenderer.SURFACE);
        var over = look.over();

        // The machine, with a small down arrow for its menu.
        var m = l.machine;
        if (m.width() > 0) {
            fill(paint, m, menu || over == Control.MACHINE ? BUTTON_HOVER : ScreenRenderer.FIELD);
            paint.text(font, font.plainSubstrByWidth(look.machine(), m.width() - 17), m.x() + 5, m.y() + 4, ScreenRenderer.TEXT);
            int ax = m.x() + m.width() - 10, ay = m.y() + 6;
            for (int j = 0; j < 3; j++) paint.fill(ax + j, ay + j, ax + 5 - j, ay + j + 1, ScreenRenderer.TEXT);
        }

        // The picker arrow opens the parent folder; the screen bar keeps navigation history.
        fill(paint, l.back, look.back() && over == Control.BACK ? BUTTON_HOVER : ScreenRenderer.FIELD);
        int arrowColor = look.back() ? ScreenRenderer.TEXT : ScreenRenderer.DIM;
        paint.icon(PARENT_ICON, l.back.x() + 6, l.back.y() + 3, arrowColor);
        paint.text(font, PARENT_LABEL, l.back.x() + 21, l.back.y() + 4, arrowColor);

        // The path field: while it has the keyboard, the caret stays in view; at rest it shows the path's end.
        var p = l.path;
        fill(paint, p, ScreenRenderer.FIELD);
        String text = look.field();
        int room = p.width() - 8;
        boolean editing = look.typing() && focus == Focus.PATH;
        int last = text.length() - font.plainSubstrByWidth(text, room, true).length();
        if (editing) {
            fieldStart = Math.min(Math.min(fieldStart, caret), last);
            if (font.width(text.substring(fieldStart, caret)) > room)
                fieldStart = caret - font.plainSubstrByWidth(text.substring(0, caret), room, true).length();
        } else fieldStart = last;
        String visible = font.plainSubstrByWidth(text.substring(fieldStart), room);
        int textX = p.x() + 4, textY = p.y() + 4, end = fieldStart + visible.length();
        int low = Math.clamp(Math.min(caret, anchor), fieldStart, end), high = Math.clamp(Math.max(caret, anchor), fieldStart, end);
        if (editing && low < high)
            paint.fill(textX + font.width(text.substring(fieldStart, low)), textY - 1, textX + font.width(text.substring(fieldStart, high)), textY + 9, ScreenRenderer.SELECTION);
        paint.text(font, visible, textX, textY, ScreenRenderer.TEXT);
        if (look.caretOn() && caret >= fieldStart && caret <= end) {
            int at = textX + font.width(text.substring(fieldStart, caret));
            paint.fill(at, textY - 1, at + 1, textY + 9, ScreenRenderer.TEXT);
        }

        // The machine menu covers the names: this computer, then the others, offline ones dimmed.
        if (menu) {
            for (int row = 0; row < machines.size() && row < l.rows; row++) {
                var machine = machines.get(row);
                var box = new Box(l.list.x(), l.list.y() + row * ROW, l.list.width() - TRACK - 2, ROW);
                boolean local = machine.get("local").getAsBoolean(), connected = machine.get("connected").getAsBoolean();
                String name = local ? LOCAL_LABEL : machine.get("name").getAsString() + (connected ? "" : " - offline");
                boolean current = local ? remote == null : remote != null && machine.get("id").getAsString().equals(remote.hostId());
                if (current) fill(paint, box, CHOSEN);
                else if (row == look.overRow()) fill(paint, box, HOVER);
                paint.text(font, font.plainSubstrByWidth(name, box.width() - 6), box.x() + 3, box.y() + 2,
                    local || connected ? ScreenRenderer.TEXT : ScreenRenderer.DIM);
            }
        }

        // The folder's names, left-aligned in the centred column.
        for (int row = scroll; !menu && row < shown.size() && row < scroll + l.rows; row++) {
            var box = rowBox(l, row);
            var entry = shown.get(row);
            if (row == selected) fill(paint, box, look.typing() && focus == Focus.LIST ? ScreenRenderer.SELECTION : CHOSEN);
            else if (row == look.overRow()) fill(paint, box, HOVER);
            String name = entry.directory() ? entry.name() + "/" : entry.link() ? entry.name() + " - link" : entry.name();
            int width = box.width() - 6;
            if (showsActions(row, look.overRow())) {
                for (var each : Action.values()) {
                    var button = actionBox(l, row, each);
                    boolean keyed = row == selected && look.action() == each && look.typing() && focus == Focus.LIST;
                    fill(paint, button, row == look.overRow() && look.overAction() == each ? BUTTON_HOVER : ScreenRenderer.FIELD);
                    if (keyed) paint.outline(button.x(), button.y(), button.width(), button.height(), ScreenRenderer.TEXT);
                    paint.icon(each.icon, button.x() + 3, button.y() + 1, ScreenRenderer.TEXT);
                    if (button.width() > 15) paint.text(font, each.label, button.x() + 15, button.y() + 2, ScreenRenderer.TEXT);
                }
                width = actionBox(l, row, Action.FILES).x() - box.x() - 6;
            }
            if (font.width(name) > width) name = font.plainSubstrByWidth(name, width - font.width("…")) + "…";
            int color = entry.directory() ? ScreenRenderer.TEXT : entry.link() ? ScreenRenderer.DIM : FILE;
            paint.text(font, name, box.x() + 3, box.y() + 2, color);
        }
        if (!menu && maxScroll(l) > 0 && l.rows > 0) {
            var thumb = thumb(l);
            paint.fill(thumb.x() + 2, thumb.y(), thumb.x() + thumb.width(), thumb.y() + thumb.height(), grabbed >= 0 ? ScreenRenderer.STATUS : ScreenRenderer.DIM);
        }
        String empty = loading ? "Loading…" : !error.isEmpty() ? "" : all.isEmpty() ? "This folder is empty" : shown.isEmpty() ? "Only hidden files here" : "";
        if (!menu && !empty.isEmpty() && l.rows > 0) paint.text(font, empty, l.list.x() + 3, l.list.y() + 2, ScreenRenderer.DIM);

        String status = !look.fileError().isEmpty() ? look.fileError() : !error.isEmpty() ? error : notice;
        int statusColor = !look.fileError().isEmpty() || !error.isEmpty() ? ScreenRenderer.WARN : ScreenRenderer.STATUS;
        if (status.isEmpty() && truncated) {
            status = "Showing the first " + String.format("%,d", MAX_NAMES) + " names. Type a path to reach others.";
            statusColor = ScreenRenderer.DIM;
        }
        paint.text(font, font.plainSubstrByWidth(status, l.status.width()), l.status.x(), l.status.y() + 2, statusColor);

        // Show hidden files, Open this folder and Open terminal.
        var box = l.hidden;
        int check = over == Control.HIDDEN ? ScreenRenderer.TEXT : ScreenRenderer.STATUS;
        int cx = box.x(), cy = box.y() + 3;
        paint.fill(cx, cy, cx + 9, cy + 9, check);
        paint.fill(cx + 1, cy + 1, cx + 8, cy + 8, ScreenRenderer.SURFACE);
        if (hidden) paint.fill(cx + 2, cy + 2, cx + 7, cy + 7, ScreenRenderer.TEXT);
        paint.text(font, font.plainSubstrByWidth(HIDDEN_LABEL, box.width() - 13), cx + 13, box.y() + 4, check);
        button(paint, font, l.open, FILES_ICON, OPEN_LABEL, over == Control.OPEN_FOLDER);
        button(paint, font, l.terminal, TERMINAL_ICON, TERMINAL_LABEL, over == Control.TERMINAL);
    }

    /** A footer button: icon, then label. */
    private static void button(Paint paint, Font font, Box box, String[] icon, String label, boolean over) {
        fill(paint, box, over ? BUTTON_HOVER : ScreenRenderer.FIELD);
        paint.icon(icon, box.x() + 6, box.y() + 3, ScreenRenderer.TEXT);
        paint.text(font, font.plainSubstrByWidth(label, box.width() - 25), box.x() + 19, box.y() + 4, ScreenRenderer.TEXT);
    }

    private static final String[] PARENT_ICON = {
        ".........", "....#....", "...#.....", "..#......", ".#######.", "..#......", "...#.....", "....#....", "........."};

    private static void fill(Paint paint, Box box, int color) { paint.fill(box.x(), box.y(), box.x() + box.width(), box.y() + box.height(), color); }

    /** Runs on the render thread as a task of its own, never inline, like ScreenView's. */
    private static void onRender(Runnable task) {
        Minecraft.getInstance().schedule(task);
    }

    //? if <26.3 {
    /*/^* Lets the panel's render type sample the target's colour texture, which the target owns and deletes. ^/
    private static final class Canvas extends AbstractTexture {
        Canvas(int id) { this.id = id; }
        @Override public void load(ResourceManager manager) {}
        @Override public void releaseId() { id = -1; }
    }
    *///?}
}
