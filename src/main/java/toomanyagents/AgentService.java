package toomanyagents;

import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import toomanyagents.ui.AgentInteractions;
import toomanyagents.ui.AgentUiAccess;
import toomanyagents.ui.OverheadAgentCards.NameTag;
import static toomanyagents.JsonState.*;
import toomanyagents.screens.ScreenTools;

/** Minecraft owns agents and bodies; BB owns conversations, providers, projects and queues. */
final class AgentService implements AgentUiAccess, AutoCloseable {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private final World game;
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
    private String loadedSession, loadedWorldId, callbackUrl, callbackToken, connectedInstance = "", error = "";
    private boolean connected, closed;
    private String connectionId = UUID.randomUUID().toString();
    /** The highest game mode this player's agents may have, once it has held steady; null while unknown. */
    private volatile BodySettings.Mode modeCap;
    // The cap as last seen on the client thread, and for how many ticks.
    private BodySettings.Mode seenCap;
    private int seenTicks;
    // The session whose records were last lowered to the cap.
    private String cappedSession;
    // Agents whose game mode was lowered to the cap and who haven't been told yet.
    private final Set<String> loweredModes = new HashSet<>();
    // The agent lists as last built, or null to build them when next read: once a client tick and after each saved change,
    // rather than copying every agent's BB view for each of the panels that read them every tick.
    private JsonArray listed, worldListed;

    /** Where an agent's body is. Present and lost bodies belong in the world; a stored one is saved here while archived. */
    enum BodyState { PRESENT, LOST, STORED, REMOVED }
    /** The agent's conversation, as BB last reported it or as chosen in Minecraft. Deleted is final. */
    enum Conversation { ACTIVE, ARCHIVED, DELETED }

    private static final class Agent {
        String id, name, bbInstanceId="", projectId="", threadId="", parentThreadId="", startNonce="";
        GameAccess.Body body;
        // Where the body first stood, however it was spawned; null for bodies spawned before this was kept.
        GameAccess.SpawnPoint spawnPoint;
        BodyState bodyState=BodyState.PRESENT;
        // The saved entity while stored.
        String storedBody="";
        // The game mode its player chose, while the cap holds it lower; blank otherwise.
        String chosenMode="";
        Conversation conversation=Conversation.ACTIVE;
        // The archive state was chosen in Minecraft, so BB's doesn't override it.
        boolean localArchive;
        // A stored body's entity has left the world this session.
        boolean despawned;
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

    AgentService(World game, Supplier<String> worldSession) {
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
        var world=game.worldInfo();
        String worldId=text(world,"id");
        if(worldId.isBlank() || flag(world,"needsDecision") || !worldId.equals(game.currentWorldId())) return;
        String instance = "", attachment;
        try {
            synchronized(this) {
                if(!session.equals(worldSession.get())) return;
                if(!session.equals(loadedSession)) loadWorld(world,session);
                attachment=connectionId;
            }
            instance=BbSetup.get().connection().instanceId();
            synchronized(this) {
                if(!instance.equals(connectedInstance)) { closeScopes(null,"bb_changed"); projectRows(new JsonArray()); connected=false; connectedInstance=instance; worldProjectId=""; }
            }
            bb.call(object("op","session.attach","connectionId",attachment,"bbInstanceId",instance,"protocol",3,"worldId",worldId,"worldSessionId",session,"callbackUrl",callbackUrl,"callbackToken",callbackToken)).join();
            synchronized(this) { if(!currentSession(session) || !attachment.equals(connectionId)) return; }
            var state=rpc("world.sync",object("bbInstanceId",instance)).join().getAsJsonObject();
            synchronized(this) {
                if(!currentSession(session) || !attachment.equals(connectionId) || !BbSetup.get().isCurrent(instance)) return;
                projectRows(array(state,"projects")); connected=true; error="";
                tellLoweredModes();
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
            var released=game.releaseArchivedStation(agent.id,session);
            // A lost body has nothing to store; it is recovered once the agent is restored.
            if(agent.removed() || agent.despawned || agent.bodyState==BodyState.LOST) return released;
            var captured=agent.bodyState==BodyState.STORED ? CompletableFuture.completedFuture(agent.storedBody) : game.saveBody(agent.body,session);
            return released.thenCompose(done -> captured).thenCompose(saved -> {
                synchronized(this) { requireCurrent(agent,session); agent.bodyState=BodyState.STORED; agent.storedBody=saved; }
                // Inventory has been dropped; persist the empty body before despawning it.
                return save();
            }).thenCompose(done -> game.suspendBody(agent.body,agent.storedBody,session))
                .thenAccept(done -> { synchronized(this) { requireCurrent(agent,session); agent.despawned=true; } });
        }
        tellLoweredModes();
        if(agent.bodyState==BodyState.STORED) {
            return game.restoreSavedBody(agent.body,agent.storedBody,session).thenCompose(body -> {
                synchronized(this) { requireCurrent(agent,session); returned(agent,body,"archived"); agent.bodyState=BodyState.PRESENT; agent.storedBody=""; agent.despawned=false; }
                return save();
            });
        }
        return CompletableFuture.completedFuture(null);
    }

    /**
     * The body an agent's restore or recovery gave it. A new one means the world no longer kept its archived or lost body:
     * its player is told in a line, and the agent in its next notice.
     */
    private synchronized void returned(Agent agent,GameAccess.Body body,String kind) {
        boolean fresh=!body.entityUuid().equals(agent.body.entityUuid());
        agent.body=body;
        if(!fresh) return;
        AgentReplies.line("This world no longer kept "+agent.name+"'s "+kind+" body, so "+agent.name+" has a new one beside you - its ender chest, experience and health start over.");
        news.computeIfAbsent(agent.id,key -> new ArrayList<>()).add("This world no longer kept your "+kind+" body, so you have a new one beside your player. Your ender chest, experience and health start over.");
        tellLoweredModes();
    }

    /** BB deleted the conversation, so its body goes too. */
    private synchronized CompletableFuture<Void> delete(Agent agent,String session) {
        requireCurrent(agent,session);
        if(agent.deleted()) return CompletableFuture.completedFuture(null);
        var removal = agent.removed() || agent.bodyState==BodyState.STORED ? CompletableFuture.<Void>completedFuture(null)
            : game.removeAgent(agent.body,session,agent.id,true);
        return removal.thenCompose(done -> game.releaseStation(agent.id,session)).thenCompose(done -> {
            synchronized(this) {
                requireCurrent(agent,session);
                agent.conversation=Conversation.DELETED; agent.bodyState=BodyState.REMOVED; agent.storedBody="";
            }
            return save();
        });
    }

    private void loadWorld(JsonObject world,String session) throws Exception {
        closeScopes(null,"world_session_changed");
        agents.clear(); cancelled.clear(); connected=false; connectedInstance=""; worldProjectId=""; projectRows(new JsonArray());
        String worldId=text(world,"id");
        records=(game.joined() ? LocalState.joined(worldId,game.hostSecret()) : LocalState.world(worldId)).resolve("agents.json");
        var saved=LocalState.read(records);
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
            if(agent.archived()) game.releaseArchivedStation(agent.id,session);
            else if(agent.removed()) game.releaseStation(agent.id,session);
        }
        save();
    }
    private void loadAgent(JsonObject row,String worldId) {
        var agent=new Agent(); agent.id=text(row,"id"); agent.name=text(row,"name");
        UUID.fromString(agent.id);
        agent.body=JSON.fromJson(row.get("body"),GameAccess.Body.class);
        if(agent.body!=null) agent.body=new GameAccess.Body(agent.body.entityUuid(),worldId,agent.body.dimension());
        agent.settings=BodySettings.copy(obj(row,"settings"));
        if(agent.settings.has("behaviors")) try { validateBehaviors(agent.settings.get("behaviors")); }
            catch(IllegalArgumentException obsolete) { agent.settings.remove("behaviors"); }
        if(agent.settings.has("behavior")) try { BodySettings.behavior(text(agent.settings,"behavior")); }
            catch(IllegalArgumentException obsolete) { agent.settings.remove("behavior"); }
        if(agent.settings.has("mode")) try { BodySettings.mode(text(agent.settings,"mode")); }
            catch(IllegalArgumentException obsolete) { agent.settings.remove("mode"); }
        agent.projectId=text(row,"projectId"); agent.threadId=text(row,"threadId");
        agent.bodyState=BodyState.valueOf(text(row,"bodyState").toUpperCase(Locale.ROOT)); agent.storedBody=text(row,"storedBody");
        if((agent.bodyState==BodyState.STORED)==agent.storedBody.isBlank()) throw new IllegalArgumentException("A stored body needs its saved entity.");
        agent.conversation=Conversation.valueOf(text(row,"conversation").toUpperCase(Locale.ROOT)); agent.localArchive=flag(row,"localArchive");
        agent.bbInstanceId=text(row,"bbInstanceId");
        agent.startNonce=text(row,"startNonce");
        agent.chosenMode=text(row,"chosenMode");
        agent.spawn=obj(row,"spawn").deepCopy();
        agent.spawnPoint=JSON.fromJson(row.get("spawnPoint"),GameAccess.SpawnPoint.class);
        agents.put(agent.id,agent);
    }
    /**
     * Client thread, each tick: the cap from this player's own game mode and operator level. A player who just joined
     * or respawned briefly lacks their operator level, so records follow a cap only once it has held for two seconds.
     */
    void ownerCap(BodySettings.Mode cap) {
        if(cap!=seenCap) { seenCap=cap; seenTicks=0; }
        if(cap==null) { modeCap=null; return; }
        if(seenTicks<40) { seenTicks++; return; }
        synchronized(this) {
            if(cap==modeCap && Objects.equals(cappedSession,loadedSession)) return;
            modeCap=cap; cappedSession=loadedSession;
            lowerModes(cap);
        }
    }
    /**
     * Lowers recorded game modes above the cap to it, so the panel shows what the body does, and brings back what the
     * player chose once the cap allows it again. The player is told in a line, each agent in a notice.
     */
    private synchronized void lowerModes(BodySettings.Mode cap) {
        if(!currentSession(loadedSession)) return;
        boolean lowered=false, restored=false, partly=false;
        for(var agent:agents.values()) {
            if(agent.deleted() || !agent.settings.has("mode")) continue;
            var mode=BodySettings.mode(agent.settings);
            if(mode.above(cap)) {
                if(agent.chosenMode.isBlank()) agent.chosenMode=mode.id;
                agent.settings.addProperty("mode",cap.id);
                loweredModes.add(agent.id); lowered=true;
            } else if(!agent.chosenMode.isBlank()) {
                var chosen=BodySettings.mode(agent.chosenMode);
                var back=chosen.above(cap) ? cap : chosen;
                if(!chosen.above(cap)) agent.chosenMode="";
                if(back==mode) continue;
                agent.settings.addProperty("mode",back.id);
                loweredModes.add(agent.id); restored=true; partly|=back!=chosen;
            }
        }
        if(!lowered && !restored) return;
        AgentReplies.line(lowered ? "Your agents' game modes were lowered to " + cap.label + " to match yours. They go back when yours allows it."
            : partly ? "Your agents' game modes were raised to " + cap.label + ", as far as yours allows. They get the rest of what you chose when yours allows it."
            : "Your agents' game modes are back to what you chose.");
        save();
        tellLoweredModes();
    }
    // What agents are to be told of their time while their player was away, once BB is connected, by agent id.
    private final Map<String,List<String>> news=new HashMap<>();

    /**
     * What happened to this player's stations and agents in a joined world while they were away: a line for them now, and
     * a notice for each agent once BB is connected, which waits behind a running turn. Any thread.
     */
    void news(JsonArray rows) {
        for(var value:rows) {
            var row=value.getAsJsonObject();
            // The host words these; they are kept short.
            String line=clipped(text(row,"line")), notice=clipped(text(row,"notice")), id=text(row,"agentId");
            if(!line.isBlank()) AgentReplies.line(line);
            if(!notice.isBlank() && !id.isBlank()) synchronized(this) { news.computeIfAbsent(id,key -> new ArrayList<>()).add(notice); }
        }
        synchronized(this) { tellLoweredModes(); }
    }

    private static String clipped(String text) {
        text=text.codePoints().filter(c -> !toomanyagents.stations.Station.unprintable(c))
            .collect(StringBuilder::new,StringBuilder::appendCodePoint,StringBuilder::append).toString();
        return text.length()<=300 ? text : text.substring(0,300);
    }

    /** Tells each lowered agent its new game mode, as for any mode change, once its BB is connected; and the news for each. */
    private synchronized void tellLoweredModes() {
        for(var it=loweredModes.iterator(); it.hasNext();) {
            var agent=agents.get(it.next());
            // An agent without a conversation is told its mode when it starts.
            if(agent==null || agent.deleted() || agent.threadId.isBlank()) { it.remove(); continue; }
            // Telling an archived agent would wake it; it is told once restored.
            if(!connected || !ownsConnection(agent) || agent.archived()) continue;
            it.remove();
            String id=agent.id;
            agentRpc("agent.notice",id,object("settings",object("mode",text(agent.settings,"mode"))))
                .exceptionally(failure -> { com.mojang.logging.LogUtils.getLogger().warn("Could not tell agent {} its game mode changed",id,failure); return null; });
        }
        if(!connected) return;
        for(var it=news.entrySet().iterator(); it.hasNext();) {
            var entry=it.next();
            var agent=agents.get(entry.getKey());
            if(agent==null || agent.deleted() || agent.threadId.isBlank()) { it.remove(); continue; }
            if(!ownsConnection(agent)) continue;
            it.remove();
            String id=agent.id;
            agentRpc("agent.notice",id,object("text",String.join("\n",entry.getValue()),"delivery","queue"))
                .exceptionally(failure -> { com.mojang.logging.LogUtils.getLogger().warn("Could not tell agent {} what happened while its player was away",id,failure); return null; });
        }
    }
    private synchronized CompletableFuture<Void> save() {
        // A screen rebuilt once a change completes reads the lists as they are now.
        listed=null; worldListed=null;
        if(records==null) return CompletableFuture.completedFuture(null);
        var rows=new JsonArray();
        for(var agent:agents.values()) rows.add(object("id",agent.id,"name",agent.name,"body",agent.body,"bodyState",name(agent.bodyState),
            "storedBody",agent.storedBody,"conversation",name(agent.conversation),"localArchive",agent.localArchive,"settings",agent.settings,
            "projectId",agent.projectId,"threadId",agent.threadId,"bbInstanceId",agent.bbInstanceId,"startNonce",agent.startNonce,"spawn",agent.spawn,"spawnPoint",agent.spawnPoint,"chosenMode",agent.chosenMode));
        return LocalState.writeLater(records,object("worldId",loadedWorldId,"agents",rows));
    }

    private synchronized CompletableFuture<JsonElement> rpc(String op,JsonObject arguments) {
        var request=arguments.deepCopy(); request.addProperty("op",op);
        request.addProperty("worldId",loadedWorldId); request.addProperty("worldSessionId",loadedSession);
        String attachment=connectionId;
        request.addProperty("connectionId",attachment);
        return bb.call(request).thenApply(reply -> {
            synchronized(this) { if(!attachment.equals(connectionId)) throw new CompletionException(new IllegalStateException("BB reconnected while the request was running. Its outcome is unknown; inspect it before retrying.")); }
            return reply;
        });
    }
    private synchronized CompletableFuture<JsonElement> agentRpc(String op,String id,JsonObject arguments) {
        return guarded(() -> {
            var agent=require(id);
            if(!ownsConnection(agent)) return failed("This agent is disconnected. Select its BB to reconnect.");
            var request=arguments.deepCopy(); request.addProperty("agentId",id); request.addProperty("bbInstanceId",agent.bbInstanceId);
            return rpc(op,request);
        });
    }
    private void projectRows(JsonArray rows) {
        projectRows=rows;
        var labels = new HashMap<String, ProjectLabel>();
        for (var item : rows) {
            var row = item.getAsJsonObject();
            String id = text(row, "id");
            labels.putIfAbsent(id, new ProjectLabel(text(row, "name"), ProjectColor.of(row)));
            if (text(row, "kind").equals("world") && !id.equals("world")) worldProjectId = id;
        }
        projectLabels = Map.copyOf(labels);
        game.stationProjects(rows.isEmpty() ? "" : connectedInstance,rows);
    }
    ProjectLabel projectLabel(String id) { return projectLabels.get(id); }
    /** Whether a project is this world's own project in the selected BB. */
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
    private boolean ownsConnection(Agent agent) { return !agent.bbInstanceId.isBlank() && BbSetup.get().isCurrent(agent.bbInstanceId); }
    private JsonObject worldView() {
        var world=worldView(game.worldInfo(),BbSetup.get().selectedInstance());
        world.addProperty("session",Objects.toString(worldSession.get(),""));
        return world;
    }
    private JsonObject worldView(JsonObject world,String instance) {
        world.addProperty("worldProjectId",instance.equals(connectedInstance) ? worldProjectId : "");
        // This computer's player, whose agents these are, and whether they joined someone else's world.
        // In a world, the player's id there: an offline-mode server gives the player another than their account's.
        var user=net.minecraft.client.Minecraft.getInstance().getUser();
        var player=net.minecraft.client.Minecraft.getInstance().player;
        world.addProperty("player",user.getName());
        world.addProperty("playerId",player!=null ? player.getUUID().toString() : String.valueOf(user.getProfileId()));
        world.addProperty("joined",game.joined());
        // Whether this player's world is open to others now.
        var server=net.minecraft.client.Minecraft.getInstance().getSingleplayerServer();
        world.addProperty("published",server!=null && server.isPublished());
        return world;
    }
    private synchronized Agent require(String id) {
        if(!currentSession(loadedSession)) throw new IllegalStateException("world_session_changed");
        var agent=agents.get(id); if(agent==null) throw new IllegalArgumentException("Unknown agent: "+id); return agent;
    }
    private boolean currentSession(String session) { return session!=null && session.equals(loadedSession) && session.equals(worldSession.get()); }
    private boolean currentAgent(Agent agent,String session) { return currentSession(session) && agents.get(agent.id)==agent; }
    private void requireCurrent(Agent agent,String session) { if(!currentAgent(agent,session)) throw new IllegalStateException("world_session_changed"); }
    synchronized String findByBody(UUID body) { return currentSession(loadedSession) ? agents.values().stream().filter(a -> a.body!=null && a.body.entityUuid().equals(body.toString()) && game.belongsToCurrentWorld(a.body)).map(a -> a.id).findFirst().orElse(null) : null; }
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
                || !observed.entityUuid().equals(agent.body.entityUuid())
                || observed.equals(agent.body)) return;
            previous = agent.body;
            agent.body = observed;
            save();
        }
        // Revoking queued work can complete callbacks into AgentService.
        game.forgetDimension(previous);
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
                agent.body,agent.threadId,active,BodySettings.mode(agent.settings),
                agent.settings.has("behavior") ? text(agent.settings,"behavior") : "stand",text(agent.settings,"follows"),obj(agent.settings,"behaviors").deepCopy()));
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
            || !Set.of("idle","error").contains(text(view,"status")) || !view.has("observedAt")) return 0;
        return view.get("observedAt").getAsLong();
    }
    /** Client thread, each tick: the agent lists are built afresh when next read. */
    synchronized void tick() { listed=null; worldListed=null; }
    @Override public synchronized JsonArray list() {
        if(listed==null) { listed=new JsonArray(); if(currentSession(loadedSession)) for(var agent:agents.values()) if(!agent.deleted()) listed.add(snapshot(agent.id)); }
        return listed;
    }
    @Override public synchronized JsonArray worldAgents() {
        if(worldListed==null) { worldListed=new JsonArray(); if(currentSession(loadedSession)) for(var agent:agents.values()) if(!agent.removed() && !agent.archived() && game.belongsToCurrentWorld(agent.body)) worldListed.add(snapshot(agent.id)); }
        return worldListed;
    }
    /** Each embodied agent by its body's entity id, so nearby entities resolve without a search each. */
    synchronized Map<UUID,String> bodies() {
        if (!currentSession(loadedSession)) return Map.of();
        var bodies = new HashMap<UUID,String>();
        for (var agent : agents.values())
            if (!agent.removed() && !agent.archived() && game.belongsToCurrentWorld(agent.body) && agent.body.entityUuid() != null)
                try { bodies.put(UUID.fromString(agent.body.entityUuid()), agent.id); } catch (IllegalArgumentException ignored) {}
        return bodies;
    }
    /** Only the fields drawn above bodies. Read once per client tick for both cards and speech. */
    synchronized Map<UUID, NameTag> nameTags() {
        if (!currentSession(loadedSession)) return Map.of();
        var tags = new HashMap<UUID, NameTag>();
        for (var agent : agents.values()) {
            if (agent.removed() || agent.archived() || !game.belongsToCurrentWorld(agent.body) || agent.body.entityUuid() == null) continue;
            var view = agent.remote;
            boolean owned = ownsConnection(agent);
            var project = owned ? projectLabel(agent.projectId) : null;
            boolean speaking = connected && owned && text(view, "error").isBlank() && !text(view, "status").equals("disconnected");
            // A pending approval or question comes first; otherwise what the agent said in its turn.
            var waiting = speaking ? AgentInteractions.pending(view) : null;
            var speech = speaking && waiting == null ? obj(view, "speech") : null;
            String kind = waiting != null ? AgentInteractions.kind(waiting) : speech != null ? text(speech, "kind") : "";
            var said = kind.isEmpty() ? null : Speech.said(kind, waiting != null ? AgentInteractions.said(waiting) : text(speech, "text"));
            var tag = new NameTag(agent.name, text(agent.threadId.isBlank() ? agent.spawn : view, "providerId"),
                project == null ? text(view, "projectColor") : project.color(), toomanyagents.ui.AgentUiAccess.task(view),
                kind, said == null ? "" : said.text(), said != null && said.more(), waiting == null ? "" : text(waiting, "id"), idleScripts.containsKey(agent.id));
            try { tags.put(UUID.fromString(agent.body.entityUuid()), tag); } catch (IllegalArgumentException ignored) {}
        }
        return tags;
    }
    /** What other players see of these agents: the card and speech, without the task or a pending approval or question. */
    JsonObject publicTags() {
        var rows = new JsonObject();
        nameTags().forEach((body, tag) -> {
            boolean asks = !tag.interaction().isEmpty();
            rows.add(body.toString(), object("name", tag.name(), "provider", tag.providerId(), "color", tag.projectColor(),
                "speechKind", asks ? "" : tag.speechKind(), "speechText", asks ? "" : tag.speechText(), "speechMore", !asks && tag.speechMore(), "scripted", tag.scripted()));
        });
        return rows;
    }
    /** Every player's public tags, from the host; keeps those of other players, captioned with their owner's name. */
    void otherAgents(JsonObject tags, UUID self) {
        var next = new HashMap<UUID, NameTag>();
        for (var entry : tags.entrySet()) {
            if (!(entry.getValue() instanceof JsonObject row) || text(row, "owner").equals(String.valueOf(self))) continue;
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
        var state=agent.remote.deepCopy();
        var project=ownsConnection(agent) ? projectLabel(agent.projectId) : null;
        if(project!=null) {
            state.addProperty("projectColor",project.color());
            state.addProperty("projectName",project.name());
        }
        var physical=object("id",agent.id,"name",agent.name,"body",agent.body,"settings",agent.settings,"projectId",agent.projectId,
            "threadId",agent.threadId,"bbInstanceId",agent.bbInstanceId,"connectionId",connectionId,"bodyState",name(agent.bodyState),"conversation",name(agent.conversation),
            "minecraftAccess",minecraftAccess(agent),"stationId",game.stationId(agent.id),"currentWorld",game.belongsToCurrentWorld(agent.body),
            "bodyType",text(agent.settings,"body"),"gamePaused",game.isPaused(),"undoable",game.undoable(agent.id));
        for(var entry:physical.entrySet()) state.add(entry.getKey(),entry.getValue());
        if(agent.threadId.isBlank()) { state.add("executionOptions",agent.spawn); state.addProperty("providerId",text(agent.spawn,"providerId")); }
        if(!state.has("status")) state.addProperty("status","idle");
        if(!state.has("activity")) state.addProperty("activity","idle");
        if(!connected || !ownsConnection(agent) || !agentError.isBlank()) {
            state.addProperty("status","disconnected"); state.addProperty("activity","idle"); state.addProperty("canSteer",false); state.add("speech",JsonNull.INSTANCE);
        }
        var live=agent.body==null?new JsonObject():game.cached(agent.body);
        state.addProperty("bodyLoaded",!live.isEmpty());
        var position=agent.body==null?null:game.position(agent.body);
        if(position!=null) state.add("position",position);
        if(live.has("action")) state.add("action",live.get("action"));
        if(live.has("vitals")) state.add("vitals",live.get("vitals"));
        state.addProperty("idleRunning",idleScripts.containsKey(agent.id));
        int pending=scopes.entrySet().stream().filter(e -> agent.id.equals(scopeAgents.get(e.getKey()))).mapToInt(e -> e.getValue().pendingCount()).sum();
        state.addProperty("pendingWorldTools",pending); state.addProperty("waitingForGame",game.isPaused() && pending>0);
        if(!ownsConnection(agent)) state.addProperty("error","Select this agent's BB to reconnect. Its conversation binding is saved.");
        else if(!agentError.isBlank()) state.addProperty("error",agentError);
        else if(!error.isBlank()) state.addProperty("error",error);
        return state;
    }
    @Override public CompletableFuture<Void> markUnread(String id) { return agentRpc("agent.markUnread",id,new JsonObject()).thenApply(done -> null); }
    @Override public synchronized void markRead(String id,long version) { if(currentSession(loadedSession) && connected && !require(id).threadId.isBlank()) agentRpc("agent.markRead",id,new JsonObject()).exceptionally(f -> null); }
    public CompletableFuture<JsonObject> backendStatus() { return rpc("backend.status",new JsonObject()).thenApply(value -> { var status=value.getAsJsonObject(); status.addProperty("connected",connected); status.addProperty("error",error); return status; }).exceptionally(failure -> object("connected",false,"error",message(failure))); }
    @Override public CompletableFuture<JsonObject> backendConfig() { return rpc("system.config",new JsonObject()).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> projectExecutionOptions(String projectId) {
        return rpc("project.executionOptions",object("projectId",projectId)).thenApply(value -> value.isJsonObject()?value.getAsJsonObject():new JsonObject());
    }
    @Override public CompletableFuture<JsonObject> usage(String hostId) {
        var args=new JsonObject(); if(hostId!=null && !hostId.isBlank()) args.addProperty("hostId",hostId);
        return rpc("usage",args).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> machines() { return rpc("machines",new JsonObject()).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> updates() { return rpc("updates",new JsonObject()).thenApply(JsonElement::getAsJsonObject); }
    @Override public CompletableFuture<JsonObject> catalog() { return catalog(""); }
    @Override public CompletableFuture<JsonObject> catalog(String providerId) { return catalog(providerId,"",""); }
    @Override public CompletableFuture<JsonObject> catalog(String providerId,String environmentId,String hostId) {
        var args=new JsonObject(); if(providerId!=null && !providerId.isBlank()) args.addProperty("providerId",providerId);
        if(environmentId!=null && !environmentId.isBlank()) args.addProperty("environmentId",environmentId);
        else if(hostId!=null && !hostId.isBlank()) args.addProperty("hostId",hostId);
        return rpc("catalog",args).thenCombine(game.bodies(),(value,bodies) -> {
            var result=value.getAsJsonObject().deepCopy(); var all=new JsonArray(); for(var body:bodies) all.add(text(body.getAsJsonObject(),"id"));
            result.add("allBodies",all); result.add("bodies",choosable(result,all)); return result;
        });
    }
    /** The bodies a new agent may get: every mob, or only the mod's selected bodies, across all providers. */
    private static JsonArray choosable(JsonObject catalog,JsonArray all) {
        var settings=TooManyAgentsClientSettings.get();
        if(!settings.onlySelectedBodies()) return all;
        var providers=new ArrayList<String>(); for(var row:array(catalog,"providers")) providers.add(text(row.getAsJsonObject(),"id"));
        var selected=settings.selectedBodies(providers);
        var result=new JsonArray(); for(var body:all) if(selected.contains(body.getAsString())) result.add(body);
        return result;
    }
    /** Refuses a chosen body outside the catalog's bodies; blank leaves the choice to the defaults. */
    private CompletableFuture<Void> allowBody(String body) {
        if(body.isBlank() || !TooManyAgentsClientSettings.get().onlySelectedBodies()) return CompletableFuture.completedFuture(null);
        return catalog().thenCompose(catalog -> {
            var allowed=new ArrayList<String>(); for(var row:array(catalog,"bodies")) allowed.add(row.getAsString());
            return allowed.contains(body) ? CompletableFuture.completedFuture(null)
                : failed("Bodies are limited to your player's selection. Choose one of: "+String.join(", ",allowed)+".");
        });
    }
    @Override public CompletableFuture<JsonObject> composer(String agentId,String op,JsonObject arguments) {
        var reply=agentId==null || agentId.isBlank() ? rpc(op,arguments.deepCopy()) : agentRpc(op,agentId,arguments);
        return reply.thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> projectCreationOptions(String projectId) {
        return rpc("project.creationOptions",object("projectId",projectId)).thenApply(JsonElement::getAsJsonObject);
    }
    @Override public CompletableFuture<JsonObject> blockAction(JsonObject request) { return game.blockUi(request.deepCopy(),worldSession.get()); }

    @Override public synchronized JsonObject projects() { return object("projects",projectRows,"world",worldView()); }
    @Override public CompletableFuture<JsonObject> projectCommand(JsonObject request) { return guarded(() -> {
        String operation=text(request,"operation");
        if(operation.equals("world-remove-unowned")) return game.worldCommand(request.deepCopy(),worldSession.get());
        // A resolved world can load its agents now rather than at the next poll.
        if(operation.equals("world-resolve")) return game.worldCommand(request.deepCopy(),worldSession.get()).thenApply(result -> { polling.execute(this::sync); return result; });
        CompletableFuture<JsonElement> response;
        if(operation.equals("remove")) {
            JsonObject removal; String session=loadedSession, project=text(request,"projectId");
            synchronized(this) {
                var world=game.worldInfo(); // Serialized snapshot published by the server thread.
                if(!currentSession(loadedSession) || !Objects.equals(loadedWorldId,text(world,"id"))
                    || !Objects.equals(loadedWorldId,game.currentWorldId())) throw new IllegalStateException("world_session_changed");
                if(worldProject(project)) throw new IllegalArgumentException("This world's project has no removable project settings.");
                // Its bodies block removal, archived ones too, since restoring brings them back. Its stations stay, blank.
                var bodies=agents.values().stream().filter(a -> !a.removed() && a.projectId.equals(project)).map(a -> a.name).toList();
                if(!bodies.isEmpty()) throw new IllegalStateException("Cannot remove project. First remove its bodies ("+String.join(", ",bodies)+").");
                removal=request.deepCopy(); removal.addProperty("op","project.remove");
                removal.addProperty("worldId",loadedWorldId); removal.addProperty("worldSessionId",loadedSession);
            }
            // BB owns deletion. Do not hold the body lock while contacting it.
            response=rpc("project.remove",removal).thenCompose(done -> game.projectRemoved(project,session).thenApply(cleared -> done));
        } else response=rpc("project."+operation,request);
        if(operation.equals("create")||operation.equals("configure")) return response.thenApplyAsync(done -> {
            // Publish the new or renamed project before a block screen shows it or tries to bind it. sync reports its own errors;
            // a catalog failure must not turn a completed creation into an invitation to create it again.
            sync();
            return done.getAsJsonObject();
        },polling);
        return response.thenApply(JsonElement::getAsJsonObject).whenComplete((done,failure) -> polling.execute(this::sync));
    }); }

    @Override public CompletableFuture<String> spawn(JsonObject request) {
        TooManyAgentsClientSettings.get().useProject(text(request,"projectId"));
        return rpc("agent.create",object("request",request)).thenApply(result -> text(result.getAsJsonObject(),"agentId"));
    }

    /**
     * Creates and saves a physical body. BB choices are opaque draft data owned by the plugin. A world agent's own
     * project gives Minecraft access; any other project is a project agent's, which may start at one of its stations.
     */
    /** Where a summoning rod's cast landed or an agent asked for, or null to spawn where the player looks or in front of the agent. */
    private static net.minecraft.core.BlockPos spawnAt(JsonObject request) {
        if(!(request.get("spawnAt") instanceof JsonObject at)) return null;
        try { return new net.minecraft.core.BlockPos(at.get("x").getAsInt(),at.get("y").getAsInt(),at.get("z").getAsInt()); }
        catch(RuntimeException malformed) { return null; }
    }

    private CompletableFuture<Agent> createBody(JsonObject request,Agent caller,String session,World.Scope scope,long expiresAt) {
        String id=UUID.randomUUID().toString(), stationId=text(request,"stationId"), requestedProject=text(request,"projectId");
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
        if(world && !stationId.isBlank()) return failed("Stations are for project agents. Spawn a world agent without a station.");
        // Explicit choices win. A station supplies its own body; a loose body starts from its parent's,
        // then the mod's defaults fill what the parent lacks, such as a world parent's project child's behaviors.
        var parent=stationId.isBlank() ? agentForThread(text(obj(request,"draft"),"parentThreadId")) : null;
        var settings=parent!=null ? BodySettings.copy(parent.settings) : new JsonObject();
        settings.remove("name");
        // An idle script lives in its agent's own working folder.
        settings.remove("idleScript");
        if(stationId.isBlank()) TooManyAgentsClientSettings.get().addSpawnDefaults(settings);
        for(var entry:BodySettings.copy(obj(request,"settings")).entrySet()) settings.add(entry.getKey(),entry.getValue());
        // Only world agents have a game mode; project agents keep their behaviors alone.
        BodySettings.forProject(settings,world);
        if(world && !settings.has("mode")) settings.addProperty("mode","survival");
        if(world && !settings.has("behavior")) settings.addProperty("behavior","stand");
        if(world) {
            var mode=BodySettings.mode(text(settings,"mode"));
            var cap=modeCap;
            // A mode asked for above the player's cap is refused; a default or a parent's gives way to it.
            if(mode.above(cap) && obj(request,"settings").has("mode")) return failed(BodySettings.aboveCap(cap));
            if(mode.above(cap)) { mode=cap; settings.addProperty("mode",cap.id); }
            var callerMode=caller==null ? null : BodySettings.mode(text(caller.settings,"mode"));
            if(mode.above(callerMode)) return failed("A body cannot get a game mode above its caller's ("+callerMode.label+").");
        }
        synchronized(this) {
            if(!currentSession(session)) return failed("world_session_changed");
            if(text(settings,"name").isBlank()) settings.addProperty("name",TooManyAgentsClientSettings.get().newName(agents.values().stream().map(a -> a.name).collect(Collectors.toSet())));
        }
        validateBody(settings);
        String name=text(settings,"name"), body=text(settings,"body");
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
                if(game.joined()) save().exceptionally(failure -> { com.mojang.logging.LogUtils.getLogger().warn("Could not save agent {}",id,failure); return null; });
                else save().join();
            }
            catch (RuntimeException failure) {
                synchronized(this) { agents.remove(id,agent); }
                throw failure;
            }
        };
        // Bodies go explicit, then station, then parent, then the mod's default bodies.
        String fallback=TooManyAgentsClientSettings.get().fallbackBody(text(obj(request,"draft"),"providerId"));
        var spawned=!stationId.isBlank()
            ? game.spawnAtStation(name,body,fallback,id,projectId,stationId,session,scope,expiresAt,remember)
            : caller==null ? game.spawn(name,body.isBlank()?fallback:body,id,spawnAt(request),session,expiresAt,remember)
            : game.spawnNear(name,body.isBlank()?fallback:body,id,caller.body,spawnAt(request),session,scope,expiresAt,remember);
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
            return game.updateSettings(created,session,settings);
        }).thenCompose(updated -> {
            synchronized(this) { requireCurrent(agent,session); agent.body=updated; adopt(agent,game.settings(updated)); }
            return save().thenApply(done -> agent);
        });
    }
    private CompletableFuture<Void> bind(String id,String threadId,String nonce,String session,String instance) {
        var agent=agents.get(id);
        if(!currentSession(session) || agent==null || !agent.bbInstanceId.isBlank() && !agent.bbInstanceId.equals(instance)) return CompletableFuture.completedFuture(null);
        if(!currentSession(session) || agent==null || !agent.threadId.isBlank() || nonce.isBlank() || !agent.startNonce.equals(nonce)) return CompletableFuture.completedFuture(null);
        agent.bbInstanceId=instance; agent.threadId=threadId; agent.startNonce=""; agent.spawn=new JsonObject();
        return save();
    }
    private JsonObject bodyRecord(Agent agent) {
        return object("agentId",agent.id,"name",agent.name,"threadId",agent.threadId,"projectId",agent.projectId,
            "minecraftAccess",minecraftAccess(agent),"stationId",game.stationId(agent.id),"settings",agent.settings,"draft",agent.spawn,"body",agent.body,
            "bodyState",name(agent.bodyState),"conversation",name(agent.conversation),"startNonce",agent.startNonce);
    }
    @Override public CompletableFuture<Void> updateSettings(String id,JsonObject settings) {
        return agentRpc("agent.settings",id,object("settings",settings)).thenApply(done -> null);
    }
    /** The entity's own name and type; this record owns the other body settings. */
    private void adopt(Agent agent,JsonObject body) {
        for(var key:List.of("name","body")) if(body.has(key)) agent.settings.add(key,body.get(key));
    }
    private CompletableFuture<Void> updateBodySettings(Agent agent,JsonObject settings,String session) {
        var physical=BodySettings.copy(settings);
        settleKind(agent,physical);
        // A behavior chosen without a player to follow means the agent's own player.
        if(physical.has("behavior") && !physical.has("follows")) physical.addProperty("follows","");
        validateBody(physical);
        // Only a change is refused: the record may still hold an old mode that is about to be lowered.
        var cap=modeCap;
        // Renaming sends the recorded mode too, which may be one lowered from what the player chose.
        boolean modeChanged=physical.has("mode") && !physical.get("mode").equals(agent.settings.get("mode"));
        if(modeChanged && BodySettings.mode(text(physical,"mode")).above(cap)) return failed(BodySettings.aboveCap(cap));
        return game.updateSettings(agent.body,session,physical).thenCompose(body -> {
            synchronized(this) {
                requireCurrent(agent,session); agent.body=body;
                for(var entry:physical.entrySet()) agent.settings.add(entry.getKey(),entry.getValue());
                // A mode the player picks now is the one they chose.
                if(modeChanged) agent.chosenMode="";
                adopt(agent,game.settings(body));
                agent.name=text(agent.settings,"name");
            }
            return save();
        });
    }
    @Override public synchronized CompletableFuture<Void> openInventory(String id) { return guarded(() -> { var agent=require(id); return game.openInventory(agent.body,loadedSession,id,agent.name); }); }
    @Override public synchronized CompletableFuture<JsonObject> inventory(String id) { return guarded(() -> game.inventory(require(id).body,loadedSession)); }
    /** A died body respawns right away; any other lost body waits for checkBody. */
    synchronized void bodyLost(GameAccess.Body body,boolean died) {
        if(!currentSession(loadedSession)) return;
        for(var a:agents.values()) if(a.body!=null && a.body.entityUuid().equals(body.entityUuid()) && a.bodyState==BodyState.PRESENT) {
            a.bodyState=BodyState.LOST; closeScopes(a.id,"body_lost");
            if(died) respawn(a);
        }
        save();
    }
    // Each death is told once: bodyLost acts only on a present body, so a second report of one death finds it lost already.
    private void respawn(Agent a) {
        String session=loadedSession;
        settle(a,() -> game.respawnBody(a.body,a.id,a.settings,session).thenCompose(respawned -> {
            synchronized(this) { requireCurrent(a,session); a.body=respawned.body(); a.bodyState=BodyState.PRESENT; }
            notice(a.id,respawned.notice());
            return save();
        })).exceptionally(failure -> {
            com.mojang.logging.LogUtils.getLogger().warn("Could not respawn agent {}",a.id,failure);
            notice(a.id,"You died, and your body couldn't respawn ("+message(failure)+"). It comes back when your player next opens your chat.");
            return null;
        });
    }
    /** Tells an agent what happened to its body, steering a running turn or starting one. */
    private void notice(String id,String text) {
        synchronized(this) { var agent=agents.get(id); if(agent==null || agent.threadId.isBlank() || !connected) return; }
        agentRpc("agent.notice",id,object("text",text))
            .exceptionally(failure -> { com.mojang.logging.LogUtils.getLogger().warn("Could not tell agent {} about its body",id,failure); return null; });
    }
    @Override public synchronized CompletableFuture<Void> checkBody(String id) { return guarded(() -> {
        var a=require(id); String session=loadedSession;
        return settle(a,() -> {
            synchronized(this) {
                requireCurrent(a,session);
                // Only an active agent gets its lost body back.
                if(a.bodyState!=BodyState.LOST || a.conversation!=Conversation.ACTIVE) return CompletableFuture.completedFuture(null);
            }
            return game.recoverBody(a.body,a.id,a.settings,session).thenCompose(body -> { synchronized(this) { requireCurrent(a,session); returned(a,body,"lost"); a.bodyState=BodyState.PRESENT; } return save(); });
        });
    }); }
    /** Your @mention in chat. A lost body comes back first, as when you open the agent's chat; the message goes either way. */
    CompletableFuture<Void> sendMention(String id,String message) {
        return checkBody(id).exceptionally(failure -> null).thenCompose(done -> send(id,object("text",message,"delivery","steer-if-active")));
    }
    /**
     * Another player's message to one of these agents, from the world. It reaches the agent only when this player lets
     * them message it; the world can't decide that for them. It waits its turn: only the owner steers a working agent.
     */
    void told(String id,UUID from,String name,String text) {
        if(!TooManyAgentsClientSettings.get().listens(from).equals("direct")) return;
        if(text.isBlank() || text.length()>256 || text.codePoints().anyMatch(c -> c<32 || c==127 || c==167)) return;
        String speaker=name.matches("[A-Za-z0-9_]{1,16}") ? name : "A player";
        String agentName;
        synchronized(this) { var agent=agents.get(id); if(agent==null || agent.deleted()) return; agentName=agent.name; }
        send(id,object("text",speaker+" says: "+text,"delivery","queue"))
            .thenRun(() -> AgentReplies.told(speaker,agentName,text))
            .exceptionally(failure -> { com.mojang.logging.LogUtils.getLogger().warn("Could not deliver another player's message to agent {}",id,failure); return null; });
    }
    /** Your message to another player's agent, by its body. False when its owner doesn't take your messages; the world told you why. */
    synchronized CompletableFuture<Boolean> tell(String body,String message) { return game.tell(body,message,loadedSession); }
    /** Speech to text by the voice service chosen in BB; prompt is vocabulary the speaker is likely to use. */
    CompletableFuture<String> transcribe(byte[] wav,String prompt) {
        return rpc("voice.transcribe",object("audio",Base64.getEncoder().encodeToString(wav),"prompt",prompt)).thenApply(reply -> text(reply.getAsJsonObject(),"text"));
    }
    /** Something you did with an agent moves its project up the sidebar. */
    private synchronized void used(String id) { var agent=agents.get(id); if(agent!=null) TooManyAgentsClientSettings.get().useProject(agent.projectId); }
    @Override public CompletableFuture<Void> send(String id,JsonObject message) { return guarded(() -> {
        used(id);
        return agentRpc("agent.message",id,object("message",message)).thenApply(done -> null);
    }); }
    @Override public CompletableFuture<Void> steerQueued(String id,String messageId) { return agentRpc("agent.queue.steer",id,object("messageId",messageId)).thenApply(done -> null); }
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
    @Override public CompletableFuture<Void> openChatLink(String id,String target) {
        return agentRpc("chat.open",id,object("target",target)).thenApply(ignored->null);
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
    @Override public synchronized CompletableFuture<JsonObject> undo(String id) { return guarded(() -> { require(id); return game.undo(id,loadedSession); }); }
    @Override public synchronized CompletableFuture<Void> interrupt(String id) { return guarded(() -> {
        var agent=require(id);
        closeScopes(id,"interrupted");
        return agent.threadId.isBlank()?CompletableFuture.completedFuture(null):agentRpc("agent.stop",id,new JsonObject()).thenApply(done -> null);
    }); }
    @Override public synchronized CompletableFuture<Void> archiveConversation(String id,boolean archive) { return guarded(() -> {
        var agent=require(id); String session=loadedSession;
        if(agent.deleted()) return failed("This agent's conversation was deleted.");
        closeScopes(id,archive?"agent_archived":"agent_restored");
        boolean hasThread=!agent.threadId.isBlank();
        var change=hasThread ? agentRpc("agent.archive",id,object("archived",archive)) : CompletableFuture.completedFuture(JsonNull.INSTANCE);
        return change.thenCompose(done -> {
                synchronized(this) {
                    requireCurrent(agent,session);
                    // Keep a bound body's local choice only when BB confirms its conversation is missing.
                    boolean local=!hasThread || done.isJsonObject() && flag(done.getAsJsonObject(),"localArchive");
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
        closeScopes(id,"body_removed");
        return settle(agent,() -> {
            CompletableFuture<Void> removed;
            synchronized(this) {
                requireCurrent(agent,session);
                if(agent.removed()) return CompletableFuture.completedFuture(null);
                if(agent.bodyState==BodyState.STORED) { agent.bodyState=BodyState.REMOVED; agent.storedBody=""; removed=save(); }
                else removed=game.removeAgent(agent.body,session,agent.id,agent.bodyState==BodyState.LOST)
                    .thenCompose(done -> { synchronized(this) { requireCurrent(agent,session); agent.bodyState=BodyState.REMOVED; } return save(); });
            }
            return removed.thenCompose(done -> game.releaseStation(agent.id,session));
        });
    }); }
    synchronized CompletableFuture<JsonObject> call(String id,String tool,JsonObject arguments) {
        return guarded(() -> {
            var agent=require(id);
            if(tool.startsWith("screen_")) {
                // The same screen call an agent's thread makes, so development checks exercise its access and leases.
                if(agent.archived() || agent.deleted() || agent.threadId.isBlank()) return failed("This agent has no active conversation.");
                var requestId=UUID.randomUUID().toString();
                var scope=game.newToolScope(loadedSession);
                scopes.put(requestId,scope); scopeAgents.put(requestId,agent.id); screenScopes.add(requestId);
                localScreenScopes.add(requestId);
                return game.screen(scope,screenCaller(agent),tool,arguments,Long.MAX_VALUE).whenComplete((done,failure) -> screenFinished(requestId,scope));
            }
            return AgentSurface.call(minecraftAccess(agent),game,agent.body,loadedSession,null,tool,arguments);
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
        var world = game.worldInfo();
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
        return result == null ? failed("BB is not connected.") : result;
    }
    /** Terminal transport is called only by the native screen adapter; agent access is a read-only lookup. */
    synchronized boolean bbConnected() { return connected; }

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
        boolean present=!agent.removed() && agent.body!=null && game.belongsToCurrentWorld(agent.body);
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
            // Setup may temporarily be unready while probing connected games. Selection,
            // not setup readiness, determines whether this BB still owns the callback.
            if(instance.isBlank() || !instance.equals(BbSetup.get().selectedInstance())) return CompletableFuture.failedFuture(new StaleSessionException());
            var targetAgent=agents.get(text(request,"agentId"));
            if(targetAgent!=null && !op.equals("body.bind") && !targetAgent.bbInstanceId.equals(instance)) return failed("This agent belongs to another BB.");
            long expiresAt=GameAccess.gameDeadline(request.get("expiresAt").getAsLong());
            switch(op) {
                case "body.parent": {
                    var child=require(text(request,"agentId"));
                    if(child.threadId.equals(text(request,"threadId"))) child.parentThreadId=text(request,"parentThreadId");
                    return CompletableFuture.completedFuture(new JsonObject());
                }
                case "agents": {
                    var rows=new JsonArray();
                    for(var a:agents.values()) if(!a.deleted() && a.bbInstanceId.equals(instance)) rows.add(bodyRecord(a));
                    return CompletableFuture.completedFuture(object("agents",rows,"gamePaused",game.isPaused()));
                }
                case "body.bind": return bind(text(request,"agentId"),text(request,"threadId"),text(request,"nonce"),session,instance).thenApply(done -> new JsonObject());
                case "body.begin": {
                    var agent=require(text(request,"agentId"));
                    if(agent.removed() || agent.archived() || !agent.threadId.isBlank()) return failed("This body cannot start a new conversation.");
                    if(!agent.startNonce.isBlank()) return failed("A previous start has an unknown outcome. Inspect BB and reconnect before starting again.");
                    agent.startNonce=text(request,"nonce"); UUID.fromString(agent.startNonce);
                    return save().thenApply(done -> new JsonObject());
                }
                case "body.draft": {
                    var agent=require(text(request,"agentId"));
                    if(!agent.threadId.isBlank()) return failed("This body already has a conversation.");
                    for(var entry:obj(request,"patch").entrySet()) agent.spawn.add(entry.getKey(),entry.getValue());
                    return save().thenApply(done -> new JsonObject());
                }
                case "body.settings": {
                    var agent=require(text(request,"agentId"));
                    var settings=obj(request,"settings"); String body=text(settings,"body");
                    return allowBody(body.equals(text(agent.settings,"body")) ? "" : body)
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
                        var released=archived ? game.releaseArchivedStation(agent.id,session) : game.releaseStation(agent.id,session);
                        return released.thenCompose(done -> save())
                            .thenCompose(done -> applyBodyState(agent,text(request,"state"),flag(request,"running"),session))
                            .thenApply(done -> new JsonObject());
                    }
                    return applyBodyState(agent,text(request,"state"),flag(request,"running"),session).thenApply(done -> new JsonObject());
                }
                case "world.workspace": {
                    // A joined world's workspace is this host's alone, like its records: another host claiming the world's id gets another.
                    boolean joined=game.joined(); String secret=joined ? game.hostSecret() : "", world=loadedWorldId;
                    return CompletableFuture.supplyAsync(() -> { try {
                        Path path=joined ? LocalState.root().resolve("joined-workspaces").resolve(LocalState.joined(world,secret).getFileName().toString())
                            : LocalState.root().resolve("workspaces").resolve(world);
                        return object("path",Files.createDirectories(path).toString()); } catch(Exception failure) { throw new CompletionException(failure); } },disk);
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
                    if(!TooManyAgentsClientSettings.get().showAgentCommunication()) return CompletableFuture.completedFuture(new JsonObject());
                    return game.announceCommunication(sender.body,recipient.body,session,preview).thenApply(done -> new JsonObject());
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
                        if(agent!=null && !screenScopes.remove(target)) game.requestActionStop(agent.body,session,scriptId);
                    }
                    return CompletableFuture.completedFuture(new JsonObject());
                }
                case "world_metadata": return game.worldMetadata(session,expiresAt).thenApply(world -> worldView(world,instance));
                // Mod settings belong to this installation and change on the client thread, like the settings screen.
                case "settings": {
                    var providers=providers(request);
                    return net.minecraft.client.Minecraft.getInstance().submit(() -> object("settings",ModSettings.rows(providers)));
                }
                case "settings.set": {
                    var providers=providers(request); String key=text(request,"key"), value=text(request,"value");
                    // Body lists accept the mobs the settings screen offers, found on the server thread.
                    var bodies=key.equals("defaultBodies") || key.startsWith("providerBodies.") ? game.bodies() : CompletableFuture.completedFuture(new JsonArray());
                    return bodies.thenCompose(mobs -> net.minecraft.client.Minecraft.getInstance().submit(() -> ModSettings.set(providers,mobs,key,value))).thenCompose(row -> row);
                }
                case "station.configure": return allowBody(text(obj(request,"settings"),"body"))
                    .thenCompose(ok -> game.configureStation(text(request,"station"),obj(request,"settings"),session,expiresAt));
                case "screen": {
                    // Screen tools are for every agent, with or without a body or Minecraft access.
                    // Refusals are lifecycle failures, which the agent reads as screen errors.
                    if(GameAccess.expired(expiresAt)) return ScreenTools.settle(failed("expired_before_execution"));
                    var agent=require(text(request,"agentId"));
                    if(agent.archived() || agent.deleted() || agent.threadId.isBlank() || !agent.threadId.equals(text(request,"threadId")))
                        return ScreenTools.settle(failed("conversation_unavailable"));
                    UUID.fromString(requestId);
                    if(cancelled.remove(requestId) || scopes.containsKey(requestId)) return ScreenTools.settle(failed("tool_cancelled"));
                    var scope=game.newToolScope(session);
                    scopes.put(requestId,scope); scopeAgents.put(requestId,agent.id); screenScopes.add(requestId);
                    return game.screen(scope,screenCaller(agent),text(request,"tool"),obj(request,"arguments"),expiresAt)
                        .whenComplete((done,failure) -> screenFinished(requestId,scope));
                }
            }
            if(GameAccess.expired(expiresAt)) return failed("expired_before_execution");
            String actor=text(request,"agentId");
            Agent agent=actor.isBlank()?null:require(actor);
            if(agent==null && !op.equals("body.create")) return failed("An acting body is required.");
            if(agent!=null) {
                if(agent.removed() || agent.archived() || !game.belongsToCurrentWorld(agent.body)) return failed("agent_body_unavailable");
                if(agent.threadId.isBlank() || !agent.threadId.equals(text(request,"threadId"))) return failed("This thread is not the Minecraft agent's conversation.");
            }
            UUID.fromString(requestId);
            if(cancelled.remove(requestId) || scopes.containsKey(requestId)) return failed("tool_cancelled");
            var scope=game.newToolScope(session);
            scopes.put(requestId,scope); scopeAgents.put(requestId,actor);
            String scriptOperation=op.equals("script") ? text(obj(request,"arguments"),"operation") : "";
            if(op.equals("script")) scopeScripts.put(requestId,text(obj(request,"arguments"),"scriptId"));
            String script=text(obj(request,"arguments"),"scriptId"), marked=idleScripts.get(actor);
            boolean idle=scriptOperation.equals("begin") && obj(request,"arguments").has("idle") && obj(request,"arguments").get("idle").getAsBoolean();
            if(scriptOperation.equals("end")) idleScripts.remove(actor,script);
            if(scriptOperation.equals("begin")) { if(idle) idleScripts.put(actor,script); else idleScripts.remove(actor); }
            CompletableFuture<JsonObject> work=switch(op) {
                case "tool" -> game.callInTurn(scope,agent.body,AgentSurface.operation(minecraftAccess(agent),text(request,"tool")),obj(request,"arguments"),expiresAt)
                    .thenApply(AgentService::toolResult);
                case "script" -> game.callInTurn(scope,agent.body,AgentSurface.operation(minecraftAccess(agent),"minecraft_run"),obj(request,"arguments"),expiresAt,stream);
                case "body.create" -> allowBody(text(obj(request,"settings"),"body")).thenCompose(ok -> createBody(request,agent,session,scope,expiresAt)).thenApply(created -> { synchronized(this) { return bodyRecord(created); } });
                default -> failed("unknown_callback_operation");
            };
            return work.whenComplete((done,failure) -> { synchronized(this) {
                if(scopes.remove(requestId)!=null) scope.close("tool_finished"); scopeAgents.remove(requestId);
                var scriptId=scopeScripts.remove(requestId);
                // A script that couldn't begin leaves the body with whichever script had it.
                if(failure!=null && scriptOperation.equals("begin")) { if(marked==null) idleScripts.remove(actor,script); else idleScripts.put(actor,marked); }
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
                case "name" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
                case "body" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
                case "mode" -> {
                    if(!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) yield false;
                    BodySettings.mode(value.getAsString());
                    yield true;
                }
                case "behavior" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && BodySettings.WORLD_BEHAVIORS.contains(value.getAsString());
                case "behaviors" -> value.isJsonObject();
                case "follows" -> {
                    if(!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || !value.getAsString().matches("[A-Za-z0-9_]{0,16}")) yield false;
                    // Following would carry an agent into another player's places, so it follows only its own player.
                    String own=ownName();
                    if(!value.getAsString().isEmpty() && !value.getAsString().equalsIgnoreCase(own))
                        throw new IllegalArgumentException("An agent follows only its own player, "+own+", not "+value.getAsString()+".");
                    yield true;
                }
                case "idleScript" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && BodySettings.idleScript(value.getAsString()) != null;
                default -> false;
            };
            if(!valid) throw new IllegalArgumentException("Invalid body setting: "+entry.getKey());
        }
        if(settings.has("behaviors")) validateBehaviors(settings.get("behaviors"));
    }
    /** This player's name: in a world, the one it knows them by. */
    private static String ownName() {
        var client=net.minecraft.client.Minecraft.getInstance();
        return client.player!=null ? client.player.getGameProfile().getName() : client.getUser().getName();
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
        boolean turnEnded=reason.equals("thread_not_active"), idleStays=turnEnded || reason.equals("interrupted");
        var keys=scopes.keySet().stream().filter(key -> agentId==null || agentId.equals(scopeAgents.get(key)))
            .filter(key -> !turnEnded || !localScreenScopes.contains(key))
            .filter(key -> !idleStays || scopeScripts.get(key)==null || !scopeScripts.get(key).equals(idleScripts.get(scopeAgents.get(key)))).toList();
        for(var key:keys) { scopes.remove(key).close(reason); scopeAgents.remove(key); scopeScripts.remove(key); screenScopes.remove(key); localScreenScopes.remove(key); }
        for(var agent:agents.values()) {
            if(agentId!=null && !agentId.equals(agent.id)) continue;
            if(idleStays && idleScripts.containsKey(agent.id)) continue;
            idleScripts.remove(agent.id);
            game.requestActionStop(agent.body,loadedSession);
        }
        // A thread that stops, is archived or loses its connection gives up its screens at once.
        var holder=agentId==null?null:agents.get(agentId);
        if (!reason.equals("thread_not_active")) {
            if(agentId==null) game.releaseScreenLeases(null,loadedSession);
            else if(holder!=null && !holder.threadId.isBlank()) game.releaseScreenLeases(holder.threadId,loadedSession);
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
