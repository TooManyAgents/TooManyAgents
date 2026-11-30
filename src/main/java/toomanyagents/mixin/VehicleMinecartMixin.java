package toomanyagents.mixin;

//? if >=26.3 {
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.minecart.MinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.OldMinecartBehavior;
//?} else
/*import net.minecraft.core.BlockPos;*/
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
//? if <26.3
/*import net.minecraft.world.level.block.state.BlockState;*/
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.ScriptVehicleControls;

//? if >=26.3 {
// Rail movement lives in the cart's behaviour, the old one or the experimental new one.
@Mixin({OldMinecartBehavior.class, NewMinecartBehavior.class})
abstract class VehicleMinecartMixin extends MinecartBehavior {
    private VehicleMinecartMixin(AbstractMinecart cart) { super(cart); }

    @Inject(method = "moveAlongTrack", at = @At("HEAD"), cancellable = true)
    private void ownedRailBounds(ServerLevel level, CallbackInfo callback) {
        if (!ScriptVehicleControls.allowRailTick(minecart)) callback.cancel();
    }

    @Redirect(method = {"moveAlongTrack", "calculatePlayerInputSpeed"}, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/vehicle/minecart/AbstractMinecart;getFirstPassenger()Lnet/minecraft/world/entity/Entity;"))
    //?} else {
/*@Mixin(AbstractMinecart.class)
abstract class VehicleMinecartMixin {
    @Inject(method = "moveAlongTrack", at = @At("HEAD"), cancellable = true)
    private void ownedRailBounds(BlockPos rail, BlockState state, CallbackInfo callback) {
        if (!ScriptVehicleControls.allowRailTick((AbstractMinecart) (Object) this)) callback.cancel();
    }

    @Redirect(method = "moveAlongTrack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/vehicle/minecart/AbstractMinecart;getFirstPassenger()Lnet/minecraft/world/entity/Entity;"))
    *///?}
    private Entity ownedPushInput(AbstractMinecart cart) {
        return ScriptVehicleControls.minecartInput(cart, cart.getFirstPassenger());
    }
}
