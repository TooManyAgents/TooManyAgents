package toomanyagents.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** Which key opens agents, on the card Minecraft shows new recipes on, with a bar for the time it has left. */
final class StartToast implements Toast {
    private static final Identifier CARD = Identifier.withDefaultNamespace("toast/recipe");
    private static final Identifier ICON = Identifier.fromNamespaceAndPath("too_many_agents", "textures/item/screen.png");
    private static final int TIME = 30_000;

    private final Component text;
    private Visibility visibility = Visibility.SHOW;

    private StartToast(KeyMapping key) {
        text = Component.empty().append("Press ").append(key.getTranslatedKeyMessage().copy().withStyle(ChatFormatting.BOLD)).append(" to get started with agents");
    }

    static StartToast show(KeyMapping key) {
        var toast = new StartToast(key);
        Minecraft.getInstance()/*? if >=26.3 {*/.gui.toastManager()/*?} else {*//*.getToasts()*//*?}*/.addToast(toast);
        return toast;
    }

    void hide() { visibility = Visibility.HIDE; }

    //? if >=26.3 {
    @Override public Visibility getWantedVisibility() { return visibility; }

    @Override public void update(net.minecraft.client.gui.components.toasts.ToastManager toasts, long shown) { if (shown > TIME) hide(); }

    @Override public void extractRenderState(GuiGraphicsExtractor graphics, Font font, long shown) { draw(graphics, font, shown); }
    //?} else {
    /*@Override public Visibility render(GuiGraphicsExtractor graphics, net.minecraft.client.gui.components.toasts.ToastComponent toasts, long shown) {
        if (shown > TIME) hide();
        draw(graphics, toasts.getMinecraft().font, shown);
        return visibility;
    }
    *///?}

    private void draw(GuiGraphicsExtractor graphics, Font font, long shown) {
        Draw.sprite(graphics, CARD, 0, 0, width(), height(), -1);
        Draw.blit(graphics, ICON, 8, 8, 16, 16, 0, 0, 16, 16, 16, 16, -1);
        var lines = font.split(text, 126);
        graphics.text(font, lines.get(0), 30, 7, 0xFF500050, false);
        if (lines.size() > 1) graphics.text(font, lines.get(1), 30, 18, 0xFF000000, false);
        int left = Math.round((width() - 6) * Math.max(0, 1 - (float) shown / TIME));
        graphics.fill(3, height() - 4, 3 + left, height() - 3, 0xFF500050);
    }
}
