package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import toomanyagents.wards.Wards;

/** Whether a ward keeps agents out, and how far it reaches. Saves as it closes. */
public final class WardScreen extends SettingsFormScreen {
    private final AgentUiAccess access;
    private final Wards.Ward ward;
    private int size, height;
    private boolean active, busy;

    public WardScreen(AgentUiAccess access, Wards.Ward ward) {
        super(Component.literal("Ward"));
        this.access = access; this.ward = ward;
        size = ward.size(); height = ward.height(); active = ward.active();
        // A block's own panel, like a furnace's.
        panel(new Panel.Tab("Ward", new ItemStack(Wards.WARD_ITEM.get())));
    }

    @Override protected int[] panelSize() { return new int[] {176, 168}; }

    @Override protected void init() {
        begin();
        toggle("Active", "", active, v -> active = v, !busy);
        note("While active, agents can't place or break blocks in its area. You always can.");
        stepper(controlX + controlWidth - 68, row("Width"), size, 1, Wards.MAX_SIZE, 2, v -> size = v, !busy);
        stepper(controlX + controlWidth - 68, row("Height"), height, 1, Wards.MAX_SIZE, 1, v -> height = v, !busy);
        // Saves first, so the area shown is the one just set.
        done("Show area", () -> closeThen(SurveyMode::start), !busy);
    }

    @Override public void onClose() {
        if (busy) return;
        if (size == ward.size() && height == ward.height() && active == ward.active()) { leave(null); return; }
        busy = true;
        rebuildForm();
        var fields = new JsonObject();
        fields.addProperty("size", size);
        fields.addProperty("height", height);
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
