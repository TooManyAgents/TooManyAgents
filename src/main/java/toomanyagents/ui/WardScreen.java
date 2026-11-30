package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
//? if >=1.21.9
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import toomanyagents.wards.GuardianWardBlock;
import toomanyagents.wards.Wards;

/** A ward's own panel, like a beacon's: whether it's on, how far it reaches, and a button to show that area. Saves as it closes. */
public final class WardScreen extends Screen {
    // Controls sit 7 in from the frame, as in a container; text sits at 8.
    private static final int INNER = AreaRow.WIDTH, WIDTH = INNER + 14, HALF = (INNER - 2) / 2, HEIGHT = 18 + 24 + AreaRow.HEIGHT + 7;

    private final AgentUiAccess access;
    private final Wards.Ward ward;
    private int size, up, down, left, top;
    private boolean active, busy;
    private AreaRow area;

    /** A ward as the world publishes it in row. Anyone may change it. */
    public WardScreen(AgentUiAccess access, JsonObject row) {
        super(Wards.GUARDIAN_WARD.get().getName());
        this.access = access; ward = Wards.Ward.of(row);
        size = ward.size(); up = ward.up(); down = ward.down(); active = ward.active();
    }

    @Override protected void init() {
        left = (width - WIDTH) / 2;
        top = (height - HEIGHT) / 2;
        boolean enabled = !busy;
        int x = left + 7, y = top + 18;
        addRenderableWidget(CycleButton.onOffBuilder(active).create(x, y, HALF, 20, Component.literal("Active"), (b, v) -> active = v)).active = enabled;
        // Saves first, so the area shown is the one just set.
        addRenderableWidget(Button.builder(Component.literal("Show area"), b -> save(SurveyMode::start))
            .bounds(x + HALF + 2, y, HALF, 20).build()).active = enabled;
        area = new AreaRow(x, y + 24,
            new Stepper(font, size, 1, Wards.MAX_SIZE, 2, v -> size = v, enabled),
            new Stepper(font, up, 0, Wards.MAX_REACH, 1, v -> up = v, enabled),
            new Stepper(font, down, 0, Wards.MAX_REACH, 1, v -> down = v, enabled));
        area.widgets().forEach(this::addRenderableWidget);
    }

    @Override public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        /*? if >=26.1 {*/extractTransparentBackground/*?} else {*//*renderTransparentBackground*//*?}*/(g);
        Panel.frame(g, left, top, WIDTH, HEIGHT);
        g.text(font, title, left + 8, top + 6, Panel.INK, false);
        area.render(g, font);
    }

    //? if >=1.21.9 {
    @Override public boolean keyPressed(KeyEvent event) {
        // Like a container, the inventory key closes it, unless a number is being typed.
        if (!(getFocused() instanceof EditBox) && minecraft.options.keyInventory.matches(event)) { onClose(); return true; }
        return super.keyPressed(event);
    }
    //?} else {
    /*@Override public boolean keyPressed(int key, int scan, int modifiers) {
        // Like a container, the inventory key closes it, unless a number is being typed.
        if (!(getFocused() instanceof EditBox) && minecraft.options.keyInventory.matches(key, scan)) { onClose(); return true; }
        return super.keyPressed(key, scan, modifiers);
    }
    *///?}

    @Override public boolean isPauseScreen() { return false; }

    @Override public void onClose() { save(() -> minecraft.gui.setScreen(null)); }

    /** Saves any change, then goes next; a failed save says so above the hotbar. */
    private void save(Runnable next) {
        if (busy) return;
        // A ward broken while this was open has nothing left to save.
        boolean gone = !(minecraft.level != null && minecraft.level.getBlockState(ward.pos()).getBlock() instanceof GuardianWardBlock);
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
            if (error != null && client.player != null) toomanyagents.Compat.tell(client.player, Component.literal("Could not save the ward."), true);
            if (client.gui.screen() == this) next.run();
        }));
    }
}
