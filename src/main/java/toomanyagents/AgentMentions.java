package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringUtil;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.neoforge.client.event.ClientChatEvent;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import toomanyagents.ui.OverheadAgentCards.Other;

/**
 * Mentions: "@Hazel come here" typed in vanilla chat, or spoken. The line is ordinary chat, seen by everyone, and the
 * agent it names takes it as said to it.
 */
final class AgentMentions {
    // The world refuses longer messages to another player's agent.
    private static final int OTHERS_LIMIT = 256;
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
    private int replaceEnd;
    // Our own chat line for spoken words, which were delivered already.
    private boolean speaking;
    // This tick's candidates, and the service they came from.
    private List<Candidate> built;
    private AgentService builtFor;

    /** owner: whose agent it is by name, this player's for their own. other: set for another player's agent. */
    private record Candidate(JsonObject agent, String name, String token, String owner, Other other) {
        String id() { return agent.get("id").getAsString(); }
    }
    /** qualifier: what follows # in a mention, an owner's name or the start of an id. */
    private record Address(String name, String qualifier, int end) {}
    /** A typed or spoken message and where it goes, or why it can't. */
    private record Resolved(Candidate candidate, String body, String problem) {}

    AgentMentions(Supplier<AgentService> service) {
        this.service = service;
        NeoForge.EVENT_BUS.addListener(this::opening);
        NeoForge.EVENT_BUS.addListener(this::key);
        NeoForge.EVENT_BUS.addListener(this::click);
        NeoForge.EVENT_BUS.addListener(this::render);
        NeoForge.EVENT_BUS.addListener(this::send);
        NeoForge.EVENT_BUS.addListener(this::received);
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> built = null);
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
        String me = player == null ? "" : player.getGameProfile().getName();
        List<Candidate> all = new ArrayList<>();
        for (var value : service.worldAgents()) all.add(new Candidate(value.getAsJsonObject(), name(value.getAsJsonObject()), "", me, null));
        // Other players' agents, by body; their owners decide whether they answer you.
        service.others().forEach((body, tag) -> {
            // An older host may send a row with no name, which nobody could type.
            if (tag.name() == null || tag.name().isBlank()) return;
            var agent = JsonState.object("id", body.toString(), "name", tag.name(), "projectColor", tag.projectColor());
            var other = Other.of(tag);
            all.add(new Candidate(agent, name(agent), "", other.ownerName(), other));
        });
        all.sort(Comparator.comparing(c -> c.name.toLowerCase(Locale.ROOT)));
        List<Candidate> result = new ArrayList<>();
        for (var candidate : all) {
            String token = "@" + (candidate.name.matches("[\\p{L}\\p{N}_-]+") ? candidate.name : new JsonPrimitive(candidate.name));
            var same = all.stream().filter(c -> c.name.equalsIgnoreCase(candidate.name)).toList();
            // A name several players' agents share goes by its owner's; only one player's same-named agents need ids.
            // Your own keeps its plain name: another player's agent taking it shouldn't change how you call yours.
            boolean plain = candidate.other == null && same.stream().filter(c -> c.other == null).count() == 1;
            if (same.size() > 1 && !plain) token += "#" + (!candidate.owner.isBlank()
                && same.stream().filter(c -> c.owner.equalsIgnoreCase(candidate.owner)).count() == 1 ? candidate.owner : idPrefix(candidate.id(), all));
            result.add(new Candidate(candidate.agent, candidate.name, token, candidate.owner, candidate.other));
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
        return agent.get("name").getAsString().trim().replaceAll("\\s+", " ");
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
        if (value.equals(dismissedValue) || cursor < 1 || !value.startsWith("@")) return;
        Address address = address(value);
        int end = address == null ? value.length() : address.end;
        if (cursor > end) return;
        String prefix = value.substring(1, cursor);
        if (!prefix.startsWith("\"") && prefix.chars().anyMatch(Character::isWhitespace)) return;
        String partial = prefix.startsWith("\"") ? prefix.substring(1) : prefix;
        String lowered = partial.toLowerCase(Locale.ROOT);
        matches = candidates().stream().filter(c -> c.name.toLowerCase(Locale.ROOT).startsWith(lowered)
            || c.token.substring(1).toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))).toList();
        replaceEnd = end;
    }

    private void key(ScreenEvent.KeyPressed.Pre event) {
        if (!active(event.getScreen())) return;
        var edit = input(event.getScreen());
        if (edit == null) return;
        refresh(edit);
        int key = event.getKeyCode();
        if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && edit.getValue().startsWith("@") && !toPlayer(edit.getValue().trim())) {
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
            if (key == GLFW.GLFW_KEY_TAB && edit.getValue().startsWith("@")
                && edit.getCursorPosition() <= mentionEnd(edit.getValue())) event.setCanceled(true);
            return;
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            if (completedValue != null) selected = Math.floorMod(selected + ((event.getModifiers() & GLFW.GLFW_MOD_SHIFT) != 0 ? -1 : 1), matches.size());
            complete(edit);
        } else if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
            selected = Math.floorMod(selected + (key == GLFW.GLFW_KEY_UP ? -1 : 1), matches.size());
        } else if (key == GLFW.GLFW_KEY_ESCAPE) {
            dismissedValue = edit.getValue();
            completedValue = null;
            matches = List.of();
        } else return;
        event.setCanceled(true);
    }

    private void complete(EditBox edit) {
        String value = edit.getValue();
        String suffix = value.substring(Math.min(replaceEnd, value.length()));
        String token = matches.get(selected).token;
        if (!suffix.startsWith(" ")) suffix = " " + suffix;
        edit.setValue(token + suffix);
        edit.setCursorPosition(token.length() + 1);
        edit.setHighlightPos(edit.getCursorPosition());
        completedValue = edit.getValue();
        completedCursor = edit.getCursorPosition();
        replaceEnd = token.length();
        Minecraft.getInstance().getNarrator().sayNow(Component.literal(token));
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
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 300);
        graphics.fill(3, y, 3 + width, y + rows() * 12, 0xE0202020);
        for (int row = 0; row < rows(); row++) {
            int index = firstRow() + row;
            if (index == selected) graphics.fill(3, y + row * 12, 3 + width, y + (row + 1) * 12, 0xFF505050);
            var text = Language.getInstance().getVisualOrder(font.substrByWidth(row(matches.get(index)), width - 8));
            graphics.drawString(font, text, 7, y + row * 12 + 2, 0xFFE1E7DF, false);
        }
        graphics.pose().popPose();
    }

    private void click(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!active(event.getScreen()) || event.getButton() != 0) return;
        var edit = input(event.getScreen());
        if (edit == null) return;
        refresh(edit);
        if (matches.isEmpty() || event.getMouseX() < 3 || event.getMouseX() >= 3 + popupWidth()
            || event.getMouseY() < popupY() || event.getMouseY() >= popupY() + rows() * 12) return;
        selected = firstRow() + (int)(event.getMouseY() - popupY()) / 12;
        complete(edit);
        event.setCanceled(true);
    }

    private static int mentionEnd(String value) {
        Address result = address(value);
        return result == null ? value.length() : result.end;
    }

    private static Address address(String value) {
        if (!value.startsWith("@") || value.length() == 1) return null;
        int end = 1;
        String name;
        if (value.charAt(1) == '"') {
            boolean escaped = false;
            end = 2;
            for (; end < value.length(); end++) {
                char c = value.charAt(end);
                if (c == '"' && !escaped) break;
                escaped = c == '\\' && !escaped;
            }
            if (end == value.length()) return null;
            try { name = JsonParser.parseString(value.substring(1, ++end)).getAsString(); }
            catch (RuntimeException invalid) { return null; }
        } else {
            while (end < value.length() && !Character.isWhitespace(value.charAt(end)) && value.charAt(end) != '#') end++;
            name = value.substring(1, end);
        }
        String qualifier = "";
        if (end < value.length() && value.charAt(end) == '#') {
            int start = ++end;
            while (end < value.length() && !Character.isWhitespace(value.charAt(end))) end++;
            qualifier = value.substring(start, end);
            if (qualifier.isEmpty()) return null;
        }
        if (end < value.length() && !Character.isWhitespace(value.charAt(end))) return null;
        return new Address(name, qualifier, end);
    }

    private void send(ClientChatEvent event) {
        var client = Minecraft.getInstance();
        if (speaking || !active(client.screen) || !event.getMessage().startsWith("@")) return;
        // "@alpha look" to a friend is ordinary chat, unless an agent has the name.
        if (toPlayer(event.getMessage())) return;
        var resolved = resolve(event.getMessage());
        // A line that reaches no agent isn't said.
        if (resolved.problem != null) {
            event.setCanceled(true);
            error(resolved.problem, event.getMessage());
        } else deliver(openedService, resolved.candidate, resolved.body);
    }

    /** A mention in anyone's chat line takes its agent's colour. */
    private void received(ClientChatReceivedEvent.Player event) {
        var current = service.get();
        var connection = Minecraft.getInstance().getConnection();
        String text = event.getPlayerChatMessage().signedContent();
        Address address = address(text);
        var sender = connection == null ? null : connection.getPlayerInfo(event.getSender());
        if (current == null || address == null || sender == null) return;
        String mention = text.substring(0, address.end);
        var named = candidates(current).stream().filter(c -> c.name.equalsIgnoreCase(address.name)).toList();
        // A plain name is the speaker's own agent before anyone else's.
        var meant = named.stream().filter(c -> address.qualifier.isEmpty()
            ? c.owner.equalsIgnoreCase(sender.getProfile().getName()) : c.token.equalsIgnoreCase(mention)).findFirst()
            .orElse(named.size() == 1 ? named.getFirst() : null);
        if (meant != null) event.setMessage(event.getBoundChatType().decorate(
            ProjectColor.tint(mention, JsonState.text(meant.agent, "projectColor")).append(text.substring(address.end))));
    }

    /** Whether a line addresses a player by name and no agent has that name. */
    private boolean toPlayer(String message) {
        var connection = Minecraft.getInstance().getConnection();
        var address = address(message);
        return address != null && address.qualifier.isEmpty() && connection != null
            && candidates().stream().noneMatch(c -> c.name.equalsIgnoreCase(address.name))
            && connection.getOnlinePlayers().stream().anyMatch(p -> p.getProfile().getName().equalsIgnoreCase(address.name));
    }

    /** Where a typed message goes, or why it can't. */
    private Resolved resolve(String message) {
        Address address = address(message);
        if (address == null) return refused("Use Tab to complete an agent mention.");
        var found = candidates().stream().filter(c -> c.name.equalsIgnoreCase(address.name)).toList();
        if (!address.qualifier.isEmpty()) {
            var owned = found.stream().filter(c -> c.owner.equalsIgnoreCase(address.qualifier)).toList();
            found = !owned.isEmpty() ? owned : found.stream().filter(c -> c.id().startsWith(address.qualifier)).toList();
        }
        // A plain name means your own agent of that name before anyone else's.
        if (address.qualifier.isEmpty() && found.size() > 1) {
            var mine = found.stream().filter(c -> c.other == null).toList();
            if (mine.size() == 1) found = mine;
        }
        if (found.size() != 1)
            return refused(found.isEmpty() ? "No matching agent in this world. Use Tab to choose one." : "That name matches several agents. Use Tab to choose one.");
        String body = message.substring(address.end).trim();
        if (body.isBlank()) return refused("Add a message after the agent mention.");
        return checked(found.getFirst(), body);
    }

    private static Resolved refused(String problem) { return new Resolved(null, "", problem); }

    /** Whether another player's agent will answer this; your own always do. */
    private static Resolved checked(Candidate candidate, String body) {
        var other = candidate.other;
        if (other == null) return new Resolved(candidate, body, null);
        // As the world takes it: one line of plain text.
        body = body.replaceAll("[\\p{Cntrl}\\s]+", " ").replace("§", "").strip();
        String problem = !other.takesMessages() ? refusal(candidate)
            : body.length() > OTHERS_LIMIT ? "Messages to other players' agents can be up to " + OTHERS_LIMIT + " characters; this one has " + body.length() + "."
            : null;
        return new Resolved(candidate, body, problem);
    }

    /** Why another player's agent won't answer you, and who can change that. */
    private static String refusal(Candidate candidate) {
        var other = candidate.other;
        if (Boolean.FALSE.equals(other.hearsYou()))
            return other.who(true) + "'s agents don't hear other players in this world - " + other.who() + " can change it in Too Many Agents settings.";
        return candidate.name + (Boolean.TRUE.equals(other.hearsYou()) ? " hears other players but doesn't answer them" : " doesn't answer other players")
            + " - " + other.who() + " can allow it in Too Many Agents settings.";
    }

    /** Why the host turned a message away, from what its owner lets you now, which may differ from when you sent it. */
    private static String refused(AgentService current, Candidate candidate) {
        var tag = current.others().get(UUID.fromString(candidate.id()));
        var other = tag == null ? candidate.other : Other.of(tag);
        if (Boolean.FALSE.equals(other.hearsYou()))
            return other.who(true) + "'s agents don't hear other players in this world - " + other.who() + " can change it in Too Many Agents settings.";
        return candidate.name + " doesn't answer other players - " + other.who() + " can allow it in Too Many Agents settings.";
    }

    /** Spoken words for an agent, said in chat as its mention. */
    void say(String agentId, String body) {
        var current = service.get();
        if (current == null) return;
        var candidate = candidates(current).stream().filter(c -> c.id().equals(agentId)).findFirst().orElse(null);
        if (candidate == null) { error("That agent is no longer in this world.", body); return; }
        var resolved = checked(candidate, body);
        var player = Minecraft.getInstance().player;
        if (resolved.problem != null) { error(resolved.problem, candidate.token + " " + body); return; }
        deliver(current, candidate, resolved.body);
        if (player == null) return;
        speaking = true;
        try { player.connection.sendChat(StringUtil.trimChatMessage(candidate.token + " " + resolved.body.replaceAll("[\\p{Cntrl}\\s]+", " "))); }
        finally { speaking = false; }
    }

    /** Gives the agent what was said to it; the chat line itself goes out as any other. */
    private static void deliver(AgentService current, Candidate candidate, String body) {
        var client = Minecraft.getInstance();
        if (candidate.other == null) AgentReplies.mentioned(candidate.id());
        var sent = candidate.other == null ? current.sendMention(candidate.id(), body).thenApply(done -> true) : current.tell(candidate.id(), body);
        sent.whenComplete((taken, failure) -> client.execute(() -> {
            if (failure != null) error(candidate.name + " didn't get it: " + toomanyagents.ui.Errors.sentence(failure));
            else if (!taken) error(refused(current, candidate));
        }));
    }

    /** A line in your own chat only, as if you had said it. */
    static void echo(String token, String projectColor, String body) {
        var client = Minecraft.getInstance();
        // The answer can come after this player left the world.
        if (client.player == null) return;
        client.gui.getChat().addMessage(Component.translatable("chat.type.text",
            client.player.getDisplayName(), ProjectColor.tint(token, projectColor).append(" " + body)));
    }

    static void error(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.literal(message), false);
    }

    /** A message that didn't go, then what was said: clicking it puts it back in the chat box. */
    private static void error(String message, String said) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        MutableComponent line = Component.literal(message + " You said: ");
        line.append(Component.literal(said).withStyle(style -> style.withColor(ChatFormatting.GRAY).withUnderlined(true)
            .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, said))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Put it back in the chat box")))));
        player.displayClientMessage(line, false);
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
