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
    // Who may change it, when this player can't: the rest just look.
    private final String readOnly;
    private int size, up, down;
    private boolean active, busy;

    /** A ward as the world publishes it in row. */
    public WardScreen(AgentUiAccess access, JsonObject row) {
        super(Component.literal("Ward"));
        this.access = access; this.ward = Wards.Ward.of(row);
        readOnly = changes(row) ? null : whoChanges(row);
        size = ward.size(); up = ward.up(); down = ward.down(); active = ward.active();
        // A block's own panel, like a furnace's.
        panel(new Panel.Tab("Ward", new ItemStack(Wards.WARD_ITEM.get())));
    }

    /** Whether this player may change the ward: its placer, the host or an operator. The host checks again when it saves. */
    private static boolean changes(JsonObject row) {
        var client = Minecraft.getInstance();
        var player = client.player;
        return client.hasSingleplayerServer() || player.getUUID().equals(Wards.Ward.of(row).owner()) || player.hasPermissions(2);
    }

    /** "Only beta, alpha or an operator can change this ward": its placer, then the host. */
    private static String whoChanges(JsonObject row) {
        String host = Players.host("");
        String placer = Wards.Ward.of(row).owner() == null ? host : AgentModels.text(row, "ownerName");
        var names = new java.util.ArrayList<String>();
        if (!placer.isBlank()) names.add(placer);
        if (!host.isBlank() && !host.equalsIgnoreCase(placer)) names.add(host);
        if (names.isEmpty()) names.add("its owner");
        return "Only " + String.join(", ", names) + " or an operator can change this ward.";
    }

    @Override protected int[] panelSize() { return new int[] {176, readOnly == null ? 180 : 210}; }

    @Override protected void init() {
        begin();
        boolean enabled = !busy && readOnly == null;
        rowY = (about().size() - 1) * 10 + 4;
        var on = CycleButton.onOffBuilder(active).create(left, 0, contentWidth, 20, Component.literal("Active"), (b, v) -> active = v);
        on.active = enabled;
        place(on, rowY);
        // Saves first, so the area shown is the one just set.
        var show = Button.builder(Component.literal("Show area"), b -> closeThen(SurveyMode::start)).bounds(left, 0, contentWidth, 20).build();
        show.active = !busy;
        place(show, rowY + 24);
        rowY += 52;
        stepper(controlX + controlWidth - 68, row("Width"), size, 1, Wards.MAX_SIZE, 2, v -> size = v, enabled);
        stepper(controlX + controlWidth - 68, row("Up"), up, 0, Wards.MAX_REACH, 1, v -> up = v, enabled);
        stepper(controlX + controlWidth - 68, row("Down"), down, 0, Wards.MAX_REACH, 1, v -> down = v, enabled);
        if (readOnly != null) note(readOnly);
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
        if (readOnly != null || size == ward.size() && up == ward.up() && down == ward.down() && active == ward.active()) { leave(null); return; }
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
