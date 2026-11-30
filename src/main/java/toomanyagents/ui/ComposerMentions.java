package toomanyagents.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BB's commands, skills and @ mentions in the composer. Typing a trigger offers a list; picking from it places a
 * mention, a range of the draft that BB receives as a resource. The draft shows a readable name, and each mention
 * becomes BB's own text when sent.
 */
final class ComposerMentions {
    /** A placed mention: the draft's text from start to end, sent as replacement. */
    record Mention(int start, int end, String replacement, String hint, JsonObject resource) {}
    private record Item(String group, String label, String detail, String display, String replacement, String hint, JsonObject resource) {}
    private record Token(char trigger, int start, String query) {}

    static final int TINT = 0x308FB8FF, INK = 0xFFB8D8FF;
    static final String SCHEME = "tma-mention:";
    private static final int ROW = Composer.ROW, ROWS = 9;
    private static final String[] GROUPS = {"Commands", "Skills", "Project commands", "User commands"};

    private final Font font = Minecraft.getInstance().font;
    private final AgentUiAccess access;
    private final Supplier<String> agentId, providerId, projectId;
    private final List<Mention> mentions = new ArrayList<>();
    private String text = "";

    private JsonObject commands;
    private String commandsKey = "";
    private long commandsAt;
    private boolean loadingCommands;
    private final LinkedHashMap<String, JsonObject> found = new LinkedHashMap<>();
    private String searching = "";
    private long typedAt;

    private Token token, dismissed;
    private List<Item> items = List.of();
    // scroll counts list lines, headings included; follow brings the highlight into view after a key moves it.
    private int highlight, scroll;
    private boolean follow;
    private boolean mouseMoved;
    private final List<int[]> rowHits = new ArrayList<>();
    private int[] bounds;

    ComposerMentions(AgentUiAccess access, Supplier<String> agentId, Supplier<String> providerId, Supplier<String> projectId) {
        this.access = access;
        this.agentId = agentId;
        this.providerId = providerId;
        this.projectId = projectId;
    }

    List<Mention> placed() { return mentions; }

    JsonArray save() {
        var result = new JsonArray();
        for (var mention : mentions) {
            var saved = new JsonObject();
            saved.addProperty("start", mention.start());
            saved.addProperty("end", mention.end());
            saved.addProperty("replacement", mention.replacement());
            saved.addProperty("hint", mention.hint());
            saved.add("resource", mention.resource().deepCopy());
            result.add(saved);
        }
        return result;
    }

    void restore(String draft, JsonArray saved) {
        var placed = new ArrayList<Mention>();
        for (var value : saved) if (value instanceof JsonObject m && m.get("resource") instanceof JsonObject resource)
            placed.add(new Mention(m.get("start").getAsInt(), m.get("end").getAsInt(), AgentModels.text(m, "replacement"), AgentModels.text(m, "hint"), resource.deepCopy()));
        place(draft, placed);
    }

    /** Sets the mentions that belong to this draft text. */
    void place(String draft, List<Mention> placed) {
        text = draft;
        mentions.clear();
        mentions.addAll(placed);
    }

    /** Keeps mentions on their text as the draft changes; an edit inside one removes it. */
    void edited(String after) {
        String before = text;
        text = after;
        if (before.equals(after)) return;
        int prefix = 0, limit = Math.min(before.length(), after.length());
        while (prefix < limit && before.charAt(prefix) == after.charAt(prefix)) prefix++;
        int suffix = 0;
        while (suffix < before.length() - prefix && suffix < after.length() - prefix
            && before.charAt(before.length() - suffix - 1) == after.charAt(after.length() - suffix - 1)) suffix++;
        int changedEnd = before.length() - suffix, shift = after.length() - before.length();
        var kept = new ArrayList<Mention>();
        for (var mention : mentions) {
            if (mention.end() <= prefix) kept.add(mention);
            else if (mention.start() >= changedEnd) kept.add(new Mention(mention.start() + shift, mention.end() + shift, mention.replacement(), mention.hint(), mention.resource()));
        }
        mentions.clear();
        mentions.addAll(kept);
    }

    /** The draft as BB's composer would send it: each mention's own text, and its range. */
    JsonObject outgoing(String draft) {
        var sorted = mentions.stream().filter(mention -> mention.end() <= draft.length()).sorted(Comparator.comparingInt(Mention::start)).toList();
        var out = new StringBuilder();
        var ranges = new JsonArray();
        int at = 0;
        for (var mention : sorted) {
            // One that came to overlap the mention before it is left as plain text.
            if (mention.start() < at) continue;
            out.append(draft, at, mention.start());
            var range = new JsonObject();
            range.addProperty("start", out.length());
            out.append(mention.replacement());
            range.addProperty("end", out.length());
            range.add("resource", mention.resource().deepCopy());
            ranges.add(range);
            at = mention.end();
        }
        out.append(draft.substring(at));
        var result = new JsonObject();
        result.addProperty("text", out.toString());
        result.add("mentions", ranges);
        return result;
    }

    JsonObject diagnostics() {
        var result = new JsonObject();
        result.addProperty("open", open());
        result.addProperty("query", token == null ? "" : token.trigger() + token.query());
        result.addProperty("commandsKey", commandsKey);
        var loaded = commands == null ? new JsonObject() : commands;
        result.add("triggers", AgentModels.array(loaded, "triggers").deepCopy());
        result.addProperty("commands", AgentModels.array(loaded, "commands").size());
        var shown = new JsonArray();
        for (var item : items) shown.add(item.group() + ": " + item.label());
        result.add("items", shown);
        result.addProperty("highlight", highlight);
        var placed = new JsonArray();
        for (var mention : mentions) placed.add(mention.start() + "-" + mention.end() + " " + mention.replacement());
        result.add("placed", placed);
        return result;
    }

    // --- the list

    boolean open() { return token != null && !token.equals(dismissed); }

    /** Finds the trigger word the caret is in, and keeps its list current. */
    void update(String draft, int cursor) {
        Token next = find(draft, cursor);
        if (next == null || !next.equals(token)) { highlight = 0; scroll = 0; }
        if (next != null && (token == null || next.trigger() != token.trigger() || next.start() != token.start())) dismissed = null;
        if (next != null && !next.equals(token)) typedAt = System.currentTimeMillis();
        token = next;
        if (token == null) found.clear();
        if (!open()) { items = List.of(); return; }
        if (token.trigger() == '@') search(); else loadCommands();
        items = token.trigger() == '@' ? mentionItems() : commandItems();
        highlight = Math.clamp(highlight, 0, Math.max(0, items.size() - 1));
    }

    private Token find(String draft, int cursor) {
        // Like BB, a draft offers nothing until it has a project.
        if (cursor > draft.length() || blank(agentId.get()) && blank(projectId.get())) return null;
        int start = cursor;
        while (start > 0 && !Character.isWhitespace(draft.charAt(start - 1))) start--;
        if (start == cursor) return null;
        char trigger = draft.charAt(start);
        if (trigger != '@' && !triggers().contains(String.valueOf(trigger))) return null;
        for (var mention : mentions) if (start < mention.end() && cursor > mention.start()) return null;
        return new Token(trigger, start, draft.substring(start + 1, cursor));
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }

    private List<String> triggers() {
        loadCommands();
        // Until the provider's triggers arrive, BB's two possible ones show the list as loading.
        if (commands == null) return List.of("/", "$");
        var result = new ArrayList<String>();
        for (var trigger : AgentModels.array(commands, "triggers")) result.add(trigger.getAsString());
        return result;
    }

    private void loadCommands() {
        String key = agentId.get() + "|" + providerId.get() + "|" + projectId.get();
        long now = System.currentTimeMillis();
        if (loadingCommands || key.equals(commandsKey) && now - commandsAt < 30_000) return;
        loadingCommands = true;
        var args = new JsonObject();
        args.addProperty("providerId", providerId.get());
        args.addProperty("projectId", projectId.get());
        access.composer(agentId.get(), "composer.commands", args).whenComplete((result, failure) -> Minecraft.getInstance().execute(() -> {
            loadingCommands = false;
            commandsKey = key;
            commandsAt = System.currentTimeMillis();
            if (failure == null) commands = result;
            else if (commands == null) commands = new JsonObject();
            if (failure != null) com.mojang.logging.LogUtils.getLogger().warn("Composer commands unavailable: {}", Errors.sentence(failure));
        }));
    }

    /** What follows "@", asked of BB once typing pauses. */
    private void search() {
        String query = token.query().trim();
        if (query.isEmpty() || found.containsKey(query) || query.equals(searching) || System.currentTimeMillis() - typedAt < 150) return;
        searching = query;
        var args = new JsonObject();
        args.addProperty("query", query);
        args.addProperty("projectId", projectId.get());
        access.composer(agentId.get(), "composer.mentions", args).whenComplete((result, failure) -> Minecraft.getInstance().execute(() -> {
            if (query.equals(searching)) searching = "";
            found.put(query, failure == null ? result : new JsonObject());
            while (found.size() > 40) found.remove(found.keySet().iterator().next());
        }));
    }

    private List<Item> mentionItems() {
        var result = new ArrayList<Item>();
        var reply = found.get(token.query().trim());
        if (reply == null) return result;
        for (var group : AgentModels.array(reply, "groups")) {
            String label = AgentModels.text(group.getAsJsonObject(), "label");
            for (var value : AgentModels.array(group.getAsJsonObject(), "items")) {
                var item = value.getAsJsonObject();
                String name = AgentModels.text(item, "label");
                result.add(new Item(label, name, AgentModels.text(item, "detail"), "@" + name, AgentModels.text(item, "replacement"), "",
                    AgentModels.object(item, "resource")));
            }
        }
        return result;
    }

    /** BB's own order: the closest names first, kept in their kinds: commands, skills, then project and user commands. */
    private List<Item> commandItems() {
        if (commands == null) return List.of();
        String query = token.query().trim().toLowerCase(Locale.ROOT);
        record Ranked(JsonObject command, int rank, int group) {}
        var ranked = new ArrayList<Ranked>();
        for (var value : AgentModels.array(commands, "commands")) {
            var command = value.getAsJsonObject();
            boolean skill = AgentModels.text(command, "source").equals("skill");
            if (token.trigger() == '$' && !skill) continue;
            // An action like goal names its own trigger.
            String own = AgentModels.text(command, "trigger");
            if (!own.isEmpty() && own.charAt(0) != token.trigger()) continue;
            String name = AgentModels.text(command, "name").toLowerCase(Locale.ROOT);
            var names = new ArrayList<>(List.of(name));
            if (skill && name.lastIndexOf(':') >= 0) names.add(name.substring(name.lastIndexOf(':') + 1));
            int rank;
            if (query.isEmpty() || name.equals(query)) rank = 0;
            else if (names.contains(query)) rank = 1;
            else if (names.stream().anyMatch(n -> n.startsWith(query))) rank = 2;
            else if (names.stream().anyMatch(n -> n.contains(query))) rank = 3;
            else if (inOrder(name, query)) rank = 4;
            else if ((AgentModels.text(command, "description") + " " + AgentModels.text(command, "argumentHint")).toLowerCase(Locale.ROOT).contains(query)) rank = 5;
            else continue;
            ranked.add(new Ranked(command, rank, group(command)));
        }
        ranked.sort(Comparator.comparingInt(Ranked::rank).thenComparingInt(Ranked::group));
        var order = new ArrayList<Integer>();
        for (var entry : ranked) if (!order.contains(entry.group())) order.add(entry.group());
        var result = new ArrayList<Item>();
        for (int group : order) for (var entry : ranked) {
            if (entry.group() != group) continue;
            var command = entry.command();
            String name = AgentModels.text(command, "name"), display = token.trigger() + name;
            var resource = new JsonObject();
            resource.addProperty("kind", "command");
            resource.addProperty("trigger", String.valueOf(token.trigger()));
            resource.addProperty("name", name);
            resource.addProperty("source", AgentModels.text(command, "source"));
            resource.addProperty("origin", AgentModels.text(command, "origin"));
            resource.addProperty("label", name);
            String hint = AgentModels.text(command, "argumentHint");
            if (hint.isEmpty()) resource.add("argumentHint", com.google.gson.JsonNull.INSTANCE);
            else resource.addProperty("argumentHint", hint);
            result.add(new Item(GROUPS[group], display, AgentModels.text(command, "description"), display, display, hint, resource));
        }
        return result;
    }

    private static int group(JsonObject command) {
        if (AgentModels.text(command, "origin").equals("builtin")) return 0;
        if (AgentModels.text(command, "source").equals("skill")) return 1;
        return AgentModels.text(command, "origin").equals("project") ? 2 : 3;
    }

    private static boolean inOrder(String text, String query) {
        int at = 0;
        for (int i = 0; i < text.length() && at < query.length(); i++) if (text.charAt(i) == query.charAt(at)) at++;
        return at == query.length();
    }

    // --- picking

    /** Arrows move, Enter or Tab picks, Escape closes; other keys type as usual. */
    boolean keyPressed(int key, ChatInput input) {
        if (!open()) return false;
        if (key == InputConstants.KEY_ESCAPE) { dismissed = token; return true; }
        boolean pick = key == InputConstants.KEY_TAB || key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER;
        // Enter waits for a list that is still loading rather than sending the half-typed word.
        if (items.isEmpty()) return pick && pending();
        if (key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN) {
            highlight = Math.floorMod(highlight + (key == InputConstants.KEY_UP ? -1 : 1), items.size());
            follow = true;
            mouseMoved = false;
            return true;
        }
        if (pick) {
            pick(items.get(highlight), input);
            return true;
        }
        return false;
    }

    boolean mouseClicked(double x, double y, ChatInput input) {
        if (!open() || bounds == null || !Composer.within((int) x, (int) y, bounds[0], bounds[1], bounds[2], bounds[3])) return false;
        for (var hit : rowHits) if (Composer.within((int) x, (int) y, hit[0], hit[1], hit[2], hit[3])) pick(items.get(hit[4]), input);
        return true;
    }

    boolean mouseScrolled(double x, double y, double amount) {
        if (!open() || bounds == null || !Composer.within((int) x, (int) y, bounds[0], bounds[1], bounds[2], bounds[3])) return false;
        scroll -= (int) Math.signum(amount);
        follow = false;
        return true;
    }

    void mouseMoved() { mouseMoved = true; }

    private void pick(Item item, ChatInput input) {
        int start = token.start(), end = input.cursor();
        input.replace(start, end, item.display() + " ");
        mentions.add(new Mention(start, start + item.display().length(), item.replacement(), item.hint(), item.resource()));
        token = null;
        items = List.of();
    }

    // --- drawing

    /** The list rises from above the field at bottom, between x0 and x1. */
    void render(GuiGraphicsExtractor graphics, int x0, int x1, int bottom, int mouseX, int mouseY) {
        rowHits.clear();
        bounds = null;
        if (!open()) return;
        String note = items.isEmpty() ? note() : "";
        if (items.isEmpty() && note.isEmpty()) return;
        // Groups take a heading row where they begin.
        var lines = new ArrayList<Object>();
        String group = null;
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).group().equals(group)) { group = items.get(i).group(); lines.add(group); }
            lines.add(i);
        }
        int count = items.isEmpty() ? 1 : Math.min(lines.size(), ROWS + 1);
        if (follow) {
            int at = lines.indexOf(highlight);
            // The first item of a group brings its heading with it.
            if (at < scroll) scroll = at > 0 && lines.get(at - 1) instanceof String ? at - 1 : at;
            if (at >= scroll + count) scroll = at - count + 1;
            follow = false;
        }
        scroll = Math.clamp(scroll, 0, Math.max(0, lines.size() - count));
        int first = scroll;
        int width = x1 - x0, height = count * ROW + 6;
        int y0 = bottom - height, y1 = bottom;
        bounds = new int[] {x0, y0, x0 + width, y1};
        graphics.pose().pushMatrix();
        graphics.pose().translate(0, 0, 300);
        graphics.fill(x0, y0, x0 + width, y1, 0xFF101010);
        Composer.panel(graphics, x0, y0, x0 + width, y1, Composer.EDGE);
        int y = y0 + 3;
        if (items.isEmpty()) graphics.text(font, note, x0 + 6, y + 2, Composer.DIM, false);
        for (int line = first; line < first + count && line < lines.size(); line++, y += ROW) {
            if (lines.get(line) instanceof String heading) { graphics.text(font, heading, x0 + 6, y + 2, Composer.DIM, false); continue; }
            int index = (Integer) lines.get(line);
            var item = items.get(index);
            if (mouseMoved && Composer.within(mouseX, mouseY, x0 + 2, y, x0 + width - 2, y + ROW)) highlight = index;
            if (index == highlight) graphics.fill(x0 + 2, y, x0 + width - 2, y + ROW, Composer.HOVER);
            rowHits.add(new int[] {x0 + 2, y, x0 + width - 2, y + ROW, index});
            int at = x0 + 10, room = x0 + width - 6 - at;
            String label = font.plainSubstrByWidth(item.label(), room);
            graphics.text(font, label, at, y + 2, index == highlight ? Composer.WHITE : Composer.SOFT, false);
            int detailX = at + font.width(label) + 6;
            if (!item.detail().isEmpty() && x0 + width - 6 - detailX > 20)
                graphics.text(font, Draw.ellipsis(item.detail().replaceAll("\\s+", " "), x0 + width - 6 - detailX), detailX, y + 2, Composer.DIM, false);
        }
        graphics.pose().popMatrix();
    }

    private boolean pending() {
        if (token.trigger() == '@') return !token.query().isBlank() && !found.containsKey(token.query().trim());
        return commands == null;
    }

    private String note() {
        if (token.trigger() == '@' && token.query().isBlank()) return "Type to find a file, agent or project";
        if (pending()) return token.trigger() == '@' ? "Searching…" : "Loading commands…";
        return "No matches";
    }

    /** A sent message's mentions as markdown links, labelled the way the composer showed them. */
    static String markdown(String text, JsonArray mentions) {
        var ranges = new ArrayList<JsonObject>();
        for (var value : mentions) if (value.isJsonObject()) ranges.add(value.getAsJsonObject());
        ranges.sort(Comparator.comparingInt((JsonObject m) -> m.get("start").getAsInt()).reversed());
        var result = new StringBuilder(text);
        int limit = text.length();
        for (var mention : ranges) {
            int start = mention.get("start").getAsInt(), end = mention.get("end").getAsInt();
            if (start < 0 || end > limit || start >= end) continue;
            var resource = AgentModels.object(mention, "resource");
            String kind = AgentModels.text(resource, "kind"), label = AgentModels.text(resource, "label");
            String shown = switch (kind) {
                case "command" -> text.substring(start, end);
                case "path" -> "@" + text.substring(start, end);
                default -> "@" + (label.isBlank() ? text.substring(start, end) : label);
            };
            String target = switch (kind) {
                case "path" -> AgentModels.text(resource, "path");
                case "thread" -> "@thread:" + AgentModels.text(resource, "threadId");
                default -> "";
            };
            String escaped = shown.replaceAll("([\\\\\\[\\]`*_<>])", "\\\\$1");
            result.replace(start, end, "[" + escaped + "](<" + SCHEME + target.replaceAll("[<>\\r\\n]", "") + ">)");
            limit = start;
        }
        return result.toString();
    }
}
