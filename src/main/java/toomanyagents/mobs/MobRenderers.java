package toomanyagents.mobs;

import net.minecraft.client.model.geom.builders.LayerDefinition;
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
}
