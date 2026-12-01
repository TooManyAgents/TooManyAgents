package toomanyagents.mobs;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/** How our own bodies look, and what every body holds. Client only. */
public final class MobRenderers {
    private MobRenderers() {}

    public static void register(IEventBus modBus) {
        modBus.addListener((EntityRenderersEvent.RegisterLayerDefinitions event) -> {
            event.registerLayerDefinition(ClawdRenderer.LAYER, ClawdRenderer::layer);
            event.registerLayerDefinition(ClaudeRenderer.LAYER, ClaudeRenderer::layer);
            event.registerLayerDefinition(ClaudeRenderer.BABY_LAYER, ClaudeRenderer::babyLayer);
            event.registerLayerDefinition(CodexRenderer.LAYER, CodexRenderer::layer);
        });
        modBus.addListener((EntityRenderersEvent.AddLayers event) -> HeldItemLayer.addWhereMissing(event));
        //? if >=26.3
        modBus.addListener((net.neoforged.neoforge.client.renderstate.RegisterRenderStateModifiersEvent event) -> HeldItemLayer.gather(event));
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> {
            event.registerEntityRenderer(Mobs.CLAWD.get(), ClawdRenderer::new);
            event.registerEntityRenderer(Mobs.CLAUDE.get(), context -> new ClaudeRenderer(context, false));
            event.registerEntityRenderer(Mobs.SMALL_CLAUDE.get(), context -> new ClaudeRenderer(context, true));
            event.registerEntityRenderer(Mobs.CODEX.get(), CodexRenderer::new);
        });
    }
}
