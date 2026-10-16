package toomanyagents.screens;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/**
 * A screen in an inventory. A saved page is an opaque reference into this world's computer-local content.
 * Placing the item gives the screen a fresh entity id and name.
 */
public final class ScreenItem extends Item {
    ScreenItem(Properties properties) {
        super(properties);
    }

    /** The page stays local. The item carries only its old screen id, never the address or its opener. */
    static ItemStack stack(Screen record) {
        var stack = new ItemStack(Screens.ITEM.get());
        var saved = record.url().isEmpty() ? Screen.BLANK : new Screen(record.id(), "", "", "");
        if (!saved.equals(Screen.BLANK)) stack.set(Screens.RECORD.get(), saved);
        return stack;
    }

    /** The old id resolves only in the current world's local content. Named items can also supply a name. */
    static Screen record(ItemStack stack) { return saved(stack.getOrDefault(Screens.RECORD.get(), Screen.BLANK)); }

    private static Screen saved(Screen record) { return new Screen(record.id(), record.name(), "", ""); }

    @Override public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        var record = record(stack);
        String line = record.name();
        if (!record.id().isEmpty()) line += (line.isEmpty() ? "" : " - ") + "Saved page on this computer";
        if (!line.isEmpty()) lines.add(Component.literal(line).withStyle(ChatFormatting.GRAY));
    }
}
