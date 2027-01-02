package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.multiplayer.chat.GuiMessage;
//? if >=26.1
import net.minecraft.client.multiplayer.chat.GuiMessageSource;
import net.minecraft.client.multiplayer.chat.GuiMessageTag;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import toomanyagents.ProjectColor;

/**
 * Your own agents' lines in Minecraft's chat, which only you see. A bar in the project's color marks each one, a shade
 * apart from the line before it. The agent's name, in angle brackets like a player's, opens its chat. A reply cut short ends in [more]; a question or
 * approval carries its choices as gold buttons, and once answered the line goes quiet and, when it was answered in
 * this game, says what you chose.
 */
public final class AgentChatLines {
    // As long as chat shows a line before fading it, in milliseconds and in the GUI ticks chat counts in.
    static final long SHOWN_MS = 10_000;
    private static final int SHOWN_TICKS = 200;
    // A reply shown whole counts as read once it has been in view for most of that.
    private static final long READ_MS = 8_000;
    // How often the waiting lines are looked at.
    private static final int EVERY_TICKS = 10;
    private static final int ANSWER = 80;
    private static final Component ONLY_YOU = Component.literal("Only you see this");

    /** Who a line is from: the agent's id, name, project color, mob and its variants. */
    public record Who(String id, String name, String color, String mob, String variants) {}

    /** A line that will change: a request until it's answered, a reply until it's read. */
    private static final class Waiting {
        final Who who;
        final String text, interaction;
        final boolean more;
        // How long a reply shown whole has been in view.
        long seenMs;
        GuiMessage message;

        Waiting(Who who, String text, String interaction, boolean more) {
            this.who = who;
            this.text = text;
            this.interaction = interaction;
            this.more = more;
        }
    }

    private static final List<Waiting> waiting = new ArrayList<>();
    private static boolean shaded;
    private static int ticks;

    private AgentChatLines() {}

    /** What an agent said to you: its reply, or the question or approval with this interaction id. Client thread. */
    public static void said(AgentUiAccess access, Who who, String text, boolean more, String interaction) {
        settleReplies(who.id());
        text = ChatFont.shown(text);
        boolean reply = interaction.isEmpty();
        var line = from(who).append(" " + text);
        var request = reply ? null : pending(access.snapshot(who.id()), interaction);
        if (more) line.append(" ").append(more(who));
        if (request != null) line.append("\n").append(buttons(access, who, request));
        else if (reply && more) line.append(" ")
            .append(button("mark read", ChatFormatting.GRAY, "/agents read " + who.id(), "Mark " + who.name() + "'s reply read"));
        var entry = new Waiting(who, text, interaction, more);
        entry.message = add(who.color(), line);
        waiting.add(entry);
    }

    /**
     * One of your agents messaged another: "<Hazel> @Ivy message", overheard rather than said to you, so whispered. Its
     * opening is picked as a reply's is; [more] opens the recipient's chat, where the message is. Any thread.
     */
    public static void messaged(Who from, Who to, String markdown) {
        var said = toomanyagents.Speech.said("message", markdown);
        Minecraft.getInstance().execute(() -> {
            var line = from(from).append(" ").append(ProjectColor.tint("@" + to.name(), to.color()).withStyle(style -> opens(style, to)));
            if (!said.text().isEmpty()) line.append(Component.literal(" " + ChatFont.shown(said.text())).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
            if (said.more() || said.text().isEmpty()) line.append(" ").append(more(to));
            add(from.color(), line);
        });
    }

    /** An agent stopped with an error. Client thread. */
    public static void stopped(Who who, String error) {
        add(who.color(), from(who).append(Component.literal(" " + (error.isBlank() ? "Stopped with an error." : Errors.sentence(error))).withStyle(ChatFormatting.RED)));
    }

    /** Quiets the lines whose request was answered or whose reply was read, wherever that was done. */
    public static void tick(AgentUiAccess access) {
        if (waiting.isEmpty() || ticks++ % EVERY_TICKS != 0) return;
        var mc = Minecraft.getInstance();
        var chat = mc.gui.hud.getChat();
        // Open chat shows every line. Otherwise chat shows a line until it fades, and not behind another screen, with
        // chat or the HUD hidden, or with the window away.
        boolean open = mc.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen;
        boolean showing = mc.isWindowActive() && !mc.gui.hud.isHidden() && (open || mc.gui.screen() == null)
            && mc.options.chatVisibility().get() != net.minecraft.world.entity.player.ChatVisiblity.HIDDEN;
        for (var each = waiting.iterator(); each.hasNext();) {
            var line = each.next();
            var agent = access.snapshot(line.who.id());
            if (line.interaction.isEmpty()) {
                if (AgentModels.unread(agent)) {
                    if (line.more) continue;
                    if (showing && (open || guiTicks() - line.message.addedTime() < SHOWN_TICKS)) line.seenMs += EVERY_TICKS * 50;
                    if (line.seenMs < READ_MS) continue;
                    access.markRead(line.who.id(), 0);
                }
                quiet(line);
            } else {
                if (pending(agent, line.interaction) != null || AgentRequest.answering(line.interaction)) continue;
                String answer = AgentRequest.answered(line.interaction);
                if (answer.length() > ANSWER) answer = answer.substring(0, ANSWER - 1) + "…";
                replace(line, from(line.who).append(Component.literal(" " + line.text + (answer.isEmpty() ? "" : " → " + ChatFont.shown(answer))).withStyle(ChatFormatting.GRAY)));
            }
            each.remove();
        }
        // Lines the chat no longer keeps.
        waiting.removeIf(line -> chat.allMessages.stream().noneMatch(message -> message == line.message));
    }

    /** Leaving the world clears its chat. */
    public static void clear() { waiting.clear(); }

    /**
     * Picks a request's choice by its place among them, if the request still waits. Returns whether the answer is now
     * to be written, as after Other.
     */
    public static boolean pick(AgentUiAccess access, String agentId, String interaction, int choice) {
        var agent = access.snapshot(agentId);
        var asked = pending(agent, interaction);
        if (asked == null) return false;
        var request = request(access, agentId, AgentModels.text(agent, "name"), asked);
        var choices = request.choices();
        if (choice >= choices.size()) return false;
        request.pick(choices.get(choice));
        return request.writing();
    }

    private static AgentRequest request(AgentUiAccess access, String agentId, String name, JsonObject interaction) {
        return AgentRequest.of(interaction, (asked, resolution) -> AgentInteractions.respond(access, agentId, asked, resolution)
            .whenComplete((unused, failure) -> {
                if (failure != null) Minecraft.getInstance().execute(() -> Minecraft.getInstance().gui.hud.getChat().addClientSystemMessage(
                    Component.literal("Could not answer " + name + ": " + Errors.sentence(failure)).withStyle(ChatFormatting.GRAY)));
            }), () -> {});
    }

    /** A click answers an approval, or a lone question with one choice to make; anything else is answered in the agent's composer. */
    private static MutableComponent buttons(AgentUiAccess access, Who who, JsonObject interaction) {
        var request = request(access, who.id(), who.name(), interaction);
        var row = Component.empty();
        if (!request.oneClick()) return row.append(button("Answer", ChatFormatting.GOLD, "/agents answer " + who.id(), "Answer in " + who.name() + "'s chat"));
        var choices = request.choices();
        String id = AgentModels.text(interaction, "id");
        for (int i = 0; i < choices.size(); i++) {
            var choice = choices.get(i);
            // Other is written: picking it opens the agent's composer on the answer.
            boolean other = request.question() != null && i == choices.size() - 1 && choice.label().equals("Other");
            if (i > 0) row.append(" ");
            row.append(button(choice.label(), other ? ChatFormatting.GRAY : ChatFormatting.GOLD, "/agents pick " + who.id() + " " + i + " " + id, choice.description()));
        }
        return row;
    }

    /** A line that starts with the agent's name. What follows is plain, not the name's color or its click. */
    private static MutableComponent from(Who who) { return Component.empty().append(name(who)); }

    /** The agent's name as the game writes a speaker's, with its face, in its project's color; a click opens its chat. */
    private static MutableComponent name(Who who) {
        var face = toomanyagents.TooManyAgentsClientSettings.get().headsInChat() ? toomanyagents.MobFaces.glyph(who.mob(), who.variants()) : Component.empty();
        return ProjectColor.tint("<", who.color()).append(face).append(who.name() + ">")
            .withStyle(style -> opens(style, who));
    }

    private static MutableComponent more(Who who) {
        return Component.literal("[more]").withStyle(style -> opens(style.withColor(ChatFormatting.GRAY), who));
    }

    private static net.minecraft.network.chat.Style opens(net.minecraft.network.chat.Style style, Who who) {
        return style.withClickEvent(toomanyagents.Compat.run("/agents open " + who.id()))
            .withHoverEvent(toomanyagents.Compat.showText(Component.literal("Open " + who.name() + "'s chat")));
    }

    private static MutableComponent button(String label, ChatFormatting color, String command, String hint) {
        return Component.literal("[" + ChatFont.shown(label) + "]").withStyle(style -> {
            var clicks = style.withColor(color).withClickEvent(toomanyagents.Compat.run(command));
            return hint.isBlank() ? clicks : clicks.withHoverEvent(toomanyagents.Compat.showText(Component.literal(ChatFont.shown(hint))));
        });
    }

    /** The agent's request with this id, while it still waits on you. */
    private static JsonObject pending(JsonObject agent, String interaction) {
        for (var value : AgentModels.interactions(agent)) {
            var item = value.getAsJsonObject();
            String status = AgentModels.text(item, "status");
            if (AgentModels.text(item, "id").equals(interaction) && (status.equals("pending") || status.equals("resolving"))) return item;
        }
        return null;
    }

    /** A newer line from an agent leaves its earlier replies as they are, without their own mark read. */
    private static void settleReplies(String agentId) {
        waiting.removeIf(line -> {
            if (!line.who.id().equals(agentId) || !line.interaction.isEmpty()) return false;
            quiet(line);
            return true;
        });
    }

    /** A long reply keeps its [more], without its mark read. */
    private static void quiet(Waiting line) {
        if (line.more) replace(line, from(line.who).append(" " + line.text + " ").append(more(line.who)));
    }

    private static GuiMessage add(String color, Component line) {
        var chat = Minecraft.getInstance().gui.hud.getChat();
        // Every other line a shade darker, so two from one project don't run together.
        shaded = !shaded;
        int rgb = ProjectColor.rgb(color);
        if (shaded) rgb = ProjectColor.lerp(0.3F, 0xFF000000 | rgb, 0xFF000000) & 0xFFFFFF;
        //? if >=26.1 {
        chat.addMessage(line, null, GuiMessageSource.SYSTEM_CLIENT, new GuiMessageTag(rgb, null, ONLY_YOU, "Agent"));
        //?} else
        //chat.addMessage(line, null, new GuiMessageTag(rgb, null, ONLY_YOU, "Agent"));
        return chat.allMessages.getFirst();
    }

    /** Your own line as chat writes it: your name, then the agents it is to and your words. */
    public static Component yours(List<? extends Component> to, Component words) {
        var said = Component.empty();
        for (var each : to) said.append(each).append(" ");
        return Component.translatable("chat.type.text", Minecraft.getInstance().player.getDisplayName(), said.append(words));
    }

    /**
     * The player's own line as they talk with an agent or dictate: it fills in where it stands, last in chat whatever
     * else is said meanwhile, and doesn't fade until it is said for real. Null takes it away.
     */
    public static void filling(Component content) {
        if (content == null && filling == null) return;
        var chat = Minecraft.getInstance().gui.hud.getChat();
        int at = filling == null ? -1 : chat.allMessages.indexOf(filling), now = guiTicks();
        if (content == null) {
            if (at >= 0) {
                var before = place(chat, at);
                chat.allMessages.remove(at);
                refresh(chat, before, -1);
            }
            filling = null;
        } else if (at < 0) {
            //? if >=26.1 {
            chat.addMessage(content, null, GuiMessageSource.SYSTEM_CLIENT, null);
            //?} else
            //chat.addMessage(content, null, null);
            filling = chat.allMessages.getFirst();
            filledAt = now;
        } else if (now - filledAt >= REFILL_TICKS && (at > 0 || !filling.content().equals(content) || now - filling.addedTime() >= SHOWN_TICKS / 2)) {
            // Laying chat out again takes a while, so it's done every few ticks at most.
            var before = place(chat, at);
            chat.allMessages.remove(at);
            filling = rewritten(filling, now, content);
            chat.allMessages.addFirst(filling);
            filledAt = now;
            refresh(chat, before, 0);
        }
    }
    private static GuiMessage filling;
    private static int filledAt;
    private static final int REFILL_TICKS = 3;

    private static int guiTicks() { return Minecraft.getInstance().gui/*? if >=26.2 {*/.hud/*?}*/.getGuiTicks(); }

    /** A chat line with other content, as if added at this tick. */
    private static GuiMessage rewritten(GuiMessage message, int addedTime, Component content) {
        //? if >=26.1 {
        return new GuiMessage(addedTime, content, null, message.source(), message.tag());
        //?} else
        //return new GuiMessage(addedTime, content, null, message.tag());
    }

    /** Where a message's lines are in chat as it is laid out: how many lines are newer than its own, and how many it takes. */
    private record Place(int newer, int lines) {
        /** How many of its lines are below what a chat scrolled up this far shows. */
        int below(int scrolled) { return newer < scrolled ? lines : 0; }
    }

    /** The place of the message this far from the newest. */
    private static Place place(net.minecraft.client.gui.components.ChatComponent chat, int index) {
        int message = -1, newer = 0, lines = 0;
        // Newest line first, and a message's last line, which comes first here, is marked as its end.
        for (var line : chat.trimmedMessages) {
            if (line.endOfEntry()) message++;
            if (message < index) newer++;
            else if (message == index) lines++;
            else break;
        }
        return new Place(newer, lines);
    }

    /**
     * Lays chat out again after a message changed, moved or left: before is where it was, after how far from the newest
     * it is now, below zero when it left. An open chat that is scrolled up stays where it was, which is by as many lines
     * as there now are below what it shows. Chat keeps a hundred lines, so their number alone doesn't tell.
     */
    private static void refresh(net.minecraft.client.gui.components.ChatComponent chat, Place before, int after) {
        int scrolled = chat.chatScrollbarPos;
        // Chat scrolls a line for every line it adds while scrolled up, so it lays out unscrolled and scrolls back after.
        chat.chatScrollbarPos = 0;
        chat.refreshTrimmedMessages();
        if (scrolled == 0) return;
        chat.chatScrollbarPos = Math.max(0, scrolled + (after < 0 ? 0 : place(chat, after).below(scrolled)) - before.below(scrolled));
        chat.scrollChat(0);
    }

    /** Changes a line where it stands, keeping its bar and its age. */
    private static void replace(Waiting line, Component content) {
        var chat = Minecraft.getInstance().gui.hud.getChat();
        for (int i = 0; i < chat.allMessages.size(); i++) {
            if (chat.allMessages.get(i) != line.message) continue;
            var before = place(chat, i);
            chat.allMessages.set(i, rewritten(line.message, line.message.addedTime(), content));
            refresh(chat, before, i);
            return;
        }
    }
}
