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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameRules;
import toomanyagents.ui.AgentUiAccess;
import toomanyagents.ui.Players;

/**
 * The Mod settings, as the settings screen shows them and agents read and change them: each with its label, what it does,
 * the values it takes and its default. Client thread.
 */
public final class ModSettings {
    /** The settings screen's tabs these settings appear on. */
    public enum Section { CHAT, DISPLAY, SCREENS, NEW_AGENTS, WORLD }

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
        public boolean isDefault() { return value.equals(defaultValue); }
        /** Changes it; a world's gamerule changes on its server thread, so this completes once it has. */
        public CompletableFuture<?> change(JsonElement next) { return set.apply(next); }
        public CompletableFuture<?> reset() { return change(defaultValue); }
    }

    private static final List<Option> PROJECT_BEHAVIORS = List.of(new Option("stand", "Stand"), new Option("wander", "Wander"),
        new Option("follow", "Follow me"), new Option("jump", "Jump"), new Option("spin", "Spin"), new Option("look", "Look at me"));
    private static final String[][] STATES = {{"working", "working"}, {"wants_you", "wanting you"}, {"idle", "idle"}};
    // Every gamerule as a new world has it.
    private static GameRules defaultRules;

    private ModSettings() {}

    /** Every setting, in the settings screen's order. Providers are BB's, by id and display name; access is null outside a world. */
    public static List<Setting> list(AgentUiAccess access, Map<String, String> providers) {
        var all = new ArrayList<Setting>();
        chat(all);
        display(all);
        screens(all);
        newAgents(all);
        mobsAndNames(all, providers);
        world(all, access);
        return all;
    }

    private static void chat(List<Setting> all) {
        all.add(toggle("repliesInChat", Section.CHAT, "Replies in chat",
            "Your own agents' replies, questions and approvals in the game chat, with buttons to answer. Only your player sees them.",
            TooManyAgentsClientSettings::repliesInChat, TooManyAgentsClientSettings::setRepliesInChat));
        all.add(toggle("showAgentCommunication", Section.CHAT, "Agent messages in chat",
            "A short preview in the game chat when one of your agents privately messages another. Only your player sees it.",
            TooManyAgentsClientSettings::showAgentCommunication, TooManyAgentsClientSettings::setShowAgentCommunication));
        all.add(toggle("headsInChat", Section.CHAT, "Show agent heads in chat", "",
            TooManyAgentsClientSettings::headsInChat, TooManyAgentsClientSettings::setHeadsInChat));
        all.add(choice("readAloud", Section.CHAT, "Read aloud",
            "In the computer's voice. When you spoke: the agents your player talked to by voice answer aloud, and those nearby read out their questions.",
            List.of(new Option("off", "Off"), new Option("spoken", "When you spoke"), new Option("nearby", "Always nearby")), false,
            TooManyAgentsClientSettings::readAloud, TooManyAgentsClientSettings::setReadAloud));
        all.add(toggle("modernChatFont", Section.CHAT, "Modern chat font",
            "A smooth sans-serif font in the chat, for easier reading. Does not apply anywhere else.",
            TooManyAgentsClientSettings::modernChatFont, TooManyAgentsClientSettings::setModernChatFont));
        all.add(number("panelScaleStep", Section.CHAT, "Chat UI shrink",
            "How many steps below the game's GUI scale the chat and sidebar draw. They never draw below scale 2.",
            new Range(0, TooManyAgentsClientSettings.MAX_PANEL_SCALE_STEP, 1, steps -> steps == 0 ? "Off" : steps + (steps == 1 ? " step" : " steps")),
            TooManyAgentsClientSettings::panelScaleStep, TooManyAgentsClientSettings::setPanelScaleStep));
        all.add(toggle("collapseNewChildThreads", Section.CHAT, "Collapse new child agents",
            "Fold an agent's children under it when its first child appears.",
            TooManyAgentsClientSettings::collapseNewChildThreads, TooManyAgentsClientSettings::setCollapseNewChildThreads));
    }

    private static void display(List<Setting> all) {
        all.add(toggle("agentFaces", Section.DISPLAY, "Always show agent status bar",
            "Agents on the left while playing. Holding " + agentKey() + " shows them either way.",
            TooManyAgentsClientSettings::agentFaces, TooManyAgentsClientSettings::setAgentFaces));
        all.add(choice("inventoryAgents", Section.DISPLAY, "Agents in inventory",
            "What shows beside the inventory and these settings. Icons are the agents' faces: point at one for its actions, click it for its chat.",
            List.of(new Option("off", "Off"), new Option("icons", "Icons"), new Option("full", "Full interface")), false,
            TooManyAgentsClientSettings::inventoryAgents, TooManyAgentsClientSettings::setInventoryAgents));
        all.add(toggle("speechBubbles", Section.DISPLAY, "Status on nametags", "What an agent is doing or saying, on its nametag.",
            TooManyAgentsClientSettings::speechBubbles, TooManyAgentsClientSettings::setSpeechBubbles));
        all.add(toggle("listenerGlow", Section.DISPLAY, "Highlight who hears you", "Outline the agent your player is talking to by voice.",
            TooManyAgentsClientSettings::listenerGlow, TooManyAgentsClientSettings::setListenerGlow));
        all.add(toggle("stationNames", Section.DISPLAY, "Always show station nametags", "Otherwise a station's name shows only while your player looks at it.",
            TooManyAgentsClientSettings::stationNames, TooManyAgentsClientSettings::setStationNames));
        all.add(toggle("projectNames", Section.DISPLAY, "Always show project nametags", "Otherwise a project block's name shows only while your player looks at it.",
            TooManyAgentsClientSettings::projectNames, TooManyAgentsClientSettings::setProjectNames));
    }

    /** Only the player decides what of their screens leaves their machine, how much, and what others' load on it. */
    private static void screens(List<Setting> all) {
        all.add(toggle("screenNames", Section.SCREENS, "Always show screen nametags", "Otherwise a screen's name shows only while your player looks at it.",
            TooManyAgentsClientSettings::screenNames, TooManyAgentsClientSettings::setScreenNames));
        all.add(number("screenVolume", Section.SCREENS, "Screen volume",
            "Your screens' sound and the sound of screens shared with you. Minecraft's Master Volume applies too.",
            new Range(0, 100, 5, percent -> percent + "%"), TooManyAgentsClientSettings::screenVolume, TooManyAgentsClientSettings::setScreenVolume));
        all.add(choice("screenDetail", Section.SCREENS, "Screen detail",
            "How sharply screens paint their pages; they lay out the same at every detail. An open page changes when its screen next opens it. High costs more than twice Medium on large screens.",
            List.of(new Option("low", "Low"), new Option("medium", "Medium"), new Option("high", "High")), false,
            TooManyAgentsClientSettings::screenDetail, TooManyAgentsClientSettings::setScreenDetail));
        boolean sharing = TooManyAgentsClientSettings.get().shareScreens();
        all.add(setting("shareScreens", Section.SCREENS, "Screen sharing (experimental)",
            "A share key on your screens shares a link to their page, or streams the page and its sound live, with players nearby; you see the screens others stream. Only in a world others can join.",
            new Toggle(), true, s -> new JsonPrimitive(s.shareScreens()), (s, v) -> s.setShareScreens(v.getAsBoolean())));
        all.add(needsSharing(sharing, setting("loadSharedPages", Section.SCREENS, "Load pages others share",
            "A screen another player shares as a link loads its page here, in a browser apart from your own logins. The site sees your IP address. Off: the screen shows only the address.",
            new Toggle(), true, s -> new JsonPrimitive(s.loadSharedPages()), (s, v) -> s.setLoadSharedPages(v.getAsBoolean()))));
        all.add(needsSharing(sharing, setting("shareQuality", Section.SCREENS, "Sharing quality",
            "How much each of your live screens sends: sharper, smoother pictures for players whose connection keeps up. The host may allow less. Hosting, it is the most any player's live screen sends through your world.",
            new Choice(List.of(new Option("low", "Low"), new Option("normal", "Normal"), new Option("high", "High"))), true,
            s -> new JsonPrimitive(s.shareQuality()), (s, v) -> s.setShareQuality(v.getAsString()))));
    }

    /** A sharing setting, locked while Screen sharing is off. */
    private static Setting needsSharing(boolean sharing, Setting s) {
        return sharing ? s : new Setting(s.key(), s.section(), s.label(), s.description(), s.kind(), s.value(), s.defaultValue(),
            "Turn on Screen sharing to use this.", s.playerOnly(), s.applies(), s.set());
    }

    private static void newAgents(List<Setting> all) {
        all.add(choice("worldBehavior", Section.NEW_AGENTS, "World agent behavior",
            "What new agents under the project \"This world\", who play the game, do between tasks.",
            List.of(new Option("stand", "Stand"), new Option("wander", "Wander"), new Option("follow", "Follow me")), false,
            TooManyAgentsClientSettings::worldBehavior, TooManyAgentsClientSettings::setWorldBehavior));
        // Modes above the player's own are greyed out; the saved one shows by its name even where it can't be chosen.
        var cap = TooManyAgentsClient.modeCap();
        var modes = new ArrayList<Option>();
        modes.add(new Option("world", "Match world"));
        for (var mode : BodySettings.Mode.values())
            if (BodySettings.pickable(cap).contains(mode) || mode.id.equals(TooManyAgentsClientSettings.get().worldMode()))
                modes.add(new Option(mode.id, mode.label, !mode.above(cap), BodySettings.aboveOwnMode(cap)));
        all.add(choice("worldMode", Section.NEW_AGENTS, "World agent game mode",
            "The game mode of new world agents. Match world gives them the one the world starts players in.", modes, true,
            TooManyAgentsClientSettings::worldMode, TooManyAgentsClientSettings::setWorldMode));
        for (String[] state : STATES)
            all.add(setting("behaviors." + state[0], Section.NEW_AGENTS, "Project agents " + state[1],
                "What new agents in your projects, who don't play the game, do when " + state[1] + ". Agents at a station follow its behaviors instead.",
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

        var keepGoing = new ArrayList<Option>();
        keepGoing.add(new Option("off", "Off"));
        for (var mode : BodySettings.Mode.values()) keepGoing.add(new Option(mode.id, mode.label));
        all.add(choice("keepAgentsGoing", Section.NEW_AGENTS, "Keep agents going",
            "When an agent playing this game mode or a lower one stops partway, wake it to carry on with what it was doing. It stays stopped once it says it is done, or when you stop it. Uses more tokens.",
            keepGoing, true, TooManyAgentsClientSettings::keepAgentsGoing, TooManyAgentsClientSettings::setKeepAgentsGoing));

        // Only the player decides whether anything leaves their machine.
        all.add(setting("sendBugReports", Section.NEW_AGENTS, "Send API bug reports",
            "Let world agents send bugs they find in the scripting API to the developers. Only the agent's description of the bug is sent.",
            new Toggle(), true, s -> new JsonPrimitive(s.sendBugReports()), (s, v) -> s.setSendBugReports(v.getAsBoolean())));
    }

    private static void mobsAndNames(List<Setting> all, Map<String, String> providers) {
        all.add(toggle("onlySelectedMobs", Section.NEW_AGENTS, "Choose only from selections",
            "When spawning a new agent, only the selected mobs are offered. Agents spawning agents can choose only these too.",
            TooManyAgentsClientSettings::onlySelectedMobs, TooManyAgentsClientSettings::setOnlySelectedMobs));
        all.add(toggle("mobsByProvider", Section.NEW_AGENTS, "Choose mobs by provider",
            "Draw new agents' mobs from a list per provider instead of one list.",
            TooManyAgentsClientSettings::mobsByProvider, TooManyAgentsClientSettings::setMobsByProvider));
        boolean byProvider = TooManyAgentsClientSettings.get().mobsByProvider();
        all.add(mobs("defaultMobs", "Default mobs", "New agents get one of these at random unless you, their station or their parent choose a mob.",
            !byProvider, TooManyAgentsClientSettings::defaultMobs, TooManyAgentsClientSettings::setDefaultMobs));
        providers.forEach((id, name) -> all.add(mobs("providerMobs." + id, "Mobs for " + (name.isBlank() ? id : name),
            "New agents on this provider get one of these at random, when mobs are chosen by provider, unless you, their station or their parent choose a mob.",
            byProvider, s -> s.providerMobs(id), (s, chosen) -> s.setProviderMobs(id, chosen))));
        all.add(setting("defaultNames", Section.NEW_AGENTS, "Default names", "New agents get one of these at random unless they are given a name.",
            new Names(), false, s -> strings(s.defaultNames()), (s, v) -> s.setDefaultNames(strings(v))));
    }

    /** The world's records and gamerules: a hosting player changes the gamerules, a guest sees the host's. */
    private static void world(List<Setting> all, AgentUiAccess access) {
        // What your player's agents take from other players is only theirs to change, except in development clients, where test agents set it.
        String level = access == null ? null : access.otherPlayers();
        if (level != null) {
            var levels = Arrays.stream(Listen.values()).map(l -> new Option(l.id, l.label)).toList();
            all.add(new Setting("otherPlayers", Section.WORLD, "Other players in this world",
                "Whether your agents hear other players' chat, and answer their @mentions. " + Listen.summary(), new Choice(levels),
                new JsonPrimitive(level), new JsonPrimitive(Listen.DEFAULT.id), "", !DevelopmentClient.enabled(), true,
                v -> { access.setOtherPlayers(v.getAsString()); return done(); }));
        }
        var server = Minecraft.getInstance().getSingleplayerServer();
        var rules = JsonState.obj(TooManyAgentsClient.worldInfo(), "rules");
        if (server == null && (!Players.guest() || rules.isEmpty())) return;
        String locked = server == null ? byHost() : "";
        all.add(rule(AgentRules.WORKING_DISTANCE, "Agent working distance",
            "How far around them agents that play the game keep the world loaded, see and act.",
            new Range(16, 96, 16, blocks -> blocks / 16 + (blocks == 16 ? " chunk" : " chunks")), server, rules, locked));
        all.add(rule(AgentRules.UNDO, "Undo creative agents' turns",
            "Keep the blocks creative-mode world agents change in memory, so a turn can be undone from its chat. Survival agents keep what they mine, so their turns can't be undone. Forgotten when the agent is archived or the game closes.",
            server, rules, locked));
        all.add(rule(AgentRules.KEEP_INVENTORY, "Keep inventory", "Agents keep what they carry when they die.", server, rules, locked));
        all.add(rule(AgentRules.RESPAWN_LIKE_PLAYERS, "Respawn at bed or world spawn",
            "Where an agent comes back after it dies, as players do. Off: next to its player.", server, rules, locked));
        all.add(rule(AgentRules.HOSTILES_HUNT, "Hostile mobs hunt agents", "Off: mobs leave agents alone until an agent hurts them.", server, rules, locked));
        all.add(rule(AgentRules.PREVENT_XRAY, "Prevent agent x-ray",
            "Survival and Adventure agents find caves, ore and buried things as players do, by getting to them. Off: they see it all through the ground.", server, rules, locked));
        var most = new Range(1, 1024, 1, Integer::toString);
        all.add(rule(AgentRules.BODIES, "Agents per player", "Agents in this world at once. Archived agents don't count.", most, server, rules, locked));
        all.add(rule(AgentRules.STATIONS, "Stations per player", "Stations each player may place in this world.", most, server, rules, locked));
        all.add(rule(AgentRules.SCREENS, "Screens per player", "Screens each player may place in this world.", most, server, rules, locked));
        all.add(rule(AgentRules.ARCHIVED_BODIES, "Archived agents per player",
            "Kept to bring back as they were. Past this, the oldest is forgotten and comes back as a new character.", most, server, rules, locked));
    }

    /** Why a guest can't change the host's settings. */
    private static String byHost() {
        String host = Players.host("");
        return Players.setByHost() + " for every player's agents in this world" + (host.isBlank() ? "." : "; only " + host + " can change it.");
    }

    /** The agent key, named as the player has bound it. */
    private static String agentKey() {
        return Arrays.stream(Minecraft.getInstance().options.keyMappings).filter(k -> k.getName().equals("Agent key"))
            .findFirst().map(k -> k.getTranslatedKeyMessage().getString()).orElse("the agent key");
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
                    var type = ResourceLocation.tryParse(mob);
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
        return setting(key, Section.NEW_AGENTS, label, description, new Mobs(), false, applies,
            s -> strings(get.apply(s)), (s, v) -> set.accept(s, strings(v)));
    }

    /** A boolean gamerule: the hosting player's own, or as the world reports it to a guest. */
    private static Setting rule(GameRules.Key<GameRules.BooleanValue> key, String label, String description,
                                net.minecraft.server.MinecraftServer server, JsonObject rules, String locked) {
        String id = key.getId();
        boolean fallback = defaultRules().getBoolean(key);
        boolean value = server != null ? server.getGameRules().getBoolean(key) : rules.has(id) ? JsonState.flag(rules, id) : fallback;
        return new Setting(id, Section.WORLD, label, gamerule(description, id), new Toggle(), new JsonPrimitive(value),
            new JsonPrimitive(fallback), locked, false, true,
            v -> server.submit(() -> server.getGameRules().getRule(key).set(v.getAsBoolean(), server)));
    }

    /** A whole-number gamerule, as rule() above. */
    private static Setting rule(GameRules.Key<GameRules.IntegerValue> key, String label, String description, Range kind,
                                net.minecraft.server.MinecraftServer server, JsonObject rules, String locked) {
        String id = key.getId();
        int fallback = defaultRules().getInt(key);
        int value = server != null ? server.getGameRules().getInt(key) : rules.has(id) ? rules.get(id).getAsInt() : fallback;
        return new Setting(id, Section.WORLD, label, gamerule(description, id), kind, new JsonPrimitive(value),
            new JsonPrimitive(fallback), locked, false, true,
            v -> server.submit(() -> server.getGameRules().getRule(key).set(v.getAsInt(), server)));
    }

    private static String gamerule(String description, String id) { return description + " Saved with the world as the gamerule " + id + "."; }

    private static GameRules defaultRules() {
        if (defaultRules == null) defaultRules = new GameRules();
        return defaultRules;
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
