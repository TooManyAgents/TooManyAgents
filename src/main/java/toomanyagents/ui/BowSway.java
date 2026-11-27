package toomanyagents.ui;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import toomanyagents.stations.SummoningBow;

/**
 * A held summoning bow's chain and mark rock gently in the bow's plane about the arrow's tip, a little wider as the bow
 * is drawn. It keeps its own time, whatever the player does, and moves a frame every FRAME ticks, as often as the
 * flames on the bow's tips flicker.
 */
final class BowSway {
    /** Seconds per swing, and the swing's half width in degrees at rest and fully drawn. */
    private static final double PERIOD = 2.4, REST = 4, DRAWN = 10;
    /** Ticks per frame, the frametime of the bow textures' animation. */
    private static final int FRAME = 3;

    private BowSway() {}

    /** The degrees a held bow's chain and mark are turned by now, counterclockwise as the sprite faces you. */
    static int degrees(LivingEntity entity, ItemStack stack) {
        double drawn = frame(entity, stack) == 0 ? 0 : Math.min(1, entity.getTicksUsingItem() / FRAME * FRAME / (double) SummoningBow.DRAW);
        int ticks = entity.tickCount / FRAME * FRAME;
        return (int) Math.round(Mth.lerp(drawn, REST, DRAWN) * Math.sin(ticks * 2 * Math.PI / (PERIOD * 20)));
    }

    /** Which sprite the bow shows: 0 at rest, 1 drawing, 2 drawn. */
    static int frame(LivingEntity entity, ItemStack stack) {
        if (entity == null || !entity.isUsingItem() || entity.getUseItem() != stack) return 0;
        return entity.getTicksUsingItem() >= SummoningBow.DRAW ? 2 : 1;
    }
}
