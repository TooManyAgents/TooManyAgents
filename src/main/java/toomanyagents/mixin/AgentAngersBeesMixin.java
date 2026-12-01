package toomanyagents.mixin;

import net.minecraft.util.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import toomanyagents.AgentPresence;
import toomanyagents.AgentRules;

/** Bees whose hive is robbed or broken go for the agents nearby as they do the players, each bee picking one of them all. */
@Mixin(BeehiveBlock.class)
abstract class AgentAngersBeesMixin {
    @Inject(method = "angerNearbyBees", at = @At("HEAD"))
    private void angerAtAgents(Level level, BlockPos pos, CallbackInfo callback) {
        if (!(level instanceof ServerLevel server)) return;
        var box = new AABB(pos).inflate(8, 6, 8);
        var agents = AgentPresence.standIns(server).stream()
            .filter(agent -> agent.mortal() && AgentRules.hunted(agent.body) && box.intersects(agent.body.getBoundingBox())).map(agent -> agent.body).toList();
        if (agents.isEmpty()) return;
        int all = agents.size() + level.getEntitiesOfClass(Player.class, box).size();
        // The bees this leaves without a target are the players': vanilla gives them theirs next.
        for (var bee : level.getEntitiesOfClass(Bee.class, box))
            if (bee.getTarget() == null && level.getRandom().nextInt(all) < agents.size()) bee.setTarget(Util.getRandom(agents, level.getRandom()));
    }
}
