package toomanyagents;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringUtil;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.neoforge.client.event.ClientChatEvent;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.ui.AgentNameTags.Other;
import toomanyagents.ui.Keys;
import toomanyagents.ui.SpawnGhost;

/**
 * Mentions: "@Hazel come here" typed in vanilla chat, or spoken. The line is ordinary chat, seen by everyone, and the
 * agent it names takes it as said to it. "@Hazel @Ivy come here" goes to both, each told who else heard it. The ghost
 * waiting for its first message can be named too, which spawns it.
 */
final class AgentMentions {
    // The world refuses longer messages to another player's agent.
    private static final int OTHERS_LIMIT = 256;
    // Compiled once, since candidates are built every tick while chat is open.
    private static final Pattern BARE_NAME = Pattern.compile("[\\p{L}\\p{N}_-]+"), SPACES = Pattern.compile("\\s+");
    private final Supplier<AgentService> service;
    private ChatScreen chat;
    private AgentService openedService;
    private String queryValue = "";
    private int queryCursor = -1;
    private String completedValue;
    private int completedCursor;
    private String dismissedValue;
    private List<Candidate> matches = List.of();
    private int selected;
    private int replaceStart, replaceEnd;
    // Our own chat line for spoken words, which were delivered already.
    private boolean speaking;
    // This tick's candidates, and the service they came from.
    private List<Candidate> built;
    private AgentService builtFor;

    /** owner: whose agent it is by name, this player's for their own. other: set for another player's agent. ghost: it hasn't spawned yet. */
    private record Candidate(JsonObject agent, String name, String token, String owner, Other other, boolean ghost) {
        String id() { return agent.get("id").getAsString(); }
    }
    /** qualifier: what follows # in a mention, an owner's name or the start of an id. */
    private record Address(int start, String name, String qualifier, int end) {}
    /** A typed message and the agents it goes to, none for ordinary chat, or why it can't. */
    private record Resolved(List<Candidate> candidates, String body, String problem) {}

    AgentMentions(Supplier<AgentService> service) {
        this.service = service;
        Contained.listen(ScreenEvent.Opening.class, this::opening);
        Contained.listen(ScreenEvent.KeyPressed.Pre.class, this::key);
        Contained.listen(ScreenEvent.MouseButtonPressed.Pre.class, this::click);
        Contained.listen(ScreenEvent.Render.Post.class, this::render);
        Contained.listen(ClientChatEvent.class, this::send);
        Contained.listen(ClientChatReceivedEvent.Player.class, this::received);
        Contained.listen(ClientTickEvent.Post.class, event -> built = null);
    }

    private void opening(ScreenEvent.Opening event) {
        if (!(event.getNewScreen() instanceof ChatScreen next)) return;
        chat = next;
        openedService = service.get();
        queryValue = "";
        queryCursor = -1;
        completedValue = null;
        dismissedValue = null;
        matches = List.of();
        selected = 0;
    }

    private boolean active(Screen screen) {
        var client = Minecraft.getInstance();
        return screen == chat && openedService != null && openedService == service.get()
            && TooManyAgentsClient.inWorld() && client.level != null;
    }

    private static EditBox input(Screen screen) {
        if (screen == null) return null;
        for (var child : screen.children()) if (child instanceof EditBox edit) return edit;
        return null;
    }

    private List<Candidate> candidates() { return candidates(openedService); }

    /** Built at most once a client tick: the popup asks every frame, and agents don't change faster than that. */
    private List<Candidate> candidates(AgentService service) {
        if (built == null || builtFor != service) {
            built = build(service);
            builtFor = service;
        }
        return built;
    }

    private static List<Candidate> build(AgentService service) {
        var player = Minecraft.getInstance().player;
        String me = player == null ? "" : player.getScoreboardName();
        List<Candidate> all = new ArrayList<>();
        for (var value : service.worldAgents()) all.add(new Candidate(value.getAsJsonObject(), name(value.getAsJsonObject()), "", me, null, false));
        // Its nametag stays up while it spawns, until its agent is listed above.
        var ghost = SpawnGhost.tag() == null ? null : SpawnGhost.waiting();
        if (ghost != null && all.stream().noneMatch(c -> c.id().equals(JsonState.text(ghost, "newAgentId")))) {
            var agent = JsonState.object("id", JsonState.text(ghost, "newAgentId"), "name", JsonState.text(ghost, "name"), "projectColor", SpawnGhost.color(ghost));
            all.add(new Candidate(agent, name(agent), "", me, null, true));
        }
        // Other players' agents, by body; their owners decide whether they answer you.
        service.others().forEach((body, tag) -> {
            var agent = JsonState.object("id", body.toString(), "name", tag.name(), "projectColor", tag.projectColor());
            var other = Other.of(tag);
            all.add(new Candidate(agent, name(agent), "", other.ownerName(), other, false));
        });
        all.sort(Comparator.comparing(c -> c.name.toLowerCase(Locale.ROOT)));
        List<Candidate> result = new ArrayList<>();
        for (var candidate : all) {
            String token = "@" + (BARE_NAME.matcher(candidate.name).matches() ? candidate.name : new JsonPrimitive(candidate.name));
            var same = all.stream().filter(c -> c.name.equalsIgnoreCase(candidate.name)).toList();
            // A name several players' agents share goes by its owner's; only one player's same-named agents need ids.
            // Your own keeps its plain name: another player's agent taking it shouldn't change how you call yours.
            boolean plain = candidate.other == null && same.stream().filter(c -> c.other == null).count() == 1;
            if (same.size() > 1 && !plain) token += "#" + (!candidate.owner.isBlank()
                && same.stream().filter(c -> c.owner.equalsIgnoreCase(candidate.owner)).count() == 1 ? candidate.owner : idPrefix(candidate.id(), all));
            result.add(new Candidate(candidate.agent, candidate.name, token, candidate.owner, candidate.other, candidate.ghost));
        }
        return result;
    }

    private static String idPrefix(String id, List<Candidate> all) {
        int length = Math.min(8, id.length());
        while (length < id.length()) {
            String prefix = id.substring(0, length);
            if (all.stream().filter(c -> c.id().startsWith(prefix)).count() == 1) break;
            length++;
        }
        return id.substring(0, length);
    }

    private static String name(JsonObject agent) {
        // Vanilla normalizes chat whitespace before dispatch.
        return SPACES.matcher(agent.get("name").getAsString().trim()).replaceAll(" ");
    }

    private void refresh(EditBox edit) {
        String value = edit.getValue();
        int cursor = edit.getCursorPosition();
        if (value.equals(completedValue) && cursor == completedCursor) {
            var available = candidates();
            matches = matches.stream().filter(c -> available.stream()
                .anyMatch(a -> a.token.equals(c.token) && a.id().equals(c.id()))).toList();
            selected = matches.isEmpty() ? 0 : Math.min(selected, matches.size() - 1);
            return;
        }
        completedValue = null;
        if (!value.equals(queryValue) || cursor != queryCursor) selected = 0;
        queryValue = value;
        queryCursor = cursor;
        matches = List.of();
        if (value.equals(dismissedValue) || cursor < 1) return;
        var at = typing(value, cursor);
        if (at == null) return;
        String prefix = value.substring(at.start + 1, cursor);
        String partial = prefix.startsWith("\"") ? prefix.substring(1) : prefix;
        String lowered = partial.toLowerCase(Locale.ROOT);
        // An agent already named in the line isn't offered again.
        var taken = addresses(value, candidates()).stream().filter(a -> a.start != at.start).map(a -> named(a, candidates()))
            .filter(named -> named.size() == 1).map(named -> named.getFirst().id()).toList();
        matches = candidates().stream().filter(c -> !taken.contains(c.id()))
            .filter(c -> c.name.toLowerCase(Locale.ROOT).startsWith(lowered)
            || c.token.substring(1).toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))).toList();
        // Candidates change every tick, so the kept selection can fall past a shorter list.
        selected = matches.isEmpty() ? 0 : Math.min(selected, matches.size() - 1);
        replaceStart = at.start;
        replaceEnd = at.end;
    }

    /** The mention the cursor is in: one the line opens with, or one started after them that may not parse yet ("@", or an open quote). */
    private Address typing(String value, int cursor) {
        var run = addresses(value, candidates());
        for (var address : run) if (cursor > address.start && cursor <= address.end) return address;
        int start = run.isEmpty() ? 0 : nextWord(value, run.getLast().end);
        if (cursor <= start || !value.startsWith("@", start)) return null;
        // An open quote runs to the end of the line; otherwise the mention ends at the next space.
        int end = value.startsWith("\"", start + 1) ? value.length() : start + 1;
        while (end < value.length() && !Character.isWhitespace(value.charAt(end))) end++;
        return cursor <= end ? new Address(start, "", "", end) : null;
    }

    private void key(ScreenEvent.KeyPressed.Pre event) {
        if (!active(event.getScreen())) return;
        var edit = input(event.getScreen());
        if (edit == null) return;
        refresh(edit);
        int key = event./*? if >=26.3 {*/getKey/*?} else {*//*getKeyCode*//*?}*/();
        if ((key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) && edit.getValue().startsWith("@")) {
            // A message that can't go stays in the box, with the reason above it.
            String problem = resolve(edit.getValue().trim()).problem;
            if (problem != null) {
                error(problem);
                event.setCanceled(true);
                return;
            }
        }
        if (matches.isEmpty()) {
            // An unknown @address must not turn into a vanilla player completion.
            if (key == InputConstants.KEY_TAB && typing(edit.getValue(), edit.getCursorPosition()) != null) event.setCanceled(true);
            return;
        }
        if (key == InputConstants.KEY_TAB) {
            if (completedValue != null) selected = Math.floorMod(selected + ((event.getModifiers() & Keys.MOD_SHIFT) != 0 ? -1 : 1), matches.size());
            complete(edit);
        } else if (key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN) {
            selected = Math.floorMod(selected + (key == InputConstants.KEY_UP ? -1 : 1), matches.size());
        } else if (key == InputConstants.KEY_ESCAPE) {
            dismissedValue = edit.getValue();
            completedValue = null;
            matches = List.of();
        } else return;
        event.setCanceled(true);
    }

    private void complete(EditBox edit) {
        String value = edit.getValue();
        String before = value.substring(0, Math.min(replaceStart, value.length()));
        String suffix = value.substring(Math.min(replaceEnd, value.length()));
        String token = matches.get(selected).token;
        if (!suffix.startsWith(" ")) suffix = " " + suffix;
        edit.setValue(before + token + suffix);
        edit.setCursorPosition(before.length() + token.length() + 1);
        edit.setHighlightPos(edit.getCursorPosition());
        completedValue = edit.getValue();
        completedCursor = edit.getCursorPosition();
        replaceEnd = before.length() + token.length();
        Minecraft.getInstance().getNarrator()./*? if >=1.21.6 {*/saySystemNow/*?} else {*//*sayNow*//*?}*/(Component.literal(token));
    }

    private int firstRow() { return Math.max(0, selected - 7); }
    private int rows() { return Math.min(8, matches.size()); }
    private int popupY() { return chat.height - 16 - rows() * 12; }
    private int popupWidth() {
        var font = Minecraft.getInstance().font;
        return Math.min(chat.width - 8, matches.stream().mapToInt(c -> font.width(row(c)) + 8).max().orElse(0));
    }

    /** A popup row: the mention, then for another player's agent whose it is, and why it won't answer you. */
    private static Component row(Candidate candidate) {
        var other = candidate.other;
        if (other == null) return Component.literal(candidate.token).withColor(0xE1E7DF);
        boolean blocked = !other.takesMessages();
        var row = Component.literal(candidate.token).withColor(blocked ? 0x8A8A8A : 0xE1E7DF);
        // "@Ivy#beta" already says whose it is.
        if (!candidate.token.toLowerCase(Locale.ROOT).endsWith("#" + other.who().toLowerCase(Locale.ROOT)))
            row.append(Component.literal(" - " + other.who() + "'s").withColor(0x8A8A8A));
        if (blocked) row.append(Component.literal(" - " + (Boolean.FALSE.equals(other.hearsYou())
            ? "doesn't hear you" : "doesn't answer you")).withColor(0x6A6A6A));
        return row;
    }

    private void render(ScreenEvent.Render.Post event) {
        if (!active(event.getScreen())) return;
        var edit = input(event.getScreen());
        if (edit == null) return;
        refresh(edit);
        if (matches.isEmpty()) return;
        var graphics = event.getGuiGraphics();
        var font = Minecraft.getInstance().font;
        int width = popupWidth();
        int y = popupY();
        graphics.pose().pushMatrix();
        toomanyagents.ui.Draw.lift(graphics, 300);
        graphics.fill(3, y, 3 + width, y + rows() * 12, 0xE0202020);
        for (int row = 0; row < rows(); row++) {
            int index = firstRow() + row;
            if (index == selected) graphics.fill(3, y + row * 12, 3 + width, y + (row + 1) * 12, 0xFF505050);
            var text = Language.getInstance().getVisualOrder(font.substrByWidth(row(matches.get(index)), width - 8));
            graphics.text(font, text, 7, y + row * 12 + 2, 0xFFE1E7DF, false);
        }
        graphics.pose().popMatrix();
    }

    private void click(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!active(event.getScreen()) || event.getButton() != InputConstants.MOUSE_BUTTON_LEFT) return;
        var edit = input(event.getScreen());
        if (edit == null) return;
        refresh(edit);
        if (matches.isEmpty() || event.getMouseX() < 3 || event.getMouseX() >= 3 + popupWidth()
            || event.getMouseY() < popupY() || event.getMouseY() >= popupY() + rows() * 12) return;
        selected = firstRow() + (int)(event.getMouseY() - popupY()) / 12;
        complete(edit);
        event.setCanceled(true);
    }

    /** The mentions a line opens with, "@Hazel @Ivy", up to the first that isn't one. */
    private static List<Address> addresses(String value, List<Candidate> agents) {
        List<Address> run = new ArrayList<>();
        for (var address = address(value, 0, agents); address != null; address = address(value, nextWord(value, address.end), agents)) run.add(address);
        return run;
    }

    /** Where the word after the one at `at` starts, past any punctuation left after a mention. */
    private static int nextWord(String value, int at) {
        while (at < value.length() && !Character.isWhitespace(value.charAt(at))) at++;
        while (at < value.length() && Character.isWhitespace(value.charAt(at))) at++;
        return at;
    }

    private static Address address(String value, int start, List<Candidate> agents) {
        if (!value.startsWith("@", start) || value.length() == start + 1) return null;
        int end = start + 1;
        // Where the mention's last unquoted part starts, its name or its qualifier.
        int part = end;
        String name;
        if (value.charAt(start + 1) == '"') {
            boolean escaped = false;
            end = start + 2;
            for (; end < value.length(); end++) {
                char c = value.charAt(end);
                if (c == '"' && !escaped) break;
                escaped = c == '\\' && !escaped;
            }
            if (end == value.length()) return null;
            try { name = JsonParser.parseString(value.substring(start + 1, ++end)).getAsString(); }
            catch (RuntimeException invalid) { return null; }
            part = end;
        } else {
            while (end < value.length() && !Character.isWhitespace(value.charAt(end)) && value.charAt(end) != '#') end++;
            name = value.substring(start + 1, end);
            if (name.isEmpty()) return null;
        }
        String qualifier = "";
        if (end < value.length() && value.charAt(end) == '#') {
            part = ++end;
            while (end < value.length() && !Character.isWhitespace(value.charAt(end))) end++;
            qualifier = value.substring(part, end);
            if (qualifier.isEmpty()) return null;
        }
        // '@"Big Al", hi': punctuation may follow a quoted name's closing quote.
        int after = end;
        if (part == end) while (after < value.length() && ",:;!?.".indexOf(value.charAt(after)) >= 0) after++;
        if (after < value.length() && !Character.isWhitespace(value.charAt(after))) return null;
        var typed = new Address(start, name, qualifier, end);
        // "@Hazel, hi": punctuation after a mention isn't part of it, unless an agent is called that.
        int cut = end;
        while (cut > part && ",:;!?.".indexOf(value.charAt(cut - 1)) >= 0) cut--;
        if (cut == end || cut == part || !named(typed, agents).isEmpty()) return typed;
        return qualifier.isEmpty() ? new Address(start, value.substring(part, cut), "", cut) : new Address(start, name, value.substring(part, cut), cut);
    }

    private void send(ClientChatEvent event) {
        var client = Minecraft.getInstance();
        if (speaking || !active(client.gui.screen()) || !event.getMessage().startsWith("@")) return;
        var resolved = resolve(event.getMessage());
        // A line naming an agent it can't reach isn't said.
        if (resolved.problem != null) {
            event.setCanceled(true);
            error(resolved.problem, event.getMessage());
        } else deliver(openedService, resolved.candidates, resolved.body);
    }

    /** The mentions in anyone's chat line take their agents' colours. */
    private void received(ClientChatReceivedEvent.Player event) {
        var current = service.get();
        var connection = Minecraft.getInstance().getConnection();
        String text = event.getPlayerChatMessage().signedContent();
        var sender = connection == null ? null : connection.getPlayerInfo(event.getSender());
        if (current == null || sender == null) return;
        // Side by side, since text appended to a mention would take its colour too.
        var line = Component.empty();
        int done = 0;
        for (var address : addresses(text, candidates(current))) {
            String mention = text.substring(address.start, address.end);
            var named = candidates(current).stream().filter(c -> c.name.equalsIgnoreCase(address.name)).toList();
            // A plain name is the speaker's own agent before anyone else's.
            var meant = named.stream().filter(c -> address.qualifier.isEmpty()
                ? c.owner.equalsIgnoreCase(sender.getProfile()./*? if >=1.21.9 {*/name/*?} else {*//*getName*//*?}*/()) : c.token.equalsIgnoreCase(mention)).findFirst()
                .orElse(named.size() == 1 ? named.getFirst() : null);
            if (meant == null) break;
            line.append(text.substring(done, address.start)).append(ProjectColor.tint(mention, JsonState.text(meant.agent, "projectColor")));
            done = address.end;
        }
        line.append(text.substring(done));
        // From 26.4 the event holds the message before the sender's name is added to it.
        if (done > 0) event.setMessage(/*? if >=26.4 {*/line/*?} else {*//*event.getBoundChatType().decorate(line)*//*?}*/);
    }

    /** Whether a mention is of a player by name, and no agent has that name. */
    private boolean player(Address address) {
        var connection = Minecraft.getInstance().getConnection();
        return address.qualifier.isEmpty() && connection != null
            && candidates().stream().noneMatch(c -> c.name.equalsIgnoreCase(address.name))
            && connection.getOnlinePlayers().stream().anyMatch(p -> p.getProfile()./*? if >=1.21.9 {*/name/*?} else {*//*getName*//*?}*/().equalsIgnoreCase(address.name));
    }

    /** Where a typed message goes, or why it can't. */
    private Resolved resolve(String message) {
        var run = addresses(message, candidates());
        // '@"Big Al come' was meant for an agent, so it isn't sent to everyone as chat.
        if (run.isEmpty() && message.startsWith("@\"")) return refused("Close the quote after the agent's name, or use Tab to complete it.");
        // "@everyone hello" names no agent, so it's ordinary chat; "@Big Al hi" starts an agent's name, so it isn't.
        if (run.stream().noneMatch(a -> candidates().stream().anyMatch(c -> c.name.equalsIgnoreCase(a.name)) || longer(a) != null && !player(a)))
            return new Resolved(List.of(), message, null);
        List<Candidate> found = new ArrayList<>();
        int end = 0;
        for (var address : run) {
            var named = named(address, candidates());
            // "@Hazel @Steve needs wood" tells Hazel about a player; "@Steve @Hazel" would leave Hazel out.
            if (named.isEmpty() && player(address)) {
                if (!found.isEmpty()) break;
                return refused("Mention the agents first, then " + address.name + ".");
            }
            if (named.size() != 1)
                return refused(named.isEmpty() ? "No agent here is called " + address.name + "." + hint(address) : "Several agents are called " + address.name + ". Use Tab to choose one.");
            if (found.stream().noneMatch(c -> c.id().equals(named.getFirst().id()))) found.add(named.getFirst());
            end = nextWord(message, address.end);
        }
        String body = message.substring(end).trim();
        if (body.isBlank()) return refused("Add a message after the agent mention.");
        for (var candidate : found) {
            String problem = problem(candidate, found, body);
            if (problem != null) return refused(problem);
        }
        return new Resolved(found, body, null);
    }

    /** An agent whose name has more words and starts with the mention's, as "Big Al" does "@Big", or null. */
    private Candidate longer(Address address) {
        if (!address.qualifier.isEmpty()) return null;
        String start = address.name.toLowerCase(Locale.ROOT) + " ";
        return candidates().stream().filter(c -> c.name.toLowerCase(Locale.ROOT).startsWith(start)).findFirst().orElse(null);
    }

    /** How to reach that agent instead, or blank. */
    private String hint(Address address) {
        var longer = longer(address);
        return longer == null ? "" : " For " + longer.name + ", type " + longer.token + ".";
    }

    /** The agents a mention could mean. */
    private static List<Candidate> named(Address address, List<Candidate> agents) {
        var found = agents.stream().filter(c -> c.name.equalsIgnoreCase(address.name)).toList();
        if (!address.qualifier.isEmpty()) {
            var owned = found.stream().filter(c -> c.owner.equalsIgnoreCase(address.qualifier)).toList();
            return !owned.isEmpty() ? owned : found.stream().filter(c -> c.id().startsWith(address.qualifier)).toList();
        }
        // A plain name means your own agent of that name before anyone else's.
        var mine = found.stream().filter(c -> c.other == null).toList();
        return found.size() > 1 && mine.size() == 1 ? mine : found;
    }

    private static Resolved refused(String problem) { return new Resolved(List.of(), "", problem); }

    /** What an agent is given: the message, and which other agents it went to. */
    private static String given(Candidate to, List<Candidate> all, String body) {
        var others = all.stream().filter(c -> !c.id().equals(to.id())).map(c -> c.name).toList();
        if (others.isEmpty()) return body;
        String names = others.size() == 1 ? "the agent " + others.getFirst()
            : "the agents " + String.join(", ", others.subList(0, others.size() - 1)) + " and " + others.getLast();
        // Another player's agent is given it after "<player> says:".
        return (to.other == null ? "Your player said this to you" : "To you") + " and also to " + names + ", who will answer separately: " + body;
    }

    /** Why this agent won't take this, or null; your own do once they have spawned. */
    private static String problem(Candidate candidate, List<Candidate> all, String body) {
        var other = candidate.other;
        if (candidate.ghost && SpawnGhost.standing() == null) return candidate.name + " is still spawning. Try again in a moment.";
        if (other == null) return null;
        if (!other.takesMessages()) return refusal(other, candidate.name);
        // Saying who else it went to takes some of the room.
        String text = given(candidate, all, body);
        int room = OTHERS_LIMIT - (text.length() - body.length());
        return plain(text).length() > OTHERS_LIMIT ? "Other players' agents take at most " + room + " characters here." : null;
    }

    /** As the world takes a message for another player's agent: one line of plain text. */
    private static String plain(String text) { return text.replaceAll("[\\p{Cntrl}\\s]+", " ").replace("§", "").strip(); }

    /** Why another player's agent won't answer you. */
    private static String refusal(Other other, String name) {
        if (Boolean.FALSE.equals(other.hearsYou())) return other.who(true) + "'s agents don't hear other players.";
        return name + " doesn't answer other players.";
    }

    /** Why the host turned a message away, from what its owner lets you now, which may differ from when you sent it. */
    private static String refused(AgentService current, Candidate candidate) {
        var tag = current.others().get(UUID.fromString(candidate.id()));
        return refusal(tag == null ? candidate.other : Other.of(tag), candidate.name);
    }

    /** Spoken words for your agents, said in chat as their mentions. */
    void say(List<String> agentIds, String body) {
        var current = service.get();
        if (current == null) return;
        var to = agentIds.stream().flatMap(id -> candidates(current).stream().filter(c -> c.id().equals(id)).limit(1)).toList();
        if (to.isEmpty()) { error("That agent is no longer in this world.", body); return; }
        if (to.size() < agentIds.size()) error(agentIds.size() - to.size() == 1 ? "One of the agents you spoke to is no longer in this world."
            : "Some of the agents you spoke to are no longer in this world.");
        deliver(current, to, body);
        chat(mentions(to) + plain(body));
    }

    /**
     * What you said to an agent out loud, in chat as its mention: for everyone, or only for you when you don't talk with
     * players. The agent has it already.
     */
    void said(String agentId, String body) {
        String mention = mention(agentId);
        if (mention == null) return;
        if (TooManyAgentsClientSettings.get().playerVoices()) chat(mention + " " + plain(body));
        else echo(mention, JsonState.text(service.get().snapshot(agentId), "projectColor"), plain(body));
    }

    /** Says it in public chat, where the agents it mentions aren't sent it again. */
    private void chat(String line) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        speaking = true;
        try { player.connection.sendChat(StringUtil.trimChatMessage(line)); }
        finally { speaking = false; }
    }

    /** How this agent is mentioned in chat, or null when it isn't in this world. */
    String mention(String agentId) {
        var current = service.get();
        if (current == null) return null;
        return candidates(current).stream().filter(c -> c.id().equals(agentId)).map(c -> c.token).findFirst().orElse(null);
    }

    private static String mentions(List<Candidate> to) {
        return to.stream().map(c -> c.token + " ").collect(java.util.stream.Collectors.joining());
    }

    /** Gives each agent what was said to it; the chat line itself goes out as any other. */
    private static void deliver(AgentService current, List<Candidate> to, String body) {
        var client = Minecraft.getInstance();
        for (var candidate : to) {
            String text = given(candidate, to, body);
            var here = candidate.ghost ? SpawnGhost.wake(SpawnGhost.placement()) : CompletableFuture.completedFuture(candidate.id());
            // Only a mention it got is answered in chat, for everyone.
            var sent = candidate.other != null ? current.tell(candidate.id(), plain(text))
                : here.thenCompose(id -> current.sendMention(id, text).thenApply(done -> { AgentReplies.mentioned(id); return true; }));
            sent.whenComplete((taken, failure) -> client.execute(() -> {
                if (failure != null) error(candidate.name + " didn't get it: " + toomanyagents.ui.Errors.sentence(failure));
                else if (!taken) error(refused(current, candidate));
            }));
        }
    }

    /** A line in your own chat only, as if you had said it. */
    static void echo(String token, String projectColor, String body) {
        var client = Minecraft.getInstance();
        // The answer can come after this player left the world.
        if (client.player == null) return;
        client.gui.hud.getChat().addClientSystemMessage(Component.translatable("chat.type.text",
            client.player.getDisplayName(), ProjectColor.tint(token, projectColor).append(" " + body)));
    }

    static void error(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) Compat.tell(player, Component.literal(message), false);
    }

    /** A message that didn't go, then what was said: clicking it puts it back in the chat box. */
    private static void error(String message, String said) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        MutableComponent line = Component.literal(message + " You said: ");
        line.append(Component.literal(said).withStyle(style -> style.withColor(ChatFormatting.GRAY).withUnderlined(true)
            .withClickEvent(Compat.suggest(said))
            .withHoverEvent(Compat.showText(Component.literal("Put it back in the chat box")))));
        Compat.tell(player, line, false);
    }

    /** How to address the agent in this body in chat, or null when it isn't one you can see. */
    String mention(UUID body) {
        var current = service.get();
        if (current == null) return null;
        return candidates(current).stream().filter(c -> c.other != null && c.id().equals(body.toString())).map(c -> c.token).findFirst().orElse(null);
    }

    /** The live popup, for diagnostics driving the actual vanilla screen. */
    JsonObject diagnostics(Screen screen) {
        var result = new JsonObject();
        if (!active(screen)) return result;
        var edit = input(screen);
        if (edit != null) refresh(edit);
        var suggestions = new JsonArray();
        for (var candidate : matches) {
            var entry = new JsonObject();
            entry.addProperty("agentId", candidate.id());
            entry.addProperty("mention", candidate.token);
            entry.addProperty("row", row(candidate).getString());
            suggestions.add(entry);
        }
        result.add("suggestions", suggestions);
        result.addProperty("selected", selected);
        return result;
    }
}
