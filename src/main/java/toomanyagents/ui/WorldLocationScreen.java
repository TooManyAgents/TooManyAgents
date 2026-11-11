package toomanyagents.ui;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Resolves moved/copied saves without exposing settings for a world project. */
public final class WorldLocationScreen extends SettingsFormScreen {
    private final AgentUiAccess access;
    private final Screen parent;
    private boolean busy;
    public WorldLocationScreen(AgentUiAccess access,Screen parent) {
        super(Component.literal(label(access)));this.access=access;this.parent=parent;
    }
    /** What the sidebar's link and this screen's title say. */
    static String label(AgentUiAccess access) {
        return newer(AgentModels.object(access.projects(),"world")) ? "Update needed" : Players.guest() ? "Waiting for "+Players.host("an operator") : "Resolve world location";
    }
    /** Only the host chooses how their world opens; a guest is told who and why. */
    static String hostChooses() {
        return toomanyagents.stations.Stations.capitalized(Players.host("an operator"))+" has to choose how to open this world first. Your agents wait until then.";
    }
    static boolean needed(AgentUiAccess access) {
        var world=AgentModels.object(access.projects(),"world");
        return world.has("needsDecision")&&world.get("needsDecision").getAsBoolean();
    }
    static boolean newer(JsonObject world) {return world.has("newerFormat")&&world.get("newerFormat").getAsBoolean();}
    @Override protected void init() {
        var world=AgentModels.object(access.projects(),"world");
        if(newer(world)) {
            begin();section("Saved by a newer version");note(toomanyagents.TooManyAgents.NEWER_FORMAT);done();return;
        }
        begin();section("World location changed");
        if(needed(access)&&Players.guest()) note(hostChooses());
        else if(needed(access)) {
            boolean unreadable=world.has("locationUnreadable")&&world.get("locationUnreadable").getAsBoolean();
            note(unreadable ? "The local location record is unreadable. Restore it and reopen this world to reconnect the original, or open a separate copy."
                : "Is this the original world in a new location, or a separate copy?");
            action("Original save","Moved original",()->resolve("move"),!busy&&!unreadable);
            action("Copied save","Separate copy",()->resolve("copy"),!busy);
            note("A separate copy gets a new world identity. Original agents and history stay with the original world.");
        } else note("This world's location is resolved.");
        done();
    }
    private void resolve(String choice) {
        if(busy)return;
        var request=new JsonObject();request.addProperty("operation","world-resolve");request.addProperty("choice",choice);
        busy=true;feedback="Resolving…";rebuildForm();
        access.projectCommand(request).whenComplete((result,error)->Minecraft.getInstance().execute(()->{
            busy=false;
            if(error==null)leave(parent);
            else {feedback=AgentModels.error(error);cancelClose();rebuildForm();}
        }));
    }
    @Override public void onClose() {if(!busy)leave(parent);}
}
