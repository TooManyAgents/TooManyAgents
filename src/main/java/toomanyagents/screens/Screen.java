package toomanyagents.screens;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * A live screen record. URLs and their opening thread are local to the computer of the screen's owner; saved world
 * records contain only identity and name. An empty URL means the screen is idle and has no browser.
 * <p>
 * revision counts changes to the URL, so a view follows each once and never an older one. editor is the view
 * whose edit made the latest, as its own token and count, or blank when the server made it.
 */
public record Screen(String id, String name, String url, String openedBy, long revision, String editor) {
    static final Screen BLANK = new Screen("", "", "", "");

    Screen(String id, String name, String url, String openedBy) { this(id, name, url, openedBy, 0, ""); }

    /** This record as the next change to its URL, made by editor. */
    Screen revised(long revision, String editor) { return new Screen(id, name, url, openedBy, revision, editor); }

    /** The view that made an edit, or blank for the server. */
    static String editorView(String editor) { int at = editor.lastIndexOf(':'); return at < 0 ? "" : editor.substring(0, at); }

    /** An editor's count of its view's URL edits, or 0 for the server. */
    static long editorCount(String editor) { int at = editor.lastIndexOf(':'); return at < 0 ? 0 : Long.parseLong(editor.substring(at + 1)); }

    /**
     * This record after an edit by editor (a view's, or blank for the server's own), or null when that view already made
     * a later one: a view's edits can arrive out of order, and an older one never undoes a newer one. viewEdits holds
     * each view's latest count. editor is kept only if the URL changes.
     */
    Screen edited(String editor, java.util.function.UnaryOperator<Screen> change, java.util.Map<String, Long> viewEdits) {
        if (!editor.isEmpty()) {
            String view = editorView(editor);
            long count = editorCount(editor);
            if (count <= viewEdits.getOrDefault(view, 0L)) return null;
            viewEdits.put(view, count);
        }
        var record = change.apply(this);
        return record.url().equals(url) ? record.revised(revision, this.editor) : record.revised(revision + 1, editor);
    }

    static final Codec<Screen> CODEC = toomanyagents.TooManyAgents.tolerant(RecordCodecBuilder.create(instance -> instance.group(
        Codec.STRING.optionalFieldOf("id", "").forGetter(Screen::id),
        Codec.STRING.optionalFieldOf("name", "").forGetter(Screen::name)
    ).apply(instance, (id, name) -> new Screen(id, name, "", ""))));

    /**
     * Where a page may load: in a web browser, in a built-in one, in either (about:), or nowhere. Nowhere covers file:
     * and every scheme not listed, such as chrome: and devtools:.
     */
    enum Place { WEB, BUILTIN, EITHER, NOWHERE }

    static Place place(String url) { return place(url, 2); }

    /** A wrapping scheme holds another address; past depth wraps, the address goes nowhere. */
    private static Place place(String url, int depth) {
        int colon = url == null ? -1 : url.indexOf(':');
        if (colon < 0) return Place.NOWHERE;
        String rest = url.substring(colon + 1);
        return switch (url.substring(0, colon).toLowerCase(java.util.Locale.ROOT)) {
            case "http", "https", "ws", "wss", "data" -> Place.WEB;
            case Builtin.SCHEME -> Place.BUILTIN;
            case "about" -> Place.EITHER;
            // These carry the origin they belong to.
            case "blob", "filesystem" -> depth > 0 ? place(rest, depth - 1) : Place.NOWHERE;
            case "view-source" -> depth > 0 && place(rest, depth - 1) == Place.WEB ? Place.WEB : Place.NOWHERE;
            default -> Place.NOWHERE;
        };
    }

    /** Whether the address is one of the mod's own pages. */
    static boolean builtin(String url) { return place(url) == Place.BUILTIN; }
}
