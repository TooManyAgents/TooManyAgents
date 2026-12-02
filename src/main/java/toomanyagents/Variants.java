package toomanyagents;

import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.monster.Enemy;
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

    /**
     * Gives a new body the variants its mob would spawn with where the body stands, by the game's own rules: a wolf's coat
     * and a villager's clothes come from the biome, and a cat's coat is any. A monster keeps its mob's first variant, since
     * spawning one can bring a mount or rider into the world.
     */
    public static void spawn(Mob body) {
        if (of(body).isEmpty() || body instanceof Enemy || !(body.level() instanceof ServerLevel level)
            || !(Compat.create(body.getType(), level) instanceof Mob wild)) return;
        wild.snapTo(body.getX(), body.getY(), body.getZ(), 0, 0);
        wild.finalizeSpawn(level, level.getCurrentDifficultyAt(body.blockPosition()),
            /*? if >=1.21.2 {*/EntitySpawnReason/*?} else {*//*MobSpawnType*//*?}*/.COMMAND, null);
        // The blue axolotl, which the game only breeds, is as rare here as it is bred.
        if (wild instanceof Axolotl && level.getRandom().nextInt(Axolotl.RARE_VARIANT_CHANCE) == 0)
            apply(body, "{Variant:" + Axolotl.Variant.BLUE.getId() + "}");
        else apply(body, of(wild));
    }
}
