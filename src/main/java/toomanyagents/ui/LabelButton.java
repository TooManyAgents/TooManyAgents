package toomanyagents.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
//? if >=26.1 {
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
//?}

/** A button that draws its own label over the usual button, in the label's colour. */
abstract class LabelButton extends Button {
    LabelButton(int x, int y, int width, int height, Component message, OnPress onPress) {
        super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
    }

    //? if >=26.1 {
    @Override protected void extractContents(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
        extractDefaultSprite(g);
        renderString(g, Minecraft.getInstance().font, getLabelTextColor() & 0xFFFFFF | Mth.ceil(alpha * 255.0F) << 24);
    }
    //?}

    /*? if <26.1 {*//*@Override*//*?}*/ public abstract void renderString(GuiGraphicsExtractor g, Font font, int color);
}
