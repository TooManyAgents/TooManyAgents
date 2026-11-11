package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.TooManyAgentsClient;
import toomanyagents.TooManyAgentsClientSettings;

/** The other players in this world as this client names them: who hosts it, whose a thing is, and what your agents take from each. */
public final class Players {
    /** What your agents take from another player, saved as none, talk or direct. word is how /agents listen names it. */
    public enum Listen {
        NONE("none", "not-heard", "Not heard", "their chat never reaches your agents, and they don't see your agents speak"),
        TALK("talk", "heard", "Heard", "your agents hear their chat, and they see your agents speak"),
        DIRECT("direct", "message", "Can message", "they can also @mention your agents to message them; each message starts a turn on your BB, billed to you");

        public final String id, word, label, means;
        Listen(String id, String word, String label, String means) { this.id = id; this.word = word; this.label = label; this.means = means; }

        public static Listen of(String id) {
            for (var level : values()) if (level.id.equals(id)) return level;
            return NONE;
        }

        /** Every level and what it does, for a setting's description. */
        public static String summary() {
            var parts = new ArrayList<String>();
            for (var level : values()) parts.add(level.label + " - " + level.means + ".");
            return String.join(" ", parts);
        }
    }

    /** A player your agents could listen to: in this world now, or set before. */
    public record Known(UUID id, String name, boolean online) {}

    // Players already seen this world session, so each is announced once; empty until the world has answered.
    private static final Set<UUID> seen = new HashSet<>();
    private static boolean began;

    private Players() {}

    public static void register() { NeoForge.EVENT_BUS.addListener(Players::tick); }

    /** Whether this client joined another player's world rather than hosting its own. */
    public static boolean guest() {
        var client = Minecraft.getInstance();
        return client.level != null && !client.hasSingleplayerServer();
    }

    /** The name of the player whose world this is, or unknown when the world doesn't say. */
    public static String host(String unknown) {
        String name = TooManyAgentsClient.hostName();
        return name.isBlank() ? unknown : name;
    }

    /** "alpha's world", or "this server" on one no player hosts, or "the host's world" before the world says. */
    public static String hostsWorld() { return hostsWorld(false); }

    /** hostsWorld, to start a sentence when start: the host's name keeps its case. */
    public static String hostsWorld(boolean start) {
        String name = TooManyAgentsClient.hostName();
        if (!name.isBlank()) return name + "'s world";
        return TooManyAgentsClient.worldInfo().has("id") ? (start ? "This server" : "this server") : (start ? "The host's world" : "the host's world");
    }

    /** "Set by alpha", or "Set by the server" when no player hosts it: the caption for a setting only the host changes. */
    public static String setByHost() { return "Set by " + host("the server"); }

    /**
     * Whose a published station or ward row is: null when it's this player's, otherwise its owner's name. A row with no owner
     * is the world's owner's (Stations.owner). Compared with this player's in-world id, which an offline-mode server makes
     * differ from their account's.
     */
    public static String owner(JsonObject row) {
        String recorded = AgentModels.text(row, "owner");
        var owner = recorded.isBlank() ? TooManyAgentsClient.worldOwner() : java.util.UUID.fromString(recorded);
        var player = Minecraft.getInstance().player;
        if (player != null && player.getUUID().equals(owner)) return null;
        String name = AgentModels.text(row, "ownerName");
        if (!name.isBlank()) return name;
        return owner == null ? "no one" : "another player";
    }

    /** Whether a published station or ward row is no one's: it records no owner, and the world has none. */
    public static boolean ownerless(JsonObject row) {
        return AgentModels.text(row, "owner").isBlank() && TooManyAgentsClient.worldOwner() == null;
    }

    /** Other players in this world now, then those you set a level for before, by name. */
    public static List<Known> known() {
        var client = Minecraft.getInstance();
        // The player list is the client thread's; settings are also read for agents, from another thread.
        if (!client.isSameThread()) return client.submit(Players::known).join();
        var self = client.player == null ? null : client.player.getUUID();
        var result = new LinkedHashMap<UUID, Known>();
        var connection = client.getConnection();
        if (connection != null) for (var info : connection.getOnlinePlayers()) {
            var profile = info.getProfile();
            if (!profile.getId().equals(self)) result.put(profile.getId(), new Known(profile.getId(), profile.getName(), true));
        }
        TooManyAgentsClientSettings.get().listenPlayers().forEach((id, name) -> {
            if (!id.equals(self) && !name.isBlank()) result.putIfAbsent(id, new Known(id, name, false));
        });
        return result.values().stream().sorted(Comparator.comparing(k -> k.name().toLowerCase(Locale.ROOT))).toList();
    }

    /** /agents listen <player> <not-heard|heard|message>: what your agents take from a player, as in the settings. */
    public static LiteralArgumentBuilder<CommandSourceStack> listenCommand() {
        return Commands.literal("listen").then(Commands.argument("player", StringArgumentType.word())
            .suggests((context, builder) -> SharedSuggestionProvider.suggest(known().stream().map(Known::name), builder))
            .then(Commands.argument("level", StringArgumentType.word())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(java.util.Arrays.stream(Listen.values()).map(l -> l.word), builder))
                .executes(context -> {
                    listen(StringArgumentType.getString(context, "player"), StringArgumentType.getString(context, "level"));
                    return 1;
                })));
    }

    private static void listen(String name, String word) {
        var client = Minecraft.getInstance();
        if (client.player == null) return;
        var level = java.util.Arrays.stream(Listen.values()).filter(l -> l.word.equalsIgnoreCase(word)).findFirst().orElse(null);
        if (level == null) { say(Component.literal("Choose not-heard, heard or message.")); return; }
        if (name.equalsIgnoreCase(client.player.getGameProfile().getName())) { say(Component.literal("Your agents always hear you.")); return; }
        var player = known().stream().filter(k -> k.name().equalsIgnoreCase(name)).findFirst().orElse(null);
        if (player == null) { say(Component.literal("No player called " + name + " is here or was set before.")); return; }
        TooManyAgentsClientSettings.get().setListens(player.id(), player.name(), level.id);
        say(Component.literal(switch (level) {
            case NONE -> "Your agents don't hear " + player.name() + " now.";
            case TALK -> "Your agents hear " + player.name() + " now, and " + player.name() + " sees them speak.";
            case DIRECT -> player.name() + " can message your agents now. Each message starts a turn on your BB.";
        }).withStyle(ChatFormatting.GRAY));
    }

    /** Once per player per world session: who is here that your agents don't hear yet, with the two ways to let them. */
    private static void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        if (client.level == null || client.getConnection() == null) { seen.clear(); began = false; return; }
        if (client.player == null || !TooManyAgentsClient.inWorld()) return;
        var settings = TooManyAgentsClientSettings.get().listenPlayers();
        for (var info : client.getConnection().getOnlinePlayers()) {
            var profile = info.getProfile();
            if (profile.getId().equals(client.player.getUUID()) || !seen.add(profile.getId()) || settings.containsKey(profile.getId())) continue;
            say(joined(profile.getName(), began));
        }
        began = true;
    }

    private static Component joined(String name, boolean arrived) {
        return Component.literal(name + (arrived ? " joined" : " is here") + ". Your agents don't hear them yet. ").withStyle(ChatFormatting.GRAY)
            .append(button("Let them be heard", name, Listen.TALK, "Your agents hear " + name + "'s chat, and " + name + " sees your agents speak."))
            .append(Component.literal(" "))
            .append(button("Let them message", name, Listen.DIRECT,
                name + " can also @mention your agents to message them. Each message starts a turn on your BB, billed to you."));
    }

    private static MutableComponent button(String label, String name, Listen level, String means) {
        return Component.literal("[" + label + "]").withStyle(style -> style.withColor(ChatFormatting.GREEN)
            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/agents listen " + name + " " + level.word))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(means))));
    }

    private static void say(Component line) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(line, false);
    }
}
