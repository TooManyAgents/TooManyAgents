package toomanyagents.ui;

import com.google.gson.*;
import toomanyagents.ProjectColor;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.DyeColor;
//? if <26.3
//import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
//? if >=26.3 {
import org.lwjgl.sdl.SDLDialog;
import org.lwjgl.sdl.SDL_DialogFileCallback;
import org.lwjgl.system.MemoryUtil;
//?} else
//import org.lwjgl.util.tinyfd.TinyFileDialogs;

/** One project's name, color and folders; with no project id it creates one. */
public final class ProjectScreen extends SettingsFormScreen {
    /** A project's folder on one machine; BB keeps one per machine. Only this computer's can be chosen here. */
    private static final class Folder {
        final String id,machine; final boolean local; String path;
        Folder(String id,String path,boolean local,String machine){this.id=id;this.path=path;this.local=local;this.machine=machine;}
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
            folders.add(new Folder(text(f,"id"),text(f,"path"),f.has("local")&&f.get("local").getAsBoolean(),text(f,"machine")));}
        // This computer's folder leads; a project without one can choose it here.
        folders.sort(Comparator.comparing(f->!f.local));
        if(folders.stream().noneMatch(f->f.local))folders.add(0,new Folder(null,"",true,""));
        saved=fields();
    }
    private String fields(){
        var text=new StringBuilder(name.strip()+"\n"+color);
        for(var f:folders)text.append("\n").append(f.id).append("=").append(f.path.strip());
        return text.toString();
    }
    private static JsonArray array(JsonObject o,String key){return AgentModels.array(o,key);}
    private static String text(JsonObject o,String key){return AgentModels.text(o,key);}
    private static JsonObject request(String operation){var o=new JsonObject();o.addProperty("operation",operation);return o;}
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
        //net.minecraft.util.Util.getPlatform().openUri(url);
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
                    @Override protected void /*? if >=26.1 {*/extractContents/*?} else {*//*renderWidget*//*?}*/(GuiGraphicsExtractor g,int mx,int my,float delta){
                        int x0=getX()+(getWidth()-16)/2,y0=getY()+2;
                        if(color.equals(name))Panel.slot(g,x0,y0);
                        g.item(icon,x0,y0);
                        //? if >=1.21.6 {
                        if(isHoveredOrFocused())g.fill(x0,y0,x0+16,y0+16,0x80FFFFFF);
                        //?} else
                        //if(isHoveredOrFocused())g.fillGradient(net.minecraft.client.renderer.rendertype.RenderType.guiOverlay(),x0,y0,x0+16,y0+16,0x80FFFFFF,0x80FFFFFF,0);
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
    // This computer's folder is chosen with the native picker, from its button; other machines' change in BB.
    private void folderRow(Folder folder,boolean enabled){
        if(!folder.local){row(folder.machine,"This project's folder on that machine. Change it in BB.",value(folder.path.isBlank()?"None chosen":home(folder.path)));return;}
        row("Folder","",button(folder.path.isBlank()?"Choose…":home(folder.path),()->chooseFolder(folder),enabled&&!choosing));
    }
    // Home folders read as ~ on any machine; the tooltip keeps the full path.
    static String home(String path){return path.replaceFirst("^(/Users/[^/]+|/home/[^/]+|[A-Za-z]:\\\\Users\\\\[^\\\\]+)(?=$|[/\\\\])","~");}
    private void chooseFolder(Folder row){
        choosing=true;rebuildForm();
        // The dialog won't open on a missing folder, so start from the nearest one that still exists.
        var existing=Path.of(row.path.isBlank()?System.getProperty("user.home"):row.path);
        while(existing!=null&&!java.nio.file.Files.isDirectory(existing))existing=existing.getParent();
        String start=existing==null?System.getProperty("user.home"):existing.toString().replaceAll("/+$","");
        //? if >=26.3 {
        // The system's dialog answers later, with no folder when it is cancelled or fails.
        var picked=new CompletableFuture<String>();
        var answer=SDL_DialogFileCallback.create((userdata,files,filter)->{
            long first=files==0?0:MemoryUtil.memGetAddress(files);
            picked.complete(first==0?null:MemoryUtil.memUTF8(first));
        });
        SDLDialog.SDL_ShowOpenFolderDialog(answer,0,0,start+"/",false);
        // Queued, so the dialog has returned from its callback before the callback is freed.
        picked.whenComplete((path,error)->net.minecraft.client.Minecraft.getInstance().schedule(()->{
                answer.free();
        //?} else {
        /*// The native dialog blocks until closed, so it runs off the render thread.
        CompletableFuture.supplyAsync(()->TinyFileDialogs.tinyfd_selectFolderDialog("Project folder",start+"/"))
            .whenComplete((path,error)->net.minecraft.client.Minecraft.getInstance().execute(()->{
        *///?}
                choosing=false;
                String folder=path==null?"":path.replaceAll("/+$","");
                if(!folder.isBlank())row.path=folder;
                defaultName();
                rebuildForm();
            }));
    }
    private void defaultName(){
        String primary=folders.isEmpty()?"":folders.get(0).path.strip();
        if(!name.isBlank()||primary.isBlank())return;
        try{var leaf=Path.of(primary).getFileName();if(leaf!=null)name=leaf.toString();}catch(Exception ignored){}
    }
    private void save(){
        boolean creating=projectId.isBlank();
        if(creating)defaultName();
        if(name.isBlank()||creating&&folders.get(0).path.isBlank()){feedback="Enter a name and choose a folder.";cancelClose();return;}
        var req=request(creating?"create":"configure");req.addProperty("projectId",projectId);
        req.addProperty("name",name.strip());
        req.addProperty("color",color);
        if(creating)req.addProperty("folder",folders.get(0).path.strip());
        else {
            var rows=new JsonArray();
            // Only this computer's folder is sent; a new one is added.
            for(var f:folders)if(f.local&&!f.path.isBlank()){var row=new JsonObject();if(f.id!=null)row.addProperty("id",f.id);row.addProperty("path",f.path.strip());rows.add(row);}
            req.add("folders",rows);
        }
        run(req,r->{
            if(!creating){saved=fields();leave();return;}
            String id=r.has("projectId")?text(r,"projectId"):text(r,"id");
            // Creation is complete even if the caller's follow-up (such as binding a block) fails.
            projectId=id;saved=fields();
            if(created!=null){var callback=created;created=null;callback.accept(id);return;}
            minecraft.gui.setScreen(edit(access,id,back()));
        });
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
