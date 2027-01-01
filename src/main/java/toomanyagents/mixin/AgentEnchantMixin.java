package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.commands.EnchantCommand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentHands;

/** /enchant reaches the item in an agent's hands, of which its body only shows a copy. */
@Mixin(EnchantCommand.class)
abstract class AgentEnchantMixin {
    @WrapOperation(method = "enchant", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getMainHandItem()Lnet/minecraft/world/item/ItemStack;"))
    private static ItemStack inHands(LivingEntity target, Operation<ItemStack> original) {
        var hands = target instanceof Mob mob ? AgentHands.of(mob) : null;
        return hands == null ? original.call(target) : hands.getMainHandItem();
    }
}
