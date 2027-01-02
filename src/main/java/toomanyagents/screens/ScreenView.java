package toomanyagents.screens;

import static toomanyagents.screens.ScreenEntity.PX;
import static toomanyagents.screens.ScreenEntity.chinPixels;
import static toomanyagents.screens.ScreenEntity.pageHeight;
import static toomanyagents.screens.ScreenEntity.viewport;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.cef.browser.ScreenBrowser;
import org.lwjgl.system.MemoryUtil;
import toomanyagents.ui.Errors;
//? if >=26.3 {
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.FrameBufferAttachment;
//? if <26.4
//import com.mojang.renderpearl.backend.opengl.GlStateManager;
import java.util.Optional;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
//?}
//? if >=26.4 {
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureHandle;
//?} else
//import net.minecraft.client.renderer.texture.AbstractTexture;
//? if <26.3 {
/*import com.mojang.renderpearl.backend.opengl.GlStateManager;
import java.nio.IntBuffer;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
*///?}

/** One screen on the client: its browser and the textures its frames land in. Render thread only. */
final class ScreenView implements ScreenBrowser.View {
    static final String OPEN_FAILED = "Could not open this location.";
    private static int nextId;

    /** The entity this view draws; replaced when the same screen is tracked again. */
    ScreenEntity screen;
    ScreenIndex.Entry entry;
    /** This client's player placed the screen. Anyone else's is drawn blank and takes no input, unless they share it. */
    boolean owned;
    final Direction facing, right, up;
    final int blocksWide, blocksHigh;
    /**
     * The bezel is a pixel wide on top and at the sides. Below the page, the chin holds a ledge pixel, the band of
     * controls and a bottom pixel. chinPixels is the chin's height; band and chin are in blocks, like the page's size.
     */
    final int chinPixels;
    final double band, chin, pageWidth, pageHeight;
    /** How far the chin's keys stand out and its fields sink, in blocks: half a pixel on the thinnest chin, where a whole one looks heavy. */
    final double relief;
    final int pixelWidth, pixelHeight;
    /** The page's top-left corner in the world, on the recessed glass a pixel behind the bezel's front. */
    final Vec3 topLeft;
    final Vec3 normal, rightVector, upVector;
    private final Texture page = new Texture("page"), popup = new Texture("popup");
    /** The bezel's focus vein masks for this screen's layout, made on first focus. */
    ScreenBezel.Veins veins;
    /** This player's share of their screen, while it is shared; or what they see of another's, while they watch it. */
    ScreenShare.State share;
    ScreenPicture.State picture;
    /** What this player hears of another's shared screen, while they listen to it. */
    ScreenHearing.State hearing;
    /** The address this player shares their screen by, as the host was last told; "" for none. */
    String sharedLink = "";
    /** Another player's screen shared as a link, while this player is near it. Its page runs here, in a browser of this view's. */
    ScreenLink.State link;
    /** The player's drawing on the page, as the page last reported it; null for none. */
    ScreenDrawing.Drawn drawn;

    /** The screen's controls: its name label, then the bar's in one bar's order, left to right. */
    enum Part { NAME, BACK, FORWARD, RELOAD, ADDRESS, DRAW, COLOR, CLEAR, SHARE, SOUND, POWER }
    /** Each control's left, top, right and bottom edge, in blocks from the page's top-left corner. */
    private final double[][] parts = new double[Part.values().length][4];
    /** Some keys stand in a rail up the page's right side (ScreenEntity.rail). */
    final boolean rail;
    /** The gap between keys, in bezel pixels. */
    private double keyGap;
    /** A nametag's font pixel, in blocks, so screen names match the names over stations. */
    static final double LABEL_PIXEL = 0.025;
    /**
     * The name label's text, or null while it's hidden, and its bounds in page space: on the wall below the
     * screen, else above it. It hides when blocks leave no room for it.
     */
    String labelText;
    double labelLeft, labelTop, labelRight, labelBottom;
    /** The label's depth: on the wall, just off it. */
    static final double LABEL_Z = ScreenBezel.BACK - 0.003;

    volatile ScreenBrowser browser;
    /** Shown instead of a browser for a human-granted ?pick location. */
    FilePicker picker;
    enum Provenance { HUMAN, AGENT }
    record Grant(ConfinedFiles.Root root, Provenance provenance, String owner, String terminal, RemoteFiles.Root remote) {
        Grant(ConfinedFiles.Root root, Provenance provenance, String owner, String terminal) { this(root, provenance, owner, terminal, null); }
        boolean files() { return root != null || remote != null; }
    }
    private static final java.util.concurrent.atomic.AtomicLong nextDocument = new java.util.concurrent.atomic.AtomicLong();
    record Access(ScreenBrowser browser, long generation, ConfinedFiles.Root root, Provenance provenance, String owner, String terminal,
                  RemoteFiles.Root remote, long document) {
        Access(ScreenBrowser browser, long generation, ConfinedFiles.Root root, Provenance provenance, String owner, String terminal, RemoteFiles.Root remote) {
            this(browser, generation, root, provenance, owner, terminal, remote, nextDocument.incrementAndGet());
        }
    }
    private Grant fileGrant;
    private CompletableFuture<?> granting;
    private String grantAttempt = "";
    String fileError = "";
    /**
     * What the current built-in browser may load, bound to that native browser and the page generation it was granted
     * for; the authorized root joins it with the files view. Null on the web and for every browser but the current one.
     */
    volatile Access access;
    int terminalPending;
    /** Addresses outside the current native history, nearest first. Crossing browser kinds always reopens fresh. */
    final LinkedList<Entry> behind = new LinkedList<>(), ahead = new LinkedList<>();
    record Entry(String url, String title, Grant grant) {}
    private static final int HISTORY = 50;
    private boolean browserBack, browserForward;
    /** Detached only long enough to read its history, then closed before the replacement opens. */
    private ScreenBrowser departing;
    private long historyReading;
    String url = "", title = "";
    /** Files the page saved, or failed to, since an agent's call last reported them. */
    final java.util.List<String> downloads = new java.util.ArrayList<>();
    /**
     * The player's last click or key on the page, unless an agent's call has come since, and whether the page's next
     * address is the player's doing.
     */
    private long inputAt;
    private boolean playerInput, playerNavigating;
    /** The most the page's device scale can be: the screen's own until an agent's call emulates more. */
    private double deviceScale = Chromium.HIGH_SCALE;
    /** The browser whose input last failed, which is logged only once. */
    private ScreenBrowser inputFailed;
    /** Agent calls waiting on this page; closing it fails them. An open waits for its page's load to finish. */
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private final Set<CompletableFuture<Void>> frames = ConcurrentHashMap.newKeySet();
    /** Agents' DevTools calls, which must not outlive the browser they were sent to. */
    private final Set<CompletableFuture<String>> commands = ConcurrentHashMap.newKeySet();
    private CompletableFuture<Void> opening;
    private CompletableFuture<Void> waking;
    private boolean pageReady;
    private boolean openingStarted, openingFinished;
    /** The page an open replaced, whose late loads mustn't complete it. */
    private String superseded = "";
    /** Changes whenever an agent opens a page or the browser closes, so a call's answer can't come from another page. */
    volatile long generation;
    /** The latest change to the screen's URL this view has followed. */
    private long revision = -1;
    /** Marks this view's own URL edits, so it knows them when they come back in the record. */
    private final String token = UUID.randomUUID().toString();
    private long urlEdits;
    boolean loading, canGoBack, canGoForward, crashed;
    /** The focused element takes text. */
    boolean editable;
    int cursor;
    Rectangle popupBounds;
    private boolean popupShown;
    private volatile boolean live = true;
    long lastSeen;

    ScreenView(ScreenEntity screen) {
        this(ScreenViews.entry(screen));
        this.screen = screen;
    }

    ScreenView(ScreenIndex.Entry entry) {
        this.entry = entry;
        facing = Direction.byName(entry.facing());
        up = Direction.byName(entry.up());
        right = ScreenEntity.right(facing, up);
        upVector = Vec3.atLowerCornerOf(up.getUnitVec3i());
        blocksWide = entry.width();
        blocksHigh = entry.height();
        chinPixels = chinPixels(blocksWide, blocksHigh);
        chin = chinPixels * PX;
        band = (chinPixels - 2) * PX;
        relief = (chinPixels == 3 ? 0.5 : 1) * PX;
        rail = ScreenEntity.rail(blocksWide, blocksHigh);
        pageWidth = ScreenEntity.pageWidth(blocksWide, blocksHigh);
        pageHeight = pageHeight(blocksHigh, chinPixels);
        var pixels = viewport(blocksWide, blocksHigh);
        pixelWidth = pixels[0];
        pixelHeight = pixels[1];
        normal = Vec3.atLowerCornerOf(facing.getUnitVec3i());
        rightVector = Vec3.atLowerCornerOf(right.getUnitVec3i());
        layout();
        topLeft = Vec3.atCenterOf(entry.pos()).add(normal.scale(-0.5 + ScreenEntity.DEPTH - PX))
            .add(rightVector.scale(-0.5 + PX)).add(upVector.scale(blocksHigh - 0.5 - PX));
    }

    boolean matches(ScreenEntity other) {
        return matches(ScreenViews.entry(other));
    }

    boolean matches(ScreenIndex.Entry other) {
        return other.width() == blocksWide && other.height() == blocksHigh && other.facing().equals(entry.facing())
            && other.up().equals(entry.up()) && other.pos().equals(entry.pos()) && other.dimension().equals(entry.dimension());
    }

    Vec3 center() { return topLeft.add(rightVector.scale(pageWidth / 2)).add(upVector.scale(-pageHeight / 2)); }

    /** The point of the page nearest to a position. */
    Vec3 nearest(Vec3 position) {
        Vec3 offset = position.subtract(topLeft);
        return topLeft.add(rightVector.scale(Math.clamp(offset.dot(rightVector), 0, pageWidth)))
            .add(upVector.scale(-Math.clamp(-offset.dot(upVector), 0, pageHeight)));
    }

    /** Where a ray meets the page plane, or a plane lifted that far toward the viewer, in blocks from the page's top-left corner, or null if it points away. */
    double[] hit(Vec3 origin, Vec3 direction, double lift) {
        double facingDot = direction.dot(normal);
        if (facingDot >= -1e-6) return null;
        double distance = (topLeft.subtract(origin).dot(normal) + lift) / facingDot;
        if (distance <= 0) return null;
        Vec3 offset = origin.add(direction.scale(distance)).subtract(topLeft);
        return new double[] {offset.dot(rightVector), -offset.dot(upVector), distance};
    }

    /** Places a control at x and y, in bezel pixels from the screen's top-left corner, and returns its right edge. */
    private double place(Part part, double x, double y, double width, double height) {
        parts[part.ordinal()] = new double[] {(x - 1) * PX, (y - 1) * PX, (x + width - 1) * PX, (y + height - 1) * PX};
        return x + width;
    }

    double start(Part part) { return parts[part.ordinal()][0]; }
    double top(Part part) { return parts[part.ordinal()][1]; }
    double end(Part part) { return parts[part.ordinal()][2]; }
    double bottom(Part part) { return parts[part.ordinal()][3]; }

    /** The top of the band of controls, below the ledge. */
    double bandTop() { return pageHeight + PX; }

    /** The control under a point: the name label, or one of the keys or the address, or null. */
    Part part(double x, double y) {
        if (onLabel(x, y)) return Part.NAME;
        for (var part : Part.values())
            if (part != Part.NAME && x >= start(part) && x < end(part) && y >= top(part) && y < bottom(part)) return part;
        return null;
    }

    /** A control's centre in the world, on its face, for development checks. */
    Vec3 partCenter(Part part) {
        if (part == Part.NAME) return topLeft.add(rightVector.scale((labelLeft + labelRight) / 2))
            .add(upVector.scale(-(labelTop + labelBottom) / 2)).add(normal.scale(-LABEL_Z));
        return topLeft.add(rightVector.scale((start(part) + end(part)) / 2)).add(upVector.scale(-(top(part) + bottom(part)) / 2)).add(normal.scale(PX));
    }

    /** The label's text: the screen's name, which follows its holder's while an agent holds the screen's lease. */
    static String label(String name, String holder) {
        return holder.isEmpty() ? name : name.isEmpty() ? holder : name + " - " + holder;
    }

    /** Shows the name label with this text, sized like a nametag and placed where the wall leaves room, or hides it with null. */
    void placeLabel(String text) {
        labelText = text;
        if (text == null) return;
        double width = (Minecraft.getInstance().font.width(text) + 2) * LABEL_PIXEL, height = 10 * LABEL_PIXEL;
        labelLeft = (pageWidth - width) / 2;
        labelRight = labelLeft + width;
        if (clear(false)) labelTop = pageHeight + chin + PX;
        else if (clear(true)) labelTop = -2 * PX - height;
        else labelText = null;
        labelBottom = labelTop + height;
    }

    /** Whether the row of cells just below, or above, the screen is free of blocks under the label's span. */
    private boolean clear(boolean above) {
        var level = Minecraft.getInstance().level;
        if (level == null) return true;
        int first = Math.max(0, (int) Math.floor(labelLeft + PX)), last = Math.min(blocksWide - 1, (int) Math.floor(labelRight + PX));
        for (int i = first; i <= last; i++) {
            var cell = entry.pos().relative(right, i).relative(up, above ? blocksHigh : -1);
            if (!level.getBlockState(cell).getCollisionShape(level, cell).isEmpty()) return false;
        }
        return true;
    }

    /**
     * Whether a point is on the label, the gap between it and the bezel, or a font pixel around it, so moving from the
     * screen to its name doesn't cross a strip that hides the name.
     */
    boolean onLabel(double x, double y) {
        if (labelText == null) return false;
        boolean below = labelTop > pageHeight;
        double top = below ? pageHeight + chin : labelTop - LABEL_PIXEL, bottom = below ? labelBottom + LABEL_PIXEL : -PX;
        return x >= labelLeft - LABEL_PIXEL && x < labelRight + LABEL_PIXEL && y >= top && y < bottom;
    }

    /** The field text's pixel size, in bezel pixels: a share of the band's height, larger on the thinnest bands. */
    double fontPixel() {
        int bandPixels = chinPixels - 2;
        return bandPixels * (bandPixels < 2 ? 0.55 : 0.45) / 7;
    }

    /**
     * Lays out the controls in bezel pixels. The bar runs back, forward, reload, the address taking what's left, then
     * draw, color, clear, share, sound and power. On a rail, power ends the bar and the rest turn the corner in the
     * same order: sound, share, clear, color and draw rise above it beside the page. The gaps narrow on small screens
     * so the address keeps some room.
     */
    private void layout() {
        int key = chinPixels - 2, row = blocksHigh * 16 - chinPixels + 1, column = blocksWide * 16 - 1 - key;
        var bar = rail ? List.of(Part.POWER) : List.of(Part.DRAW, Part.COLOR, Part.CLEAR, Part.SHARE, Part.SOUND, Part.POWER);
        int keys = 3 + bar.size();
        double avail = blocksWide * 16 - 2, addressMin = Math.max(3.5, 2.5 * key);
        keyGap = 0.5;
        for (double each : new double[] {1, 0.75})
            if (avail - keys * (key + each) >= addressMin) { keyGap = each; break; }
        double x = 1;
        for (var part : List.of(Part.BACK, Part.FORWARD, Part.RELOAD)) x = place(part, x, row, key, key) + keyGap;
        x = place(Part.ADDRESS, x, row, avail - keys * (key + keyGap), key) + keyGap;
        for (var part : bar) x = place(part, x, row, key, key) + keyGap;
        var rising = rail ? List.of(Part.SOUND, Part.SHARE, Part.CLEAR, Part.COLOR, Part.DRAW) : List.<Part>of();
        for (int i = 0; i < rising.size(); i++) place(rising.get(i), column, row - (i + 1) * (key + keyGap), key, key);
    }

    /** A pen color's swatch while the colors show, a key's size, on the glass: up from the Color key, or left from it on a rail. */
    Bounds swatch(int index) {
        // The keys' spacing, closer where the glass is too small for it.
        double step = Math.min(band + keyGap * PX, (rail ? pageWidth : pageHeight) / (ScreenDrawing.COLORS.size() + 0.5));
        return rail ? new Bounds(pageWidth - (index + 1) * step, top(Part.COLOR), band, band)
            : new Bounds(start(Part.COLOR), pageHeight - (index + 1) * step, band, band);
    }

    /** The longest of text's cuts that passes. */
    static String fit(String text, java.util.function.Predicate<String> fits) {
        for (String candidate : cuts(text)) if (fits.test(candidate)) return candidate;
        return "";
    }

    /**
     * Text and its shorter forms, longest first: whole, then cut at each word with an ellipsis, then cut mid-word down
     * to one letter and an ellipsis, then the first letter alone.
     */
    private static java.util.List<String> cuts(String text) {
        var out = new java.util.ArrayList<String>();
        out.add(text);
        if (text.isEmpty()) return out;
        for (int space = text.lastIndexOf(' '); space > 0; space = text.lastIndexOf(' ', space - 1)) {
            String head = text.substring(0, space).stripTrailing();
            if (!head.isEmpty()) out.add(head + "…");
        }
        for (int end = text.offsetByCodePoints(text.length(), -1); end > 0; end = text.offsetByCodePoints(end, -1)) {
            String head = text.substring(0, end);
            if (!head.endsWith(" ")) out.add(head + "…");
        }
        out.add(text.substring(0, text.offsetByCodePoints(0, 1)));
        return out;
    }

    enum BlankAction { TERMINAL, FILES, ADDRESS }
    record Bounds(double x, double y, double width, double height) {
        boolean contains(double px, double py) { return px >= x && py >= y && px < x + width && py < y + height; }
    }

    /** The blank page's buttons, stacked and centred on the page. */
    Bounds blankBounds(BlankAction action) {
        double size = chin * 0.6, width = Math.min(pageWidth * 0.8, size * 9), height = Math.min(pageHeight * 0.2, size * 1.6);
        int count = BlankAction.values().length;
        double gap = height * 0.25, top = (pageHeight - count * height - (count - 1) * gap) / 2;
        return new Bounds((pageWidth - width) / 2, top + action.ordinal() * (height + gap), width, height);
    }

    BlankAction blankAction(double x, double y) {
        if (!url.isBlank()) return null;
        for (var action : BlankAction.values()) if (blankBounds(action).contains(x, y)) return action;
        return null;
    }

    boolean onPage(double x, double y) { return x >= 0 && y >= 0 && x <= pageWidth && y < pageHeight; }
    int pixelX(double x) { return Math.clamp((int) Math.floor(x / pageWidth * pixelWidth), 0, pixelWidth - 1); }
    int pixelY(double y) { return Math.clamp((int) Math.floor(y / pageHeight * pixelHeight), 0, pixelHeight - 1); }

    /** Names the next change this view makes to the screen's URL. */
    String urlEdit() { return token + ":" + ++urlEdits; }

    /** Keeps the browser in step with the screen's record. An idle screen has no browser. */
    void sync(Screen record) {
        // A saved address no browser may load leaves the screen idle.
        String value = Screen.place(record.url()) == Screen.Place.NOWHERE ? "" : record.url();
        if (record.revision() > revision) {
            revision = record.revision();
            // Our own edits come back after any later ones we've made; only the latest says where the page should be.
            boolean stale = Screen.editorView(record.editor()).equals(token) && Screen.editorCount(record.editor()) < urlEdits;
            if (!stale && !value.equals(url)) {
                cancelGrant();
                fileGrant = null;
                grantAttempt = "";
                url = value;
                crashed = false;
                closePicker();
                if (browser != null && !url.isBlank() && !FilePages.picker(url)) load(url);
            }
        }
        if (url.isBlank() && awake()) close();
        // A saved location is granted afresh before its page starts. An agent's waits until its environment can be checked.
        boolean grantDue = owned && granting == null && (FilePages.location(url) || HtmlPages.location(url) || TerminalPages.location(url)) && fileGrant == null && !url.equals(grantAttempt);
        if (grantDue) {
            if (TerminalPages.location(url)) openTerminal(url, false, entry.screen().openedBy());
            else openFiles(url, false, entry.screen().openedBy());
        }
        // The picker needs no browser; its location shows only once granted.
        if (browser == null && departing == null && granting == null && !grantDue && owned && !url.isBlank() && !FilePages.picker(url)
                && Chromium.phase() == Chromium.Phase.READY && ScreenViews.canOpen()) {
            start(url);
        }
    }

    void navigate(String target) {
        if (TerminalPages.location(target)) { openTerminal(target, true, ""); return; }
        if (FilePages.location(target) || HtmlPages.location(target)) { openFiles(target, true); return; }
        // A typed script runs in the page rather than becoming the screen's address. Built-in pages run only their own.
        if (target.regionMatches(true, 0, "javascript:", 0, 11)) {
            if (browser != null && !browser.builtin) browser.executeJavaScript(target.substring(11), "", 0);
            return;
        }
        if (Screen.place(target) == Screen.Place.NOWHERE) { fileError = "Screens can't open this address."; return; }
        leavePicker();
        cancelGrant();
        fileGrant = null;
        fileError = "";
        url = target;
        crashed = false;
        if (browser == null) Chromium.start();
        load(target);
        ScreenViews.saveUrl(this, target, true);
    }

    /** Native human controls are the only live source of broader file grants. */
    void files() { openStart(BlankAction.FILES); }

    void terminal() { openStart(BlankAction.TERMINAL); }

    private void openStart(BlankAction action) {
        if (granting != null) return;
        fileError = "";
        var request = ScreenCalls.startFolder(entry.screen().id());
        granting = request;
        request.whenComplete((folder, failure) -> onRender(() -> {
            if (granting != request) return;
            granting = null;
            if (failure != null) { fileError = FilePages.reason(failure, action == BlankAction.TERMINAL ? TerminalPages.FAILED : OPEN_FAILED); return; }
            if (action == BlankAction.TERMINAL) terminal(folder.path(), folder.hostId());
            else if (folder.hostId().isEmpty()) openFiles(Builtin.files(folder.path()) + "?pick", true);
            else openFiles(RemoteFiles.address(folder.machine(), folder.path().toString()) + "&pick", true);
        }));
    }

    /** The picker's choices are native human navigation, like the bar's address field. */
    void choose(String target) {
        fileError = "";
        openFiles(target, true);
    }

    /** Show hidden files changes only how the picker's location is saved, never its grant. */
    void pickerHidden(boolean hidden) {
        if (!picking()) return;
        url = grantAttempt = fileGrant.remote() != null
            ? RemoteFiles.address(fileGrant.remote().machine(), fileGrant.remote().path()) + (hidden ? "&pick&hidden" : "&pick")
            : Builtin.files(java.nio.file.Path.of(fileGrant.root().path())) + (hidden ? "?pick&hidden" : "?pick");
        ScreenViews.saveUrl(this, url, true);
    }

    boolean awake() { return browser != null || picker != null; }

    /** A human grant for a ?pick location; agents' grants never keep ?pick. */
    private boolean picking() {
        return fileGrant != null && fileGrant.provenance() == Provenance.HUMAN && fileGrant.files() && FilePages.picker(url);
    }

    /** Shows the picker at the granted folder, in place of any browser, which must already have left. */
    private void showPicker() {
        if (picker == null) picker = new FilePicker(this);
        picker.open(fileGrant.root(), fileGrant.remote(), FilePages.query(java.net.URI.create(url)).containsKey("hidden"));
        String folder = fileGrant.remote() != null ? fileGrant.remote().path() : fileGrant.root().path();
        var name = java.nio.file.Path.of(folder).getFileName();
        title = name == null ? folder : name.toString();
        generation++;
        crashed = loading = pageReady = browserBack = browserForward = editable = popupShown = false;
        // A browser shown after the picker starts blank rather than with an older page's pixels.
        page.release();
        popup.release();
        history();
    }

    private void closePicker() {
        if (picker == null) return;
        picker.close();
        picker = null;
        ScreenInput.pickerClosed(this);
        generation++;
        history();
    }

    /** Leaving the picker for another page records it as one step back, like leaving a browser. */
    private void leavePicker() {
        if (picker == null) return;
        push(behind, new Entry(url, title, fileGrant));
        ahead.clear();
        closePicker();
    }

    /** What follows a browser's departure, or replaces nothing: the granted picker, or a browser for any other page. */
    private void showLocation() {
        if (picking()) showPicker();
        else if (!url.isBlank() && !FilePages.picker(url)) {
            if (browser == null && departing == null) Chromium.start();
        }
    }

    /** Draws the picker before the world renders, while the screen is watched or a screenshot waits for it. */
    void renderPicker() {
        if (picker == null) return;
        // A screenshot waiting for a fresh frame redraws it even when nothing changed.
        boolean force = !frames.isEmpty();
        if (!live && !force && picker.painted()) return;
        if (!picker.render(force)) return;
        if (waking != null) waking.complete(null);
        paintedFrame();
    }

    private void push(LinkedList<Entry> stack, Entry value) {
        stack.push(value);
        while (stack.size() > HISTORY) stack.removeLast();
    }

    private void cancelGrant() {
        if (granting != null) granting.cancel(true);
        granting = null;
    }

    private CompletableFuture<Void> openFiles(String target, boolean takeover) { return openFiles(target, takeover, ""); }

    /** Shows a local page as the player would, completing once it is shown or failing with why it can't be. */
    CompletableFuture<Void> showPage(String target) { return openFiles(target, true); }

    /**
     * owner is the agent thread whose saved view this is, or "" for the player. An agent's view is granted only inside
     * the environment its plugin reports now, and only at exactly the root it was saved with, so a moved or replaced root
     * fails closed instead of following the change.
     */
    private CompletableFuture<Void> openFiles(String target, boolean takeover, String owner) {
        // A page is granted as a files view of its own file, which must still resolve to the same page.
        boolean page = HtmlPages.location(target);
        String files = page ? HtmlPages.files(target) : target;
        // Like a terminal, a location on another machine waits for BB before it is granted.
        if (owner.isEmpty() && !RemoteFiles.machine(files).isEmpty() && !ScreenCalls.bbConnected.getAsBoolean()) {
            if (takeover) fileError = Errors.NOT_CONNECTED;
            return CompletableFuture.failedFuture(new Errors.Told(Errors.NOT_CONNECTED));
        }
        var agent = owner.isEmpty() ? null : ScreenCalls.agentFiles(owner, environment -> files);
        if (!owner.isEmpty() && agent == null) return CompletableFuture.failedFuture(new IllegalStateException("This view's owner is unavailable."));
        var request = (agent == null ? FilePages.submit(() -> FilePages.grant(files)) : agent.thenApply(opened -> {
            String granted = opened.remote() != null ? opened.remote().path() : opened.root().path();
            if (!page && !granted.equals(FilePages.path(target).toString()))
                throw new java.util.concurrent.CompletionException(new Errors.Told("This folder has moved."));
            return opened;
        })).thenApply(opened -> {
            if (!page) return opened;
            try {
                var shown = HtmlPages.page(opened);
                if (!owner.isEmpty() && !shown.url().split("#", 2)[0].equals(target.split("#", 2)[0]))
                    throw new Errors.Told("This page has moved.");
                return shown;
            } catch (java.io.IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
        });
        cancelGrant();
        grantAttempt = target;
        fileError = "";
        granting = request;
        var shown = new CompletableFuture<Void>();
        request.whenComplete((opened, failure) -> onRender(() -> {
            if (granting != request) { shown.completeExceptionally(new IllegalStateException("Another location replaced it.")); return; }
            granting = null;
            if (failure != null) {
                // A failed takeover leaves the saved location as it was, not to be granted again.
                if (takeover) grantAttempt = url;
                fileError = FilePages.reason(failure, OPEN_FAILED);
                shown.completeExceptionally(new IllegalStateException(fileError));
                return;
            }
            showGranted(opened.url(), new Grant(opened.root(), owner.isEmpty() ? Provenance.HUMAN : Provenance.AGENT, owner, "", opened.remote()), takeover);
            shown.complete(null);
        }));
        return shown;
    }

    /** Applies a completed native grant, keeping the old location in history. */
    private void showGranted(String target, Grant grant, boolean takeover) {
        var previous = picker == null ? null : new Entry(url, title, fileGrant);
        fileGrant = grant;
        url = grantAttempt = target;
        crashed = false;
        if (previous != null) {
            if (!previous.url().equals(url)) { push(behind, previous); ahead.clear(); }
            if (!picking()) closePicker();
            showLocation();
        } else if (browser != null) {
            ahead.clear();
            leave(behind, false);
        } else showLocation();
        ScreenViews.saveUrl(this, url, takeover);
    }

    /** The native picker's Terminal action starts a BB shell at the folder the player chose, on the picker's machine. */
    void terminal(java.nio.file.Path folder) { terminal(folder, picker == null || picker.remote == null ? "" : picker.remote.hostId()); }

    void terminal(java.nio.file.Path folder, String hostId) {
        if (granting != null) return;
        if (!ScreenViews.canOpen()) { fileError = ScreenViews.FULL; return; }
        fileError = "";
        var request = TerminalPages.create(folder, hostId);
        granting = request;
        request.whenComplete((session, failure) -> onRender(() -> {
            if (granting != request) return;
            granting = null;
            if (failure != null) { fileError = FilePages.reason(failure, TerminalPages.FAILED); return; }
            String id = session.get("id").getAsString();
            showGranted(TerminalPages.url(id), new Grant(null, Provenance.HUMAN, "", id), true);
        }));
    }

    /** A saved or typed terminal address is reauthorized through BB before it is shown. */
    private void openTerminal(String target, boolean takeover, String owner) {
        var request = TerminalPages.authorize(target, owner);
        if (request == null) {
            if (takeover) fileError = Errors.NOT_CONNECTED;
            return;
        }
        cancelGrant();
        grantAttempt = target;
        fileError = "";
        granting = request;
        request.whenComplete((session, failure) -> onRender(() -> {
            if (granting != request) return;
            granting = null;
            // A saved terminal that has ended, or that BB no longer has, leaves the screen at its start menu.
            if (!takeover && (failure != null || session.has("status") && "exited".equals(session.get("status").getAsString()))) { powerOff(); return; }
            if (failure != null) { fileError = FilePages.reason(failure, TerminalPages.FAILED); return; }
            String id = session.get("id").getAsString();
            showGranted(TerminalPages.url(id), new Grant(null, owner.isEmpty() ? Provenance.HUMAN : Provenance.AGENT, owner, id), takeover);
        }));
    }

    /** Only a trusted main-frame navigation from bundled controls can choose another grant. */
    void filesIntent(ScreenBrowser source, String target) {
        onRender(() -> {
            if (source != browser || !recentInput() || !FilePages.location(target)) return;
            playerInput = false;
            var grant = access;
            if (grant == null) return;
            boolean picker = FilePages.picker(target);
            // Only leaving through the picker may take over an agent view or choose a broader root.
            if (!picker && (grant.provenance() == Provenance.AGENT || !FilePages.picker(source.getURL()))) {
                if ((grant.root() != null || grant.remote() != null) && FilePages.sameRoot(grant, target)) browser.loadURL(target);
                return;
            }
            openFiles(target, grant.provenance() == Provenance.AGENT);
        });
    }

    /** The player clicked a link from a built-in page out to the web. */
    void follow(ScreenBrowser source, String target) {
        onRender(() -> { if (source == browser && recentInput()) navigate(target); });
    }

    /** Loads a page in this browser, or in a new one when it moves between web and built-in content. */
    private void load(String target) {
        if (browser == null) return;
        if (Screen.builtin(target) == browser.builtin && (!browser.builtin || access == null || access.root() == (fileGrant == null ? null : fileGrant.root()) && access.remote() == (fileGrant == null ? null : fileGrant.remote()) && access.terminal().equals(fileGrant == null ? "" : fileGrant.terminal()))) {
            authorize();
            browser.loadURL(target);
            return;
        }
        ahead.clear();
        leave(behind, false);
    }

    private void authorize() {
        setAccess(browser != null && browser.builtin ? new Access(browser, generation,
            fileGrant == null ? null : fileGrant.root(), fileGrant == null ? Provenance.AGENT : fileGrant.provenance(), fileGrant == null ? entry.screen().openedBy() : fileGrant.owner(), fileGrant == null ? "" : fileGrant.terminal(),
            fileGrant == null ? null : fileGrant.remote()) : null);
    }

    private void setAccess(Access value) {
        Access previous;
        synchronized (this) {
            previous = access;
            access = value;
        }
        FilePages.cancel(previous);
    }

    /** Runs directly in onBeforeBrowse, before the new document can start any data requests. */
    void documentStarting(ScreenBrowser source, String target) {
        String current = source.getURL();
        if (current != null && !current.equals(target) && current.split("#", 2)[0].equals(target.split("#", 2)[0])) return;
        Access previous;
        synchronized (this) {
            previous = access;
            if (source != browser || previous == null || previous.browser() != source || previous.generation() != generation) return;
            // A document boundary keeps the pinned permission, but has its own cancellation identity.
            access = new Access(source, generation, previous.root(), previous.provenance(), previous.owner(), previous.terminal(), previous.remote());
        }
        FilePages.cancel(previous);
    }

    /** A new browser at target becomes the current one. Its access is in place before it makes any request. */
    private void start(String target) {
        browser = Chromium.open(this, target, pixelWidth, pixelHeight);
        deviceScale = Chromium.HIGH_SCALE;
        title = "";
        browserBack = browserForward = pageReady = false;
        loading = true;
        crashed = popupShown = editable = false;
        live = true;
        authorize();
        history();
        browser.createImmediately();
    }

    /** Detaches access immediately and saves only addresses. No old native browser survives restoration. */
    private void leave(LinkedList<Entry> stack, boolean back) {
        var old = browser;
        String oldTitle = title;
        var oldGrant = access == null ? null : new Grant(access.root(), access.provenance(), access.owner(), access.terminal(), access.remote());
        ScreenInput.closing(this);
        failCommands("The page moved to another browser before DevTools answered. The outcome is unknown; check the page before acting again.");
        setAccess(null);
        generation++;
        browser = null;
        departing = old;
        browserBack = browserForward = false;
        old.devTools("Page.getNavigationHistory", "{}").orTimeout(2, java.util.concurrent.TimeUnit.SECONDS)
            .whenComplete((answer, failure) -> onRender(() -> {
                if (departing != old) return;
                var entries = new LinkedList<Entry>();
                try {
                    if (failure == null) {
                        var result = com.google.gson.JsonParser.parseString(answer).getAsJsonObject();
                        var nativeEntries = result.getAsJsonArray("entries");
                        int current = result.get("currentIndex").getAsInt();
                        // Push farthest first, leaving the page we just left nearest the top.
                        int first = back ? nativeEntries.size() - 1 : old.firstEntry();
                        int step = back ? -1 : 1;
                        for (int i = first; back ? i >= current : i <= current; i += step) {
                            var item = nativeEntries.get(i).getAsJsonObject();
                            String address = item.get("url").getAsString();
                            if (Screen.place(address) != Screen.Place.NOWHERE)
                                entries.push(new Entry(address, item.get("title").getAsString(), oldGrant));
                        }
                    }
                } catch (RuntimeException ignored) {
                    entries.clear();
                }
                if (entries.isEmpty() && Screen.place(old.getURL()) != Screen.Place.NOWHERE)
                    entries.push(new Entry(old.getURL(), oldTitle, oldGrant));
                stack.addAll(0, entries);
                while (stack.size() > HISTORY) stack.removeLast();
                Chromium.close(old);
                departing = null;
                // Its replacement starts from sync, once nothing it needs is still pending.
                if (picking()) showPicker();
            }));
    }

    /** Returns to an address outside this browser's history, as the player's own navigation, with its pinned grant. */
    private void restore(LinkedList<Entry> from, boolean back) {
        var entry = from.pop();
        var current = picker == null ? null : new Entry(url, title, fileGrant);
        cancelGrant();
        fileGrant = entry.grant();
        url = entry.url();
        fileError = "";
        playerNavigating = false;
        String owner = fileGrant == null ? "" : fileGrant.owner();
        String restoredUrl = url;
        ScreenViews.edit(this, urlEdit(), record -> new Screen(record.id(), record.name(), restoredUrl, owner));
        if (current == null) {
            leave(back ? ahead : behind, back);
            return;
        }
        push(back ? ahead : behind, current);
        if (!picking()) closePicker();
        showLocation();
    }

    /** Chromium's index controls traversal; the bootstrap page never becomes a Back destination. */
    private void readHistory(ScreenBrowser source) {
        if (source != browser || !source.ready()) return;
        long reading = ++historyReading;
        source.devTools("Page.getNavigationHistory", "{}").thenAccept(answer -> onRender(() -> {
            if (source != browser || reading != historyReading || crashed) return;
            var result = com.google.gson.JsonParser.parseString(answer).getAsJsonObject();
            int length = result.getAsJsonArray("entries").size(), current = result.get("currentIndex").getAsInt();
            browserBack = current > source.firstEntry();
            browserForward = current < length - 1;
            // Restored browsers start with one real entry. A second is a push, including a hash change;
            // replaceState leaves one and therefore preserves the external forward stack.
            if (length - source.firstEntry() > 1) ahead.clear();
            history();
        })).exceptionally(failure -> null);
    }

    private void history() {
        canGoBack = browserBack || !behind.isEmpty();
        canGoForward = browserForward || !ahead.isEmpty();
    }

    private void failCommands(String message) {
        var failure = new ScreenTools.ScreenError("unavailable", message);
        for (var command : commands) command.completeExceptionally(failure);
    }

    /**
     * The player reloading a web page takes it over, like navigating. A files location without file access retries its
     * grant on the same terms as a restore, keeping its owner; a pinned grant is kept as it is.
     */
    void reload() {
        if (!owned) { ScreenLink.reload(this); return; }
        crashed = false;
        if (picker != null) { picker.reload(); return; }
        if ((browser != null || FilePages.picker(url)) && (FilePages.location(url) || HtmlPages.location(url)) && (fileGrant == null || !fileGrant.files())) {
            openFiles(url, false, entry.screen().openedBy());
            return;
        }
        if (TerminalPages.location(url) && (fileGrant == null || fileGrant.terminal().isEmpty())) {
            openTerminal(url, false, entry.screen().openedBy());
            return;
        }
        authorize();
        if (browser != null) browser.reload();
        if (browser == null || !browser.builtin) ScreenViews.edit(this, "", record -> new Screen(record.id(), record.name(), record.url(), ""));
    }

    void back() {
        if (!awake() || !canGoBack) return;
        playerNavigating = true;
        if (browser != null && browserBack) browser.goBack();
        else restore(behind, true);
    }

    void forward() {
        if (!awake() || !canGoForward) return;
        playerNavigating = true;
        if (browser != null && browserForward) browser.goForward();
        else restore(ahead, false);
    }

    /** Closes the browser and leaves the screen idle, keeping its id and name. */
    void powerOff() {
        shutDown();
        ScreenViews.edit(this, urlEdit(), record -> new Screen(record.id(), record.name(), "", ""));
    }

    /** Shows another player's shared address in a browser of this view's own, whose own navigation stays here. */
    void showLink(String target) {
        url = target;
        crashed = false;
        if (browser == null) start(target);
        else browser.loadURL(target);
    }

    /** powerOff without the record change, for callers that make it themselves. */
    void shutDown() {
        close();
        url = "";
        crashed = loading = canGoBack = canGoForward = browserBack = browserForward = editable = false;
        playerNavigating = false;
    }

    void rename(String name) {
        ScreenViews.edit(this, "", record -> new Screen(record.id(), name, record.url(), record.openedBy()));
    }

    /** The player clicked or typed on the page. */
    void playerInput() {
        inputAt = System.nanoTime();
        playerInput = true;
    }

    /** An agent is acting on the page, so what it does next isn't the player's, whatever they did just before. */
    private void agentInput() {
        playerInput = false;
        playerNavigating = false;
    }

    /** An agent shows a page here, with files already granted for a files location. Completes once that page has loaded. */
    CompletableFuture<Void> open(String target, String owner, FilePages.Opened files) {
        agentInput();
        leavePicker();
        cancelGrant();
        fileGrant = new Grant(files == null ? null : files.root(), Provenance.AGENT, owner,
            TerminalPages.location(target) ? TerminalPages.id(target) : "", files == null ? null : files.remote());
        grantAttempt = target;
        fileError = "";
        if (opening != null) opening.completeExceptionally(new ScreenTools.ScreenError("unavailable", "Another page was opened on this screen."));
        // Ready before Chromium is asked, in case it answers at once.
        var waiter = track(new CompletableFuture<Void>());
        opening = waiter;
        openingStarted = openingFinished = false;
        superseded = browser == null ? "" : url;
        generation++;
        url = target;
        title = "";
        crashed = false;
        if (browser != null) load(target);
        else Chromium.start();
        return waiter;
    }

    /** Physical input uses Chromium's complete keyboard mapping, while retaining player navigation ownership. */
    void playerInput(String method, com.google.gson.JsonObject params) {
        // A page still starting takes no input yet.
        if (browser == null || crashed || !browser.ready()) return;
        playerInput();
        var source = browser;
        browser.devTools(method, escaped(params)).exceptionally(error -> {
            onRender(() -> {
                if (browser == source) ScreenInput.closing(this);
                // Once per browser: a page that stops answering fails every key after.
                if (inputFailed == source) return;
                inputFailed = source;
                com.mojang.logging.LogUtils.getLogger().warn("Screen input failed: {}", error.getMessage());
            });
            return null;
        });
    }

    /** DevTools parameters with surrogate pairs escaped: JCEF's JNI string conversion otherwise corrupts emoji. */
    static String escaped(com.google.gson.JsonObject params) {
        var json = new StringBuilder();
        for (char c : params.toString().toCharArray()) {
            if (Character.isSurrogate(c)) json.append(String.format("\\u%04x", (int) c));
            else json.append(c);
        }
        return json.toString();
    }

    /** Runs one DevTools method on the page. */
    CompletableFuture<String> devTools(String method, String params) {
        requirePage();
        if (picker != null) throw new ScreenTools.ScreenError("view_only", "The file picker is view-only. Use screen_screenshot to see it.");
        if (browser == null) throw new ScreenTools.ScreenError("unavailable", "Open a page on the screen first.");
        if (browser.builtin) throw new ScreenTools.ScreenError("view_only", "Built-in pages are view-only. Use screen_screenshot to see them.");
        var call = ScreenCalls.checked(method, com.google.gson.JsonParser.parseString(params), deviceScale, browser.getURL());
        deviceScale = ScreenCalls.deviceScale(method, call, deviceScale);
        agentInput();
        var result = track(new CompletableFuture<String>());
        commands.add(result);
        result.whenComplete((value, failure) -> commands.remove(result));
        browser.devTools(method, call.toString()).whenComplete((value, failure) -> {
            if (failure != null) result.completeExceptionally(failure);
            else result.complete(value);
        });
        return result;
    }

    /** The page as painted, at its layout's size whatever the detail, so it matches agents' coordinates. Owned by the caller. */
    CompletableFuture<NativeImage> frame() {
        requirePage();
        if (picker != null) return picker.read();
        int width = pixelWidth, height = pixelHeight;
        return page.read().thenApply(painted -> {
            if (painted.getWidth() == width && painted.getHeight() == height) return painted;
            try (painted) {
                var image = new NativeImage(width, height, false);
                painted.resizeSubRectTo(0, 0, painted.getWidth(), painted.getHeight(), image);
                return image;
            }
        });
    }

    CompletableFuture<Void> readyPage() {
        requirePage();
        if (url.isBlank()) return CompletableFuture.failedFuture(new ScreenTools.ScreenError("unavailable", "Open a page on the screen first."));
        if (picker != null ? picker.painted() : browser != null && pageReady) return CompletableFuture.completedFuture(null);
        if (waking == null || waking.isDone()) waking = track(new CompletableFuture<Void>());
        return waking;
    }

    CompletableFuture<Void> nextFrame() {
        requirePage();
        var ready = track(new CompletableFuture<Void>());
        frames.add(ready);
        ready.whenComplete((done, failure) -> frames.remove(ready));
        setLive(true);
        if (browser != null) browser.repaint();
        return ready;
    }

    void paintedFrame() { for (var ready : Set.copyOf(frames)) ready.complete(null); }

    private void requirePage() {
        if (crashed) throw new ScreenTools.ScreenError("unavailable", "The page crashed. Reload or open a page before using it again.");
    }

    private <T> CompletableFuture<T> track(CompletableFuture<T> call) {
        pending.add(call);
        call.whenComplete((value, failure) -> pending.remove(call));
        return call;
    }

    int pendingCalls() { return pending.size(); }
    boolean departing() { return departing != null; }
    boolean granting() { return granting != null; }

    /** Distant or unseen screens keep their last frame; their pages tick over slowly. */
    void setLive(boolean value) {
        value = value || !frames.isEmpty();
        if (live == value) return;
        live = value;
        if (browser == null) return;
        FileWatches.live(access, value);
        if (!value) FilePages.sleeping(access);
        browser.setWindowlessFrameRate(value ? Chromium.FPS : 1);
        if (value) browser.repaint();
    }

    boolean live() { return live; }
    boolean painted() { return picker != null ? picker.painted() : page.width > 0; }
    /** The size of what the page shows now, in texels: its layout's pixels times the detail it is painted at. */
    int frameWidth() { return picker == null && page.width > 0 ? page.width : pixelWidth; }
    int frameHeight() { return picker == null && page.height > 0 ? page.height : pixelHeight; }
    boolean popupVisible() { return popupShown && popupBounds != null && popup.width > 0; }
    Identifier pageTexture() { return page.location; }
    Identifier popupTexture() { return popup.location; }

    void close() {
        ScreenShare.closed(this);
        ScreenPicture.closed(this);
        ScreenHearing.closed(this);
        link = null;
        if (veins != null) veins.release();
        veins = null;
        closePage();
    }

    /** Closes the page, its browser or picker, grants and history, keeping what this view shares, watches or hears. */
    void closePage() {
        ScreenInput.closing(this);
        cancelGrant();
        var current = browser;
        var old = departing;
        browser = null;
        departing = null;
        closePicker();
        setAccess(null);
        fileGrant = null;
        grantAttempt = "";
        fileError = "";
        behind.clear();
        ahead.clear();
        pageReady = false;
        generation++;
        opening = null;
        title = "";
        page.release();
        popup.release();
        // Leaving a world drops the uploads still waiting, which would have freed these.
        synchronized (copies) {
            for (int slot = 0; slot < copies.length; slot++) {
                if (copies[slot] != null) MemoryUtil.memFree(copies[slot].pixels);
                copies[slot] = null;
            }
        }
        var failure = new ScreenTools.ScreenError("unavailable", "The screen's page was closed.");
        for (var call : pending) call.completeExceptionally(failure);
        // Native close completes raw DevTools futures synchronously; screen calls must fail first.
        if (old != null) Chromium.close(old);
        if (current != null) Chromium.close(current);
    }

    /** Regenerates the distance mip levels after new frames, once per drawn frame. */
    void prepare() {
        page.updateMipmaps();
        popup.updateMipmaps();
    }

    // Chromium callbacks. They arrive on the render thread on macOS, and on Chromium's own thread elsewhere.
    // Each names its browser, so a closed or replaced browser's late callbacks are ignored.

    @Override public void paint(ScreenBrowser source, boolean isPopup, Rectangle[] dirty, ByteBuffer frame, int width, int height) {
        if (!live || source != browser) return;
        var target = isPopup ? popup : page;
        if (RenderSystem.isOnRenderThread()) {
            target.upload(dirty, frame, width, height);
            if (!isPopup) painted(source, dirty, frame, width, height);
            return;
        }
        // The frame is only valid during this call, so copy what changed before handing it over.
        // While the render thread is busy, newer frames land in the copy still waiting, so copies never pile up.
        int slot = isPopup ? 1 : 0;
        boolean uploading;
        synchronized (copies) {
            var copy = copies[slot];
            uploading = copy != null;
            if (copy == null || copy.source != source || copy.width != width || copy.height != height) {
                if (copy != null) MemoryUtil.memFree(copy.pixels);
                copy = copies[slot] = new Copy(source, MemoryUtil.memAlloc(width * height * 4), width, height, new ArrayList<>());
            }
            var bounds = new Rectangle(0, 0, width, height);
            // A texture that isn't this size yet needs every pixel, and past a few dozen changes the whole frame goes.
            if (target.width != width || target.height != height || copy.dirty.size() + dirty.length > 64) {
                copy.dirty.clear();
                dirty = new Rectangle[] {bounds};
            }
            // Whole rows, as the upload takes them. The copy's other pixels are undefined.
            for (var rect : dirty) {
                var r = rect.intersection(bounds);
                if (r.isEmpty()) continue;
                long start = (long) r.y * width * 4;
                MemoryUtil.memCopy(MemoryUtil.memAddress(frame) + start, MemoryUtil.memAddress(copy.pixels) + start, (long) r.height * width * 4);
                copy.dirty.add(r);
            }
        }
        // A copy already waiting has its upload on the way. Queued only now, so the render thread doesn't wait for the copying.
        if (!uploading) Minecraft.getInstance().execute(() -> uploadCopy(target, slot));
    }

    private record Copy(ScreenBrowser source, ByteBuffer pixels, int width, int height, List<Rectangle> dirty) {}
    /** The page's and popup's frames copied off Chromium's thread and not yet uploaded. */
    private final Copy[] copies = new Copy[2];

    private void uploadCopy(Texture target, int slot) {
        Copy copy;
        synchronized (copies) {
            copy = copies[slot];
            copies[slot] = null;
        }
        if (copy == null) return;
        if (copy.source == browser) {
            var changed = copy.dirty.toArray(Rectangle[]::new);
            target.upload(changed, copy.pixels, copy.width, copy.height);
            if (slot == 0) painted(copy.source, changed, copy.pixels, copy.width, copy.height);
        }
        MemoryUtil.memFree(copy.pixels);
    }

    private void painted(ScreenBrowser source, Rectangle[] dirty, ByteBuffer frame, int width, int height) {
        ScreenShare.paint(this, source, dirty, frame, width, height);
        paintedFrame();
    }

    /** Shows tiles of another player's shared page, in RGBA, on this page's texture. Render thread. */
    void showPicture(int width, int height, java.util.List<ScreenPicture.Tile> tiles) {
        for (var tile : tiles) page.tile(width, height, tile.x(), tile.y(), tile.width(), tile.height(), tile.rgba());
    }

    void dropPicture() { page.release(); }

    @Override public void popup(ScreenBrowser source, boolean shown, Rectangle bounds) {
        onRender(() -> {
            if (source != browser) return;
            popupShown = shown;
            popupBounds = bounds;
        });
    }

    @Override public void cursor(ScreenBrowser source, int type) { if (source == browser) cursor = type; }

    void loading(ScreenBrowser source, boolean value) {
        onRender(() -> {
            if (source != browser || crashed) return;
            loading = value;
            readHistory(source);
            if (value) return;
            playerNavigating = false;
            finishOpening();
        });
    }

    /** Once the requested navigation begins, a redirect may legitimately return to the previous page. */
    void browsing(ScreenBrowser source, String address) {
        onRender(() -> {
            if (source == browser && opening != null && !opening.isDone() && trimSlash(address).equals(trimSlash(url)))
                superseded = "";
        });
    }

    /** Stopping loading alone can mean the renderer died. Require the main frame to finish too. */
    void loadFinished(ScreenBrowser source, String address) {
        onRender(() -> {
            if (source == browser && !crashed) {
                pageReady = true;
                readHistory(source);
                if (waking != null) waking.complete(null);
            }
            if (source != browser || crashed || !openingStarted) return;
            String loaded = trimSlash(address);
            if (!loaded.equals(trimSlash(url)) && loaded.equals(trimSlash(superseded))) return;
            openingFinished = true;
            finishOpening();
        });
    }

    private void finishOpening() {
        if (loading || !openingFinished || opening == null || opening.isDone()) return;
        opening.complete(null);
        opening = null;
    }

    /**
     * The main frame started loading; an open waits for the load that starts after it. A late load of the page it
     * replaced doesn't count. Redirects can change the address, so any other page does.
     */
    void loadStarted(ScreenBrowser source, String address) {
        onRender(() -> {
            if (source != browser) return;
            ScreenInput.closing(this);
            // A new document starts without the old one's drawing.
            drawn = null;
            if (opening == null || opening.isDone()) return;
            String loaded = trimSlash(address);
            if (loaded.equals(trimSlash(url)) || !loaded.equals(trimSlash(superseded))) {
                openingStarted = true;
                openingFinished = false;
            }
        });
    }

    private static String trimSlash(String address) {
        return address == null ? "" : address.endsWith("/") ? address.substring(0, address.length() - 1) : address;
    }

    void title(ScreenBrowser source, String value) {
        onRender(() -> { if (source == browser) title = value == null ? "" : value; });
    }

    /** A main-frame navigation the page started from a user gesture. Only the player's own recent input makes it theirs. */
    void gesture(ScreenBrowser source) {
        onRender(() -> {
            if (source == browser && recentInput()) playerNavigating = true;
        });
    }

    void address(ScreenBrowser source, String address) {
        onRender(() -> {
            if (source != browser) return;
            readHistory(source);
            if (address.equals(url) || Screen.place(address) == Screen.Place.NOWHERE) return;
            url = address;
            // Following a link the player clicked takes the page over; redirects and scripted changes don't.
            ScreenViews.saveUrl(this, address, !source.builtin && (playerNavigating || recentInput()));
            playerNavigating = false;
        });
    }

    /** Same-page navigations skip the gesture check, so a click just before still counts. */
    boolean recentInput() { return playerInput && System.nanoTime() - inputAt < 1_000_000_000L; }

    void crashed(ScreenBrowser source) {
        onRender(() -> {
            if (source != browser || crashed) return;
            crashed = true;
            FilePages.cancel(access);
            generation++;
            loading = editable = popupShown = playerNavigating = false;
            popupBounds = null;
            cursor = 0;
            ScreenInput.forget(this);
            opening = null;
            var failure = new ScreenTools.ScreenError("unavailable",
                "The page crashed. The outcome is unknown; check the page before repeating any action.");
            for (var call : pending) call.completeExceptionally(failure);
        });
    }

    void editing(ScreenBrowser source, boolean value) {
        onRender(() -> {
            if (source != browser || crashed) return;
            editable = value;
            ScreenInput.editingChanged(this, value);
        });
    }

    /**
     * Runs on the render thread as a task of its own, never inline. Chromium's callbacks arrive on the render thread
     * on macOS, and closing or replacing a browser inside one of them aborts the whole game.
     */
    private static void onRender(Runnable task) {
        Minecraft.getInstance().schedule(task);
    }

    /** A texture filled straight from Chromium's BGRA frames, a dirty rectangle at a time. */
    //? if >=26.4 {
    static final class Texture implements TextureHandle {
    //?} else
    //static final class Texture extends AbstractTexture {
        final Identifier location;
        /** Set on the render thread, and read on Chromium's to tell whether the next upload needs every pixel. */
        volatile int width, height;
        private boolean registered, mipmapsStale;
        //? if >=26.3 {
        /** Draws Chromium's BGRA bytes, held in an RGBA texture, with red and blue back in place. */
        static final RenderPipeline SWAP_RED_BLUE = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath("too_many_agents", "pipeline/swap_red_blue"))
            //? if >=26.4 {
            .withVertexShader("core/screentriangle")
            //?} else
            //.withVertexShader("core/screenquad")
            .withFragmentShader(Identifier.fromNamespaceAndPath("too_many_agents", "core/swap_red_blue"))
            .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .build();
        /** Each mip level on its own, to draw one from the level above. */
        private GpuTextureView[] levels = new GpuTextureView[0];
        /** Chromium's frames as they come, as 26.3 has no BGRA format: the GPU swaps them into the top level. */
        private GpuTexture bgra;
        private GpuTextureView bgraView;
        //?}
        //? if >=26.4 {
        private GpuTexture texture;
        private GpuTextureView textureView;
        /** The smaller levels of bgra, where mip levels are drawn before they are copied in. */
        private GpuTextureView[] bgraLevels = new GpuTextureView[0];
        /** Whether bgra's full-size level holds a frame. */
        private boolean framed;

        @Override public GpuTextureView textureView() { return textureView; }

        GpuTexture getTexture() { return texture; }

        /** As 26.3's textures sample by default; the page's render type brings its own. */
        @Override public GpuSampler sampler() {
            return RenderSystem.getSamplerCache().getSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.NEAREST, FilterMode.LINEAR, false);
        }
        //?}

        Texture(String kind) {
            location = Identifier.fromNamespaceAndPath("too_many_agents", "screen/" + kind + "/" + nextId++);
        }

        //? if <26.3
        //@Override public void load(ResourceManager manager) {}

        void upload(Rectangle[] dirty, ByteBuffer frame, int frameWidth, int frameHeight) {
            //? if >=26.3 {
            var device = RenderSystem.getDevice();
            fit(frameWidth, frameHeight);
            //? if >=26.4 {
            bgra();
            if (!framed) {
                framed = true;
                dirty = new Rectangle[] {new Rectangle(0, 0, frameWidth, frameHeight)};
            }
            //?} else {
            /*if (bgra == null) {
                bgra = device.createTexture(() -> location + " bgra", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, frameWidth, frameHeight, 1, 1);
                bgraView = device.createTextureView(bgra);
                dirty = new Rectangle[] {new Rectangle(0, 0, frameWidth, frameHeight)};
            }
            *///?}
            var frameBounds = new Rectangle(0, 0, frameWidth, frameHeight);
            var encoder = device.createCommandEncoder();
            // Each changed rectangle's whole rows, as they lie in the frame.
            for (var rect : dirty) {
                var r = rect.intersection(frameBounds);
                if (!r.isEmpty()) encoder.writeToTexture(bgra, frame.slice(r.y * frameWidth * 4, r.height * frameWidth * 4), 0, 0, 0, r.y, frameWidth, r.height);
            }
            // Then into the top level with red and blue swapped, inside the changed rectangles only.
            //? if >=26.4 {
            try (var pass = encoder.createRenderPass(() -> location + " bgra", RenderPassLayouts.COLOR_ONLY, levels[0], Optional.empty())) {
                RenderSystem.bindDefaultUniforms(pass);
                pass.setPipeline(RenderSystem.getCompiledPipeline(SWAP_RED_BLUE, pass.activeSubpass()));
            //?} else {
            /*try (var pass = encoder.createRenderPass(() -> location + " bgra", levels[0], Optional.empty())) {
                RenderSystem.bindDefaultUniforms(pass);
                pass.setPipeline(RenderSystem.getCompiledPipeline(SWAP_RED_BLUE));
            *///?}
                pass.setUniform("InSampler", bgraView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                for (var rect : dirty) {
                    var r = rect.intersection(frameBounds);
                    if (r.isEmpty()) continue;
                    pass.enableScissor(r.x, r.y, r.width, r.height);
                    pass.draw(3, 1, 0, 0);
                }
            }
            //?} else {
            /*if (!registered) {
                Minecraft.getInstance().getTextureManager().register(location, this);
                registered = true;
            }
            GlStateManager._bindTexture(getId());
            if (frameWidth != width || frameHeight != height) {
                GlStateManager._texImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, frameWidth, frameHeight, 0, GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, (IntBuffer) null);
                setFilter(true, true);
                width = frameWidth;
                height = frameHeight;
                dirty = new Rectangle[] {new Rectangle(0, 0, frameWidth, frameHeight)};
            }
            GlStateManager._pixelStore(GL11.GL_UNPACK_ROW_LENGTH, frameWidth);
            for (var rect : dirty) {
                var r = rect.intersection(new Rectangle(0, 0, frameWidth, frameHeight));
                if (r.isEmpty()) continue;
                GlStateManager._pixelStore(GL11.GL_UNPACK_SKIP_PIXELS, r.x);
                GlStateManager._pixelStore(GL11.GL_UNPACK_SKIP_ROWS, r.y);
                GlStateManager._texSubImage2D(GL11.GL_TEXTURE_2D, 0, r.x, r.y, r.width, r.height, GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, MemoryUtil.memAddress(frame));
            }
            GlStateManager._pixelStore(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GlStateManager._pixelStore(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            GlStateManager._pixelStore(GL11.GL_UNPACK_SKIP_ROWS, 0);
            *///?}
            mipmapsStale = true;
        }

        /** A tile of a page this size, in RGBA. */
        void tile(int frameWidth, int frameHeight, int x, int y, int tileWidth, int tileHeight, ByteBuffer rgba) {
            //? if >=26.3 {
            fit(frameWidth, frameHeight);
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(texture, rgba, 0, 0, x, y, tileWidth, tileHeight);
            //?} else {
            /*if (!registered) {
                Minecraft.getInstance().getTextureManager().register(location, this);
                registered = true;
            }
            GlStateManager._bindTexture(getId());
            if (frameWidth != width || frameHeight != height) {
                GlStateManager._texImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, frameWidth, frameHeight, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (IntBuffer) null);
                setFilter(true, true);
                width = frameWidth;
                height = frameHeight;
            }
            GlStateManager._pixelStore(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GlStateManager._pixelStore(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            GlStateManager._pixelStore(GL11.GL_UNPACK_SKIP_ROWS, 0);
            GlStateManager._texSubImage2D(GL11.GL_TEXTURE_2D, 0, x, y, tileWidth, tileHeight, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, MemoryUtil.memAddress(rgba));
            *///?}
            mipmapsStale = true;
        }

        //? if >=26.3 {
        /** Registers the texture, and makes it this size with a full chain of mip levels. True when it was remade. */
        boolean fit(int frameWidth, int frameHeight) {
            if (!registered) {
                //? if >=26.4 {
                Minecraft.getInstance().getTextureManager().registerProvider(location, new ExternalTextureProvider(this, (id, directory) -> {}));
                //?} else
                //Minecraft.getInstance().getTextureManager().register(location, this);
                registered = true;
            }
            if (frameWidth == width && frameHeight == height) return false;
            releaseTextures();
            var device = RenderSystem.getDevice();
            // Down to where the shorter side is one texel: the backend halves each side without stopping at one.
            int mips = 32 - Integer.numberOfLeadingZeros(Math.min(frameWidth, frameHeight));
            texture = device.createTexture(location::toString,
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                GpuFormat.RGBA8_UNORM, frameWidth, frameHeight, 1, mips);
            textureView = device.createTextureView(texture);
            levels = new GpuTextureView[mips];
            for (int level = 0; level < mips; level++) levels[level] = device.createTextureView(texture, level, 1);
            width = frameWidth;
            height = frameHeight;
            return true;
        }

        //? if >=26.4 {
        /**
         * Makes bgra this texture's size. Since 26.4 a pass can't sample the texture it draws into, even another level of
         * it, so off OpenGL its smaller levels are where mip levels are drawn before they are copied in, and a texture
         * filled another way has one for those alone.
         */
        private void bgra() {
            if (bgra != null) return;
            var device = RenderSystem.getDevice();
            int mips = texture instanceof FrameBufferAttachment ? 1 : levels.length;
            bgra = device.createTexture(() -> location + " bgra",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                GpuFormat.RGBA8_UNORM, width, height, 1, mips);
            bgraView = device.createTextureView(bgra, 0, 1);
            bgraLevels = new GpuTextureView[mips];
            for (int level = 1; level < mips; level++) bgraLevels[level] = device.createTextureView(bgra, level, 1);
        }
        //?}

        /** The full-size level, for drawing into. */
        GpuTextureView top() { return levels[0]; }

        /** After drawing into the full-size level. */
        void drawn() { mipmapsStale = true; }

        //? if <26.4
        //@Override
        protected void releaseTextures() {
            for (var level : levels) level.close();
            levels = new GpuTextureView[0];
            //? if >=26.4 {
            for (var level : bgraLevels) if (level != null) level.close();
            bgraLevels = new GpuTextureView[0];
            framed = false;
            //?}
            if (bgra != null) {
                bgraView.close();
                bgra.close();
            }
            bgra = null;
            bgraView = null;
            //? if >=26.4 {
            if (texture != null) {
                textureView.close();
                texture.close();
            }
            texture = null;
            textureView = null;
            //?} else
            //super.releaseTextures();
        }
        //?}

        /** Reads the frame back from the GPU, top row first as uploaded; on 26.3 it completes on the render thread a frame or so later. Render thread only. */
        CompletableFuture<NativeImage> read() {
            //? if >=26.3 {
            var result = new CompletableFuture<NativeImage>();
            int w = width, h = height;
            var device = RenderSystem.getDevice();
            var buffer = device.createBuffer(() -> location + " read", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, (long) w * h * 4);
            //? if >=26.4 {
            device.createCommandEncoder().copyTextureToBuffer(texture, buffer, 0, 0);
            RenderSystem.queueFencedTask(() -> {
            //?} else
            //device.createCommandEncoder().copyTextureToBuffer(texture, buffer, 0, () -> {
                try (buffer; var read = buffer.map(true, false)) {
                    var image = new NativeImage(w, h, false);
                    MemoryUtil.memCopy(MemoryUtil.memAddress(read.data()), image.getPointer(), (long) w * h * 4);
                    result.complete(image);
                } catch (RuntimeException e) {
                    result.completeExceptionally(e);
                }
            //? if >=26.4 {
            });
            //?} else
            //}, 0);
            return result;
            //?} else {
            /*var image = new NativeImage(width, height, false);
            GlStateManager._bindTexture(getId());
            image.downloadTexture(0, false);
            return CompletableFuture.completedFuture(image);
            *///?}
        }

        void updateMipmaps() {
            if (!mipmapsStale) return;
            //? if >=26.3 {
            if (texture instanceof FrameBufferAttachment gl) {
                // OpenGL's views are only a level range set on the texture itself, so a pass would draw into a level
                // outside the range it samples, an incomplete framebuffer to strict drivers such as AMD's. The driver makes them.
                //? if >=26.4 {
                // The backend's record of the binding is out of reach, so the binding is put back after.
                int bound = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, gl.glId());
                // The range is left as the last view sampled set it.
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, levels.length - 1);
                GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, bound);
                //?} else {
                /*GlStateManager._bindTexture(gl.glId());
                // The range is left as the last view sampled set it.
                GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
                GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, levels.length - 1);
                GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
                *///?}
            } else {
                // Each level is drawn from the one above, filtered linearly: the average of four texels, as OpenGL generates them.
                var device = RenderSystem.getDevice();
                var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
                //? if >=26.4 {
                // Into the same level of bgra, then copied in. OpenGL's copy is only of full-size levels.
                bgra();
                var encoder = device.createCommandEncoder();
                for (int level = 1; level < levels.length; level++) {
                    try (var pass = encoder.createRenderPass(() -> location + " mipmap", RenderPassLayouts.COLOR_ONLY, bgraLevels[level], Optional.empty())) {
                        RenderSystem.bindDefaultUniforms(pass);
                        pass.setPipeline(RenderSystem.getCompiledPipeline(RenderPipelines.TRACY_BLIT, pass.activeSubpass()));
                        pass.setUniform("InSampler", levels[level - 1], sampler);
                        pass.draw(3, 1, 0, 0);
                    }
                    encoder.copyTextureToTexture(bgra, texture, level, 0, 0, 0, 0, texture.getWidth(level), texture.getHeight(level));
                }
                //?} else {
                /*for (int level = 1; level < levels.length; level++)
                    try (var pass = device.createCommandEncoder().createRenderPass(() -> location + " mipmap", levels[level], Optional.empty())) {
                        RenderSystem.bindDefaultUniforms(pass);
                        pass.setPipeline(RenderSystem.getCompiledPipeline(RenderPipelines.TRACY_BLIT));
                        pass.setUniform("InSampler", levels[level - 1], sampler);
                        pass.draw(3, 1, 0, 0);
                    }
                *///?}
            }
            //?} else {
            /*GlStateManager._bindTexture(getId());
            GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
            *///?}
            mipmapsStale = false;
        }

        void release() {
            if (registered) Minecraft.getInstance().getTextureManager().release(location);
            // Before 26.4 the texture manager closes it.
            //? if >=26.4
            releaseTextures();
            registered = mipmapsStale = false;
            width = height = 0;
        }
    }
}
