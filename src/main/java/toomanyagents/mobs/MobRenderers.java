package toomanyagents.mobs;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/** How our own bodies look, and what every body holds. Client only. */
public final class MobRenderers {
    private MobRenderers() {}

    public static void register(IEventBus modBus) {
        modBus.addListener((EntityRenderersEvent.RegisterLayerDefinitions event) -> {
            event.registerLayerDefinition(JonesRenderer.GEAR, JonesRenderer::gear);
            event.registerLayerDefinition(ClawdRenderer.LAYER, ClawdRenderer::layer);
            event.registerLayerDefinition(ClaudeRenderer.LAYER, ClaudeRenderer::layer);
            event.registerLayerDefinition(ClaudeRenderer.BABY_LAYER, ClaudeRenderer::babyLayer);
            event.registerLayerDefinition(CodexRenderer.LAYER, CodexRenderer::layer);
        });
        modBus.addListener((EntityRenderersEvent.AddLayers event) -> HeldItemLayer.addWhereMissing(event));
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> {
            event.registerEntityRenderer(Mobs.JONES.get(), JonesRenderer::new);
            event.registerEntityRenderer(Mobs.CLAWD.get(), ClawdRenderer::new);
            event.registerEntityRenderer(Mobs.CLAUDE.get(), context -> new ClaudeRenderer(context, false));
            event.registerEntityRenderer(Mobs.HAIKU.get(), context -> new ClaudeRenderer(context, true));
            event.registerEntityRenderer(Mobs.CODEX.get(), CodexRenderer::new);
        });
    }
}
