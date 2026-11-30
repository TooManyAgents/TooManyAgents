package toomanyagents.mobs;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.util.ArrayList;
import java.util.Comparator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ArmedModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.monster.illager.IllagerModel;
import net.minecraft.client.model.geom.ModelPart;
//? if >=26.3 {
import com.google.common.reflect.TypeToken;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.entity.state.IllagerRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.context.ContextKey;
import net.minecraft.world.entity.EntityType;
import net.neoforged.neoforge.client.renderstate.RegisterRenderStateModifiersEvent;
//?} else {
/*import java.lang.reflect.Method;
import net.minecraft.client.model.AgeableListModel;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.neoforged.fml.util.ObfuscationReflectionHelper;
*///?}
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.CrossedArmsItemLayer;
import net.minecraft.client.renderer.entity.layers.DolphinCarryingItemLayer;
import net.minecraft.client.renderer.entity.layers.FoxHeldItemLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.panda.Panda;
import net.minecraft.world.entity.monster.illager.AbstractIllager;
import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Shows what a mob holds when its own renderer would not, so any body can be seen carrying its tool or block.
 * A mob with a head carries the item in its mouth as a fox does; one without has it float at its side.
 * Items shrink to suit a small head and are never drawn larger than a player would hold them.
 */
//? if >=26.3 {
final class HeldItemLayer<S extends LivingEntityRenderState, M extends EntityModel<? super S>> extends RenderLayer<S, M> {
    /** What a mob carries this frame, gathered with its render state: the item, and how far through a swing it is. */
    private record Held(ItemStackRenderState item, float swing) {}
    private static final ContextKey<Held> HELD = new ContextKey<>(Identifier.fromNamespaceAndPath("too_many_agents", "held_item"));
    // The mobs whose held item one of these layers draws, and those given vanilla's hand layer.
    private static final Set<EntityType<?>> CARRIED = new HashSet<>(), HANDS = new HashSet<>();
//?} else {
/*final class HeldItemLayer<T extends LivingEntity, M extends EntityModel<T>> extends RenderLayer<T, M> {
    // Vanilla keeps a quadruped's head behind this protected method; overriding classes stop it being widened.
    private static final Method HEAD_PARTS = ObfuscationReflectionHelper.findMethod(AgeableListModel.class, "headParts");
    private final ItemInHandRenderer items;
*///?}
    // A fox's head, which vanilla's mouth-held item is sized for.
    private static final float FOX_HEAD = 8;

    private final String part;
    private final boolean mouth;
    private final float handSize;
    private final float reach;

    /** Carries the item in the mouth of the part named head. */
    //? if >=26.3 {
    HeldItemLayer(RenderLayerParent<S, M> parent) {
        this(parent, "head", 0, 0);
    }
    //?} else {
    /*HeldItemLayer(RenderLayerParent<T, M> parent, ItemInHandRenderer items) {
        this(parent, items, "head", 0, 0);
    }
    *///?}

    /**
     * Holds the item at the outer end of the named part, drawn at that size and gripped that many pixels ahead of the part,
     * so it clears a body the part sits beside. A size of zero carries it in the part's mouth.
     */
    //? if >=26.3 {
    HeldItemLayer(RenderLayerParent<S, M> parent, String part, float handSize, float reach) {
        super(parent);
    //?} else {
    /*HeldItemLayer(RenderLayerParent<T, M> parent, ItemInHandRenderer items, String part, float handSize, float reach) {
        super(parent);
        this.items = items;
    *///?}
        this.part = part;
        this.mouth = handSize == 0;
        this.handSize = handSize;
        this.reach = reach;
    }

    /** Adds the layer to every living mob whose renderer shows no held item of its own. */
    static void addWhereMissing(EntityRenderersEvent.AddLayers event) {
        //? if >=26.3 {
        CARRIED.clear();
        HANDS.clear();
        for (var type : event.getEntityTypes()) {
            if (event.getRenderer(type) instanceof LivingEntityRenderer<?, ?, ?> renderer) add(type, renderer);
        }
        //?} else {
        /*for (var type : event.getEntityTypes()) {
            if (event.getRenderer(type) instanceof LivingEntityRenderer<?, ?> renderer) add(renderer, event.getContext().getItemInHandRenderer());
        }
        *///?}
    }

    //? if >=26.3 {
    /** Gathers, as each mob's render state is extracted, the item a layer added here draws. */
    static void gather(RegisterRenderStateModifiersEvent event) {
        event.registerEntityModifier(new TypeToken<LivingEntityRenderer<LivingEntity, LivingEntityRenderState, ?>>() {}, (mob, state) -> {
            var resolver = Minecraft.getInstance().getItemModelResolver();
            if (HANDS.contains(mob.getType()) && state instanceof ArmedEntityRenderState armed)
                ArmedEntityRenderState.extractArmedEntityRenderState(mob, armed, resolver, state.partialTick);
            if (!CARRIED.contains(mob.getType())) return;
            var stack = mob.getMainHandItem();
            // A sitting panda holds its food in its paws already.
            if (stack.isEmpty() || mob instanceof Panda panda && panda.isSitting()) return;
            var item = new ItemStackRenderState();
            resolver.updateForLiving(item, stack, ItemDisplayContext.GROUND, mob);
            state.setRenderData(HELD, new Held(item, mob.getSwingAnimation(state.partialTick)));
        });
    }

    private static <S extends LivingEntityRenderState, M extends EntityModel<? super S>> void add(EntityType<?> type, LivingEntityRenderer<?, S, M> renderer) {
        // An illager shows its hands only when roused; with its arms folded the item rests in them, as a villager's does.
        if (renderer.getModel() instanceof IllagerModel<?>) {
            CARRIED.add(type);
            renderer.addLayer(new RenderLayer<>(renderer) {
                @Override
                public void submit(PoseStack pose, SubmitNodeCollector collector, int light, S state, float yRot, float xRot) {
                    var held = state.getRenderData(HELD);
                    if (held == null || !(state instanceof IllagerRenderState illager) || illager.armPose != AbstractIllager.IllagerArmPose.CROSSED) return;
                    pose.pushPose();
                    pose.translate(0.0F, 0.4F, -0.4F);
                    rotate(pose, Axis.XP, 180);
                    held.item.submit(pose, collector, light, OverlayTexture.NO_OVERLAY, state.outlineColor);
                    pose.popPose();
                }
            });
            return;
        }
        boolean shown = renderer.layers.stream().anyMatch(layer -> layer instanceof ItemInHandLayer || layer instanceof FoxHeldItemLayer
            || layer instanceof DolphinCarryingItemLayer || layer instanceof CrossedArmsItemLayer || layer instanceof HeldItemLayer);
        // A renderer of ours may have added this layer itself.
        if (renderer.layers.stream().anyMatch(layer -> layer instanceof HeldItemLayer)) CARRIED.add(type);
        if (shown) return;
        // A mob with arms holds things in its hand, once its state can carry them.
        if (renderer.getModel() instanceof ArmedModel && renderer.createRenderState() instanceof ArmedEntityRenderState) {
            HANDS.add(type);
            addHand(renderer);
        } else {
            CARRIED.add(type);
            renderer.addLayer(new HeldItemLayer<>(renderer));
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void addHand(LivingEntityRenderer renderer) {
        renderer.addLayer(new ItemInHandLayer(renderer));
    }

    @Override
    public void submit(PoseStack pose, SubmitNodeCollector collector, int light, S state, float headYaw, float headPitch) {
        var held = state.getRenderData(HELD);
        if (held == null) return;
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a held item", () -> draw(pose, state.ageInTicks, headYaw, headPitch,
            state.boundingBoxWidth, state.boundingBoxHeight, held.swing, held.item.usesBlockLight(),
            () -> held.item.submit(pose, collector, light, OverlayTexture.NO_OVERLAY, state.outlineColor)));
    }
    //?} else {
    /*private static <T extends LivingEntity, M extends EntityModel<T>> void add(LivingEntityRenderer<T, M> renderer, ItemInHandRenderer items) {
        // An illager shows its hands only when roused; with its arms folded the item rests in them, as a villager's does.
        if (renderer.getModel() instanceof IllagerModel<?>) {
            renderer.addLayer(new CrossedArmsItemLayer<>(renderer, items) {
                @Override
                public void render(PoseStack pose, MultiBufferSource buffers, int light, T mob, float walk, float walkAmount,
                                   float partialTick, float age, float headYaw, float headPitch) {
                    if (mob instanceof AbstractIllager illager && illager.getArmPose() == AbstractIllager.IllagerArmPose.CROSSED)
                        super.render(pose, buffers, light, mob, walk, walkAmount, partialTick, age, headYaw, headPitch);
                }
            });
            return;
        }
        boolean shown = renderer.layers.stream().anyMatch(layer -> layer instanceof ItemInHandLayer || layer instanceof FoxHeldItemLayer
            || layer instanceof DolphinCarryingItemLayer || layer instanceof CrossedArmsItemLayer || layer instanceof HeldItemLayer);
        if (shown) return;
        // A mob with arms holds things in its hand.
        if (renderer.getModel() instanceof ArmedModel) addHand(renderer, items);
        else renderer.addLayer(new HeldItemLayer<>(renderer, items));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void addHand(LivingEntityRenderer renderer, ItemInHandRenderer items) {
        renderer.addLayer(new ItemInHandLayer(renderer, items));
    }

    @Override
    public void render(PoseStack pose, MultiBufferSource buffers, int light, T mob, float walk, float walkAmount, float partialTick,
                       float age, float headYaw, float headPitch) {
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a held item", () -> {
            var stack = mob.getMainHandItem();
            // A sitting panda holds its food in its paws already.
            if (stack.isEmpty() || mob instanceof Panda panda && panda.isSitting()) return;
            boolean block = Minecraft.getInstance().getItemRenderer().getModel(stack, mob.level(), mob, 0).isGui3d();
            draw(pose, age, headYaw, headPitch, mob.getBbWidth(), mob.getBbHeight(), mob.getAttackAnim(partialTick), block,
                () -> items.renderItem(mob, stack, ItemDisplayContext.GROUND, false, pose, buffers, light));
        });
    }
    *///?}

    /**
     * Places the item for a mob width by height blocks, attack of the way through a swing, and draws it with item. A block
     * is held differently from a flat item.
     */
    private void draw(PoseStack pose, float age, float headYaw, float headPitch, float width, float height, float attack, boolean block, Runnable item) {
        // The vanilla arm swing: fast out, slow back.
        float back = 1 - attack;
        float swing = Mth.sin((1 - back * back * back * back) * Mth.PI);

        pose.pushPose();
        var holder = holder(pose);
        float size;
        boolean bite = false;
        boolean grip = false;
        if (holder == null) {
            // Beside the body at about shoulder height, bobbing gently; the swing chops it forward.
            pose.translate(-(width / 2 + 0.3F), 1.501F - height * 0.6F + Mth.sin(age * 0.1F) * 0.03F, -0.1F);
            rotate(pose, Axis.XP, 180 - swing * 70);
            size = Mth.clamp(height, 0.5F, 1);
        } else {
            if (mouth) {
                // At the mouth and level with where the mob looks, however its snout is tilted; the swing dips it as a peck.
                pose.translate(holder.mouth.x, holder.mouth.y, holder.mouth.z);
                rotate(pose, Axis.YP, headYaw);
                rotate(pose, Axis.XP, headPitch);
                rotate(pose, Axis.XP, 90 + swing * 50);
                bite = true;
            } else {
                var box = holder.main.cube;
                pose.last().pose().set(holder.main.pose);
                pose.last().normal().set(holder.main.normal);
                // Held as a player holds a tool: handle in the claw, pointing straight ahead and up; the swing chops it forward.
                pose.translate(box.minX / 16, (box.minY + box.maxY) / 32, (box.minZ - reach) / 16);
                rotate(pose, Axis.XP, 180 - swing * 70);
                rotate(pose, Axis.YP, -90);
                rotate(pose, Axis.ZP, -20);
                grip = true;
            }
            size = mouth ? Mth.clamp(holder.width / FOX_HEAD, 0.5F, 1) : handSize;
        }
        // Whatever the mob's own scale, the item is drawn no larger than life.
        float drawn = pose.last().pose().getColumn(0, new Vector3f()).length();
        size = Math.min(size, 1 / drawn);
        pose.scale(size, size, size);
        if (grip && block) {
            // A block rests on the claw, clear of the body.
            pose.translate(0.1F, -0.1F, 0);
        } else if (grip) {
            pose.translate(0.1F, 0.1F, 0);
        } else if (bite && block) {
            // A block is carried whole, just ahead of the mouth.
            pose.translate(0, -0.22F, 0);
        } else if (bite) {
            // Item art runs from the handle at the lower left to the head at the upper right: the handle's end sits just
            // inside the mouth, with the ground pose's own lift taken back out.
            rotate(pose, Axis.ZP, -135);
            pose.translate(0.13F, 0.01F, 0);
        }
        item.run();
        pose.popPose();
    }

    private static void rotate(PoseStack pose, Axis axis, float degrees) {
        //? if >=26.3 {
        pose.rotateDegrees(axis, degrees);
        //?} else
        /*pose.mulPose(axis.rotationDegrees(degrees));*/
    }

    /** Where the holding part is drawn this frame and the box it fills, or null if the model has no such part. */
    private Holder holder(PoseStack pose) {
        //? if >=26.3 {
        ModelPart from = getParentModel().root();
        String within = "/" + part;
        //?} else {
        /*ModelPart from;
        String within;
        if (getParentModel() instanceof HierarchicalModel<?> model) {
            from = model.root();
            within = "/" + part;
        } else if (getParentModel() instanceof AgeableListModel<?> model && mouth) {
            try {
                var heads = ((Iterable<?>) HEAD_PARTS.invoke(model)).iterator();
                if (!heads.hasNext()) return null;
                from = (ModelPart) heads.next();
                within = "";
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(error);
            }
        } else {
            return null;
        }
        *///?}
        // Model space faces -z with y down.
        var model = new Matrix4f(pose.last().pose()).invert();
        var boxes = new ArrayList<Box>();
        from.visit(pose, (at, path, index, cube) -> {
            if (within.isEmpty() || path.endsWith(within) || path.contains(within + "/")) boxes.add(Box.of(model, at, cube));
        });
        // A pose that can't be undone, as when another mod scales the mob to nothing, leaves no box to hold the item by.
        boxes.removeIf(box -> !box.front.isFinite());
        if (boxes.isEmpty()) return null;
        // The head is the forward-most box of any size, and the higher of two level ones, which passes over a long neck behind or below it.
        float largest = (float) boxes.stream().mapToDouble(Box::volume).max().orElseThrow();
        var sizeable = boxes.stream().filter(box -> box.volume() >= largest * 0.3F).toList();
        double foremost = sizeable.stream().mapToDouble(box -> box.front.z).min().orElseThrow();
        var main = sizeable.stream().filter(box -> box.front.z < foremost + 1.5 / 16)
            .min(Comparator.comparingDouble(box -> box.front.y)).orElseThrow();
        // A box that juts out ahead of it, a snout or beak or muzzle, is where the mouth is.
        var cube = main.cube;
        var toMain = new Matrix4f(main.pose).invert();
        float front = cube.minZ;
        float bottom = cube.maxY;
        for (var box : boxes) {
            var at = box.frontBottom(toMain).mul(16);
            float middle = at.y - (box.cube.maxY - box.cube.minY) / 2;
            if (at.z < front && at.x > cube.minX && at.x < cube.maxX && middle > cube.minY - 1 && middle < cube.maxY + 1) {
                front = at.z;
                bottom = at.y;
            }
        }
        float width = (float) sizeable.stream().mapToDouble(box -> box.cube.maxX - box.cube.minX).max().orElseThrow();
        var mouth = new Matrix4f(model).mul(main.pose).transformPosition((cube.minX + cube.maxX) / 32, (bottom - 1) / 16, front / 16, new Vector3f());
        return new Holder(main, mouth, width);
    }

    /** front: the middle of the box's front face in the model's own space. */
    private record Box(Matrix4f pose, Matrix3f normal, ModelPart.Cube cube, Vector3f front) {
        static Box of(Matrix4f model, PoseStack.Pose at, ModelPart.Cube cube) {
            var front = new Matrix4f(model).mul(at.pose()).transformPosition((cube.minX + cube.maxX) / 32, (cube.minY + cube.maxY) / 32, cube.minZ / 16, new Vector3f());
            return new Box(new Matrix4f(at.pose()), new Matrix3f(at.normal()), cube, front);
        }

        float volume() {
            return (cube.maxX - cube.minX) * (cube.maxY - cube.minY) * (cube.maxZ - cube.minZ);
        }

        /** The middle of the bottom edge of the box's front face. */
        Vector3f frontBottom(Matrix4f into) {
            return new Matrix4f(into).mul(pose).transformPosition((cube.minX + cube.maxX) / 32, cube.maxY / 16, cube.minZ / 16, new Vector3f());
        }
    }

    /** The holding box, and the mouth below its front in the model's own space. */
    private record Holder(Box main, Vector3f mouth, float width) {}
}
