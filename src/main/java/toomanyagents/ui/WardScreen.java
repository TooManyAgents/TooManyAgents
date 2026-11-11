package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.world.item.ItemStack;
import toomanyagents.wards.Wards;

/** Whether a ward keeps agents out, and how far it reaches. Saves as it closes. */
public final class WardScreen extends SettingsFormScreen {
    // What a ward does runs on from its title, wrapping under it.
    private static final String ABOUT = "Ward - agents can't place or break blocks in the protected area";
    private final AgentUiAccess access;
    private final Wards.Ward ward;
    private int size, up, down;
    private boolean active, busy;

    public WardScreen(AgentUiAccess access, Wards.Ward ward) {
        super(Component.literal("Ward"));
        this.access = access; this.ward = ward;
        size = ward.size(); up = ward.up(); down = ward.down(); active = ward.active();
        // A block's own panel, like a furnace's.
        panel(new Panel.Tab("Ward", new ItemStack(Wards.WARD_ITEM.get())));
    }

    /** Null when this player may change the ward, else whose it is, such as "beta's ward". The host checks again when it saves. */
    public static String refusal(Wards.Ward ward) {
        var client = Minecraft.getInstance();
        var player = client.player;
        var owner = ward.owner();
        if ((owner == null ? client.hasSingleplayerServer() : owner.equals(player.getUUID())) || player.hasPermissions(2)) return null;
        var info = owner == null ? null : client.getConnection().getPlayerInfo(owner);
        return (owner == null ? "The host" : info != null ? info.getProfile().getName() : "Another player") + "'s ward";
    }

    @Override protected int[] panelSize() { return new int[] {176, 180}; }

    @Override protected void init() {
        begin();
        rowY = (about().size() - 1) * 10 + 4;
        var on = CycleButton.onOffBuilder(active).create(left, 0, contentWidth, 20, Component.literal("Active"), (b, v) -> active = v);
        on.active = !busy;
        place(on, rowY);
        // Saves first, so the area shown is the one just set.
        var show = Button.builder(Component.literal("Show area"), b -> closeThen(SurveyMode::start)).bounds(left, 0, contentWidth, 20).build();
        show.active = !busy;
        place(show, rowY + 24);
        rowY += 52;
        stepper(controlX + controlWidth - 68, row("Width"), size, 1, Wards.MAX_SIZE, 2, v -> size = v, !busy);
        stepper(controlX + controlWidth - 68, row("Up"), up, 0, Wards.MAX_REACH, 1, v -> up = v, !busy);
        stepper(controlX + controlWidth - 68, row("Down"), down, 0, Wards.MAX_REACH, 1, v -> down = v, !busy);
        done();
    }

    private List<String> about() {
        return font.getSplitter().splitLines(ABOUT, contentWidth, Style.EMPTY).stream().map(FormattedText::getString).toList();
    }

    @Override public void renderBackground(GuiGraphics g, int x, int y, float delta) {
        super.renderBackground(g, x, y, delta);
        // The panel draws the title; the rest of the first line, and the lines under it, are fainter.
        var lines = about();
        String title = heading();
        g.drawString(font, lines.getFirst().substring(title.length()), panelX + 8 + font.width(title), panelY + 7, Panel.FAINT, false);
        for (int i = 1; i < lines.size(); i++) g.drawString(font, lines.get(i), panelX + 8, panelY + 7 + i * 10, Panel.FAINT, false);
    }

    @Override public void onClose() {
        if (busy) return;
        if (size == ward.size() && up == ward.up() && down == ward.down() && active == ward.active()) { leave(null); return; }
        busy = true;
        rebuildForm();
        var fields = new JsonObject();
        fields.addProperty("size", size);
        fields.addProperty("up", up);
        fields.addProperty("down", down);
        fields.addProperty("active", active);
        var request = new JsonObject();
        request.addProperty("operation", "save");
        request.addProperty("dimension", ward.dimension());
        var xyz = new JsonArray(); xyz.add(ward.pos().getX()); xyz.add(ward.pos().getY()); xyz.add(ward.pos().getZ());
        request.add("pos", xyz);
        request.add("fields", fields);
        access.blockAction(request).whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            var client = Minecraft.getInstance();
            if (error != null && client.player != null) client.player.displayClientMessage(Component.literal("Ward not saved: " + AgentModels.error(error)), true);
            if (client.screen == this) leave(null);
        }));
    }
}
