package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import toomanyagents.wards.Wards;

/** A ward's own panel, like a beacon's: whether it keeps agents out, and how far it reaches. Saves as it closes. */
public final class WardScreen extends Screen {
    private static final String ABOUT = "Agents can't place or break blocks in the protected area.";
    // Controls sit 7 in from the frame, as in a container; text sits at 8.
    private static final int INNER = AreaRow.WIDTH, WIDTH = INNER + 14, HALF = (INNER - 2) / 2, FAINT = 0x6B6B6B;

    private final AgentUiAccess access;
    private final Wards.Ward ward;
    private int size, up, down, left, top;
    private boolean active, busy;
    private List<FormattedCharSequence> about = List.of();
    private AreaRow area;

    /** A ward as the world publishes it in row. Anyone may change it. */
    public WardScreen(AgentUiAccess access, JsonObject row) {
        super(Component.literal("Ward"));
        this.access = access; this.ward = Wards.Ward.of(row);
        size = ward.size(); up = ward.up(); down = ward.down(); active = ward.active();
    }

    private int buttonsTop() { return top + 18 + about.size() * 10 + 4; }
    private int panelHeight() { return buttonsTop() + 24 + AreaRow.HEIGHT + 7 - top; }

    @Override protected void init() {
        about = font.split(Component.literal(ABOUT), INNER - 2);
        left = (width - WIDTH) / 2;
        top = (height - panelHeight()) / 2;
        boolean enabled = !busy;
        int x = left + 7, y = buttonsTop();
        // Saves first, so the area shown is the one just set. A ward that's off has no area to show.
        var show = Button.builder(Component.literal("Show area"), b -> save(SurveyMode::start)).bounds(x + HALF + 2, y, HALF, 20).build();
        show.active = enabled && active;
        var on = addRenderableWidget(CycleButton.onOffBuilder(active).create(x, y, HALF, 20, Component.literal("Active"), (b, v) -> show.active = active = v));
        on.active = enabled;
        addRenderableWidget(show);
        area = new AreaRow(x, y + 24,
            new Stepper(font, size, 1, Wards.MAX_SIZE, 2, v -> size = v, enabled),
            new Stepper(font, up, 0, Wards.MAX_REACH, 1, v -> up = v, enabled),
            new Stepper(font, down, 0, Wards.MAX_REACH, 1, v -> down = v, enabled));
        area.widgets().forEach(this::addRenderableWidget);
    }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
        renderTransparentBackground(g);
        Panel.frame(g, left, top, WIDTH, panelHeight());
        g.drawString(font, title, left + 8, top + 6, Panel.INK, false);
        for (int i = 0; i < about.size(); i++) g.drawString(font, about.get(i), left + 8, top + 18 + i * 10, FAINT, false);
        area.render(g, font);
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        // Like a container, the inventory key closes it, unless a number is being typed.
        if (!(getFocused() instanceof EditBox) && minecraft.options.keyInventory.matches(key, scan)) { onClose(); return true; }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void onClose() { save(() -> minecraft.setScreen(null)); }

    /** Saves any change, then goes next; a failed save says so above the hotbar. */
    private void save(Runnable next) {
        if (busy) return;
        // A ward broken while this was open has nothing left to save.
        boolean gone = !(minecraft.level != null && minecraft.level.getBlockState(ward.pos()).getBlock() instanceof toomanyagents.wards.WardBlock);
        if (gone || size == ward.size() && up == ward.up() && down == ward.down() && active == ward.active()) { next.run(); return; }
        busy = true;
        rebuildWidgets();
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
            if (error != null) com.mojang.logging.LogUtils.getLogger().warn("Could not save a ward", error);
            if (error != null && client.player != null) client.player.displayClientMessage(Component.literal("Could not save the ward."), true);
            if (client.screen == this) next.run();
        }));
    }
}
