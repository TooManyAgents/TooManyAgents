package toomanyagents;

import com.ibm.icu.text.BreakIterator;
import com.ibm.icu.text.FilteredBreakIteratorBuilder;
import com.ibm.icu.util.ULocale;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.*;
// Not this package's own Link.
import org.commonmark.node.Link;
import org.commonmark.parser.Parser;

/**
 * What an agent says aloud from a message: whole sentences from its opening, and the question it ends on.
 * Only top-level paragraphs speak; lists, tables, code and quotes are for reading.
 */
public final class Speech {
    // Characters: the opening grows to LEAD in whole sentences, and keeps going past THIN; the whole line stays within LONGEST.
    private static final int LEAD = 160, THIN = 40, LONGEST = 200, CODE = 40;
    // Stands in for code too long to say; its sentence is left out.
    private static final char UNSAYABLE = '\uFFFC';
    private static final Parser PARSER = Parser.builder().extensions(List.of(TablesExtension.create(), AutolinkExtension.create(), TaskListItemsExtension.create())).build();

    // Recent messages, since their lines are asked for every tick.
    private static final Map<String, Line> LINES = new LinkedHashMap<>(16, 0.75F, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Line> eldest) { return size() > 64; }
    };

    /** A line to say, and whether its message has more to read in chat. */
    public record Line(String text, boolean more) {}

    private Speech() {}

    /** The one line both bubbles, chat and voice use for an agent's approval, question, working message or reply. */
    public static synchronized Line said(String kind, String markdown) {
        // An approval's summary is plain text: commands and paths, not Markdown.
        if (kind.equals("approval")) {
            String text = markdown.strip().replaceAll("\\s+", " ");
            return text.isEmpty() ? new Line("Needs your approval", false) : new Line(shorten(text, LONGEST, true), text.length() > LONGEST);
        }
        var line = LINES.computeIfAbsent(markdown, Speech::line);
        String text = line.text();
        return new Line(switch (kind) {
            case "question" -> text.isEmpty() ? "Has a question" : text;
            case "reply" -> text.isEmpty() ? "Replied" : text;
            default -> text;
        }, line.more());
    }

    private static Line line(String markdown) {
        var document = PARSER.parse(markdown);
        String text = text(document);
        return new Line(text, more(document, text));
    }

    /** Anything left unsaid: code, images, or more words than the line has. */
    private static boolean more(Node document, String line) {
        var unsaid = new boolean[1];
        document.accept(new AbstractVisitor() {
            @Override public void visit(FencedCodeBlock node) { unsaid[0] = true; }
            @Override public void visit(IndentedCodeBlock node) { unsaid[0] = true; }
            @Override public void visit(HtmlBlock node) { unsaid[0] = true; }
            @Override public void visit(Image node) { unsaid[0] = true; }
            @Override public void visit(Code node) { if (!sayable(node.getLiteral())) unsaid[0] = true; }
        });
        return unsaid[0] || letters(inline(document)) > letters(line);
    }

    private static long letters(String text) {
        return text.codePoints().filter(Character::isLetterOrDigit).count();
    }

    private static String text(Node document) {
        var paragraphs = paragraphs(document);
        if (paragraphs.isEmpty()) return "";
        var last = paragraphs.getLast();
        int asked = last.size() - 1;
        while (asked >= 0 && (last.get(asked) == null || !last.get(asked).endsWith("?"))) asked--;
        String question = asked < 0 ? null : last.remove(asked);
        if (question == null) return opening(paragraphs, false);
        // The question is what the player acts on, so it keeps its room; the opening gets the rest, cut only at a clause.
        question = shorten(question, LONGEST, true);
        String opening = shorten(opening(paragraphs, true), LONGEST - question.length() - 1, false);
        return opening.isEmpty() ? question : opening + " " + question;
    }

    /** Whole sentences from the start, or only the first one. */
    private static String opening(List<List<String>> paragraphs, boolean first) {
        String said = "";
        opening:
        for (var paragraph : paragraphs) {
            for (String sentence : paragraph) {
                // Skip code-heavy sentences until something is said; after that, they and unpunctuated labels end the paragraph.
                if (sentence == null || !said.isEmpty() && !sentence.matches(".*[.!?:…。！？][\"'”’)\\]]*")) {
                    if (said.isEmpty()) continue;
                    break;
                }
                boolean leadIn = sentence.endsWith(":");
                // A lead-in introduces what follows; in the opening paragraph it still says what the message is about.
                if (leadIn && paragraph != paragraphs.getFirst()) break;
                if (leadIn) sentence = sentence.substring(0, sentence.length() - 1) + ".";
                if (said.isEmpty()) said = shorten(sentence, LONGEST, true);
                else if (said.length() + 1 + sentence.length() <= LEAD) said += (said.matches(".*[。！？]") ? "" : " ") + sentence;
                else break opening;
                if (first) break opening;
                if (leadIn) break;
            }
            if (said.length() >= THIN) break;
        }
        return said;
    }

    /** Each prose paragraph as sentences, null where a sentence can't be said. Falls back to the first list item. */
    private static List<List<String>> paragraphs(Node document) {
        var paragraphs = new ArrayList<List<String>>();
        for (Node block = document.getFirstChild(); block != null; block = block.getNext())
            if (block instanceof Paragraph paragraph && !label(paragraph)) add(paragraphs, paragraph);
        if (paragraphs.isEmpty())
            for (Node block = document.getFirstChild(); block != null && paragraphs.isEmpty(); block = block.getNext())
                if (block instanceof ListBlock list && list.getFirstChild() != null)
                    for (Node part = list.getFirstChild().getFirstChild(); part != null; part = part.getNext())
                        if (part instanceof Paragraph item) { add(paragraphs, item); break; }
        return paragraphs;
    }

    private static void add(List<List<String>> paragraphs, Paragraph paragraph) {
        String text = inline(paragraph);
        // Raw JSON is data, not prose.
        if (text.startsWith("{") || text.startsWith("[")) return;
        var sentences = sentences(text);
        if (sentences.stream().anyMatch(sentence -> sentence != null)) paragraphs.add(sentences);
    }

    /** A bold line on its own, like "**Changes**" or "**What changed:**", labels what follows. */
    private static boolean label(Paragraph paragraph) {
        return paragraph.getFirstChild() instanceof StrongEmphasis && paragraph.getFirstChild().getNext() == null
            && !inline(paragraph).matches(".*[.!?]$");
    }

    private static String inline(Node block) {
        var text = new StringBuilder();
        block.accept(new AbstractVisitor() {
            @Override public void visit(Text node) { text.append(node.getLiteral()); }
            @Override public void visit(Code node) { text.append(sayable(node.getLiteral()) ? node.getLiteral() : String.valueOf(UNSAYABLE)); }
            @Override public void visit(SoftLineBreak node) { text.append(' '); }
            @Override public void visit(HardLineBreak node) { text.append('\n'); }
            @Override public void visit(Image node) {}
            @Override public void visit(HtmlInline node) {}
            @Override public void visit(Link node) {
                // A bare URL is said as its host.
                if (node.getFirstChild() instanceof Text only && only.getNext() == null && only.getLiteral().equals(node.getDestination())) text.append(host(node.getDestination()));
                else visitChildren(node);
            }
        });
        return text.toString().replaceAll("@thread:[\\w-]+", "another thread").replaceAll("§.", "").replaceAll("[\\p{Cntrl}&&[^\n]]+", " ").strip();
    }

    /** Names, paths and short commands read fine; ids, hashes and data don't. */
    private static boolean sayable(String code) {
        return code.length() <= CODE && !code.matches(".*[0-9a-fA-F-]{16,}.*") && !code.startsWith("{") && !code.startsWith("[");
    }

    private static String host(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? String.valueOf(UNSAYABLE) : host.replaceFirst("^www\\.", "");
        } catch (IllegalArgumentException e) {
            return String.valueOf(UNSAYABLE);
        }
    }

    private static List<String> sentences(String text) {
        var breaks = FilteredBreakIteratorBuilder.getInstance(ULocale.ENGLISH).wrapIteratorWithFilter(BreakIterator.getSentenceInstance(ULocale.ENGLISH));
        breaks.setText(text);
        var sentences = new ArrayList<String>();
        for (int start = breaks.first(), end = breaks.next(); end != BreakIterator.DONE; start = end, end = breaks.next()) {
            String sentence = text.substring(start, end).replaceAll("\\s+", " ").strip();
            if (sentence.codePoints().noneMatch(Character::isLetterOrDigit)) continue;
            sentences.add(sentence.indexOf(UNSAYABLE) < 0 ? sentence : null);
        }
        return sentences;
    }

    /** Text cut to fit at a clause break, or else a word break when allowed; empty when it can't be. */
    private static String shorten(String text, int room, boolean words) {
        if (text.length() <= room) return text;
        if (room < 2) return "";
        String head = text.substring(0, room - 1);
        int at = -1;
        for (String mark : List.of(", ", "; ", ": ", " - ", " – ", " — ", " (")) at = Math.max(at, head.lastIndexOf(mark));
        if (at < room / 4) at = words ? head.lastIndexOf(' ') : -1;
        if (at <= 0) return words ? head + "…" : "";
        return head.substring(0, at).replaceAll("[\\s,;:(–—-]+$", "") + "…";
    }
}
