package toomanyagents.ui;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import toomanyagents.stations.SummoningBow;

/**
 * A held summoning bow's chain and mark rock gently in the bow's plane about the arrow's tip, a little wider as the bow
 * is drawn. It keeps its own time, whatever the player does, and shows in steps of STEP degrees.
 */
final class BowSway {
    /** Seconds per swing, the swing's half width in degrees at rest and fully drawn, and the step it shows in. */
    private static final double PERIOD = 2.4, REST = 4, DRAWN = 10, STEP = 2;

    private BowSway() {}

    /** The degrees a held bow's chain and mark are turned by now, counterclockwise as the sprite faces you. */
    static int degrees(LivingEntity entity, ItemStack stack) {
        double drawn = frame(entity, stack) == 0 ? 0 : Math.min(1, entity.getTicksUsingItem() / (double) SummoningBow.DRAW);
        double angle = Mth.lerp(drawn, REST, DRAWN) * Math.sin(entity.tickCount * 2 * Math.PI / (PERIOD * 20));
        return (int) (Math.round(angle / STEP) * STEP);
    }

    /** Which sprite the bow shows: 0 at rest, 1 drawing, 2 drawn. */
    static int frame(LivingEntity entity, ItemStack stack) {
        if (entity == null || !entity.isUsingItem() || entity.getUseItem() != stack) return 0;
        return entity.getTicksUsingItem() >= SummoningBow.DRAW ? 2 : 1;
    }
}
