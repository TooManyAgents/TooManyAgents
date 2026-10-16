package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import toomanyagents.BodySettings;

/**
 * One scrolling draft of an agent's identity and world behavior. Minecraft access follows the project: world agents
 * have a game mode, project agents don't. Project settings live elsewhere.
 */
public final class AgentSettingsScreen extends SettingsFormScreen {
    private final AgentUiAccess access;
    private final Screen parent;
    private final String agentId;
    private final Function<JsonObject,CompletableFuture<Void>> apply;
    private JsonObject draft, saved;
    private boolean busy, bodiesRequested;
    private final List<String> bodies = new ArrayList<>();
    private String projectId="";

    public AgentSettingsScreen(AgentUiAccess access,Screen parent,JsonObject settings,Function<JsonObject,CompletableFuture<Void>> apply) {
        this(access,parent,settings,apply,null);
    }
    public AgentSettingsScreen(AgentUiAccess access,Screen parent,JsonObject settings,Function<JsonObject,CompletableFuture<Void>> apply,String agentId) {
        super(Component.literal(agentId==null?"New agent":"Agent settings"));
        this.access=access;this.parent=parent;this.agentId=agentId;this.apply=apply;draft=settings.deepCopy();
        draft.remove("color");
        var source=agentId==null?draft:access.snapshot(agentId);projectId=AgentModels.text(source,"projectId");
        saved=draft.deepCopy();
    }

    public static JsonObject settings(JsonObject snapshot) {
        var result = BodySettings.copy(AgentModels.object(snapshot, "settings"));
        result.add("provider", AgentModels.provider(snapshot).deepCopy());
        for (String key : new String[]{"name", "projectId", "mode"}) {
            if (!result.has(key) && snapshot.has(key)) result.add(key, snapshot.get(key).deepCopy());
        }
        var execution = AgentModels.execution(snapshot);
        for (String key : new String[]{"model", "reasoningLevel", "serviceTier", "permissionMode"})
            if (execution.has(key)) result.add(key, execution.get(key).deepCopy());
        if (snapshot.has("providerId")) result.add("providerId",snapshot.get("providerId").deepCopy());
        if (!result.has("title")) result.addProperty("title", AgentModels.text(snapshot, "taskTitle"));
        if (!result.has("body")) {
            String body = AgentModels.text(snapshot, "bodyType");
            if (body.isBlank() && snapshot.has("body") && snapshot.get("body").isJsonObject()) body = AgentModels.text(snapshot.getAsJsonObject("body"), "type");
            result.addProperty("body", body);
        }
        return result;
    }

    private String value(String key){return AgentModels.text(draft,key);}
    private static String bodyLabel(String body) { return body.startsWith("minecraft:") ? body.substring(10) : body; }
    private JsonObject agent(){return agentId==null?new JsonObject():access.snapshot(agentId);}
    private boolean editable(){
        var state=agent();String lifecycle=AgentModels.text(state,"lifecycle");
        return !busy && (lifecycle.isBlank()||lifecycle.equals("active"))
            && !(state.has("conversationArchived")&&state.get("conversationArchived").getAsBoolean())
            && !(state.has("bodyRemoved")&&state.get("bodyRemoved").getAsBoolean());
    }
    private boolean valid(){return editable()&&!value("name").isBlank()&&!value("body").isBlank();}
    private void change(String key,String value){draft.addProperty(key,value);rebuildForm();}

    @Override protected void init(){
        if (!bodiesRequested) {
            bodiesRequested = true;
            String provider = AgentModels.text(agent(), "providerId");
            if (provider.isBlank()) provider = value("providerId");
            access.catalog(provider,AgentModels.text(AgentModels.object(agent(),"thread"),"environmentId")).whenComplete((catalog, failure) ->
                net.minecraft.client.Minecraft.getInstance().execute(() -> {
                    if (failure == null) {
                        bodies.clear();
                        for (var body : AgentModels.array(catalog, "bodies")) bodies.add(body.getAsString());
                        bodies.sort(String::compareTo);
                        if (minecraft != null && (docked() || minecraft.screen == this)) rebuildForm();
                    }
                }));
        }
        begin();
        boolean enabled=editable(), world=AgentModels.worldProject(access.projects(), projectId);
        int y=columns(3,"Name","Title","Body");
        field(0,y,"Name",value("name"),v->draft.addProperty("name",v),enabled);
        // What the agent is working on, like a chat title; it also names a new worktree.
        field(1,y,"Title",value("title"),v->draft.addProperty("title",v),enabled).setHint(Component.literal("From the first message"));
        var bodyChoices = new ArrayList<Choice>();
        if (!bodies.contains(value("body"))) bodyChoices.add(new Choice(value("body"), bodyLabel(value("body"))));
        for (String body : bodies) bodyChoices.add(new Choice(body, bodyLabel(body)));
        dropdown(column(3,2),columnWidth(3),y,value("body"),bodyChoices,v->change("body",v),enabled);
        next(y);
        String station=stationName();
        if(world){
            y=columns(3,"Behavior","Game mode");
            dropdown(column(3,0),columnWidth(3),y,value("behavior").isBlank()?"stand":value("behavior"),
                options("stand","Stand","wander","Wander","follow","Follow me"),v->change("behavior",v),enabled);
            dropdown(column(3,1),columnWidth(3),y,value("mode").isBlank()?"survival":value("mode"),
                java.util.Arrays.stream(BodySettings.Mode.values()).map(m -> new Choice(m.id,m.label)).toList(),v->change("mode",v),enabled);
            next(y);
        } else if(!station.isBlank()){
            y=columns(3,"Station");
            var open=net.minecraft.client.gui.components.Button.builder(Component.literal(station),b->closeThen(()->minecraft.setScreen(new StationScreen(access,parent,
                StationScreen.find(access,AgentModels.text(agentId==null?draft:agent(),"stationId")))))).bounds(column(3,0),0,columnWidth(3),20).build();
            open.active=enabled;place(open,y);
            label(column(3,1),columnWidth(3)*2+GAP,y+6,"Its behaviors are set by the station.",0xA0A0A0);
            next(y);
        } else behaviorRow(draft.get("behaviors") instanceof JsonObject all?all:new JsonObject(),this::setBehavior,enabled);
        if(agentId==null){
            var permissionChoices = new ArrayList<Choice>();
            permissionChoices.add(new Choice("", "BB default"));
            for (String mode : AgentModels.permissionModes(AgentModels.provider(draft)))
                permissionChoices.add(new Choice(mode, AgentModels.permissionLabel(mode)));
            y=columns(3,"Approvals");
            dropdown(column(3,0),columnWidth(3),y,value("permissionMode"),permissionChoices,v->change("permissionMode",v),enabled&&permissionChoices.size()>1);
            next(y);
        }
        done();
    }
    private net.minecraft.client.gui.components.EditBox field(int column,int offset,String label,String value,java.util.function.Consumer<String> change,boolean enabled){
        var field=new net.minecraft.client.gui.components.EditBox(font,column(3,column),0,columnWidth(3),20,Component.literal(label));
        field.setMaxLength(80);field.setValue(value);field.moveCursorToStart(false);field.setResponder(change);field.setEditable(enabled);
        return place(field,offset);
    }
    private String stationName(){
        String id=AgentModels.text(agentId==null?draft:agent(),"stationId");
        if(id.isBlank())return "";
        for(var item:AgentModels.array(access.projects().getAsJsonObject("world"),"stations"))
            if(AgentModels.text(item.getAsJsonObject(),"id").equals(id))return AgentModels.text(item.getAsJsonObject(),"name");
        return "";
    }
    // Standing is no behavior.
    private void setBehavior(String state,JsonObject behavior){
        if(!draft.has("behaviors")||!draft.get("behaviors").isJsonObject())draft.add("behaviors",new JsonObject());
        var all=draft.getAsJsonObject("behaviors");
        if(AgentModels.text(behavior,"type").equals("stand"))all.remove(state);else all.add(state,behavior);
        rebuildForm();
    }
    private void apply(){
        if(!valid()){feedback="Enter a name and choose a body.";cancelClose();return;}
        var changes=agentId==null?draft.deepCopy():BodySettings.copy(draft);
        BodySettings.forProject(changes,AgentModels.worldProject(access.projects(),projectId));
        if(agentId!=null){
            for(String key:List.of("model","reasoningLevel"))
                if(!value(key).equals(AgentModels.text(saved,key)))changes.addProperty(key,value(key));
            if(!value("title").equals(AgentModels.text(saved,"title")))changes.addProperty("title",value("title"));
        }
        busy=true;rebuildForm();apply.apply(changes).whenComplete((unused,error)->net.minecraft.client.Minecraft.getInstance().execute(()->{
            busy=false;if(error==null)leave(parent);else{cancelClose();feedback=AgentModels.error(error);rebuildForm();}
        }));
    }
    // Changes save on the way out.
    @Override public void onClose(){
        if(busy)return;
        if(!editable()||draft.equals(saved))leave(parent);
        else apply();
    }
}
