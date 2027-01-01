package toomanyagents;

import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import toomanyagents.ui.AgentInteractions;
import toomanyagents.ui.AgentUiAccess;
import toomanyagents.ui.AgentNameTags.NameTag;
import static toomanyagents.JsonState.*;
import toomanyagents.screens.ScreenCalls;
import toomanyagents.screens.ScreenTools;
import toomanyagents.ui.Errors;

/** Minecraft owns agents and bodies; BB owns conversations, providers, projects and queues. */
final class AgentService implements AgentUiAccess, AutoCloseable {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    // The world this player's agents are in now: the host's when joined, else this game's own.
    private final Supplier<World> game;
    private final Supplier<String> worldSession;
    private final BbClient bb;
    private final ScheduledExecutorService polling = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("minecraft-bb").factory());
    private final ExecutorService disk = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("minecraft-bodies").factory());
    private final Map<String,Agent> agents = new LinkedHashMap<>();
    // Physical tool calls in flight, by the plugin's request ID.
    private final Map<String,World.Scope> scopes = new HashMap<>();
    private final Map<String,String> scopeAgents = new HashMap<>();
    private final Map<String,String> scopeScripts = new HashMap<>();
    // Agents running an idle script, with its script ID: a turn ending leaves it running.
    private final Map<String,String> idleScripts = new HashMap<>();
    // Agents running a script of minecraft_run, with its ID: it outlives the call and the turn that started it, until it ends or the player stops it.
    private final Map<String,String> runScripts = new HashMap<>();
    // A cancel can arrive before the call it cancels.
    private final Set<String> cancelled = new HashSet<>();
    /** Requests that are screen calls, whose cancellation must not stop the body's physical work. */
    private final Set<String> screenScopes = new HashSet<>();
    private final Set<String> localScreenScopes = new HashSet<>();

    private JsonArray projectRows = new JsonArray();
    record ProjectLabel(String name, String color) {}
    private volatile Map<String, ProjectLabel> projectLabels = Map.of();
    /** Other players' agents by body, as the host last sent them. */
    private volatile Map<UUID, NameTag> others = Map.of();
    /** This world's project in the connected BB. BB's project list is the record; it is found by its workspace folder. */
    private volatile String worldProjectId = "";
    private Path records;
    /**
     * This player's portable references to their BB's projects in this world, saved with its records: reference ->
     * {instanceId, projectId}. Their stations and project blocks keep a reference, which resolves through these whoever hosts.
     */
    private JsonObject projectRefs = new JsonObject();
    /** What these agents take from every other player in this world: "none", "talk" or "direct". Saved with the world's records. */
    private String otherPlayers = Listen.DEFAULT.id;
    private String loadedSession, loadedWorldId, callbackUrl, callbackToken, connectedInstance = "", error = "";
    private boolean connected, closed;
    private String connectionId = UUID.randomUUID().toString();
    /** The highest game mode this player's agents may have now; null while unknown. */
    private volatile BodySettings.Mode modeCap;
    // The cap as last seen on the client thread and for how many ticks, and the one agents were last told of, in which session.
    private BodySettings.Mode seenCap, toldCap;
    private int seenTicks;
    private String toldSession;
    // Whether this player's reflexes were on when this world's agents were last told. Saved with the world's records.
    private volatile boolean reflexesTold = true;
    // The agent lists and nametags as last built, or null to build them when next read: once a client tick and after each saved change,
    // rather than copying every agent's BB view for each of the panels that read them every tick.
    private JsonArray listed, worldListed;
    // What projects() gives, and the world info it was built from.
    private JsonObject projects, projectsFrom;
    private Map<UUID, NameTag> tagged;

    /** Where an agent's body is. Present and lost bodies belong in the world; a stored one is kept in the world's data while archived. */
    enum BodyState { PRESENT, LOST, STORED, REMOVED }
    /** The agent's conversation, as BB last reported it or as chosen in Minecraft. Deleted is final. */
    enum Conversation { ACTIVE, ARCHIVED, DELETED }

    private static final class Agent {
        String id, name, bbInstanceId="", projectId="", threadId="", startNonce="";
        GameAccess.Body body;
        // Where the body first stood, however it was spawned.
        GameAccess.SpawnPoint spawnPoint;
        BodyState bodyState=BodyState.PRESENT;
        Conversation conversation=Conversation.ACTIVE;
        // The archive state was chosen in Minecraft, so BB's doesn't override it.
        boolean localArchive;
        // The latest change to the body; the next starts once it ends, from where it left the body.
        CompletableFuture<Void> settling=CompletableFuture.completedFuture(null);
        // Body settings: this record owns them, and the server thread reads them through GameAccess.AgentState.
        JsonObject settings=new JsonObject();
        // Opaque plugin-owned draft, retained with an unstarted body.
        JsonObject spawn=new JsonObject();
        // The plugin's latest UI view; Java does not derive conversation state.
        JsonObject remote=new JsonObject();
        boolean removed() { return bodyState==BodyState.REMOVED; }
        boolean archived() { return conversation==Conversation.ARCHIVED; }
        boolean deleted() { return conversation==Conversation.DELETED; }
    }
    private static String name(Enum<?> state) { return state.name().toLowerCase(Locale.ROOT); }

    AgentService(Supplier<World> game, Supplier<String> worldSession) {
        this.game=game; this.worldSession=worldSession; bb=new BbClient();
        BbSetup.get().setAgents(this);
        // BB pushes changes; this slower sync re-attaches after a plugin restart and catches anything missed.
        polling.scheduleWithFixedDelay(this::sync,0,5,TimeUnit.SECONDS);
    }
    synchronized void bridgeConnection(String url,String token) { callbackUrl=url+"/v1/bb"; callbackToken=token; }

    private void sync() {
        if(closed || callbackUrl==null) return;
        String session=worldSession.get();
        if(session==null) return;
        String instance = "", attachment;
        try {
            var world=game.get().worldInfo();
            String worldId=text(world,"id");
            if(worldId.isBlank() || flag(world,"needsDecision") || !worldId.equals(game.get().currentWorldId())) return;
            synchronized(this) {
                if(!session.equals(worldSession.get())) return;
                if(!session.equals(loadedSession)) loadWorld(world,session);
                attachment=connectionId;
            }
            instance=BbSetup.get().connection().instanceId();
            synchronized(this) {
                if(!instance.equals(connectedInstance)) { closeScopes(null,"bb_changed"); projectRows(new JsonArray()); connected=false; connectedInstance=instance; worldProjectId=""; }
            }
            bb.call(object("op","session.attach","connectionId",attachment,"bbInstanceId",instance,"protocol",3,"worldId",worldId,"worldSessionId",session,"callbackUrl",callbackUrl,"callbackToken",callbackToken,"minecraft",minecraft())).join();
            synchronized(this) { if(!currentSession(session) || !attachment.equals(connectionId)) return; }
            var state=rpc("world.sync",object("bbInstanceId",instance)).join().getAsJsonObject();
            synchronized(this) {
                if(!currentSession(session) || !attachment.equals(connectionId) || !BbSetup.get().isCurrent(instance)) return;
                projectRows(array(state,"projects")); connected=true; error="";
                tellNotices();
            }
        } catch(Exception failure) {
            synchronized(this) { if(currentSession(session)) { connected=false; projectRows(new JsonArray()); error=message(failure); } }
        }
    }

    /** Runs a change to an agent's body after any change already under way, whether or not that one succeeded. */
    private synchronized CompletableFuture<Void> settle(Agent agent,Supplier<CompletableFuture<Void>> change) {
        var next=agent.settling.exceptionally(failure -> null).thenCompose(done -> change.get());
        agent.settling=next;
        return next;
    }

    /**
     * Records the state the plugin asks for, including after reconnect, and moves the body toward it once any change
     * already under way ends.
     */
    private CompletableFuture<Void> applyBodyState(Agent agent,String state,boolean running,String session) {
        synchronized(this) {
            requireCurrent(agent,session);
            if(agent.deleted()) return CompletableFuture.completedFuture(null);
            if(state.equals("deleted")) {
                closeScopes(agent.id,"conversation_deleted");
                return settle(agent,() -> delete(agent,session));
            }
            if(state.equals("disconnected")) {
                closeScopes(agent.id,"conversation_unavailable");
                if(text(agent.remote,"error").isBlank()) agent.remote.addProperty("error","This conversation is unavailable in BB.");
                return CompletableFuture.completedFuture(null);
            }
            if(state.isBlank()) return CompletableFuture.completedFuture(null);
            if(!Set.of("present","suspended").contains(state)) return failed("unknown_body_state");
            if(!running) closeScopes(agent.id,"thread_not_active");
            if(!agent.localArchive) agent.conversation=state.equals("suspended") ? Conversation.ARCHIVED : Conversation.ACTIVE;
        }
        return settle(agent,() -> reconcile(agent,session));
    }

    /** Moves the body toward its conversation: stored while archived, back in the world once active. */
    private synchronized CompletableFuture<Void> reconcile(Agent agent,String session) {
        requireCurrent(agent,session);
        if(agent.deleted()) return CompletableFuture.completedFuture(null);
        if(agent.archived()) {
            var released=game.get().releaseArchivedStation(agent.id,session);
            // A lost body has nothing to store; it is recovered once the agent is restored.
            if(agent.removed() || agent.bodyState==BodyState.STORED || agent.bodyState==BodyState.LOST) return released;
            adopt(agent,game.get().settings(agent.body));
            return released.thenCompose(done -> game.get().archiveBody(agent.body,session)).thenCompose(done -> {
                synchronized(this) { requireCurrent(agent,session); agent.bodyState=BodyState.STORED; }
                return save();
            });
        }
        tellNotices();
        if(agent.bodyState==BodyState.STORED) return unarchive(agent,session);
        return CompletableFuture.completedFuture(null);
    }

    /** Brings an archived agent's body back into the world. */
    private CompletableFuture<Void> unarchive(Agent agent,String session) {
        return game.get().unarchiveBody(agent.body,agent.id,agent.settings,session).thenCompose(given -> {
            synchronized(this) { requireCurrent(agent,session); returned(agent,given,"archived"); agent.bodyState=BodyState.PRESENT; }
            return save();
        });
    }

    /**
     * The body an agent's restore or recovery gave it. A new one, which comes with a notice, means the world no longer kept
     * its archived or lost body: its player is told in a line, and the agent in its next notice.
     */
    private synchronized void returned(Agent agent,GameAccess.Respawn given,String kind) {
        agent.body=given.body();
        if(given.notice().isBlank()) return;
        AgentReplies.line("This world no longer kept "+agent.name+"'s "+kind+" character, so "+agent.name+" is back as a new one beside you. Its ender chest, experience and health start over.");
        notice(agent.id,given.notice());
    }

    /** BB deleted the conversation, so its body goes too. */
    private synchronized CompletableFuture<Void> delete(Agent agent,String session) {
        requireCurrent(agent,session);
        if(agent.deleted()) return CompletableFuture.completedFuture(null);
        var removal = agent.removed() ? CompletableFuture.<Void>completedFuture(null) : game.get().removeAgent(agent.body,session,agent.id,true);
        return removal.thenCompose(done -> game.get().releaseStation(agent.id,session)).thenCompose(done -> {
            synchronized(this) {
                requireCurrent(agent,session);
                agent.conversation=Conversation.DELETED; agent.bodyState=BodyState.REMOVED;
            }
            return save();
        });
    }

    private void loadWorld(JsonObject world,String session) throws Exception {
        closeScopes(null,"world_session_changed");
        agents.clear(); cancelled.clear(); connected=false; connectedInstance=""; worldProjectId=""; projectRows(new JsonArray());
        String worldId=text(world,"id");
        records=LocalState.world(worldId).resolve("agents.json");
        projectRefs=obj(LocalState.read(LocalState.world(worldId).resolve("stations.json")),"projects").deepCopy();
        var saved=LocalState.read(records);
        otherPlayers=Listen.of(saved.has("otherPlayers") ? text(saved,"otherPlayers") : Listen.DEFAULT.id).id;
        reflexesTold=!saved.has("reflexes") || flag(saved,"reflexes");
        // Invalid records are set aside like unreadable ones; their bodies then wait for the user's decision.
        // One invalid agent sets aside only its own record.
        if(saved.size()>0) try {
            if(!text(saved,"worldId").equals(worldId) || !(saved.get("agents") instanceof JsonArray))
                throw new IllegalStateException("Local agent records belong to another world or have no agents.");
            var invalid=new JsonArray(); RuntimeException reason=null;
            for(var value:array(saved,"agents")) {
                try { loadAgent(value.getAsJsonObject(),worldId); }
                catch(RuntimeException failure) { invalid.add(value); reason=failure; }
            }
            if(reason!=null) LocalState.setAside(records,invalid,reason);
        } catch(RuntimeException invalid) {
            agents.clear();
            LocalState.setAside(records,invalid);
        }
        loadedSession=session; loadedWorldId=worldId;
        for(var agent:agents.values()) {
            settleKind(agent,agent.settings);
            if(agent.archived()) game.get().releaseArchivedStation(agent.id,session);
            else if(agent.removed()) game.get().releaseStation(agent.id,session);
        }
        save();
    }
    private void loadAgent(JsonObject row,String worldId) {
        var agent=new Agent(); agent.id=text(row,"id"); agent.name=text(row,"name");
        UUID.fromString(agent.id);
        agent.body=JSON.fromJson(row.get("body"),GameAccess.Body.class);
        // The server thread parses a body's entity and dimension, so a malformed one sets its record aside.
        if(agent.body!=null) {
            if(agent.body.dimension()==null || net.minecraft.resources.Identifier.tryParse(agent.body.dimension())==null) throw new IllegalArgumentException("invalid_body");
            agent.body=new GameAccess.Body(UUID.fromString(agent.body.entityUuid()).toString(),worldId,agent.body.dimension());
        }
        agent.settings=BodySettings.copy(obj(row,"settings"));
        // Not a setting anyone chooses: what adopt last saw of its body, which its portrait and face keep while it has none.
        if(!text(obj(row,"settings"),"variant").isEmpty()) agent.settings.addProperty("variant",text(obj(row,"settings"),"variant"));
        if(agent.settings.has("behaviors")) try { validateBehaviors(agent.settings.get("behaviors")); }
            catch(IllegalArgumentException obsolete) { agent.settings.remove("behaviors"); }
        if(agent.settings.has("behavior")) try { BodySettings.behavior(text(agent.settings,"behavior")); }
            catch(IllegalArgumentException obsolete) { agent.settings.remove("behavior"); }
        if(agent.settings.has("mode")) try { BodySettings.mode(text(agent.settings,"mode")); }
            catch(IllegalArgumentException obsolete) { agent.settings.addProperty("mode",BodySettings.Mode.SURVIVAL.id); }
        agent.projectId=text(row,"projectId"); agent.threadId=text(row,"threadId");
        agent.bodyState=BodyState.valueOf(text(row,"bodyState").toUpperCase(Locale.ROOT));
        // An agent whose mob no longer exists becomes a Claude. Minecraft drops the old body, so it is lost.
        if(agent.settings.has("mob")) {
            var mob=net.minecraft.resources.Identifier.tryParse(text(agent.settings,"mob"));
            if(mob==null || !net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.containsKey(mob)) {
                agent.settings.addProperty("mob","too_many_agents:claude");
                if(agent.bodyState==BodyState.PRESENT) agent.bodyState=BodyState.LOST;
            }
        }
        agent.conversation=Conversation.valueOf(text(row,"conversation").toUpperCase(Locale.ROOT)); agent.localArchive=flag(row,"localArchive");
        agent.bbInstanceId=text(row,"bbInstanceId");
        agent.startNonce=text(row,"startNonce");
        agent.spawn=obj(row,"spawn").deepCopy();
        agent.spawnPoint=JSON.fromJson(row.get("spawnPoint"),GameAccess.SpawnPoint.class);
        if(agent.spawnPoint!=null && !agent.spawnPoint.finite()) agent.spawnPoint=null;
        agents.put(agent.id,agent);
    }
    /**
     * Client thread, each tick: the most this player's agents may have, from their own game mode and operator level. Each
     * agent plays at once with the lower of it and what was chosen for it. Once a new cap has held for a second (a player
     * who just joined or respawned briefly lacks their operator level), every agent whose mode it changed is told, and the player.
     */
    void ownerCap(BodySettings.Mode cap) {
        modeCap=cap;
        if(cap!=seenCap) { seenCap=cap; seenTicks=0; return; }
        if(cap==null || ++seenTicks<20) return;
        synchronized(this) {
            if(!currentSession(loadedSession) || cap==toldCap && loadedSession.equals(toldSession)) return;
            var before=loadedSession.equals(toldSession) ? toldCap : null;
            toldCap=cap; toldSession=loadedSession;
            if(before==null) return;
            int changed=0;
            for(var agent:agents.values()) {
                if(agent.deleted() || !agent.settings.has("mode") || mode(agent,before)==mode(agent,cap)) continue;
                playsWith(agent,"mode",mode(agent,cap).id);
                playsWith(agent,"reflex",reflex(agent));
                changed++;
            }
            if(changed==0) return;
            AgentReplies.line(cap.above(before) ? "Your agents' game modes went back up to what you chose, as far as yours allows."
                : "Your agents' game modes were lowered to " + cap.label + " to match yours. They go back up when yours does.");
            tellNotices();
        }
    }
    /**
     * Client thread, each tick: once this player turned reflexes on or off since this world's agents were last told,
     * even before the world was open, each world agent of theirs that can be hurt is told.
     */
    void ownerReflexes(boolean on) {
        if(on==reflexesTold) return;
        synchronized(this) {
            if(!currentSession(loadedSession) || modeCap==null) return;
            reflexesTold=on;
            for(var agent:agents.values())
                if(!agent.deleted() && agent.settings.has("mode") && mode(agent,modeCap).mortal) { playsWith(agent,"reflex",reflex(agent)); playsWith(agent,"swim",swim(agent)); }
            save();
            tellNotices();
        }
    }
    /** Has an agent told what its player changed about how it plays, with the rest of what it is to be told. */
    private void playsWith(Agent agent,String key,String value) {
        var notice=notices.computeIfAbsent(agent.id,id -> new JsonObject());
        var settings=notice.get("settings") instanceof JsonObject known ? known : new JsonObject();
        settings.addProperty(key,value);
        notice.add("settings",settings);
    }
    /** The game mode an agent plays with: the one chosen for it, lowered to cap. */
    private static BodySettings.Mode mode(Agent agent,BodySettings.Mode cap) { return BodySettings.mode(agent.settings).atMost(cap); }
    /** The attacked reflex an agent's body has: the one it chose, unless its player turned reflexes off. */
    private static String reflex(Agent agent) {
        if(!TooManyAgentsClientSettings.get().reflexes()) return BodySettings.REFLEXES_OFF;
        return BodySettings.REFLEXES.contains(text(agent.settings,"reflex")) ? text(agent.settings,"reflex") : "flee";
    }
    /** Its swim reflex, the same way. */
    private static String swim(Agent agent) {
        if(!TooManyAgentsClientSettings.get().reflexes()) return BodySettings.REFLEXES_OFF;
        return text(agent.settings,"swim").equals("off") ? "off" : "on";
    }
    /** An agent's settings as its player and BB see them: with the game mode it plays with now, the reflexes it has and whether it is a modder here. */
    private JsonObject shown(Agent agent) {
        if(!agent.settings.has("mode")) return agent.settings;
        var shown=agent.settings.deepCopy();
        shown.addProperty("mode",mode(agent,modeCap).id);
        // One made a modder while hosting isn't one while the same world is joined.
        if(game.get().joined()) shown.remove("modder");
        shown.addProperty("reflex",reflex(agent));
        shown.addProperty("swim",swim(agent));
        return shown;
    }
    // What agents are to be told once BB is connected, by agent id: {text} with news, and {settings: {mode, reflex, swim}} with the
    // game mode it now plays with, if that changed, and its reflexes, if they changed or with the mode. {wake} has it act on
    // the news now.
    private final Map<String,JsonObject> notices=new HashMap<>();

    /** Tells an agent what it must act on now, as a pack of its that failed: into its running turn, or starting one. */
    synchronized void wakingNotice(String id,String text) {
        notices.computeIfAbsent(id,key -> new JsonObject()).addProperty("wake",true);
        notice(id,text);
    }

    /** Tells an agent what happened to it in the game. */
    private synchronized void notice(String id,String text) {
        var notice=notices.computeIfAbsent(id,key -> new JsonObject());
        notice.addProperty("text",notice.has("text") ? text(notice,"text")+"\n"+text : text);
        tellNotices();
    }
    /**
     * Gives each agent what it is to be told, once its BB is connected: a working agent hears it now, an idle one with
     * whatever next starts its turn. An agent of another world waits until that world is loaded again.
     */
    private synchronized void tellNotices() {
        if(!connected) return;
        for(var it=notices.entrySet().iterator(); it.hasNext();) {
            var entry=it.next();
            var agent=agents.get(entry.getKey());
            if(agent==null) continue;
            // An agent without a conversation is told its mode when it starts.
            if(agent.deleted() || agent.threadId.isBlank()) { it.remove(); continue; }
            if(!ownsConnection(agent)) continue;
            it.remove();
            String id=agent.id;
            agentRpc("agent.notice",id,entry.getValue())
                .exceptionally(failure -> { com.mojang.logging.LogUtils.getLogger().warn("Could not give agent {} its notice",id,failure); return null; });
        }
    }
    private synchronized CompletableFuture<Void> save() {
        // A screen rebuilt once a change completes reads the lists as they are now.
        listed=null; worldListed=null; tagged=null; projects=null;
        if(records==null) return CompletableFuture.completedFuture(null);
        var rows=new JsonArray();
        for(var agent:agents.values()) {
            var row=object("id",agent.id,"name",agent.name,"body",agent.body,"bodyState",name(agent.bodyState),
                "conversation",name(agent.conversation),"localArchive",agent.localArchive,"settings",agent.settings,
                "projectId",agent.projectId,"threadId",agent.threadId,"bbInstanceId",agent.bbInstanceId,"startNonce",agent.startNonce,"spawn",agent.spawn,"spawnPoint",agent.spawnPoint);
            rows.add(row);
        }
        return LocalState.writeLater(records,object("worldId",loadedWorldId,"otherPlayers",otherPlayers,"reflexes",reflexesTold,"agents",rows));
    }
    @Override public synchronized String otherPlayers() { return currentSession(loadedSession) ? otherPlayers : null; }
    @Override public synchronized void setOtherPlayers(String level) {
        if(!currentSession(loadedSession)) throw new IllegalStateException("world_session_changed");
        if(!Listen.of(level).id.equals(level)) throw new IllegalArgumentException("Other players' access takes none, talk or direct.");
        otherPlayers=level;
        save();
    }

    private synchronized CompletableFuture<JsonElement> rpc(String op,JsonObject arguments) {
        var request=arguments.deepCopy(); request.addProperty("op",op);
        request.addProperty("worldId",loadedWorldId); request.addProperty("worldSessionId",loadedSession);
        String attachment=connectionId;
        request.addProperty("connectionId",attachment);
        return bb.call(request).thenApply(reply -> {
            synchronized(this) { if(!attachment.equals(connectionId)) throw new CompletionException(new IllegalStateException(Errors.BB_RESTARTED)); }
            return reply;
        });
    }
    private synchronized CompletableFuture<JsonElement> agentRpc(String op,String id,JsonObject arguments) {
        return guarded(() -> {
            var agent=require(id);
            if(!ownsConnection(agent)) return failed("This agent's BB isn't connected.");
            var request=arguments.deepCopy(); request.addProperty("agentId",id); request.addProperty("bbInstanceId",agent.bbInstanceId);
            return rpc(op,request);
        });
    }
    private void projectRows(JsonArray rows) {
        projectRows=rows; projects=null;
        var labels = new HashMap<String, ProjectLabel>();
        for (var item : rows) {
            var row = item.getAsJsonObject();
            String id = text(row, "id");
            labels.putIfAbsent(id, new ProjectLabel(text(row, "name"), ProjectColor.of(row)));
            if (text(row, "kind").equals("world") && !id.equals("world")) worldProjectId = id;
        }
        projectLabels = Map.copyOf(labels);
        game.get().stationProjects(rows.isEmpty() ? "" : connectedInstance,withRefs(rows));
    }
    /** The rows, each of BB's projects with this player's reference to it in this world; a project without one gets one now. */
    private JsonArray withRefs(JsonArray rows) {
        if(rows.isEmpty() || loadedWorldId==null) return rows;
        var refs=new HashMap<String,String>();
        for(var entry:projectRefs.entrySet()) if(entry.getValue() instanceof JsonObject link && text(link,"instanceId").equals(connectedInstance))
            refs.putIfAbsent(text(link,"projectId"),entry.getKey());
        var result=new JsonArray(); boolean added=false;
        for(var item:rows) {
            var row=item.getAsJsonObject().deepCopy();
            String id=text(row,"id");
            if(!text(row,"kind").equals("world")) {
                if(!refs.containsKey(id)) {
                    refs.put(id,UUID.randomUUID().toString());
                    projectRefs.add(refs.get(id),object("instanceId",connectedInstance,"projectId",id));
                    added=true;
                }
                row.addProperty("ref",refs.get(id));
            }
            result.add(row);
        }
        if(added) LocalState.writeLater(LocalState.world(loadedWorldId).resolve("stations.json"),object("projects",projectRefs));
        return result;
    }
    ProjectLabel projectLabel(String id) { return projectLabels.get(id); }
    /** Whether a project is this world's own project in this game's BB. */
    private boolean worldProject(String projectId) {
        return !projectId.isBlank() && projectId.equals(text(worldView(),"worldProjectId"));
    }
    /** This world's project in the agent's own BB, or "" until that BB is connected and has one. */
    private String ownWorldProject(Agent agent) {
        return !agent.bbInstanceId.isBlank() && agent.bbInstanceId.equals(connectedInstance) ? worldProjectId : "";
    }
    /** World agents, in their world's own project, have Minecraft access; project agents never do. */
    private boolean minecraftAccess(Agent agent) {
        String own=ownWorldProject(agent);
        return !own.isBlank() && own.equals(agent.projectId);
    }
    /** Drops the other kind's settings once the agent's kind is known. An unmapped world or copy keeps both. */
    private void settleKind(Agent agent,JsonObject settings) {
        if(!ownWorldProject(agent).isBlank() && !agent.projectId.equals("world")) BodySettings.forProject(settings,minecraftAccess(agent));
    }
    private synchronized Agent agentForThread(String threadId) {
        if(threadId.isBlank()) return null;
        return agents.values().stream().filter(agent -> agent.threadId.equals(threadId)).findFirst().orElse(null);
    }
    private static final String MEMORY="""
        # World memory

        Only lasting facts every future agent here needs, one line each: where the base, storage, farms and portals are, \
        lasting hazards, and how the player wants things done - when they tell you something that should hold from now \
        on, write it here. Not gear, plans, progress, deaths, ore or API tips: those go stale and bury the rest. Delete \
        any line that doesn't belong.

        """;
    private boolean ownsConnection(Agent agent) { return !agent.bbInstanceId.isBlank() && BbSetup.get().isCurrent(agent.bbInstanceId); }
    /** Whether the agent's conversation is in a BB other than the one this game runs, which it can't reach. */
    private boolean inAnotherBb(Agent agent) {
        String current=BbSetup.get().instanceId();
        return !ownsConnection(agent) && !current.isBlank() && !agent.bbInstanceId.equals(current);
    }
    private JsonObject worldView() {
        var world=worldView(game.get().worldInfo(),BbSetup.get().instanceId());
        world.addProperty("session",Objects.toString(worldSession.get(),""));
        return world;
    }
    private JsonObject worldView(JsonObject world,String instance) {
        world.addProperty("worldProjectId",instance.equals(connectedInstance) ? worldProjectId : "");
        // This computer's player, whose agents these are, and whether they joined someone else's world.
        world.addProperty("player",net.minecraft.client.Minecraft.getInstance().getUser().getName());
        world.addProperty("joined",game.get().joined());
        // Whether this player's world is open to others now.
        var server=net.minecraft.client.Minecraft.getInstance().getSingleplayerServer();
        world.addProperty("published",server!=null && server.isPublished());
        return world;
    }
    private synchronized Agent require(String id) {
        if(!currentSession(loadedSession)) throw new IllegalStateException("world_session_changed");
        var agent=agents.get(id); if(agent==null) throw new IllegalArgumentException("That agent no longer exists."); return agent;
    }
    private boolean currentSession(String session) { return session!=null && session.equals(loadedSession) && session.equals(worldSession.get()); }
    private boolean currentAgent(Agent agent,String session) { return currentSession(session) && agents.get(agent.id)==agent; }
    private void requireCurrent(Agent agent,String session) { if(!currentAgent(agent,session)) throw new IllegalStateException("world_session_changed"); }
    synchronized String findByBody(UUID body) { return currentSession(loadedSession) ? agents.values().stream().filter(a -> a.body!=null && a.body.entityUuid().equals(body.toString()) && game.get().belongsToCurrentWorld(a.body)).map(a -> a.id).findFirst().orElse(null) : null; }
    /** Null until this world's records load. BB connectivity is irrelevant: only local records own bodies. */
    synchronized GameAccess.BodyRecords bodyRecords() {
        if(!currentSession(loadedSession)) return null;
        var retained=agents.values().stream().filter(a -> !a.removed()).map(a -> a.id).collect(Collectors.toSet());
        return new GameAccess.BodyRecords(retained,Set.copyOf(agents.keySet()));
    }

    /** A loaded, tagged body observed by the owning server thread; never a replacement or recovery. */
    void bodyObserved(String id, GameAccess.Body observed, String session) {
        GameAccess.Body previous;
        synchronized(this) {
            if (!currentSession(session)) return;
            var agent = agents.get(id);
            if (agent == null || agent.removed() || agent.archived() || agent.body == null
                || !observed.world().equals(loadedWorldId)
                || !observed.world().equals(agent.body.world())
                || !observed.entityUuid().equals(agent.body.entityUuid())) return;
            // Seen here, a body lost while its agent was in another world with this id (GameAccess.reconcile) is back.
            boolean found = agent.bodyState == BodyState.LOST;
            if (found) agent.bodyState = BodyState.PRESENT;
            if (observed.equals(agent.body)) { if (found) save(); return; }
            previous = agent.body;
            agent.body = observed;
            save();
        }
        // Revoking queued work can complete callbacks into AgentService.
        game.get().forgetDimension(previous);
    }
    synchronized Map<String,GameAccess.AgentState> agentStates() {
        if(!connectedInstance.isBlank() && !BbSetup.get().isCurrent(connectedInstance)) {
            closeScopes(null,"bb_disconnected"); connected=false; connectedInstance=""; projectRows(new JsonArray());
        }
        var result=new HashMap<String,GameAccess.AgentState>();
        if(!currentSession(loadedSession)) return result;
        for(var agent:agents.values()) if(!agent.removed() && !agent.archived()) {
            String activity=connected && ownsConnection(agent) && text(agent.remote,"error").isBlank() && agent.remote.has("activity")
                ? text(agent.remote,"activity") : "idle";
            boolean active = connected && ownsConnection(agent) && (flag(agent.remote,"hasPendingInteraction")
                || Set.of("active","pending","starting","stopping").contains(text(agent.remote,"status")));
            result.put(agent.id,new GameAccess.AgentState(agent.projectId,activity,minecraftAccess(agent),finishedAt(agent),
                agent.body,agent.threadId,active,BodySettings.mode(agent.settings),flag(agent.settings,"modder"),
                agent.settings.has("behavior") ? text(agent.settings,"behavior") : "stand",
                reflex(agent),swim(agent),obj(agent.settings,"behaviors").deepCopy()));
        }
        return result;
    }
    /**
     * When BB was last read showing this agent's turn finished: idle or failed, with nothing awaiting the user.
     * 0 while running, waiting, unknown or disconnected, which never count as finished.
     */
    private long finishedAt(Agent agent) {
        var view=agent.remote;
        if(!connected || !ownsConnection(agent) || !text(view,"error").isBlank() || flag(view,"hasPendingInteraction")
            || !Set.of("idle","error").contains(text(view,"status"))) return 0;
        return JsonState.time(view,"observedAt");
    }
    /** Client thread, each tick: the agent lists, nametags and projects are built afresh when next read. */
    synchronized void tick() { listed=null; worldListed=null; tagged=null; projects=null; }
    @Override public synchronized JsonArray list() {
        if(listed==null) { listed=new JsonArray(); if(currentSession(loadedSession)) for(var agent:agents.values()) if(!agent.deleted()) listed.add(snapshot(agent.id)); }
        return listed;
    }
    @Override public synchronized JsonArray worldAgents() {
        if(worldListed==null) { worldListed=new JsonArray(); if(currentSession(loadedSession)) for(var agent:agents.values()) if(!agent.removed() && !agent.archived() && game.get().belongsToCurrentWorld(agent.body)) worldListed.add(snapshot(agent.id)); }
        return worldListed;
    }
    /** Each embodied agent by its body's entity id, so nearby entities resolve without a search each. */
    synchronized Map<UUID,String> bodies() {
        if (!currentSession(loadedSession)) return Map.of();
        var bodies = new HashMap<UUID,String>();
        for (var agent : agents.values())
            if (!agent.removed() && !agent.archived() && game.get().belongsToCurrentWorld(agent.body) && agent.body.entityUuid() != null)
                try { bodies.put(UUID.fromString(agent.body.entityUuid()), agent.id); } catch (IllegalArgumentException ignored) {}
        return bodies;
    }
    /** Who an agent's line in your chat is from. */
    private toomanyagents.ui.AgentChatLines.Who who(Agent agent) {
        var project = ownsConnection(agent) ? projectLabel(agent.projectId) : null;
        return new toomanyagents.ui.AgentChatLines.Who(agent.id, agent.name, project == null ? text(agent.remote, "projectColor") : project.color(), text(agent.settings, "mob"),
            variant(agent, agent.body == null ? new JsonObject() : game.get().cached(agent.body)));
    }
    /** An agent's variants as its body is now, or as they were last recorded while it isn't loaded. */
    private static String variant(Agent agent, JsonObject live) { return text(live.has("variant") ? live : agent.settings, "variant"); }
    /** Only the fields drawn above bodies. Built once per client tick for nametags, what agents say and other players. */
    synchronized Map<UUID, NameTag> nameTags() {
        if (!currentSession(loadedSession)) return Map.of();
        if (tagged != null) return tagged;
        var tags = new HashMap<UUID, NameTag>();
        for (var agent : agents.values()) {
            if (agent.removed() || agent.archived() || !game.get().belongsToCurrentWorld(agent.body) || agent.body.entityUuid() == null) continue;
            var view = agent.remote;
            boolean owned = ownsConnection(agent);
            var project = owned ? projectLabel(agent.projectId) : null;
            boolean speaking = connected && owned && text(view, "error").isBlank() && !text(view, "status").equals("disconnected");
            // A pending approval or question comes first; otherwise what the agent said in its turn.
            var waiting = speaking ? AgentInteractions.pending(view) : null;
            var speech = speaking && waiting == null ? obj(view, "speech") : null;
            String kind = waiting != null ? AgentInteractions.kind(waiting) : speech != null ? text(speech, "kind") : "";
            var said = kind.isEmpty() ? null : Speech.said(kind, waiting != null ? AgentInteractions.said(waiting) : text(speech, "text"));
            // A request is from when it was asked, a reply from when the agent last wanted you; a turn's passing words carry no time.
            long saidAt = waiting != null ? JsonState.time(waiting, "createdAt") : kind.equals("reply") ? JsonState.time(view, "latestAttentionAt") : 0;
            var tag = new NameTag(agent.name, text(agent.threadId.isBlank() ? agent.spawn : view, "providerId"),
                project == null ? text(view, "projectColor") : project.color(), toomanyagents.ui.AgentUiAccess.task(view),
                kind, said == null ? "" : said.text(), said != null && said.more(), saidAt, waiting == null ? "" : text(waiting, "id"), idleScripts.containsKey(agent.id) || runScripts.containsKey(agent.id));
            try { tags.put(UUID.fromString(agent.body.entityUuid()), tag); } catch (IllegalArgumentException ignored) {}
        }
        return tagged = Collections.unmodifiableMap(tags);
    }
    /** What other players see of these agents: the nametag and speech, without the task or a pending approval or question. */
    JsonObject publicTags() {
        var rows = new JsonObject();
        nameTags().forEach((body, tag) -> {
            boolean asks = !tag.interaction().isEmpty();
            rows.add(body.toString(), object("name", tag.name(), "provider", tag.providerId(), "color", tag.projectColor(),
                "speechKind", asks ? "" : tag.speechKind(), "speechText", asks ? "" : tag.speechText(), "scripted", tag.scripted()));
        });
        return rows;
    }
    /** Other players' public tags, as the host sends them to this player, captioned with their owner's name. */
    void otherAgents(JsonObject tags) {
        var next = new HashMap<UUID, NameTag>();
        for (var entry : tags.entrySet()) {
            if (!(entry.getValue() instanceof JsonObject row)) continue;
            try { next.put(UUID.fromString(entry.getKey()), NameTag.other(row)); }
            catch (IllegalArgumentException ignored) {}
        }
        others = Map.copyOf(next);
    }
    /** Other players' agents by body: drawn like these, but never opened here. */
    Map<UUID, NameTag> others() { return others; }
    @Override public synchronized JsonObject snapshot(String id) {
        var agent=agents.get(id); if(agent==null || !currentSession(loadedSession)) return object("id",id,"status","unavailable");
        String agentError=text(agent.remote,"error");
        // Only the top level is copied: remote's nested values are only ever replaced, never changed, and no reader changes them.
        var state=new JsonObject();
        for(var entry:agent.remote.entrySet()) state.add(entry.getKey(),entry.getValue());
        var project=ownsConnection(agent) ? projectLabel(agent.projectId) : null;
        if(project!=null) {
            state.addProperty("projectColor",project.color());
            state.addProperty("projectName",project.name());
        }
        var physical=object("id",agent.id,"name",agent.name,"body",agent.body,"settings",shown(agent),"projectId",agent.projectId,
            "threadId",agent.threadId,"bbInstanceId",agent.bbInstanceId,"connectionId",connectionId,"bodyState",name(agent.bodyState),"conversation",name(agent.conversation),
            "minecraftAccess",minecraftAccess(agent),"stationId",game.get().stationId(agent.id),"currentWorld",game.get().belongsToCurrentWorld(agent.body),
            "mob",text(agent.settings,"mob"),"gamePaused",game.get().isPaused(),"undoable",game.get().undoable(agent.id));
        for(var entry:physical.entrySet()) state.add(entry.getKey(),entry.getValue());
        if(agent.threadId.isBlank()) { state.add("executionOptions",agent.spawn); state.addProperty("providerId",text(agent.spawn,"providerId")); }
        if(!state.has("status")) state.addProperty("status","idle");
        if(!state.has("activity")) state.addProperty("activity","idle");
        if(!connected || !ownsConnection(agent) || !agentError.isBlank()) {
            state.addProperty("status","disconnected"); state.addProperty("activity","idle"); state.addProperty("canSteer",false); state.add("speech",JsonNull.INSTANCE);
        }
        var live=agent.body==null?new JsonObject():game.get().cached(agent.body);
        state.addProperty("bodyLoaded",!live.isEmpty());
        var position=agent.body==null?null:game.get().position(agent.body);
        if(position!=null) state.add("position",position);
        if(live.has("action")) state.add("action",live.get("action"));
        if(live.has("vitals")) state.add("vitals",live.get("vitals"));
        state.addProperty("variant",variant(agent,live));
        state.addProperty("idleRunning",idleScripts.containsKey(agent.id));
        state.addProperty("scriptRunning",runScripts.containsKey(agent.id));
        int pending=scopes.entrySet().stream().filter(e -> agent.id.equals(scopeAgents.get(e.getKey()))).mapToInt(e -> e.getValue().pendingCount()).sum();
        state.addProperty("pendingWorldTools",pending); state.addProperty("waitingForGame",game.get().isPaused() && pending>0);
        if(!ownsConnection(agent)) state.addProperty("error",inAnotherBb(agent)
            ? "This agent's conversation is in another BB, not the one this game runs." : "BB isn't connected yet.");
        else if(!agentError.isBlank()) state.addProperty("error",agentError);
        else if(!error.isBlank()) state.addProperty("error",error);
        return state;
    }
    @Override public CompletableFuture<Void> markUnread(String id) { showRead(id,false); return agentRpc("agent.markUnread",id,new JsonObject()).thenApply(done -> null); }
    @Override public synchronized void markRead(String id,long version) {
        if(!currentSession(loadedSession) || !connected || require(id).threadId.isBlank()) return;
        showRead(id,true);
        agentRpc("agent.markRead",id,new JsonObject()).exceptionally(f -> null);
    }
    /** Shows an agent read or unread at once. BB's own word on it follows with the next sync and replaces this. */
    private synchronized void showRead(String id,boolean read) {
        var agent=agents.get(id); if(agent==null) return;
        tagged=null;
        agent.remote.addProperty("lastReadAt",read ? Math.max(System.currentTimeMillis(),JsonState.time(agent.remote,"latestAttentionAt")) : 0);
        // An unread reply is what the agent says; once read it says nothing.
        if(read && text(obj(agent.remote,"speech"),"kind").equals("reply")) agent.remote.add("speech",JsonNull.INSTANCE);
    }
    public CompletableFuture<JsonObject> backendStatus() { return rpc("backend.status",new JsonObject()).thenApply(value -> { var status=value.getAsJsonObject(); status.addProperty("connected",connected); status.addProperty("error",error); return status; }).exceptionally(failure -> object("connected",false,"error",message(failure))); }
    @Override public CompletableFuture<JsonObject> backendConfig() { return rpc("system.config",new JsonObject()).thenApply(JsonElement::getAsJsonObject); }
    /** This player's project folder for the world, hosted or joined, where world agents work; null until a world loads. */
    @Override public synchronized Path worldWorkspace() { return !currentSession(loadedSession) ? null : LocalState.root().resolve("workspaces").resolve(loadedWorldId); }
    @Override public CompletableFuture<?> setSteerOnEnter(boolean steer) { return rpc("system.steerOnEnter",object("steer",steer)); }
    @Override public CompletableFuture<JsonObject> projectExecutionOptions(String projectId) {
        return rpc("project.executionOptions",object("projectId",projectId)).thenApply(value -> value.isJsonObject()?value.getAsJsonObject():new JsonObject());
    }
    @Override public CompletableFuture<JsonObject> usage(String hostId, String providerId) {
        var args=new JsonObject(); if(hostId!=null && !hostId.isBlank()) args.addProperty("hostId",hostId);
        if(providerId!=null && !providerId.isBlank()) args.addProperty("providerId",providerId);
        return rpc("usage",args).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<Integer> finishedTurns(int enough) {
        return rpc("turns.finished",object("enough",enough)).thenApply(value -> value.getAsJsonObject().get("count").getAsInt());
    }
    @Override public CompletableFuture<JsonObject> machines() { return rpc("machines",new JsonObject()).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> searchAgents(String query) { return rpc("agent.search",object("query",query)).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> searchSessions(String query,int limit,boolean fresh) {
        return rpc("session.search",object("query",query,"limit",limit,"fresh",fresh)).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> openSession(JsonObject session) { return rpc("session.open",object("session",session)).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> updates() { return rpc("updates",new JsonObject()).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> catalog() { return catalog(""); }
    @Override public CompletableFuture<JsonObject> catalog(String providerId) { return catalog(providerId,"",""); }
    @Override public CompletableFuture<JsonObject> discoveredCatalog(String providerId) { return catalog(providerId,"","",true); }
    @Override public CompletableFuture<JsonObject> catalog(String providerId,String environmentId,String hostId) { return catalog(providerId,environmentId,hostId,false); }
    private CompletableFuture<JsonObject> catalog(String providerId,String environmentId,String hostId,boolean discover) {
        var args=new JsonObject(); if(providerId!=null && !providerId.isBlank()) args.addProperty("providerId",providerId);
        if(discover) args.addProperty("discover",true);
        if(environmentId!=null && !environmentId.isBlank()) args.addProperty("environmentId",environmentId);
        else if(hostId!=null && !hostId.isBlank()) args.addProperty("hostId",hostId);
        return rpc("catalog",args).thenCombine(game.get().mobs(),(value,mobs) -> {
            var result=value.getAsJsonObject().deepCopy(); var all=new JsonArray(); for(var mob:mobs) all.add(text(mob.getAsJsonObject(),"id"));
            result.add("allMobs",all); return result;
        });
    }
    /** Refuses an agent a mob the player didn't choose for new agents; blank leaves it to the defaults. */
    private CompletableFuture<Void> allowMob(String mob) {
        if(mob.isBlank()) return CompletableFuture.completedFuture(null);
        var settings=TooManyAgentsClientSettings.get();
        var providers=!settings.mobsByProvider() ? CompletableFuture.completedFuture(List.<String>of())
            : rpc("catalog",new JsonObject()).thenApply(catalog -> array(catalog.getAsJsonObject(),"providers").asList().stream().map(row -> text(row.getAsJsonObject(),"id")).toList());
        return providers.thenCompose(ids -> {
            var allowed=settings.selectedMobs(ids);
            return allowed.isEmpty() || allowed.contains(mob) ? CompletableFuture.completedFuture(null)
                : failed("Mobs are limited to your player's selection. Choose one of: "+allowed.stream().sorted().collect(Collectors.joining(", "))+".");
        });
    }
    @Override public CompletableFuture<JsonObject> composer(String agentId,String op,JsonObject arguments) {
        var reply=agentId==null || agentId.isBlank() ? rpc(op,arguments.deepCopy()) : agentRpc(op,agentId,arguments);
        return reply.thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> projectCreationOptions(String projectId) {
        return rpc("project.creationOptions",object("projectId",projectId)).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> blockAction(JsonObject request) { return game.get().blockUi(request.deepCopy(),worldSession.get()); }

    @Override public synchronized JsonObject projects() {
        var info=TooManyAgentsClient.worldInfo();
        if(projects==null || projectsFrom!=info) { projects=object("projects",projectRows,"world",worldView()); projectsFrom=info; }
        return projects;
    }
    @Override public CompletableFuture<JsonObject> projectCommand(JsonObject request) { return guarded(() -> {
        String operation=text(request,"operation");
        if(operation.equals("world-remove-unowned")) return game.get().worldCommand(request.deepCopy(),worldSession.get());
        // A resolved world can load its agents now rather than at the next poll.
        if(operation.equals("world-resolve")) return game.get().worldCommand(request.deepCopy(),worldSession.get()).thenApply(result -> { polling.execute(this::sync); return result; });
        CompletableFuture<JsonElement> response;
        if(operation.equals("remove")) {
            JsonObject removal; String session=loadedSession, project=text(request,"projectId");
            synchronized(this) {
                var world=game.get().worldInfo(); // Serialized snapshot published by the server thread.
                if(!currentSession(loadedSession) || !Objects.equals(loadedWorldId,text(world,"id"))
                    || !Objects.equals(loadedWorldId,game.get().currentWorldId())) throw new IllegalStateException("world_session_changed");
                if(worldProject(project)) throw new IllegalArgumentException("This world's project has no removable project settings.");
                // Its bodies block removal, archived ones too, since restoring brings them back. Its stations stay, blank.
                var bodies=agents.values().stream().filter(a -> !a.removed() && a.projectId.equals(project)).map(a -> a.name).toList();
                if(!bodies.isEmpty()) throw new IllegalStateException("Remove its agents first: "+String.join(", ",bodies)+".");
                removal=request.deepCopy(); removal.addProperty("op","project.remove");
                removal.addProperty("worldId",loadedWorldId); removal.addProperty("worldSessionId",loadedSession);
            }
            // BB owns deletion. Do not hold the body lock while contacting it.
            response=rpc("project.remove",removal).thenCompose(done -> game.get().projectRemoved(project,session).thenApply(cleared -> done));
        } else response=rpc("project."+operation,request);
        if(Set.of("create","import","configure","at").contains(operation)) return response.thenApplyAsync(done -> {
            // Publish new or renamed projects before a block screen shows them or tries to bind them. sync reports its own errors;
            // a catalog failure must not turn a completed creation into an invitation to create it again.
            sync();
            return done.getAsJsonObject();
        },polling);
        return response.thenApply(JsonElement::getAsJsonObject).whenComplete((done,failure) -> polling.execute(this::sync));
    }); }

    @Override public CompletableFuture<String> look(String mob,String agentId,net.minecraft.core.BlockPos at) { return game.get().look(mob,agentId,at); }

    @Override public CompletableFuture<String> spawn(JsonObject request) {
        // A continued session's folder becomes a project now if it isn't in one, and the project gets the session's extra folders.
        var session=obj(request,"session");
        String world=worldSession.get();
        var extra=session.has("extra") && !session.has("leaveExtra") ? session.getAsJsonArray("extra") : new JsonArray();
        if(request.has("session") && (text(request,"projectId").isBlank() || !extra.isEmpty()))
            return projectCommand(object("operation","at","projectId",text(request,"projectId"),"folder",text(session,"root"),"extra",extra)).thenCompose(project -> {
                var placed=request.deepCopy(); placed.getAsJsonObject("session").remove("extra");
                return spawnIn(project,placed,world);
            });
        var made=obj(request,"newProject");
        if(!made.isEmpty()) return projectCommand(object("operation","create","folder",text(made,"folder"),"extra",new JsonArray())).thenCompose(project -> spawnIn(project,request.deepCopy(),world));
        useProject(text(request,"projectId"));
        var draft=request.deepCopy();
        // What the player saw of the session stays out of the agent's record, which other agents can read.
        if(draft.has("session")) draft.add("session",object("ours",session.get("ours"),"providerId",text(session,"providerId"),"id",text(session,"id")));
        return rpc("agent.create",object("request",draft)).thenApply(result -> text(result.getAsJsonObject(),"agentId"));
    }

    /** Spawns in a project made for it, unless the player went to another world meanwhile. */
    private CompletableFuture<String> spawnIn(JsonObject project,JsonObject request,String world) {
        if(world==null || !world.equals(worldSession.get())) return failed("You left the world before the agent spawned.");
        request.add("projectId",project.get("id")); request.remove("newProject");
        return spawn(request);
    }

    /** Where a summoning bow's cast landed or an agent asked for, or null to spawn where the player looks or in front of the agent. */
    private static net.minecraft.core.BlockPos spawnAt(JsonObject request) {
        if(!(request.get("spawnAt") instanceof JsonObject at)) return null;
        try { return new net.minecraft.core.BlockPos(at.get("x").getAsInt(),at.get("y").getAsInt(),at.get("z").getAsInt()); }
        catch(RuntimeException malformed) { return null; }
    }

    /** The id a draft chose for its agent, so the body has the look its ghost showed; a new one when it chose none or that one is taken. */
    private synchronized String newAgentId(JsonObject request) {
        try {
            String chosen=UUID.fromString(text(request,"newAgentId")).toString();
            if(!agents.containsKey(chosen)) return chosen;
        } catch(IllegalArgumentException none) {}
        return UUID.randomUUID().toString();
    }

    /**
     * Creates and saves a physical body. BB choices are opaque draft data owned by the plugin. A world agent's own
     * project gives Minecraft access; any other project is a project agent's, which may start at one of its stations.
     */
    private CompletableFuture<Agent> createBody(JsonObject request,Agent caller,String session,World.Scope scope,long expiresAt) {
        String stationId=text(request,"stationId"), requestedProject=text(request,"projectId");
        // "world" names this world's project only in requests; the plugin normally resolves it first.
        String projectId=requestedProject.equals("world") ? text(worldView(),"worldProjectId") : requestedProject;
        if(projectId.isBlank()) return failed("Choose a project.");
        boolean world=worldProject(projectId);
        synchronized(this) {
            if(!world && projectRows.asList().stream().noneMatch(row -> text(row.getAsJsonObject(),"id").equals(projectId) && !text(row.getAsJsonObject(),"kind").equals("world")))
                return failed("Choose this world's project or one of BB's projects. Another world's project can't be used.");
        }
        // Minecraft access is the world's to give: a project agent can start agents in any project but this world's.
        if(caller!=null && !minecraftAccess(caller) && world) return failed("A project agent can't spawn a world agent. Choose one of BB's projects.");
        if(world && obj(request,"draft").has("session")) return failed("Only a project agent can continue a session.");
        if(world && !stationId.isBlank()) return failed("Stations are for project agents. Spawn a world agent without a station.");
        if(!TooManyAgentsClientSettings.get().spawns(world))
            return failed("Spawning "+(world ? "world" : "project")+" agents is turned off in Too Many Agents settings.");
        // Explicit choices win. A station supplies its own mob; a loose agent starts from its parent's settings,
        // then the mod's defaults fill what the parent lacks, such as a world parent's project child's behaviors.
        var parent=stationId.isBlank() ? agentForThread(text(obj(request,"draft"),"parentThreadId")) : null;
        var settings=parent!=null ? BodySettings.copy(parent.settings) : new JsonObject();
        settings.remove("name");
        // An idle script lives in its agent's own working folder, and Keep going mode and Modder are the player's choice, not the parent's.
        settings.remove("idleScript");
        settings.remove("keepGoing");
        settings.remove("modder");
        // A stationed agent's own behaviors fill the states its station leaves unset.
        TooManyAgentsClientSettings.get().addSpawnDefaults(settings);
        for(var entry:BodySettings.copy(obj(request,"settings")).entrySet()) settings.add(entry.getKey(),entry.getValue());
        // Only world agents have a game mode; project agents keep their behaviors alone.
        BodySettings.forProject(settings,world);
        if(world && !settings.has("mode")) settings.addProperty("mode","survival");
        if(world && !settings.has("behavior")) settings.addProperty("behavior","stand");
        if(world) {
            var mode=BodySettings.mode(text(settings,"mode"));
            var cap=modeCap;
            var callerMode=caller==null ? null : mode(caller,cap);
            // A mode asked for above the player's cap or the caller's is refused. A default or a parent's is lowered to the
            // caller's, and plays lowered to the cap, as theirs does.
            if(!obj(request,"settings").has("mode")) settings.addProperty("mode",mode.atMost(caller==null ? null : BodySettings.mode(caller.settings)).id);
            else if(mode.above(cap)) return failed(BodySettings.aboveCap(cap));
            else if(mode.above(callerMode)) return failed("An agent can't get a game mode above its caller's ("+callerMode.label+").");
            if(flag(settings,"modder")) {
                if(game.get().joined()) return failed(BodySettings.MODDERS_ARE_THE_HOSTS);
                if(caller!=null && !flag(caller.settings,"modder")) return failed("You aren't a Modder, so you can't make another agent one.");
            }
        }
        synchronized(this) {
            if(!currentSession(session)) return failed("world_session_changed");
            if(text(settings,"name").isBlank()) settings.addProperty("name",TooManyAgentsClientSettings.get().newName(agents.values().stream().map(a -> a.name).collect(Collectors.toSet())));
        }
        validateBody(settings);
        String id=newAgentId(request), name=text(settings,"name"), mob=text(settings,"mob");
        var agent=new Agent(); agent.id=id; agent.name=name; agent.projectId=projectId; agent.bbInstanceId=text(request,"bbInstanceId");
        agent.settings=settings; agent.spawn=obj(request,"draft").deepCopy();
        java.util.function.BiConsumer<GameAccess.Body,GameAccess.SpawnPoint> remember = (created,point) -> {
            synchronized(this) {
                if(!currentSession(session)) throw new StaleSessionException();
                agent.body=created; agent.spawnPoint=point;
                agents.put(id,agent);
            }
            // The world must never contain an agent whose local ownership was not saved first. A guest's body is already
            // in the host's world when this runs on the link's thread, which mustn't wait on the disk: its save is queued in order.
            try {
                if(game.get().joined()) save().exceptionally(failure -> { com.mojang.logging.LogUtils.getLogger().warn("Could not save agent {}",id,failure); return null; });
                else save().join();
            }
            catch (RuntimeException failure) {
                synchronized(this) { agents.remove(id,agent); }
                throw failure;
            }
        };
        // Mobs go explicit, then station, then parent, then the mod's default mobs.
        String fallback=TooManyAgentsClientSettings.get().fallbackMob(text(obj(request,"draft"),"providerId"));
        var spawned=!stationId.isBlank()
            ? game.get().spawnAtStation(name,mob,fallback,id,projectId,stationId,session,scope,expiresAt,remember)
            : caller==null ? game.get().spawn(name,mob.isBlank()?fallback:mob,id,spawnAt(request),session,expiresAt,remember)
            : game.get().spawnNear(name,mob.isBlank()?fallback:mob,id,caller.body,spawnAt(request),session,scope,expiresAt,remember);
        return spawned.exceptionallyCompose(failure -> {
            Throwable cause=failure;
            while(cause instanceof CompletionException && cause.getCause()!=null) cause=cause.getCause();
            if(cause instanceof GameAccess.SpawnRejected) {
                synchronized(this) {
                    if(currentAgent(agent,session)) { agents.remove(id); return save().thenCompose(done -> CompletableFuture.failedFuture(failure)); }
                }
            }
            return CompletableFuture.failedFuture(failure);
        }).thenCompose(created -> {
            synchronized(this) { requireCurrent(agent,session); }
            return game.get().updateSettings(created,session,settings);
        }).thenCompose(updated -> {
            synchronized(this) { requireCurrent(agent,session); agent.body=updated; adopt(agent,game.get().settings(updated)); }
            return save().thenApply(done -> agent);
        });
    }
    private CompletableFuture<Void> bind(String id,String threadId,String nonce,String session,String instance) {
        var agent=agents.get(id);
        if(!currentSession(session) || agent==null || !agent.bbInstanceId.isBlank() && !agent.bbInstanceId.equals(instance)
            || !agent.threadId.isBlank() || nonce.isBlank() || !agent.startNonce.equals(nonce)) return CompletableFuture.completedFuture(null);
        agent.bbInstanceId=instance; agent.threadId=threadId; agent.startNonce=""; agent.spawn=new JsonObject();
        return save();
    }
    private JsonObject bodyRecord(Agent agent) {
        return object("agentId",agent.id,"name",agent.name,"threadId",agent.threadId,"projectId",agent.projectId,
            "minecraftAccess",minecraftAccess(agent),"stationId",game.get().stationId(agent.id),"settings",shown(agent),"draft",agent.spawn,"body",agent.body,
            "bodyState",name(agent.bodyState),"conversation",name(agent.conversation),"startNonce",agent.startNonce);
    }
    @Override public CompletableFuture<Void> updateSettings(String id,JsonObject settings) {
        return agentRpc("agent.settings",id,object("settings",settings)).thenApply(done -> null);
    }
    /** The entity's own name, mob and variants; this record owns the other body settings. */
    private void adopt(Agent agent,JsonObject entity) {
        for(var key:List.of("name","mob","variant")) if(entity.has(key)) agent.settings.add(key,entity.get(key));
    }
    private CompletableFuture<Void> updateBodySettings(Agent agent,JsonObject settings,String session) {
        var physical=BodySettings.copy(settings);
        settleKind(agent,physical);
        validateBody(physical);
        var cap=modeCap;
        // Settings sent back as shown carry the mode the agent plays with, which leaves what was chosen as it is.
        if(physical.has("mode") && BodySettings.mode(text(physical,"mode"))==mode(agent,cap)) physical.remove("mode");
        if(physical.has("mode") && BodySettings.mode(text(physical,"mode")).above(cap)) return failed(BodySettings.aboveCap(cap));
        if(flag(physical,"modder") && game.get().joined()) return failed(BodySettings.MODDERS_ARE_THE_HOSTS);
        // Only name, mob and mode need the body. The rest are the record's alone, saved while the body is dead, far away or put away.
        if(List.of("name","mob","mode").stream().noneMatch(physical::has)) {
            synchronized(this) { requireCurrent(agent,session); for(var entry:physical.entrySet()) agent.settings.add(entry.getKey(),entry.getValue()); }
            return save();
        }
        return game.get().updateSettings(agent.body,session,physical).thenCompose(body -> {
            synchronized(this) {
                requireCurrent(agent,session); agent.body=body;
                for(var entry:physical.entrySet()) agent.settings.add(entry.getKey(),entry.getValue());
                adopt(agent,game.get().settings(body));
                agent.name=text(agent.settings,"name");
            }
            return save();
        });
    }
    @Override public synchronized CompletableFuture<Void> openInventory(String id) { return guarded(() -> { var agent=require(id); return game.get().openInventory(agent.body,loadedSession,id,agent.name); }); }
    @Override public synchronized CompletableFuture<JsonObject> inventory(String id) { return guarded(() -> game.get().inventory(require(id).body,loadedSession)); }
    /** A died body respawns right away; any other lost body waits for checkBody. */
    synchronized void bodyLost(GameAccess.Body body,boolean died) {
        if(!currentSession(loadedSession)) return;
        for(var a:agents.values()) if(a.body!=null && a.body.entityUuid().equals(body.entityUuid()) && a.bodyState==BodyState.PRESENT) {
            a.bodyState=BodyState.LOST; closeScopes(a.id,"character_lost");
            if(died) respawn(a);
        }
        save();
    }
    // Each death is told once: bodyLost acts only on a present body, so a second report of one death finds it lost already.
    private void respawn(Agent a) {
        String session=loadedSession;
        settle(a,() -> game.get().respawnBody(a.body,a.id,a.settings,session).thenCompose(respawned -> {
            synchronized(this) { requireCurrent(a,session); a.body=respawned.body(); a.bodyState=BodyState.PRESENT; }
            notice(a.id,respawned.notice());
            return save();
        })).exceptionally(failure -> {
            com.mojang.logging.LogUtils.getLogger().warn("Could not respawn agent {}",a.id,failure);
            notice(a.id,"You died and couldn't respawn ("+message(failure)+"). You come back when your player next opens your chat.");
            return null;
        });
    }
    @Override public synchronized CompletableFuture<Void> checkBody(String id) { return guarded(() -> {
        var a=require(id); String session=loadedSession;
        return settle(a,() -> {
            synchronized(this) {
                requireCurrent(a,session);
                // Only an active agent gets its lost body back.
                if(a.bodyState!=BodyState.LOST || a.conversation!=Conversation.ACTIVE) return CompletableFuture.completedFuture(null);
            }
            return game.get().recoverBody(a.body,a.id,a.settings,session).thenCompose(given -> { synchronized(this) { requireCurrent(a,session); returned(a,given,"lost"); a.bodyState=BodyState.PRESENT; } return save(); });
        });
    }); }
    /** Your @mention in chat. A lost body comes back first, as when you open the agent's chat; the message goes either way. */
    CompletableFuture<Void> sendMention(String id,String message) { return sendMention(id,message,""); }
    /** With a note for the agent that you don't see, or an empty one. */
    CompletableFuture<Void> sendMention(String id,String message,String note) {
        return checkBody(id).exceptionally(failure -> null).thenCompose(done -> send(id,object("text",message,"note",note,"delivery","steer-if-active")));
    }
    // "mine>theirs" agent ids to when this player's agent last messaged another, which may answer it. Guarded by this.
    private final Map<String,Long> asked=new HashMap<>();
    private static final long ANSWER_MS=30*60_000;
    /**
     * Another player's message to one of these agents, or any agent's, from the world. Another player's, or their agent's,
     * reaches the agent only when this player lets other players message it; the world can't decide that for them. It
     * waits its turn: only the owner, and the owner's own agents, steer a working agent. An agent's carries its id, so it can be answered; its turn's
     * reply is for this player, as ever, so it isn't said in chat.
     */
    void told(String id,GameAccess.Speaker from,String text,boolean wake) {
        if(text.isBlank() || text.length()>256 || text.codePoints().anyMatch(c -> c<32 || c==127 || c==167)) return;
        if(from==null) { if(wake) wakingNotice(id,text); else notice(id,text); return; }
        boolean agent=from.agent().matches("[0-9a-f-]{36}");
        boolean own, answers;
        synchronized(this) {
            var target=agents.get(id); if(target==null || target.deleted()) return;
            // What this player's own records say, not what the world claims: whose agent spoke, and whether it answers one of these.
            own=agent && agents.get(from.agent()) instanceof Agent speaker && !speaker.deleted();
            asked.values().removeIf(at -> System.currentTimeMillis()-at>ANSWER_MS);
            answers=agent && from.reply() && asked.remove(id+">"+from.agent())!=null;
        }
        // An answer is chat this player's agents hear anyway; anything else from other players needs their messages taken.
        String others=otherPlayers();
        if(!own && !(answers ? others!=null && !"none".equals(others) : "direct".equals(others))) return;
        String name=from.name().strip();
        String speaker=agent ? (name.matches("[\\p{L}\\p{N} _'-]{1,32}") ? name : "An agent")+" (agent "+from.agent()+")"
            : name.matches("[A-Za-z0-9_]{1,16}") ? name : "A player";
        send(id,object("text",speaker+(answers || own && from.reply() ? " answers: " : " says: ")+text,"delivery",own ? "steer-if-active" : "queue"))
            .thenRun(() -> { if(!agent) AgentReplies.mentioned(id); })
            .exceptionally(failure -> { com.mojang.logging.LogUtils.getLogger().warn("Could not deliver another player's message to agent {}",id,failure); return null; });
    }
    /** Your agent's reply to a mention askedAgo milliseconds ago, said in chat by its body, in one line. */
    synchronized CompletableFuture<Void> say(String body,String text,long askedAgo) {
        return game.get().say(body,net.minecraft.util.StringUtil.trimChatMessage(text.replaceAll("[\\p{Cntrl}\\s§]+"," ").strip()),askedAgo,loadedSession);
    }
    /** Your message to another player's agent, by its body. False when its owner doesn't take your messages; the world told you why. */
    synchronized CompletableFuture<Boolean> tell(String body,String message) { return game.get().tell(body,message,loadedSession); }
    /** Speech to text by the voice service chosen in BB; prompt is vocabulary the speaker is likely to use. */
    CompletableFuture<String> transcribe(byte[] wav,String prompt) {
        return rpc("voice.transcribe",object("audio",Base64.getEncoder().encodeToString(wav),"prompt",prompt)).thenApply(reply -> text(reply.getAsJsonObject(),"text"));
    }
    /** Something you did with an agent moves its project up the sidebar. */
    private synchronized void used(String id) { var agent=agents.get(id); if(agent!=null) useProject(agent.projectId); }
    /** Every world's own project counts as one, so a new agent's default follows you between worlds. */
    private void useProject(String projectId) { TooManyAgentsClientSettings.get().useProject(projectId.equals("world") || worldProject(projectId) ? "world" : projectId); }
    @Override public CompletableFuture<Void> send(String id,JsonObject message) { return guarded(() -> {
        used(id);
        return agentRpc("agent.message",id,object("message",message)).thenApply(done -> null);
    }); }
    @Override public CompletableFuture<Void> steerQueued(String id,String messageId) { return agentRpc("agent.queue.steer",id,object("messageId",messageId)).thenApply(done -> null); }
    @Override public CompletableFuture<Void> retry(String id,String turnRequestId) { return agentRpc("agent.retry",id,object("turnRequestId",turnRequestId)).thenApply(done -> null); }
    @Override public CompletableFuture<Void> cancelQueued(String id,String messageId) { return agentRpc("agent.queue.cancel",id,object("messageId",messageId)).thenApply(done -> null); }
    @Override public CompletableFuture<JsonObject> holdQueued(String id,String messageId) { return agentRpc("agent.queue.hold",id,object("messageId",messageId)).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<Void> releaseQueued(String id,String messageId) { return agentRpc("agent.queue.release",id,object("messageId",messageId)).thenApply(done -> null); }
    @Override public CompletableFuture<JsonObject> updateQueued(String id,String messageId,long expectedUpdatedAt,JsonArray input) {
        return agentRpc("agent.queue.update",id,object("messageId",messageId,"expectedUpdatedAt",expectedUpdatedAt,"input",input)).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> transcript(String id,JsonObject query) { return agentRpc("timeline",id,object("query",query)).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> chatAsset(String id,String kind,String source,int pixels) {
        return agentRpc("chat.asset",id,object("kind",kind,"source",source,"pixels",pixels)).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> locateChatLink(String id,String target) {
        return agentRpc("chat.locate",id,object("target",target)).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> diagram(String source,int pixels) {
        return rpc("chat.asset",object("kind","mermaid","source",source,"pixels",pixels)).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> timelineTurnSummaryDetails(String id,JsonObject query) { return agentRpc("timeline.summary",id,object("query",query)).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<Void> respond(String id,String requestId,JsonObject resolution) { used(id); return agentRpc("interaction.resolve",id,object("interactionId",requestId,"resolution",resolution)).thenApply(done -> null); }
    @Override public CompletableFuture<Void> submitForm(String id,String requestId,JsonObject value) { used(id); return agentRpc("interaction.respond",id,object("interactionId",requestId,"value",value)).thenApply(done -> null); }
    @Override public CompletableFuture<Void> cancelForm(String id,String requestId) { return agentRpc("interaction.cancel",id,object("interactionId",requestId)).thenApply(done -> null); }
    @Override public CompletableFuture<JsonObject> createSideChat(String id,String anchorText,long sourceSeqEnd) {
        var arguments=object("anchorText",anchorText);
        if(sourceSeqEnd>=0) arguments.addProperty("sourceSeqEnd",sourceSeqEnd);
        return agentRpc("sidechat.create",id,arguments).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonElement> sideChat(String id,String sideChatId,String op,JsonObject arguments) {
        var request=arguments.deepCopy(); request.addProperty("sideChatId",sideChatId);
        return agentRpc(op,id,request);
    }
    @Override public synchronized CompletableFuture<JsonObject> undo(String id) { return guarded(() -> { require(id); return game.get().undo(id,loadedSession).thenApply(result -> { undone(id,result); return result; }); }); }
    /** Tells an agent that its player undid one of its turns, so it doesn't take the blocks' going for someone else's doing. */
    private void undone(String id,JsonObject result) {
        // Blocks someone had already put back count too, so the number is all of them the agent will find as before.
        int undone=result.get("undone").getAsInt(), back=undone+(result.has("back") ? result.get("back").getAsInt() : 0), left=result.get("left").getAsInt();
        if(undone>0) notice(id,"Your player pressed Undo on one of your turns, so "+(back==1 ? "the block you changed in it is back as it was" : "the "+back+" blocks you changed in it are back as they were")+" before it"
            +(left>0 ? ", apart from "+left+" changed again since" : "")+".");
    }
    @Override public synchronized CompletableFuture<Void> interrupt(String id) { return guarded(() -> {
        require(id);
        closeScopes(id,"interrupted");
        // The plugin knows of a conversation that has only just started before this does.
        return agentRpc("agent.stop",id,new JsonObject()).thenApply(done -> null);
    }); }
    @Override public synchronized CompletableFuture<Void> agentOptions(String id, JsonObject sessionOptions) { return guarded(() -> {
        require(id);
        var request=new JsonObject(); request.add("sessionOptions",sessionOptions);
        return agentRpc("agent.options",id,request).thenApply(done -> null);
    }); }
    @Override public CompletableFuture<Void> rememberAgentOptions(String providerId, JsonObject sessionOptions) {
        var request=new JsonObject(); request.addProperty("providerId",providerId); request.add("sessionOptions",sessionOptions);
        return rpc("options.remember",request).thenApply(done -> null);
    }
    @Override public synchronized CompletableFuture<Void> archiveConversation(String id,boolean archive) { return guarded(() -> {
        var agent=require(id); String session=loadedSession;
        if(agent.deleted()) return failed("This agent's conversation was deleted.");
        closeScopes(id,archive?"agent_archived":"agent_restored");
        // A conversation in another BB is left as it is there; the agent is archived in this game alone.
        boolean inBb=!agent.threadId.isBlank() && !inAnotherBb(agent);
        // Restoring brings the body back first, so one the world refuses leaves the agent archived, as it was.
        var body=!archive && agent.bodyState==BodyState.STORED ? settle(agent,() -> unarchive(agent,session)) : CompletableFuture.<Void>completedFuture(null);
        return body.thenCompose(ready -> inBb ? agentRpc("agent.archive",id,object("archived",archive)) : CompletableFuture.completedFuture(JsonNull.INSTANCE))
            .thenCompose(done -> {
                synchronized(this) {
                    requireCurrent(agent,session);
                    // Keep a bound body's local choice only when BB confirms its conversation is missing.
                    boolean local=!inBb || done.isJsonObject() && flag(done.getAsJsonObject(),"localArchive");
                    agent.localArchive=local;
                    if(local) agent.conversation=archive ? Conversation.ARCHIVED : Conversation.ACTIVE;
                    return save();
                }
            })
            .thenCompose(done -> applyBodyState(agent,archive?"suspended":"present",false,session)).thenCompose(done -> save());
    }); }
    @Override public synchronized CompletableFuture<Void> remove(String id,boolean archive) { return guarded(() -> {
        var agent=require(id); String session=loadedSession;
        if(archive) return archiveConversation(id,true);
        closeScopes(id,"character_removed");
        return settle(agent,() -> {
            CompletableFuture<Void> removed;
            synchronized(this) {
                requireCurrent(agent,session);
                if(agent.removed()) return CompletableFuture.completedFuture(null);
                removed=game.get().removeAgent(agent.body,session,agent.id,agent.bodyState!=BodyState.PRESENT)
                    .thenCompose(done -> { synchronized(this) { requireCurrent(agent,session); agent.bodyState=BodyState.REMOVED; } return save(); });
            }
            return removed.thenCompose(done -> game.get().releaseStation(agent.id,session));
        });
    }); }
    /** Development only: the plugin runs this tool for the agent, as a call from its thread. */
    CompletableFuture<JsonElement> devTool(String id,String tool,JsonObject arguments) {
        return agentRpc("dev.tool",id,object("tool",tool,"arguments",arguments));
    }
    synchronized CompletableFuture<JsonObject> call(String id,String tool,JsonObject arguments) {
        return guarded(() -> {
            var agent=require(id);
            if(tool.startsWith("screen_")) {
                // The same screen call an agent's thread makes, so development checks exercise its access and leases.
                if(agent.archived() || agent.deleted() || agent.threadId.isBlank()) return failed("This agent has no active conversation.");
                var requestId=UUID.randomUUID().toString();
                var scope=game.get().newToolScope(loadedSession);
                scopes.put(requestId,scope); scopeAgents.put(requestId,agent.id); screenScopes.add(requestId);
                localScreenScopes.add(requestId);
                return game.get().screen(scope,screenCaller(agent),tool,arguments,Long.MAX_VALUE).whenComplete((done,failure) -> screenFinished(requestId,scope));
            }
            return AgentSurface.call(minecraftAccess(agent),game.get(),agent.body,loadedSession,tool,arguments);
        });
    }

    private synchronized void screenFinished(String requestId,World.Scope scope) {
        if(scopes.remove(requestId)!=null) scope.close("tool_finished");
        scopeAgents.remove(requestId); screenScopes.remove(requestId);
        localScreenScopes.remove(requestId);
    }

    /**
     * The environment folder of this world's active agent on threadId, as its own plugin reports it now: {path, hostId,
     * machine}, with hostId blank on this computer. Null until BB is connected. File screens pin and confine themselves to it.
     */
    synchronized CompletableFuture<JsonObject> environment(String threadId) {
        if(!connected) return null;
        var agent=agents.values().stream().filter(row -> !threadId.isBlank() && row.threadId.equals(threadId) && !row.deleted() && !row.archived()).findFirst().orElse(null);
        if(agent==null) return failed("This agent is no longer active in this world.");
        return agentRpc("agent.environment",agent.id,new JsonObject()).thenApply(JsonElement::getAsJsonObject);
    }

    /** Starting folder for a player's workstation screen, using the server's published station links, on the station's machine. */
    synchronized CompletableFuture<JsonObject> screenFolder(String screenId) {
        if (!currentSession(loadedSession)) return null;
        var world = game.get().worldInfo();
        String stationId = "";
        for (var link : array(world, "screenLinks"))
            if (text(link.getAsJsonObject(), "screenId").equals(screenId)) stationId = text(link.getAsJsonObject(), "stationId");
        if (stationId.isBlank()) return null;
        for (var station : array(world, "stations")) {
            if (!text(station.getAsJsonObject(), "id").equals(stationId)) continue;
            var agent = agents.get(text(station.getAsJsonObject(), "agentId"));
            if (agent != null && !agent.deleted() && !agent.archived() && !agent.removed()) return environment(agent.threadId);
            String projectId = text(station.getAsJsonObject(), "projectId"), machine = text(station.getAsJsonObject(), "machine");
            for (var row : projectRows) {
                var project = row.getAsJsonObject();
                if (projectId.isBlank() || !text(project, "id").equals(projectId)) continue;
                for (var each : array(project, "folders")) {
                    var folder = each.getAsJsonObject();
                    boolean local = flag(folder, "local");
                    if (machine.isBlank() ? !local : !text(folder, "hostId").equals(machine)) continue;
                    var result = new JsonObject();
                    result.addProperty("path", text(folder, "path"));
                    result.addProperty("hostId", local ? "" : text(folder, "hostId"));
                    result.addProperty("machine", local ? "" : text(folder, "machine"));
                    return CompletableFuture.completedFuture(result);
                }
            }
        }
        return null;
    }
    @Override public CompletableFuture<JsonObject> terminalFolder(String terminalId) {
        var result = terminal("terminal.describe", object("terminalId", terminalId), "");
        return result == null ? failed(Errors.NOT_CONNECTED) : result;
    }
    synchronized boolean bbConnected() { return connected; }

    /** Terminal transport is called only by the native screen adapter; agent access is a read-only lookup. */
    synchronized CompletableFuture<JsonObject> terminal(String op, JsonObject args, String owner) {
        if (!connected) return null;
        if (!Set.of("terminal.create", "terminal.access", "terminal.output", "terminal.input", "terminal.resize", "terminal.describe",
                "machines", "files.open", "files.list", "files.read", "files.versions", "files.search", "files.changes", "files.diff").contains(op))
            return failed("Unknown terminal operation.");
        if (owner.isEmpty()) return rpc(op, args).thenApply(JsonElement::getAsJsonObject);
        if (!op.equals("terminal.access")) return failed("Agents cannot drive terminal sessions.");
        var agent = agents.values().stream().filter(row -> row.threadId.equals(owner) && !row.deleted() && !row.archived()).findFirst().orElse(null);
        if (agent == null) return failed("This agent is no longer active in this world.");
        return agentRpc(op, agent.id, args).thenApply(JsonElement::getAsJsonObject);
    }

    /** Who is calling a screen tool. Screens need no body; one that is present gives distances from it. */
    private ScreenTools.Caller screenCaller(Agent agent) {
        var threads=new HashMap<String,String>();
        for(var other:agents.values()) if(!other.deleted() && !other.threadId.isBlank()) threads.put(other.id,other.threadId);
        boolean present=!agent.removed() && agent.body!=null && game.get().belongsToCurrentWorld(agent.body);
        return new ScreenTools.Caller(agent.id,agent.threadId,agent.name,agent.projectId,present?UUID.fromString(agent.body.entityUuid()):null,threads);
    }

    static final class StaleSessionException extends IllegalStateException {
        StaleSessionException() { super("world_session_changed"); }
    }

    /** Requests from the BB plugin. Physical requests must come from the agent's own thread. */
    synchronized CompletableFuture<JsonObject> callback(JsonObject request) {
        return callback(request, null);
    }

    synchronized CompletableFuture<JsonObject> callback(JsonObject request, ScriptStream stream) {
        try {
            String session=worldSession.get(), op=text(request,"op"), requestId=text(request,"requestId");
            if(request.get("protocol").getAsInt()!=3) return failed("protocol_mismatch");
            if(session==null || !session.equals(loadedSession) || !session.equals(text(request,"worldSessionId"))
                || !loadedWorldId.equals(text(request,"worldId"))) return CompletableFuture.failedFuture(new StaleSessionException());
            if(BbSetup.get().installing() || !connectionId.equals(text(request,"connectionId"))) return CompletableFuture.failedFuture(new StaleSessionException());
            String instance=text(request,"bbInstanceId");
            // Setup may be unready for a moment. The BB's identity, not its readiness, says whether it owns the callback.
            if(instance.isBlank() || !instance.equals(BbSetup.get().instanceId())) return CompletableFuture.failedFuture(new StaleSessionException());
            var targetAgent=agents.get(text(request,"agentId"));
            if(targetAgent!=null && !op.equals("body.bind") && !targetAgent.bbInstanceId.equals(instance)) return failed("This agent belongs to another BB.");
            long expiresAt=GameAccess.gameDeadline(request.get("expiresAt").getAsLong());
            switch(op) {
                case "agents": {
                    var rows=new JsonArray();
                    for(var a:agents.values()) if(!a.deleted() && a.bbInstanceId.equals(instance)) rows.add(bodyRecord(a));
                    return CompletableFuture.completedFuture(object("agents",rows,"gamePaused",game.get().isPaused()));
                }
                case "body.bind": return bind(text(request,"agentId"),text(request,"threadId"),text(request,"nonce"),session,instance).thenApply(done -> new JsonObject());
                case "body.begin": {
                    var agent=require(text(request,"agentId"));
                    if(agent.removed() || agent.archived() || !agent.threadId.isBlank()) return failed("This agent can't start a new conversation.");
                    if(!agent.startNonce.isBlank()) return failed("A previous start has an unknown outcome. Inspect BB and reconnect before starting again.");
                    agent.startNonce=text(request,"nonce"); UUID.fromString(agent.startNonce);
                    return save().thenApply(done -> new JsonObject());
                }
                case "body.draft": {
                    var agent=require(text(request,"agentId"));
                    if(!agent.threadId.isBlank()) return failed("This agent already has a conversation.");
                    for(var entry:obj(request,"patch").entrySet()) agent.spawn.add(entry.getKey(),entry.getValue());
                    return save().thenApply(done -> new JsonObject());
                }
                case "body.settings": {
                    var agent=require(text(request,"agentId"));
                    var settings=obj(request,"settings"); String mob=text(settings,"mob");
                    return allowMob(mob.equals(text(agent.settings,"mob")) ? "" : mob)
                        .thenCompose(ok -> updateBodySettings(agent,settings,session)).thenApply(done -> new JsonObject());
                }
                case "body.sync": {
                    var agent=agents.get(text(request,"agentId"));
                    if(agent==null || !agent.threadId.equals(text(request,"threadId"))) return CompletableFuture.completedFuture(new JsonObject());
                    if(request.has("view")) agent.remote=obj(request,"view").deepCopy();
                    String project=text(request,"projectId");
                    if(!project.isBlank() && !project.equals(agent.projectId)) {
                        agent.projectId=project;
                        settleKind(agent,agent.settings);
                        boolean archived=agent.localArchive ? agent.archived() : text(request,"state").equals("suspended");
                        var released=archived ? game.get().releaseArchivedStation(agent.id,session) : game.get().releaseStation(agent.id,session);
                        return released.thenCompose(done -> save())
                            .thenCompose(done -> applyBodyState(agent,text(request,"state"),flag(request,"running"),session))
                            .thenApply(done -> new JsonObject());
                    }
                    return applyBodyState(agent,text(request,"state"),flag(request,"running"),session).thenApply(done -> new JsonObject());
                }
                case "world.workspace": {
                    Path path=worldWorkspace();
                    return CompletableFuture.supplyAsync(() -> {
                        try {
                            String folder=Files.createDirectories(path).toString();
                            // Where agents are told to look before they write one.
                            for(String shared : List.of("scripts","builds","tmp")) Files.createDirectories(path.resolve(shared));
                            // The notebook starts with what it is for, where agents see it as they write.
                            Path memory=path.resolve("memory.md");
                            if(Files.notExists(memory)) Files.writeString(memory,MEMORY);
                            return object("path",folder);
                        } catch(Exception failure) { throw new CompletionException(failure); }
                    },disk);
                }
                case "world.ownFolder": {
                    // An agent's folder apart from the world's shared one, starting empty.
                    var agent=require(text(request,"agentId"));
                    Path path=LocalState.root().resolve("own-folders").resolve(UUID.fromString(agent.id).toString());
                    return CompletableFuture.supplyAsync(() -> {
                        try { return object("path",Files.createDirectories(path).toString()); }
                        catch(Exception failure) { throw new CompletionException(failure); }
                    },disk);
                }
                case "world.project": {
                    synchronized(this) { if(instance.equals(connectedInstance)) worldProjectId=text(request,"projectId"); }
                    return CompletableFuture.completedFuture(new JsonObject());
                }
                case "communication": {
                    var sender=agents.get(text(request,"senderAgentId"));
                    var recipient=agents.get(text(request,"recipientAgentId"));
                    if(sender==null || recipient==null || sender.removed() || recipient.removed() || sender.archived() || recipient.archived()
                        || !sender.bbInstanceId.equals(instance) || !recipient.bbInstanceId.equals(instance)
                        || !sender.threadId.equals(text(request,"senderThreadId")) || !recipient.threadId.equals(text(request,"recipientThreadId")))
                        return CompletableFuture.completedFuture(new JsonObject());
                    String preview=text(request,"message");
                    // Only between agents with bodies in this world.
                    if(TooManyAgentsClientSettings.get().showAgentCommunication() && game.get().belongsToCurrentWorld(sender.body) && game.get().belongsToCurrentWorld(recipient.body))
                        toomanyagents.ui.AgentChatLines.messaged(who(sender),who(recipient),preview);
                    return CompletableFuture.completedFuture(new JsonObject());
                }
                case "cancel": {
                    String target=text(request,"cancelRequestId");
                    cancelled.add(target);
                    var scope=scopes.remove(target);
                    if(scope!=null) {
                        var agent=agents.get(scopeAgents.remove(target));
                        var scriptId=scopeScripts.remove(target);
                        scope.close("tool_cancelled");
                        // A screen call has nothing physical to stop, and the body may be busy with other work.
                        if(agent!=null && !screenScopes.remove(target)) game.get().requestActionStop(agent.body,session,scriptId);
                    }
                    return CompletableFuture.completedFuture(new JsonObject());
                }
                case "world_metadata": return game.get().worldMetadata(session,expiresAt).thenApply(world -> worldView(world,instance));
                // Mod settings belong to this installation and change on the client thread, like the settings screen.
                case "settings": {
                    var providers=providers(request);
                    return net.minecraft.client.Minecraft.getInstance().submit(() -> object("settings",ModSettings.rows(this,providers)));
                }
                case "settings.set": {
                    var providers=providers(request); String key=text(request,"key"), value=text(request,"value");
                    // Mob lists accept the mobs the settings screen offers, found on the server thread.
                    var mobs=key.equals("defaultMobs") || key.startsWith("providerMobs.") ? game.get().mobs() : CompletableFuture.completedFuture(new JsonArray());
                    return mobs.thenCompose(found -> net.minecraft.client.Minecraft.getInstance().submit(() -> ModSettings.set(this,providers,found,key,value))).thenCompose(row -> row);
                }
                case "station.configure": return allowMob(text(obj(request,"settings"),"mob"))
                    .thenCompose(ok -> game.get().configureStation(text(request,"station"),obj(request,"settings"),session,expiresAt));
                case "resourcepack": {
                    // A player's agents' resource packs and assets are their own game's, whoever hosts the world: this never reaches the world.
                    if(GameAccess.expired(expiresAt)) return failed("expired_before_execution");
                    var agent=require(text(request,"agentId"));
                    if(agent.archived() || agent.deleted() || agent.threadId.isBlank() || !agent.threadId.equals(text(request,"threadId")))
                        return failed("conversation_unavailable");
                    var arguments=obj(request,"arguments"); String script=text(arguments,"scriptId");
                    return ResourcePacks.run(arguments,agent.id,() -> { synchronized(this) { return script.equals(runScripts.get(agent.id)) || script.equals(idleScripts.get(agent.id)); } });
                }
                case "screen": {
                    // Screen tools are for every agent, with or without a body or Minecraft access.
                    // Refusals are lifecycle failures, which the agent reads as screen errors.
                    if(GameAccess.expired(expiresAt)) return ScreenCalls.settle(failed("expired_before_execution"));
                    var agent=require(text(request,"agentId"));
                    if(agent.archived() || agent.deleted() || agent.threadId.isBlank() || !agent.threadId.equals(text(request,"threadId")))
                        return ScreenCalls.settle(failed("conversation_unavailable"));
                    UUID.fromString(requestId);
                    if(cancelled.remove(requestId) || scopes.containsKey(requestId)) return ScreenCalls.settle(failed("tool_cancelled"));
                    var scope=game.get().newToolScope(session);
                    scopes.put(requestId,scope); scopeAgents.put(requestId,agent.id); screenScopes.add(requestId);
                    return game.get().screen(scope,screenCaller(agent),text(request,"tool"),obj(request,"arguments"),expiresAt)
                        .whenComplete((done,failure) -> screenFinished(requestId,scope));
                }
            }
            if(GameAccess.expired(expiresAt)) return failed("expired_before_execution");
            String actor=text(request,"agentId");
            Agent agent=actor.isBlank()?null:require(actor);
            if(agent==null && !op.equals("body.create")) return failed("An acting agent is required.");
            if(agent!=null) {
                if(agent.removed() || agent.archived() || !game.get().belongsToCurrentWorld(agent.body)) return failed("agent_character_unavailable");
                if(agent.threadId.isBlank() || !agent.threadId.equals(text(request,"threadId"))) return failed("This thread is not the Minecraft agent's conversation.");
            }
            UUID.fromString(requestId);
            if(cancelled.remove(requestId) || scopes.containsKey(requestId)) return failed("tool_cancelled");
            var scope=game.get().newToolScope(session);
            scopes.put(requestId,scope); scopeAgents.put(requestId,actor);
            String scriptOperation=op.equals("script") ? text(obj(request,"arguments"),"operation") : "";
            if(op.equals("script")) scopeScripts.put(requestId,text(obj(request,"arguments"),"scriptId"));
            String script=text(obj(request,"arguments"),"scriptId"), marked=idleScripts.get(actor);
            boolean idle=scriptOperation.equals("begin") && obj(request,"arguments").has("idle") && obj(request,"arguments").get("idle").getAsBoolean();
            if(scriptOperation.equals("end")) { idleScripts.remove(actor,script); runScripts.remove(actor,script); }
            if(scriptOperation.equals("begin")) { if(idle) idleScripts.put(actor,script); else { idleScripts.remove(actor); runScripts.put(actor,script); } }
            // This agent messaging another: it may answer, whatever the world says.
            var action=scriptOperation.equals("action") ? obj(obj(request,"arguments"),"action") : new JsonObject();
            if(text(action,"type").equals("chat") && !text(action,"to").isBlank()) asked.put(actor+">"+text(action,"to"),System.currentTimeMillis());
            CompletableFuture<JsonObject> work=switch(op) {
                case "tool" -> game.get().callInTurn(scope,agent.body,AgentSurface.operation(minecraftAccess(agent),text(request,"tool")),obj(request,"arguments"),expiresAt)
                    .thenApply(AgentService::toolResult);
                case "script" -> game.get().callInTurn(scope,agent.body,AgentSurface.operation(minecraftAccess(agent),"minecraft_run"),obj(request,"arguments"),expiresAt,stream);
                case "body.create" -> allowMob(agent==null ? "" : text(obj(request,"settings"),"mob")).thenCompose(ok -> createBody(request,agent,session,scope,expiresAt)).thenApply(created -> { synchronized(this) { return bodyRecord(created); } });
                default -> failed("unknown_callback_operation");
            };
            return work.whenComplete((done,failure) -> { synchronized(this) {
                if(scopes.remove(requestId)!=null) scope.close("tool_finished"); scopeAgents.remove(requestId);
                scopeScripts.remove(requestId);
                // A script that couldn't begin leaves the body with whichever script had it.
                if(failure!=null && scriptOperation.equals("begin")) {
                    if(marked==null) idleScripts.remove(actor,script); else idleScripts.put(actor,marked);
                    runScripts.remove(actor,script);
                }
            } });
        } catch(Exception failure) { return CompletableFuture.failedFuture(failure); }
    }
    /** BB's providers, by ID and display name, as the plugin lists them. */
    private static Map<String,String> providers(JsonObject request) {
        var result=new LinkedHashMap<String,String>();
        for(var row:array(request,"providers")) {
            String id=text(row.getAsJsonObject(),"id");
            if(!id.isBlank()) result.put(id,text(row.getAsJsonObject(),"displayName"));
        }
        return result;
    }
    private static void validateBody(JsonObject settings) {
        for(var entry:settings.entrySet()) {
            var value=entry.getValue();
            boolean valid=switch(entry.getKey()) {
                // Checked before any body is made, so a refused name leaves nothing behind.
                case "name" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && GameAccess.bodyName(value.getAsString())!=null;
                case "mob" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
                case "mode" -> {
                    if(!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) yield false;
                    BodySettings.mode(value.getAsString());
                    yield true;
                }
                case "behavior" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && BodySettings.WORLD_BEHAVIORS.contains(value.getAsString());
                case "reflex" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && BodySettings.REFLEXES.contains(value.getAsString());
                case "swim" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && BodySettings.SWIM.contains(value.getAsString());
                case "behaviors" -> value.isJsonObject();
                case "idleScript" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && BodySettings.idleScript(value.getAsString()) != null;
                case "keepGoing", "modder" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean();
                default -> false;
            };
            if(!valid) throw new IllegalArgumentException("Invalid character setting: "+entry.getKey());
        }
        if(settings.has("behaviors")) validateBehaviors(settings.get("behaviors"));
    }
    private static JsonObject toolResult(JsonObject result) {
        var content=new JsonArray();
        var copy=result.deepCopy(); String image=text(copy,"imageDataUrl"); copy.remove("imageDataUrl");
        content.add(object("type","text","text",copy.toString()));
        if(image.startsWith("data:image/png;base64,")) content.add(object("type","image","mimeType","image/png","data",image.substring("data:image/png;base64,".length())));
        return object("content",content);
    }
    private synchronized void closeScopes(String agentId,String reason) {
        // Local diagnostics are independent of BB turn activity, like direct world-tool checks.
        // A turn that finishes or is stopped by the player leaves an idle script running: it isn't the turn's. Anything else ends it.
        // Between turns the player's stop is for the idle script, which the plugin turns off.
        // A minecraft_run script outlives a turn that finishes, but the player's stop ends it.
        boolean turnEnded=reason.equals("thread_not_active"), idleStays=turnEnded || reason.equals("interrupted");
        var keys=scopes.keySet().stream().filter(key -> agentId==null || agentId.equals(scopeAgents.get(key)))
            .filter(key -> !turnEnded || !localScreenScopes.contains(key))
            .filter(key -> {
                String script=scopeScripts.get(key), owner=scopeAgents.get(key);
                return script==null || !(idleStays && script.equals(idleScripts.get(owner)) || turnEnded && script.equals(runScripts.get(owner)));
            }).toList();
        for(var key:keys) { scopes.remove(key).close(reason); scopeAgents.remove(key); scopeScripts.remove(key); screenScopes.remove(key); localScreenScopes.remove(key); }
        for(var agent:agents.values()) {
            if(agentId!=null && !agentId.equals(agent.id)) continue;
            if(idleStays && idleScripts.containsKey(agent.id) || turnEnded && runScripts.containsKey(agent.id)) continue;
            idleScripts.remove(agent.id); runScripts.remove(agent.id);
            game.get().requestActionStop(agent.body,loadedSession);
        }
        // A thread that stops, is archived or loses its connection gives up its screens at once.
        var holder=agentId==null?null:agents.get(agentId);
        if (!turnEnded) {
            if(agentId==null) game.get().releaseScreenLeases(null,loadedSession);
            else if(holder!=null && !holder.threadId.isBlank()) game.get().releaseScreenLeases(holder.threadId,loadedSession);
        }
    }
    synchronized void disconnectBb() {
        connectionId=UUID.randomUUID().toString();
        closeScopes(null,"bb_disconnected");
        connected=false; connectedInstance=""; projectRows(new JsonArray());
    }
    synchronized void worldClosed(String session) {
        others=Map.of();
        closeScopes(null,"world_session_changed"); connected=false; projectRows(new JsonArray());
        if(session.equals(loadedSession)) {
            loadedSession=null;
            bb.call(object("op","session.detach","connectionId",connectionId,"worldId",loadedWorldId,"worldSessionId",session)).exceptionally(failure -> null);
        }
    }
    /** The game this world runs in: its version, what a resource pack's pack.mcmeta "pack" says for its format, and KubeJS's version or null. */
    private static JsonObject minecraft() {
        var version=net.minecraft.SharedConstants.getCurrentVersion();
        var kubejs=net.neoforged.fml.ModList.get().getModContainerById("kubejs").map(mod -> mod.getModInfo().getVersion().toString()).orElse(null);
        return object("version",/*? if >=1.21.6 {*/version.name()/*?} else {*//*version.getName()*//*?}*/,
            "resourcePack",packFormat(net.minecraft.server.packs.PackType.CLIENT_RESOURCES),"kubejs",kubejs);
    }

    private static JsonElement packFormat(net.minecraft.server.packs.PackType type) {
        //? if >=1.21.9 {
        var format=net.minecraft.SharedConstants.getCurrentVersion().packVersion(type);
        return net.minecraft.server.packs.metadata.pack.PackFormat.packCodec(type).codec()
            .encodeStart(com.mojang.serialization.JsonOps.INSTANCE,new net.minecraft.util.InclusiveRange<>(format)).getOrThrow();
        //?} else
        //return object("pack_format",net.minecraft.SharedConstants.getCurrentVersion().getPackVersion(type));
    }

    private static String message(Throwable error) { while((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause()!=null) error=error.getCause(); return error.getMessage()==null?error.getClass().getSimpleName():error.getMessage(); }
    /** Reports a synchronous failure (e.g. a stale world session) as a failed future, so UI handlers never see it thrown. */
    private static <T> CompletableFuture<T> guarded(Supplier<CompletableFuture<T>> body) {
        try { return body.get(); } catch(RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
    }
    private static <T> CompletableFuture<T> failed(String message) { return CompletableFuture.failedFuture(new IllegalStateException(message)); }
    @Override public void close() {
        synchronized(this) { closed=true; closeScopes(null,"minecraft_closed"); }
        polling.shutdownNow(); disk.shutdown(); bb.close();
    }
    /** Per status, one of stand, wander, follow, jump, spin, or look at the player. */
    static void validateBehaviors(JsonElement value) {
        if (!value.isJsonObject()) throw new IllegalArgumentException("Behaviors must be an object keyed by state.");
        for (var entry : value.getAsJsonObject().entrySet()) {
            if (!Set.of("working","wants_you","idle").contains(entry.getKey())) throw new IllegalArgumentException("Unknown behavior state: " + entry.getKey());
            if (!entry.getValue().isJsonObject()) throw new IllegalArgumentException("Each behavior must be an object.");
            var behavior = entry.getValue().getAsJsonObject();
            var target = behavior.get("target");
            boolean valid = switch (text(behavior,"type")) {
                case "stand", "wander", "follow", "jump", "spin" -> target == null;
                case "look" -> target == null || target.isJsonPrimitive() && target.getAsString().equals("player");
                default -> false;
            };
            if (!valid) throw new IllegalArgumentException("Invalid " + entry.getKey() + " behavior: use stand, wander, follow, jump, spin, or look at your player.");
        }
    }
}
