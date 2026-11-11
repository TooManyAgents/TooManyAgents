package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.resources.ResourceLocation;

/** The Mod settings agents can read and change, named and explained as on the settings screen. Client thread, but for the world's gamerules (set). */
final class ModSettings {
    private record Setting(String key, String label, String description, String accepts, boolean readOnly,
                           Supplier<JsonElement> value, Consumer<String> set) {}

    // The world's gamerules, for every player's agents in it; only a hosting player changes them here.
    private static final Set<String> HOSTS = Set.of("agentWorkingDistance", "undoAgentEdits");
    private static final List<String> BEHAVIORS =List.of("stand", "wander", "follow", "jump", "spin", "look");
    private static final List<String> MODES = java.util.stream.Stream.concat(java.util.stream.Stream.of("world"),
        Arrays.stream(BodySettings.Mode.values()).map(mode -> mode.id)).toList();

    private ModSettings() {}

    /** Every setting as a row; providers are BB's, by ID and display name. */
    static JsonArray rows(Map<String, String> providers) {
        var rows = new JsonArray();
        for (var setting : settings(providers, new JsonArray()).values()) rows.add(row(setting));
        return rows;
    }

    /** Changes one setting and returns its new row. A world's gamerule is changed, and read back, on its server thread. */
    static java.util.concurrent.CompletableFuture<JsonObject> set(Map<String, String> providers, JsonArray bodies, String key, String value) {
        var setting = settings(providers, bodies).get(key);
        if (setting == null) throw new IllegalArgumentException("Unknown setting: " + key + ". Run bb tma settings for the list.");
        if (setting.readOnly()) throw new IllegalArgumentException(setting.label() + " is read-only for agents. "
            + (!HOSTS.contains(key) ? "Ask your player to change it in Mod settings." : toomanyagents.ui.Players.guest() ? byHost()
                : "It is saved with each world; it can be changed while your player is in one."));
        Supplier<JsonObject> change = () -> { setting.set().accept(value.strip()); return row(setting); };
        if (!HOSTS.contains(key)) return java.util.concurrent.CompletableFuture.completedFuture(change.get());
        return net.minecraft.client.Minecraft.getInstance().getSingleplayerServer().submit(change);
    }

    /** Why a guest can't change the host's settings. */
    private static String byHost() {
        String host = toomanyagents.ui.Players.host("");
        return toomanyagents.ui.Players.setByHost() + " for every player's agents in this world" + (host.isBlank() ? "." : "; only " + host + " can change it.");
    }

    private static JsonObject row(Setting setting) {
        var row = new JsonObject();
        row.addProperty("key", setting.key());
        row.add("value", setting.value().get());
        row.addProperty("label", setting.label());
        row.addProperty("description", setting.description());
        row.addProperty("accepts", setting.accepts());
        row.addProperty("readOnly", setting.readOnly());
        return row;
    }

    /** Bodies are GameAccess.bodies rows; only changing a body list needs them. */
    private static Map<String, Setting> settings(Map<String, String> providers, JsonArray bodies) {
        var s = TooManyAgentsClientSettings.get();
        var all = new LinkedHashMap<String, Setting>();
        Consumer<Setting> add = setting -> all.put(setting.key(), setting);
        var mobs = new HashSet<String>();
        bodies.forEach(body -> mobs.add(body.getAsJsonObject().get("id").getAsString()));
        add.accept(toggle("showAgentCommunication", "Agent messages in chat", "Show a short preview in the game chat when one agent messages another.",
            s::showAgentCommunication, s::setShowAgentCommunication));
        add.accept(toggle("agentFaces", "Always show agent status bar", "Show agents on the left while playing. The agent key shows them either way.",
            s::agentFaces, s::setAgentFaces));
        add.accept(toggle("inventoryAgents", "Show chat UI in inventory", "Show the agents sidebar and the open chat beside the inventory.",
            s::inventoryAgents, s::setInventoryAgents));
        add.accept(toggle("modernChatFont", "Modern chat font", "Use a smooth sans-serif font in the chat. Does not apply anywhere else.",
            s::modernChatFont, s::setModernChatFont));
        add.accept(toggle("collapseNewChildThreads", "Collapse new child threads", "Fold a thread's children under it when its first child appears.",
            s::collapseNewChildThreads, s::setCollapseNewChildThreads));
        add.accept(toggle("screenNames", "Always show screen nametags", "Otherwise a screen's name shows only while your player looks at it.",
            s::screenNames, s::setScreenNames));
        add.accept(toggle("stationNames", "Always show station nametags", "Otherwise a station's name shows only while your player looks at it.",
            s::stationNames, s::setStationNames));
        add.accept(toggle("projectNames", "Always show project nametags", "Otherwise a project block's name shows only while your player looks at it.",
            s::projectNames, s::setProjectNames));
        add.accept(new Setting("panelScaleStep", "Chat UI shrink", "How many steps below the game's GUI scale the chat and sidebar text draw.",
            "0-" + TooManyAgentsClientSettings.MAX_PANEL_SCALE_STEP, false,
            () -> new JsonPrimitive(s.panelScaleStep()), v -> s.setPanelScaleStep(integer(v, 0, TooManyAgentsClientSettings.MAX_PANEL_SCALE_STEP))));
        // These are the world's gamerules, as the world reports them; a hosting player's are read and changed on their own server's thread (set).
        boolean guest = toomanyagents.ui.Players.guest();
        var server = net.minecraft.client.Minecraft.getInstance().getSingleplayerServer();
        var host = JsonState.obj(TooManyAgentsClient.worldInfo(), "hostSettings");
        String hosts = guest ? " " + byHost() : "";
        add.accept(new Setting("agentWorkingDistance", "World agent render distance",
            "How far around them, in blocks, agents that play the game keep the world loaded so they can see and act." + hosts,
            "16-96, a multiple of 16", server == null, () -> new JsonPrimitive(server != null ? AgentRules.workingDistance(server) : host.has("agentWorkingDistance") ? host.get("agentWorkingDistance").getAsInt() : 48), v -> {
                int blocks = integer(v, 16, 96);
                if (blocks % 16 != 0) throw new IllegalArgumentException("Use a multiple of 16 blocks.");
                server.getGameRules().getRule(AgentRules.WORKING_DISTANCE).set(blocks, server);
            }));
        add.accept(choice("worldBehavior", "World agent behavior", "What new agents that play the game do between tasks.",
            BodySettings.WORLD_BEHAVIORS, false, s::worldBehavior, s::setWorldBehavior));
        add.accept(choice("worldMode", "World agent game mode", "The game mode of new agents that play the game; world matches the world's own. Only your player can change it.",
            MODES, true, s::worldMode, s::setWorldMode));
        for (String[] state : new String[][] {{"working", "working"}, {"wants_you", "wanting you"}, {"idle", "idle"}})
            add.accept(choice("behaviors." + state[0], "Project agent behavior when " + state[1],
                "What new project agents do when " + state[1] + ". Agents at a station follow its behaviors instead.", BEHAVIORS, false,
                () -> s.behaviors().get(state[0]) instanceof JsonObject b && b.has("type") ? b.get("type").getAsString() : "stand",
                v -> {
                    var behaviors = s.behaviors();
                    // Standing is no behavior.
                    if (v.equals("stand")) behaviors.remove(state[0]);
                    else {
                        var behavior = new JsonObject();
                        behavior.addProperty("type", v);
                        if (v.equals("look")) behavior.addProperty("target", "player");
                        behaviors.add(state[0], behavior);
                    }
                    s.setBehaviors(behaviors);
                }));
        // Only the player decides whether anything leaves their machine.
        add.accept(toggle("sendBugReports", "Send API bug reports",
            "Let world agents send bugs they find in the scripting API to the developers. Only the agent's description of the bug is sent.",
            true, s::sendBugReports, s::setSendBugReports));
        add.accept(toggle("onlySelectedBodies", "Choose only from selections",
            "When spawning a new agent, only the selected mobs are offered. Agents spawning agents can choose only these too.",
            s::onlySelectedBodies, s::setOnlySelectedBodies));
        add.accept(toggle("undoAgentEdits", "Undo creative agents' turns",
            "Keep the blocks creative-mode world agents change in memory, so a turn can be undone from its chat. Survival agents keep what they mine, so their turns can't be undone. Forgotten when the agent is archived or the game closes." + hosts,
            server == null, () -> server != null ? server.getGameRules().getBoolean(AgentRules.UNDO) : !host.has("undoAgentEdits") || JsonState.flag(host, "undoAgentEdits"),
            keep -> server.getGameRules().getRule(AgentRules.UNDO).set(keep, server)));
        add.accept(toggle("bodiesByProvider", "Choose mobs by provider", "Draw new agents' mobs from a list per provider instead of one list.",
            s::bodiesByProvider, s::setBodiesByProvider));
        add.accept(bodies(mobs, "defaultBodies", "Default mobs", "New agents get one of these at random unless you, their station or their parent choose a mob.",
            s::defaultBodies, s::setDefaultBodies));
        providers.forEach((id, name) -> add.accept(bodies(mobs, "providerBodies." + id, "Mobs for " + (name.isBlank() ? id : name),
            "Used instead of the default mobs for this provider's new agents when mobs are chosen by provider.",
            () -> s.providerBodies(id), chosen -> s.setProviderBodies(id, chosen))));
        add.accept(names(s));
        // Who your player's agents listen to is only theirs to change, except in development clients, where test agents set it.
        var levels = Arrays.stream(toomanyagents.ui.Players.Listen.values()).toList();
        var named = new java.util.HashSet<String>();
        for (var player : toomanyagents.ui.Players.known()) {
            String label = "Listening to " + player.name() + (player.online() ? "" : " (offline)");
            // By name, as players type it; a second player of that name, by id.
            String key = "listen." + (named.add(player.name().toLowerCase(java.util.Locale.ROOT)) ? player.name() : player.id());
            add.accept(new Setting(key, label, toomanyagents.ui.Players.Listen.summary(),
                String.join(", ", levels.stream().map(l -> l.id + " (" + l.label + ")").toList()), !DevelopmentClient.enabled(),
                () -> new JsonPrimitive(s.listens(player.id())), v -> {
                    if (levels.stream().noneMatch(l -> l.id.equals(v))) throw new IllegalArgumentException(label + " takes none, talk or direct.");
                    s.setListens(player.id(), player.name(), v);
                }));
        }
        return all;
    }

    private static Setting names(TooManyAgentsClientSettings s) {
        return new Setting("defaultNames", "Default names", "New agents get one of these at random unless they are given a name.",
            "a JSON array of names, e.g. [\"Hazel\",\"Otis\"]; [] goes back to the built-in names", false, () -> {
                var array = new JsonArray();
                s.defaultNames().forEach(array::add);
                return array;
            }, v -> s.setDefaultNames(list("Default names", v)));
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

    private static Setting toggle(String key, String label, String description, Supplier<Boolean> value, Consumer<Boolean> set) {
        return toggle(key, label, description, false, value, set);
    }

    private static Setting toggle(String key, String label, String description, boolean readOnly, Supplier<Boolean> value, Consumer<Boolean> set) {
        return new Setting(key, label, description, "true or false", readOnly, () -> new JsonPrimitive(value.get()), v -> {
            if (!v.equals("true") && !v.equals("false")) throw new IllegalArgumentException(label + " takes true or false.");
            set.accept(v.equals("true"));
        });
    }

    private static Setting choice(String key, String label, String description, List<String> values, boolean readOnly,
                                  Supplier<String> value, Consumer<String> set) {
        return new Setting(key, label, description, String.join(", ", values), readOnly, () -> new JsonPrimitive(value.get()), v -> {
            if (!values.contains(v)) throw new IllegalArgumentException(label + " takes one of: " + String.join(", ", values) + ".");
            set.accept(v);
        });
    }

    private static Setting bodies(Set<String> mobs, String key, String label, String description,
                                  Supplier<List<String>> value, Consumer<List<String>> set) {
        return new Setting(key, label, description, "a JSON array of entity types, e.g. [\"minecraft:fox\",\"minecraft:cat\"]", false, () -> {
            var array = new JsonArray();
            value.get().forEach(array::add);
            return array;
        }, v -> {
            var chosen = list(label, v);
            if (chosen.isEmpty()) throw new IllegalArgumentException(label + " needs at least one mob.");
            for (var body : chosen) {
                var type = ResourceLocation.tryParse(body);
                if (type == null || !mobs.contains(type.toString()))
                    throw new IllegalArgumentException("Unknown mob type: " + body + ". Use one such as minecraft:fox.");
            }
            set.accept(List.copyOf(chosen));
        });
    }

    private static int integer(String value, int min, int max) {
        try {
            int result = Integer.parseInt(value);
            if (result >= min && result <= max) return result;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException("Use a whole number from " + min + " to " + max + ".");
    }
}
