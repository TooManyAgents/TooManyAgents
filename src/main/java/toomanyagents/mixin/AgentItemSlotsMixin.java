package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.SlotAccess;
import org.spongepowered.asm.mixin.Mixin;
import toomanyagents.AgentHands;

/** Commands such as /item reach what an agent carries as they do a player's: its hands hold it, and its body only shows it. */
@Mixin(LivingEntity.class)
abstract class AgentItemSlotsMixin {
    // What a species wears on its body, such as a wolf its armour, and a saddle. Hands have no such slots.
    private static final int BODY = 105, SADDLE = 106;

    @WrapMethod(method = "getSlot")
    private SlotAccess ofHands(int slot, Operation<SlotAccess> original) {
        var hands = slot != BODY && slot != SADDLE && (Object) this instanceof Mob mob ? AgentHands.of(mob) : null;
        var access = hands == null ? null : hands.getSlot(slot);
        return access != null ? access : original.call(slot);
    }
}
