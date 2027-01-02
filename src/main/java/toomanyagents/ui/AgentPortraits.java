package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import toomanyagents.Contained;
import toomanyagents.Nbt;
//? if >=26.3 {
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
//?} else
//import net.minecraft.client.gui.screens.inventory.InventoryScreen;

/**
 * The heads of mobs, vanilla or modded, as the game draws a block in a slot. Each is made when it is first seen and kept
 * for every view. A mob whose head can't be told apart shows its whole body, one that can't be drawn its spawn egg,
 * and one without an egg a plain block, or its face from chat when it is ours.
 */
public final class AgentPortraits {
    // Made for at most this long a frame, so many seen at once come in over a few frames.
    private static final long BUDGET = 2_000_000;
    // More than every mob at each size they show at. Beyond it, the ones seen longest ago go.
    private static final int KEPT = 600;
    private static final Map<Key, Portrait> MADE = new LinkedHashMap<>(64, 0.75F, true);
    // By who, as in Key. Making a mob takes a level, but drawing its shape at another size doesn't, as on the title screen.
    private static final Map<String, MobShape> SHAPES = new HashMap<>();
    // Modded agents' own looks, by mob, agent and body, and when to ask again for one that isn't known yet.
    private static final Map<String, CompoundTag> LOOKS = new HashMap<>();
    private static final Map<String, Long> UNKNOWN = new HashMap<>();
    private static final Set<String> EGGLESS = new HashSet<>();
    private static long spent;
    private static boolean stale;
    private static ClientLevel level;
    // The mobs there are to choose from, made ahead one a frame: null until the first answer, how wide, and how many are done.
    private static List<String> ahead;
    private static long askAt;
    private static int aheadWidth, done;

    private AgentPortraits() {}

    /** who: the mob and its looks. width: in the screen's pixels. */
    private record Key(String who, int width) {}

    /** What to draw: a mob in these variants (Variants.of), or wearing this look. */
    private record Subject(String who, String mob, String variants, CompoundTag look) {
        Subject(String mob, String variants) { this(mob + variants, mob, variants, null); }
    }

    /** A mob's portrait. Without a picture it is the mob's spawn egg, its face from chat when it is ours, or else a plain block. */
    record Portrait(Key key, String mob, Picture picture) {
        /** Draws it from its top left corner, tinted by color, -1 for none. */
        void draw(GuiGraphicsExtractor g, float x, float y, int color) {
            if (picture != null) { picture.draw(g, x, y, color); return; }
            float width = key.width / Picture.pixels(g);
            if (!EGGLESS.contains(mob) && egg(g, mob, x, y, width)) return;
            var id = Identifier.tryParse(mob);
            if (id != null && id.getNamespace().equals("too_many_agents")) {
                float face = width * 0.8F;
                g.pose().pushMatrix();
                Draw.translate(g, x + (width - face) / 2, y + (width - face) / 2);
                Draw.scale(g, face / 8);
                Draw.blit(g, id.withPath(name -> "textures/gui/mob_face/" + name + ".png"), 0, 0, 8, 8, 0, 0, 8, 8, 8, 8, color);
                g.pose().popMatrix();
                return;
            }
            MADE.computeIfAbsent(new Key("block", key.width), plain -> new Portrait(plain, "", MobShape.BLANK.picture(true, plain.width))).picture.draw(g, x, y, color);
        }

        /** Draws its shape a unit larger all around, in this color. */
        void outline(GuiGraphicsExtractor g, float x, float y, int color) {
            if (picture == null) return;
            int pixels = Math.max(1, Math.round(Picture.pixels(g)));
            float by = pixels / Picture.pixels(g);
            picture.outline(pixels).draw(g, x - by, y - by, color);
        }
    }

    public static void register() {
        // Once a frame is drawn. Newer versions gather what to draw before RenderFrameEvent.Pre, so a picture let go of there could still be in it.
        Contained.listen(RenderFrameEvent.Post.class, event -> {
            if (spent == 0) makeAhead();
            tidy();
            spent = 0;
        });
    }

    /** Lets go of the pictures that are out of date, and of the oldest past KEPT. */
    private static void tidy() {
        var client = Minecraft.getInstance();
        // Resource packs reload behind an overlay. Until it is gone, what there is stays.
        if (client.gui.overlay() != null) { stale = true; return; }
        if (stale) {
            MADE.values().forEach(AgentPortraits::release);
            MADE.clear();
            SHAPES.clear();
            EGGLESS.clear();
            stale = false;
            done = 0;
        }
        if (level != client.level) {
            level = client.level;
            // An egg can't always be drawn from the title screen.
            EGGLESS.clear();
            if (level == null) {
                MADE.entrySet().removeIf(each -> {
                    if (!LOOKS.containsKey(each.getKey().who)) return false;
                    release(each.getValue());
                    return true;
                });
                SHAPES.keySet().removeAll(LOOKS.keySet());
                LOOKS.clear();
                UNKNOWN.clear();
                ahead = null;
            }
        }
        if (SHAPES.size() > KEPT) SHAPES.clear();
        for (var oldest = MADE.entrySet().iterator(); MADE.size() > KEPT; oldest.remove()) release(oldest.next().getValue());
    }

    private static void release(Portrait portrait) { if (portrait.picture != null) portrait.picture.release(); }

    /** Makes one of the new agent screen's heads. */
    private static void makeAhead() {
        var access = InventoryAgents.access();
        if (level == null || access == null) return;
        if (ahead == null) {
            long now = System.currentTimeMillis();
            if (now < askAt) return;
            askAt = now + 30_000;
            var asked = level;
            access.catalog().thenAccept(catalog -> Minecraft.getInstance().execute(() -> {
                if (level != asked) return;
                done = 0;
                ahead = new ArrayList<>();
                for (var mob : AgentModels.array(catalog, "allMobs")) ahead.add(mob.getAsString());
            }));
            return;
        }
        int width = Math.round(DraftChoices.FACE * InventoryAgents.faceScale() * (float) Minecraft.getInstance().getWindow().getGuiScale());
        if (width != aheadWidth) {
            aheadWidth = width;
            done = 0;
        }
        while (done < ahead.size() && spent == 0) portrait(new Subject(ahead.get(done++), ""), width);
    }

    /** A mob as the game first makes it, in a square, tinted by color, -1 for none. */
    static void render(GuiGraphicsExtractor g, String mob, int x, int y, int size, int color) { square(g, new Subject(mob, ""), x, y, size, color); }

    static void render(GuiGraphicsExtractor g, String mob, int x, int y, int size) { render(g, mob, x, y, size, -1); }

    /** A vanilla or our own mob in these variants (Variants.of). */
    static void render(GuiGraphicsExtractor g, String mob, String variants, int x, int y, int size) { square(g, new Subject(mob, variants), x, y, size, -1); }

    static void render(GuiGraphicsExtractor g, JsonObject agent, int x, int y, int size) { square(g, subject(agent), x, y, size, -1); }

    private static void square(GuiGraphicsExtractor g, Subject subject, int x, int y, int size, int color) {
        var portrait = portrait(subject, Math.round(size * Picture.pixels(g)));
        if (portrait != null) portrait.draw(g, x, y, color);
    }

    /** An agent's, this many pixels wide; null until there is time to make it. */
    static Portrait of(JsonObject agent, int pixels) { return portrait(subject(agent), pixels); }

    private static Portrait portrait(Subject subject, int width) {
        var key = new Key(subject.who, Math.max(1, width));
        var portrait = MADE.get(key);
        if (portrait != null || spent > BUDGET) return portrait;
        var client = Minecraft.getInstance();
        if (client.level == null && !SHAPES.containsKey(subject.who) || client.gui.overlay() != null) return new Portrait(key, subject.mob, null);
        long start = System.nanoTime();
        portrait = new Portrait(key, subject.mob, picture(subject, key));
        MADE.put(key, portrait);
        // At least something, as making one is what counts.
        spent += Math.max(1, System.nanoTime() - start);
        return portrait;
    }

    /** The picture of its head, or else its body, or null when neither comes out. Another mod's mob can fail in any way. */
    private static Picture picture(Subject subject, Key key) {
        try {
            var shape = SHAPES.get(subject.who);
            if (shape == null) {
                var mob = model(subject.mob);
                if (mob == null) return null;
                mob.setId(-1);
                if (subject.look != null) {
                    SpawnGhost.wear(mob, subject.look);
                    // The body alone: no name over it, and nothing in its hands or on it but what its mod gave it.
                    mob.setCustomName(null);
                    for (var slot : EquipmentSlot.values()) if (slot != EquipmentSlot.BODY) mob.setItemSlot(slot, ItemStack.EMPTY);
                } else toomanyagents.Variants.apply(mob, subject.variants);
                shape = MobShape.of(mob);
                SHAPES.put(subject.who, shape);
            }
            var picture = shape.hasHead() ? shape.picture(true, key.width) : null;
            if (picture == null || picture.blank()) picture = shape.picture(false, key.width);
            if (!picture.blank()) return picture;
            LogUtils.getLogger().info("{} can't be pictured, so it shows as its spawn egg", subject.mob);
        } catch (Throwable failure) {
            LogUtils.getLogger().warn("Could not picture {}, so it shows as its spawn egg", subject.mob, failure);
        }
        return null;
    }

    /** Draws the mob's spawn egg, size units wide. Returns false for a mob without one, and for one that fails. */
    private static boolean egg(GuiGraphicsExtractor g, String mob, float x, float y, float size) {
        //? if <26.3
        //var pose = g.pose().last();
        g.pose().pushMatrix();
        try {
            var id = Identifier.tryParse(mob);
            var type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
            var egg = type == null ? null : SpawnEggItem.byId(type)/*? if >=26.3 {*/.orElse(null)/*?}*/;
            if (egg != null) {
                var stack = new ItemStack(egg);
                Draw.translate(g, x, y);
                Draw.scale(g, size / 16);
                g.item(stack, 0, 0);
                return true;
            }
        } catch (Throwable failure) {
            LogUtils.getLogger().warn("Could not draw the spawn egg of {}", mob, failure);
        } finally {
            //? if >=26.3 {
            g.pose().popMatrix();
            //?} else {
            /*// Drawing an item can leave poses of its own behind when it fails.
            while (g.pose().last() != pose) g.pose().popPose();
            *///?}
        }
        EGGLESS.add(mob);
        return false;
    }

    /**
     * An agent's mob with its body's variants (Variants.of). Another mod's mob keeps its looks in fields of its own, so
     * it takes its body's look once this client sees the body. Until then it wears the look the server would give that
     * agent's body where the body was last, and the mob's own before that.
     */
    private static Subject subject(JsonObject agent) {
        String mob = AgentModels.text(agent, "mob");
        if (!toomanyagents.Variants.modded(mob)) return new Subject(mob, AgentModels.text(agent, "variant"));
        // Kept apart, so the body's own look replaces the rolled one once the body is seen.
        String body = AgentModels.text(AgentModels.object(agent, "body"), "entityUuid"), key = mob + " " + AgentModels.text(agent, "id") + " " + body, rolled = key + " rolled";
        if (!LOOKS.containsKey(key) && level != null) {
            // Without either, looked for again each second rather than every frame.
            long now = System.currentTimeMillis();
            if (now >= UNKNOWN.getOrDefault(key, 0L)) {
                UNKNOWN.put(key, now + 1_000);
                find(agent, mob, uuid(body), key, rolled);
            }
        }
        for (String known : new String[]{key, rolled}) if (LOOKS.containsKey(known)) return new Subject(known, mob, "", LOOKS.get(known));
        return new Subject(mob, "");
    }

    private static void find(JsonObject agent, String mob, UUID id, String key, String rolled) {
        var body = level.getEntities().get(id);
        if (body != null) LOOKS.put(key, look(body));
        // Only a loaded body has a height, and the server rolls it in your dimension.
        var at = AgentModels.object(agent, "position");
        if (body != null || LOOKS.containsKey(rolled) || !at.has("x") || !at.has("y") || !at.has("z")
            || !AgentModels.text(at, "dimension").equals(level.dimension().identifier().toString())) return;
        var look = SpawnGhost.look(mob, AgentModels.text(agent, "id"), BlockPos.containing(at.get("x").getAsDouble(), at.get("y").getAsDouble(), at.get("z").getAsDouble()));
        if (!look.isDone()) return;
        if (!look.join().isEmpty()) LOOKS.put(rolled, look.join());
        // The server can't roll it where it isn't loaded, so it's asked again next time.
        else SpawnGhost.forget(look);
    }

    /** The body's look, without its being hurt, dying or on fire, which its portrait would keep for good. */
    private static CompoundTag look(Entity body) {
        var look = Nbt.save(body);
        for (String passing : new String[]{"HurtTime", "DeathTime", "Fire"}) look.remove(passing);
        return look;
    }

    private static UUID uuid(String text) {
        try { return UUID.fromString(text); } catch (IllegalArgumentException none) { return new UUID(0, 0); }
    }

    /** A model of the mob, never spawned or ticked, or null for a mob that isn't a living entity this game knows. */
    private static LivingEntity model(String mob) {
        var id = Identifier.tryParse(mob);
        var type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        return type != null && toomanyagents.Compat.create(type, Minecraft.getInstance().level) instanceof LivingEntity model ? model : null;
    }

    /** A body drawn live, turned a little to its right and seen from a little above, looking toward the mouse. It fits between these bounds. */
    static void body(GuiGraphicsExtractor graphics, LivingEntity body, int x0, int y0, int x1, int y1, int mouseX, int mouseY) {
        float centerX = (x0 + x1) / 2F, centerY = (y0 + y1) / 2F;
        // Animals are about twice as long as they are wide.
        float size = Math.min((y1 - y0) / (body.getBbHeight() * 1.25F), (x1 - x0) / (body.getBbWidth() * 1.9F));
        float turn = 35, look = (float) Math.toDegrees(Math.atan((centerX - mouseX) / 80)) * 0.6F - turn / 2, down = (float) Math.toDegrees(Math.atan((mouseY - centerY) / 80)) * 0.4F;
        var tilt = new Quaternionf().rotateX((float) Math.toRadians(-18));
        var rotation = new Quaternionf().rotateZ((float) Math.PI).mul(tilt);
        var middle = new Vector3f(0, body.getBbHeight() / 2, 0);
        int ticks = body.tickCount;
        body.tickCount = (int) (Minecraft.getInstance().level.getGameTime() % 100_000);
        //? if >=26.3 {
        var state = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(body).createRenderState(body, 1);
        state.shadowPieces.clear();
        state.outlineColor = 0;
        if (state instanceof LivingEntityRenderState living) {
            living.bodyRot = 180 + turn;
            living.yRot = look;
            living.xRot = down;
        }
        // It is drawn apart from the pose, so it takes screen coordinates, with room around it for what sticks out.
        float scale = Draw.poseScale(graphics), left = Draw.poseX(graphics), top = Draw.poseY(graphics);
        graphics.entity(state, size * scale, middle, rotation, tilt, Math.round(left + (x0 - 16) * scale), Math.round(top + (y0 - 16) * scale),
            Math.round(left + (x1 + 16) * scale), Math.round(top + (y1 + 16) * scale));
        //?} else {
        /*float pitch = body.getXRot();
        body.yBodyRot = body.yBodyRotO = 180 + turn;
        body.yHeadRot = body.yHeadRotO = 180 + turn + look;
        body.setYRot(180 + turn);
        body.setXRot(down);
        body.xRotO = down;
        InventoryScreen.renderEntityInInventory(graphics, centerX, centerY, size, middle, rotation, tilt, body);
        // The ghost in the world is this same body. It turns itself to you, but not its head up or down.
        body.setXRot(pitch);
        body.xRotO = pitch;
        *///?}
        body.tickCount = ticks;
    }
}
