package toomanyagents.mobs;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Dolphin;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Our own agent bodies. They are ordinary registered mobs, found by the body list the same way as any other mod's.
 * None has spawn rules or a spawn egg, so they appear only as agent bodies (or through /summon), and a summoned one
 * stays like a placed animal instead of despawning the way hostile mobs and dolphins do.
 */
public final class Mobs {
    private static final DeferredRegister<EntityType<?>> TYPES = DeferredRegister.create(Registries.ENTITY_TYPE, "too_many_agents");

    public static final DeferredHolder<EntityType<?>, EntityType<Dolphin>> JONES = TYPES.register("jones",
        () -> EntityType.Builder.of(Dolphin::new, MobCategory.WATER_CREATURE).sized(0.9F, 0.6F).eyeHeight(0.3F)
            .build("too_many_agents:jones"));
    public static final DeferredHolder<EntityType<?>, EntityType<Clawd>> CLAWD = TYPES.register("clawd",
        () -> EntityType.Builder.of(Clawd::new, MobCategory.CREATURE).sized(0.75F, 0.6875F).eyeHeight(0.5F)
            .build("too_many_agents:clawd"));
    public static final DeferredHolder<EntityType<?>, EntityType<Claude>> CLAUDE = TYPES.register("claude",
        () -> EntityType.Builder.of(Claude::new, MobCategory.CREATURE).sized(0.6F, 1.9F).eyeHeight(1.65F)
            .build("too_many_agents:claude"));
    public static final DeferredHolder<EntityType<?>, EntityType<Claude>> HAIKU = TYPES.register("haiku",
        () -> EntityType.Builder.of(Claude::new, MobCategory.CREATURE).sized(0.4F, 1.1F).eyeHeight(0.85F)
            .build("too_many_agents:haiku"));
    public static final DeferredHolder<EntityType<?>, EntityType<Codex>> CODEX = TYPES.register("codex",
        () -> EntityType.Builder.of(Codex::new, MobCategory.CREATURE).sized(0.8F, 1.6F).eyeHeight(1.15F)
            .build("too_many_agents:codex"));

    private Mobs() {}

    public static void register(IEventBus modBus) {
        TYPES.register(modBus);
        NeoForge.EVENT_BUS.addListener((MobDespawnEvent event) -> {
            for (var type : TYPES.getEntries()) if (type.get() == event.getEntity().getType()) event.setResult(MobDespawnEvent.Result.DENY);
        });
        modBus.addListener((EntityAttributeCreationEvent event) -> {
            event.put(JONES.get(), Dolphin.createAttributes().build());
            event.put(CLAWD.get(), Clawd.attributes().build());
            event.put(CLAUDE.get(), Claude.attributes().build());
            event.put(HAIKU.get(), Claude.attributes().build());
            event.put(CODEX.get(), Codex.attributes().build());
        });
        modBus.addListener((net.neoforged.neoforge.event.entity.EntityAttributeModificationEvent event) -> {
            // Any body can attack: at least with a player's bare hand, and held weapons add on top.
            for (var type : event.getTypes())
                if (!event.has(type, Attributes.ATTACK_DAMAGE)) event.add(type, Attributes.ATTACK_DAMAGE, 1.0);
        });
        modBus.addListener((EntityRenderersEvent.RegisterLayerDefinitions event) -> {
            event.registerLayerDefinition(JonesRenderer.GEAR, JonesRenderer::gear);
            event.registerLayerDefinition(ClawdRenderer.LAYER, ClawdRenderer::layer);
            event.registerLayerDefinition(ClaudeRenderer.LAYER, ClaudeRenderer::layer);
            event.registerLayerDefinition(ClaudeRenderer.BABY_LAYER, ClaudeRenderer::babyLayer);
            event.registerLayerDefinition(CodexRenderer.LAYER, CodexRenderer::layer);
        });
        modBus.addListener((EntityRenderersEvent.AddLayers event) -> HeldItemLayer.addWhereMissing(event));
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> {
            event.registerEntityRenderer(JONES.get(), JonesRenderer::new);
            event.registerEntityRenderer(CLAWD.get(), ClawdRenderer::new);
            event.registerEntityRenderer(CLAUDE.get(), context -> new ClaudeRenderer(context, false));
            event.registerEntityRenderer(HAIKU.get(), context -> new ClaudeRenderer(context, true));
            event.registerEntityRenderer(CODEX.get(), CodexRenderer::new);
        });
    }
}
