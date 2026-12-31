package toomanyagents.ui;

import com.google.gson.*;
import toomanyagents.ProjectColor;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.DyeColor;
//? if <26.3
//import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;

/** One project's name, color and folders; with no project id it creates one. */
public final class ProjectScreen extends SettingsFormScreen {
    /**
     * A project's folder on one machine; BB keeps one per machine, each with extra folders its agents there can also use.
     * Only this computer's can be chosen here. Extra is null when BB couldn't list them. Saving sends only what changed:
     * the ids of extra folders taken out, and the new ones.
     */
    private static final class Folder {
        final String id,machine; final boolean local; String path; final List<Extra> extra; final Set<String> removed=new LinkedHashSet<>();
        Folder(String id,String path,boolean local,String machine,List<Extra> extra){this.id=id;this.path=path;this.local=local;this.machine=machine;this.extra=extra;}
    }
    /** An extra folder; a new one has no id until saved. */
    private static final class Extra {
        final String id; final String path;
        Extra(String id,String path){this.id=id;this.path=path;}
    }
    private final AgentUiAccess access;
    private JsonObject data;
    private String projectId,name="",color="",saved="";
    private final List<Folder> folders=new ArrayList<>();
    private boolean busy,choosing;
    private Consumer<String> created;

    /** A new project; back is where cancelling goes. */
    public static ProjectScreen create(AgentUiAccess access,Runnable back){return new ProjectScreen(access,"",back);}
    /** A new project handed to created once made, instead of opening its settings. */
    public static ProjectScreen create(AgentUiAccess access,Runnable back,Consumer<String> created){var screen=create(access,back);screen.created=created;return screen;}
    public static ProjectScreen edit(AgentUiAccess access,String projectId,Runnable back){
        for(var item:array(access.projects(),"projects"))if(text(item.getAsJsonObject(),"id").equals(projectId)&&Set.of("world","personal").contains(text(item.getAsJsonObject(),"kind")))throw new IllegalArgumentException("This project has no settings.");
        return new ProjectScreen(access,projectId,back);}
    private ProjectScreen(AgentUiAccess access,String projectId,Runnable back){
        super(Component.literal(projectId.isBlank()?"New project":"Project settings"),back);
        this.access=access;this.projectId=projectId;data=access.projects();
        var p=project();name=text(p,"name");
        color=projectId.isBlank()?unusedColor():ProjectColor.of(p);
        for(var item:array(p,"folders")){var f=item.getAsJsonObject();
            List<Extra> extra=null;
            if(f.has("extra")){extra=new ArrayList<>();for(var e:array(f,"extra"))extra.add(new Extra(text(e.getAsJsonObject(),"id"),text(e.getAsJsonObject(),"path")));}
            folders.add(new Folder(text(f,"id"),text(f,"path"),f.has("local")&&f.get("local").getAsBoolean(),text(f,"machine"),extra));}
        // This computer's folder leads; a project without one can choose it here.
        folders.sort(Comparator.comparing(f->!f.local));
        if(folders.stream().noneMatch(f->f.local))folders.add(0,new Folder(null,"",true,"",new ArrayList<>()));
        saved=fields();
    }
    private String fields(){
        var text=new StringBuilder(name.strip()+"\n"+color);
        for(var f:folders){
            text.append("\n").append(f.id).append("=").append(f.path.strip());
            if(f.extra!=null)for(var e:f.extra)text.append("\n+").append(e.id).append("=").append(e.path);
        }
        return text.toString();
    }
    private static JsonArray array(JsonObject o,String key){return AgentModels.array(o,key);}
    private static String text(JsonObject o,String key){return AgentModels.text(o,key);}
    static JsonObject request(String operation){var o=new JsonObject();o.addProperty("operation",operation);return o;}
    private JsonObject world(){return data.has("world")?data.getAsJsonObject("world"):new JsonObject();}
    private JsonObject project(){
        for(var item:array(data,"projects"))if(text(item.getAsJsonObject(),"id").equals(projectId))return item.getAsJsonObject();
        return new JsonObject();
    }
    @Override protected String heading(){
        if(WorldLocationScreen.newer(world()))return "Saved by a newer version";
        if(deciding())return "World location changed";
        return projectId.isBlank()?"New project":name.isBlank()?"Project settings":name;
    }
    @Override protected String doneLabel(){return projectId.isBlank()&&!deciding()?"Create project":"Done";}
    @Override protected boolean canFinish(){return !busy&&!choosing;}
    // Creating is Done's; Escape leaves without it.
    @Override protected void done(){if(projectId.isBlank()&&!deciding())save();else onClose();}
    private boolean deciding(){return world().has("needsDecision")&&world().get("needsDecision").getAsBoolean();}

    @Override protected void build(){
        if(WorldLocationScreen.newer(world())){note(toomanyagents.TooManyAgents.NEWER_FORMAT);return;}
        if(deciding()&&Players.guest()){note(WorldLocationScreen.hostChooses());return;}
        if(deciding()){locationChoice(world(),busy,this::resolve);return;}
        boolean creating=projectId.isBlank();
        for(var folder:folders)folderRow(folder,!busy);
        row("Name","",(x,width,y)->{
            var field=place(new EditBox(font,x,0,width,20,Component.literal("Name")),y);
            field.setMaxLength(80);field.setValue(name);field.setResponder(v->name=v);field.setEditable(!busy);
            if(creating)setInitialFocus(field);
        });
        row("Color","",new Swatches(!busy));
        String url=text(project(),"url");
        if(!creating&&!url.isBlank())row("BB project","",button("Show in BB…",()->open(url),true));
    }

    /** Opens a web address in the browser; one that isn't valid is logged. */
    static void open(String url){
        //? if >=26.3 {
        try{com.mojang.blaze3d.Blaze3D.openUri(new java.net.URI(url));}
        catch(java.net.URISyntaxException failure){com.mojang.logging.LogUtils.getLogger().error("Couldn't open uri '{}'",url,failure);}
        //?} else
        //com.mojang.blaze3d.Blaze3D.openUri(url);
    }

    /** The dyes as inventory slots, wrapping in the control column; the chosen one sits in a slot. */
    private final class Swatches implements Controls {
        private static final int STEP=20;
        private final boolean enabled;
        Swatches(boolean enabled){this.enabled=enabled;}
        private int perRow(int width){return Math.max(1,width/STEP);}
        @Override public int height(int width){return (ProjectColor.CHOICES.size()+perRow(width)-1)/perRow(width)*STEP;}
        @Override public void place(int x,int width,int y){
            var dyes=ProjectColor.CHOICES;int perRow=perRow(width);
            for(int i=0;i<dyes.size();i++){
                var dye=dyes.get(i);String name=dye.getSerializedName();
                //? if >=26.3 {
                var icon=new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.withDefaultNamespace(name+"_dye")));
                //?} else
                //var icon=new ItemStack(DyeItem.byColor(dye));
                var swatch=new Button(x+i%perRow*STEP,0,STEP,20,Component.translatable("color.minecraft."+name),b->{color=name;rebuildForm();},n->n.get()){
                    @Override protected void /*? if >=26.1 {*/extractContents/*?} else {*//*renderWidget*//*?}*/(GuiGraphicsExtractor g/*? if <26.4 {*//*,int mx,int my,float delta*//*?}*/){
                        int x0=getX()+(getWidth()-16)/2,y0=getY()+2;
                        if(color.equals(name))Panel.slot(g,x0,y0);
                        g.item(icon,x0,y0);
                        //? if >=1.21.6 {
                        if(isHighlighted())g.fill(x0,y0,x0+16,y0+16,0x80FFFFFF);
                        //?} else
                        //if(isHighlighted())g.fillGradient(net.minecraft.client.renderer.rendertype.RenderType.guiOverlay(),x0,y0,x0+16,y0+16,0x80FFFFFF,0x80FFFFFF,0);
                    }
                };
                swatch.setTooltip(Tooltip.create(swatch.getMessage()));
                swatch.active=enabled;ProjectScreen.this.place(swatch,y+i/perRow*STEP);
            }
        }
    }
    // A new project takes a dye no other project uses, when one is left.
    private String unusedColor(){
        var used=new HashSet<String>();for(var item:array(data,"projects"))used.add(text(item.getAsJsonObject(),"color"));
        var free=ProjectColor.CHOICES.stream().map(DyeColor::getSerializedName).filter(c->!used.contains(c)).toList();
        var pool=free.isEmpty()?ProjectColor.CHOICES.stream().map(DyeColor::getSerializedName).toList():free;
        return pool.get(new Random().nextInt(pool.size()));
    }
    // This computer's folders are chosen with the native picker, from their buttons; other machines' change in BB.
    private void folderRow(Folder folder,boolean enabled){
        var extra=folder.extra==null?List.<Extra>of():folder.extra;
        if(!folder.local){
            row(folder.machine,"This project's folder on that machine. Change it in BB.",value(folder.path.isBlank()?"None chosen":home(folder.path)));
            for(var e:extra)row("","",value(home(e.path)));
            return;
        }
        row("Main folder","",(x,width,y)->pathButton(folder.path,()->chooseFolder(folder),enabled&&!choosing,x,width,y));
        if(folder.extra==null||folder.path.isBlank())return;
        for(var e:folder.extra)row("","",new ExtraControls(folder,e,enabled&&!choosing));
        row("","",button("Add folder…",()->chooseExtra(folder,null),enabled&&!choosing));
    }
    /** A folder's button, which chooses it again; its tooltip has the full path. */
    private void pathButton(String path,Runnable choose,boolean enabled,int x,int width,int y){
        var button=place(Button.builder(Component.literal(path.isBlank()?"Choose…":home(path)),b->choose.run()).bounds(x,0,width,20).build(),y);
        if(!path.isBlank())button.setTooltip(Tooltip.create(Component.literal(path)));
        button.active=enabled;
    }
    /** An extra folder's button and one that takes it out of the project. */
    private final class ExtraControls implements Controls {
        private final Folder folder; private final Extra extra; private final boolean enabled;
        ExtraControls(Folder folder,Extra extra,boolean enabled){this.folder=folder;this.extra=extra;this.enabled=enabled;}
        @Override public void place(int x,int width,int y){
            pathButton(extra.path,()->chooseExtra(folder,extra),enabled,x,width-22,y);
            var remove=ProjectScreen.this.place(Button.builder(Component.literal("×"),b->{take(folder,extra);rebuildForm();}).bounds(x+width-20,0,20,20).build(),y);
            remove.setTooltip(Tooltip.create(Component.literal("Remove from this project. The folder stays on disk.")));remove.active=enabled;
        }
    }
    // Home folders read as ~ on any machine; the tooltip keeps the full path.
    static String home(String path){return path.replaceFirst("^(/Users/[^/]+|/home/[^/]+|[A-Za-z]:\\\\Users\\\\[^\\\\]+)(?=$|[/\\\\])","~");}
    private void chooseFolder(Folder row){
        choosing=true;rebuildForm();
        FolderDialog.choose("Project folder",row.path).thenAccept(path->{
            choosing=false;
            String folder=path==null?"":path.replaceAll("/+$","");
            String clash=folder.isBlank()||row.extra==null?"":clash(folder,row.extra.stream().map(e->e.path).toList());
            feedback=clash;
            if(folder.isBlank()||!clash.isEmpty()||!projectId.isBlank()){
                if(!folder.isBlank()&&clash.isEmpty())row.path=folder;
                rebuildForm();
                return;
            }
            var propose=request("propose");propose.addProperty("folder",folder);
            run(propose,proposed->{
                if(!text(proposed,"projectId").isBlank()){feedback="That folder is already the project "+text(proposed,"name")+".";return;}
                row.path=folder;
                if(name.isBlank())name=text(proposed,"name");
            });
        });
    }
    /** Chooses an extra folder for row, or adds one when row is null. */
    private void chooseExtra(Folder folder,Extra row){
        choosing=true;rebuildForm();
        FolderDialog.choose("Extra folder",row==null?folder.path:row.path).thenAccept(path->{
            choosing=false;
            String chosen=path==null?"":path.replaceAll("/+$","");
            if(chosen.isBlank()||row!=null&&chosen.equals(row.path)){rebuildForm();return;}
            var others=new ArrayList<String>(List.of(folder.path.strip()));
            for(var e:folder.extra)if(e!=row)others.add(e.path);
            feedback=clash(chosen,others);
            // A changed folder is the old one taken out and the new one put in its place.
            if(feedback.isEmpty()){
                int at=row==null?folder.extra.size():folder.extra.indexOf(row);
                if(row!=null)take(folder,row);
                folder.extra.add(at,new Extra(null,chosen));
            }
            rebuildForm();
        });
    }
    private static void take(Folder folder,Extra extra){folder.extra.remove(extra);if(extra.id!=null)folder.removed.add(extra.id);}
    /** Why chosen can't join a project beside others, as BB would refuse it, or "" when it can. */
    private static String clash(String chosen,List<String> others){
        try{
            var path=Path.of(chosen);
            for(String other:others){
                if(other.isBlank())continue;
                var existing=Path.of(other);
                if(path.equals(existing))return "That folder is already in this project.";
                if(path.startsWith(existing))return "That folder is inside "+home(other)+", which is already in this project.";
                if(existing.startsWith(path))return "That folder holds "+home(other)+", which is already in this project.";
            }
        }catch(RuntimeException invalid){return "That folder can't be used.";}
        return "";
    }
    private void save(){
        boolean creating=projectId.isBlank();
        if(name.isBlank()||creating&&folders.get(0).path.isBlank()){feedback="Enter a name and choose a folder.";cancelClose();return;}
        var req=request(creating?"create":"configure");req.addProperty("projectId",projectId);
        req.addProperty("name",name.strip());
        req.addProperty("color",color);
        if(creating){req.addProperty("folder",folders.get(0).path.strip());req.add("extra",added(folders.get(0)));}
        else {
            var rows=new JsonArray();
            // Only this computer's folder is sent; a new one is added.
            for(var f:folders)if(f.local&&!f.path.isBlank()){
                var row=new JsonObject();if(f.id!=null)row.addProperty("id",f.id);row.addProperty("path",f.path.strip());
                if(f.extra!=null){
                    var removed=new JsonArray();for(String id:f.removed)removed.add(id);
                    row.add("removed",removed);row.add("added",added(f));
                }
                rows.add(row);
            }
            req.add("folders",rows);
        }
        run(req,r->{
            if(!creating){saved=fields();leave();return;}
            String id=r.has("projectId")?text(r,"projectId"):text(r,"id");
            // Creation is complete even if the caller's follow-up (such as binding a block) fails.
            projectId=id;saved=fields();
            toomanyagents.TooManyAgentsClientSettings.get().useProject(id);
            if(created!=null){var callback=created;created=null;callback.accept(id);return;}
            minecraft.gui.setScreen(edit(access,id,back()));
        });
    }
    private static JsonArray added(Folder folder){
        var paths=new JsonArray();
        for(var e:folder.extra)if(e.id==null)paths.add(e.path);
        return paths;
    }
    private void resolve(String choice){var req=request("world-resolve");req.addProperty("choice",choice);run(req,r->{});}
    private void run(JsonObject req,Consumer<JsonObject> done){
        busy=true;feedback="Working…";rebuildForm();
        access.projectCommand(req).whenComplete((result,error)->net.minecraft.client.Minecraft.getInstance().execute(()->{
            busy=false;data=access.projects();feedback=error==null?"":Errors.sentence(error);
            if(error!=null)cancelClose();
            if(error==null)done.accept(result);
            if(minecraft.gui.screen()==this)rebuildForm();
        }));
    }
    // Edits save on the way out; leaving a new project unsubmitted discards it.
    @Override public void onClose(){
        if(busy)return;
        if(projectId.isBlank()||deciding()||fields().equals(saved))leave();
        else{closing=true;save();}
    }
    // Set when closing could not save; an immediate second Escape discards the edits.
    private boolean closing,discardOnEscape;
    @Override protected void cancelClose(){
        super.cancelClose();
        if(closing&&!feedback.isBlank()){discardOnEscape=true;feedback+=" Esc again to discard.";}
        closing=false;
    }
    //? if >=1.21.9 {
    @Override public boolean keyPressed(net.minecraft.client.input.KeyEvent event){
        int key=event.key();
    //?} else
    //@Override public boolean keyPressed(int key,int scan,int modifiers){
        if(key==com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE&&discardOnEscape&&!busy){leave();return true;}
        discardOnEscape=false;
        return super.keyPressed(/*? if >=1.21.9 {*/event/*?} else {*//*key,scan,modifiers*//*?}*/);
    }
    //? if >=1.21.9 {
    @Override public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event,boolean doubleClick){discardOnEscape=false;return super.mouseClicked(event,doubleClick);}
    //?} else
    //@Override public boolean mouseClicked(double x,double y,int button){discardOnEscape=false;return super.mouseClicked(x,y,button);}
}
