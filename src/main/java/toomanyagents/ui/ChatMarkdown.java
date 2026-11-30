package toomanyagents.ui;

import java.util.ArrayList;
import java.util.List;
//? if >=1.21.6
import java.util.Optional;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
//? if >=1.21.6 {
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
//?}
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
//? if >=1.21.9
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.*;
import org.commonmark.ext.task.list.items.TaskListItemMarker;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;

/** CommonMark supplies syntax; Minecraft supplies glyphs, measurements and interaction. */
final class ChatMarkdown {
    static final int LINE_HEIGHT = 12;
    private static final int QUOTE_BAR = 0xFF5C5C5C;
    //? if >=1.21.9 {
    private static final Style CODE = Style.EMPTY.withFont(new FontDescription.Resource(Identifier.fromNamespaceAndPath("too_many_agents", "code"))).withColor(0xEEEEEE);
    //?} else
    /*private static final Style CODE = Style.EMPTY.withFont(Identifier.fromNamespaceAndPath("too_many_agents", "code")).withColor(0xEEEEEE);*/
    //? if >=1.21.6
    private static final Identifier LINK = Identifier.fromNamespaceAndPath("too_many_agents", "link");
    private static final Parser PARSER = Parser.builder().extensions(List.of(
        TablesExtension.create(), StrikethroughExtension.create(), TaskListItemsExtension.create(), AutolinkExtension.create())).build();

    record Run(int x, FormattedCharSequence text) {}
    /**
     * Bars are the x of each enclosing quote's bar, relative to the row like its runs. A heading draws larger, in its
     * own font, with the rows before it left empty to make room. A rule is a divider drawn across the row.
     */
    record Row(List<Run> runs, int inset, String copyText, Panel panel, List<Integer> bars, Font font, float scale, boolean rule) {
        Row(List<Run> runs, int inset, String copyText, Panel panel) { this(runs, inset, copyText, panel, List.of(), null, 1, false); }

        Row withBars(List<Integer> bars) { return new Row(runs, inset, copyText, panel, bars, font, scale, rule); }

        private Font font(Font chat) { return font == null ? chat : font; }

        FormattedCharSequence text() {
            var sequences = new ArrayList<FormattedCharSequence>();
            for (var run : runs) {
                if (!sequences.isEmpty()) sequences.add(Component.literal("\t").getVisualOrderText());
                sequences.add(run.text());
            }
            return FormattedCharSequence.composite(sequences);
        }

        int widthAt(Font chat, int character) {
            var font = font(chat);
            int used = 0;
            for (var run : runs) {
                int length = plain(run.text()).length();
                if (character <= used + length) return Math.round((run.x() + prefixWidth(font, run.text(), character - used)) * scale);
                used += length + 1;
            }
            var last = runs.getLast();
            return Math.round((last.x() + font.width(last.text())) * scale);
        }

        Style styleAt(Font chat, int x) {
            var font = font(chat);
            x = (int) (x / scale);
            for (var run : runs) if (x >= run.x() && x < run.x() + font.width(run.text()))
                return styleAtWidth(font, run.text(), x - run.x());
            return null;
        }

        /** Each bar spans the whole row, so a quote's rows draw one unbroken line. A rule matches them, lying down. */
        void drawBars(GuiGraphicsExtractor graphics, int x, int y, int width) {
            for (int bar : bars) graphics.fill(x + bar, y - 2, x + bar + 2, y + LINE_HEIGHT - 2, QUOTE_BAR);
            if (rule) graphics.fill(x, y + 3, x + width, y + 5, QUOTE_BAR);
        }

        void draw(GuiGraphicsExtractor graphics, Font chat, int x, int y, int color) {
            var font = font(chat);
            graphics.pose().pushMatrix();
            Draw.translate(graphics, x, y);
            Draw.scale(graphics, scale);
            for (var run : runs) graphics.text(font, run.text(), run.x(), 0, color, ChatFont.shadow(font));
            graphics.pose().popMatrix();
        }
    }

    static final class Panel {
        final int first, inset, width;
        final String source;
        /** A visualization card: "fence" when source is the page itself, "file" for workspace:FILE or thread-storage:FILE. */
        String visual = "";
        final List<Integer> columns = new ArrayList<>();
        final List<Integer> borders = new ArrayList<>();
        int headerEnd;
        boolean table() { return !columns.isEmpty(); }
        int end, contentWidth, scroll;
        Panel(int first, int inset, int width, String source) {
            this.first = first; this.inset = inset; this.width = width; this.source = source;
        }
        int maxScroll() { return Math.max(0, contentWidth - width + 12); }
    }

    record Media(int first, int end, int inset, int width, int height, String kind, String source, String alt, Panel panel) {}
    record Layout(List<Row> rows, List<Panel> panels, List<Media> media) {}
    private final Font font;
    private final int width, pixels;
    private final ChatImages images;
    private final int maxImageHeight;
    private final List<Row> rows = new ArrayList<>();
    private final List<Panel> panels = new ArrayList<>();
    private final List<Media> media = new ArrayList<>();

    private ChatMarkdown(Font font, int pixels, int width, ChatImages images, int maxImageHeight) {
        this.font = font; this.pixels = pixels; this.width = Math.max(40, width);
        this.images = images; this.maxImageHeight = maxImageHeight;
    }

    /** Pixels is how many screen pixels the chat draws per unit, which headings grow from. */
    static Layout layout(Font font, int pixels, String source, int width, ChatImages images, int maxImageHeight) {
        var layout = new ChatMarkdown(font, pixels, width, images, maxImageHeight);
        layout.blocks(PARSER.parse(endQuotes(source)), 0, 0);
        // Messages provide their own bottom padding; keep gaps only between blocks.
        if (!layout.rows.isEmpty() && layout.rows.getLast().panel() == null
            && plain(layout.rows.getLast().text()).isEmpty()
            && (layout.media.isEmpty() || layout.media.getLast().end() < layout.rows.size()))
            layout.rows.removeLast();
        return new Layout(layout.rows, layout.panels, layout.media);
    }

    /**
     * Ends a quote at the first line without a marker, as BB does, rather than continuing it lazily as CommonMark
     * would: "> quoted" then "reply" becomes a quote followed by a reply.
     */
    private static String endQuotes(String source) {
        var result = new StringBuilder();
        String fence = null;
        boolean quoted = false;
        for (String line : source.split("\n", -1)) {
            var opening = FENCE.matcher(line);
            if (fence != null) { if (line.strip().startsWith(fence)) fence = null; }
            else if (opening.lookingAt()) fence = opening.group(1);
            boolean marked = fence == null && QUOTED.matcher(line).lookingAt();
            if (quoted && !marked && !line.isBlank()) result.append('\n');
            quoted = marked;
            result.append(line).append('\n');
        }
        return result.substring(0, result.length() - 1);
    }

    private static final java.util.regex.Pattern FENCE = java.util.regex.Pattern.compile(" {0,3}(`{3,}|~{3,})");
    private static final java.util.regex.Pattern QUOTED = java.util.regex.Pattern.compile(" {0,3}>");

    private void blocks(Node parent, int inset, int depth) {
        // Keep adversarial nesting from exhausting the client stack: anything deeper isn't drawn.
        if (depth > 32) return;
        for (Node node = parent.getFirstChild(); node != null; node = node.getNext()) block(node, inset, depth);
    }

    private void block(Node node, int inset, int depth) {
        var directive = node instanceof Paragraph ? DIRECTIVE.matcher(text(node).strip()) : null;
        if (directive != null && directive.matches()) {
            var attributes = new java.util.HashMap<String, String>();
            var attribute = ATTRIBUTE.matcher(directive.group(1));
            while (attribute.find()) attributes.put(attribute.group(1), attribute.group(2));
            String file = attributes.getOrDefault("file", "").strip();
            if (file.matches("(?i).+\\.html?")) {
                visual("file", attributes.getOrDefault("source", "workspace") + ":" + file, file, inset);
                return;
            }
        }
        if (node instanceof Paragraph) {
            paragraph(inlines(node, Style.EMPTY, 0), inset);
            images(node, inset, 0);
            if (!(node.getParent() instanceof ListItem item && item.getParent() instanceof ListBlock list && list.isTight())) gap();
        } else if (node instanceof Heading heading) {
            gap();
            heading(heading, inset);
            gap();
        } else if (node instanceof FencedCodeBlock code && code.getInfo().strip().equalsIgnoreCase("inline-vis")) {
            if (code.getClosingFenceLength() == null) {
                paragraph(Component.literal("Writing visualization…").withStyle(s -> s.withColor(0x9A9A9A)), inset);
                gap();
            } else if (!code.getLiteral().isBlank()) {
                var title = TITLE.matcher(code.getLiteral());
                visual("fence", code.getLiteral(), title.find() ? title.group(1).strip() : "", inset);
            } else code(code.getLiteral(), inset);
        } else if (node instanceof FencedCodeBlock code) {
            boolean diagram = code.getInfo().strip().equalsIgnoreCase("mermaid") && code.getClosingFenceLength() != null;
            if (diagram && images.rendered("mermaid", code.getLiteral())) {
                // The panel hugs the diagram, keeping room for Copy, and scrolls when the diagram is wider than the chat.
                int available = Math.max(40, width - inset);
                int fitted = Math.clamp(images.size("mermaid", code.getLiteral(), available, maxImageHeight).width(), Math.min(140, available), available);
                var panel = new Panel(rows.size(), inset, fitted, code.getLiteral());
                panels.add(panel);
                rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), inset, "", panel));
                media("mermaid", code.getLiteral(), "Mermaid diagram", inset, panel);
                panel.end = rows.size();
                rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), 0, "", null)); // media rows have no text for gap() to see
            } else {
                code(code.getLiteral(), inset);
                if (diagram) media("mermaid", code.getLiteral(), "Mermaid diagram", inset, null);
            }
        } else if (node instanceof IndentedCodeBlock code) {
            code(code.getLiteral(), inset);
        } else if (node instanceof BulletList || node instanceof OrderedList) {
            int ordinal = node instanceof OrderedList ordered ? ordered.getMarkerStartNumber() : 0;
            for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
                int first = rows.size();
                blocks(child, Math.min(inset + 16, width / 2), depth + 1);
                String marker = node instanceof OrderedList ? ordinal++ + "." : "-";
                for (Node part = child.getFirstChild(); part != null; part = part.getNext())
                    if (part instanceof TaskListItemMarker task) marker = task.isChecked() ? "☑" : "☐";
                if (first < rows.size()) {
                    Row row = rows.get(first);
                    var runs = new ArrayList<Run>();
                    runs.add(new Run(-16, Component.literal(marker).getVisualOrderText()));
                    runs.addAll(row.runs());
                    rows.set(first, new Row(runs, row.inset(), marker + "\t" + row.copyText(), row.panel(), row.bars(), row.font(), row.scale(), row.rule()));
                }
            }
            gap();
        } else if (node instanceof BlockQuote) {
            int first = rows.size();
            blocks(node, Math.min(inset + 12, width / 2), depth + 1);
            // The gap after the quote's last block belongs to whatever follows.
            int end = rows.size();
            while (end > first && isGap(rows.get(end - 1))) end--;
            for (int i = first; i < end; i++) {
                var row = rows.get(i);
                var bars = new ArrayList<Integer>(row.bars());
                bars.add(inset + 2 - row.inset());
                rows.set(i, row.withBars(bars));
            }
        } else if (node instanceof TableBlock) table(node, inset);
        else if (node instanceof ThematicBreak) {
            rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), inset, "---\n", null, List.of(), null, 1, true));
            gap();
        } else if (node instanceof HtmlBlock html) {
            paragraph(Component.literal(html.getLiteral()), inset);
        } else blocks(node, inset, depth + 1);
    }

    private static boolean isGap(Row row) { return row.panel() == null && row.copyText().equals("\n") && plain(row.text()).isEmpty(); }

    private void gap() {
        if (!rows.isEmpty() && !plain(rows.getLast().text()).isEmpty())
            rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), 0, "\n", null));
    }

    private void images(Node parent, int inset, int depth) {
        if(depth>32)return;
        for(Node node=parent.getFirstChild();node!=null;node=node.getNext()) {
            if(node instanceof Image image) media("image",image.getDestination(),inlines(image,Style.EMPTY,0).getString(),inset,null);
            else images(node,inset,depth+1);
        }
    }

    /** A diagram centres in its panel, or scrolls sideways within it when wider. */
    private void media(String kind,String source,String alt,int inset,Panel panel) {
        int first=rows.size(), available=panel!=null ? panel.width : Math.max(40,width-inset);
        var size=images.size(kind,source,available,maxImageHeight);
        int count=(size.height()+LINE_HEIGHT-1)/LINE_HEIGHT;
        for(int i=0;i<count;i++)rows.add(new Row(List.of(new Run(0,FormattedCharSequence.EMPTY)),inset,i==count-1?"\n":"",panel));
        if(panel!=null) panel.contentWidth=size.width()-12; // maxScroll() adds a margin for code; diagrams carry their own
        int x = panel!=null ? inset + Math.max(0,(available-size.width())/2) : inset;
        media.add(new Media(first,rows.size(),x,size.width(),size.height(),kind,source,alt,panel));
    }

    static Layout image(Font font,String source,String alt,int width,ChatImages images,int maxImageHeight) {
        var layout=new ChatMarkdown(font,1,width,images,maxImageHeight);
        layout.media("image",source,alt,0,null);
        return new Layout(layout.rows,layout.panels,layout.media);
    }

    /**
     * The first two levels draw a whole screen pixel or two larger per unit, so both fonts stay crisp; the rest are
     * bold at the text's size.
     */
    private void heading(Heading heading, int inset) {
        int steps = Math.max(0, 3 - heading.getLevel());
        var style = ChatFont.bold(font, Style.EMPTY);
        if (steps == 0) { paragraph(inlines(heading, style, 0), inset); return; }
        var large = ChatFont.larger(pixels, steps);
        float scale = (pixels + steps) / (float) pixels;
        var component = inlines(heading, ChatFont.bold(large, Style.EMPTY), 0);
        int extra = (int) Math.ceil(scale) - 1;
        // Each line's room comes before it, so it overhangs only the gap below.
        for (var line : large.split(component, (int) (Math.max(24, width - inset) / scale))) {
            for (int i = 0; i < extra; i++) rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), inset, "", null));
            rows.add(new Row(List.of(new Run(0, line)), inset, plain(line) + "\n", null, List.of(), large, scale, false));
        }
    }

    private void paragraph(Component component, int inset) {
        if (component.getString().isEmpty()) return;
        var wrapped = font.split(component, Math.max(24, width - inset));
        String raw = component.getString();
        int cursor = 0;
        for (int i = 0; i < wrapped.size(); i++) {
            var visual = wrapped.get(i);
            String visible = plain(visual);
            int end = Math.min(raw.length(), cursor + visible.length());
            // Minecraft drops a wrapping space/newline. Preserve it for cross-line copying.
            if (end < raw.length() && (raw.charAt(end) == ' ' || raw.charAt(end) == '\n')) end++;
            String copy = raw.substring(cursor, end);
            if (i == wrapped.size() - 1 && !copy.endsWith("\n")) copy += "\n";
            rows.add(new Row(List.of(new Run(0, visual)), inset, copy, null));
            cursor = end;
        }
    }

    private static final java.util.regex.Pattern DIRECTIVE = java.util.regex.Pattern.compile("::inline-vis\\{([^}]*)\\}");
    private static final java.util.regex.Pattern ATTRIBUTE = java.util.regex.Pattern.compile("([a-z]+)=\"([^\"]*)\"");
    private static final java.util.regex.Pattern TITLE = java.util.regex.Pattern.compile("(?is)<title[^>]*>([^<]{1,120})</title>");

    /** One row naming the visualization; the chat draws its screen button beside it. */
    private void visual(String kind, String source, String name, int inset) {
        var panel = new Panel(rows.size(), inset, Math.max(40, width - inset), source);
        panel.visual = kind;
        panels.add(panel);
        String label = name.isBlank() ? "Visualization" : "Visualization - " + name;
        rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), inset, "", panel));
        rows.add(new Row(List.of(new Run(10, Component.literal(label).withStyle(s -> s.withColor(0xFFFFFF)).getVisualOrderText())),
            inset, label + "\n", panel));
        rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), inset, "", panel));
        panel.end = rows.size();
        gap();
    }

    /** A node's literal text, for recognizing directives. */
    private static String text(Node node) {
        var result = new StringBuilder();
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Text text) result.append(text.getLiteral());
            else if (child instanceof SoftLineBreak || child instanceof HardLineBreak) result.append('\n');
            else result.append(text(child));
        }
        return result.toString();
    }

    private void code(String source, int inset) {
        var panel = new Panel(rows.size(), inset, Math.max(40, width - inset), source);
        panels.add(panel);
        rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), inset, "", panel));
        String[] lines = source.split("\n", -1);
        int count = lines.length - (source.endsWith("\n") ? 1 : 0);
        for (int i = 0; i < Math.max(1, count); i++) {
            String line = lines[i];
            var visual = FormattedCharSequence.forward(expandTabs(line), CODE);
            panel.contentWidth = Math.max(panel.contentWidth, font.width(visual) + 12);
            rows.add(new Row(List.of(new Run(6, visual)), inset, expandTabs(line) + (i < lines.length - 1 ? "\n" : ""), panel));
        }
        rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), inset, "\n", panel));
        panel.end = rows.size();
        gap();
    }

    private void table(Node table, int inset) {
        var cells = new ArrayList<List<TableCell>>();
        for (Node section = table.getFirstChild(); section != null; section = section.getNext())
            for (Node row = section.getFirstChild(); row != null; row = row.getNext()) {
                var columns = new ArrayList<TableCell>();
                for (Node cell = row.getFirstChild(); cell != null; cell = cell.getNext()) if (cell instanceof TableCell c) columns.add(c);
                if (!columns.isEmpty()) cells.add(columns);
            }
        if (cells.isEmpty()) return;
        int count = cells.stream().mapToInt(List::size).max().orElse(1);
        int[] widths = new int[count];
        var source = new StringBuilder();
        for (var row : cells) {
            for (int i = 0; i < row.size(); i++) {
                Component text = inlines(row.get(i), row.get(i).isHeader() ? ChatFont.bold(font, Style.EMPTY) : Style.EMPTY, 0);
                widths[i] = Math.max(widths[i], Math.clamp(font.width(text) + 16, 48, 220));
                if (i > 0) source.append('\t');
                source.append(text.getString());
            }
            source.append('\n');
        }
        var panel = new Panel(rows.size(), inset, Math.max(40, width - inset), source.toString());
        panels.add(panel);
        int x = 0;
        for (int columnWidth : widths) { panel.columns.add(x); x += columnWidth; }
        panel.columns.add(x);
        panel.contentWidth = x;
        for (var row : cells) {
            panel.borders.add(rows.size() - panel.first);
            var wrapped = new ArrayList<List<FormattedCharSequence>>();
            int height = 1;
            for (int i = 0; i < row.size(); i++) {
                var cell = row.get(i);
                var text = inlines(cell, cell.isHeader() ? ChatFont.bold(font, Style.EMPTY) : Style.EMPTY, 0);
                var lines = font.split(text, widths[i] - 16);
                wrapped.add(lines); height = Math.max(height, lines.size());
            }
            for (int line = 0; line < height; line++) {
                var runs = new ArrayList<Run>();
                var copy = new StringBuilder();
                for (int col = 0; col < row.size(); col++) {
                    var text = line < wrapped.get(col).size() ? wrapped.get(col).get(line) : FormattedCharSequence.EMPTY;
                    var alignment = row.get(col).getAlignment();
                    int padding = alignment == TableCell.Alignment.RIGHT ? widths[col] - 8 - font.width(text)
                        : alignment == TableCell.Alignment.CENTER ? (widths[col] - font.width(text)) / 2 : 8;
                    runs.add(new Run(panel.columns.get(col) + padding, text));
                    if (col > 0) copy.append('\t');
                    copy.append(plain(text));
                }
                rows.add(new Row(runs, inset, copy + "\n", panel));
            }
            if (row.getFirst().isHeader()) panel.headerEnd = rows.size() - panel.first;
        }
        panel.borders.add(rows.size() - panel.first);
        rows.add(new Row(List.of(new Run(0, FormattedCharSequence.EMPTY)), inset, "\n", panel));
        panel.end = rows.size();
        gap();
    }

    private MutableComponent inlines(Node parent, Style style, int depth) {
        var result = Component.empty();
        if (depth > 64) return result;
        for (Node node = parent.getFirstChild(); node != null; node = node.getNext()) {
            if (node instanceof Text text) result.append(Component.literal(text.getLiteral()).withStyle(style));
            else if (node instanceof Code code) result.append(Component.literal(code.getLiteral()).withStyle(ChatFont.code(style).withColor(0xE89A95)));
            else if (node instanceof SoftLineBreak || node instanceof HardLineBreak) result.append(Component.literal("\n").withStyle(style));
            else if (node instanceof HtmlInline html) result.append(Component.literal(html.getLiteral()).withStyle(style));
            else if (node instanceof TaskListItemMarker task) result.append(Component.literal(task.isChecked() ? "☑ " : "☐ ").withStyle(style));
            else if (node instanceof Image) continue;
            else {
                Style next = node instanceof StrongEmphasis ? ChatFont.bold(font, style)
                    : node instanceof Emphasis ? style.withItalic(true)
                    : node instanceof Strikethrough ? style.withStrikethrough(true)
                    : node instanceof Link link ? linkStyle(style, link.getDestination()) : style;
                result.append(inlines(node, next, depth + 1));
            }
        }
        return result;
    }

    private static Style linkStyle(Style style, String destination) {
        // A sent mention reads like it did in the composer; it opens in BB when it names something BB can show.
        if (destination.startsWith(ComposerMentions.SCHEME)) {
            String target = destination.substring(ComposerMentions.SCHEME.length());
            style = style.withColor(ComposerMentions.INK & 0xFFFFFF);
            return target.isEmpty() ? style : link(style, target);
        }
        // Only links are emitted. The screen routes workspace paths separately.
        return link(style.withColor(0x96C9DB).withUnderlined(true), destination);
    }

    /** The style of the character that reaches past width, measured as StringSplitter measures it, or null. */
    static Style styleAtWidth(Font font, FormattedCharSequence text, int width) {
        float[] left = {width};
        Style[] found = {null};
        text.accept((index, style, codepoint) -> {
            left[0] -= font.getSplitter().stringWidth(FormattedCharSequence.codepoint(codepoint, style));
            if (left[0] >= 0) return true;
            found[0] = style;
            return false;
        });
        return found[0];
    }

    /** A link the chat screen opens itself: a web address, or a path or reference BB can show. */
    static Style link(Style style, String target) {
        //? if >=1.21.6 {
        return style.withClickEvent(new ClickEvent.Custom(LINK, Optional.of(StringTag.valueOf(target))));
        //?} else
        /*return style.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, target));*/
    }

    /** The target of the link style carries, or null. */
    static String link(Style style) {
        var click = style == null ? null : style.getClickEvent();
        //? if >=1.21.6 {
        return click instanceof ClickEvent.Custom custom && custom.id().equals(LINK) ? custom.payload().flatMap(Tag::asString).orElse(null) : null;
        //?} else
        /*return click == null ? null : click.getValue();*/
    }

    static String plain(FormattedCharSequence sequence) {
        var result = new StringBuilder();
        sequence.accept((index, style, codePoint) -> { result.appendCodePoint(codePoint); return true; });
        return result.toString();
    }

    static int prefixWidth(Font font, FormattedCharSequence text, int character) {
        int[] cursor = {0};
        FormattedCharSequence prefix = sink -> text.accept((index, style, codePoint) -> {
            if (cursor[0] >= character) return false;
            cursor[0] += Character.charCount(codePoint);
            return sink.accept(index, style, codePoint);
        });
        return font.width(prefix);
    }

    private static String expandTabs(String line) {
        var expanded = new StringBuilder();
        int column = 0;
        for (int cp : line.codePoints().toArray()) {
            if (cp == '\t') { int spaces = 4 - column % 4; expanded.append(" ".repeat(spaces)); column += spaces; }
            else { expanded.appendCodePoint(cp); column++; }
        }
        return expanded.toString();
    }
}
