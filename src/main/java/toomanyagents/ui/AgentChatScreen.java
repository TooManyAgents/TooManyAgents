package toomanyagents.ui;

import static toomanyagents.ui.AgentModels.number;
import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
//? if <26.1
//import net.minecraft.client.gui.components.Tooltip;
//? if >=1.21.9 {
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
//?}
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import toomanyagents.BodySettings;

/** Chat stays live while the integrated server and agent work. */
public final class AgentChatScreen extends PlainInputScreen {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    // Tool input and output as the agent wrote them: = < > & and ' stay as they are.
    private static final com.google.gson.Gson PRETTY = new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final AgentUiAccess access;
    private String agentId;
    private JsonObject creationSettings;
    private DraftChoices choices;
    private boolean choosingFolder;
    // The draft as it was as the other kind, a world agent or a project agent, to go back to.
    private JsonObject otherKind;
    private Composer.Control projectControl;
    // A draft that came with the workspace shows only its choices until one is picked: no composer, and no body in the world.
    private boolean offered;
    private String creationProjectName="Choose project";
    /** BB's machines for the draft's project, from project.creationOptions. */
    private JsonArray creationMachines = new JsonArray();
    private String environmentProject, stationMachine = "";
    private long environmentRetryAt;
    private Consumer<String> created;
    // How a draft creates its agent, which a placed ghost's composer does through the ghost.
    private Function<JsonObject, CompletableFuture<String>> spawn;
    // Every mob an agent can be here, as the catalog names them.
    private final List<String> allMobs = new ArrayList<>();
    private int catalogVersion;
    private String permissionOverride;
    private boolean executionEdited;
    /** A station draft reports pins its model can't honor once, on its first catalog. */
    private boolean stationPinsChecked;
    private Screen dockParent;
    private Runnable closePanel;
    private Runnable openInventory;
    private Consumer<String> openSettings;
    private final AgentModels models = new AgentModels();
    private final SupportCard supportCard = new SupportCard();
    // Where the support card's row begins, between the transcript and the queue.
    private int supportTop;
    private JsonObject state = new JsonObject();
    private String draft = "", transcriptKey = "";
    /** The line above the composer, whether it reports a failure, and when a passing note clears itself (0: it stays). */
    private String feedback = "";
    private boolean feedbackError;
    private long feedbackUntil;
    // The mob the feedback says there's no room for, while it does.
    private String noRoomFor;
    // Shown above the composer while nothing newer is: why there are no models, and why the conversation didn't load.
    private String modelsError = "", historyError = "";
    // Failures the player isn't shown, logged once each time they start.
    private boolean modelsFailed, earlierFailed;
    private boolean loadingModels, sending, stopping, undoing, archiving, bodyChecked;
    /**
     * A message on its way to BB. It leaves the composer the moment it is sent and shows in the transcript as it will
     * once BB has it, so nothing waits on creating the agent or on BB. One that can't go returns to the composer.
     * row is null for a message a working agent takes later, which shows in the queue instead. after is the player's
     * latest message in the conversation when this one was sent, or null for a session's first, whose own messages can load meanwhile.
     */
    private record Leaving(String text, JsonArray mentions, JsonObject row, String after, boolean delivered) {}
    private Leaving leaving;
    private long undoArmedAt, archiveArmedAt;
    private long nextModelRequest;
    // The provider whose models are loaded.
    private String catalogProvider = "";
    // The provider a draft's mob was drawn for, until the player picks one themselves.
    private String autoMobProvider;
    /** BB's own choice for Enter while a turn runs: steer it, or queue after it. */
    private boolean steerOnEnter;
    private int left, contentWidth, transcriptTop, transcriptBottom, scroll, maxScroll;
    private int restoredScroll = -1;
    private boolean restoredAtBottom;
    private final List<Line> lines = new ArrayList<>();
    private ChatInput composer;
    private ComposerMentions mentions;
    /** Who the agent is and how it works, around the message: the same keyboard composer as spawning. */
    private Composer controls;
    private Composer.Behaviors behaviors;
    private int savingIdentity;
    private static final String[] CONTEXT_RING = {"..####..", ".#....#.", "#......#", "#......#", "#......#", "#......#", ".#....#.", "..####.."};
    private static final int WHITE = 0xFFFFFFFF, MUTED = 0xFF9A9A9A;

    private record Line(FormattedCharSequence text, int color, long replyVersion, int inset, String copyText, ChatMarkdown.Row rich) {
        Line(FormattedCharSequence text,int color,long replyVersion,int inset,String copyText) {this(text,color,replyVersion,inset,copyText,null);}
        Line(FormattedCharSequence text,int color,long replyVersion,int inset) {this(text,color,replyVersion,inset,null);}
        Line(FormattedCharSequence text,int color,long replyVersion) {this(text,color,replyVersion,0);}
    }
    private record RichPanel(ChatMarkdown.Panel panel, int lineOffset, int inset) {}
    private final List<RichPanel> richPanels = new ArrayList<>();
    private record RichMedia(ChatMarkdown.Media media,int lineOffset,int inset) {}
    private final List<RichMedia> richMedia = new ArrayList<>();
    // The last rebuild's Markdown, reused for text laid out the same way, so unchanged messages aren't parsed again.
    private record LayoutKey(net.minecraft.client.gui.Font font, int pixels, String text, int width, int maxImageHeight, int imageVersion) {}
    private java.util.Map<LayoutKey, ChatMarkdown.Layout> lastLayouts = new java.util.HashMap<>(), layouts = new java.util.HashMap<>();
    private final ChatImages chatImages = new ChatImages(this::loadChatAsset, this::textPixels);
    private VisualCards visualCards;
    private RichMedia pressedMedia;
    private String pressedLink;
    // A development fixture shown instead of a BB conversation; its images and pages are files in this folder.
    private java.nio.file.Path preview;
    private JsonObject previewFixture;
    private boolean previewExpanded;
    /** Loads a chat image or diagram; diagrams render for this many screen pixels per chat unit. */
    public interface AssetLoader { CompletableFuture<JsonObject> load(String kind,String source,int pixels); }

    private CompletableFuture<JsonObject> loadChatAsset(String kind,String source,int pixels) {
        // Draft attachments are this screen's own temporary copies, not yet known to BB.
        if(kind.equals("draft"))return images().contains(source) ? CompletableFuture.supplyAsync(()->{
            try {
                var result=new JsonObject();
                result.addProperty("base64",java.util.Base64.getEncoder().encodeToString(java.nio.file.Files.readAllBytes(java.nio.file.Path.of(source))));
                return result;
            } catch(java.io.IOException failure) {throw new java.util.concurrent.CompletionException(failure);}
        }) : CompletableFuture.failedFuture(new IllegalArgumentException("Not a draft attachment"));
        return preview!=null ? previewAsset(kind,source,pixels) : access.chatAsset(agentId,kind,source,pixels);
    }

    /** Diagrams render through the plugin as usual. Any other source is the fixture file with its name, wherever it points. */
    private CompletableFuture<JsonObject> previewAsset(String kind,String source,int pixels) {
        if(kind.equals("mermaid"))return access.diagram(source,pixels);
        var folder=preview;
        return CompletableFuture.supplyAsync(()->{
            String name=source.replaceFirst("[?#].*$","").replaceFirst("^.*[/\\\\:]","");
            var path=folder.resolve(name);
            var result=new JsonObject();
            try {
                if(name.isBlank() || !java.nio.file.Files.isRegularFile(path))throw new java.io.FileNotFoundException(source+" isn't in the fixture.");
                if(kind.equals("page"))result.addProperty("path",path.toString());
                else result.addProperty("base64",java.util.Base64.getEncoder().encodeToString(java.nio.file.Files.readAllBytes(path)));
            } catch(java.io.IOException failure) {throw new java.util.concurrent.CompletionException(failure);}
            return result;
        });
    }

    /** Development only: shows BB's state and timeline as the plugin would send them, without BB. Expanded opens every row. */
    public void preview(JsonObject fixture, java.nio.file.Path folder, boolean expanded) {
        if (!Boolean.getBoolean("too_many_agents.devWorld")) throw new IllegalStateException("Development only");
        preview = folder;
        previewFixture = fixture;
        previewExpanded = expanded;
        if (queue != null) { queue.close(); queue = null; }
        state = AgentModels.object(fixture, "state").deepCopy();
        transcript = AgentModels.object(fixture, "transcript").deepCopy();
        var execution = AgentModels.execution(state);
        models.model = AgentModels.text(execution, "model");
        models.effort = AgentModels.text(execution, "reasoningLevel");
        models.serviceTier = AgentModels.text(execution, "serviceTier");
        expansion.clear();
        AgentRequest.forget();
        expandedGroup = "";
        if (expanded) for (var row : AgentModels.array(transcript, "rows"))
            if (ChatTimeline.kind(row.getAsJsonObject()).equals("turn")) expandedGroup = AgentModels.text(row.getAsJsonObject(), "id");
        chatImages.close();
        loadedSequence++;
        transcriptKey = "";
        rebuildTranscript();
    }

    private int lineWidthAt(Line line, int character) {
        return line.rich() == null ? ChatMarkdown.prefixWidth(font, line.text(), character)
            : line.rich().widthAt(font, character);
    }

    private int lineX(Line line) {
        return left + 8 + line.inset() - (line.rich() != null && line.rich().panel() != null ? line.rich().panel().scroll : 0);
    }
    private record Disclosure(AbstractWidget button, int line) {}
    private record MessageBubble(int firstLine, int endLine, int inset, int width) {}
    private final List<MessageBubble> messageBubbles = new ArrayList<>();
    private final List<Disclosure> disclosures = new ArrayList<>();
    private JsonObject transcript = new JsonObject();
    private String transcriptTag = "", transcriptThread = "";
    private int fullTranscriptReads, deltaTranscriptReads, unchangedTranscriptReads, transcriptResets;
    // A world agent's inventory, read every second while its details show it.
    private ChatDetails.Carried carried;
    private boolean carriedLoading;
    private long nextCarriedRead;
    private final ChatDetails details = new ChatDetails(() -> controls, () -> state, () -> transcript,
        () -> draft() ? creationProjectName : AgentModels.text(state, "projectName"),
        () -> draft() ? projectColor(AgentModels.text(creationSettings, "projectId")) : AgentModels.text(state, "projectColor"),
        this::draft, () -> dockParent instanceof AgentWorkspaceScreen, this::relayout,
        () -> hasMinecraftInventory() ? carried : null,
        () -> inReach() ? "" : "Get closer to trade with " + nameOr("the agent") + ".",
        () -> { if (openInventory != null) openInventory.run(); }, this::toggleKeepGoing);
    private JsonObject catalog = new JsonObject(), turnDetails = new JsonObject();
    /** Rows older than the live page, oldest first, and the cursor before them; a null cursor means the live page's. */
    private JsonArray earlier = new JsonArray();
    private JsonObject earlierCursor;
    private boolean hasRunningGroup, loadingEarlier;
    private long markedReply, nextEarlierRequest;
    private int keepFromBottom = -1;
    private String expandedGroup = "";
    /** The turn whose details are being fetched, if any. */
    private String detailsLoading = "";
    /** Rows the reader opened or closed, overriding whether BB's rules would open them. */
    private final java.util.Map<String, Boolean> expansion = new java.util.HashMap<>();
    /** A system error that ends the chat opens once and stays open as later rows arrive. */
    private final Set<String> openedErrors = new java.util.HashSet<>();
    private final java.util.Map<String, Integer> outputOffsets = new java.util.HashMap<>();
    /** Running rows whose verb shimmers, drawn ahead of the rest of their line. */
    private record ShimmerLine(String verb, FormattedCharSequence rest) {}
    private final java.util.Map<Integer, ShimmerLine> shimmerLines = new java.util.HashMap<>();
    private static final int TIMELINE = 0x9A9A9A, TIMELINE_PAST = 0x6C6C6C, TIMELINE_HOVER = 0xD2D2D2, DETAIL = 0x8E8E8E, INDENT = 10;
    private final List<Button> attachmentControls = new ArrayList<>();
    private ChatQueue queue;
    private int queueHeight, requestsHeight;
    private ChatRequests requests;
    // What to click in the row for talking, where it was last drawn.
    private final List<VoiceSlots.Button> talkButtons = new ArrayList<>();
    private Composer.Control voice;
    // The row asks whether to talk with this agent, and in which voice.
    private boolean asking;
    private String callLaidOut = "";
    private List<String> draftImages = new ArrayList<>();
    private boolean importingImages;
    private long loadedSequence = -1, nextTranscriptPoll, busyAt;
    private boolean transcriptLoading, preserveScroll;
    private static final int LINE_HEIGHT = 12;
    private record TextPosition(int line,int character) {}
    private TextPosition selectionAnchor, selectionEnd;
    private boolean selectingText;
    private long lastTextClick;
    private double lastTextClickX,lastTextClickY;
    private int textClickCount,selectionMode;
    private TextPosition selectionUnitStart,selectionUnitEnd;
    /** Where a finished selection offers Reply: the x the pointer let go at, or -1. */
    private int replyX=-1;

    /** Set when this chat is a side chat: BB's fork of its agent's conversation, over the details column of the chat it came from. */
    private Side side;
    private record Side(SideChatAccess access, String anchor, AgentChatScreen host, Runnable close) {}
    private int spanX0, spanX1;
    private boolean anchorOpen;
    /** The side chat open over this chat's details column. */
    private AgentChatScreen sideChat;
    private boolean sidePressed, openingSide;
    // Whether typed keys go to the open side chat rather than this chat's own composer.
    private boolean sideFocused;
    /** Where each message's lines are, with the point in the conversation a side chat replying to it forks from. */
    private record MessageSpan(int first, int end, long sourceSeqEnd) {}
    private final List<MessageSpan> messageSpans = new ArrayList<>();

    /**
     * A message's icons, shown on the line under it while it is hovered: on the left under the agent's text, on the
     * right under the player's bubble, whose right edge is at. Side chat replies can also go to the main thread.
     */
    private record MessageActions(int first, int line, int at, boolean right, String text, boolean toMain) {}
    private record ActionIcon(String[] pattern, String label, Runnable action) {}
    private record ActionHit(int x0, int y0, int x1, int y1, Runnable action) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }
    private final List<MessageActions> messageActions = new ArrayList<>();
    private final List<ActionHit> actionHits = new ArrayList<>();
    private static final String[] COPY = {"..#####", "..#...#", "#####.#", "#...#.#", "#...###", "#...#..", "#####.."};
    private static final String[] COPIED = {".......", "......#", ".....#.", "#...#..", ".#.#...", "..#....", "......."};
    private static final String[] SIDE_CHAT = {".....##", "...####", "##.#...", "####...", "##.#...", "...####", ".....##"};
    private static final String[] TO_MAIN = {".......", "..#....", ".#.....", "#######", ".#.....", "..#....", "......."};
    private int copiedLine = -1;
    private long copiedUntil, actionHoverSince;
    private String actionHover = "";

    private TextPosition[] selectionUnit(TextPosition position,int mode) {
        int first=position.line(),last=position.line();
        while(first>0 && continuesParagraph(first-1))first--;
        while(last+1<lines.size() && continuesParagraph(last))last++;
        if(mode==3)return new TextPosition[]{new TextPosition(first,0),new TextPosition(last,lineText(lines.get(last)).length())};
        var paragraph=new StringBuilder();
        int clicked=0;
        for(int i=first;i<=last;i++) {
            if(i==position.line())clicked=paragraph.length()+position.character();
            String copy=lines.get(i).copyText();
            paragraph.append(copy==null?lineText(lines.get(i)):copy);
        }
        String text=paragraph.toString();
        if(text.isEmpty())return new TextPosition[]{position,position};
        clicked=Math.min(clicked,text.length()-1);
        var words=java.text.BreakIterator.getWordInstance(java.util.Locale.ROOT);
        words.setText(text);
        int start=words.preceding(clicked+1),end=words.following(clicked);
        return new TextPosition[]{paragraphPosition(first,last,Math.max(0,start)),paragraphPosition(first,last,end<0?text.length():end)};
    }

    private boolean continuesParagraph(int index) {
        String copy=lines.get(index).copyText();
        return copy!=null && !copy.endsWith("\n");
    }

    private TextPosition paragraphPosition(int first,int last,int offset) {
        for(int i=first;i<=last;i++) {
            String visible=lineText(lines.get(i)),copy=lines.get(i).copyText();
            int length=copy==null?visible.length():copy.length();
            if(offset<=visible.length() || i==last)return new TextPosition(i,Math.min(offset,visible.length()));
            offset-=length;
            if(offset<0)return new TextPosition(i,visible.length());
        }
        return new TextPosition(last,lineText(lines.get(last)).length());
    }

    private static String lineText(Line line) {
        var text=new StringBuilder();
        line.text().accept((index,style,codePoint)->{text.appendCodePoint(codePoint);return true;});
        return text.toString();
    }

    private TextPosition textPosition(double mouseX,double mouseY) {
        int index=Math.clamp((int)Math.floor((mouseY-transcriptTop-6+scroll)/LINE_HEIGHT),0,lines.size()-1);
        var line=lines.get(index);
        String text=lineText(line);
        double target=mouseX-lineX(line);
        int offset=0;
        while(offset<text.length()) {
            int next=offset+Character.charCount(text.codePointAt(offset));
            if(target<(lineWidthAt(line,offset)+lineWidthAt(line,next))/2.0)break;
            offset=next;
        }
        return new TextPosition(index,offset);
    }

    private boolean hasSelection() {return selectionAnchor!=null && selectionEnd!=null && !selectionAnchor.equals(selectionEnd);}
    private TextPosition selectionStart() {
        return selectionAnchor.line()<selectionEnd.line() || selectionAnchor.line()==selectionEnd.line() && selectionAnchor.character()<=selectionEnd.character()?selectionAnchor:selectionEnd;
    }
    private TextPosition selectionFinish() {return selectionStart()==selectionAnchor?selectionEnd:selectionAnchor;}
    private void clearSelection() {selectionAnchor=null;selectionEnd=null;selectingText=false;textClickCount=0;selectionUnitStart=null;selectionUnitEnd=null;replyX=-1;}

    private String selectedText() {
        if(!hasSelection())return "";
        var start=selectionStart();var end=selectionFinish();
        var text=new StringBuilder();
        for(int i=start.line();i<=end.line();i++) {
            var line=lines.get(i);
            String visible=lineText(line);
            int from=i==start.line()?Math.min(start.character(),visible.length()):0;
            if(i==end.line())text.append(visible.substring(from,Math.min(end.character(),visible.length())));
            else {
                String copy=line.copyText()==null?visible+"\n":line.copyText();
                text.append(copy.substring(Math.min(from,copy.length())));
            }
        }
        return ChatFont.written(text.toString());
    }

    /** A side chat can start from a chat with a conversation, but not from a world agent's or another side chat. */
    private boolean sideChats() { return side == null && preview == null && !draft() && !worldAgent() && !AgentModels.text(state, "threadId").isBlank(); }

    /**
     * The selection's buttons, just above it and centered where it ended, or null: Reply, then Side chat. Each is
     * x0, y0, x1, y1; the Side chat bounds are empty where it doesn't apply.
     */
    private int[][] replyButtons() {
        if(replyX<0 || selectingText || !hasSelection())return null;
        int reply=font.width("Reply")+8,sideWidth=sideChats()?font.width("Side chat")+8:0,h=font.lineHeight+4;
        int w=reply+(sideWidth>0?sideWidth-1:0);
        int x=Math.max(left+4,Math.min(replyX-w/2,left+contentWidth-8-w));
        int y=Math.max(transcriptTop+4,transcriptTop+6+selectionStart().line()*LINE_HEIGHT-scroll-h-2);
        if(y+h>transcriptBottom-4)return null;
        return new int[][]{{x,y,x+reply,y+h},sideWidth>0?new int[]{x+reply-1,y,x+w,y+h}:new int[4]};
    }

    private void renderReply(GuiGraphicsExtractor graphics,int mouseX,int mouseY) {
        var buttons=replyButtons();
        if(buttons==null)return;
        String[] labels={"Reply","Side chat"};
        // Above the transcript's text, which is drawn later than these fills would be.
        graphics.pose().pushMatrix();
        Draw.lift(graphics, 200);
        for(int i=0;i<2;i++) {
            var b=buttons[i];
            if(b[2]==b[0])continue;
            boolean hover=Composer.within(mouseX,mouseY,b[0],b[1],b[2],b[3]);
            graphics.fill(b[0],b[1],b[2],b[3],0xFF111111);
            graphics.outline(b[0],b[1],b[2]-b[0],b[3]-b[1],hover?0x80FFFFFF:Composer.EDGE);
            graphics.text(font,labels[i],b[0]+4,b[1]+3,hover?0xFFFFFFFF:0xFFE0E0E0,false);
        }
        graphics.pose().popMatrix();
    }

    /** Quotes the selection in the composer, leaving the caret on the line below. */
    private void reply() {
        String quote=selectedText().strip().lines().map(line->"> "+line).collect(java.util.stream.Collectors.joining("\n"));
        clearSelection();
        String text=composer.getValue();
        composer.replace(text.length(),text.length(),(text.isEmpty() || text.endsWith("\n")?"":"\n")+quote+"\n");
    }

    /** Replies to the selection in a side chat, forked at the message it starts in. */
    private void sideChatFromSelection() {
        long seq=sourceSeqEnd(selectionStart().line());
        String anchor=selectedText().strip();
        clearSelection();
        openSideChat(anchor,seq);
    }

    /** Where a side chat from the message at this line forks, or -1 for the latest turn. */
    private long sourceSeqEnd(int line) {
        long seq=-1;
        for(var span:messageSpans)if(line>=span.first() && line<span.end())seq=span.sourceSeqEnd();
        return seq;
    }

    /**
     * Starts a side chat as BB does, forked at sourceSeqEnd or at the latest turn for -1, and shows it over the details
     * column. It replaces any side chat already open; BB archives a fork nobody wrote in.
     */
    private void openSideChat(String anchor,long sourceSeqEnd) {
        if(openingSide || !sideChats())return;
        openingSide=true;
        access.createSideChat(agentId,anchor,sourceSeqEnd).whenComplete((created,failure)->executeUi(()->{
            openingSide=false;
            if(failure!=null){fail(Errors.couldNot("start a side chat",failure));return;}
            if(sideChat!=null)sideChat.removed();
            var fork=new SideChatAccess(access,agentId,AgentModels.text(created,"threadId"));
            sideChat=new AgentChatScreen(fork,agentId,anchor,this,this::closeSideChat);
            sideChat.init(/*? if <1.21.11 {*//*minecraft,*//*?}*/width,height);
            details.cover(this::renderSide);
            details.reveal();
            sideFocused=true;
        }));
    }

    private void closeSideChat() {
        if(sideChat!=null)sideChat.removed();
        sideChat=null;
        sidePressed=sideFocused=false;
        details.cover(null);
    }

    private boolean sideOpen() { return sideChat!=null && details.showsCover(); }

    /** Whether typed keys go to the side chat: it shows, and has the keyboard. */
    private boolean sideTyping() { return sideOpen() && sideFocused; }

    /**
     * Whether typed keys reach this chat's composer: the host gives this chat the keyboard, and neither its side chat nor
     * a request's or queued message's own field has it.
     */
    private boolean composerFocused() {
        boolean here = side == null ? keyboard.getAsBoolean() && !sideTyping() : side.host().keyboard.getAsBoolean() && side.host().sideTyping();
        return here && !queue().focused() && !requests().focused();
    }

    private void renderSide(GuiGraphicsExtractor graphics,int x0,int x1,int top,int bottom,int mouseX,int mouseY) {
        sideChat.span(x0,x1,top);
        sideChat.renderChat(graphics,mouseX,mouseY,0);
    }

    /** A side chat's place in its host's coordinates; its header sits on the row at top. */
    private int headerTop;
    private void span(int x0,int x1,int top) {
        if(x0==spanX0 && x1==spanX1 && top==headerTop)return;
        spanX0=x0;spanX1=x1;headerTop=top;
        // The message box wraps at the width it is made with, so it is made again at the new one.
        init(/*? if <1.21.11 {*//*minecraft,*//*?}*/width,height);
    }

    /** A side chat's ×, at the right of its header. */
    private int[] closeButton() {
        return new int[]{spanX1-18,headerTop-3,spanX1-4,headerTop+13};
    }

    private void drawSelection(GuiGraphicsExtractor graphics,int index,int y) {
        if(!hasSelection())return;
        var start=selectionStart();var end=selectionFinish();
        if(index<start.line() || index>end.line())return;
        var line=lines.get(index);String text=lineText(line);
        int from=index==start.line()?Math.min(start.character(),text.length()):0;
        int to=index==end.line()?Math.min(end.character(),text.length()):text.length();
        int x=lineX(line);
        graphics.fill(x+lineWidthAt(line,from),y-1,x+lineWidthAt(line,to),y+font.lineHeight+1,0xB05A7EAA);
    }

    public AgentChatScreen(AgentUiAccess access, String agentId) {
        super(Component.literal("Agent chat"));
        this.access = access;
        this.agentId = agentId;
        state = access.snapshot(agentId);
        readExecution();
    }

    private AgentChatScreen(SideChatAccess access, String agentId, String anchor, AgentChatScreen host, Runnable close) {
        this(access, agentId);
        side = new Side(access, anchor, host, close);
    }

    public AgentChatScreen(AgentUiAccess access, JsonObject creationSettings, Consumer<String> created) {
        this(access, creationSettings, access::spawn, created);
    }

    public AgentChatScreen(AgentUiAccess access, JsonObject creationSettings, Function<JsonObject, CompletableFuture<String>> spawn,
                           Consumer<String> created) {
        super(Component.literal("New agent"));
        this.access = access;
        this.agentId = "";
        this.creationSettings = creationSettings.deepCopy();
        offered = this.creationSettings.remove("offered") != null;
        SpawnGhost.newAgentId(this.creationSettings);
        this.spawn = spawn;
        this.created = created;
        choices = new DraftChoices(access, this);
        stationMachine = AgentModels.text(this.creationSettings, "machine");
        readCreationProject();
        if (AgentModels.text(this.creationSettings, "name").isBlank()) {
            var taken = new java.util.HashSet<String>();
            for (var agent : access.worldAgents()) taken.add(AgentModels.text(agent.getAsJsonObject(), "name"));
            this.creationSettings.addProperty("name", toomanyagents.TooManyAgentsClientSettings.get().newName(taken));
        }
        if (AgentModels.text(this.creationSettings, "mob").isBlank()) {
            autoMobProvider = AgentModels.text(this.creationSettings, "providerId");
            this.creationSettings.addProperty("mob", toomanyagents.TooManyAgentsClientSettings.get().fallbackMob(autoMobProvider));
        }
        if (AgentModels.text(this.creationSettings, "projectId").isBlank()) this.creationSettings.addProperty("projectId", "");
        if (!this.creationSettings.has("worktree")) this.creationSettings.addProperty("worktree", false);
        if (!this.creationSettings.has("stationId")) toomanyagents.TooManyAgentsClientSettings.get().addSpawnDefaults(this.creationSettings);
        state = this.creationSettings;
        readExecution();
    }

    /** The session a draft continues; empty for any other. */
    private JsonObject session() { return draft() ? AgentModels.object(creationSettings, "session") : new JsonObject(); }
    private List<String> extraFolders() { return AgentModels.array(session(), "extra").asList().stream().map(path -> path.getAsString()).toList(); }
    boolean continues() { return !session().isEmpty(); }
    String projectId() { return AgentModels.text(creationSettings, "projectId"); }
    /** The folder a draft makes a project of once its agent spawns, and what that will be called; empty when it has a project. */
    private JsonObject newProject() { return draft() ? AgentModels.object(creationSettings, "newProject") : new JsonObject(); }
    Composer composer() { return controls; }
    Composer.Control projectControl() { return projectControl; }

    /** The draft as it was as the other kind of agent; empty when it never was. */
    JsonObject otherKind() { return otherKind == null ? new JsonObject() : otherKind; }

    /** The project a draft with these settings makes, as the player sees it; blank when it has one. */
    static String newProjectLabel(JsonObject settings) {
        var made = AgentModels.object(settings, "newProject");
        return made.isEmpty() ? "" : AgentModels.text(made, "name") + " (new project)";
    }
    /** Whether the folder a draft's agent works in is settled: a session's own, or the one that becomes its project. */
    private boolean folderSettled() { return continues() || !newProject().isEmpty(); }

    /** Where a new agent with these settings goes: a session it continues, a folder that becomes its project, or a project. */
    static String destination(JsonObject settings) {
        var session = AgentModels.object(settings, "session");
        if (!session.isEmpty()) return "session " + AgentModels.text(session, "providerId") + " " + AgentModels.text(session, "id");
        var made = AgentModels.object(settings, "newProject");
        return made.isEmpty() ? AgentModels.text(settings, "projectId") : "folder " + AgentModels.text(made, "folder");
    }

    /** The model, reasoning and speed a new chat starts with: the draft's, or the agent's saved settings. */
    private void readExecution() {
        var source = draft() ? state : AgentModels.settings(state);
        models.model = AgentModels.text(source, "model");
        models.effort = AgentModels.text(source, "reasoningLevel");
        String tier = AgentModels.text(source, "serviceTier");
        models.serviceTier = tier.isBlank() ? "default" : tier;
    }

    private void readCreationProject(){
        creationProjectName=newProject().isEmpty() ? "Choose project" : newProjectLabel(creationSettings);
        String projectId=AgentModels.text(creationSettings,"projectId");
        for(var item:AgentModels.array(access.projects(),"projects")){
            var project=item.getAsJsonObject();
            if(AgentModels.text(project,"id").equals(projectId))creationProjectName=AgentModels.text(project,"name");
        }
        if(AgentModels.worldProject(access.projects(),projectId))creationProjectName="This world";
        if(folderSettled()){environmentProject=null;creationMachines=new JsonArray();return;}
        if(projectId.equals(environmentProject) || System.currentTimeMillis()<environmentRetryAt)return;
        environmentProject=projectId;creationMachines=new JsonArray();
        if(projectId.isBlank())return;
        access.projectCreationOptions(projectId).whenComplete((options,failure)->net.minecraft.client.Minecraft.getInstance().execute(()->{
            if(!projectId.equals(environmentProject))return;
            // Asked again on the next refresh, as when the world is still attaching to BB.
            if(failure!=null){environmentProject=null;environmentRetryAt=System.currentTimeMillis()+2000;return;}
            creationMachines=AgentModels.array(options,"machines");
            // An unchosen machine is this computer when the project is set up here, else the first that is.
            if(AgentModels.text(creationSettings,"machine").isBlank())
                for(var item:creationMachines){
                    var machine=item.getAsJsonObject();
                    if(AgentModels.flag(machine,"setUp")&&AgentModels.flag(machine,"connected")){creationSettings.addProperty("machine",AgentModels.text(machine,"id"));reloadProviders();break;}
                }
            if(controls!=null)refreshButtons();
        }));
    }

    /** Where the draft's agent will run: one list of machines, each with its checkout and worktree, as BB shows them. */
    private List<Composer.Option> environmentOptions() {
        var result = new ArrayList<Composer.Option>();
        String machine = AgentModels.text(creationSettings, "machine"), pinned = stationMachine();
        boolean grouped = creationMachines.size() > 1;
        for (var item : creationMachines) {
            var row = item.getAsJsonObject();
            String id = AgentModels.text(row, "id");
            if (!pinned.isBlank() && !pinned.equals(id)) continue;
            boolean connected = AgentModels.flag(row, "connected");
            boolean local = AgentModels.flag(row, "local");
            if (grouped) result.add(Composer.Option.heading(AgentModels.text(row, "name"), connected ? 0xFF5FD068 : 0,
                local || connected ? "" : AgentModels.lastSeen(row)));
            if (!AgentModels.flag(row, "setUp")) {
                // Set up in BB, which opens the project's settings there.
                if (!projectUrl().isBlank()) result.add(new Composer.Option("setup:" + id, "+ Set up on " + (local ? "this computer" : AgentModels.text(row, "name")) + "…", 0, false, false));
                else result.add(Composer.Option.note("Not set up for this project"));
                continue;
            }
            String checkout = personal() ? "Personal workspace" : "Project checkout";
            if (!connected) { result.add(Composer.Option.note(checkout)); continue; }
            result.add(new Composer.Option(id + ":checkout", checkout, 0, false, id.equals(machine) && !worktree()));
            if (AgentModels.flag(row, "worktree")) result.add(new Composer.Option(id + ":worktree", "Worktree", 0, false, id.equals(machine) && worktree()));
        }
        return result;
    }

    private void selectEnvironment(String value) {
        if (value.startsWith("setup:")) {
            ProjectScreen.open(projectUrl());
            return;
        }
        int split = value.lastIndexOf(':');
        boolean moved = !value.substring(0, split).equals(AgentModels.text(creationSettings, "machine"));
        creationSettings.addProperty("machine", value.substring(0, split));
        creationSettings.addProperty("worktree", value.endsWith(":worktree"));
        if (moved) reloadProviders();
    }

    /** Another machine has its own providers; the catalog switches away from one that isn't set up there. */
    private void reloadProviders() {
        String model = models.model, effort = models.effort, tier = models.serviceTier;
        models.load(new JsonObject());
        models.model = model; models.effort = effort; models.serviceTier = tier;
        catalogVersion++;
        loadingModels = false;
        requestModels(() -> {});
    }

    private String environmentLabel() {
        if (folderSettled()) return ProjectScreen.home(AgentModels.text(continues() ? session() : newProject(), "folder"));
        String machine = AgentModels.text(creationSettings, "machine"), kind = worktree() ? "worktree" : personal() ? "workspace" : "checkout";
        if (creationMachines.size() <= 1) return kind.substring(0, 1).toUpperCase() + kind.substring(1);
        // "Local checkout", or "cachybon worktree" with long machine names cut short.
        for (var item : creationMachines) {
            var row = item.getAsJsonObject();
            if (!AgentModels.text(row, "id").equals(machine)) continue;
            String name = AgentModels.flag(row, "local") ? "Local" : AgentModels.text(row, "name");
            return (name.length() > 14 ? name.substring(0, 13).strip() + "…" : name) + " " + kind;
        }
        return "Choose machine";
    }

    /** Shown when there is a choice to make, another machine or a worktree, or a station names its machine. */
    private boolean environmentChoice() {
        return !stationMachine().isBlank() || environmentOptions().stream().filter(Composer.Option::choice).count() > 1;
    }

    /** A station's machine, which its drafts can't change: this computer when it names none. */
    private String stationMachine() {
        if (AgentModels.text(creationSettings, "stationId").isBlank()) return "";
        if (!stationMachine.isBlank()) return stationMachine;
        for (var item : creationMachines)
            if (AgentModels.flag(item.getAsJsonObject(), "local") && AgentModels.flag(item.getAsJsonObject(), "setUp")) return AgentModels.text(item.getAsJsonObject(), "id");
        return "";
    }

    private boolean personal() { return AgentModels.personalProject(access.projects(), AgentModels.text(creationSettings, "projectId")); }
    private String projectUrl() {
        String projectId = AgentModels.text(creationSettings, "projectId");
        for (var item : AgentModels.array(access.projects(), "projects"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(projectId)) return AgentModels.text(item.getAsJsonObject(), "url");
        return "";
    }

    public String agentId() { return agentId; }
    /** Local composition state only; conversations continue to belong to BB. */
    public JsonObject developmentState() {
        var result = new JsonObject();
        result.addProperty("agentId", agentId);
        result.addProperty("draft", draft);
        result.addProperty("scroll", scroll);
        result.addProperty("atBottom", scroll >= maxScroll);
        result.addProperty("model", models.model);
        result.addProperty("effort", models.effort);
        result.addProperty("serviceTier", models.serviceTier);
        result.addProperty("executionEdited", executionEdited);
        if (permissionOverride != null) result.addProperty("permissionOverride", permissionOverride);
        var attachments = new JsonArray();
        images().forEach(attachments::add);
        result.add("images", attachments);
        result.add("mentions", mentions().save());
        if (creationSettings != null) result.add("creation", settings());
        return result;
    }

    public void restoreDevelopmentState(JsonObject saved) {
        draft = AgentModels.text(saved, "draft");
        draftImages = new ArrayList<>();
        if (saved.get("images") instanceof JsonArray images)
            for (var image : images) if (image.isJsonPrimitive()) draftImages.add(image.getAsString());
        restoredScroll = saved.has("scroll") ? Math.max(0, saved.get("scroll").getAsInt()) : 0;
        restoredAtBottom = saved.has("atBottom") && saved.get("atBottom").getAsBoolean();
        models.model = AgentModels.text(saved, "model");
        models.effort = AgentModels.text(saved, "effort");
        models.serviceTier = AgentModels.text(saved, "serviceTier");
        executionEdited = saved.has("executionEdited") && saved.get("executionEdited").getAsBoolean();
        permissionOverride = saved.has("permissionOverride") ? AgentModels.text(saved, "permissionOverride") : null;
        if (composer != null) composer.setValue(draft);
        if (saved.get("mentions") instanceof JsonArray placed) mentions().restore(draft, placed);
        transcriptKey = "";
    }
    public boolean draft() { return agentId.isBlank(); }
    public JsonObject creationSettings() { return draft() ? creationSettings : null; }
    /** A draft's creation settings with its chosen model, as sending it would create the agent. */
    public JsonObject spawnSettings() { return draft() ? settings() : null; }

    boolean worldDraft() {
        return draft() && AgentModels.worldProject(access.projects(), AgentModels.text(creationSettings, "projectId"));
    }

    private JsonObject settings() {
        if (!draft()) {
            var result=AgentModels.settings(state);
            result.add("provider", selectedProvider());
            if (permissionOverride != null) result.addProperty("permissionMode", permissionOverride);
            return result;
        }
        var result = creationSettings.deepCopy();
        result.addProperty("model", models.model);
        result.addProperty("reasoningLevel", models.effort);
        result.addProperty("serviceTier", models.serviceTier);
        return result;
    }

    private boolean availableHere() {
        return draft() || activeAgent() && state.has("currentWorld") && state.get("currentWorld").getAsBoolean();
    }

    private boolean backendAvailable() {
        String status = AgentModels.text(state, "status");
        return preview == null && !status.equals("disconnected") && !status.equals("unavailable");
    }

    /** Whether choices and queued messages respond: BB is there, or a preview settles them itself. */
    private boolean interactive() { return backendAvailable() || preview != null; }

    private BooleanSupplier keyboard = () -> true;

    /** The host owns this chat's bounds and input while retaining its draft; keyboard says when keys come here. */
    public AgentChatScreen dock(Screen parent, Runnable closePanel, Runnable openInventory, Consumer<String> openSettings, BooleanSupplier keyboard) {
        this.keyboard = java.util.Objects.requireNonNull(keyboard);
        this.dockParent = java.util.Objects.requireNonNull(parent);
        this.closePanel = java.util.Objects.requireNonNull(closePanel);
        this.openInventory = java.util.Objects.requireNonNull(openInventory);
        this.openSettings = java.util.Objects.requireNonNull(openSettings);
        return this;
    }

    /** The mod settings on this tab, where the host can show them. */
    private void showSettings(String tab) { if (openSettings != null) openSettings.accept(tab); }

    private boolean docked() { return dockParent != null; }

    /** Over the world, only the composer and what waits on it shows: requests, the queue and attachments. */
    private boolean composerOnly() { return dockParent instanceof AgentComposerScreen; }

    /** A draft's identity sits on a line above its message; the details column shows it once the agent exists. */
    private boolean identityInline() { return draft() && side == null && !paged(); }

    /** The same chat in the workspace, keeping its draft. */
    private void expand() { minecraft.gui.setScreen(new AgentWorkspaceScreen(draft() ? null : agentId)); }

    /** Starts writing the answer to the agent's open question instead of a message. */
    void answer() {
        // A cached chat may not have the question yet.
        state = access.snapshot(agentId);
        refit();
        requests().write();
    }

    /** Screen pixels per unit of the chat's text: docked panels draw below the game's GUI scale. */
    private int textPixels() {
        if (side != null) return side.host().textPixels();
        int gui = (int) minecraft.getWindow().getGuiScale();
        return docked() ? InventoryAgents.panelGuiScale(gui, toomanyagents.TooManyAgentsClientSettings.get().panelScaleStep()) : gui;
    }
    private Screen returnScreen() { return docked() ? dockParent : this; }

    /** True while Esc belongs to the chat: a list, the name being edited, another field, or the side chat, which gives the keyboard back. */
    public boolean consumesEscape() { return choosing() && choices.busy() || sideTyping() || asking || controls != null && (controls.busy() || mentions().open()) || queue().focused() || requests().focused(); }
    public JsonObject composerDiagnostics() {
        if (controls == null) return new JsonObject();
        var result = controls.diagnostics();
        result.add("details", details.diagnostics());
        result.add("mentions", mentions().diagnostics());
        result.add("queue", queue().diagnostics());
        var execution = new JsonObject();
        execution.addProperty("model", models.model);
        execution.addProperty("effort", models.effort);
        execution.addProperty("catalogLoaded", models.available());
        execution.addProperty("catalogProvider", catalogProvider);
        execution.addProperty("efforts", String.join(",", models.efforts()));
        execution.addProperty("choices", models.choices().size());
        execution.addProperty("loading", loadingModels);
        execution.addProperty("feedback", feedback);
        execution.addProperty("feedbackError", feedbackError);
        result.add("execution", execution);
        var timeline = new JsonObject();
        timeline.addProperty("fullReads", fullTranscriptReads);
        timeline.addProperty("deltaReads", deltaTranscriptReads);
        timeline.addProperty("unchangedReads", unchangedTranscriptReads);
        timeline.addProperty("resets", transcriptResets);
        timeline.addProperty("older", !olderCursor().isEmpty());
        timeline.addProperty("earlierRows", earlier.size());
        timeline.add("snapshot", transcript);
        result.add("timeline", timeline);
        if (sideChat != null) {
            var sideState = new JsonObject();
            sideState.addProperty("threadId", AgentModels.text(sideChat.state, "threadId"));
            sideState.addProperty("status", AgentModels.text(sideChat.state, "status"));
            sideState.addProperty("anchor", sideChat.side.anchor());
            sideState.addProperty("shown", details.showsCover());
            sideState.addProperty("focused", sideTyping());
            sideState.addProperty("x0", sideChat.spanX0);
            sideState.addProperty("x1", sideChat.spanX1);
            sideState.addProperty("rows", AgentModels.array(sideChat.transcript, "rows").size());
            sideState.addProperty("draft", sideChat.draft);
            sideState.addProperty("feedback", sideChat.composerFeedback());
            result.add("sideChat", sideState);
        }
        return result;
    }

    /** Commands, skills and @ mentions in this draft. */
    private ComposerMentions mentions() {
        if (mentions == null) mentions = new ComposerMentions(access, () -> agentId, () -> {
            String chosen = draft() ? AgentModels.text(creationSettings, "providerId") : "";
            return chosen.isBlank() ? AgentModels.text(state, "providerId") : chosen;
        }, () -> draft() ? AgentModels.text(creationSettings, "projectId") : "");
        return mentions;
    }

    private ChatQueue queue() {
        if (queue == null) queue = new ChatQueue(access, () -> agentId, preview != null ? new PreviewQueue() : new ChatQueue.Store() {
                @Override public CompletableFuture<JsonObject> hold(String id) { return access.holdQueued(agentId, id); }
                @Override public CompletableFuture<Void> release(String id) { return access.releaseQueued(agentId, id); }
                @Override public CompletableFuture<JsonObject> update(String id, long expectedUpdatedAt, JsonArray input) {
                    return access.updateQueued(agentId, id, expectedUpdatedAt, input);
                }
                @Override public CompletableFuture<Void> cancel(String id) { return access.cancelQueued(agentId, id); }
                @Override public CompletableFuture<Void> retry(String turnRequestId) { return access.retry(agentId, turnRequestId); }
            },
            () -> !sending && !stopping && activeAgent() && interactive(), this::steerQueued, this::fail, this::refit);
        return queue;
    }

    /** Approvals and questions docked above the composer. Number keys reach them while the agent key is held. */
    private ChatRequests requests() {
        if (requests == null) requests = new ChatRequests(this::respond, () -> activeAgent() && interactive(),
            () -> composerFocused() && !controls.busy(), this::refit);
        return requests;
    }

    /** True while the open request takes the number keys, so the host leaves them to the chat. */
    public boolean claimsNumbers() { return controls != null && requests().claimsNumbers(); }

    /** A preview's queued messages, edited in its own state. */
    private final class PreviewQueue implements ChatQueue.Store {
        @Override public CompletableFuture<JsonObject> hold(String id) {
            var reply = new JsonObject();
            reply.addProperty("leaseMs", 120_000);
            return CompletableFuture.completedFuture(reply);
        }
        @Override public CompletableFuture<Void> release(String id) { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<JsonObject> update(String id, long expectedUpdatedAt, JsonArray input) {
            var message = queued(id);
            message.add("content", input.deepCopy());
            message.addProperty("updatedAt", System.currentTimeMillis());
            return CompletableFuture.completedFuture(message.deepCopy());
        }
        @Override public CompletableFuture<Void> cancel(String id) {
            AgentModels.queuedMessages(state).remove(queued(id));
            return CompletableFuture.completedFuture(null);
        }
        @Override public CompletableFuture<Void> retry(String turnRequestId) {
            AgentModels.object(state, "thread").remove("failedTurn");
            return CompletableFuture.completedFuture(null);
        }
    }

    private JsonObject queued(String id) {
        for (var item : AgentModels.queuedMessages(state))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(id)) return item.getAsJsonObject();
        throw new IllegalArgumentException("No queued message " + id);
    }

    private VisualCards visualCards() {
        if (visualCards == null) visualCards = new VisualCards(() -> font, () -> agentId, () -> AgentModels.text(state, "threadId"),
            source -> loadChatAsset("page", source, textPixels()),
            target -> preview!=null ? CompletableFuture.failedFuture(new Errors.Told("The preview has no agent to find files for.")) : access.locateChatLink(agentId,target),
            this::note, this::fail);
        return visualCards;
    }

    private void executeUi(Runnable action) {
        // Completions must survive embedded rendering.
        net.minecraft.client.Minecraft.getInstance().execute(action);
    }

    @Override public void onClose() {
        chatImages.close();
        queue().close();
        if (sideChat != null) sideChat.removed();
        if (docked()) closePanel.run();
        else super.onClose();
    }

    boolean sending() { return sending; }
    @Override public void removed() { asking = false; chatImages.close(); queue().close(); if (sideChat != null) sideChat.removed(); }
    public static JsonObject imageResources() { return ChatImages.resources(); }

    @Override public void extractBackground(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {
        if (!docked() && side == null) super.extractBackground(graphics/*? if <26.4 {*//*, mouseX, mouseY, partialTick*//*?}*/);
    }

    @Override protected void setInitialFocus() {}

    @Override protected void init() {
        font = ChatFont.get(textPixels());
        // Cached chats must acknowledge visible replies again after being marked unread.
        markedReply = 0;
        // BB's side chat always queues behind a running turn.
        if (side == null) access.backendConfig().thenAccept(config -> executeUi(() -> {
            var general = AgentModels.object(config, "generalSettings");
            steerOnEnter = general.has("steerActiveThreadOnEnter") && general.get("steerActiveThreadOnEnter").getAsBoolean();
        }));
        // Mouthpiece may have been installed or removed since.
        if (side == null) toomanyagents.Mouthpiece.status();
        fit();
        if (side == null) transcriptTop = 24;
        transcriptBottom = height - 61;
        var previousComposer = composer;
        composer = new ChatInput(font, left, 0, contentWidth - 80).bare().mentions(mentions());
        composer.setValue(draft);
        composer.keepEditingState(previousComposer);
        composer.setValueListener(this::draftChanged);
        controls = controls();
        disclosures.clear();
        // After a resource reload the same font can measure text differently.
        layouts.clear();
        transcriptKey = "";
        rebuildTranscript();
        requestTranscript();
        if (!models.available()) requestModels(() -> {});
        if (sideChat != null) sideChat.init(/*? if <1.21.11 {*//*minecraft, *//*?}*/width, height);
    }

    /** Brings back a lost body once per stretch of the agent being active, while its chat is open in the world. */
    private void checkBody() {
        if (!activeAgent()) { bodyChecked = false; return; }
        if (bodyChecked || !state.has("currentWorld") || !state.get("currentWorld").getAsBoolean()) return;
        bodyChecked = true;
        access.checkBody(agentId).whenComplete((unused, failure) -> executeUi(() -> {
            if (failure != null) fail(Errors.couldNot("bring back the body", failure));
        }));
    }

    /** The chat centers in the width the details column leaves it. */
    private void fit() {
        if (side != null) {
            left = spanX0 + 4;
            contentWidth = Math.max(60, spanX1 - 4 - left);
            transcriptTop = headerTop + 16;
            return;
        }
        int room = composerOnly() ? width : width - details.reserved(width);
        contentWidth = Math.max(180, Math.min(600, room - 24));
        left = Math.max(4, (room - contentWidth) / 2);
    }

    /** Shows the details column at x0..x1 in this chat's coordinates, outside it, or back at its right edge for null. */
    void dockDetails(int[] span) {
        if (span == null ? details.undock() : details.dock(span[0], span[1])) relayout();
    }

    private void relayout() {
        fit();
        transcriptKey = "";
        rebuildTranscript();
    }

    // --- the composer's settings

    private Composer controls() {
        // Stop ends the turn, or between turns the script that has the body: a background one, or the idle script, which it turns off.
        var stop = new Composer.Control("X", InputConstants.KEY_X, "Stop").label(() -> stopping ? "stopping…" : working() || actionWorking() ? "Stop" : "Stop script")
            .shown(() -> showStop() || stopping).locked(() -> !canStop()).action(this::interrupt);
        // A side chat's composer is only its message, with no settings; its host's S moves typing to it and back.
        if (side != null) {
            var none = new Composer.Control("", InputConstants.UNKNOWN.getValue(), "").shown(() -> false);
            var result = new Composer(composer, List.of(), List.of(), none, (graphics, x, y, size) -> {}, this::agentName, name -> {}, this::behaviors, () -> {});
            result.focus(this::composerFocused);
            // Nothing shows who the agent is here, so its keys stay out of reach.
            result.detailsShown(() -> false);
            result.onSend(this::send);
            result.stop(stop);
            result.typeKey(() -> "S");
            return result;
        }
        var project = new Composer.Control("P", InputConstants.KEY_P, "Project").shown(this::draft)
            .locked(() -> sending || !AgentModels.text(creationSettings, "stationId").isBlank())
            .label(() -> creationProjectName)
            .mark(Composer.Mark.PROJECT, () -> projectColor(AgentModels.text(creationSettings, "projectId")))
            .options(this::projectOptions, this::selectProject).placed(this::choosing);
        projectControl = project;
        if (toomanyagents.TooManyAgentsClientSettings.get().spawns(false)) project.footer(DraftChoices.NEW, this::chooseFolder).footer(DraftChoices.CONTINUE, () -> InventoryAgents.searchSessions(this));
        var worktree = new Composer.Control("W", InputConstants.KEY_W, "Where").label(this::environmentLabel)
            .shown(() -> folderSettled() || draft() && !worldDraft() && environmentChoice()).locked(() -> sending || folderSettled())
            .options(this::environmentOptions, this::selectEnvironment);
        // A continued session keeps the other folders it could use, unless switched off, as folders of its project.
        var extraFolders = new Composer.Control("Extra folders").label(() -> { var names = extraFolders(); return names.size() == 1 ? "Add " + java.nio.file.Path.of(names.getFirst()).getFileName() : "Add " + names.size() + " folders"; })
            .tip(() -> "This session also used " + extraFolders().stream().map(ProjectScreen::home).collect(java.util.stream.Collectors.joining(", ")) + ". Adds " + (extraFolders().size() == 1 ? "it" : "them") + " to the project for all its agents.")
            .shown(() -> !extraFolders().isEmpty()).locked(() -> sending)
            .toggle(() -> !session().has("leaveExtra"), () -> { if (session().remove("leaveExtra") == null) session().addProperty("leaveExtra", true); });
        // World agents run on this computer, in the world's shared folder or, switched on, in an empty folder of their own.
        var ownFolder = new Composer.Control("W", InputConstants.KEY_W, "Own folder").label(() -> "Own folder")
            .tip(() -> "Use an isolated workspace instead of the shared world workspace")
            .shown(this::worldDraft).locked(() -> sending)
            .toggle(this::worktree, () -> creationSettings.addProperty("worktree", !worktree()));
        var approvals = new Composer.Control("A", InputConstants.KEY_A, "Approvals").locked(() -> !editable() || permissionModes().isEmpty())
            .label(() -> {
                String mode = AgentModels.text(settings(), "permissionMode");
                return (mode.isBlank() ? "BB default" : AgentModels.permissionLabel(mode)) + (permissionOverride != null ? " *" : "");
            })
            .options(() -> {
                String current = AgentModels.text(settings(), "permissionMode");
                return permissionModes().stream().map(mode -> Composer.Option.described(mode, AgentModels.permissionLabel(mode), mode.equals(current), AgentModels.permissionDescription(mode))).toList();
            }, this::savePermission);
        var agentOptions = new Composer.Control("O", InputConstants.KEY_O, "Agent options").shown(() -> !agentOptionRows().isEmpty())
            .locked(() -> !editable()).label(this::agentOptionsLabel).options(this::agentOptionChoices, this::chooseAgentOption);
        var provider = new Composer.Control("H", InputConstants.KEY_H, "Provider").locked(() -> !draft() || continues() || !editable()).color(Composer.SOFT)
            .label(() -> providerName(AgentModels.text(state, "providerId"))).mark(Composer.Mark.PROVIDER, () -> AgentModels.text(state, "providerId"))
            .options(() -> {
                var result = new ArrayList<Composer.Option>();
                for (var item : AgentModels.array(catalog, "providers")) {
                    var info = item.getAsJsonObject();
                    String id = AgentModels.text(info, "id");
                    if (info.has("available") && info.get("available").getAsBoolean())
                        result.add(new Composer.Option(id, providerName(id), 0, false, id.equals(AgentModels.text(state, "providerId"))));
                }
                return result;
            }, this::selectProvider);
        var model = new Composer.Control("M", InputConstants.KEY_M, "Model").locked(() -> !editable() || !models.available())
            .tip(() -> modelsFailed && !models.available() ? "Could not load models." : "")
            .label(() -> models.modelLabel().isBlank() ? loadingModels ? "…" : "Model" : models.modelLabel())
            .options(() -> models.choices().stream().map(row -> {
                String id = AgentModels.text(row, "model"), name = AgentModels.text(row, "displayName");
                return new Composer.Option(id, name.isBlank() ? id : name, 0, false, id.equals(models.model));
            }).toList(), id -> { executionEdited = true; models.model = id; models.normalize(); });
        var reasoning = new Composer.Control("R", InputConstants.KEY_R, "Reasoning").locked(() -> !editable()).color(Composer.SOFT)
            .shown(() -> !models.efforts().isEmpty()).label(() -> Composer.capitalize(models.effort))
            .options(() -> models.efforts().stream().map(effort -> new Composer.Option(effort, Composer.capitalize(effort), 0, false, effort.equals(models.effort))).toList(),
                effort -> { executionEdited = true; models.effort = effort; });
        // Once the agent exists the full chat shows it in the details instead.
        var keepGoing = new Composer.Control("Keep going").label(() -> "Keep going").shown(() -> worldAgent() && (draft() || composerOnly()))
            .tip(() -> "Gives automatic nudges to finish what they are doing")
            .toggle(this::keepGoing, this::toggleKeepGoing);
        var fast = new Composer.Control("Fast").label(() -> "Fast").tip(models::fastTip).shown(models::hasSpeedChoices).locked(() -> !editable())
            .toggle(() -> !models.serviceTier.isBlank() && !models.serviceTier.equals("default"), () -> { executionEdited = true; models.toggleFast(); });
        // Changing the body's name, mob or game mode waits for its action to end.
        Supplier<String> busy = () -> actionWorking() ? "Stop " + nameOr("the agent") + " first." : "";
        var face = new Composer.Control("B", InputConstants.KEY_B, "Mob").locked(() -> !identityEditable() || allMobs.isEmpty() || actionWorking()).tip(busy)
            .mark(Composer.Mark.MOB, this::mob).label(() -> Composer.mobLabel(mob()))
            .options(() -> mobs().stream().map(id -> new Composer.Option(id, Composer.mobLabel(id), 0, false, id.equals(mob()))).toList(), this::setMob)
            .footer(MobPicker.EDIT_LIST, () -> { if (choosing()) choices.editMobs(); else showSettings(TooManyAgentsSettingsScreen.AGENTS); });
        // The voice it talks with, in the row over the message: one of the voices agents are given unless you choose.
        var clientSettings = toomanyagents.TooManyAgentsClientSettings.get();
        voice = new Composer.Control("Voice").label(() -> toomanyagents.Mouthpiece.voiceName(agentId)).color(Composer.SOFT)
            .shown(() -> !toomanyagents.Mouthpiece.voiceName(agentId).isEmpty())
            .tip(() -> "How it sounds when it talks with you")
            .options(() -> {
                String chosen = clientSettings.agentVoice(agentId);
                var options = new ArrayList<Composer.Option>();
                var voices = toomanyagents.Mouthpiece.voices(chosen);
                // Also while the chosen voice is missing from Mouthpiece's list.
                options.add(new Composer.Option("", "Automatic", 0, false, voices.stream().noneMatch(each -> each.id().equals(chosen))));
                for (var each : voices)
                    options.add(new Composer.Option(each.id(), each.label(), 0, false, each.id().equals(chosen)));
                return options;
            }, id -> clientSettings.setAgentVoice(agentId, id))
            .footer("Edit voices…", TooManyAgentsSettingsScreen::openMouthpiece);
        var result = new Composer(composer, List.of(provider, model, reasoning, fast, agentOptions, approvals), List.of(project, worktree, extraFolders, ownFolder, keepGoing), face,
            (graphics, x, y, size) -> { if (draft()) AgentPortraits.render(graphics, mob(), x, y, size); else AgentPortraits.render(graphics, state, x, y, size); },
            this::agentName, this::rename, this::behaviors, this::behaviorsChanged);
        result.name.locked(this::actionWorking).tip(busy);
        result.mode.locked(this::actionWorking).tip(busy);
        result.modder(new Composer.Control("Modder").label(() -> draft() || modder() ? "Modder" : "Not a modder")
            .color(() -> modder() ? Composer.SOFT : Composer.DIM).tip(() -> MODDER_TIP)
            .shown(this::modderShown).locked(() -> !identityEditable()).toggle(this::modder, this::toggleModder));
        result.focus(this::composerFocused);
        result.typeKey(() -> sideTyping() ? "S" : null);
        // Over the world there is no column to open, and nothing to edit there but a draft's inline identity.
        result.revealDetails(() -> { if (!composerOnly() && !draft()) details.reveal(); });
        result.detailsShown(() -> !composerOnly());
        result.onSend(this::send);
        result.stop(stop);
        result.heard(() -> { var call = call(); return call != null && call.agentId().equals(agentId) ? call.heard() : ""; });
        // The first click arms these, as archiving does in the sidebar.
        result.archive(new Composer.Control("Archive")
            .label(() -> archiving ? "Archiving…" : armed(archiveArmedAt) ? "Click again to archive" : "Archive")
            .color(() -> armed(archiveArmedAt) ? 0xFFFF6858 : Composer.SOFT)
            .shown(() -> !draft() && activeAgent() && !AgentModels.text(state, "threadId").isBlank()).locked(() -> archiving || working())
            .action(() -> { if (confirmable(archiveArmedAt)) archive(); else if (!armed(archiveArmedAt)) archiveArmedAt = System.currentTimeMillis(); }));
        result.undo(new Composer.Control("Undo")
            .label(() -> undoing ? "Undoing…" : armed(undoArmedAt) ? "Click again to undo " + blocks(undoable()) + "\nWARNING: this will undo everything this agent did in its last turn" : "Undo " + blocks(undoable()))
            .color(() -> armed(undoArmedAt) ? 0xFFFF6858 : Composer.SOFT)
            .shown(() -> !draft() && worldAgent() && (undoable() > 0 || undoing)).locked(() -> undoing || working() || !availableHere())
            .action(() -> { if (confirmable(undoArmedAt)) undo(); else if (!armed(undoArmedAt)) undoArmedAt = System.currentTimeMillis(); }));
        result.corner(openChat());
        result.cornerPlaced(this::talkBesideCorner);
        return result.inline(this::identityInline);
    }

    /** Opens the composer's chat in full, by the key that opens it from the world when that is a key. */
    private Composer.Control openChat() {
        var key = InventoryAgents.workspaceKey();
        var control = key == null || key.isUnbound() || key.getKey().getType() != InputConstants.Type.KEYBOARD
            ? new Composer.Control("Open chat")
            : new Composer.Control(key.getTranslatedKeyMessage().getString(), key.getKey().getValue(), "Open chat");
        return control.label(() -> "Open chat").color(Composer.SOFT).shown(this::composerOnly).action(this::expand);
    }

    private boolean worktree() { return creationSettings.has("worktree") && creationSettings.get("worktree").getAsBoolean(); }

    private List<Composer.Option> projectOptions() {
        var result = new ArrayList<Composer.Option>();
        String selected = AgentModels.text(creationSettings, "projectId");
        // This world is "world" until its project exists; choosing that creates it.
        for (var row : AgentModels.projectChoices(access.projects())) {
            boolean world = AgentModels.text(row, "kind").equals("world");
            // On its page, this world is the choice beside the list.
            if (world && choosing()) continue;
            String id = AgentModels.text(row, "id"), name = world ? "This world" : AgentModels.text(row, "name");
            result.add(new Composer.Option(id, name, 0xFF000000 | toomanyagents.ProjectColor.rgb(toomanyagents.ProjectColor.of(row)), false, id.equals(selected)));
        }
        return result;
    }

    private String projectColor(String projectId) {
        if (AgentModels.worldProject(access.projects(), projectId)) return String.format("%06X", toomanyagents.ProjectColor.rgb("white"));
        for (var item : AgentModels.array(access.projects(), "projects"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(projectId)) return String.format("%06X", toomanyagents.ProjectColor.rgb(toomanyagents.ProjectColor.of(item.getAsJsonObject())));
        return "808080";
    }

    /** Settings take effect from the next message, so they can change whenever this agent can receive one. */
    private boolean editable() { return availableHere() && backendAvailable() && !sending; }

    /** Name, mob and behaviors save to the body right away. */
    private boolean identityEditable() { return draft() ? !sending : activeAgent() && backendAvailable() && !sending; }

    private boolean worldAgent() { return draft() ? worldDraft() : state.has("minecraftAccess") && state.get("minecraftAccess").getAsBoolean(); }

    private String nameOr(String otherwise) { return agentName().isBlank() ? otherwise : agentName(); }

    /** Whether the body is close enough to open its inventory, as the world checks; one this client doesn't track is too far. */
    private boolean inReach() {
        var player = minecraft == null ? null : minecraft.player;
        if (player == null || minecraft.level == null) return false;
        try {
            var body = minecraft.level.getEntities().get(java.util.UUID.fromString(AgentModels.text(AgentModels.object(state, "body"), "entityUuid")));
            return body != null && body.distanceToSqr(player) <= 64;
        } catch (IllegalArgumentException unknown) { return false; }
    }

    private String agentName() { return AgentModels.text(draft() ? creationSettings : state, "name"); }

    List<String> allMobs() { return allMobs; }
    /** The mobs this agent can be: those the player chose, and the one it is. */
    List<String> mobs() {
        var yours = Set.copyOf(yours());
        return yours.isEmpty() ? allMobs : allMobs.stream().filter(mob -> yours.contains(mob) || mob.equals(mob())).toList();
    }
    /** The player's choice of mobs for agents like this one. */
    List<String> yours() { return toomanyagents.TooManyAgentsClientSettings.get().mobs(mobProvider()); }
    /** Adds a mob to that choice, or takes it out. */
    void toggleYours(String mob) {
        var yours = new ArrayList<>(yours());
        if (!yours.remove(mob)) yours.add(mob);
        toomanyagents.TooManyAgentsClientSettings.get().setMobs(mobProvider(), yours);
    }
    /** The provider, or the last one while another project's is still being found. */
    private String mobProvider() {
        String provider = AgentModels.text(state, "providerId");
        return provider.isBlank() ? catalogProvider : provider;
    }
    String mob() {
        var settings = draft() ? creationSettings : AgentModels.object(state, "settings");
        return AgentModels.text(draft() || settings.has("mob") ? settings : state, "mob");
    }

    private Composer.Behaviors behaviors() {
        if (behaviors == null) {
            var source = draft() ? creationSettings : AgentModels.object(state, "settings");
            behaviors = Composer.Behaviors.of(source, worldAgent(), stationName(AgentModels.text(draft() ? creationSettings : state, "stationId")));
        }
        return behaviors;
    }

    private String stationName(String stationId) {
        if (stationId.isBlank()) return "";
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "stations"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(stationId)) {
                String name = AgentModels.text(item.getAsJsonObject(), "name");
                return name.isBlank() ? "its station" : name;
            }
        return "its station";
    }

    private void rename(String name) {
        if (draft()) { creationSettings.addProperty("name", name); return; }
        var changes = new JsonObject();
        changes.addProperty("name", name);
        saveIdentity(changes);
    }

    void setMob(String mob) {
        if (!identityEditable()) return;
        if (draft()) { creationSettings.addProperty("mob", mob); autoMobProvider = null; return; }
        var changes = new JsonObject();
        changes.addProperty("mob", mob);
        saveIdentity(changes);
    }

    private void behaviorsChanged() {
        if (draft()) { behaviors.write(creationSettings); return; }
        var changes = new JsonObject();
        behaviors.write(changes);
        saveIdentity(changes);
    }

    /** Whether this world agent is woken to carry on when its turn ends; a draft starts from the player's default. */
    private boolean keepGoing() {
        if (draft()) return creationSettings.has("keepGoing") ? AgentModels.flag(creationSettings, "keepGoing") : toomanyagents.TooManyAgentsClientSettings.get().keepGoing();
        return AgentModels.flag(AgentModels.object(state, "settings"), "keepGoing");
    }

    private void toggleKeepGoing() {
        boolean on = !keepGoing();
        if (draft()) { creationSettings.addProperty("keepGoing", on); return; }
        var changes = new JsonObject();
        changes.addProperty("keepGoing", on);
        saveIdentity(changes);
    }

    private static final String MODDER_TIP = "Can add datapacks and KubeJS scripts (if installed) to change the game: new blocks, entities, world gen, etc. Not needed for resource packs. Be aware, mods can run commands even if the agent itself can't.";

    /** Only the host's agents can be modders, as packs go into the world's own folder. */
    private boolean modderShown() {
        return worldAgent() && minecraft.hasSingleplayerServer() && activeAgent();
    }

    /** Whether this world agent is a modder; a new one never starts as one. */
    private boolean modder() {
        return AgentModels.flag(draft() ? creationSettings : AgentModels.object(state, "settings"), "modder");
    }

    private void toggleModder() {
        boolean on = !modder();
        if (draft()) { creationSettings.addProperty("modder", on); return; }
        var changes = new JsonObject();
        changes.addProperty("modder", on);
        saveIdentity(changes);
    }

    // Saves only what changed, so two saves close together, as a name kept by clicking another setting, don't undo each other.
    private void saveIdentity(JsonObject changes) {
        BodySettings.forProject(changes, worldAgent());
        savingIdentity++;
        access.updateSettings(agentId, changes).whenComplete((unused, failure) -> executeUi(() -> {
            savingIdentity--;
            if (savingIdentity == 0 && !controls.behaviorsOpen) behaviors = null;
            // A save that works clears an earlier one's failure, and nothing else that is showing.
            if (failure != null) fail(saveFailure = Errors.couldNot("save", failure));
            else if (saveFailure.equals(feedback)) note("");
            refreshButtons();
        }));
    }
    private String saveFailure = "";

    private List<String> images() { return draftImages; }

    boolean offered() { return offered; }
    boolean hasDraft() { return !draft.isBlank() || !images().isEmpty(); }

    @Override public void onFilesDrop(List<java.nio.file.Path> paths) {
        if(importingImages || sending || offered || !availableHere())return;
        var imageFiles=new ArrayList<java.nio.file.Path>();
        var fileText=new StringBuilder();
        for(var path:paths) {
            if(ChatAttachments.isImage(path))imageFiles.add(path);
            else fileText.append(ChatAttachments.fileText(path)).append(' ');
        }
        if(!fileText.isEmpty())composer.insertText(fileText.toString());
        if(imageFiles.isEmpty())return;
        if(images().size()+imageFiles.size()>4) { fail("Up to 4 images per message."); return; }
        importingImages=true;
        refreshButtons();
        CompletableFuture.supplyAsync(()->{
            var copies=new ArrayList<String>();
            try { for(var path:imageFiles)copies.add(ChatAttachments.copyImage(path)); }
            catch(Exception failure) {
                for(String copy:copies)try {java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(copy));}catch(java.io.IOException ignored) {}
                throw new java.util.concurrent.CompletionException(failure);
            }
            return copies;
        }).whenComplete((copies,failure)->executeUi(()->{
            importingImages=false;
            if(failure!=null)fail(ChatAttachments.reason(failure,"Could not read that file."));
            else {images().addAll(copies);note("");}
            transcriptKey=""; rebuildTranscript(); refreshButtons();
        }));
    }

    private void paste() {
        if(importingImages || sending || !availableHere())return;
        String clipboard=minecraft.keyboardHandler.getClipboard();
        var path=ChatAttachments.imagePath(clipboard);
        if(path!=null) {onFilesDrop(List.of(path));return;}
        // Text remains ordinary text; bare names and URLs may stand beside copied files or image data.
        if(!ChatAttachments.mayHoldFiles(clipboard)) {composer.insertText(clipboard);return;}
        importingImages=true;
        refreshButtons();
        CompletableFuture.supplyAsync(()->{
            try {return ChatAttachments.pasteboard();}
            catch(Exception failure) {throw new java.util.concurrent.CompletionException(failure);}
        }).whenComplete((pasted,failure)->executeUi(()->{
            importingImages=false;
            if(pasted!=null && !pasted.files().isEmpty()) onFilesDrop(pasted.files());
            else if(pasted!=null && pasted.image()!=null) {
                if(images().size()<4) {images().add(pasted.image());note("");}
                else {
                    fail("Up to 4 images per message.");
                    try {java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(pasted.image()));} catch(java.io.IOException ignored) {}
                }
            }
            else if(!clipboard.isEmpty()) composer.insertText(clipboard);
            else fail(failure!=null?ChatAttachments.reason(failure,"Could not read the clipboard."):"Nothing to paste.");
            transcriptKey="";rebuildTranscript();refreshButtons();
        }));
    }

    private void draftChanged(String value) {
        draft=value;
        mentions().edited(value);
        refit();
        refreshButtons();
    }

    /** Fits the transcript above the queue and composer as they grow or shrink. */
    private void refit() {
        boolean atBottom = scroll >= maxScroll;
        rebuildQueue();
        maxScroll = Math.max(0, lines.size() * LINE_HEIGHT - (transcriptBottom - transcriptTop - 12));
        scroll = atBottom ? maxScroll : Math.clamp(scroll, 0, maxScroll);
        positionDisclosures();
    }

    private void loadMobs(JsonObject catalog) {
        allMobs.clear();
        for (var item : AgentModels.array(catalog, "allMobs")) allMobs.add(item.getAsString());
        // As the settings list them: the default ones, the others that work well, then the rest and other mods'.
        allMobs.sort(java.util.Comparator.comparingInt(toomanyagents.StarterAgents::rank).thenComparing(toomanyagents.StarterAgents::modded).thenComparing(java.util.Comparator.naturalOrder()));
    }

    private void requestModels(Runnable change) {
        if (models.available()) {
            change.run();
            refreshButtons();
            return;
        }
        if (loadingModels) return;
        loadingModels = true;
        nextModelRequest = System.currentTimeMillis() + 5000;
        refreshButtons();
        String provider = AgentModels.text(state, "providerId");
        int version = ++catalogVersion;
        var catalog = access.catalog(provider, AgentModels.text(AgentModels.object(state,"thread"),"environmentId"), draft() ? AgentModels.text(creationSettings,"machine") : "");
        var defaults = draft() ? access.projectExecutionOptions(AgentModels.text(creationSettings,"projectId")) : CompletableFuture.completedFuture(new JsonObject());
        catalog.thenCombine(defaults, (result, options) -> {
            var copy = result.deepCopy(); copy.add("draftDefaults",options); return copy;
        }).whenComplete((result, failure) -> executeUi(() -> {
            if (version != catalogVersion) return;
            loadingModels = false;
            if (!provider.equals(AgentModels.text(state, "providerId"))) return;
            // The Model control stays locked and says so; the catalog is asked again shortly.
            if (failure != null) {
                if (!modelsFailed) LOG.warn("Could not load models for {}", provider, failure);
                modelsFailed = true;
            } else {
                modelsFailed = false;
                this.catalog = result;
                catalogProvider = provider;
                if (draft()) {
                    String preferred = AgentModels.text(AgentModels.object(result,"draftDefaults"),"providerId");
                    String selected = "";
                    boolean available = false;
                    for (var item : AgentModels.array(result, "providers")) {
                        var info = item.getAsJsonObject();
                        if (!info.has("available") || !info.get("available").getAsBoolean()) continue;
                        String id = AgentModels.text(info, "id");
                        if (selected.isBlank() || id.equals(preferred)) selected = id;
                        if (id.equals(provider)) available = true;
                    }
                    if (!available && !selected.isBlank() && !continues()) {
                        creationSettings.addProperty("providerId", selected);
                        // Keep a station's pins until its provider's catalog can check them.
                        String model = models.model, effort = models.effort, tier = models.serviceTier;
                        models.load(new JsonObject());
                        if (!AgentModels.text(creationSettings, "stationId").isBlank()) { models.model = model; models.effort = effort; models.serviceTier = tier; }
                        requestModels(change);
                        return;
                    }
                }
                if (draft()) {
                    var options = AgentModels.object(result,"draftDefaults");
                    if (provider.equals(AgentModels.text(options,"providerId"))) {
                        if(models.model.isBlank()) models.model=AgentModels.text(options,"model");
                        if(models.effort.isBlank()) models.effort=AgentModels.text(options,"reasoningLevel");
                        if(!creationSettings.has("serviceTier") && options.has("serviceTier")) models.serviceTier=AgentModels.text(options,"serviceTier");
                    }
                    // A spawn takes the project's approval mode with any provider, or the closest with less access the provider has.
                    String mode = AgentModels.atMost(AgentModels.text(options,"permissionMode"), permissionModes());
                    if(!creationSettings.has("permissionMode") && !mode.isBlank()) creationSettings.addProperty("permissionMode",mode);
                }
                models.load(result);
                loadMobs(result);
                if (draft()) {
                    for (var item : AgentModels.array(result, "providers")) {
                        var info = item.getAsJsonObject();
                        if (AgentModels.text(info, "id").equals(provider)) creationSettings.add("provider", info.deepCopy());
                    }
                    if (autoMobProvider != null && !autoMobProvider.equals(provider) && toomanyagents.TooManyAgentsClientSettings.get().mobsByProvider()) {
                        autoMobProvider = provider;
                        creationSettings.addProperty("mob", toomanyagents.TooManyAgentsClientSettings.get().fallbackMob(provider));
                    }
                    String mob = AgentModels.text(creationSettings, "mob");
                    if (!allMobs.contains(mob)) creationSettings.addProperty("mob", toomanyagents.TooManyAgentsClientSettings.get().fallbackMob(provider));
                }
                // Why the provider listed none, such as a sign-in it needs.
                String loadError = AgentModels.text(AgentModels.object(result, "modelLoadError"), "detail");
                modelsError = models.available() ? "" : loadError.isBlank() ? "No models available." : loadError;
                if (draft() && models.available() && !stationPinsChecked && !AgentModels.text(creationSettings, "stationId").isBlank()) {
                    stationPinsChecked = true;
                    note(stationPinNotice());
                }
                if (models.available()) change.run();
            }
            refreshButtons();
        }));
    }

    /** Names any station pin the catalog replaced, so the draft never changes one silently. */
    private String stationPinNotice() {
        var changed = new ArrayList<String>();
        String[][] pins = {{"model", models.model, "model"}, {"reasoningLevel", models.effort, "reasoning"}, {"serviceTier", models.serviceTier, "speed"}};
        for (var pin : pins) {
            String pinned = AgentModels.text(creationSettings, pin[0]);
            if (!pinned.isBlank() && !pinned.equals(pin[1])) changed.add("station " + pin[2] + " " + pinned + " → " + pin[1]);
        }
        return changed.isEmpty() ? "" : "Not available for this model: " + String.join(", ", changed) + ". Edit the station to fix it.";
    }

    void selectProject(String id) {
        if (sending) return;
        offered = false;
        choices.picked();
        if (id.equals(projectId())) return;
        var project = new JsonObject();
        project.addProperty("projectId", id);
        restart(project);
    }

    /** Goes between a world agent and a project agent, each as it was left, or in the project used last. */
    void switchKind() {
        if (sending) return;
        boolean world = !worldDraft();
        if (otherKind == null) AgentModels.projectChoices(access.projects()).stream()
            .filter(project -> AgentModels.text(project, "kind").equals("world") == world).findFirst().ifPresent(project -> selectProject(AgentModels.text(project, "id")));
        else if (otherKind.has("session")) continueSession(otherKind);
        else restart(otherKind);
    }

    /** Continues this session, in its own project and with the provider and model it used. */
    void continueSession(JsonObject opened) {
        if (sending) return;
        offered = false;
        restart(opened);
        // Only Codex says whether a session is open elsewhere, and Claude's is a copy.
        boolean original = AgentModels.text(session(), "providerId").startsWith("acp-") && !AgentModels.flag(session(), "ours");
        if (AgentModels.flag(session(), "busy")) note("This session is still open in Codex. Close it there before you send.");
        else if (original) note("If this session is open somewhere else, close it there before you send.");
    }

    private static final Set<String> BEHAVES = Set.of("behaviors", "behavior", "mode"), CHOSEN = Set.of("projectId", "session", "newProject", "worktree", "machine", "provider", "providerId",
        "model", "reasoningLevel", "serviceTier", "permissionMode", "sessionOptions", "behaviors", "behavior", "mode");

    /** Gives the draft another project or session. What the last one chose for how its agent runs goes with it. */
    private void restart(JsonObject chosen) {
        boolean world = worldDraft();
        var left = settings();
        left.keySet().retainAll(CHOSEN);
        for (String field : CHOSEN) if (!field.equals("projectId") && !BEHAVES.contains(field)) creationSettings.remove(field);
        creationSettings.addProperty("worktree", false);
        for (var entry : chosen.entrySet()) creationSettings.add(entry.getKey(), entry.getValue());
        if (worldDraft() != world) {
            // The agent it was may have dropped how the other kind behaves.
            for (String field : BEHAVES) if (!chosen.has(field)) creationSettings.remove(field);
            toomanyagents.TooManyAgentsClientSettings.get().addSpawnDefaults(creationSettings);
            otherKind = destination(left).isBlank() ? null : left;
        }
        choices.picked();
        readCreationProject();
        catalogVersion++;
        loadingModels = false;
        models.load(new JsonObject());
        readExecution();
        behaviors = null;
        note("");
        rebuildWidgets();
    }

    /** Asks for a folder to work in, which becomes a project once the agent spawns, unless it is one already. */
    void chooseFolder() {
        if (sending || choosingFolder) return;
        choosingFolder = true;
        FolderDialog.choose("Project folder", AgentModels.text(newProject(), "folder")).thenAccept(path -> {
            choosingFolder = false;
            String folder = path == null ? "" : path.replaceAll("/+$", "");
            if (folder.isBlank()) return;
            var request = ProjectScreen.request("propose");
            request.addProperty("folder", folder);
            String before = offered ? "" : destination(creationSettings);
            access.projectCommand(request).whenComplete((proposed, failure) -> executeUi(() -> {
                // Something else picked meanwhile stands.
                if (sending || !before.equals(offered ? "" : destination(creationSettings))) return;
                if (failure != null) {
                    // The composer, which would say so, only shows once something is picked.
                    if (offered) Toasts.show("Could not use that folder", Errors.sentence(failure)); else fail(Errors.couldNot("use that folder", failure));
                    return;
                }
                String existing = AgentModels.text(proposed, "projectId");
                if (!existing.isBlank()) { selectProject(existing); return; }
                offered = false;
                var made = new JsonObject();
                made.addProperty("folder", folder);
                made.addProperty("name", AgentModels.text(proposed, "name"));
                var chosen = new JsonObject();
                chosen.addProperty("projectId", "");
                chosen.add("newProject", made);
                restart(chosen);
            }));
        });
    }

    /** Whether a new agent has a page showing what it can be. A station has already chosen. */
    private boolean paged() { return draft() && !composerOnly() && AgentModels.text(creationSettings, "stationId").isBlank(); }
    /** Whether that page shows now. */
    private boolean choosing() { return paged() && !sending && lines.isEmpty(); }

    private void selectProvider(String provider) {
        if (!draft() || sending || provider.equals(AgentModels.text(state, "providerId"))) return;
        for (String key : List.of("permissionMode","model","reasoningLevel","serviceTier","sessionOptions")) creationSettings.remove(key);
        creationSettings.remove("provider");
        creationSettings.addProperty("providerId", provider);
        models.model = ""; models.effort = ""; models.serviceTier = "default";
        models.load(new JsonObject());
        catalogVersion++;
        loadingModels = false;
        requestModels(() -> {});
    }

    private JsonObject selectedProvider() {
        for(var item:AgentModels.array(catalog,"providers")) {
            var info=item.getAsJsonObject();
            if(AgentModels.text(info,"id").equals(AgentModels.text(state,"providerId")))return info;
        }
        return AgentModels.provider(state);
    }

    private List<String> permissionModes() { return AgentModels.permissionModes(selectedProvider()); }

    // --- the agent's own options, such as Antigravity's Mode, beside BB's approvals

    /** A draft's from its model, with the ones last chosen for its provider; a started agent's as it reports them. */
    private List<JsonObject> agentOptions() {
        var result = new ArrayList<JsonObject>();
        for (var item : agentOptionRows()) if (item.isJsonObject()) result.add(item.getAsJsonObject());
        return result;
    }

    private JsonArray agentOptionRows() { return draft() ? models.sessionOptions() : AgentModels.array(transcript, "sessionOptions"); }

    /** A draft's choice, else what the agent takes at its next turn, else what it has. */
    private JsonElement agentOptionValue(JsonObject option) {
        var chosen = draft() ? AgentModels.object(creationSettings, "sessionOptions") : new JsonObject();
        if (chosen.has(AgentModels.text(option, "id"))) return chosen.get(AgentModels.text(option, "id"));
        var pending = option.get("pendingValue");
        return pending != null && !pending.isJsonNull() ? pending : option.get("value");
    }

    private static boolean booleanOption(JsonObject option) { return AgentModels.text(option, "type").equals("boolean"); }

    /** The chosen value of a list option, or an empty object. */
    private JsonObject chosenValue(JsonObject option) {
        var value = agentOptionValue(option);
        for (var item : AgentModels.array(option, "values"))
            if (value != null && value.isJsonPrimitive() && AgentModels.text(item.getAsJsonObject(), "id").equals(value.getAsString())) return item.getAsJsonObject();
        return new JsonObject();
    }

    private boolean agentOptionOn(JsonObject option) {
        var value = agentOptionValue(option);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    /** Each list option's choice and each switched on option's name, marked when the agent takes a change at its next turn. */
    private String agentOptionsLabel() {
        var parts = new ArrayList<String>();
        boolean pending = false;
        for (var option : agentOptions()) {
            if (booleanOption(option)) { if (agentOptionOn(option)) parts.add(AgentModels.text(option, "label")); }
            else {
                var chosen = chosenValue(option);
                parts.add(chosen.isEmpty() ? AgentModels.text(option, "label") : AgentModels.text(chosen, "label"));
            }
            var next = option.get("pendingValue");
            pending |= !draft() && next != null && !next.isJsonNull() && !next.equals(option.get("value"));
        }
        return (parts.isEmpty() ? "Options" : String.join(" - ", parts)) + (pending ? " *" : "");
    }

    /** Each option's values under its name, which a single list option doesn't need. Values are "option id, newline, value". */
    private List<Composer.Option> agentOptionChoices() {
        var all = agentOptions();
        var result = new ArrayList<Composer.Option>();
        for (var option : all) {
            String id = AgentModels.text(option, "id");
            if (all.size() > 1 || booleanOption(option)) result.add(Composer.Option.heading(AgentModels.text(option, "label"), 0, ""));
            if (booleanOption(option)) {
                boolean on = agentOptionOn(option), fixed = AgentModels.fixed(option);
                result.add(fixed && !on ? Composer.Option.disabled(id + "\ntrue", "On", false, AgentModels.FIXED) : new Composer.Option(id + "\ntrue", "On", 0, false, on));
                result.add(fixed && on ? Composer.Option.disabled(id + "\nfalse", "Off", false, AgentModels.FIXED) : new Composer.Option(id + "\nfalse", "Off", 0, false, !on));
            } else {
                String chosen = AgentModels.text(chosenValue(option), "id");
                for (var item : AgentModels.array(option, "values")) {
                    var value = item.getAsJsonObject();
                    String valueId = AgentModels.text(value, "id"), label = AgentModels.text(value, "label");
                    result.add(Composer.Option.described(id + "\n" + valueId, label.isBlank() ? valueId : label, valueId.equals(chosen), AgentModels.text(value, "description")));
                }
            }
        }
        return result;
    }

    /** A draft keeps the pick for its spawn, a started agent's changes at once, and either way its provider's new agents start with it. */
    private void chooseAgentOption(String choice) {
        int split = choice.indexOf('\n');
        String id = choice.substring(0, split), picked = choice.substring(split + 1);
        var option = agentOptions().stream().filter(row -> AgentModels.text(row, "id").equals(id)).findFirst().orElse(null);
        if (option == null) return;
        JsonElement value = booleanOption(option) ? new JsonPrimitive(Boolean.parseBoolean(picked)) : new JsonPrimitive(picked);
        var change = new JsonObject();
        change.add(id, value);
        if (draft()) {
            var chosen = AgentModels.object(creationSettings, "sessionOptions").deepCopy();
            chosen.add(id, value);
            creationSettings.add("sessionOptions", chosen);
            access.rememberAgentOptions(AgentModels.text(state, "providerId"), change).whenComplete((unused, failure) -> executeUi(() -> {
                if (failure != null) fail(Errors.couldNot("remember the agent's options", failure));
            }));
            return;
        }
        access.agentOptions(agentId, change).whenComplete((unused, failure) -> executeUi(() -> {
            if (failure != null) fail(Errors.couldNot("change the agent's options", failure));
            // Shows the change waiting for the next turn.
            nextTranscriptPoll = 0;
        }));
    }

    private void savePermission(String id) {
        if (draft()) creationSettings.addProperty("permissionMode", id);
        else permissionOverride = id;
        refreshButtons();
    }

    @Override public void tick() {
        // A host can hold a chat it had no room to lay out yet.
        if (controls == null) return;
        // The modern chat font setting changed while this chat was open.
        if (font != ChatFont.get(textPixels())) rebuildWidgets();
        if (draft()) readCreationProject();
        else if (preview == null) {
            state = access.snapshot(agentId);
            checkBody();
            readInventory();
            if (!executionEdited && !sending) {
                var execution = AgentModels.execution(state);
                if (!AgentModels.text(execution,"model").isBlank()) {
                    models.model = AgentModels.text(execution,"model");
                    models.effort = AgentModels.text(execution,"reasoningLevel");
                    models.serviceTier = AgentModels.text(execution,"serviceTier");
                }
            }
        }
        if (savingIdentity == 0 && controls != null && !controls.behaviorsOpen) behaviors = null;
        // A chat can open before its snapshot names the provider, loading another provider's models; reload for its own.
        String provider = AgentModels.text(state, "providerId");
        if (!draft() && !provider.isBlank() && models.available() && !provider.equals(catalogProvider)) {
            models.load(new JsonObject());
            nextModelRequest = 0;
        }
        // A restored chat can initialize before BB reconnects. Retry only the read-only catalog.
        if (!models.available() && backendAvailable() && System.currentTimeMillis() >= nextModelRequest)
            requestModels(() -> {});
        requestTranscript();
        requestEarlier();
        rebuildTranscript();
        if (feedbackUntil > 0 && System.currentTimeMillis() > feedbackUntil) note("");
        // A call starting or ending, or words heard on it, change what sits above and in the composer.
        var call = call();
        if (asking && (talkingHere() || !canTalk())) asking = false;
        String callLayout = callHeight() + "\n" + (call == null ? "" : call.agentId() + "\n" + controls.heardLines().size());
        if (!callLayout.equals(callLaidOut)) { callLaidOut = callLayout; refit(); }
        // No room lasts until there is, as a ghost then shows, or another mob is chosen. Room is looked for once a second, as the ghost does.
        if (noRoomFor != null && (!noRoomFor.equals(mob()) || minecraft.level != null && minecraft.level.getGameTime() % 20 == 0 && SpawnGhost.room(creationSettings))) note("");
        // The support card is off for now: this line opens it.
        // if (supportShown()) supportCard.tick(access, backendAvailable() && !showStop() && !hasDraft() && !sending);
        if (sideChat != null) sideChat.tick();
        if (restoredScroll >= 0 && (draft() || loadedSequence >= 0)) {
            scroll = restoredAtBottom ? maxScroll : Math.clamp(restoredScroll, 0, maxScroll);
            restoredScroll = -1;
            positionDisclosures();
        }
        refreshButtons();
    }

    /** The agent whose open chat was just archived, here or from the sidebar; ClientControls clears the selection and reopens the list. */
    public static volatile String archived;

    private boolean working() {
        return AgentOrder.working(state);
    }

    private String providerName(String id) {
        for (var item : AgentModels.array(catalog, "providers")) {
            var info = item.getAsJsonObject();
            if (AgentModels.text(info, "id").equals(id)) return AgentModels.text(info, "displayName");
        }
        String name = AgentModels.text(AgentModels.provider(state), "displayName");
        return name.isBlank() ? id : name;
    }

    private void refreshButtons() {
        // The next message can be written while the last is on its way.
        if (composer != null) composer.active = availableHere() && (!sending || leaving != null);
    }

    private boolean canSend() {
        boolean ready = availableHere() && backendAvailable() && !sending && !stopping && !importingImages && hasDraft() && (side != null || !models.model.isBlank());
        if (draft()) ready &= !loadingModels && models.available() && !agentName().isBlank() && !mob().isBlank()
            && (folderSettled() || !AgentModels.text(creationSettings, "projectId").isBlank());
        return ready;
    }

    private boolean showStop() { return !draft() && !hasDraft() && (working() || actionWorking() || AgentModels.flag(state, "scriptRunning") || AgentModels.flag(state, "idleRunning")); }
    private boolean canStop() { return availableHere() && backendAvailable() && !sending && !stopping && showStop(); }

    private boolean activeAgent() {
        return !isRemoved() && !isArchived();
    }

    private boolean isArchived() { return AgentModels.text(state, "conversation").equals("archived"); }
    private boolean isRemoved() { return AgentModels.text(state, "bodyState").equals("removed"); }

    private void send() {
        if (!canSend()) {
            if (draft() && !folderSettled() && AgentModels.text(creationSettings, "projectId").isBlank() && hasDraft()) fail("Choose a project first.");
            return;
        }
        if (draft() && !SpawnGhost.room(creationSettings)) {
            String mob = Composer.mobLabel(mob()).toLowerCase(java.util.Locale.ROOT);
            fail("There's no room here for " + ("aeiou".indexOf(mob.charAt(0)) < 0 ? "a " : "an ") + mob + ".");
            noRoomFor = mob();
            return;
        }
        String message = draft;
        var attachments = List.copyOf(images());
        String model = models.model, effort = models.effort, tier = models.serviceTier;
        boolean steer = steering();
        // Read while the composer still holds the message and its mentions.
        var outgoing = mentions().outgoing(message);
        var row = outgoing.deepCopy();
        row.addProperty("id", "leaving");
        row.addProperty("kind", "conversation");
        row.addProperty("role", "user");
        leaving = new Leaving(message, mentions().save(), !draft() && working() && !steer ? null : row, continues() ? null : lastUserRow(), false);
        sending = true;
        note(draft() ? "Creating agent…" : working() ? steer ? "Steering…" : "Queuing…" : "Sending…");
        controls.close();
        draft = "";
        if (composer != null) composer.setValue("");
        transcriptKey = "";
        rebuildTranscript();
        scroll = maxScroll;
        refreshButtons();
        if (draft()) {
            var creation = settings();
            creation.addProperty("name", AgentModels.text(creation, "name").trim());
            creation.remove("initialTask");
            spawn.apply(creation).whenComplete((id, failure) -> executeUi(() -> {
                if (failure != null) {
                    sending = false;
                    // A second send for a placed ghost that is already becoming its agent changes nothing.
                    unsent("create the agent", Errors.cause(failure) instanceof SpawnGhost.Taken ? null : failure);
                    refreshButtons();
                    return;
                }
                // Retain this identity even if delivery fails: Send must never spawn twice.
                agentId = id;
                state = access.snapshot(id);
                loadedSequence = -1;
                transcriptKey = "";
                note("Sending…");
                rebuildWidgets();
                if (created != null) created.accept(id);
                deliver(outgoing, model, effort, tier, attachments, steer);
            }));
        } else deliver(outgoing, model, effort, tier, attachments, steer);
        // Over the world the composer gets out of the way at once, unless the message was already turned away.
        if (leaving != null) sentFromOverlay();
    }

    /** The player's latest message that the conversation shows, or blank. */
    private String lastUserRow() {
        var rows = AgentModels.array(transcript, "rows");
        for (int i = rows.size() - 1; i >= 0; i--) {
            var row = rows.get(i).getAsJsonObject();
            if (playerMessage(row)) return AgentModels.text(row, "id");
        }
        return "";
    }

    /** A message from the player, or one sent as theirs such as another agent's, and not a note from the game. */
    private static boolean playerMessage(JsonObject row) {
        return ChatTimeline.kind(row).equals("conversation") && AgentModels.text(row, "role").equals("user")
            && !ChatTimeline.fromGame(AgentModels.text(row, "text"));
    }

    /** The message on its way couldn't go: it returns to the composer, ahead of anything written since, under why, if failure says. */
    private void unsent(String action, Throwable failure) {
        String why = failure == null ? "" : Errors.couldNot(action, failure);
        var back = leaving;
        leaving = null;
        transcriptKey = "";
        if (back != null) {
            String before = back.text().isBlank() || draft.isBlank() ? back.text() : back.text() + "\n";
            String text = before + draft;
            // Mentions written since move along with their text.
            var placed = back.mentions().deepCopy();
            for (var item : mentions().save()) {
                var mention = item.getAsJsonObject();
                mention.addProperty("start", mention.get("start").getAsInt() + before.length());
                mention.addProperty("end", mention.get("end").getAsInt() + before.length());
                placed.add(mention);
            }
            mentions().restore(text, placed);
            draft = text;
            if (composer != null) composer.setValue(text);
        }
        fail(why);
        // Away from this chat, the failure shows as a toast.
        if (failure != null && side == null && !InventoryAgents.showing(this)) Toasts.show("Could not " + action, Errors.reasonOr(failure, ""));
    }

    /** Whether a message to a working agent steers it: BB's setting, the other way while the agent key is held. BB's side chat always queues. */
    private boolean steering() { return side == null && steerOnEnter != Composer.keys(); }

    private void deliver(JsonObject outgoing, String model, String effort, String tier, List<String> attachments, boolean steer) {
        var request = new JsonObject();
        request.addProperty("text", AgentModels.text(outgoing, "text"));
        request.add("mentions", outgoing.get("mentions"));
        if (side == null) {
            request.addProperty("model", model);
            request.addProperty("reasoningLevel", effort);
            request.addProperty("serviceTier", tier);
            request.addProperty("permissionMode", AgentModels.text(settings(), "permissionMode"));
        }
        request.addProperty("delivery", steer ? "steer-if-active" : "queue");
        var images = new com.google.gson.JsonArray();
        attachments.forEach(images::add);
        request.add("images", images);
        dismissForReply().thenCompose(unused -> access.send(agentId, request)).whenComplete((unused, failure) -> executeUi(() -> {
            sending = false;
            if (failure != null) unsent("send", failure);
            else {
                // Its place in the transcript holds until the conversation is read with it in.
                if (leaving != null) leaving = leaving.row() == null ? null : new Leaving(leaving.text(), leaving.mentions(), leaving.row(), leaving.after(), true);
                nextTranscriptPoll = 0;
                images().removeAll(attachments);
                CompletableFuture.runAsync(() -> ChatAttachments.removeCopies(attachments));
                permissionOverride = null;
                executionEdited = false;
                transcriptKey = "";
                note("");
                rebuildTranscript();
                scroll = maxScroll;
            }
            refreshButtons();
        }));
    }

    private void steerQueued(String messageId) {
        if(sending||stopping)return;
        if (preview != null) {
            // It joins the running turn as the user's steer.
            var message = queued(messageId);
            AgentModels.queuedMessages(state).remove(message);
            var row = new JsonObject();
            row.addProperty("id", messageId);
            row.addProperty("kind", "conversation");
            row.addProperty("role", "user");
            var text = new StringBuilder();
            for (var item : AgentModels.array(message, "content"))
                if (AgentModels.text(item.getAsJsonObject(), "type").equals("text")) text.append(AgentModels.text(item.getAsJsonObject(), "text"));
            row.addProperty("text", text.toString());
            var request = new JsonObject();
            request.addProperty("kind", "steer");
            request.addProperty("status", "pending");
            row.add("turnRequest", request);
            AgentModels.array(transcript, "rows").add(row);
            transcriptKey = "";
            return;
        }
        sending=true;
        note("Steering…");
        refreshButtons();
        finish("steer", access.steerQueued(agentId,messageId),()->sending=false);
    }

    private void interrupt() {
        if (!canStop()) return;
        stopping = true;
        note("Stopping…");
        refreshButtons();
        finish("stop", access.interrupt(agentId), () -> stopping = false);
    }

    /** How many blocks the agent's latest turn changed, which Undo puts back. */
    private int undoable() { return state.has("undoable") ? state.get("undoable").getAsInt() : 0; }
    private static String blocks(int count) { return count + (count == 1 ? " block" : " blocks"); }

    // Armed long enough to read the warning and click again; then the row goes back to how it was.
    private static boolean armed(long at) { return System.currentTimeMillis() - at < 10_000; }
    // A double click arms but doesn't confirm.
    private static boolean confirmable(long at) { return armed(at) && System.currentTimeMillis() - at > 400; }

    /** Archives the agent and its BB thread, as the sidebar does; it can be restored from Search or Mod settings. */
    private void archive() {
        if (archiving) return;
        archiveArmedAt = 0;
        archiving = true;
        access.archiveConversation(agentId, true).whenComplete((unused, failure) -> executeUi(() -> {
            archiving = false;
            if (failure != null) fail(Errors.couldNot("archive", failure));
            // ClientControls clears the selection and closes the chat.
            else archived = agentId;
        }));
    }

    private void undo() {
        if (undoing) return;
        undoArmedAt = 0;
        undoing = true;
        access.undo(agentId).whenComplete((result, failure) -> executeUi(() -> {
            undoing = false;
            if (failure != null) fail(Errors.couldNot("undo", failure));
            else if (minecraft != null && minecraft.player != null) {
                int left = result.get("left").getAsInt(), waiting = result.has("waiting") ? result.get("waiting").getAsInt() : 0;
                toomanyagents.Compat.tell(minecraft.player, Component.literal("Put back " + blocks(result.get("undone").getAsInt())
                    + (left > 0 ? ", leaving " + blocks(left) + " changed since" : "") + "."
                    + (waiting > 0 ? " " + blocks(waiting) + " too far away to change. Undo again from nearer." : "")), true);
            }
            refreshButtons();
        }));
    }

    private void readInventory() {
        long now = System.currentTimeMillis();
        if (!hasMinecraftInventory() || composerOnly() || !details.showsInventory() || carriedLoading || now < nextCarriedRead) return;
        carriedLoading = true;
        nextCarriedRead = now + 1000;
        access.inventory(agentId).whenComplete((inventory, failure) -> executeUi(() -> {
            carriedLoading = false;
            carried = failure == null ? ChatDetails.Carried.of(inventory) : ChatDetails.Carried.unread(Errors.reasonOr(failure, "Couldn't read the inventory."));
        }));
    }

    public void inventoryResult(CompletableFuture<Void> operation) { finish("open the inventory", operation, () -> {}); }

    private boolean hasMinecraftInventory() {
        return !draft() && availableHere() && state.has("minecraftAccess") && state.get("minecraftAccess").getAsBoolean();
    }

    private void finish(String action, CompletableFuture<Void> operation, Runnable complete) {
        operation.whenComplete((unused, failure) -> executeUi(() -> {
            complete.run();
            if (failure == null) note(""); else fail(Errors.couldNot(action, failure));
            refreshButtons();
        }));
    }

    private void requestTranscript() {
        if (draft() || !backendAvailable() || AgentModels.text(state,"threadId").isBlank()) return;
        long now=System.currentTimeMillis();
        if(working() || leaving!=null) busyAt=now;
        // A conversation with nothing going on for a few seconds, enough for the last of a turn to arrive, is read less often.
        if(transcriptLoading || now<nextTranscriptPoll+(now-busyAt<5_000?0:2_250)) return;
        transcriptLoading=true; nextTranscriptPoll=now+750;
        String thread = AgentModels.text(state, "threadId");
        if (!thread.equals(transcriptThread)) {
            transcriptThread = thread;
            transcriptTag = "";
            transcript = new JsonObject();
            earlier = new JsonArray();
            earlierCursor = null;
        }
        var query=new JsonObject();
        if (!transcriptTag.isBlank()) query.addProperty("afterTag", transcriptTag);
        query.addProperty("segmentLimit", "40");
        // BB had the message on its way before this read began, so the read shows it.
        var arrived = leaving != null && leaving.delivered() ? leaving : null;
        access.transcript(agentId,query).whenComplete((result,failure)->executeUi(()->{
            transcriptLoading=false;
            if(!thread.equals(AgentModels.text(state, "threadId")))return;
            if(failure==null && arrived!=null && leaving==arrived){leaving=null;transcriptKey="";}
            // Shown only while nothing has loaded; a later poll that fails is tried again in a moment.
            if(failure!=null){
                if(historyError.isBlank())historyError=Errors.couldNot("load this conversation",failure);
                nextTranscriptPoll=System.currentTimeMillis()+2000;
                return;
            }
            historyError="";
            boolean delta = result.has("delta");
            if (delta) deltaTranscriptReads++; else fullTranscriptReads++;
            String tag = AgentModels.text(result, "tag");
            if (!transcriptTag.isBlank() && transcriptTag.equals(tag)) {
                unchangedTranscriptReads++;
                return;
            }
            JsonObject next = result;
            if (delta) {
                try { next = ChatTimeline.applyDelta(transcript, result); }
                catch (RuntimeException invalidPatch) { next = null; }
                if (next == null) {
                    transcriptTag = "";
                    transcriptResets++;
                    nextTranscriptPoll = 0;
                    return;
                }
            }
            keepEarlier(next);
            transcript=next;transcriptTag=tag;loadedSequence=number(next,"maxSeq");
            // A read that began before BB answered can already show the message.
            if(leaving!=null && leaving.after()!=null && !lastUserRow().isEmpty() && !lastUserRow().equals(leaving.after()))leaving=null;
            transcriptKey="";rebuildTranscript();
        }));
    }

    /** BB pages history from the latest turn back; the next page to load sits before the oldest row shown. */
    private JsonObject olderCursor() {
        return earlierCursor != null ? earlierCursor : AgentModels.object(AgentModels.object(transcript, "timelinePage"), "olderCursor");
    }

    /** When the live page moves on to a newer turn, keep the rows it leaves behind so nothing shown disappears. */
    private void keepEarlier(JsonObject next) {
        var nextCursor = AgentModels.object(AgentModels.object(next, "timelinePage"), "olderCursor");
        long start = number(nextCursor, "anchorSeq");
        var live = new java.util.HashSet<String>();
        for (var row : AgentModels.array(next, "rows")) live.add(AgentModels.text(row.getAsJsonObject(), "id"));
        var kept = new JsonArray();
        for (var rows : List.of(earlier, AgentModels.array(transcript, "rows")))
            for (var value : rows) {
                var row = value.getAsJsonObject();
                if (number(row, "sourceSeqStart") < start && !live.contains(AgentModels.text(row, "id"))) kept.add(row);
            }
        // A page that reaches back past the loaded history makes it redundant.
        if (nextCursor.isEmpty() || earlierCursor != null && start < number(earlierCursor, "anchorSeq")) earlierCursor = null;
        else if (earlierCursor == null && !kept.isEmpty()) earlierCursor = olderCursor().deepCopy();
        earlier = kept;
    }

    /** Loads the page before the oldest row once the reader is within a screen of the top. */
    private void requestEarlier() {
        var cursor = olderCursor();
        long now = System.currentTimeMillis();
        if (preview != null || loadingEarlier || cursor.isEmpty() || now < nextEarlierRequest
            || scroll > transcriptBottom - transcriptTop) return;
        loadingEarlier = true;
        String thread = transcriptThread, anchor = AgentModels.text(cursor, "anchorSeq");
        var query = new JsonObject();
        query.addProperty("segmentLimit", "40");
        query.addProperty("beforeAnchorSeq", anchor);
        query.add("beforeAnchorId", cursor.get("anchorId"));
        access.transcript(agentId, query).whenComplete((result, failure) -> executeUi(() -> {
            loadingEarlier = false;
            if (!thread.equals(transcriptThread) || !anchor.equals(AgentModels.text(olderCursor(), "anchorSeq"))) return;
            // The top of the transcript says it is loading them; this is tried again in a moment.
            if (failure != null) {
                if (!earlierFailed) LOG.warn("Could not load earlier messages", failure);
                earlierFailed = true;
                nextEarlierRequest = System.currentTimeMillis() + 2000;
                return;
            }
            earlierFailed = false;
            var shown = new java.util.HashSet<String>();
            for (var rows : List.of(earlier, AgentModels.array(transcript, "rows")))
                for (var row : rows) shown.add(AgentModels.text(row.getAsJsonObject(), "id"));
            var rows = new JsonArray();
            for (var row : AgentModels.array(result, "rows"))
                if (!shown.contains(AgentModels.text(row.getAsJsonObject(), "id"))) rows.add(row);
            rows.addAll(earlier);
            earlier = rows;
            earlierCursor = AgentModels.object(AgentModels.object(result, "timelinePage"), "olderCursor").deepCopy();
            keepFromBottom = maxScroll - scroll;
            transcriptKey = ""; rebuildTranscript();
        }));
    }

    private void disclosure(String label,Runnable action) { disclosure(label,action,0); }

    /** Lit while pointed at, or focused from the keyboard: a row clicked keeps focus but not its hover look, on every version. */
    private boolean lit(AbstractWidget widget) { return widget.isHovered() || widget.isFocused() && minecraft.getLastInputType().isKeyboard(); }

    private void disclosure(String label,Runnable action,int inset) {
        int line=lines.size();
        int labelWidth=Math.min(font.width(label),contentWidth-24-inset);
        // Keep native keyboard and narration support, with text-only rendering.
        var button=addWidget(new Button(left+8+inset,0,labelWidth,LINE_HEIGHT,
            Component.literal(label),b->action.run(),narration->narration.get()) {
            //? if >=26.1 {
            @Override protected void extractContents(GuiGraphicsExtractor graphics/*? if <26.4 {*//*,int mouseX,int mouseY,float partialTick*//*?}*/) {
            //?} else
            //@Override protected void renderWidget(GuiGraphicsExtractor graphics,int mouseX,int mouseY,float partialTick) {
                int color=lit(this)?0xFFEEEEEE:0xFF999999;
                graphics.text(font,font.plainSubstrByWidth(getMessage().getString(),getWidth()),getX(),getY(),color, ChatFont.shadow(font));
            }
        });
        disclosures.add(new Disclosure(button,line));
        lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
    }

    private void drawShimmer(GuiGraphicsExtractor graphics,String text,int x,int y,boolean highlighted) {
        // Move a three-character highlight one character at a time.
        int length=text.codePointCount(0,text.length());
        int center=(int)((net.minecraft.util.Util.getMillis()/100)%(length+4))-2;
        var shimmer=Component.empty();
        int index=0,base=highlighted?190:153;
        for(int offset=0;offset<text.length();) {
            int next=offset+Character.charCount(text.codePointAt(offset));
            String glyph=text.substring(offset,next);
            int distance=Math.abs(index-center);
            int shade=distance==0?245:distance==1?(base+245)/2:base;
            int tint=(shade<<16)|(shade<<8)|shade;
            shimmer.append(Component.literal(glyph).withStyle(style->style.withColor(tint)));
            index++;
            offset=next;
        }
        graphics.text(font,shimmer,x,y,0xFF999999, ChatFont.shadow(font));
    }

    private void paragraph(String text,int color,long replyVersion,int inset) {
        paragraph(text,color,replyVersion,inset,contentWidth-24-inset);
    }

    private void paragraph(String raw,int color,long replyVersion,int inset,int wrapWidth) {
        String text=ChatFont.shown(lineBreaks(raw));
        font.getSplitter().splitLines(text,wrapWidth,net.minecraft.network.chat.Style.EMPTY,true,(style,start,end)-> {
            String copy=text.substring(start,end);
            String visible=copy.endsWith("\n") || copy.endsWith(" ")?copy.substring(0,copy.length()-1):copy;
            lines.add(new Line(Component.literal(visible).withStyle(style).getVisualOrderText(),color,end==text.length()?replyVersion:0,inset,
                end==text.length() && !copy.endsWith("\n")?copy+"\n":copy));
        });
    }

    /** Windows output ends its lines with \r\n, and Minecraft draws a \r as a glyph rather than breaking there. */
    private static String lineBreaks(String text) { return text.indexOf('\r') < 0 ? text : text.replace("\r\n", "\n").replace('\r', '\n'); }

    private void markdown(String text, int color, long replyVersion, int inset, int wrapWidth) {
        var key = new LayoutKey(font, textPixels(), text, wrapWidth, maxImageHeight(), chatImages.layoutVersion());
        // Taken rather than shared, since its panels keep their own scroll: the same text twice gets a layout each.
        var layout = lastLayouts.remove(key);
        if (layout == null) layout = ChatMarkdown.layout(font, key.pixels(), text, wrapWidth, chatImages, key.maxImageHeight());
        layouts.put(key, layout);
        appendMarkdown(layout,color,replyVersion,inset);
    }

    private void appendMarkdown(ChatMarkdown.Layout layout,int color,long replyVersion,int inset) {
        int first = lines.size();
        for (int i = 0; i < layout.rows().size(); i++) {
            var row = layout.rows().get(i);
            lines.add(new Line(row.text(), color, i == layout.rows().size() - 1 ? replyVersion : 0,
                inset + row.inset(), row.copyText(), row));
        }
        for (var panel : layout.panels()) richPanels.add(new RichPanel(panel, first, inset));
        for (var media : layout.media()) richMedia.add(new RichMedia(media, first, inset));
    }

    private void attachments(JsonObject row,int inset,int width) {
        var attachments=AgentModels.object(row,"attachments");
        var sources=new java.util.LinkedHashSet<String>();
        for(String key:List.of("imageUrls","localImagePaths"))for(var value:AgentModels.array(attachments,key))
            if(value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())sources.add(value.getAsString());
        for(String source:sources) appendMarkdown(ChatMarkdown.image(font,source,"Attached image",width,chatImages,maxImageHeight()),0xEEEEEE,0,inset);
        for(var value:AgentModels.array(attachments,"localFilePaths")) {
            String path=value.getAsString();
            var component=Component.literal("↗ "+path).withStyle(style->ChatMarkdown.link(style.withColor(0x96C9DB).withUnderlined(true),path));
            for(var line:font.split(component,width))lines.add(new Line(line,0x96C9DB,0,inset));
        }
        if(sources.isEmpty() && attachmentCount(row)>0 && AgentModels.array(attachments,"localFilePaths").isEmpty())
            paragraph(attachmentCount(row)==1?"Attachment unavailable":attachmentCount(row)+" attachments unavailable",0xAAAAAA,0,inset,width);
    }

    /** What an opened row shows: the command and its output, the diff, the steps, or the subagent's own work. */
    private void rowBody(JsonObject row, int inset, boolean scopeActive) {
        int width = contentWidth - 24 - inset;
        String id = AgentModels.text(row, "id");
        switch (ChatTimeline.kind(row)) {
            case "step-summary", "bundle-summary" -> {
                for (var child : ChatTimeline.children(row)) timelineRow(child, inset, false, false, true, false);
                return;
            }
            case "system" -> {
                paragraph(AgentModels.text(row, "detail"), DETAIL, 0, inset, width);
                gap();
                return;
            }
            default -> {}
        }
        var presentation = AgentModels.object(row, "presentation");
        String detail = AgentModels.text(presentation, "detail"), output = AgentModels.text(row, "output");
        switch (ChatTimeline.workKind(row)) {
            case "delegation" -> {
                boolean pending = ChatTimeline.status(row).equals("pending");
                var children = AgentModels.array(row, "childRows");
                if (!children.isEmpty()) timelineRows(children, !pending, scopeActive && pending, inset, false);
                else if (!output.isBlank()) markdown(output, DETAIL, 0, inset, width);
                return;
            }
            case "image-view", "image-generation" -> {
                String path = AgentModels.text(row, "path"), error = AgentModels.text(row, "error");
                if (!path.isBlank() && error.isBlank())
                    appendMarkdown(ChatMarkdown.image(font, path, ChatTimeline.fileName(path), width, chatImages, maxImageHeight()), 0xEEEEEE, 0, inset);
                else if (!error.isBlank()) paragraph(error, DETAIL, 0, inset, width);
            }
            case "file-change" -> {
                var change = AgentModels.object(row, "change");
                String stderr = AgentModels.text(row, "stderr"), diff = AgentModels.text(change, "diff");
                String moved = AgentModels.text(change, "movePath");
                paragraph(AgentModels.text(change, "path") + (moved.isEmpty() ? "" : " → " + moved), TIMELINE_PAST, 0, inset, width);
                if (!stderr.isBlank()) paragraph(stderr, ChatTimeline.REMOVED, 0, inset, width);
                if (!diff.isBlank()) pagedOutput(id, diff, inset, width, true);
            }
            case "command" -> {
                paragraph("$ " + AgentModels.text(row, "command"), TIMELINE, 0, inset, width);
                if (!output.isEmpty()) pagedOutput(id, output, inset, width, false);
                var exit = row.get("exitCode");
                if (exit != null && exit.isJsonPrimitive() && exit.getAsInt() != 0)
                    paragraph("exit code " + exit.getAsInt(), ChatTimeline.REMOVED, 0, inset, width);
                outputPreview(row, inset, width);
            }
            case "tool" -> {
                if (!detail.isBlank()) markdown(detail, DETAIL, 0, inset, width);
                var args = AgentModels.object(row, "toolArgs");
                paragraph(AgentModels.text(row, "toolName"), TIMELINE, 0, inset, width);
                if (!args.isEmpty()) paragraph(PRETTY.toJson(args), TIMELINE_PAST, 0, inset, width);
                if (!output.isEmpty()) pagedOutput(id, output, inset, width, false);
                outputPreview(row, inset, width);
            }
            case "plan-steps" -> {
                for (var value : AgentModels.array(row, "steps")) {
                    var step = value.getAsJsonObject();
                    String status = AgentModels.text(step, "status");
                    paragraph((status.equals("completed") ? "✓ " : status.equals("active") ? "→ " : "- ") + AgentModels.text(step, "step"),
                        status.equals("active") ? TIMELINE : DETAIL, 0, inset, width);
                }
                String explanation = AgentModels.text(row, "explanation");
                if (!explanation.isBlank()) paragraph(explanation, TIMELINE_PAST, 0, inset, width);
            }
            case "question" -> {
                for (var value : AgentModels.array(row, "questions")) {
                    var question = value.getAsJsonObject();
                    paragraph(AgentModels.text(question, "prompt"), DETAIL, 0, inset, width);
                    String answer = ChatTimeline.answerSummary(row, question);
                    if (!answer.isEmpty()) paragraph(answer, TIMELINE_HOVER, 0, inset, width);
                }
            }
            case "workflow" -> {
                if (!detail.isBlank()) markdown(detail, DETAIL, 0, inset, width);
                String summary = AgentModels.text(row, "summary"), error = AgentModels.text(row, "error");
                if (!summary.isBlank()) markdown(summary, DETAIL, 0, inset, width);
                if (!error.isBlank()) paragraph(error, ChatTimeline.REMOVED, 0, inset, width);
                if (detail.isBlank() && summary.isBlank() && error.isBlank()) pagedOutput(id, workDetail(row), inset, width, false);
            }
            case "form", "extension" -> markdown(detail, DETAIL, 0, inset, width);
            default -> pagedOutput(id, workDetail(row), inset, width, false);
        }
        gap();
    }

    /** Long output reads a page at a time; a diff colors what it added and removed. */
    private void pagedOutput(String id, String raw, int inset, int width, boolean diff) {
        String text = lineBreaks(raw);
        int page = 8000, offset = Math.clamp(outputOffsets.getOrDefault(id, 0), 0, Math.max(0, text.length() - 1));
        if (offset > 0) disclosure("↑ Previous output", () -> changeExpansion(() -> outputOffsets.put(id, Math.max(0, offset - page))), inset);
        String shown = text.substring(offset, Math.min(text.length(), offset + page));
        if (!diff) paragraph(shown, DETAIL, 0, inset, width);
        else for (String line : shown.split("\n", -1)) {
            if (line.startsWith("+++ ") || line.startsWith("--- ") || line.startsWith("diff --git ") || line.startsWith("index ")) continue;
            int color = line.startsWith("+") ? ChatTimeline.ADDED : line.startsWith("-") ? ChatTimeline.REMOVED : line.startsWith("@@") ? 0x6F8FA8 : DETAIL;
            paragraph(line.isEmpty() ? " " : line, color, 0, inset, width);
        }
        if (offset + page < text.length()) disclosure("↓ More output", () -> changeExpansion(() -> outputOffsets.put(id, offset + page)), inset);
    }

    /** BB sends long output as a preview; the rest stays in BB. */
    private void outputPreview(JsonObject row, int inset, int width) {
        var preview = AgentModels.object(row, "outputPreview");
        long total = number(preview, "totalChars");
        if (preview.isEmpty() || total <= AgentModels.text(row, "output").length()) return;
        paragraph(String.format("Preview of %,d characters. Open the agent in BB for the rest.", total), TIMELINE_PAST, 0, inset, width);
    }

    private static String workDetail(JsonObject row) {
        var parts = new ArrayList<String>();
        for (String key : new String[]{"command", "cwd", "path", "query", "url", "prompt", "description", "text", "detail", "output", "stdout", "stderr", "error", "summary", "explanation"}) {
            String text = AgentModels.text(row, key);
            if (!text.isBlank()) parts.add(text);
        }
        String presentation = AgentModels.text(AgentModels.object(row, "presentation"), "detail");
        if (!presentation.isBlank()) parts.add(presentation);
        for (String key : new String[]{"toolArgs", "change", "steps", "payload", "answers"})
            if (row.has(key) && !row.get(key).isJsonNull()) parts.add(PRETTY.toJson(row.get(key)));
        return String.join("\n\n", parts);
    }

    private static int attachmentCount(JsonObject row) {
        var attachments = AgentModels.object(row, "attachments");
        return (int)(number(attachments,"webImages") + number(attachments,"localImages") + number(attachments,"localFiles"));
    }

    private static final java.util.regex.Pattern SENDER=java.util.regex.Pattern.compile("^\\[bb message from thread:([^;\\]\\s]+)(?:;[^\\]]*)?\\]\\s*");

    // BB marks a message from another agent with its thread; show that agent as a mention, as BB does.
    private String senderMention(String text) {
        var match=SENDER.matcher(text);
        if(!match.find()) return text;
        String thread=match.group(1),name="Agent";
        for(var agent:access.list())
            if(agent.isJsonObject() && AgentModels.text(agent.getAsJsonObject(),"threadId").equals(thread)) name=AgentModels.text(agent.getAsJsonObject(),"name");
        return "[@"+name.replaceAll("([\\\\\\[\\]`*_<>])","\\\\$1")+"](<"+ComposerMentions.SCHEME+"@thread:"+thread+">) "+text.substring(match.end());
    }

    // What agents are told around their player's words and other agents', as AgentMentions.given and AgentService.told word it:
    // the player sees what was said, and who said it without its id.
    private static final java.util.regex.Pattern TOGETHER=java.util.regex.Pattern.compile("^Your player said this to you and also to the agents? .+?, who will answer separately: ");
    private static final java.util.regex.Pattern AGENT_ID=java.util.regex.Pattern.compile("^([\\p{L}\\p{N} _'-]{1,32}) \\(agent [0-9a-f-]{36}\\)(?= (?:answers|says): )");

    private void userMessage(JsonObject row) {
        String text=AGENT_ID.matcher(TOGETHER.matcher(AgentModels.text(row,"text")).replaceFirst("")).replaceFirst("$1");
        String systemText=text.stripLeading();
        String systemPrefix="[bb system]";
        if(systemText.startsWith(systemPrefix) && (systemText.length()==systemPrefix.length()
            || Character.isWhitespace(systemText.charAt(systemPrefix.length())))) {
            String id=AgentModels.text(row,"id");
            boolean open=expanded(id,false);
            disclosure((open?"▾ ":"▸ ")+"BB system",()->toggle(id,open));
            if(open) {
                markdown(systemText.substring(systemPrefix.length()).stripLeading(),0xAAAAAA,0,12,contentWidth-36);
                if(attachmentCount(row)>0)attachments(row,12,contentWidth-36);
            }
            lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
            return;
        }
        String error=notSent(row);
        int attachments=attachmentCount(row);
        int maxWidth=Math.max(40,(contentWidth-40)*3/4);
        int textWidth=Math.min(maxWidth,100);
        String shown=senderMention(ComposerMentions.markdown(text,AgentModels.array(row,"mentions")));
        // Measure mentions as they are shown.
        for(var line:font.split(Component.literal(shown.replaceAll("\\[(.*?)\\]\\(<"+ComposerMentions.SCHEME+"[^>]*>\\)","$1")),maxWidth))textWidth=Math.max(textWidth,font.width(line));
        if(!error.isEmpty() || attachments>0)textWidth=maxWidth;
        int bubbleWidth=textWidth+16,inset=contentWidth-24-bubbleWidth;
        if(!text.isBlank() || !error.isEmpty() || attachments>0) {
            int firstLine=lines.size();
            lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
            markdown(shown,0xEEEEEE,0,inset+8,textWidth);
            if(!error.isEmpty())paragraph(error,0xFFAAAA,0,inset+8,textWidth);
            if(attachments>0)attachments(row,inset+8,textWidth);
            lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
            messageBubbles.add(new MessageBubble(firstLine,lines.size(),inset,bubbleWidth));
            lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
            if(!text.isBlank())messageActions.add(new MessageActions(firstLine,lines.size()-1,inset+bubbleWidth,true,text.strip(),false));
            return;
        }
        lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
    }

    // The reply that reading the chat marks as read, set as the transcript is laid out.
    private String lastReply="";
    private String lastReplyId() {
        String id="";
        for(var value:AgentModels.array(transcript,"rows")) {
            var row=value.getAsJsonObject();
            if(AgentModels.text(row,"role").equals("assistant") && !doneReplies.contains(AgentModels.text(row,"id")))id=AgentModels.text(row,"id");
        }
        return id;
    }

    private static final java.util.regex.Pattern DONE=java.util.regex.Pattern.compile("\\W*done\\W*",java.util.regex.Pattern.CASE_INSENSITIVE|java.util.regex.Pattern.UNICODE_CHARACTER_CLASS);
    // The bare "done" replies left out of the transcript.
    private Set<String> doneReplies=Set.of();

    /**
     * The bare "done" an agent answers a Keep going nudge with, as Minecraft's chat leaves it out: a reply in a turn
     * that shows no message. A turn that may have begun before the loaded rows keeps its reply until they load.
     */
    private Set<String> doneReplies(JsonArray rows) {
        var asked=new java.util.HashSet<String>();
        String cut="";
        // An agent's first message has no turn of its own: the turn that follows it is the one it asked for.
        boolean first=false;
        for(var value:rows) {
            var row=value.getAsJsonObject();
            String turn=AgentModels.text(row,"turnId");
            if(playerMessage(row)) { asked.add(turn); first=turn.isEmpty(); }
            else if(first && !turn.isEmpty()) { asked.add(turn); first=false; }
            if(cut.isEmpty() && !olderCursor().isEmpty())cut=turn;
        }
        var result=new java.util.HashSet<String>();
        for(var value:rows) {
            var row=value.getAsJsonObject();
            String turn=AgentModels.text(row,"turnId");
            if(ChatTimeline.kind(row).equals("conversation") && AgentModels.text(row,"role").equals("assistant") && !turn.isEmpty()
                && !turn.equals(cut) && !asked.contains(turn) && DONE.matcher(AgentModels.text(row,"text")).matches()) result.add(AgentModels.text(row,"id"));
        }
        return result;
    }

    private void conversationRow(JsonObject row,int inset) {
        gap();
        int first=lines.size();
        long seq=row.has("sourceSeqEnd")?number(row,"sourceSeqEnd"):-1;
        if(AgentModels.text(row,"role").equals("user") && ChatTimeline.fromGame(AgentModels.text(row,"text"))) { gameNote(row,inset); return; }
        if(AgentModels.text(row,"role").equals("user")) { userMessage(row); messageSpans.add(new MessageSpan(first,lines.size(),seq)); return; }
        // Collapsed activity and off-page replies are never marked as read.
        long reply=inset==0 && AgentModels.text(row,"id").equals(lastReply)
            && !(row.has("truncated")&&row.get("truncated").getAsBoolean())?number(state,"latestAttentionAt"):0;
        String text=AgentModels.text(row,"text");
        markdown(text,0xEEEEEE,reply,inset,contentWidth-24-inset);
        String notSent=notSent(row);
        if(!notSent.isEmpty())paragraph(notSent,0xFFAAAA,0,inset);
        if(attachmentCount(row)>0)attachments(row,inset,contentWidth-24-inset);
        messageSpans.add(new MessageSpan(first,lines.size(),seq));
        lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
        if(!text.isBlank())messageActions.add(new MessageActions(first,lines.size()-1,inset,false,text.strip(),
            side!=null && AgentModels.text(row,"role").equals("assistant")));
    }

    /** A note from the game: a dim line with its first sentence, as a system row, that opens to the whole note. */
    private void gameNote(JsonObject row,int inset) {
        String note=ChatTimeline.gameNote(AgentModels.text(row,"text")),id=AgentModels.text(row,"id");
        var title=new ChatTimeline.Title("",ChatTimeline.firstSentence(note),List.of());
        // One that its line shows whole doesn't open.
        if(title.rest().equals(ChatFont.shown(note.replaceAll("\\s+"," "))) && font.width(title.plain())<=contentWidth-24-inset)timelineLine(title,inset,TIMELINE_PAST,false);
        else {
            boolean open=expanded(id,false);
            timelineHeader(title,inset,TIMELINE_PAST,false,open,()->toggle(id,open));
            if(open)paragraph(note,DETAIL,0,inset+INDENT,contentWidth-24-inset-INDENT);
        }
        gap();
    }

    /** The hovered message's icons, as BB shows them; returns the tooltip of the one under the mouse once it rests there. */
    private String renderMessageActions(GuiGraphicsExtractor graphics,int mouseX,int mouseY) {
        actionHits.clear();
        String hovered="";
        boolean inColumn=mouseX>=left+4 && mouseX<left+contentWidth-8 && mouseY>=transcriptTop+4 && mouseY<transcriptBottom-4;
        long now=System.currentTimeMillis();
        for(var message:messageActions) {
            int top=transcriptTop+6+message.first()*LINE_HEIGHT-scroll,y=transcriptTop+6+message.line()*LINE_HEIGHT-scroll;
            boolean copied=message.line()==copiedLine && now<copiedUntil;
            if(!copied && !(inColumn && mouseY>=top-2 && mouseY<y+LINE_HEIGHT))continue;
            var icons=new ArrayList<ActionIcon>();
            icons.add(new ActionIcon(copied?COPIED:COPY,"Copy message",()->{
                minecraft.keyboardHandler.setClipboard(message.text());
                copiedLine=message.line();copiedUntil=System.currentTimeMillis()+2000;
            }));
            if(sideChats() && backendAvailable())icons.add(new ActionIcon(SIDE_CHAT,"Side chat from here",()->openSideChat("",sourceSeqEnd(message.first()))));
            if(message.toMain())icons.add(new ActionIcon(TO_MAIN,"Send to main chat",()->sendToMain(message.text())));
            int step=14,width=icons.size()*step-7;
            int x=message.right()?left+8+message.at()-4-width:left+8+message.at();
            for(var icon:icons) {
                var hit=new ActionHit(x-2,y-2,x+9,y+9,icon.action());
                boolean over=hit.contains(mouseX,mouseY);
                Draw.pattern(graphics,icon.pattern(),x,y,1,over?0xFFFFFFFF:0xFF8E8E8E);
                if(over)hovered=icon.label();
                actionHits.add(hit);
                x+=step;
            }
        }
        // Code panels keep their copy icon showing, at the panel's top right.
        for(var entry:richPanels) {
            var panel=entry.panel();
            if(panel.table() || !panel.visual.isEmpty())continue;
            int line=entry.lineOffset()+panel.first;
            int x=left+8+entry.inset()+panel.inset+panel.width-11,y=transcriptTop+6+line*LINE_HEIGHT-scroll;
            if(y<transcriptTop+4 || y+7>transcriptBottom-4)continue;
            boolean copied=line==copiedLine && now<copiedUntil;
            var hit=new ActionHit(x-2,y-2,x+9,y+9,()->{
                minecraft.keyboardHandler.setClipboard(ChatFont.written(panel.source));
                copiedLine=line;copiedUntil=System.currentTimeMillis()+2000;
            });
            boolean over=hit.contains(mouseX,mouseY);
            Draw.pattern(graphics,copied?COPIED:COPY,x,y,1,over?0xFFFFFFFF:0xFF8E8E8E);
            if(over)hovered="Copy code";
            actionHits.add(hit);
        }
        if(!hovered.equals(actionHover)){actionHover=hovered;actionHoverSince=now;}
        return !hovered.isEmpty() && now-actionHoverSince>=300?hovered:"";
    }

    /** Queues a side chat reply in the agent's own conversation, from this side chat. */
    private void sendToMain(String text) {
        side.access().sendToMain(text.strip()).whenComplete((unused,failure)->executeUi(()->{
            if(failure!=null){fail(Errors.couldNot("send to the main chat",failure));return;}
            note("Sent to main chat");
            feedbackUntil=System.currentTimeMillis()+3000;
        }));
    }

    /** What the side chat replies to, quoted above it and clamped to a few lines until opened. */
    private void replyingTo() {
        lines.add(new Line(Component.literal("↳ Replying to").getVisualOrderText(),0xFF8E8E8E,0,0));
        int first=lines.size();
        lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
        paragraph(side.anchor().strip(),0xBBBBBB,0,8,contentWidth-40);
        boolean clamped=lines.size()-first-1>4;
        if(clamped && !anchorOpen) {
            while(lines.size()>first+5)lines.removeLast();
            var last=lines.getLast();
            lines.set(lines.size()-1,new Line(Component.literal(lineText(last)+"…").getVisualOrderText(),last.color(),0,last.inset(),last.copyText()));
        }
        lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
        messageBubbles.add(new MessageBubble(first,lines.size(),0,contentWidth-24));
        if(clamped)disclosure(anchorOpen?"Show less":"Show full message",()->changeExpansion(()->anchorOpen=!anchorOpen));
        lines.add(new Line(Component.empty().getVisualOrderText(),0,0));
    }

    /** Rows as BB shows them: settled activity folds into summaries, and the live frontier opens while it runs. */
    private void timelineRows(JsonArray rows, boolean closedScope, boolean scopeActive, int inset, boolean compact) {
        var shown = new JsonArray();
        for (var value : rows)
            if (value.isJsonObject() && !(AgentModels.object(value.getAsJsonObject(), "presentation").has("suppress")
                && AgentModels.object(value.getAsJsonObject(), "presentation").get("suppress").getAsBoolean())) shown.add(value);
        var view = ChatTimeline.viewRows(shown, closedScope);
        var frontier = scopeActive ? ChatTimeline.frontier(view) : null;
        if (!view.isEmpty() && ChatTimeline.opensAtEnd(view.getLast())) openedErrors.add(AgentModels.text(view.getLast(), "id"));
        for (var row : view) {
            boolean auto = row == frontier && ChatTimeline.opensAtFrontier(row) || openedErrors.contains(AgentModels.text(row, "id"));
            timelineRow(row, inset, auto, row == frontier && ChatTimeline.kind(row).equals("bundle-summary"), compact, scopeActive);
        }
    }

    private void timelineRow(JsonObject row, int inset, boolean auto, boolean activeBundle, boolean compact, boolean scopeActive) {
        String kind = ChatTimeline.kind(row), id = AgentModels.text(row, "id");
        if (kind.equals("turn")) { turnRow(row); return; }
        if (kind.equals("conversation")) { conversationRow(row, inset); return; }
        boolean pending = ChatTimeline.status(row).equals("pending");
        int color = !activeBundle && (ChatTimeline.past(row) || row.has("inClosedStep")) ? TIMELINE_PAST : TIMELINE;
        if (compact) {
            var titles = ChatTimeline.intentTitles(row);
            for (var title : titles) timelineLine(title, inset, color, pending);
            if (!titles.isEmpty()) return;
        }
        var title = ChatTimeline.title(row, activeBundle);
        boolean shimmer = kind.equals("bundle-summary") ? activeBundle : pending && !kind.equals("step-summary");
        if (!ChatTimeline.expandable(row)) { timelineLine(title, inset, color, shimmer); return; }
        boolean open = expanded(id, auto);
        timelineHeader(title, inset, color, shimmer, open, () -> toggle(id, open));
        if (open) rowBody(row, inset + INDENT, scopeActive);
    }

    /** A finished turn folds into "Worked for"; its activity loads when opened. */
    private void turnRow(JsonObject row) {
        String id = AgentModels.text(row, "id");
        boolean expanded = id.equals(expandedGroup), running = ChatTimeline.status(row).equals("pending");
        hasRunningGroup |= running;
        // A session brought in from an ACP agent has no times.
        long took = ChatTimeline.completed(row) ? number(row, "completedAt") - number(row, "startedAt") : 0;
        var title = running ? new ChatTimeline.Title("Working", "", List.of())
            : took > 0 ? new ChatTimeline.Title("Worked for", "", List.of(new ChatTimeline.Part("(" + ChatTimeline.compactDuration(took) + ")", 0)))
            : new ChatTimeline.Title("Worked", "", List.of());
        gap();
        timelineHeader(title, 0, running ? TIMELINE : TIMELINE_PAST, running, expanded, () -> {
            expandedGroup = expanded ? "" : id; turnDetails = new JsonObject();
            preserveScroll = true; transcriptKey = ""; rebuildTranscript();
            if (!expanded && AgentModels.array(row, "children").isEmpty()) requestTurnDetails(row, "");
        });
        if (!expanded) return;
        var members = new JsonArray();
        members.addAll(AgentModels.array(row, "children"));
        members.addAll(AgentModels.array(turnDetails, "rows"));
        String cursor = AgentModels.text(turnDetails, "olderCursor");
        if (!cursor.isBlank()) disclosure("↑ Earlier activities", () -> requestTurnDetails(row, cursor), INDENT);
        timelineRows(members, true, false, INDENT, false);
        if (id.equals(detailsLoading)) paragraph("Loading activities…", TIMELINE_PAST, 0, INDENT);
        gap();
    }

    private boolean expanded(String id, boolean auto) { return expansion.getOrDefault(id, auto || previewExpanded); }

    private void toggle(String id, boolean open) { changeExpansion(() -> expansion.put(id, !open)); }

    private void changeExpansion(Runnable change) {
        change.run();
        preserveScroll = true; transcriptKey = ""; rebuildTranscript();
    }

    /** One empty line between a message and the activity around it. */
    private void gap() {
        int last = lines.size() - 1;
        if (last < 0) return;
        var line = lines.get(last);
        boolean blank = line.rich() == null && lineText(line).isEmpty() && (disclosures.isEmpty() || disclosures.getLast().line() != last)
            && !shimmerLines.containsKey(last);
        if (!blank) lines.add(new Line(Component.empty().getVisualOrderText(), 0, 0));
    }

    /** A row that does not open: its title, with a shimmering verb while it runs. */
    private void timelineLine(ChatTimeline.Title title, int inset, int color, boolean shimmer) {
        var fitted = fit(title, contentWidth - 24 - inset);
        if (shimmer && !fitted.verb().isEmpty())
            shimmerLines.put(lines.size(), new ShimmerLine(fitted.verb(), titleText(fitted, color, false).getVisualOrderText()));
        lines.add(new Line(titleText(fitted, color, true).getVisualOrderText(), color, 0, inset));
    }

    /** A row that opens; its chevron shows once it is open or pointed at. */
    private void timelineHeader(ChatTimeline.Title title, int inset, int color, boolean shimmer, boolean open, Runnable toggle) {
        int line = lines.size(), room = contentWidth - 24 - inset - font.width(" ▾");
        var fitted = fit(title, room);
        var button = addWidget(new Button(left + 8 + inset, 0, Math.max(1, font.width(fitted.plain()) + font.width(" ▾")), LINE_HEIGHT,
            Component.literal(title.plain()), b -> toggle.run(), narration -> narration.get()) {
            //? if >=26.1 {
            @Override protected void extractContents(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {
            //?} else
            //@Override protected void renderWidget(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
                boolean hot = lit(this);
                int tint = hot ? TIMELINE_HOVER : color;
                var text = titleText(fitted, tint, true).append(Component.literal(open ? " ▾" : hot ? " ▸" : "").withStyle(style -> style.withColor(tint)));
                if (!shimmer || !working() || fitted.verb().isEmpty()) { graphics.text(font, text, getX(), getY(), Draw.ink(tint), ChatFont.shadow(font)); return; }
                drawShimmer(graphics, fitted.verb(), getX(), getY(), hot);
                var rest = titleText(fitted, tint, false).append(Component.literal(open ? " ▾" : hot ? " ▸" : "").withStyle(style -> style.withColor(tint)));
                graphics.text(font, rest, getX() + font.width(fitted.verb()), getY(), Draw.ink(tint), ChatFont.shadow(font));
            }
        });
        disclosures.add(new Disclosure(button, line));
        lines.add(new Line(Component.empty().getVisualOrderText(), 0, 0));
    }

    /** Shortens the subject so the verb and decorations, such as a diff count, always show. */
    private ChatTimeline.Title fit(ChatTimeline.Title title, int width) {
        if (font.width(title.plain()) <= width || title.rest().isEmpty()) return title;
        int fixed = font.width(title.verb()) + font.width(" …");
        for (var part : title.decorations()) fixed += font.width(" " + part.text());
        String rest = font.plainSubstrByWidth(title.rest(), Math.max(0, width - fixed)).stripTrailing() + "…";
        return new ChatTimeline.Title(title.verb(), rest, title.decorations());
    }

    private net.minecraft.network.chat.MutableComponent titleText(ChatTimeline.Title title, int color, boolean withVerb) {
        var text = Component.empty();
        if (withVerb) text.append(Component.literal(title.verb()).withStyle(style -> style.withColor(color)));
        if (!title.rest().isEmpty()) text.append(Component.literal((title.verb().isEmpty() ? "" : " ") + title.rest()).withStyle(style -> style.withColor(color)));
        for (var part : title.decorations())
            text.append(Component.literal(" " + part.text()).withStyle(style -> style.withColor(part.color() == 0 ? color : part.color())));
        return text;
    }

    private void rebuildTranscript() {
        if(controls==null)return;
        String key=loadedSequence+":"+number(state,"latestAttentionAt")+":"+contentWidth+":"+controls.settingsExtraHeight(contentWidth)+":"+maxImageHeight()+":"+chatImages.layoutVersion()+":"+working()+":"+AgentModels.queuedMessages(state)+":"+AgentModels.failedTurn(state)+":"+AgentModels.text(state,"canSteer")+":"+images()+":"+composerFeedback()+":"+AgentModels.interactions(state)+":"+supportHeight();
        if(key.equals(transcriptKey))return;
        if(selectingText)return;
        var previousLines=new ArrayList<>(lines);
        var previousFocus = getFocused();
        int focusedDisclosure = -1;
        for (int i = 0; i < disclosures.size(); i++)
            if (disclosures.get(i).button() == previousFocus) focusedDisclosure = i;
        boolean follow=!hasSelection() && !preserveScroll && scroll>=maxScroll-4;
        preserveScroll=false;transcriptKey=key;
        lastLayouts=layouts;layouts=new java.util.HashMap<>();
        for(var entry:disclosures)removeWidget(entry.button());
        var previousPanels = new ArrayList<>(richPanels);
        var previousScroll = richPanels.stream().mapToInt(entry -> entry.panel().scroll).toArray();
        disclosures.clear();lines.clear();messageBubbles.clear();richPanels.clear();richMedia.clear();shimmerLines.clear();messageSpans.clear();messageActions.clear();
        rebuildQueue();
        hasRunningGroup=false;
        if (preview != null) {
            var settings = toomanyagents.TooManyAgentsClientSettings.get();
            disclosure("Reset preview", () -> preview(previewFixture, preview, previewExpanded));
            // The next tick sees the font change and rebuilds the chat in it.
            disclosure("Modern font - " + (settings.modernChatFont() ? "on" : "off"), () -> settings.setModernChatFont(!settings.modernChatFont()));
        }
        if (side != null && !side.anchor().isBlank()) replyingTo();
        if (!olderCursor().isEmpty()) { paragraph("Loading earlier messages…", TIMELINE_PAST, 0, 0); gap(); }
        var rows = new JsonArray();
        rows.addAll(earlier);
        rows.addAll(AgentModels.array(transcript, "rows"));
        doneReplies = doneReplies(rows);
        lastReply = lastReplyId();
        rows.asList().removeIf(row -> doneReplies.contains(AgentModels.text(row.getAsJsonObject(), "id")));
        timelineRows(rows,false,working(),0,false);
        if (leaving != null && leaving.row() != null) conversationRow(leaving.row(), 0);
        var thinking=AgentModels.object(transcript,"activeThinking");
        if(!thinking.isEmpty()) {
            String id=AgentModels.text(thinking,"id"),text=AgentModels.text(thinking,"text");
            var title=new ChatTimeline.Title("Thinking…","",List.of());
            gap();
            if(text.isBlank())timelineLine(title,0,TIMELINE,true);
            else {
                boolean open=expanded(id,false);
                timelineHeader(title,0,TIMELINE,true,open,()->toggle(id,open));
                if(open)paragraph(text,DETAIL,0,INDENT);
            }
        } else if(working() && !hasRunningGroup) {
            gap();
            timelineLine(new ChatTimeline.Title("Working…","",List.of()),0,TIMELINE,true);
        }
        // A panel keeps the scroll of the one in its place before, if it shows the same source; a reused one doesn't keep its own.
        for (int i = 0; i < richPanels.size(); i++) {
            var current = richPanels.get(i).panel();
            boolean same = i < previousPanels.size() && previousPanels.get(i).panel().source.equals(current.source);
            current.scroll = same ? Math.min(previousScroll[i], current.maxScroll()) : 0;
        }
        maxScroll=Math.max(0,lines.size()*LINE_HEIGHT-(transcriptBottom-transcriptTop-12));
        // Older history loaded above keeps the reader's place, measured from the bottom.
        if (keepFromBottom >= 0) scroll = Math.max(0, maxScroll - keepFromBottom);
        else scroll=follow?maxScroll:Math.clamp(scroll,0,maxScroll);
        keepFromBottom = -1;
        if(hasSelection()) {
            var start=selectionStart();var end=selectionFinish();
            if(end.line()>=lines.size() || end.line()>=previousLines.size())clearSelection();
            else for(int i=start.line();i<=end.line();i++) {
                if(!lineText(lines.get(i)).equals(lineText(previousLines.get(i)))) {clearSelection();break;}
            }
        }
        positionDisclosures();
        if (focusedDisclosure >= 0 && !children().contains(previousFocus)) {
            setFocused(focusedDisclosure < disclosures.size() ? disclosures.get(focusedDisclosure).button() : composer);
        }
    }

    private void requestTurnDetails(JsonObject row, String cursor) {
        String id = AgentModels.text(row,"id");
        if (id.equals(detailsLoading)) return;
        var query=new JsonObject();
        for (String key : new String[]{"turnId","sourceSeqStart","sourceSeqEnd"}) query.addProperty(key,AgentModels.text(row,key));
        if(!cursor.isBlank())query.addProperty("beforeCursor",cursor);
        detailsLoading=id;
        access.timelineTurnSummaryDetails(agentId,query).whenComplete((result,failure)->executeUi(()->{
            // Only the latest request's turn is still open; an earlier one's answer is for a turn since closed.
            if(!id.equals(detailsLoading))return;
            detailsLoading="";
            if(!id.equals(expandedGroup))return;
            if(failure!=null)fail(Errors.couldNot("load this activity",failure));
            else turnDetails=result;
            transcriptKey="";rebuildTranscript();
        }));
    }

    /** Sends an answer; a preview settles it in its own state. */
    private CompletableFuture<Void> respond(JsonObject pending, JsonObject resolution) {
        if (preview != null) {
            pending.addProperty("status", "resolved");
            refit();
            return CompletableFuture.completedFuture(null);
        }
        return AgentInteractions.respond(access, agentId, pending, resolution)
            .thenRun(() -> executeUi(() -> {
                state = access.snapshot(agentId);
                refit();
                // Over the world, the last answer is the reply.
                if (!asksAfter(pending)) sentFromOverlay();
            }));
    }

    /** Whether another of the agent's questions still waits after this one. */
    private boolean asksAfter(JsonObject answered) {
        String id = AgentModels.text(answered, "id");
        for (var item : AgentModels.interactions(state)) {
            var interaction = item.getAsJsonObject();
            if (AgentModels.text(interaction, "status").equals("pending") && !AgentModels.text(interaction, "id").equals(id)) return true;
        }
        return false;
    }

    /**
     * Over the world, a message is said instead of the open prompt. BB holds a message while
     * a provider prompt is pending and can't cancel one, so stopping the turn interrupts it; a plugin's form, such as
     * a Codex question, doesn't hold the turn and is cancelled on its own.
     */
    private CompletableFuture<Void> dismissForReply() {
        if (!composerOnly() || draft()) return CompletableFuture.completedFuture(null);
        for (var item : AgentModels.interactions(state)) {
            var interaction = item.getAsJsonObject();
            if (!AgentModels.text(interaction, "status").equals("pending")) continue;
            return AgentModels.text(AgentModels.object(interaction, "payload"), "kind").equals("plugin")
                ? access.cancelForm(agentId, AgentModels.text(interaction, "id")) : access.interrupt(agentId);
        }
        return CompletableFuture.completedFuture(null);
    }

    private void sentFromOverlay() {
        if (dockParent instanceof AgentComposerScreen overlay && minecraft.gui.screen() == overlay) overlay.sent();
    }

    private void rebuildQueue() {
        for(var button:attachmentControls)removeWidget(button);
        attachmentControls.clear();
        int attachmentHeight = images().isEmpty() ? 0 : THUMBNAIL + 4;
        // The message grows upward to a third of the chat, leaving the transcript at least a few lines.
        int inner = Math.max(composer.getInnerHeight(), 9 * controls.heardLines().size());
        composer.setHeight(Math.clamp(inner + 8, 17, Math.max(17, Math.min(height / 3, height - 200))));
        int chipsY = composerTop() - callHeight() - attachmentHeight;
        queueHeight = queue().layout(font, AgentModels.queuedMessages(state), AgentModels.failedTurn(state), state.has("canSteer") && state.get("canSteer").getAsBoolean(),
            contentWidth - 8, Math.max(0, height - 240));
        int support = supportHeight();
        requestsHeight = requests().layout(font, AgentModels.interactions(state), contentWidth - 8, chipsY - transcriptTop - queueHeight - support - 60);
        int stack = queueHeight + requestsHeight + (queueHeight > 0 && requestsHeight > 0 ? 4 : 0);
        supportTop = chipsY - (stack == 0 ? 0 : stack + 4) - (support == 0 ? 0 : support + 4);
        transcriptBottom = supportTop - 2;
        int chipX = left;
        for(String path:images()) {
            imageAttachment(path, chipX, chipsY);
            chipX += THUMBNAIL + 4;
        }
    }

    /**
     * Whom you talk with, whichever agent that is: how to stop shows wherever you can't use the key. A side chat leaves
     * it to its host.
     */
    private VoiceSlots.Call call() { return side == null ? VoiceSlots.call() : null; }

    /** The row above the composer for talking. It is there before you talk too, so nothing moves when you start. */
    private int callHeight() { return call() == null && !canTalk() || talkBesideCorner() ? 0 : VoiceSlots.ROW; }

    /** Over the world, that row is the one Open chat is on. */
    private boolean talkBesideCorner() { return composerOnly() && !identityInline(); }

    private boolean talkingHere() { var call = call(); return call != null && call.agentId().equals(agentId); }

    /** Whether this agent is one to talk with: its body is out in this world. */
    private boolean canTalk() {
        return toomanyagents.Mouthpiece.available() && side == null && preview == null && !draft() && activeAgent() && AgentModels.text(state, "bodyState").equals("present")
            && AgentModels.flag(state, "currentWorld");
    }

    /** Asks first, so you can choose the voice. */
    private void askToTalk() {
        asking = true;
        // Mouthpiece is asked whether it can, and for its voices.
        toomanyagents.Mouthpiece.status();
    }

    private void renderTalk(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        boolean corner = talkBesideCorner();
        int y = corner ? controls.cornerY() : composerTop() - callHeight(), right = left + contentWidth;
        var call = call();
        if (asking) {
            String problem = toomanyagents.Calls.problem(agentId);
            VoiceSlots.ask(graphics, talkButtons, nameOr("your agent"), problem, () -> toomanyagents.Calls.talk(agentId), () -> asking = false,
                controls, voice, corner, left, right, y, mouseX, mouseY);
            return;
        }
        // Its button is where Start and Stop go. While you talk with another agent, that one is stopped first.
        if (canTalk() && (call == null || call.hangUp() == null)) {
            if (VoiceSlots.talk(graphics, talkButtons, right - 3, y, mouseX, mouseY, this::askToTalk) && !controls.covers(mouseX, mouseY))
                renderTooltip(graphics, List.of(Component.literal("Talk with " + nameOr("your agent")).getVisualOrderText()), mouseX, mouseY);
            right -= VoiceSlots.TALK_WIDTH + 10;
        }
        if (call == null) {
            if (corner) controls.corner(graphics, right - 3, y, mouseX, mouseY);
            return;
        }
        boolean here = talkingHere(), away = !here && call.hangUp() != null;
        VoiceSlots.chat(graphics, talkButtons, call, controls, here ? voice : null, away,
            away && !composerOnly() ? () -> InventoryAgents.openAgent(call.agentId()) : null, corner, left, right, y, mouseX, mouseY);
    }

    /** The support card belongs to the full chat, never a side chat, preview or the composer over the world. */
    private boolean supportShown() { return side == null && preview == null && !composerOnly(); }
    // The support card's height, or none where it would take more than a third of the screen from the transcript.
    private int supportHeight() {
        int card = supportShown() ? supportCard.height(minecraft.font, contentWidth) : 0;
        return card <= height / 3 ? card : 0;
    }

    /** Where the composer's identity line, or the status above it, begins. */
    private int composerTop() {
        return height - 2 - (composer.getHeight() + Composer.ROW + 10 + controls.settingsExtraHeight(contentWidth))
            - controls.statusHeight(composerFeedback(), contentWidth) - (composerOnly() || identityInline() ? 12 : 0) - sessionHeight();
    }

    /** Which session a draft continues and the last thing said in it, above the composer. */
    private void renderSession(GuiGraphicsExtractor graphics) {
        if (!continues()) return;
        int x = left + 2, y = composerTop() + 3, right = left + contentWidth - 2;
        long at = AgentModels.number(session(), "at");
        String ago = at == 0 ? "" : AgentModels.ago(at);
        graphics.text(font, ago, right - font.width(ago), y, Composer.MUTED, true);
        graphics.text(font, Draw.ellipsis(font, AgentModels.text(session(), "title"), right - font.width(ago) - 12 - x), x, y, WHITE, true);
        for (var line : said()) graphics.text(font, line, x, y += 11, Composer.MUTED, true);
    }

    private List<FormattedCharSequence> said() {
        var lines = font.split(Component.literal(AgentModels.text(session(), "said")), contentWidth - 4 - font.width("…"));
        return lines.size() <= 2 ? lines : List.of(lines.get(0), FormattedCharSequence.composite(lines.get(1), Component.literal("…").getVisualOrderText()));
    }

    private int sessionHeight() { return continues() ? 20 + said().size() * 11 : 0; }

    /** Shows progress or a notice above the composer. */
    private void note(String text) { feedback = text; feedbackError = false; feedbackUntil = 0; noRoomFor = null; }

    /** Shows a failure above the composer. */
    private void fail(String text) { feedback = text; feedbackError = !text.isBlank(); feedbackUntil = 0; noRoomFor = null; }

    /** The status above the composer: the latest note or failure, else what couldn't load, else the agent's own error. */
    private String composerFeedback() {
        String history = transcript.isEmpty() ? historyError : "";
        for (String text : new String[]{feedback, modelsError, history, AgentModels.text(state, "error")}) if (!text.isBlank()) return text;
        return "";
    }

    /** What a message BB turned away says under it, or blank. */
    private static String notSent(JsonObject row) {
        if (!AgentModels.text(AgentModels.object(row, "turnRequest"), "status").equals("rejected")) return "";
        String reason = Errors.reasonOr(AgentModels.text(row, "detail"), "");
        return reason.isEmpty() ? "Not sent." : "Not sent: " + reason;
    }

    private static final int THUMBNAIL = 40;

    /** A square preview of a draft image. Its corner removes it. */
    private void imageAttachment(String path, int x, int y) {
        var button = addWidget(new Button(x, y, THUMBNAIL, THUMBNAIL, Component.literal("Remove image"), b -> {
            images().remove(path); chatImages.retry("draft", path);
            CompletableFuture.runAsync(() -> ChatAttachments.removeCopies(List.of(path)));
            transcriptKey=""; rebuildTranscript(); refreshButtons();
        }, n -> n.get()) {
            private boolean overRemove(double mouseX, double mouseY) {
                return mouseX >= getX()+getWidth()-14 && mouseX < getX()+getWidth() && mouseY >= getY() && mouseY < getY()+14;
            }

            //? if >=1.21.9 {
            @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
                return overRemove(event.x(), event.y()) && super.mouseClicked(event, doubleClick);
            }
            //?} else {
            /*@Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
                return overRemove(mouseX, mouseY) && super.mouseClicked(mouseX, mouseY, button);
            }
            *///?}

            //? if >=26.1 {
            @Override protected void extractContents(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {
            //?} else
            //@Override protected void renderWidget(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
                //? if >=26.4
                int mouseX = graphics.mouseX(), mouseY = graphics.mouseY();
                int x0 = getX(), y0 = getY(), x1 = x0 + getWidth(), y1 = y0 + getHeight();
                graphics.fill(x0, y0, x1, y1, 0x556D98D4);
                var image = chatImages.get("draft", path);
                if (image.texture != null) ChatImages.thumbnail(graphics, image, x0 + 1, y0 + 1, getWidth() - 2);
                else graphics.centeredText(font, image.loading ? "…" : "!", (x0 + x1) / 2, y0 + 16, 0xFFBDB5A6);
                if (!active || !(isHovered() || isFocused())) return;
                boolean remove = overRemove(mouseX, mouseY) || isFocused();
                graphics.fill(x1 - 13, y0 + 1, x1 - 1, y0 + 13, remove ? 0xE0000000 : 0xA0000000);
                graphics.text(font, "×", x1 - 10, y0 + 3, remove ? 0xFFFFFFFF : 0xFFCCD7E0, ChatFont.shadow(font));
            }
        });
        attachmentControls.add(button);
    }

    private void renderQueue(GuiGraphicsExtractor graphics,int mouseX,int mouseY,float partialTick) {
        int support = supportHeight();
        if (support > 0) supportCard.render(graphics, minecraft.font, left, left + contentWidth, supportTop, mouseX, mouseY);
        int stackTop = transcriptBottom + 4 + (support > 0 ? support + 4 : 0);
        queue().render(graphics,left+4,left+contentWidth-4,stackTop,mouseX,mouseY);
        requests().render(graphics,left+4,left+contentWidth-4,stackTop+queueHeight+(queueHeight>0?4:0),mouseX,mouseY);
        for(var button:attachmentControls) {
            button.active=!sending && activeAgent() && backendAvailable();
            button./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(graphics/*? if <26.4 {*//*,mouseX,mouseY,partialTick*//*?}*/);
        }
    }

    private void positionDisclosures() {
        for(var entry:disclosures) {
            int y=transcriptTop+6+entry.line()*LINE_HEIGHT-scroll;
            entry.button().setY(y);
            entry.button().visible = y >= transcriptTop + 4 && y + entry.button().getHeight() <= transcriptBottom - 4;
        }
    }

    private void renderTooltip(GuiGraphicsExtractor graphics, List<FormattedCharSequence> text, int mouseX, int mouseY) {
        if (!docked()) {
            graphics.setTooltipForNextFrame(font, text, mouseX, mouseY);
            return;
        }
        graphics.setTooltipForNextFrame(font, text, (screenWidth, screenHeight, x, y, tooltipWidth, tooltipHeight) ->
            new org.joml.Vector2i(Math.max(4, Math.min(x + 10, width - tooltipWidth - 4)),
                Math.max(4, Math.min(y + 10, height - tooltipHeight - 4))), mouseX, mouseY/*? if >=1.21.6 {*/, false/*?}*/);
    }

    //? if <26.1
    //private record WidgetTooltip(AbstractWidget widget, Tooltip tooltip) {}

    private String linkAt(double mouseX, double mouseY) {
        if(mouseY<transcriptTop+4 || mouseY>=transcriptBottom-4
            || mouseX<left+4 || mouseX>=left+contentWidth-8) return null;
        int index=(int)Math.floor((mouseY-transcriptTop-6+scroll)/LINE_HEIGHT);
        if(index<0 || index>=lines.size()) return null;
        var line=lines.get(index);
        if(line.rich()!=null && line.rich().panel()!=null && (mouseX<left+8+line.inset()
            || mouseX>=left+8+line.inset()+line.rich().panel().width))return null;
        int x=(int)mouseX-lineX(line);
        if(x<0) return null;
        var style=line.rich()==null?ChatMarkdown.styleAtWidth(font,line.text(),x):line.rich().styleAt(font,x);
        return ChatMarkdown.link(style);
    }

    /** A clicked link: another agent's chat, or the nearby screens to show a page or file on, or for a web page the browser. */
    private void openLink(String target,int x,int y) {
        if(target.startsWith("@thread:")) { openThread(target.substring(8)); return; }
        int right=left+contentWidth;
        try {
            if(target.matches("(?i)^https?://.*")) {
                var uri=net.minecraft.util.Util.parseAndValidateUntrustedUri(target);
                if(uri.getHost()==null)throw new java.net.URISyntaxException(target,"Missing host");
                // With web links off in Chat Settings, the page can still go on a screen.
                visualCards().openWebLink(target,minecraft.options.chatLinks().get()?()->com.mojang.blaze3d.Blaze3D.openUri(uri):null,x,y,right);
            } else if(!target.matches("(?i)^[a-z][\\w+.-]*:.*") || target.matches("(?i)^[a-z]:[\\\\/].*") || target.matches(".*:\\d+(?::\\d+)?$")) {
                visualCards().openFileLink(target,x,y,right);
            } else fail("Unsupported link.");
        } catch(java.net.URISyntaxException failure) { fail("Invalid link."); }
    }

    /** A link to another agent's conversation shows that agent's chat, as the sidebar does. */
    private void openThread(String threadId) {
        if(!threadId.isBlank()) for(var item:access.list()) {
            var agent=item.getAsJsonObject();
            if(!AgentModels.text(agent,"threadId").equals(threadId) || !AgentModels.flag(agent,"currentWorld")) continue;
            if(preview!=null){note("Would show "+AgentModels.text(agent,"name"));return;}
            if(!InventoryAgents.openAgent(AgentModels.text(agent,"id")))fail("Open the agent list to go to "+AgentModels.text(agent,"name")+".");
            return;
        }
        fail("That thread isn't an agent in this world.");
    }

    private void renderRichPanels(GuiGraphicsExtractor graphics,int mouseX,int mouseY) {
        visualCards().beginFrame();
        for(var entry:richPanels) {
            var panel=entry.panel();
            int x=left+8+entry.inset()+panel.inset;
            int y=transcriptTop+6+(entry.lineOffset()+panel.first)*LINE_HEIGHT-scroll;
            int bottom=y+(panel.end-panel.first)*LINE_HEIGHT;
            if(bottom<transcriptTop || y>transcriptBottom) continue;
            if(!panel.visual.isEmpty()) {
                graphics.enableScissor(x,transcriptTop+4,x+panel.width,transcriptBottom-4);
                visualCards().renderCard(graphics,panel,x,y,bottom,mouseX,mouseY);
                graphics.disableScissor();
                continue;
            }
            if (!panel.table()) {
                graphics.fill(x,y-2,x+panel.width,bottom-2,Draw.background());
            }
            graphics.enableScissor(x,transcriptTop+4,x+panel.width,transcriptBottom-4);
            if (panel.table()) {
                int tableRight = x + panel.contentWidth - panel.scroll;
                graphics.fill(x-panel.scroll,y-2,tableRight,y+panel.headerEnd*LINE_HEIGHT-2,0x18FFFFFF);
                for(int column:panel.columns) graphics.fill(x+column-panel.scroll,y-2,
                    x+column-panel.scroll+1,bottom-LINE_HEIGHT-1,0x88EEEEEE);
                for(int row:panel.borders) graphics.fill(x-panel.scroll,y+row*LINE_HEIGHT-2,
                    tableRight+1,y+row*LINE_HEIGHT-1,0x88EEEEEE);
            }
            if(panel.maxScroll()>0) {
                int track=panel.width-12;
                int thumb=Math.max(12,track*panel.width/Math.max(panel.width,panel.contentWidth));
                int start=x+6+(track-thumb)*panel.scroll/panel.maxScroll();
                graphics.fill(x+6,bottom-6,x+panel.width-6,bottom-4,0x55777777);
                graphics.fill(start,bottom-6,start+thumb,bottom-4,0xFFAAAAAA);
            }
            graphics.disableScissor();
        }
    }

    private RichMedia mediaAt(double mouseX,double mouseY) {
        if(mouseY<transcriptTop+4 || mouseY>=transcriptBottom-4)return null;
        for(var entry:richMedia) {
            var media=entry.media();int x=mediaX(entry);
            int y=transcriptTop+6+(entry.lineOffset()+media.first())*LINE_HEIGHT-scroll;
            if(mouseX>=x && mouseX<x+media.width() && mouseY>=y && mouseY<y+media.height())return entry;
        }
        return null;
    }

    // From the screen's height rather than the transcript's, which changes as the queue, approvals and message grow, so images keep their size meanwhile.
    private int maxImageHeight() { return Math.max(120,height-61-transcriptTop-24); }

    /** Media inside a panel scroll sideways with it. */
    private int mediaX(RichMedia entry) {
        var media=entry.media();
        return left+8+entry.inset()+media.inset()-(media.panel()==null?0:media.panel().scroll);
    }

    private void renderRichMedia(GuiGraphicsExtractor graphics) {
        for(var entry:richMedia) {
            var media=entry.media();int x=mediaX(entry);
            int y=transcriptTop+6+(entry.lineOffset()+media.first())*LINE_HEIGHT-scroll;
            int height=media.height();
            if(y+height<transcriptTop || y>transcriptBottom)continue;
            var image=chatImages.get(media.kind(),media.source());
            var panel=media.panel();
            if(image.texture!=null) {
                int panelX=left+8+entry.inset()+(panel==null?0:panel.inset);
                if(panel!=null)graphics.enableScissor(panelX,transcriptTop+4,panelX+panel.width,transcriptBottom-4);
                ChatImages.draw(graphics,image,x,y,media.width(),height);
                if(panel!=null)graphics.disableScissor();
            }
            else {
                String status=image.loading?"Loading "+(media.kind().equals("mermaid")?"diagram":"image")+"…":image.error;
                var wrapped=font.split(Component.literal(status),Math.max(24,media.width()));
                for(int i=0;i<Math.min(wrapped.size(),height/LINE_HEIGHT);i++)
                    graphics.text(font,wrapped.get(i),x,y+i*LINE_HEIGHT,0xFFBDB5A6, ChatFont.shadow(font));
            }
        }
    }

    //? if >=26.1 {
    // Widgets set their tooltips on the graphics they draw with, so a chat docked in a panel keeps them in its own coordinates.
    @Override public void extractRenderState(GuiGraphicsExtractor graphics/*? if <26.4 {*//*, int mouseX, int mouseY, float partialTick*//*?}*/) {
        //? if >=26.4
        int mouseX = graphics.mouseX(), mouseY = graphics.mouseY(); float partialTick = graphics.partialTicks();
        renderChat(graphics, mouseX, mouseY, partialTick);
    }
    //?} else {
    /*@Override public void render(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (!docked()) {
            renderChat(graphics, mouseX, mouseY, partialTick);
            return;
        }
        // Native widgets normally queue tooltips on Minecraft's active inventory screen.
        // Keep them in this panel's coordinates instead.
        var tooltips = new ArrayList<WidgetTooltip>();
        Tooltip hovered = null;
        for (var child : children()) {
            if (!(child instanceof AbstractWidget widget) || widget.getTooltip() == null) continue;
            var tooltip = widget.getTooltip();
            tooltips.add(new WidgetTooltip(widget, tooltip));
            widget.setTooltip(null);
            if (widget.visible && !controls.covers(mouseX, mouseY) && (widget.isMouseOver(mouseX, mouseY)
                || widget.isFocused() && minecraft.getLastInputType().isKeyboard())) hovered = tooltip;
        }
        try {
            renderChat(graphics, mouseX, mouseY, partialTick);
        } finally {
            for (var item : tooltips) item.widget().setTooltip(item.tooltip());
        }
        if (hovered != null) setTooltipForNextRenderPass(hovered.toCharSequence(minecraft),
            (screenWidth, screenHeight, x, y, tooltipWidth, tooltipHeight) -> new org.joml.Vector2i(
                Math.max(4, Math.min(x + 10, width - tooltipWidth - 4)),
                Math.max(4, Math.min(y + 10, height - tooltipHeight - 4))), true);
    }
    *///?}

    private void renderChat(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        talkButtons.clear();
        if (composerOnly()) {
            super./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(graphics/*? if <26.4 {*//*, mouseX, mouseY, partialTick*//*?}*/);
            // Backed as dark as vanilla chat, so the identity and settings read over a bright world.
            float scale = InventoryAgents.panelScale();
            graphics.pose().pushMatrix();
            Draw.scale(graphics, 1 / scale);
            // Wide enough for the key badges that hang left of the message.
            int pad = 4 + Composer.gutter();
            int x0 = Math.round((left - pad) * scale), y0 = Math.round((composerTop() - callHeight() - 4) * scale);
            int x1 = Math.round((left + contentWidth + pad) * scale), y1 = (int) (height * scale) - 1;
            graphics.fill(x0, y0, x1, y1, minecraft.options.getBackgroundColor(0.5F));
            graphics.pose().popMatrix();
            renderQueue(graphics, mouseX, mouseY, partialTick);
            renderBar(graphics, mouseX, mouseY, partialTick);
            renderPopups(graphics, mouseX, mouseY);
            return;
        }
        if (offered) {
            renderChoices(graphics, false, mouseX, mouseY);
            return;
        }
        positionDisclosures();
        super./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(graphics/*? if <26.4 {*//*, mouseX, mouseY, partialTick*//*?}*/);
        renderHeader(graphics, mouseX, mouseY);
        graphics.enableScissor(left + 4, transcriptTop + 4, left + contentWidth - 8, transcriptBottom - 4);
        for(var bubble:messageBubbles) {
            int top=transcriptTop+6+bubble.firstLine()*LINE_HEIGHT-scroll+4;
            // As much below the last baseline as above the first line's capitals.
            int bottom=transcriptTop+6+bubble.endLine()*LINE_HEIGHT-scroll-9;
            if(bottom>transcriptTop && top<transcriptBottom) {
                int x=left+8+bubble.inset();
                graphics.fill(x,top,x+bubble.width(),bottom,0x24FFFFFF);
            }
        }
        long seenReply = 0;
        renderRichPanels(graphics, mouseX, mouseY);
        renderRichMedia(graphics);
        if (lines.isEmpty()) {
            graphics.textWithWordWrap(font, Component.literal(transcriptLoading && transcript.isEmpty() ? "Loading conversation…" : draft() || side != null || !historyError.isBlank() && transcript.isEmpty() ? "" : "Your agent is ready. Ask about its project, or give it something to build."), left + 8, transcriptTop + 10, contentWidth - 24, 0xFFAAAAAA);
        } else {
            int first=Math.max(0,scroll/LINE_HEIGHT-1);
            int last=Math.min(lines.size(),(scroll+transcriptBottom-transcriptTop)/LINE_HEIGHT+1);
            for (int i = first; i < last; i++) {
                int y = transcriptTop + 6 + i * LINE_HEIGHT - scroll;
                if (y >= transcriptTop - 11 && y < transcriptBottom) {
                    var line = lines.get(i);
                    var panel = line.rich() == null ? null : line.rich().panel();
                    if (line.rich() != null) line.rich().drawBars(graphics, left + 8 + line.inset(), y, contentWidth - 24 - line.inset());
                    if (panel != null) graphics.enableScissor(left+8+line.inset(),transcriptTop+4,
                        left+8+line.inset()+panel.width,transcriptBottom-4);
                    drawSelection(graphics,i,y);
                    var shimmer=shimmerLines.get(i);
                    if(shimmer!=null && working()) {
                        drawShimmer(graphics,shimmer.verb(),lineX(line),y,false);
                        graphics.text(font,shimmer.rest(),lineX(line)+font.width(shimmer.verb()),y,Draw.ink(line.color()), ChatFont.shadow(font));
                    }
                    else if(line.rich()!=null) line.rich().draw(graphics,font,lineX(line),y,Draw.ink(line.color()));
                    else graphics.text(font, line.text(), lineX(line), y, Draw.ink(line.color()), ChatFont.shadow(font));
                    if (panel != null) graphics.disableScissor();
                }
                if (y >= transcriptTop + 4 && y + font.lineHeight <= transcriptBottom - 4) seenReply = Math.max(seenReply, lines.get(i).replyVersion());
            }
        }
        for(var entry:disclosures)if(entry.button().visible)entry.button()./*? if >=26.1 {*/extractRenderState/*?} else {*//*render*//*?}*/(graphics/*? if <26.4 {*//*,mouseX,mouseY,partialTick*//*?}*/);
        String actionTooltip=renderMessageActions(graphics,mouseX,mouseY);
        graphics.disableScissor();
        if(!actionTooltip.isEmpty())renderTooltip(graphics,List.of(Component.literal(actionTooltip).getVisualOrderText()),mouseX,mouseY);
        renderQueue(graphics,mouseX,mouseY,partialTick);
        if (maxScroll > 0) {
            int track = transcriptBottom - transcriptTop - 8;
            int thumb = Math.max(12, track * track / (track + maxScroll));
            int y = transcriptTop + 4 + (track - thumb) * scroll / maxScroll;
            // The thumb rests against the details column's edge, so the edge is the only line; a side chat's sits at its right.
            if (side != null) graphics.fill(spanX1 - 3, y, spanX1 - 2, y + thumb, 0x60FFFFFF);
            else ChatDetails.guiBar(graphics, details.edge(width), y, y + thumb, -1, 0x80FFFFFF);
        }
        // Drawing the composer again forgets where its open list was.
        boolean covered = controls.covers(mouseX, mouseY);
        renderBar(graphics, mouseX, mouseY, partialTick);
        if (choosing()) renderChoices(graphics, covered, mouseX, mouseY);
        renderContext(graphics, left + contentWidth - font.lineHeight - 2, height - 3 - Composer.ROW, mouseX, mouseY);
        // In the order they stack: the details over the chat, the reply buttons and popups over them, the screens menu over all.
        if (side == null) details.render(graphics, width, height, mouseX, mouseY);
        renderReply(graphics, mouseX, mouseY);
        renderPopups(graphics, mouseX, mouseY);
        visualCards().renderMenu(graphics, transcriptTop + 4, transcriptBottom - 4, mouseX, mouseY);
        String hoverLink = linkAt(mouseX, mouseY);
        if (hoverLink != null && !selectingText && !controls.covers(mouseX, mouseY) && !visualCards().covers(mouseX, mouseY))
            renderTooltip(graphics, font.split(Component.literal(hoverLink), Math.max(80, contentWidth-24)), mouseX, mouseY);
        if (minecraft.gui.screen() == returnScreen() && minecraft.isWindowActive()) {
            if (seenReply > markedReply && preview == null) { markedReply=seenReply;access.markRead(agentId, seenReply); }
        }
    }

    /** Above the composer's place even before it shows, so picking moves nothing. */
    private void renderChoices(GuiGraphicsExtractor graphics, boolean covered, int mouseX, int mouseY) {
        int bottom = images().isEmpty() ? composerTop() : transcriptBottom;
        choices.render(graphics, left + 4, transcriptTop + 4, left + contentWidth - 8, bottom - 4, height - 8, covered, mouseX, mouseY);
    }

    /** The message, its settings and the status above it. */
    private void renderBar(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        String name = nameOr("your agent");
        // An archived agent's chat, or one whose body was removed, can be read but not written in.
        String prompt = draft() && !continues() ? "What should " + name + " do?" : isArchived() ? name + " is archived. Restore it from Search or Mod settings."
            : isRemoved() ? name + "'s body was removed, so its chat can only be read." : working() ? (steerOnEnter ? "Steer " : "Queue a message for ") + name : "Message " + name;
        String send = sending ? "sending…" : !hasDraft() ? "" : draft() ? "create" : working() ? steering() ? "steer" : "queue" : "send";
        String message = composerFeedback();
        boolean error = feedback.isBlank() ? !message.isBlank() : feedbackError;
        controls.render(graphics, left, left + contentWidth, height - 2, prompt, send, canSend(), message, error, mouseX, mouseY, partialTick);
        renderTalk(graphics, mouseX, mouseY);
        renderSession(graphics);
    }

    /** The composer's open list and the mentions menu, over everything else. */
    private void renderPopups(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        controls.renderPopups(graphics, width, mouseX, mouseY);
        if (composerFocused()) mentions().update(draft, composer.cursor());
        mentions().render(graphics, left, left + contentWidth, composer.getY() - 6, mouseX, mouseY);
    }

    /** The task it is on. Its status shows in the sidebar; where it works, in the details. */
    private void renderHeader(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (side != null) {
            var close = closeButton();
            boolean hover = Composer.within(mouseX, mouseY, close[0], close[1], close[2], close[3]);
            graphics.text(minecraft.font, Draw.ellipsis("Side chat", close[0] - left - 8), left + 4, headerTop + 1, WHITE, false);
            graphics.centeredText(minecraft.font, "×", (close[0] + close[2]) / 2, headerTop + 1, hover ? WHITE : MUTED);
            return;
        }
        if (draft()) return;
        String title = AgentModels.text(state, "taskTitle");
        if (title.isBlank()) title = agentName();
        graphics.text(minecraft.font, Draw.ellipsis(title, contentWidth), left, 7, WHITE, true);
    }

    /** A pixel ring fills clockwise, leaving the font's descender space blank. */
    private void renderContext(GuiGraphicsExtractor graphics, int x, int y, int mouseX, int mouseY) {
        var usage = AgentModels.object(transcript, "contextWindowUsage");
        long used = number(usage, "usedTokens"), size = number(usage, "modelContextWindow");
        if (draft() || used <= 0) return;
        double fraction = size > 0 ? Math.clamp((double) used / size, 0, 1) : 0;
        int diameter = CONTEXT_RING.length;
        contextRing(graphics, x, y, fraction, WHITE, 0xFF5A5A5A);
        if (controls.covers(mouseX, mouseY) || !Composer.within(mouseX, mouseY, x - 2, y - 2, x + diameter + 2, y + diameter + 2)) return;
        var tooltip = new ArrayList<FormattedCharSequence>();
        tooltip.add(Component.literal("Context window:").withStyle(net.minecraft.ChatFormatting.GRAY).getVisualOrderText());
        String estimate = usage.has("estimated") && usage.get("estimated").getAsBoolean() ? "~" : "";
        if (size > 0) {
            int percent = (int) Math.round(fraction * 100);
            tooltip.add(Component.literal(estimate + percent + "% used (" + (100 - percent) + "% left)").getVisualOrderText());
            tooltip.add(Component.literal(estimate + tokens(used) + " / " + tokens(size) + " tokens used").getVisualOrderText());
        } else tooltip.add(Component.literal(estimate + tokens(used) + " tokens used").getVisualOrderText());
        renderTooltip(graphics, tooltip, mouseX, mouseY);
    }

    private static void contextRing(GuiGraphicsExtractor graphics, int x, int y, double fraction, int used, int rest) {
        Draw.shape(graphics, shape -> {
            for (int py = 0; py < CONTEXT_RING.length; py++) for (int px = 0; px < CONTEXT_RING.length; px++) {
                if (CONTEXT_RING[py].charAt(px) != '#') continue;
                double angle = Math.atan2(px - 3.5, 3.5 - py);
                if (angle < 0) angle += Math.PI * 2;
                shape.fill(x + px, y + py, x + px + 1, y + py + 1, angle < fraction * Math.PI * 2 ? used : rest);
            }
        });
    }


    private static String tokens(long count) {
        if (count >= 1_000_000) return String.format(java.util.Locale.ROOT, "%.1fM", count / 1_000_000.0).replace(".0M", "M");
        return count >= 1000 ? Math.round(count / 1000.0) + "k" : Long.toString(count);
    }

    //? if >=1.21.9 {
    // A typed character goes to the numbered method below, one char at a time.
    @Override public boolean charTyped(CharacterEvent event) {
        boolean handled = false;
        for (char character : Character.toChars(event.codepoint())) handled |= charTyped(character, 0);
        return handled;
    }
    //?}

    @Override public boolean mouseClicked(double mouseX,double mouseY,int button) {
        if (offered) {
            var choice = button == InputConstants.MOUSE_BUTTON_LEFT ? choices.at(mouseX, mouseY) : null;
            if (choice != null) choice.run();
            return true;
        }
        if (sideChat != null) {
            sidePressed = sideFocused = details.covering(mouseX, mouseY);
            if (sidePressed) { clearSelection(); return sideChat.mouseClicked(mouseX, mouseY, button); }
        }
        if (side != null && button == InputConstants.MOUSE_BUTTON_LEFT) {
            var close = closeButton();
            if (Composer.within((int) mouseX, (int) mouseY, close[0], close[1], close[2], close[3])) { side.close().run(); return true; }
        }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && supportHeight() > 0 && !controls.covers(mouseX, mouseY) && supportCard.click(mouseX, mouseY)) { clearSelection(); return true; }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && !controls.covers(mouseX, mouseY))
            for (var hit : talkButtons) if (hit.contains(mouseX, mouseY)) { clearSelection(); hit.action().run(); return true; }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && !composerOnly()) for (var hit : actionHits) if (hit.contains(mouseX, mouseY)) { clearSelection(); hit.action().run(); return true; }
        if (composerFocused() && mentions().mouseClicked(mouseX, mouseY, composer)) return true;
        var choice = button == InputConstants.MOUSE_BUTTON_LEFT && !controls.covers(mouseX, mouseY) && choosing() ? choices.at(mouseX, mouseY) : null;
        if (choice != null) { controls.close(); choice.run(); return true; }
        if (!controls.covers(mouseX, mouseY) && requests().mouseClicked(mouseX, mouseY, button)) { clearSelection(); return true; }
        if (!controls.covers(mouseX, mouseY) && queue().mouseClicked(mouseX, mouseY, button)) { clearSelection(); return true; }
        if (composer.isMouseOver(mouseX, mouseY) && !controls.covers(mouseX, mouseY)) { clearSelection(); controls.close(); return composer.mouseClicked(mouseX, mouseY, button); }
        if (controls.mouseClicked(mouseX, mouseY, button)) { clearSelection(); return true; }
        // Over the world, the rest of the chat isn't there.
        if (composerOnly()) return true;
        var replying=replyButtons();
        if (button == InputConstants.MOUSE_BUTTON_LEFT && replying!=null) {
            var r=replying[0];var f=replying[1];
            if (Composer.within((int)mouseX,(int)mouseY,r[0],r[1],r[2],r[3])) { reply(); return true; }
            if (f[2]>f[0] && Composer.within((int)mouseX,(int)mouseY,f[0],f[1],f[2],f[3])) { sideChatFromSelection(); return true; }
        }
        if (side == null && details.mouseClicked(mouseX, mouseY, button)) { clearSelection(); return true; }
        if(button == InputConstants.MOUSE_BUTTON_LEFT && visualCards().mouseClicked(mouseX,mouseY)) { clearSelection(); return true; }
        if(button == InputConstants.MOUSE_BUTTON_LEFT && mouseX>=left+4 && mouseX<left+contentWidth-8 && mouseY>=transcriptTop+4 && mouseY<transcriptBottom-4 && !lines.isEmpty()) {
            pressedMedia=mediaAt(mouseX,mouseY);
            if(pressedMedia!=null){clearSelection();return true;}
            for(var entry:List.copyOf(disclosures))if(entry.button().isMouseOver(mouseX,mouseY)) {
                clearSelection();
                // A choice can rebuild the card; don't refocus its removed button afterwards.
                if (entry.button().active) {
                    setFocused(entry.button());
                    entry.button().mouseClicked(/*? if >=1.21.9 {*/new MouseButtonEvent(mouseX, mouseY, new MouseButtonInfo(button, 0)), false/*?} else {*//*mouseX,mouseY,button*//*?}*/);
                    setDragging(true);
                }
                return true;
            }
            long now=net.minecraft.util.Util.getMillis();
            textClickCount=now-lastTextClick<=350 && Math.abs(mouseX-lastTextClickX)<=4 && Math.abs(mouseY-lastTextClickY)<=4
                ?textClickCount%3+1:1;
            lastTextClick=now;lastTextClickX=mouseX;lastTextClickY=mouseY;
            selectionMode=textClickCount;
            var position=textPosition(mouseX,mouseY);
            if(selectionMode>1) {
                String text=lineText(lines.get(position.line()));
                int character=position.character();
                if(character>0 && mouseX<lineX(lines.get(position.line()))+lineWidthAt(lines.get(position.line()),character))
                    position=new TextPosition(position.line(),text.offsetByCodePoints(character,-1));
                var unit=selectionUnit(position,selectionMode);
                selectionAnchor=selectionUnitStart=unit[0];
                selectionEnd=selectionUnitEnd=unit[1];
            } else {
                selectionAnchor=position;
                selectionEnd=position;
            }
            pressedLink=selectionMode==1?linkAt(mouseX,mouseY):null;
            selectingText=true;
            setFocused(null);
            return true;
        }
        clearSelection();
        return super.mouseClicked(mouseX,mouseY,button);
    }

    @Override public boolean mouseDragged(double mouseX,double mouseY,int button,double deltaX,double deltaY) {
        if (sidePressed && sideChat != null) return sideChat.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
        if (side == null && details.mouseDragged(mouseX)) return true;
        if (queue().mouseDragged(mouseX, mouseY, button, deltaX, deltaY)) return true;
        if (requests().mouseDragged(mouseX, mouseY, button, deltaX, deltaY)) return true;
        pressedMedia=null;
        if(button == InputConstants.MOUSE_BUTTON_LEFT && selectingText) {
            pressedLink=null;
            if(mouseY<transcriptTop+4)scroll=Math.max(0,scroll-LINE_HEIGHT);
            else if(mouseY>transcriptBottom-4)scroll=Math.min(maxScroll,scroll+LINE_HEIGHT);
            var position=textPosition(mouseX,mouseY);
            if(selectionMode>1 && selectionUnitStart!=null) {
                var unit=selectionUnit(position,selectionMode);
                boolean backwards=position.line()<selectionUnitStart.line() || position.line()==selectionUnitStart.line() && position.character()<selectionUnitStart.character();
                selectionAnchor=backwards?selectionUnitEnd:selectionUnitStart;
                selectionEnd=backwards?unit[0]:unit[1];
            } else selectionEnd=position;
            textClickCount=0;
            return true;
        }
        if (composerFocused() && composer.mouseDragged(mouseX, mouseY, button, deltaX, deltaY)) return true;
        return super.mouseDragged(mouseX,mouseY,button,deltaX,deltaY);
    }

    @Override public boolean mouseReleased(double mouseX,double mouseY,int button) {
        if (sidePressed) { sidePressed = false; return sideChat == null || sideChat.mouseReleased(mouseX, mouseY, button); }
        if (side == null && details.mouseReleased()) return true;
        if(button == InputConstants.MOUSE_BUTTON_LEFT && pressedMedia!=null) {
            var entry=pressedMedia;pressedMedia=null;
            if(entry==mediaAt(mouseX,mouseY)) {
                var media=entry.media();var image=chatImages.get(media.kind(),media.source());
                if(!image.error.isBlank())chatImages.retry(media.kind(),media.source());
            }
            return true;
        }
        if(button == InputConstants.MOUSE_BUTTON_LEFT && selectingText) {
            selectingText=false;
            if(hasSelection())replyX=(int)mouseX;
            String target=pressedLink;
            pressedLink=null;
            if(target!=null && !hasSelection() && target.equals(linkAt(mouseX,mouseY))) openLink(target,(int)mouseX,(int)mouseY);
            return true;
        }
        return super.mouseReleased(mouseX,mouseY,button);
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (offered) { choices.mouseScrolled(mouseX, vertical); return true; }
        if (sideChat != null && details.covering(mouseX, mouseY)) return sideChat.mouseScrolled(mouseX, mouseY, horizontal, vertical);
        if (composerFocused() && mentions().mouseScrolled(mouseX, mouseY, vertical)) return true;
        if (side == null && !composerOnly() && !controls.covers(mouseX, mouseY) && details.mouseScrolled(mouseX, mouseY, vertical)) return true;
        if (controls.covers(mouseX, mouseY) || mouseY >= composerTop()) {
            if (controls.mouseScrolled(mouseX, mouseY, vertical)) return true;
            if (composer.isMouseOver(mouseX, mouseY)) return composer.mouseScrolled(mouseX, mouseY, horizontal, vertical);
            return true;
        }
        if (requests().mouseScrolled(mouseY, vertical)) return true;
        if (queue().mouseScrolled(mouseX, mouseY, vertical, left, left + contentWidth, transcriptBottom + 4, transcriptBottom + 4 + queueHeight)) return true;
        if (composerOnly()) return true;
        if (choosing()) { choices.mouseScrolled(mouseX, vertical); return true; }
        // The margins beside the column scroll it too.
        if (mouseY >= transcriptTop && mouseY <= transcriptBottom) {
            if(horizontal!=0 || /*? if >=1.21.9 {*/minecraft.hasShiftDown()/*?} else {*//*hasShiftDown()*//*?}*/) for(var entry:richPanels) {
                var panel=entry.panel();
                int y=transcriptTop+6+(entry.lineOffset()+panel.first)*LINE_HEIGHT-scroll;
                if(mouseY>=y && mouseY<y+(panel.end-panel.first)*LINE_HEIGHT && panel.maxScroll()>0) {
                    panel.scroll=Math.clamp(panel.scroll-(int)((horizontal!=0?horizontal:vertical)*33),0,panel.maxScroll());
                    return true;
                }
            }
            scroll = Math.clamp(scroll - (int) (vertical * 33), 0, maxScroll);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == InputConstants.KEY_ESCAPE && choosing() && choices.busy() && !controls.busy() && !mentions().open()) { choices.back(); return true; }
        if (offered) return false;
        // The agent key and S move typing to the open side chat, whose badge says so, and back.
        if (sideOpen() && Composer.keys() && key == InputConstants.KEY_S && !controls.editingName) { sideFocused = !sideFocused; return true; }
        if (sideTyping()) {
            // Esc gives the keyboard back once the side chat has nothing of its own to close.
            if (key == InputConstants.KEY_ESCAPE && !sideChat.consumesEscape()) { sideFocused = false; return true; }
            return sideChat.keyPressed(key, scanCode, modifiers);
        }
        if (queue().keyPressed(key, scanCode, modifiers)) return true;
        if (requests().keyPressed(key, scanCode, modifiers)) return true;
        if(!controls.editingName && key == InputConstants.KEY_V && ChatInput.shortcut(modifiers)) {
            clearSelection();
            controls.close();
            paste();
            return true;
        }
        if(/*? if >=1.21.9 {*/new KeyEvent(key, scanCode, modifiers/*? if >=26.4 {*/, false/*?}*/).isCopy()/*?} else {*//*isCopy(key)*//*?}*/ && hasSelection()) {
            minecraft.keyboardHandler.setClipboard(selectedText());
            return true;
        }
        if (key == InputConstants.KEY_PAGEUP || key == InputConstants.KEY_PAGEDOWN) {
            scroll = Math.clamp(scroll + (key == InputConstants.KEY_PAGEUP ? -1 : 1) * Math.max(22, transcriptBottom - transcriptTop - 22), 0, maxScroll);
            return true;
        }
        if (!controls.busy() && mentions().keyPressed(key, composer)) return true;
        if (controls.keyPressed(key, scanCode, modifiers, this::send)) return true;
        if (key == InputConstants.KEY_ESCAPE) {
            if (asking) asking = false;
            else if (side == null) onClose();
            return true;
        }
        return false;
    }

    /*? if <1.21.9 {*//*@Override*//*?}*/ public boolean charTyped(char character, int modifiers) {
        // Nothing types while the agent key is held.
        if (Composer.keys() || offered) return true;
        if (sideTyping()) return sideChat.charTyped(character, modifiers);
        if (queue().charTyped(character, modifiers)) return true;
        if (requests().charTyped(character, modifiers)) return true;
        return controls.charTyped(character, modifiers);
    }

    @Override public void mouseMoved(double mouseX, double mouseY) {
        controls.mouseMoved();
        mentions().mouseMoved();
        if (sideChat != null) sideChat.mouseMoved(mouseX, mouseY);
    }

    private boolean actionWorking() {
        if (!state.has("action") || !state.get("action").isJsonObject()) return false;
        String status = AgentModels.text(state.getAsJsonObject("action"), "status");
        return status.equals("active") || status.equals("starting") || status.equals("stopping") || status.equals("running") || status.equals("queued") || status.equals("in_progress");
    }

    @Override public boolean isPauseScreen() { return false; }
}
