package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import toomanyagents.ui.AgentUiAccess;
import toomanyagents.ui.Players;

/**
 * The Mod settings, as the settings screen shows them and agents read and change them: each with its label, what it does,
 * the values it takes and its default. Client thread.
 */
public final class ModSettings {
    /** The settings screen's tabs these settings appear on. */
    public enum Section { VOICE, INTERFACE, SCREENS, AGENTS, PROJECT_AGENTS, WORLD_AGENTS }

    /** A choice's value; one that can't be chosen gives its reason. */
    public record Option(String id, String label, boolean enabled, String reason) {
        Option(String id, String label) { this(id, label, true, ""); }
    }

    /** The kind of value a setting holds, as JSON: a boolean, an option's id, a number, or a list of mob types or names. */
    public sealed interface Kind {}
    public record Toggle() implements Kind {}
    public record Choice(List<Option> options) implements Kind {}
    /** A whole number from min to max in steps; shown is how it reads, such as "3 chunks". */
    public record Range(int min, int max, int step, IntFunction<String> shown) implements Kind {}
    public record Mobs() implements Kind {}
    public record Names() implements Kind {}

    /**
     * One setting. Locked says why this player can't change it here, or is blank; playerOnly settings agents can only read.
     * One that doesn't apply, such as a provider's mobs while mobs aren't chosen by provider, still holds its value.
     */
    public record Setting(String key, Section section, String label, String description, Kind kind,
                          JsonElement value, JsonElement defaultValue, String locked, boolean playerOnly, boolean applies,
                          Function<JsonElement, CompletableFuture<?>> set) {
        /** Changes it; a world's gamerule changes on its server thread, so this completes once it has. */
        public CompletableFuture<?> change(JsonElement next) { return set.apply(next); }
        Setting onlyIf(boolean applies) { return new Setting(key, section, label, description, kind, value, defaultValue, locked, playerOnly, applies, set); }
        Setting forPlayer() { return new Setting(key, section, label, description, kind, value, defaultValue, locked, true, applies, set); }
        Setting locked(String why) { return new Setting(key, section, label, description, kind, value, defaultValue, why, playerOnly, applies, set); }
    }

    private static final List<Option> PROJECT_BEHAVIORS = List.of(new Option("stand", "Stand"), new Option("wander", "Wander"),
        new Option("follow", "Follow me"), new Option("jump", "Jump"), new Option("spin", "Spin"), new Option("look", "Look at me"));
    private static final String[][] STATES = {{"idle", "Default behavior when idle"}, {"working", "When working"}, {"wants_you", "When they want you"}};

    private ModSettings() {}

    /** Every setting, in the settings screen's order. Providers are BB's, by id and display name; access is null outside a world. */
    public static List<Setting> list(AgentUiAccess access, Map<String, String> providers) {
        var all = new ArrayList<Setting>();
        chat(all);
        display(all);
        screens(all);
        voice(all);
        mobsAndNames(all, providers);
        projectAgents(all);
        worldAgents(all);
        world(all, access);
        return all;
    }

    private static void chat(List<Setting> all) {
        all.add(toggle("repliesInChat", Section.INTERFACE, "Replies in chat",
            "Show your agents' replies and questions in the game chat. Only you see this.",
            TooManyAgentsClientSettings::repliesInChat, TooManyAgentsClientSettings::setRepliesInChat));
        all.add(toggle("showAgentCommunication", Section.INTERFACE, "Agent to agent messages in chat",
            "Show private messages between agents in chat. Only you see this.",
            TooManyAgentsClientSettings::showAgentCommunication, TooManyAgentsClientSettings::setShowAgentCommunication));
        all.add(toggle("headsInChat", Section.INTERFACE, "Show agent heads in chat", "",
            TooManyAgentsClientSettings::headsInChat, TooManyAgentsClientSettings::setHeadsInChat));
        all.add(toggle("modernChatFont", Section.INTERFACE, "Smooth chat font",
            "A smooth sans-serif font in the chat interface, for easier reading.",
            TooManyAgentsClientSettings::modernChatFont, TooManyAgentsClientSettings::setModernChatFont));
        all.add(number("panelScaleStep", Section.INTERFACE, "Chat UI shrink",
            "How many steps below the game's GUI scale the chat interface draws.",
            new Range(0, TooManyAgentsClientSettings.MAX_PANEL_SCALE_STEP, 1, steps -> steps == 0 ? "Off" : steps + (steps == 1 ? " step" : " steps")),
            TooManyAgentsClientSettings::panelScaleStep, TooManyAgentsClientSettings::setPanelScaleStep));
        all.add(toggle("collapseNewChildThreads", Section.INTERFACE, "Collapse new child agents in sidebar", "",
            TooManyAgentsClientSettings::collapseNewChildThreads, TooManyAgentsClientSettings::setCollapseNewChildThreads));
    }

    private static void display(List<Setting> all) {
        all.add(toggle("agentFaces", Section.INTERFACE, "Show agent status bar while playing", "",
            TooManyAgentsClientSettings::agentFaces, TooManyAgentsClientSettings::setAgentFaces));
        all.add(choice("inventoryAgents", Section.INTERFACE, "Show agents in inventory", "",
            List.of(new Option("off", "Off"), new Option("icons", "Status bar"), new Option("full", "Full interface")), false,
            TooManyAgentsClientSettings::inventoryAgents, TooManyAgentsClientSettings::setInventoryAgents));
        all.add(toggle("agentNames", Section.INTERFACE, "Always show agent nametags (vs hover)", "",
            TooManyAgentsClientSettings::agentNames, TooManyAgentsClientSettings::setAgentNames));
        all.add(toggle("speechBubbles", Section.INTERFACE, "Agent replies above nametag", "",
            TooManyAgentsClientSettings::speechBubbles, TooManyAgentsClientSettings::setSpeechBubbles));
        all.add(toggle("stationNames", Section.INTERFACE, "Always show station nametags (vs hover)", "",
            TooManyAgentsClientSettings::stationNames, TooManyAgentsClientSettings::setStationNames));
        all.add(toggle("projectNames", Section.INTERFACE, "Always show project nametags (vs hover)", "",
            TooManyAgentsClientSettings::projectNames, TooManyAgentsClientSettings::setProjectNames));
    }

    /** Only the player decides what of their screens leaves their machine, how much, and what others' load on it. */
    private static void screens(List<Setting> all) {
        all.add(toggle("screenNames", Section.SCREENS, "Always show screen nametags (vs hover)", "",
            TooManyAgentsClientSettings::screenNames, TooManyAgentsClientSettings::setScreenNames));
        all.add(number("screenVolume", Section.SCREENS, "Screen volume", "",
            new Range(0, 100, 5, percent -> percent + "%"), TooManyAgentsClientSettings::screenVolume, TooManyAgentsClientSettings::setScreenVolume));
        all.add(choice("screenDetail", Section.SCREENS, "Screen detail", "",
            List.of(new Option("low", "Low"), new Option("medium", "Medium"), new Option("high", "High")), false,
            TooManyAgentsClientSettings::screenDetail, TooManyAgentsClientSettings::setScreenDetail));
        boolean sharing = TooManyAgentsClientSettings.get().shareScreens();
        all.add(setting("shareScreens", Section.SCREENS, "Enable screen sharing (multiplayer)",
            "Enables a share key on your screens to let others nearby load the same page or stream yours live.",
            new Toggle(), true, s -> new JsonPrimitive(s.shareScreens()), (s, v) -> s.setShareScreens(v.getAsBoolean())));
        all.add(needsSharing(sharing, setting("loadSharedPages", Section.SCREENS, "Load pages others share (multiplayer)", "",
            new Toggle(), true, s -> new JsonPrimitive(s.loadSharedPages()), (s, v) -> s.setLoadSharedPages(v.getAsBoolean()))));
        all.add(needsSharing(sharing, setting("shareQuality", Section.SCREENS, "Sharing quality (multiplayer)", "",
            new Choice(List.of(new Option("low", "Low"), new Option("normal", "Normal"), new Option("high", "High"))), true,
            s -> new JsonPrimitive(s.shareQuality()), (s, v) -> s.setShareQuality(v.getAsString()))));
    }

    /** Whether you spawn this kind of agent: one kind always stays on. Agents you already have keep working either way. */
    private static Setting spawns(boolean world) {
        String kind = world ? "world" : "project";
        var s = setting(kind + "Spawns", world ? Section.WORLD_AGENTS : Section.PROJECT_AGENTS, "Enable spawning " + kind + " agents", "",
            new Toggle(), true, settings -> new JsonPrimitive(settings.spawns(world)), (settings, v) -> settings.setSpawns(world, v.getAsBoolean()));
        return TooManyAgentsClientSettings.get().spawns(!world) ? s : s.locked("Turn on " + (world ? "project" : "world") + " agents to turn this off.");
    }

    /** A sharing setting, locked while Screen sharing is off. */
    private static Setting needsSharing(boolean sharing, Setting s) {
        return sharing ? s : s.locked("Turn on screen sharing to use this.");
    }

    private static void worldAgents(List<Setting> all) {
        all.add(spawns(true));
        all.add(choice("worldBehavior", Section.WORLD_AGENTS, "Default behavior when idle", "",
            List.of(new Option("stand", "Stand"), new Option("wander", "Wander"), new Option("follow", "Follow me")), false,
            TooManyAgentsClientSettings::worldBehavior, TooManyAgentsClientSettings::setWorldBehavior));
        // Modes above the player's own are greyed out; the saved one shows by its name even where it can't be chosen.
        var cap = TooManyAgentsClient.modeCap();
        var modes = new ArrayList<Option>();
        modes.add(new Option("world", "Match world"));
        for (var mode : BodySettings.Mode.values())
            if (BodySettings.pickable(cap).contains(mode) || mode.id.equals(TooManyAgentsClientSettings.get().worldMode()))
                modes.add(new Option(mode.id, mode.label, !mode.above(cap), mode.above(cap) ? BodySettings.aboveOwnMode(cap) : ""));
        all.add(choice("worldMode", Section.WORLD_AGENTS, "Game mode", "Gamemasters can create and load resource and data packs.", modes, true,
            TooManyAgentsClientSettings::worldMode, TooManyAgentsClientSettings::setWorldMode));
        all.add(setting("reflexes", Section.WORLD_AGENTS, "Agent reflexes",
            "Fills in some gaps models are bad at, like treading water and choosing whether it wants to automatically flee or fight when attacked. Turn off to make them rawdog it.",
            new Toggle(), true, s -> new JsonPrimitive(s.reflexes()), (s, v) -> s.setReflexes(v.getAsBoolean())));
        all.add(setting("keepGoing", Section.WORLD_AGENTS, "Keep going mode on by default",
            "Keep going mode gives automatic nudges to finish what agents are doing. Helps with lazy models but uses more tokens.",
            new Toggle(), true, s -> new JsonPrimitive(s.keepGoing()), (s, v) -> s.setKeepGoing(v.getAsBoolean())));
    }

    private static void projectAgents(List<Setting> all) {
        all.add(spawns(false));
        for (String[] state : STATES)
            all.add(setting("behaviors." + state[0], Section.PROJECT_AGENTS, state[1], "",
                new Choice(PROJECT_BEHAVIORS), false, s -> new JsonPrimitive(behavior(s.behaviors(), state[0])), (s, v) -> {
                    var behaviors = s.behaviors();
                    // Standing is no behavior.
                    if (v.getAsString().equals("stand")) behaviors.remove(state[0]);
                    else {
                        var behavior = new JsonObject();
                        behavior.addProperty("type", v.getAsString());
                        if (v.getAsString().equals("look")) behavior.addProperty("target", "player");
                        behaviors.add(state[0], behavior);
                    }
                    s.setBehaviors(behaviors);
                }));
    }

    /**
     * Talking with agents. What they sound like and how much they tell you is Mouthpiece's to set, in BB. Only the player
     * decides what their microphone hears, when, and who hears it.
     */
    private static void voice(List<Setting> all) {
        // Without Mouthpiece and other players, nothing hears or plays a voice.
        boolean used = Calls.used();
        var microphones = new ArrayList<>(List.of(new Option("", "System default")));
        var connected = toomanyagents.audio.Microphones.names();
        connected.forEach(name -> microphones.add(new Option(name, name)));
        String chosen = TooManyAgentsClientSettings.get().microphone();
        if (!chosen.isEmpty() && !connected.contains(chosen)) microphones.add(new Option(chosen, chosen + " (not connected)"));
        all.add(choice("microphone", Section.VOICE, "Microphone", "",
            microphones, true, TooManyAgentsClientSettings::microphone, TooManyAgentsClientSettings::setMicrophone));
        all.add(choice("pushToTalk", Section.VOICE, "Microphone mode",
            "",
            List.of(new Option("open", "Open"), new Option("push", "Push to talk")), true,
            settings -> settings.pushToTalk() ? "push" : "open", (settings, mode) -> settings.setPushToTalk(mode.equals("push"))).onlyIf(used));
        all.add(number("quietestVoice", Section.VOICE, "Microphone sensitivity",
            "",
            new Range(TooManyAgentsClientSettings.ANY_VOICE, TooManyAgentsClientSettings.LOUD_VOICE, 2, decibels -> decibels == TooManyAgentsClientSettings.ANY_VOICE ? "Auto" : decibels + " dB"),
            TooManyAgentsClientSettings::quietestVoice, TooManyAgentsClientSettings::setQuietestVoice).forPlayer().onlyIf(used && !TooManyAgentsClientSettings.get().pushToTalk()));
        var players = toggle("playerVoices", Section.VOICE, "Talk with players (multiplayer)",
            "Voice chat with nearby players. They can also hear agents you are in voice mode with (if given access), but agents don't hear other players.",
            TooManyAgentsClientSettings::playerVoices, TooManyAgentsClientSettings::setPlayerVoices).forPlayer();
        all.add(Nearby.replaced() ? players.locked("Simple Voice Chat is installed, so players talk with that instead.") : players);
        all.add(number("callVolume", Section.VOICE, "Voice volume", "Affects players and agents.",
            new Range(0, 200, 10, percent -> percent + "%"), TooManyAgentsClientSettings::callVolume, TooManyAgentsClientSettings::setCallVolume).onlyIf(used));
        all.add(toggle("voices3d", Section.VOICE, "3D audio", "",
            TooManyAgentsClientSettings::voices3d, TooManyAgentsClientSettings::setVoices3d).onlyIf(used));
    }

    private static void mobsAndNames(List<Setting> all, Map<String, String> providers) {
        all.add(toggle("mobsByProvider", Section.AGENTS, "Choose mobs by provider",
            "A list of mobs per provider instead of one list.",
            TooManyAgentsClientSettings::mobsByProvider, TooManyAgentsClientSettings::setMobsByProvider));
        boolean byProvider = TooManyAgentsClientSettings.get().mobsByProvider();
        all.add(mobs("defaultMobs", "Default mobs", "New agents get one at random unless you, their station, or another agent pick one.",
            !byProvider, TooManyAgentsClientSettings::defaultMobs, TooManyAgentsClientSettings::setDefaultMobs));
        all.add(toggle("onlySelectedMobs", Section.AGENTS, "Choose only these mobs", "",
            TooManyAgentsClientSettings::onlySelectedMobs, TooManyAgentsClientSettings::setOnlySelectedMobs));
        providers.forEach((id, name) -> all.add(mobs("providerMobs." + id, "Mobs for " + (name.isBlank() ? id : name),
            "New agents get one at random unless you, their station, or another agent pick one.",
            byProvider, s -> s.providerMobs(id), (s, chosen) -> s.setProviderMobs(id, chosen))));
        all.add(setting("defaultNames", Section.AGENTS, "Default names", "New agents get one at random unless they are given a name.",
            new Names(), false, s -> strings(s.defaultNames()), (s, v) -> s.setDefaultNames(strings(v))));
    }

    /** The world's records and gamerules: a hosting player changes the gamerules, a guest sees the host's. */
    private static void world(List<Setting> all, AgentUiAccess access) {
        // What your player's agents take from other players is only theirs to change, except in development clients, where test agents set it.
        String level = access == null ? null : access.otherPlayers();
        if (level != null) {
            var levels = Arrays.stream(Listen.values()).map(l -> new Option(l.id, l.label)).toList();
            all.add(new Setting("otherPlayers", Section.AGENTS, "Other players' access to your agents (multiplayer)",
                "None means other players can't talk to your agents or see their chat messages. Mentions lets them @mention or dictate to your agents which starts turns but is prefixed with \"<Player> says:\"",
                new Choice(levels),
                new JsonPrimitive(level), new JsonPrimitive(Listen.DEFAULT.id), "", !DevelopmentClient.enabled(), true,
                v -> { access.setOtherPlayers(v.getAsString()); return done(); }));
        }
        var server = Minecraft.getInstance().getSingleplayerServer();
        var rules = JsonState.obj(TooManyAgentsClient.worldInfo(), "rules");
        if (server == null && (!Players.guest() || rules.isEmpty())) return;
        all.add(rule(Section.VOICE, AgentRules.VOICE_DISTANCE, "Voice distance",
            "Affects players and agents. Voice mode pauses when too far away from agents. Infinite plays voices at full volume from anywhere.",
            new Range(12, AgentRules.VOICE_EVERYWHERE, 12, blocks -> blocks == AgentRules.VOICE_EVERYWHERE ? "Infinite" : blocks + " blocks"),
            server, rules, server == null ? Players.setByHost() + " for everyone in this world." : "").forPlayer().onlyIf(Calls.used()));
        String locked = server == null ? byHost() : "";
        var world = Section.WORLD_AGENTS;
        all.add(rule(world, AgentRules.WORKING_DISTANCE, "Working distance", "How far around agents the world stays loaded so they can see and act. Sort of like their render distance.",
            new Range(16, 96, 16, blocks -> blocks / 16 + (blocks == 16 ? " chunk" : " chunks")), server, rules, locked));
        all.add(rule(world, AgentRules.UNDO, "Undo creative agents' turns",
            "Tracks what creative agents and above break and place each turn, so it can be reversed from the chat interface sidebar.", server, rules, locked));
        all.add(rule(world, AgentRules.KEEP_INVENTORY, "Agents keep inventory on death", "", server, rules, locked));
        all.add(rule(world, AgentRules.RESPAWN_LIKE_PLAYERS, "Respawn at bed or world spawn", "They spawn next to their player if turned off.", server, rules, locked));
        all.add(rule(world, AgentRules.HOSTILES_HUNT, "Mobs hostile to agents", "As though they are a player. Only applies to survival and adventure agents.", server, rules, locked));
        all.add(rule(world, AgentRules.PREVENT_XRAY, "Prevent x-ray",
            "Prevents survival and adventure agents from scanning for ore, caves, and other buried things. Tuned to roughly match a player's perception.", server, rules, locked));
        var most = new Range(1, 1024, 1, Integer::toString);
        all.add(rule(Section.AGENTS, AgentRules.BODIES, "Active agents per player", "", most, server, rules, locked));
        all.add(rule(Section.AGENTS, AgentRules.ARCHIVED_BODIES, "Archived agents kept per player", "", most, server, rules, locked));
        all.add(rule(Section.PROJECT_AGENTS, AgentRules.STATIONS, "Stations per player", "", most, server, rules, locked));
        all.add(rule(Section.SCREENS, AgentRules.SCREENS, "Screens per player", "", most, server, rules, locked));
    }

    /** Why a guest can't change the host's settings. */
    private static String byHost() {
        String host = Players.host("");
        return Players.setByHost() + " for every player's agents in this world" + (host.isBlank() ? "." : "; only " + host + " can change it.");
    }

    // Agents' rows

    /** Every setting as a row for agents; providers are BB's, by id and display name. */
    static JsonArray rows(AgentUiAccess access, Map<String, String> providers) {
        var rows = new JsonArray();
        for (var setting : list(access, providers)) rows.add(row(setting));
        return rows;
    }

    /**
     * Changes one setting for an agent and returns its new row. Mob lists take only the types in known, GameAccess.mobs
     * rows; other settings ignore them.
     */
    static CompletableFuture<JsonObject> set(AgentUiAccess access, Map<String, String> providers, JsonArray known, String key, String value) {
        var setting = list(access, providers).stream().filter(s -> s.key().equals(key)).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown setting: " + key + ". Run bb tma settings for the list."));
        if (!setting.locked().isBlank()) throw new IllegalArgumentException(setting.label() + " is read-only for agents. " + setting.locked());
        if (setting.playerOnly()) throw new IllegalArgumentException(setting.label() + " is read-only for agents. Ask your player to change it in Mod settings.");
        var mobs = new java.util.HashSet<String>();
        known.forEach(row -> mobs.add(row.getAsJsonObject().get("id").getAsString()));
        return setting.change(parse(setting, value.strip(), mobs)).thenApplyAsync(unused -> row(list(access, providers).stream()
            .filter(s -> s.key().equals(key)).findFirst().orElseThrow()), Minecraft.getInstance());
    }

    private static JsonObject row(Setting setting) {
        var row = new JsonObject();
        row.addProperty("key", setting.key());
        row.add("value", setting.value());
        row.addProperty("label", setting.label());
        row.addProperty("description", setting.description());
        row.addProperty("accepts", accepts(setting.kind()));
        row.addProperty("readOnly", setting.playerOnly() || !setting.locked().isBlank());
        return row;
    }

    private static String accepts(Kind kind) {
        return switch (kind) {
            case Toggle t -> "true or false";
            case Choice c -> String.join(", ", c.options().stream().map(o -> o.label().equalsIgnoreCase(o.id()) ? o.id() : o.id() + " (" + o.label() + ")").toList());
            case Range n -> n.min() + "-" + n.max() + (n.step() > 1 ? ", a multiple of " + n.step() : "");
            case Mobs m -> "a JSON array of entity types, e.g. [\"minecraft:fox\",\"minecraft:cat\"]";
            case Names n -> "a JSON array of names, e.g. [\"Hazel\",\"Otis\"]; [] goes back to the built-in names";
        };
    }

    /** An agent's value as the setting holds it, or why it can't be. */
    private static JsonElement parse(Setting setting, String value, Set<String> mobs) {
        String label = setting.label();
        return switch (setting.kind()) {
            case Toggle t -> {
                if (!value.equals("true") && !value.equals("false")) throw new IllegalArgumentException(label + " takes true or false.");
                yield new JsonPrimitive(value.equals("true"));
            }
            case Choice c -> {
                if (c.options().stream().noneMatch(o -> o.id().equals(value)))
                    throw new IllegalArgumentException(label + " takes one of: " + String.join(", ", c.options().stream().map(Option::id).toList()) + ".");
                yield new JsonPrimitive(value);
            }
            case Range n -> {
                int number;
                try { number = Integer.parseInt(value); } catch (NumberFormatException invalid) { number = Integer.MIN_VALUE; }
                if (number < n.min() || number > n.max()) throw new IllegalArgumentException("Use a whole number from " + n.min() + " to " + n.max() + ".");
                if ((number - n.min()) % n.step() != 0) throw new IllegalArgumentException("Use a multiple of " + n.step() + ".");
                yield new JsonPrimitive(number);
            }
            case Mobs m -> {
                var chosen = list(label, value);
                if (chosen.isEmpty()) throw new IllegalArgumentException(label + " needs at least one mob.");
                for (var mob : chosen) {
                    var type = Identifier.tryParse(mob);
                    if (type == null || !mobs.contains(type.toString()))
                        throw new IllegalArgumentException("Unknown mob type: " + mob + ". Use one such as minecraft:fox.");
                }
                yield strings(chosen);
            }
            case Names n -> strings(list(label, value));
        };
    }

    /** A list arrives as a JSON array of strings, as BB's own list settings do. */
    private static List<String> list(String label, String value) {
        try {
            var result = new ArrayList<String>();
            for (var item : com.google.gson.JsonParser.parseString(value).getAsJsonArray()) result.add(item.getAsJsonPrimitive().getAsString());
            return result;
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(label + " takes a JSON array of strings, e.g. [\"a\",\"b\"].");
        }
    }

    // Building settings

    /** A client setting: its value and default read the same way from the player's settings and a fresh installation's. */
    private static Setting setting(String key, Section section, String label, String description, Kind kind, boolean playerOnly,
                                   Function<TooManyAgentsClientSettings, JsonElement> get, BiConsumer<TooManyAgentsClientSettings, JsonElement> set) {
        return setting(key, section, label, description, kind, playerOnly, true, get, set);
    }

    private static Setting setting(String key, Section section, String label, String description, Kind kind, boolean playerOnly,
                                   boolean applies, Function<TooManyAgentsClientSettings, JsonElement> get, BiConsumer<TooManyAgentsClientSettings, JsonElement> set) {
        var settings = TooManyAgentsClientSettings.get();
        return new Setting(key, section, label, description, kind, get.apply(settings), get.apply(TooManyAgentsClientSettings.defaults()),
            "", playerOnly, applies, v -> { set.accept(settings, v); return done(); });
    }

    private static Setting toggle(String key, Section section, String label, String description,
                                  Function<TooManyAgentsClientSettings, Boolean> get, BiConsumer<TooManyAgentsClientSettings, Boolean> set) {
        return setting(key, section, label, description, new Toggle(), false, s -> new JsonPrimitive(get.apply(s)), (s, v) -> set.accept(s, v.getAsBoolean()));
    }

    private static Setting choice(String key, Section section, String label, String description, List<Option> options, boolean playerOnly,
                                  Function<TooManyAgentsClientSettings, String> get, BiConsumer<TooManyAgentsClientSettings, String> set) {
        return setting(key, section, label, description, new Choice(options), playerOnly, s -> new JsonPrimitive(get.apply(s)), (s, v) -> set.accept(s, v.getAsString()));
    }

    private static Setting number(String key, Section section, String label, String description, Range kind,
                                  Function<TooManyAgentsClientSettings, Integer> get, BiConsumer<TooManyAgentsClientSettings, Integer> set) {
        return setting(key, section, label, description, kind, false, s -> new JsonPrimitive(get.apply(s)), (s, v) -> set.accept(s, v.getAsInt()));
    }

    private static Setting mobs(String key, String label, String description, boolean applies,
                                Function<TooManyAgentsClientSettings, List<String>> get, BiConsumer<TooManyAgentsClientSettings, List<String>> set) {
        return setting(key, Section.AGENTS, label, description, new Mobs(), false, applies,
            s -> strings(get.apply(s)), (s, v) -> set.accept(s, strings(v)));
    }

    /** A boolean gamerule: the hosting player's own, or as the world reports it to a guest. */
    private static Setting rule(Section section, AgentRules.Flag rule, String label, String description,
                                net.minecraft.server.MinecraftServer server, JsonObject rules, String locked) {
        String id = rule.name();
        boolean fallback = rule.fallback();
        boolean value = server != null ? rule.on(server) : rules.has(id) ? JsonState.flag(rules, id) : fallback;
        return new Setting(id, section, label, description, new Toggle(), new JsonPrimitive(value),
            new JsonPrimitive(fallback), locked, false, true,
            v -> server.submit(() -> rule.set(server, v.getAsBoolean())));
    }

    /** A whole-number gamerule, as rule() above. */
    private static Setting rule(Section section, AgentRules.Number rule, String label, String description, Range kind,
                                net.minecraft.server.MinecraftServer server, JsonObject rules, String locked) {
        String id = rule.name();
        int fallback = rule.fallback();
        int value = server != null ? AgentRules.limit(server, rule) : rules.has(id) ? rules.get(id).getAsInt() : fallback;
        return new Setting(id, section, label, description, kind, new JsonPrimitive(value),
            new JsonPrimitive(fallback), locked, false, true,
            v -> server.submit(() -> rule.set(server, v.getAsInt())));
    }

    private static String behavior(JsonObject behaviors, String state) {
        return behaviors.get(state) instanceof JsonObject b && b.has("type") ? b.get("type").getAsString() : "stand";
    }

    private static JsonArray strings(List<String> values) {
        var array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    private static List<String> strings(JsonElement values) {
        var result = new ArrayList<String>();
        values.getAsJsonArray().forEach(v -> result.add(v.getAsString()));
        return result;
    }

    private static CompletableFuture<Void> done() { return CompletableFuture.completedFuture(null); }
}
