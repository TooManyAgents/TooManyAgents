package toomanyagents.screens;

import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.EntityHitResult;

/**
 * Screens are mined like a block, sneaking: hold attack anywhere on one and it cracks and breaks at deepslate's pace,
 * faster with a pickaxe. Without sneaking, attack clicks the page or bar and leaves the screen alone. A screen the player
 * may not break never cracks: they're told whose it is at once. Client only; the host checks again.
 */
final class ScreenMining {
    private static ScreenEntity target;
    private static float progress;
    private static int ticks;
    private static long toldAt;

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
        String refusal = refusal(screen);
        if (refusal != null) {
            // Once every few seconds while they keep trying.
            long now = System.currentTimeMillis();
            if (now - toldAt >= 3000) { toldAt = now; player.displayClientMessage(net.minecraft.network.chat.Component.literal(refusal), true); }
            return;
        }
        player.swing(InteractionHand.MAIN_HAND);
        if (ticks++ % 4 == 0) {
            var at = mc.hitResult.getLocation();
            mc.level.playLocalSound(at.x, at.y, at.z, SoundEvents.COPPER_HIT, SoundSource.BLOCKS, 0.25F, 0.5F, false);
        }
        progress += player.getAbilities().instabuild ? 1 : ScreenEntity.MINED_LIKE.getDestroyProgress(player, mc.level, screen.getPos());
        if (progress >= 1) {
            ScreenViews.mined(screen);
            target = null;
            progress = 0;
        }
    }

    private static ScreenEntity aimed(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.screen != null || mc.player.isSpectator() || !mc.options.keyAttack.isDown()
            || !ScreenInput.sneaking()) return null;
        return mc.hitResult instanceof EntityHitResult hit && hit.getEntity() instanceof ScreenEntity screen && !screen.isRemoved() ? screen : null;
    }

    /** As the host rules: its owner, the host or an operator breaks a screen. Null when this player may, else why not. */
    private static String refusal(ScreenEntity screen) {
        var mc = Minecraft.getInstance();
        if (ScreenViews.owned(screen) || mc.getSingleplayerServer() != null || mc.player.hasPermissions(2)) return null;
        // A dedicated server has no host, only operators.
        String owner = ScreenViews.ownerName(screen.owner()), host = toomanyagents.ui.Players.host("");
        // As the host says it: no one's screen is only the host's or an operator's to break.
        var who = new java.util.ArrayList<String>();
        if (screen.owner() != null || toomanyagents.TooManyAgentsClient.worldOwner() != null) who.add(owner);
        if (!host.isBlank() && !host.equals(owner)) who.add(host);
        String names = who.isEmpty() ? "an operator" : String.join(", ", who) + " or an operator";
        return "This screen is " + owner + "'s - only " + names + " can break it.";
    }

    /** The crack stage to draw on a screen, 0 to 9, or -1 while it isn't being mined. */
    static int stage(ScreenEntity screen) { return screen == target && progress > 0 ? Math.min(9, (int) (progress * 10)) : -1; }
}
