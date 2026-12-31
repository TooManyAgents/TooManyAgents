package toomanyagents.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import toomanyagents.AgentRules;

/** An agent's spider climbs a ladder as other mobs do, not only while it pushes against a wall. */
@Mixin(Spider.class)
abstract class AgentSpiderClimbsMixin extends Monster {
    AgentSpiderClimbsMixin(EntityType<? extends Monster> type, Level level) { super(type, level); }

    @ModifyReturnValue(method = "onClimbable", at = @At("RETURN"))
    private boolean orOnLadder(boolean climbing) { return climbing || AgentRules.isAgent(this) && super.onClimbable(); }
}
