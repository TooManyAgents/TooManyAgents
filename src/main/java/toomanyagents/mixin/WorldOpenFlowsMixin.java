package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
//? if <26.3
/*import com.llamalad7.mixinextras.sugar.Local;*/
import com.mojang.serialization.Dynamic;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.PackGuard;

/** Opening a world: when an agent's pack stops it loading, the pack goes back or off and the world opens anyway. Safe mode is vanilla's. */
@Mixin(WorldOpenFlows.class)
abstract class WorldOpenFlowsMixin {
    //? if >=26.3 {
    @WrapOperation(method = "openWorldLoadLevelStem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/worldselection/WorldOpenFlows;"
        + "loadWorldStem(Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lcom/mojang/serialization/Dynamic;ZLnet/minecraft/server/packs/repository/PackRepository;)Lnet/minecraft/server/WorldStem;"))
    private WorldStem guardPacks(WorldOpenFlows flows, LevelStorageSource.LevelStorageAccess access, Dynamic<?> data, boolean safeMode,
                                 PackRepository packs, Operation<WorldStem> original) throws Exception {
        if (safeMode) return original.call(flows, access, data, true, packs);
        return PackGuard.open(access.getLevelPath(LevelResource.ROOT), data, packs, changed -> original.call(flows, access, changed, false, packs));
    }
    //?} else {
    /*@WrapOperation(method = "openWorldLoadLevelStem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/worldselection/WorldOpenFlows;"
        + "loadWorldStem(Lcom/mojang/serialization/Dynamic;ZLnet/minecraft/server/packs/repository/PackRepository;)Lnet/minecraft/server/WorldStem;"))
    private WorldStem guardPacks(WorldOpenFlows flows, Dynamic<?> data, boolean safeMode, PackRepository packs, Operation<WorldStem> original,
                                 @Local(argsOnly = true) LevelStorageSource.LevelStorageAccess access) throws Exception {
        if (safeMode) return original.call(flows, data, true, packs);
        return PackGuard.open(access.getLevelPath(LevelResource.ROOT), data, packs, changed -> original.call(flows, changed, false, packs));
    }
    *///?}
}
