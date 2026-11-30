package toomanyagents.mixin;

import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import org.spongepowered.asm.mixin.Mixin;
//? if >=26.3 {
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
//?}

/**
 * An entity chunk saved by an older version is upgraded whole, and an entity type the game's upgrader doesn't know, as
 * ours, stops every entity in the chunk being upgraded: an agent's body there kept 1.21.1's name and equipment. While
 * the chunk upgrades, ours stand in as a vanilla type with nothing of its own to upgrade, so the base data they share
 * with it upgrades too, then they take their own type back. 1.21.1 never upgraded a world we had saved in.
 */
@Mixin(SimpleRegionStorage.class)
abstract class LegacyEntitiesMixin {
    //? if >=26.3 {
    private static final String TYPE = "too_many_agents_type";

    @WrapMethod(method = "upgradeChunkTag(Lnet/minecraft/nbt/CompoundTag;ILnet/minecraft/nbt/CompoundTag;I)Lnet/minecraft/nbt/CompoundTag;")
    private CompoundTag upgradeOurs(CompoundTag chunk, int defaultVersion, CompoundTag context, int target, Operation<CompoundTag> original) {
        if (NbtUtils.getDataVersion(chunk, defaultVersion) >= target || !standIn(chunk.getListOrEmpty("Entities"))) return original.call(chunk, defaultVersion, context, target);
        var upgraded = original.call(chunk, defaultVersion, context, target);
        restore(upgraded.getListOrEmpty("Entities"));
        return upgraded;
    }

    /** Whether any entity here or riding one is ours; each now stands in as a creeper, or a marker when it isn't living. */
    private static boolean standIn(ListTag entities) {
        boolean any = false;
        for (var value : entities) {
            if (!(value instanceof CompoundTag entity)) continue;
            String type = entity.getStringOr("id", "");
            if (type.startsWith("too_many_agents:")) {
                entity.putString(TYPE, type);
                entity.putString("id", entity.contains("Health") ? "minecraft:creeper" : "minecraft:marker");
                any = true;
            }
            any |= standIn(entity.getListOrEmpty("Passengers"));
        }
        return any;
    }

    private static void restore(ListTag entities) {
        for (var value : entities) {
            if (!(value instanceof CompoundTag entity)) continue;
            if (entity.get(TYPE) != null) entity.putString("id", entity.getStringOr(TYPE, ""));
            entity.remove(TYPE);
            restore(entity.getListOrEmpty("Passengers"));
        }
    }
    //?}
}
