package toomanyagents.screens;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * A live screen record. URLs and their opening thread are local to this computer; saved world records contain
 * only identity and name. An empty URL means the screen is idle and has no browser.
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

    static final Codec<Screen> CODEC = toomanyagents.TooManyAgents.tolerant(RecordCodecBuilder.create(instance -> instance.group(
        Codec.STRING.optionalFieldOf("id", "").forGetter(Screen::id),
        Codec.STRING.optionalFieldOf("name", "").forGetter(Screen::name)
    ).apply(instance, (id, name) -> new Screen(id, name, "", ""))));
}
