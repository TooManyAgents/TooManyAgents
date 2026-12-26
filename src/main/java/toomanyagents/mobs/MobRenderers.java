package toomanyagents.mobs;

import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemUseAnimation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/** How our own bodies look, and what every body holds. Client only. */
public final class MobRenderers {
    private MobRenderers() {}

    public static void register(IEventBus modBus) {
        modBus.addListener((EntityRenderersEvent.RegisterLayerDefinitions event) -> {
            event.registerLayerDefinition(ClawdRenderer.LAYER, ClawdRenderer::layer);
            event.registerLayerDefinition(ClaudeRenderer.LAYER, ClaudeRenderer::layer);
            event.registerLayerDefinition(RobotRenderer.layer("codex"), () -> LayerDefinition.create(RobotRenderer.codex(), 64, 32));
        });
        modBus.addListener((EntityRenderersEvent.AddLayers event) -> HeldItemLayer.addWhereMissing(event));
        //? if >=26.3
        modBus.addListener((net.neoforged.neoforge.client.renderstate.RegisterRenderStateModifiersEvent event) -> HeldItemLayer.gather(event));
        //? if >=26.4 {
        var renderers = net.neoforged.neoforge.client.registries.DependentDeferredRegister.createEntityRenderers("too_many_agents");
        renderers.registerRenderer(Mobs.CLAWD, ClawdRenderer::new);
        renderers.registerRenderer(Mobs.CLAUDE, ClaudeRenderer::new);
        renderers.registerRenderer(Mobs.CODEX, context -> new RobotRenderer<>(context, "codex"));
        renderers.register(modBus);
        //?} else {
        /*modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> {
            event.registerEntityRenderer(Mobs.CLAWD.get(), ClawdRenderer::new);
            event.registerEntityRenderer(Mobs.CLAUDE.get(), ClaudeRenderer::new);
            event.registerEntityRenderer(Mobs.CODEX.get(), context -> new RobotRenderer<>(context, "codex"));
        });
        *///?}
    }

    /** How far out the arm is, part of the way through a swing, as vanilla has it: fast out, slow back. */
    static float swing(float attack) {
        float back = 1 - attack;
        return Mth.sin((1 - back * back * back * back) * Mth.PI);
    }

    /** Whether the body holds up a shield on this arm, as a player blocks. */
    static boolean raisesShield(LivingEntity body, HumanoidArm arm) {
        return body.isUsingItem() && body.getUseItem().getUseAnimation() == ItemUseAnimation.BLOCK
            && (body.getUsedItemHand() == InteractionHand.MAIN_HAND) == (body.getMainArm() == arm);
    }
}
