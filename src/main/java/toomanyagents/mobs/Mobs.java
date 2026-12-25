package toomanyagents.mobs;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import toomanyagents.Compat;

/**
 * Our own agent bodies. They are ordinary registered mobs, found by the body list the same way as any other mod's.
 * None has spawn rules or a spawn egg, so they appear only as agent bodies (or through /summon), and a summoned one
 * stays like a placed animal instead of despawning.
 */
public final class Mobs {
    private static final DeferredRegister<EntityType<?>> TYPES = DeferredRegister.create(Registries.ENTITY_TYPE, "too_many_agents");

    public static final DeferredHolder<EntityType<?>, EntityType<Clawd>> CLAWD = TYPES.register("clawd",
        () -> EntityType.Builder.of(Clawd::new, MobCategory.CREATURE).sized(0.75F, 0.6875F).eyeHeight(0.5F)
            .build(Compat.entityId("clawd")));
    public static final DeferredHolder<EntityType<?>, EntityType<Claude>> CLAUDE = TYPES.register("claude",
        // Its spark reaches about half a block over its head, so its nametag sits above that.
        // Riding, it sits on its hips as a zombie does, three quarters of a block down.
        () -> EntityType.Builder.of(Claude::new, MobCategory.CREATURE).sized(0.6F, 1.9F).eyeHeight(1.65F).nameTagOffset(2.15F).ridingOffset(-0.7F)
            .build(Compat.entityId("claude")));
    public static final DeferredHolder<EntityType<?>, EntityType<Codex>> CODEX = TYPES.register("codex",
        // Its eyes are taken from the top of its screen, just over a block up, so it sees over a block and out of shallow water.
        () -> EntityType.Builder.of(Codex::new, MobCategory.CREATURE).sized(0.7F, 1.15F).eyeHeight(1.05F)
            .build(Compat.entityId("codex")));

    private Mobs() {}

    public static void register(IEventBus modBus) {
        TYPES.register(modBus);
        toomanyagents.Contained.listen(MobDespawnEvent.class, event -> {
            for (var type : TYPES.getEntries()) if (type.get() == event.getEntity().getType()) event.setResult(MobDespawnEvent.Result.DENY);
        });
        modBus.addListener((EntityAttributeCreationEvent event) -> {
            event.put(CLAWD.get(), Clawd.attributes().build());
            event.put(CLAUDE.get(), Claude.attributes().build());
            event.put(CODEX.get(), Codex.attributes().build());
        });
        modBus.addListener((net.neoforged.neoforge.event.entity.EntityAttributeModificationEvent event) -> {
            // Any body can attack: at least with a player's bare hand, and held weapons add on top.
            for (var type : event.getTypes())
                if (!event.has(type, Attributes.ATTACK_DAMAGE)) event.add(type, Attributes.ATTACK_DAMAGE, 1.0);
        });
    }
}
