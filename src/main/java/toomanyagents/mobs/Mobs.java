package toomanyagents.mobs;

import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.state.BlockState;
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

    /**
     * The mobs that come in variants, which are all as likely. To add one, name it here and add its texture,
     * textures/entity/MOB/VARIANT.png, with VARIANT_glow.png for what gives light and VARIANT_clear.png for what is
     * see-through, if it has them. Add its boxes to RobotModel.shape or WispModel.shape if they aren't its mob's usual ones.
     * Worlds save the names, so don't change one.
     */
    static final Map<String, List<String>> VARIANTS = Map.of(
        "clanker", List.of("handheld", "coastal", "sentry", "radio", "headphones"),
        "clinker", List.of("knit", "oak", "crafter", "spring", "amber"),
        "wisp", List.of("teal", "fire", "coral", "azure", "moon"),
        "elder_wisp", List.of("teal", "fire", "coral", "azure", "moon"));

    public static final DeferredHolder<EntityType<?>, EntityType<Clawd>> CLAWD = TYPES.register("clawd",
        () -> EntityType.Builder.of(Clawd::new, MobCategory.CREATURE).sized(0.75F, 0.6875F).eyeHeight(0.5F)
            .build(Compat.entityId("clawd")));
    public static final DeferredHolder<EntityType<?>, EntityType<Claude>> CLAUDE = TYPES.register("claude",
        // Its spark reaches about half a block over its head, so its nametag sits above that.
        // Riding, it sits on its hips as a zombie does, three quarters of a block down.
        () -> EntityType.Builder.of(Claude::new, MobCategory.CREATURE).sized(0.6F, 1.9F).eyeHeight(1.65F).nameTagOffset(2.15F).ridingOffset(-0.7F)
            .build(Compat.entityId("claude")));
    public static final DeferredHolder<EntityType<?>, EntityType<Robot>> CODEX = TYPES.register("codex",
        // Its eyes are taken from the top of its screen, just over a block up, so it sees over a block and out of shallow water.
        () -> EntityType.Builder.of(Robot::new, MobCategory.CREATURE).sized(0.7F, 1.15F).eyeHeight(1.05F)
            .build(Compat.entityId("codex")));
    public static final DeferredHolder<EntityType<?>, EntityType<Robot>> CLANKER = TYPES.register("clanker",
        // The size of Codex. Its nametag clears the cube on a rod that some have.
        () -> EntityType.Builder.of(Robot::new, MobCategory.CREATURE).sized(0.7F, 1.15F).eyeHeight(1.05F).nameTagOffset(1.35F)
            .build(Compat.entityId("clanker")));
    public static final DeferredHolder<EntityType<?>, EntityType<Robot>> CLINKER = TYPES.register("clinker",
        () -> EntityType.Builder.of(Robot::new, MobCategory.CREATURE).sized(0.7F, 1.25F).eyeHeight(1.05F)
            .build(Compat.entityId("clinker")));
    // Tracked as far and as often as an allay, so their flight is as smooth.
    public static final DeferredHolder<EntityType<?>, EntityType<Wisp>> WISP = TYPES.register("wisp",
        () -> EntityType.Builder.of(Wisp::new, MobCategory.CREATURE).sized(0.5F, 0.75F).eyeHeight(0.44F)
            .clientTrackingRange(8).updateInterval(2).build(Compat.entityId("wisp")));
    public static final DeferredHolder<EntityType<?>, EntityType<Wisp>> ELDER_WISP = TYPES.register("elder_wisp",
        // It fits through a hole one block high, ducking its hood (Wisp.duck).
        () -> EntityType.Builder.of(Wisp::new, MobCategory.CREATURE).sized(0.6F, 0.95F).eyeHeight(0.9F).nameTagOffset(1.25F)
            .clientTrackingRange(8).updateInterval(2).build(Compat.entityId("elder_wisp")));

    private Mobs() {}

    /** The names of a mob's variants, or one empty name for a mob without any. */
    static List<String> variants(String mob) {
        return VARIANTS.getOrDefault(mob, List.of(""));
    }

    /** The sound a block makes underfoot, lighter and higher than under a player. */
    static void playSmallStep(Mob mob, BlockPos pos, BlockState state) {
        //? if >=26.3 {
        state.playStepSound(mob.level(), pos, mob, 0.1F, 1.2F);
        //?} else {
        /*var sound = state.getSoundType(mob.level(), pos, mob);
        mob.playSound(sound.getStepSound(), sound.getVolume() * 0.1F, sound.getPitch() * 1.2F);
        *///?}
    }

    public static void register(IEventBus modBus) {
        TYPES.register(modBus);
        toomanyagents.Contained.listen(MobDespawnEvent.class, event -> {
            for (var type : TYPES.getEntries()) if (type.get() == event.getEntity().getType()) event.setResult(MobDespawnEvent.Result.DENY);
        });
        modBus.addListener((EntityAttributeCreationEvent event) -> {
            event.put(CLAWD.get(), Clawd.attributes().build());
            event.put(CLAUDE.get(), Claude.attributes().build());
            for (var robot : List.of(CODEX, CLANKER, CLINKER)) event.put(robot.get(), Robot.attributes().build());
            for (var wisp : List.of(WISP, ELDER_WISP)) event.put(wisp.get(), Wisp.attributes().build());
        });
        modBus.addListener((net.neoforged.neoforge.event.entity.EntityAttributeModificationEvent event) -> {
            // Any body can attack: at least with a player's bare hand, and held weapons add on top.
            for (var type : event.getTypes())
                if (!event.has(type, Attributes.ATTACK_DAMAGE)) event.add(type, Attributes.ATTACK_DAMAGE, 1.0);
        });
    }
}
