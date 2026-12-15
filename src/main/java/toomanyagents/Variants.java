package toomanyagents;

import java.util.List;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.zombie.ZombieVillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
//? if >=1.21.2 {
import net.minecraft.world.entity.EntitySpawnReason;
//?} else
//import net.minecraft.world.entity.MobSpawnType;

/**
 * Which of its mob's variants a body is, such as a cat's coat, a sheep's wool or a villager's clothes and trade. They are
 * written as the tags the mob saves them in, so any mob's are kept without knowing the mob.
 */
public final class Variants {
    // Every tag a vanilla mob saves a variant in. A mob has only its own.
    private static final Set<String> TAGS = Set.of("variant", "sound_variant", "Variant", "Type", "RabbitType", "Color", "VillagerData");

    private Variants() {}

    /** The body's variants, or "" for a mob without any. */
    public static String of(Entity body) {
        var saved = Nbt.save(body);
        var variants = new CompoundTag();
        for (String tag : TAGS) if (saved.contains(tag)) variants.put(tag, saved.get(tag));
        return variants.isEmpty() ? "" : variants.toString();
    }

    /** Gives a body the variants written by of. Only its own mob's change it. */
    public static void apply(Entity body, String variants) {
        var given = Nbt.parse(variants);
        var saved = Nbt.save(body);
        boolean changed = false;
        for (String tag : TAGS) {
            if (!given.contains(tag) || !saved.contains(tag) || given.get(tag).equals(saved.get(tag))) continue;
            saved.put(tag, given.get(tag));
            changed = true;
        }
        if (changed) Nbt.load(body, saved);
    }

    /** Whether the mob comes from another mod, which keeps its looks in its own fields: initialize makes its bodies, not spawn. */
    private static boolean modded(EntityType<?> type) { return modded(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString()); }

    /** Whether the mob, by its id, comes from another mod. */
    public static boolean modded(String mob) {
        return mob.contains(":") && !mob.startsWith("minecraft:") && !mob.startsWith("too_many_agents:");
    }

    /**
     * Initializes a new body of another mod's mob at a position, as a summon command would, before the agent's own
     * settings: its looks and whatever else the mod sets then. Vanilla's and our own mobs are left to spawn. It rides
     * nothing and carries no one, and what it holds and wears comes from its agent's inventory.
     */
    public static void initialize(Mob body, String agentId, Vec3 at) {
        if (!modded(body.getType())) return;
        body.snapTo(at.x, at.y, at.z, body.getYRot(), body.getXRot());
        finalizeSpawn(body, agentId);
        if (body.getVehicle() instanceof Entity mount) { body.stopRiding(); mount.discard(); }
        for (var rider : List.copyOf(body.getPassengers())) { rider.stopRiding(); rider.discard(); }
        // The hands dress every slot but the body's, which stays as the mod made it.
        for (var slot : EquipmentSlot.values()) if (slot != EquipmentSlot.BODY) body.setItemSlot(slot, ItemStack.EMPTY);
    }

    /**
     * Gives a new body the variants its mob would spawn with where the body stands, by the game's own rules: a wolf's coat
     * and a villager's clothes come from the biome, and a cat's coat is any. A monster keeps its mob's first variant, since
     * spawning one can bring a mount or rider into the world.
     */
    public static void spawn(Mob body, String agentId) {
        if (body instanceof ZombieVillager) trade(body, agentId);
        if (modded(body.getType()) || of(body).isEmpty() || body instanceof Enemy || !(body.level() instanceof ServerLevel level)
            || !(Compat.create(body.getType(), level) instanceof Mob wild)) return;
        wild.snapTo(body.getX(), body.getY(), body.getZ(), 0, 0);
        finalizeSpawn(wild, agentId);
        // The blue axolotl, which the game only breeds, is as rare here as it is bred.
        if (wild instanceof Axolotl && RandomSource.create(agentId.hashCode()).nextInt(Axolotl.RARE_VARIANT_CHANCE) == 0)
            apply(body, "{Variant:" + Axolotl.Variant.BLUE.getId() + "}");
        else apply(body, of(wild));
    }

    /** A zombie villager picks its trade by chance as it's made, so it picks again by its agent, and its ghost wears the same. */
    private static void trade(Mob body, String agentId) {
        var professions = BuiltInRegistries.VILLAGER_PROFESSION;
        var saved = Nbt.save(body);
        var data = Nbt.compound(saved, "VillagerData");
        var picked = professions.byId(RandomSource.create(agentId.hashCode()).nextInt(professions.size()));
        data.putString("profession", professions.getKey(picked).toString());
        saved.put("VillagerData", data);
        Nbt.load(body, saved);
    }

    /**
     * How a new body of this mob for this agent looks standing at a spot, as the body made for it there will: saved,
     * so a ghost can wear it before the agent exists. Empty when the mob can't be made.
     */
    public static CompoundTag look(EntityType<?> type, ServerLevel level, String agentId, Vec3 at) {
        if (!(Compat.create(type, level) instanceof Mob body)) return new CompoundTag();
        body.snapTo(at.x, at.y, at.z, 0, 0);
        initialize(body, agentId, at);
        spawn(body, agentId);
        return Nbt.save(body);
    }

    /**
     * Runs the mob's own finalizeSpawn as a summon command would, with its and the level's randoms seeded by the agent
     * (a mod may draw from either), so a body made again for the same agent, or its ghost before, comes out the same.
     */
    private static void finalizeSpawn(Mob body, String agentId) {
        var level = (ServerLevel) body.level();
        body.getRandom().setSeed(agentId.hashCode());
        level.getRandom().setSeed(agentId.hashCode());
        body.finalizeSpawn(level, level.getCurrentDifficultyAt(body.blockPosition()),
            /*? if >=1.21.2 {*/EntitySpawnReason/*?} else {*//*MobSpawnType*//*?}*/.COMMAND, null);
        var fresh = RandomSource.create();
        body.getRandom().setSeed(fresh.nextLong());
        level.getRandom().setSeed(fresh.nextLong());
    }
}
