package toomanyagents.ui;

import com.google.gson.*;
import toomanyagents.ProjectColor;
import net.minecraft.client.gui.GuiGraphics;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

/** One project's name, color and folders; with no project id it creates one. */
public final class ProjectScreen extends SettingsFormScreen {
    /** A project's folder on one machine; BB keeps one per machine. Only this computer's can be chosen here. */
    private static final class Folder {
        final String id,machine; final boolean local; String path;
        Folder(String id,String path,boolean local,String machine){this.id=id;this.path=path;this.local=local;this.machine=machine;}
    }
    private final AgentUiAccess access;
    private final Screen parent;
    private JsonObject data;
    private String projectId,name="",color="",saved="";
    private final List<Folder> folders=new ArrayList<>();
    private boolean busy,choosing;
    private Consumer<String> created;
    // Set by a project block, which reopens its own container instead of returning to a parent screen.
    private Runnable back;

    public static ProjectScreen create(AgentUiAccess access,Screen parent){return new ProjectScreen(access,parent,"");}
    public static ProjectScreen create(AgentUiAccess access,Screen parent,Consumer<String> created){var screen=create(access,parent);screen.created=created;return screen;}
    public static ProjectScreen edit(AgentUiAccess access,Screen parent,String projectId){
        for(var item:array(access.projects(),"projects"))if(text(item.getAsJsonObject(),"id").equals(projectId)&&text(item.getAsJsonObject(),"kind").equals("world"))throw new IllegalArgumentException("World projects have no settings.");
        return new ProjectScreen(access,parent,projectId);}
    ProjectScreen returningTo(Runnable back){this.back=back;return this;}
    private ProjectScreen(AgentUiAccess access,Screen parent,String projectId){
        super(Component.literal(projectId.isBlank()?"New project":"Project settings"));
        this.access=access;this.parent=parent;this.projectId=projectId;data=access.projects();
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
    @Override protected String heading(){return projectId.isBlank()?"New project":name.isBlank()?"Project settings":name;}
    public String projectId(){return projectId;}
    // "No project" keeps BB's managed name and folder.
    private boolean automatic(){return Set.of("personal","world").contains(text(project(),"kind"));}
    private boolean deciding(){return world().has("needsDecision")&&world().get("needsDecision").getAsBoolean();}

    @Override protected void init(){
        begin();
        if(deciding()){
            section("World location changed");note("Is this the original world in a new location, or a separate copy?");
            action("Original save","Moved original",()->resolve("move"),!busy);
            action("Copied save","Separate copy",()->resolve("copy"),!busy);
            note("A separate copy gets a new world identity. Original agents and history stay with the original world.");
            done();return;
        }
        boolean creating=projectId.isBlank(),editable=!busy&&!automatic();
        if(automatic())value("Name",name);
        else {var nameField=input("Name",name,80,v->name=v,!busy);if(creating)setInitialFocus(nameField);}
        colorRow(!busy);
        for(var folder:folders)folderRow(folder,editable);
        String url=text(project(),"url");
        if(creating)submit("Create project",this::save,!busy);
        else if(!url.isBlank())done("Show in BB",()->net.minecraft.Util.getPlatform().openUri(url),true);
        else done();
    }
    private void colorRow(boolean enabled){
        var dyes=ProjectColor.CHOICES;
        int y=row("Color"), step=Math.min(20,controlWidth/dyes.size());
        for(int i=0;i<dyes.size();i++){
            var dye=dyes.get(i);String name=dye.getSerializedName();
            var icon=new ItemStack(DyeItem.byColor(dye));
            var swatch=new Button(controlX+i*step,0,step,20,Component.translatable("color.minecraft."+name),b->{color=name;rebuildForm();},n->n.get()){
                @Override protected void renderWidget(GuiGraphics g,int mx,int my,float delta){
                    int x0=getX()+(getWidth()-16)/2,y0=getY()+2;
                    // The chosen dye sits in an inventory slot; hovering highlights like a slot.
                    if(color.equals(name))Panel.slot(g,x0,y0);
                    g.renderItem(icon,x0,y0);
                    if(isHoveredOrFocused())g.fillGradient(net.minecraft.client.renderer.RenderType.guiOverlay(),x0,y0,x0+16,y0+16,0x80FFFFFF,0x80FFFFFF,0);
                }
            };
            swatch.setTooltip(Tooltip.create(swatch.getMessage()));
            swatch.active=enabled;place(swatch,y);
        }
    }
    // A new project takes a dye no other project uses, when one is left.
    private String unusedColor(){
        var used=new HashSet<String>();for(var item:array(data,"projects"))used.add(text(item.getAsJsonObject(),"color"));
        var free=ProjectColor.CHOICES.stream().map(DyeColor::getSerializedName).filter(c->!used.contains(c)).toList();
        var pool=free.isEmpty()?ProjectColor.CHOICES.stream().map(DyeColor::getSerializedName).toList():free;
        return pool.get(new Random().nextInt(pool.size()));
    }
    // Folders are read-only text; this computer's is changed with the native picker, other machines' in BB.
    private void folderRow(Folder folder,boolean enabled){
        String note=folder.local?"":"Checkout on "+folder.machine+". Change it in BB.";
        int y=row(folder.local?"Folder":folder.machine,note), width=controlWidth-68;
        String shown=folder.path.isBlank()?"None":home(folder.path);
        if(font.width(shown)>width)shown="…"+font.plainSubstrByWidth(shown,width-font.width("…"),true);
        var path=new net.minecraft.client.gui.components.StringWidget(controlX,0,width,20,Component.literal(shown),font).alignLeft();
        path.setColor(folder.local&&!folder.path.isBlank()?0xE0E0E0:0x808080);
        String detail=folder.path.isBlank()?note:note.isBlank()?folder.path:folder.path+"\n"+note;
        if(!detail.isBlank())path.setTooltip(Tooltip.create(Component.literal(detail)));
        place(path,y);
        var choose=Button.builder(Component.literal("Choose…"),b->chooseFolder(folder)).bounds(controlX+controlWidth-60,0,60,20).build();
        choose.active=folder.local&&enabled&&!choosing;
        if(!note.isBlank())choose.setTooltip(Tooltip.create(Component.literal(note)));
        place(choose,y);
    }
    // Home folders read as ~ on any machine; the tooltip keeps the full path.
    static String home(String path){return path.replaceFirst("^(/Users/[^/]+|/home/[^/]+|[A-Za-z]:\\\\Users\\\\[^\\\\]+)(?=$|[/\\\\])","~");}
    // The native dialog blocks until closed, so it runs off the render thread.
    private void chooseFolder(Folder row){
        choosing=true;rebuildForm();
        // The dialog won't open on a missing folder, so start from the nearest one that still exists.
        var existing=Path.of(row.path.isBlank()?System.getProperty("user.home"):row.path);
        while(existing!=null&&!java.nio.file.Files.isDirectory(existing))existing=existing.getParent();
        String start=existing==null?System.getProperty("user.home"):existing.toString().replaceAll("/+$","");
        CompletableFuture.supplyAsync(()->TinyFileDialogs.tinyfd_selectFolderDialog("Project folder",start+"/"))
            .whenComplete((path,error)->net.minecraft.client.Minecraft.getInstance().execute(()->{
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
        if(!automatic())req.addProperty("name",name.strip());
        req.addProperty("color",color);
        if(creating)req.addProperty("folder",folders.get(0).path.strip());
        else if(!automatic()){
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
            if(!docked()){minecraft.setScreen(edit(access,parent,id).returningTo(back));return;}
        });
    }
    private void leave(){if(back!=null&&!docked())back.run();else leave(parent);}
    private void resolve(String choice){var req=request("world-resolve");req.addProperty("choice",choice);run(req,r->{});}
    private void run(JsonObject req,Consumer<JsonObject> done){
        busy=true;feedback="Working…";rebuildForm();
        access.projectCommand(req).whenComplete((result,error)->net.minecraft.client.Minecraft.getInstance().execute(()->{
            busy=false;data=access.projects();feedback=error==null?"":AgentModels.error(error);
            if(error!=null)cancelClose();
            if(error==null)done.accept(result);
            if(docked()||minecraft.screen==this)rebuildForm();
        }));
    }
    // Edits save on the way out; leaving a new project unsubmitted discards it.
    @Override public void onClose(){
        if(busy)return;
        if(projectId.isBlank()||deciding()||fields().equals(saved))leave();
        else save();
    }
}
