package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Shared row layout and dropdowns for the two native settings screens. */
public abstract class SettingsFormScreen extends Screen {
    /** A dropdown option; disabled options are shown but cannot be chosen, and hovering one gives its reason if it has one. */
    protected record Choice(String id, String label, boolean enabled, String reason) {
        Choice(String id, String label) { this(id, label, true, ""); }
        Choice(String id, String label, boolean enabled) { this(id, label, enabled, ""); }
    }
    private record Placed(AbstractWidget widget, int offset) {}
    // x and width are set only for labels above controls; others start at the form's left edge.
    private record Text(String value, int offset, int color, boolean fullWidth, boolean rule, int x, int width) {
        Text(String value,int offset,int color,boolean fullWidth,boolean rule) { this(value,offset,color,fullWidth,rule,-1,0); }
    }
    protected int left, contentWidth, controlX, controlWidth, formTop, formBottom, rowY;
    protected int scroll;
    protected String feedback = "";
    private final List<Placed> controls = new ArrayList<>();
    private final List<Text> labels = new ArrayList<>();
    private record Light(int offset, int color) {}
    private final List<Light> lights = new ArrayList<>();
    private final List<Button> popupButtons = new ArrayList<>();
    private List<Choice> choices = List.of();
    private Consumer<String> choose;
    private Button anchor;
    private BodyPicker bodyPicker;
    private int popupX, popupY, popupWidth, popupRows, choiceOffset, choiceIndex;
    private boolean draggingScroll;
    // Set while the form is a pane beside or over a chat rather than its own screen.
    private Runnable close;
    private Runnable afterClose;
    private boolean side, header;
    protected List<Panel.Tab> tabs = List.of();
    protected int tab;
    protected int panelX, panelY, panelWidth, panelHeight;
    private static final int INK = Panel.INK, FAINT = Panel.FAINT;

    protected SettingsFormScreen(Component title) { super(title); }

    /** Shows the form as a bare pane: no title or Done; closing runs the callback instead of changing screens. */
    public void dock(Runnable close) { this.close = close; }
    /** A docked form that stands in for the chat, with its own heading and close button. */
    public void dockWithHeader(Runnable close) { this.close = close; header = true; }
    protected String heading() { return title.getString(); }
    protected boolean docked() { return close != null; }
    /** Draws the form as a vanilla container: a stone-gray panel with creative tabs above it. */
    protected void panel(Panel.Tab... tabs) { this.tabs = List.of(tabs); }
    protected boolean paneled() { return !tabs.isEmpty() && !docked(); }
    /** The panel's width and height; a small block's form can be as compact as a furnace. */
    protected int[] panelSize() { return new int[] {Panel.WIDTH, Panel.HEIGHT}; }
    /** Side panes use tighter padding than a pane covering a chat. */
    public void side(boolean value) { if (side != value) { side = value; if (minecraft != null) rebuildForm(); } }
    protected void leave(Screen parent) {
        var next = afterClose;
        if (close != null) close.run();
        else if (minecraft.screen == this) minecraft.setScreen(parent);
        afterClose = null;
        if (next != null) next.run();
    }
    /** Navigation waits for a successful save; validation errors keep this form visible. */
    void closeThen(Runnable next) { afterClose = next; onClose(); }
    protected void cancelClose() { afterClose = null; }
    /** Whether this form is closing to show something else, rather than just closing. */
    boolean navigating() { return afterClose != null; }

    protected void begin() {
        closeDropdown(); bodyPicker = null; controls.clear(); labels.clear(); lights.clear(); rowY = 0;
        if (paneled()) {
            panelWidth = Math.min(panelSize()[0], width - 16); panelHeight = Math.min(panelSize()[1], height - (tabs.size() > 1 ? 36 : 12));
            panelX = (width - panelWidth) / 2; panelY = Panel.top(height, panelHeight, tabs.size() > 1);
            left = panelX + 8; contentWidth = panelWidth - 16; formTop = panelY + 20; formBottom = panelY + panelHeight - 8;
        }
        else if (docked()) { left = side ? 4 : 10; contentWidth = Math.max(60, width - left - (side ? 12 : 18)); formTop = header ? 36 : 6; formBottom = height - (header ? 38 : 16); }
        else { contentWidth = Math.min(600, width - 32); left = (width - contentWidth) / 2; formTop = 34; formBottom = height - 48; }
        int labelWidth = paneled() ? Math.min(84, contentWidth * 2 / 5) : Math.min(164, contentWidth * 2 / 5);
        controlX = left + labelWidth + 12; controlWidth = contentWidth - labelWidth - 12;
        if (controlColumn() > 0) {
            // Controls keep to a column on the right, and the form stops growing, so they stay near their labels.
            contentWidth = Math.min(contentWidth, controlColumn() * 3);
            controlWidth = Math.min(controlColumn(), contentWidth / 2); controlX = left + contentWidth - controlWidth;
        }
        if (header) addRenderableWidget(new Button(left+contentWidth-14,9,14,14,Component.literal("×"),b -> onClose(),n -> n.get()) {
            @Override protected void renderWidget(GuiGraphics g,int x,int y,float delta) {
                if (isHoveredOrFocused()) g.fill(getX(),getY(),getRight(),getBottom(),Composer.HOVER);
                g.drawCenteredString(font,"×",getX()+getWidth()/2,getY()+3,isHoveredOrFocused()?0xFFFFFFFF:0xFF9A9A9A);
            }
        });
    }
    /** The width of a right-hand control column; 0 splits each row between its label and control. */
    protected int controlColumn() { return 0; }

    /** Minecraft's centered Done; screens save as they close. */
    protected void done() {
        int w=Math.min(200,contentWidth);
        // A panel closes like a vanilla container, with Escape or the inventory key.
        if (!docked() && !paneled()) addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds((width-w)/2,height-26,w,20).build());
        // A form in the chat's place keeps Done under its rows, beside the × that does the same.
        else if (header) addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(left+(contentWidth-w)/2,height-28,w,20).build());
        layout();
    }

    /** Done beside one other footer action, as in vanilla's options screens. A docked pane has no footer, so the action becomes a row. */
    protected void done(String label, Runnable action, boolean enabled) {
        if (docked() || paneled()) { action("",label,action,enabled); done(); return; }
        int w=Math.min(150,(contentWidth-8)/2), x=width/2-w-4;
        addRenderableWidget(Button.builder(Component.literal(label), b -> action.run()).bounds(x,height-26,w,20).build()).active=enabled;
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(width/2+4,height-26,w,20).build());
        layout();
    }

    /** A creation action sits right under the form it submits. */
    protected void submit(String label, Runnable action, boolean enabled) {
        rowY+=8;
        int w=Math.max(100,font.width(label)+24);
        place(Button.builder(Component.literal(label), b -> action.run()).bounds(left+contentWidth-w,0,w,20).build(),rowY).active=enabled;
        rowY+=24;
        layout();
    }

    protected void section(String text) {
        if(rowY>0) rowY+=12;
        labels.add(new Text(text,rowY+4,paneled()?INK:0xFFFFFF,true,true)); rowY+=20;
    }
    /** A row whose label follows a small colored square, like a status light. */
    protected int status(String label,int color) {
        int y=rowY; lights.add(new Light(y+6,color)); label(left+11,controlX-left-27,y+6,label,0xD4D4D4); rowY+=24; return y;
    }
    /** Space between groups of rows. */
    protected void gap() { rowY+=16; }
    protected void note(String text) {
        // Store plain text here; native wrapping has already determined each row.
        for(var line:font.split(Component.literal(text),contentWidth-12)) {
            labels.add(new Text(plain(line),rowY,paneled()?FAINT:0xAAAAAA,true,false)); rowY+=12;
        }
        rowY+=6;
    }
    protected int row(String label) {
        return row(label,"");
    }
    /** A heading and description for the rows below it. */
    protected void group(String label,String description) {
        labels.add(new Text(label,rowY+1,paneled()?INK:0xD4D4D4,false,false));
        var lines=font.split(Component.literal(description),contentWidth);
        for(int i=0;i<lines.size();i++)labels.add(new Text(plain(lines.get(i)),rowY+13+i*10,paneled()?FAINT:0x8C8C8C,true,false));
        rowY+=13+lines.size()*10+6;
    }

    /**
     * A label beside its control. A label too long for its column wraps, and a description wraps under it in grey; the
     * control then aligns with the label's top.
     */
    protected int row(String label,String description) {
        int y=rowY,color=paneled()?INK:0xD4D4D4;
        var names=font.split(Component.literal(label),labelWidth());
        if(description.isBlank()&&names.size()==1){labels.add(new Text(label,y+6,color,false,false));rowY+=24;return y;}
        for(int i=0;i<names.size();i++)labels.add(new Text(plain(names.get(i)),y+1+i*10,color,false,false));
        var lines=description.isBlank()?List.<net.minecraft.util.FormattedCharSequence>of():font.split(Component.literal(description),labelWidth());
        int below=y+3+names.size()*10;
        for(int i=0;i<lines.size();i++)labels.add(new Text(plain(lines.get(i)),below+i*10,paneled()?FAINT:0x8C8C8C,false,false));
        rowY=Math.max(y+24,below+lines.size()*10+8);
        return y;
    }
    private int labelWidth() { return controlX-left-(paneled()?6:16); }
    private static String plain(net.minecraft.util.FormattedCharSequence line) {
        StringBuilder value=new StringBuilder(); line.accept((i,style,point)->{value.appendCodePoint(point);return true;});
        return value.toString();
    }
    protected <T extends AbstractWidget> T place(T widget,int offset) {
        controls.add(new Placed(addWidget(widget),offset)); widget.setY(formTop+offset-scroll); return widget;
    }
    protected EditBox input(String label,String value,int limit,Consumer<String> change,boolean enabled) {
        int y=row(label);
        var field=new EditBox(font,controlX,0,controlWidth,20,Component.literal(label));
        field.setMaxLength(limit);field.setValue(value);field.setResponder(change);field.setEditable(enabled);
        return place(field,y);
    }
    protected EditBox value(String label,String value) {
        int y=row(label);
        boolean paneled=paneled();
        var field=new EditBox(font,controlX,0,controlWidth,12,Component.literal(label)){
            // A long value keeps its end, which matters most for paths. Outside panels it aligns right with the other controls.
            @Override public void renderWidget(GuiGraphics g,int x,int y,float delta) {
                String text=getValue();
                if(font.width(text)>getWidth())text="…"+font.plainSubstrByWidth(text,getWidth()-font.width("…"),true);
                if(paneled)g.drawString(font,text,getX(),getY(),INK,false);
                else g.drawString(font,text,getRight()-font.width(text),getY(),0xAAAAAA);
            }
        };
        field.setMaxLength(8192);field.setValue(value);field.setEditable(false);
        field.setBordered(false);field.setTextColorUneditable(paneled()?INK:0xAAAAAA);
        if(font.width(value)>controlWidth)field.setTooltip(Tooltip.create(Component.literal(value)));
        return place(field,y+6);
    }
    protected Checkbox toggle(String label,String description,boolean checked,Consumer<Boolean> change,boolean enabled) {
        int first=labels.size(),y=row(label,description);
        // A checkbox is narrow, so its label may run up to it.
        var title=labels.get(first);
        labels.set(first,new Text(title.value(),title.offset(),title.color(),false,false,left,contentWidth-Checkbox.getBoxSize(font)-6));
        var widget=Checkbox.builder(Component.empty(),font).pos(left+contentWidth-Checkbox.getBoxSize(font),0).selected(checked)
            .onValueChange((box,v)->change.accept(v)).build();
        // One that can't be changed is dimmed, as vanilla's own stays bright.
        widget.active=enabled;if(!enabled)widget.setAlpha(0.45F);return place(widget,y+1);
    }
    /** One button per value. The chosen one looks like a button and the rest look disabled, though they stay clickable. */
    protected void segments(String label,String description,List<String> values,int selected,java.util.function.IntConsumer change) {
        int y=row(label,description),count=values.size();
        for(int i=0;i<count;i++) {
            int index=i,x0=controlX+controlWidth*i/count,x1=controlX+controlWidth*(i+1)/count;
            var button=new Button(x0,0,x1-x0,20,Component.literal(values.get(i)),b->change.accept(index),n->n.get()) {
                @Override protected void renderWidget(GuiGraphics g,int x,int y,float delta) {
                    boolean lit=index==selected||isHoveredOrFocused();
                    g.blitSprite(SPRITES.get(lit,isHoveredOrFocused()),getX(),getY(),getWidth(),getHeight());
                    renderString(g,font,lit?0xFFFFFFFF:0xFFA0A0A0);
                }
            };
            place(button,y);
        }
    }
    protected Button action(String label,String caption,Runnable run,boolean enabled) {
        int y=row(label);
        var widget=Button.builder(Component.literal(caption),b->run.run()).bounds(controlX,0,controlWidth,20).build();
        widget.active=enabled;return place(widget,y);
    }
    protected Button[] actions(String label,String first,Runnable a,String second,Runnable b,boolean enabled) {
        int y=row(label), w=(controlWidth-6)/2;
        var one=Button.builder(Component.literal(first),button->a.run()).bounds(controlX,0,w,20).build();
        var two=Button.builder(Component.literal(second),button->b.run()).bounds(controlX+w+6,0,controlWidth-w-6,20).build();
        one.active=two.active=enabled;place(one,y);place(two,y);return new Button[]{one,two};
    }
    protected Button choice(String label,String selected,List<Choice> options,Consumer<String> change,boolean enabled) {
        return dropdown(controlX,controlWidth,row(label),selected,options,change,enabled);
    }
    /** A dropdown anywhere in the form, at a row offset. */
    protected Button dropdown(int x,int width,int offset,String selected,List<Choice> options,Consumer<String> change,boolean enabled) {
        String text=options.stream().filter(o->o.id().equals(selected)).map(Choice::label).findFirst().orElse(selected.isBlank()?"Choose…":selected);
        var button=Button.builder(Component.literal(font.plainSubstrByWidth(text,width-24)+" ▾"),b->openDropdown(b,options,selected,change))
            .bounds(x,0,width,20).build();
        if(font.width(text)>width-24)button.setTooltip(Tooltip.create(Component.literal(text)));
        button.active=enabled&&!options.isEmpty();
        return place(button,offset);
    }
    /** A body dropdown: portraits and typed search. A blank selection is the fallback, labeled as given. */
    protected Button bodyDropdown(int x,int width,int offset,String selected,String fallback,List<String> bodies,Consumer<String> change,boolean enabled) {
        var all=new ArrayList<BodyPicker.Body>();
        all.add(new BodyPicker.Body("",fallback));
        for(String body:bodies)all.add(new BodyPicker.Body(body,Composer.bodyLabel(body)));
        if(!selected.isBlank()&&!bodies.contains(selected))all.add(new BodyPicker.Body(selected,Composer.bodyLabel(selected)));
        String label=selected.isBlank()?fallback:Composer.bodyLabel(selected);
        var button=new Button(x,0,width,20,Component.literal(label),b->{
            closeDropdown();
            bodyPicker=new BodyPicker(all,selected,v->{bodyPicker=null;change.accept(v);},b.getX(),b.getY(),b.getWidth(),height);
        },n->n.get()) {
            @Override public void renderString(GuiGraphics g,net.minecraft.client.gui.Font font,int color) {
                String text=font.plainSubstrByWidth(label,getWidth()-40)+" ▾";
                int at=getX()+(getWidth()-14-4-font.width(text))/2;
                BodyPicker.icon(g,selected,at,getY()+(getHeight()-14)/2,14);
                g.drawString(font,text,at+18,getY()+(getHeight()-8)/2,color);
            }
        };
        button.active=enabled;
        return place(button,offset);
    }
    /** A dropdown for choosing several bodies, which saves each change as it happens. None chosen reads as Random. */
    protected Button bodiesDropdown(int x,int width,int offset,List<String> selected,List<String> bodies,Consumer<List<String>> change) {
        var all=new ArrayList<BodyPicker.Body>();
        for(String body:bodies)all.add(new BodyPicker.Body(body,Composer.bodyLabel(body)));
        for(String body:selected)if(!bodies.contains(body))all.add(new BodyPicker.Body(body,Composer.bodyLabel(body)));
        // The button follows the open list without rebuilding the form.
        var current=new ArrayList<>(selected);
        var button=new Button(x,0,width,20,Component.empty(),b->{
            closeDropdown();
            bodyPicker=new BodyPicker(all,current,v->{current.clear();current.addAll(v);change.accept(v);},b.getX(),b.getY(),b.getWidth(),height);
        },n->n.get()) {
            @Override public void renderString(GuiGraphics g,net.minecraft.client.gui.Font font,int color) {
                // Up to three portraits, overlapping, then the names when they fit or else a count.
                int icons=Math.min(3,current.size()), iconsWidth=icons==0?0:14+(icons-1)*8+4;
                String names=current.isEmpty()?"Random":String.join(", ",current.stream().map(Composer::bodyLabel).toList());
                String text=(font.width(names)<=getWidth()-24-iconsWidth?names:current.size()+" mobs")+" ▾";
                int at=getX()+(getWidth()-iconsWidth-font.width(text))/2;
                for(int i=icons-1;i>=0;i--)BodyPicker.icon(g,current.get(i),at+i*8,getY()+(getHeight()-14)/2,14);
                g.drawString(font,text,at+iconsWidth,getY()+(getHeight()-8)/2,color);
            }
        };
        return place(button,offset);
    }
    /** A grey label above a control in this row; returns the control's offset. The caller advances rowY past the row. */
    protected int above(int x,int width,String label) {
        label(x,width,rowY,label,paneled()?FAINT:0xA0A0A0);
        return rowY+11;
    }
    protected static final int GAP = 8;
    /** The x of column i of count equal columns across the form. */
    protected int column(int count,int i) { return left+i*(columnWidth(count)+GAP); }
    protected int columnWidth(int count) { return (contentWidth-(count-1)*GAP)/count; }
    /** Labels above count equal columns; returns the controls' offset. Leave the row with next(offset). */
    protected int columns(int count,String... labels) {
        for(int i=0;i<labels.length;i++)above(column(count,i),columnWidth(count),labels[i]);
        return rowY+11;
    }
    /** Moves past a labeled row of 20-high controls. */
    protected void next(int offset) { rowY=offset+28; }
    /** While working, Wants you and When idle as one row. */
    protected void behaviorRow(JsonObject behaviors,java.util.function.BiConsumer<String,JsonObject> set,boolean enabled) {
        String[][] states={{"working","While working"},{"wants_you","Wants you"},{"idle","When idle"}};
        int y=columns(3,states[0][1],states[1][1],states[2][1]);
        for(int i=0;i<3;i++) {
            String state=states[i][0];
            dropdown(column(3,i),columnWidth(3),y,behaviorType(behaviors,state),behaviorOptions(),v->set.accept(state,behavior(v)),enabled);
        }
        next(y);
    }
    protected String behaviorType(JsonObject behaviors,String state) {
        String kind=behaviors.get(state) instanceof JsonObject b?AgentModels.text(b,"type"):"";
        return kind.isBlank()?"stand":kind;
    }
    protected List<Choice> behaviorOptions() {
        return options("stand","Stand","wander","Wander","follow","Follow me","jump","Jump","spin","Spin","look","Look at me");
    }
    protected static JsonObject behavior(String type) {
        var behavior=new JsonObject();
        behavior.addProperty("type",type);if(type.equals("look"))behavior.addProperty("target","player");
        return behavior;
    }
    /** Plain text at a row offset, cut to its width. */
    protected void label(int x,int width,int offset,String value,int color) {
        labels.add(new Text(value,offset,color,false,false,x,width));
    }
    /** − value +, clamped so only valid values can be reached. The value can also be typed. Returns its width. */
    protected int stepper(int x,int offset,int value,int min,int max,int step,java.util.function.IntConsumer set,boolean enabled) {
        var current=new int[]{value};
        var field=new EditBox(font,x+21,0,26,20,Component.literal(Integer.toString(value))){
            // Leaving the field shows the nearest valid value, which is what was stored.
            @Override public void setFocused(boolean focused) {
                super.setFocused(focused);
                if(!focused)setValue(Integer.toString(current[0]));
            }
        };
        var minus=Button.builder(Component.literal("-"),b->field.setValue(Integer.toString(Math.max(min,current[0]-step)))).bounds(x,0,20,20).build();
        var plus=Button.builder(Component.literal("+"),b->field.setValue(Integer.toString(Math.min(max,current[0]+step)))).bounds(x+48,0,20,20).build();
        // Only digits, and never more than the maximum.
        field.setFilter(text->text.isEmpty()||text.matches("\\d+")&&text.length()<=Integer.toString(max).length()&&Integer.parseInt(text)<=max);
        field.setValue(Integer.toString(value));field.setEditable(enabled);
        field.setResponder(text->{
            if(!text.isEmpty())set.accept(current[0]=valid(Integer.parseInt(text),min,max,step));
            minus.active=enabled&&current[0]>min;plus.active=enabled&&current[0]<max;
        });
        minus.active=enabled&&value>min;plus.active=enabled&&value<max;
        place(minus,offset);place(field,offset);place(plus,offset);
        return 68;
    }
    private static int valid(int value,int min,int max,int step) { return Math.clamp(min+Math.round((value-min)/(float)step)*step,min,max); }
    protected List<Choice> options(String... pairs) {
        var result=new ArrayList<Choice>();for(int i=0;i<pairs.length;i+=2)result.add(new Choice(pairs[i],pairs[i+1]));return result;
    }
    protected void rebuildForm() { rebuildWidgets(); }
    /** Scrolls so a row offset (from row()) is in view. */
    protected void reveal(int offset) { scroll=Math.clamp(offset-12,0,maxScroll()); }

    private int scrollX() { return paneled() ? panelX+panelWidth-6 : left+contentWidth+4; }
    /** Shows another tab; a subclass may instead open a tab that is its own screen. */
    protected void selectTab(int index) { tab=index;scroll=0;feedback="";rebuildForm(); }
    private int maxScroll() { return Math.max(0,rowY-(formBottom-formTop)); }
    private void layout() {
        scroll=Math.clamp(scroll,0,maxScroll());
        for(var placed:controls) {
            var widget=placed.widget();widget.setY(formTop+placed.offset()-scroll);
            // Partly visible rows are clipped while drawing; clicks outside the form never reach them.
            widget.visible=widget.getY()+widget.getHeight()>formTop&&widget.getY()<formBottom;
        }
    }
    private void openDropdown(Button button,List<Choice> options,String selected,Consumer<String> change) {
        closeDropdown();anchor=button;choices=List.copyOf(options);choose=change;
        choiceIndex=0;for(int i=0;i<choices.size();i++)if(choices.get(i).id().equals(selected))choiceIndex=i;
        popupWidth=button.getWidth();popupX=button.getX();
        popupRows=Math.max(1,Math.min(7,(height-40)/22));popupRows=Math.min(popupRows,choices.size());
        int h=popupRows*22+4;
        popupY=Math.clamp(button.getY()+22,8,height-h-8);
        choiceOffset=Math.clamp(choiceIndex-popupRows/2,0,choices.size()-popupRows);
        popupWidgets();
    }
    private void popupWidgets() {
        popupButtons.forEach(this::removeWidget);popupButtons.clear();
        for(int i=0;i<popupRows;i++) {
            int index=choiceOffset+i;var option=choices.get(index);
            var button=addWidget(new Button(popupX+2,popupY+2+i*22,popupWidth-4,22,Component.literal(option.label()),b->selectChoice(index),n->n.get()) {
                @Override protected void renderWidget(GuiGraphics g,int x,int y,float delta) {
                    if(index==choiceIndex||option.enabled()&&isHoveredOrFocused())g.fill(getX(),getY(),getX()+getWidth(),getY()+22,0xFF505050);
                    g.drawString(font,font.plainSubstrByWidth(option.label(),getWidth()-12),getX()+6,getY()+7,option.enabled()?0xFFFFFF:0x777777);
                }
            });
            popupButtons.add(button);
        }
    }
    private void selectChoice(int index) {
        if(!choices.get(index).enabled())return;
        String id=choices.get(index).id();var callback=choose;closeDropdown();callback.accept(id);
    }
    private void closeDropdown() {
        popupButtons.forEach(this::removeWidget);popupButtons.clear();anchor=null;choices=List.of();
    }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if(bodyPicker!=null){if(!bodyPicker.mouseClicked(x,y))bodyPicker=null;return true;}
        if(anchor!=null) {
            for(var item:List.copyOf(popupButtons))if(item.mouseClicked(x,y,button))return true;
            closeDropdown();return true;
        }
        int clickedTab=button==0&&paneled()?Panel.tabAt(tabs,panelX,panelY,x,y):-1;
        if(clickedTab>=0) {
            if(clickedTab!=tab){minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK,1));selectTab(clickedTab);}
            return true;
        }
        if(button==0 && maxScroll()>0 && x>=scrollX()-1 && x<=scrollX()+(paneled()?4:9) && y>=formTop && y<=formBottom) {
            draggingScroll=true;scroll=(int)((y-formTop)/(formBottom-formTop)*maxScroll());layout();return true;
        }
        if(y<formTop||y>formBottom)for(var placed:controls)placed.widget().visible=false;
        try{return super.mouseClicked(x,y,button);}finally{layout();}
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
        if(draggingScroll){scroll=(int)((y-formTop)/(formBottom-formTop)*maxScroll());layout();return true;}
        return anchor!=null || bodyPicker!=null || super.mouseDragged(x,y,button,dx,dy);
    }
    @Override public boolean mouseReleased(double x,double y,int button) {
        draggingScroll=false;return super.mouseReleased(x,y,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical) {
        if(bodyPicker!=null){bodyPicker.scrolled(vertical);return true;}
        if(anchor!=null) {
            choiceOffset=Math.clamp(choiceOffset-(int)Math.signum(vertical),0,choices.size()-popupRows);popupWidgets();return true;
        }
        if(y>=formTop&&y<=formBottom){scroll-=(int)(vertical*28);layout();return true;}
        return super.mouseScrolled(x,y,horizontal,vertical);
    }
    /** True while the form takes every key itself, such as while a popup is open or a key bind waits for its key. */
    public boolean capturesKeys() { return anchor!=null || bodyPicker!=null; }
    @Override public boolean keyPressed(int key,int scan,int modifiers) {
        if(bodyPicker!=null){if(!bodyPicker.keyPressed(key))bodyPicker=null;return true;}
        if(anchor!=null) {
            if(key==GLFW.GLFW_KEY_ESCAPE){closeDropdown();return true;}
            if(key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER){selectChoice(choiceIndex);return true;}
            if(key==GLFW.GLFW_KEY_UP||key==GLFW.GLFW_KEY_DOWN) {
                choiceIndex=Math.clamp(choiceIndex+(key==GLFW.GLFW_KEY_UP?-1:1),0,choices.size()-1);
                if(choiceIndex<choiceOffset)choiceOffset=choiceIndex;
                if(choiceIndex>=choiceOffset+popupRows)choiceOffset=choiceIndex-popupRows+1;
                popupWidgets();
            }
            return true;
        }
        if(paneled()&&minecraft.options.keyInventory.matches(key,scan)
            &&!(getFocused() instanceof EditBox||getFocused() instanceof net.minecraft.client.gui.components.MultiLineEditBox)){onClose();return true;}
        if(key==GLFW.GLFW_KEY_PAGE_DOWN||key==GLFW.GLFW_KEY_PAGE_UP){scroll+=(key==GLFW.GLFW_KEY_PAGE_DOWN?1:-1)*(formBottom-formTop);layout();return true;}
        return super.keyPressed(key,scan,modifiers);
    }
    @Override public boolean charTyped(char character,int modifiers) {
        if(bodyPicker!=null){bodyPicker.charTyped(character);return true;}
        return anchor!=null || super.charTyped(character,modifiers);
    }
    @Override public void renderBackground(GuiGraphics g,int x,int y,float delta) {
        // Block panels dim the world like vanilla containers, without the menu blur.
        if (paneled()) renderTransparentBackground(g);
        else if (!docked()) super.renderBackground(g,x,y,delta);
        if (!paneled()) return;
        Panel.frame(g,tabs,tab,panelX,panelY,panelWidth,panelHeight);
        g.drawString(font,tabs.size()>1?tabs.get(tab).title():heading(),panelX+8,panelY+7,INK,false);
    }
    @Override public void render(GuiGraphics g,int x,int y,float delta) {
        if (!docked()) { renderForm(g,x,y,delta); return; }
        // Widget tooltips normally go to Minecraft's current screen; keep them in this pane's coordinates.
        var tooltips=new java.util.LinkedHashMap<AbstractWidget,Tooltip>();
        Tooltip hovered=null;
        for(var child:children()) {
            if(!(child instanceof AbstractWidget widget)||widget.getTooltip()==null)continue;
            tooltips.put(widget,widget.getTooltip());
            // Bounds, not isMouseOver, so disabled controls still explain themselves.
            if(anchor==null&&bodyPicker==null&&widget.visible&&x>=widget.getX()&&x<widget.getRight()&&y>=widget.getY()&&y<widget.getBottom()&&y>=formTop&&y<formBottom)hovered=widget.getTooltip();
            widget.setTooltip(null);
        }
        try { renderForm(g,x,y,delta); }
        finally { tooltips.forEach(AbstractWidget::setTooltip); }
        if(hovered!=null)setTooltipForNextRenderPass(hovered.toCharSequence(minecraft),
            (screenWidth,screenHeight,tx,ty,tooltipWidth,tooltipHeight)->new org.joml.Vector2i(
                Math.max(4,Math.min(tx+10,width-tooltipWidth-4)),Math.max(4,Math.min(ty+10,height-tooltipHeight-4))),true);
    }
    private void renderForm(GuiGraphics g,int x,int y,float delta) {
        layout();
        super.render(g,x,y,delta);
        boolean paneled=paneled();
        if (!docked() && !paneled) g.drawCenteredString(font,title,width/2,12,0xFFFFFF);
        if (header) g.drawString(font,heading(),left,12,0xFFFFFF);
        g.flush();
        g.enableScissor(left-2,formTop,left+contentWidth+2,formBottom);
        for(var label:labels) {
            int yy=formTop+label.offset()-scroll;
            if(yy+9<=formTop||yy>=formBottom)continue;
            int lx=label.x()<0?left:label.x(),lw=label.x()>=0?label.width():label.fullWidth()?contentWidth:labelWidth();
            g.drawString(font,font.plainSubstrByWidth(label.value(),lw),lx,yy,label.color(),!paneled);
            // A faint rule after each section heading.
            if(label.rule())g.fill(left+font.width(label.value())+8,yy+4,left+contentWidth,yy+5,paneled?0xFF8B8B8B:0x30FFFFFF);
        }
        for(var light:lights) {
            int yy=formTop+light.offset()-scroll;
            g.fill(left+2,yy+1,left+8,yy+7,0xFF000000|(light.color()>>2&0x3F3F3F));
            g.fill(left+1,yy,left+7,yy+6,0xFF000000|light.color());
        }
        for(var placed:controls)if(placed.widget().visible)placed.widget().render(g,x,y,delta);
        g.flush();
        g.disableScissor();
        // Tabs should fit their panel; a thin bar appears only when a larger GUI scale squeezes it.
        if(paneled&&maxScroll()>0){int h=formBottom-formTop,thumb=Math.max(16,h*h/(h+maxScroll()));int yy=formTop+(h-thumb)*scroll/maxScroll();
            g.fill(scrollX(),formTop,scrollX()+2,formBottom,0xFF8B8B8B);g.fill(scrollX(),yy,scrollX()+2,yy+thumb,0xFF373737);}
        else if(maxScroll()>0){int h=formBottom-formTop,thumb=Math.max(16,h*h/(h+maxScroll()));int yy=formTop+(h-thumb)*scroll/maxScroll();
            g.fill(left+contentWidth+7,formTop,left+contentWidth+9,formBottom,0xFF333333);g.fill(left+contentWidth+6,yy,left+contentWidth+10,yy+thumb,0xFFAAAAAA);}
        int feedbackY=docked()?(header?height-37:height-11):height-43,feedbackWidth=contentWidth;
        if(paneled) {
            // Saving and errors wrap onto the panel's last two lines, which tabs leave free.
            var lines=font.split(Component.literal(feedback),contentWidth);
            for(int i=0;i<Math.min(2,lines.size());i++)g.drawString(font,lines.get(i),left,panelY+panelHeight-28+i*10+(lines.size()==1?10:0),0xA02020,false);
            feedbackWidth=Integer.MAX_VALUE;
        }
        else g.drawString(font,font.plainSubstrByWidth(feedback,contentWidth),left,feedbackY,0xD8CFAF);
        if(paneled&&tabs.size()>1&&anchor==null){int hovered=Panel.tabAt(tabs,panelX,panelY,x,y);if(hovered>=0)g.renderTooltip(font,Component.literal(tabs.get(hovered).title()),x,y);}
        if(font.width(feedback)>feedbackWidth&&y>=feedbackY-3&&y<feedbackY+(paneled?10:14))g.renderTooltip(font,font.split(Component.literal(feedback),contentWidth),x,y);
        if(anchor!=null) {
            g.pose().pushPose();g.pose().translate(0,0,300);
            g.fill(popupX-1,popupY-1,popupX+popupWidth+1,popupY+popupRows*22+5,0xFFAAAAAA);
            g.fill(popupX,popupY,popupX+popupWidth,popupY+popupRows*22+4,0xFF252525);
            for(var button:popupButtons)button.render(g,x,y,delta);
            if(choices.size()>popupRows)g.fill(popupX+popupWidth-3,popupY+2+choiceOffset*popupRows*22/choices.size(),popupX+popupWidth-1,popupY+2+(choiceOffset+popupRows)*popupRows*22/choices.size(),0xFFB0B0B0);
            g.pose().popPose();
            for(int i=0;i<popupButtons.size();i++) {
                var option=choices.get(choiceOffset+i);
                if(!option.enabled()&&!option.reason().isEmpty()&&popupButtons.get(i).isMouseOver(x,y))g.renderTooltip(font,Component.literal(option.reason()),x,y);
            }
        }
        if(bodyPicker!=null)bodyPicker.render(g,x,y);
    }
    @Override public boolean isPauseScreen() { return false; }
}
