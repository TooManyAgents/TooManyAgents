package toomanyagents;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;

/**
 * Without AI an ender dragon keeps no movement history, so it renders facing one way, never flaps and leaves its
 * parts behind, and players hit and right-click the parts. Called each tick on both sides for agent dragons:
 * the history and part layout follow vanilla's dragon, with wings beating about once a second.
 */
final class DragonBody {
    private DragonBody() {}

    static void pose(EnderDragon dragon) {
        dragon.oFlapTime = (dragon.tickCount - 1) * 0.05F;
        dragon.flapTime = dragon.tickCount * 0.05F;
        // The renderer and the parts read facing and height from this history; the neck and tail trail it.
        // Slotted by tick, so a second call in the same tick changes nothing.
        if (dragon.posPointer < 0) for (var entry : dragon.positions) { entry[0] = dragon.getYRot(); entry[1] = dragon.getY(); }
        dragon.posPointer = dragon.tickCount & 63;
        dragon.positions[dragon.posPointer][0] = dragon.getYRot();
        dragon.positions[dragon.posPointer][1] = dragon.getY();

        double[] now = dragon.getLatencyPos(0, 1), neck = dragon.getLatencyPos(5, 1);
        float pitch = (float) (neck[1] - dragon.getLatencyPos(10, 1)[1]) * 10 * Mth.DEG_TO_RAD;
        float level = Mth.cos(pitch), rise = Mth.sin(pitch);
        float yaw = dragon.getYRot() * Mth.DEG_TO_RAD, sin = Mth.sin(yaw), cos = Mth.cos(yaw);
        float head = (float) (neck[1] - now[1]);
        // Parts: head, neck, body, tail1, tail2, tail3, wing1, wing2.
        place(dragon, 0, sin * 6.5F * level, head + rise * 6.5F, -cos * 6.5F * level);
        place(dragon, 1, sin * 5.5F * level, head + rise * 5.5F, -cos * 5.5F * level);
        place(dragon, 2, sin * 0.5F, 0, -cos * 0.5F);
        for (int k = 0; k < 3; k++) {
            var trail = dragon.getLatencyPos(12 + k * 2, 1);
            float bend = yaw + Mth.wrapDegrees((float) (trail[0] - neck[0])) * Mth.DEG_TO_RAD, length = (k + 1) * 2F;
            place(dragon, 3 + k, -(sin * 1.5F + Mth.sin(bend) * length) * level,
                trail[1] - neck[1] - (length + 1.5F) * rise + 1.5, (cos * 1.5F + Mth.cos(bend) * length) * level);
        }
        place(dragon, 6, cos * 4.5F, 2, sin * 4.5F);
        place(dragon, 7, -cos * 4.5F, 2, -sin * 4.5F);
    }

    private static void place(EnderDragon dragon, int index, double dx, double dy, double dz) {
        var part = dragon.getSubEntities()[index];
        part.xo = part.xOld = part.getX(); part.yo = part.yOld = part.getY(); part.zo = part.zOld = part.getZ();
        part.setPos(dragon.getX() + dx, dragon.getY() + dy, dragon.getZ() + dz);
    }
}
