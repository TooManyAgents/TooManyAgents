package toomanyagents.screens;

import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.EntityHitResult;

/**
 * Screens are mined like a block, sneaking: hold attack anywhere on one and it cracks and breaks at deepslate's pace,
 * faster with a pickaxe. Without sneaking, attack clicks the page or bar and leaves the screen alone. Anyone may break
 * any screen. Client only; the host checks the player can still reach it.
 */
final class ScreenMining {
    private static ScreenEntity target;
    private static float progress;
    private static int ticks;

    private ScreenMining() {}

    static void tick() {
        var mc = Minecraft.getInstance();
        var screen = aimed(mc);
        if (screen != target) {
            target = screen;
            progress = 0;
            ticks = 0;
        }
        if (screen == null) return;
        var player = mc.player;
        toomanyagents.Compat.swing(player, InteractionHand.MAIN_HAND);
        if (ticks++ % 4 == 0) {
            var at = mc.hitResult.getLocation();
            mc.level.playLocalSound(at.x, at.y, at.z, SoundEvents.COPPER.hitSound().orElseThrow().value(), SoundSource.BLOCKS, 0.25F, 0.5F, false);
        }
        progress += player.getAbilities().instabuild ? 1 : ScreenEntity.MINED_LIKE.getDestroyProgress(player, mc.level, screen.getPos());
        if (progress >= 1) {
            ScreenViews.mined(screen);
            toomanyagents.ui.Tips.learn(toomanyagents.ui.Tips.Tip.BREAK);
            target = null;
            progress = 0;
        }
    }

    private static ScreenEntity aimed(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.gui.screen() != null || mc.player.isSpectator() || !mc.options.keyAttack.isDown()
            || !ScreenInput.sneaking()) return null;
        return mc.hitResult instanceof EntityHitResult hit && hit.getEntity() instanceof ScreenEntity screen && !screen.isRemoved() ? screen : null;
    }

    /** The crack stage to draw on a screen, 0 to 9, or -1 while it isn't being mined. */
    static int stage(ScreenEntity screen) { return screen == target && progress > 0 ? Math.min(9, (int) (progress * 10)) : -1; }
}
