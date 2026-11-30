package toomanyagents.mobs;

import net.minecraft.core.registries.Registries;
//? if >=1.21.2 {
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
//?}
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Our own agent bodies. They are ordinary registered mobs, found by the body list the same way as any other mod's.
 * None has spawn rules or a spawn egg, so they appear only as agent bodies (or through /summon), and a summoned one
 * stays like a placed animal instead of despawning.
 */
public final class Mobs {
    private static final DeferredRegister<EntityType<?>> TYPES = DeferredRegister.create(Registries.ENTITY_TYPE, "too_many_agents");

    public static final DeferredHolder<EntityType<?>, EntityType<Clawd>> CLAWD = TYPES.register("clawd",
        () -> EntityType.Builder.of(Clawd::new, MobCategory.CREATURE).sized(0.75F, 0.6875F).eyeHeight(0.5F)
            .build(id("clawd")));
    public static final DeferredHolder<EntityType<?>, EntityType<Claude>> CLAUDE = TYPES.register("claude",
        // Its spark reaches about half a block over its head, so its nametag sits above that, as Small Claude's sits over its own.
        () -> EntityType.Builder.of(Claude::new, MobCategory.CREATURE).sized(0.6F, 1.9F).eyeHeight(1.65F).nameTagOffset(2.15F)
            .build(id("claude")));
    public static final DeferredHolder<EntityType<?>, EntityType<Claude>> SMALL_CLAUDE = TYPES.register("small_claude",
        () -> EntityType.Builder.of(Claude::new, MobCategory.CREATURE).sized(0.4F, 1.1F).eyeHeight(0.85F)
            .build(id("small_claude")));
    public static final DeferredHolder<EntityType<?>, EntityType<Codex>> CODEX = TYPES.register("codex",
        () -> EntityType.Builder.of(Codex::new, MobCategory.CREATURE).sized(0.8F, 1.6F).eyeHeight(1.15F)
            .build(id("codex")));

    private Mobs() {}

    //? if >=1.21.2 {
    private static ResourceKey<EntityType<?>> id(String name) {
        return ResourceKey.create(Registries.ENTITY_TYPE, Identifier.fromNamespaceAndPath("too_many_agents", name));
    }
    //?} else {
    /*private static String id(String name) {
        return "too_many_agents:" + name;
    }
    *///?}

    public static void register(IEventBus modBus) {
        TYPES.register(modBus);
        toomanyagents.Contained.listen(MobDespawnEvent.class, event -> {
            for (var type : TYPES.getEntries()) if (type.get() == event.getEntity().getType()) event.setResult(MobDespawnEvent.Result.DENY);
        });
        modBus.addListener((EntityAttributeCreationEvent event) -> {
            event.put(CLAWD.get(), Clawd.attributes().build());
            event.put(CLAUDE.get(), Claude.attributes().build());
            event.put(SMALL_CLAUDE.get(), Claude.attributes().build());
            event.put(CODEX.get(), Codex.attributes().build());
        });
        modBus.addListener((net.neoforged.neoforge.event.entity.EntityAttributeModificationEvent event) -> {
            // Any body can attack: at least with a player's bare hand, and held weapons add on top.
            for (var type : event.getTypes())
                if (!event.has(type, Attributes.ATTACK_DAMAGE)) event.add(type, Attributes.ATTACK_DAMAGE, 1.0);
        });
    }
}
