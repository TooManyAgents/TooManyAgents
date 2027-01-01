package toomanyagents.mobs;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.client.model.ArmedModel;
//? if >=26.3 {
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
//?} else {
/*import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import java.util.LinkedHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.InteractionHand;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
*///?}
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.BeaconBeamBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.TintedGlassBlock;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Draws a mob that comes in variants, each with a model and textures of its own (Mobs.VARIANTS). */
//? if >=26.3 {
final class VariantRenderer<T extends VariantMob> extends MobRenderer<T, VariantRenderer.State, VariantRenderer.Model> {
//?} else
//final class VariantRenderer<T extends VariantMob> extends MobRenderer<T, VariantRenderer.Model<T>> {
    static final int FULL_BRIGHT = 0xF000F0;

    private final Map<String, Look/*? if <26.3 {*//*<T>*//*?}*/> looks = new HashMap<>();

    /** A variant's model and texture, and its textures of what glows and what is see-through, null without any. */
    //? if >=26.3 {
    private record Look(Model model, Identifier texture, @Nullable Identifier glow, @Nullable Identifier clear) {}

    VariantRenderer(EntityRendererProvider.Context context, String mob, Function<String, LayerDefinition> shape, Function<ModelPart, Model> model, float shadow) {
    //?} else {
    /*private record Look<T extends VariantMob>(Model<T> model, Identifier texture, @Nullable Identifier glow, @Nullable Identifier clear) {}

    VariantRenderer(EntityRendererProvider.Context context, String mob, Function<String, LayerDefinition> shape, Function<ModelPart, Model<T>> model, float shadow) {
    *///?}
        super(context, null, shadow);
        for (String variant : Mobs.variants(mob)) {
            String name = name(mob, variant);
            looks.put(variant, new Look/*? if <26.3 {*//*<>*//*?}*/(model.apply(shape.apply(name).bakeRoot()), texture(name),
                textureIfAny(context, name + "_glow"), textureIfAny(context, name + "_clear")));
        }
        this.model = looks.get(Mobs.variants(mob).getFirst()).model;
        //? if >=26.3 {
        addLayer(new ItemInHandLayer<>(this));
        //?} else
        //addLayer(new ItemInHandLayer<>(this, context.getItemInHandRenderer()));
        addLayer(new GlowAndClear());
    }

    /** What a variant's shape and textures go by. */
    private static String name(String mob, String variant) {
        return variant.isEmpty() ? mob : mob + "/" + variant;
    }

    private static Identifier texture(String name) {
        return Identifier.fromNamespaceAndPath("too_many_agents", "textures/entity/" + name + ".png");
    }

    //? if <26.3 {
    /*// See-through parts in the level wait here to be drawn after water and stained glass, as see-through particles are, or they would hide them.
    private static final MultiBufferSource.BufferSource CLEAR = clearBuffers();
    private static boolean inLevel;

    private static MultiBufferSource.BufferSource clearBuffers() {
        var buffers = new LinkedHashMap<RenderType, ByteBufferBuilder>();
        Mobs.VARIANTS.forEach((mob, variants) -> variants.forEach(variant ->
            buffers.put(RenderType.entityTranslucentCull(texture(name(mob, variant) + "_clear")), new ByteBufferBuilder(1536))));
        return MultiBufferSource.immediateWithBuffers(buffers, new ByteBufferBuilder(1536));
    }

    static void drawClear(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) inLevel = true;
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        inLevel = false;
        CLEAR.endBatch();
    }
    *///?}

    private static @Nullable Identifier textureIfAny(EntityRendererProvider.Context context, String name) {
        var texture = texture(name);
        return context.getResourceManager().getResource(texture).isPresent() ? texture : null;
    }

    /** All of a Wisp glows. */
    @Override
    protected int getBlockLightLevel(T mob, BlockPos pos) {
        return mob.getType() == Mobs.WISP.get() ? 15 : super.getBlockLightLevel(mob, pos);
    }

    //? if >=26.3 {
    @Override
    public State createRenderState() {
        return new State();
    }

    @Override
    public void extractRenderState(T mob, State state, float partialTick) {
        super.extractRenderState(mob, state, partialTick);
        ArmedEntityRenderState.extractArmedEntityRenderState(mob, state, itemModelResolver, partialTick);
        state.look = looks.get(mob.variant());
        state.id = mob.getId();
        state.rightShield = MobRenderers.raisesShield(mob, HumanoidArm.RIGHT);
        state.leftShield = MobRenderers.raisesShield(mob, HumanoidArm.LEFT);
        state.rightLoose = looseHand(mob, -1, partialTick);
        state.leftLoose = looseHand(mob, 1, partialTick);
        state.duck = duck(mob, partialTick);
        // One drawn for a picture isn't in the level, and nothing is in front of it.
        state.behindGlass = state.look.clear != null && mob.level().getEntity(mob.getId()) == mob && behindGlass(mob);
    }

    @Override
    public void submit(State mob, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
        model = mob.look.model;
        mob.camera = camera.orientation;
        super.submit(mob, pose, collector, camera);
    }

    @Override
    public Identifier getTextureLocation(State mob) {
        return mob.look.texture;
    }

    static final class State extends ArmedEntityRenderState {
        private Look look;
        private int id;
        private boolean rightShield, leftShield;
        private @Nullable Vec3 rightLoose, leftLoose;
        private float duck;
        private boolean behindGlass;
        private Quaternionf camera = new Quaternionf();
        private Vector3f viewer = new Vector3f();
    }
    //?} else {
    /*@Override
    public void render(T mob, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        model = looks.get(mob.variant()).model;
        super.render(mob, yaw, partialTick, pose, buffers, light);
    }

    @Override
    public Identifier getTextureLocation(T mob) {
        return looks.get(mob.variant()).texture;
    }
    *///?}

    private static @Nullable Vec3 looseHand(VariantMob mob, int side, float partialTick) {
        return mob instanceof Wisp wisp ? wisp.looseHand(side, partialTick) : null;
    }

    private static float duck(VariantMob mob, float partialTick) {
        return mob instanceof Wisp wisp ? wisp.duck(partialTick) : 0;
    }

    /** Whether water or glass may be between the viewer and it. They hide what is drawn after them, so its see-through parts can't wait. */
    private boolean behindGlass(T mob) {
        var camera = entityRenderDispatcher.camera;
        if (camera == null) return false;
        var level = mob.level();
        var from = camera/*? if >=26.3 {*/.position()/*?} else {*//*.getPosition()*//*?}*/;
        boolean bothUnderWater = mob.isEyeInFluid(FluidTags.WATER) && level.getFluidState(BlockPos.containing(from)).is(FluidTags.WATER);
        return BlockGetter.traverseBlocks(from, mob.getEyePosition(), level, (blocks, pos) -> {
            var state = blocks.getBlockState(pos);
            return tints(state.getBlock()) || !bothUnderWater && state.getFluidState().is(FluidTags.WATER) ? true : null;
        }, blocks -> false);
    }

    /** Whether a block is see-through as stained glass is, rather than with holes as clear glass is, which hide nothing. */
    private static boolean tints(Block block) {
        return block instanceof BeaconBeamBlock || block instanceof TintedGlassBlock
            || block instanceof HalfTransparentBlock && !(block instanceof TransparentBlock);
    }

    /** The turn that faces a part of the model to the viewer, for a model drawn at this pose. */
    private static Vector3f toward(Quaternionf camera, PoseStack pose) {
        // The camera's right and up, as the model sees them. A picture of a mob may be mirrored, so forward follows from them.
        var turn = new Matrix3f(pose.last().pose()).transpose().mul(new Matrix3f().rotation(camera));
        var right = turn.getColumn(0, new Vector3f()).normalize();
        var up = turn.getColumn(1, new Vector3f()).normalize();
        return turn.set(right, up, right.cross(up, new Vector3f())).getEulerAnglesZYX(new Vector3f());
    }

    /** Draws the model again in its glowing and see-through textures, which are empty but for those parts. */
    //? if >=26.3 {
    private final class GlowAndClear extends RenderLayer<State, Model> {
        GlowAndClear() {
            super(VariantRenderer.this);
        }

        @Override
        public void submit(PoseStack pose, SubmitNodeCollector collector, int light, State mob, float headYaw, float headPitch) {
            if (mob.isInvisible) return;
            if (mob.look.glow != null) draw(pose, collector, FULL_BRIGHT, mob, RenderTypes.entityCutout(mob.look.glow));
            if (mob.look.clear == null) return;
            mob.viewer = toward(mob.camera, pose);
            var type = RenderTypes.entityTranslucentCull(mob.look.clear);
            // Drawn after water and stained glass, as see-through particles are, or it would hide them.
            if (!mob.behindGlass && collector.order(1) instanceof SubmitNodeCollection nodes) {
                nodes.afterTerrain.submit(new ModelFeatureRenderer.Submit<>(type, pose.last().copy(), getParentModel(), mob, light, getOverlayCoords(mob, 0), -1, null, null));
            } else {
                draw(pose, collector, light, mob, type);
            }
        }

        private void draw(PoseStack pose, SubmitNodeCollector collector, int light, State mob, RenderType type) {
            collector.order(1).submitModel(getParentModel(), mob, pose, type, light, getOverlayCoords(mob, 0), mob.outlineColor);
        }
    }
    //?} else {
    /*private final class GlowAndClear extends RenderLayer<T, Model<T>> {
        GlowAndClear() {
            super(VariantRenderer.this);
        }

        @Override
        public void render(PoseStack pose, MultiBufferSource buffers, int light, T mob, float walk, float walkAmount, float partialTick,
                           float age, float headYaw, float headPitch) {
            if (mob.isInvisible()) return;
            var look = looks.get(mob.variant());
            if (look.glow != null) draw(pose, buffers, FULL_BRIGHT, mob, RenderType.entityCutoutNoCull(look.glow));
            if (look.clear == null) return;
            getParentModel().face(toward(entityRenderDispatcher.cameraOrientation(), pose));
            // In a GUI they are drawn at once, and in a shader pack's shadows, which it draws with buffers of its own.
            var game = Minecraft.getInstance();
            boolean wait = inLevel && game.levelRenderer.renderBuffers == game.renderBuffers() && !behindGlass(mob);
            draw(pose, wait ? CLEAR : buffers, light, mob, RenderType.entityTranslucentCull(look.clear));
        }

        private void draw(PoseStack pose, MultiBufferSource buffers, int light, T mob, RenderType type) {
            getParentModel().renderToBuffer(pose, buffers.getBuffer(type), light, getOverlayCoords(mob, 0));
        }
    }
    *///?}

    /** How a mob is moving this frame. Angles are in degrees, stride and swing from 0 to 1, and id, from 0 to 99, sets one mob apart from the next. A loose hand is where Wisp.looseHand has it, and duck is Wisp.duck's. */
    record Motion(int id, float age, float walk, float stride, float headYaw, float headPitch, float swing, boolean leftSwings,
                  boolean rightShield, boolean leftShield, @Nullable Vec3 rightLoose, @Nullable Vec3 leftLoose, float duck) {}

    //? if >=26.3 {
    abstract static class Model extends EntityModel<State> implements ArmedModel<State> {
        Model(ModelPart root) {
            super(root, RenderTypes::entityCutout);
        }

        @Override
        public void setupAnim(State mob) {
            super.setupAnim(mob);
            boolean leftSwings = mob.currentSwing != null && mob.currentSwing.hand().asArm(mob.mainArm) == HumanoidArm.LEFT;
            move(new Motion(Math.floorMod(mob.id, 100), mob.ageInTicks, mob.walkAnimationPos, Math.min(mob.walkAnimationSpeed, 1), mob.yRot, mob.xRot,
                mob.swingAnimation, leftSwings, mob.rightShield, mob.leftShield,
                mob.rightLoose, mob.leftLoose, mob.duck));
            face(mob.viewer);
        }
    //?} else {
    /*abstract static class Model<T extends VariantMob> extends HierarchicalModel<T> implements ArmedModel {
        private final ModelPart root;

        Model(ModelPart root) {
            super(RenderType::entityCutoutNoCull);
            this.root = root;
        }

        @Override
        public ModelPart root() {
            return root;
        }

        @Override
        public void setupAnim(T mob, float walk, float walkAmount, float age, float headYaw, float headPitch) {
            root.getAllParts().forEach(ModelPart::resetPose);
            boolean leftSwings = (mob.swingingArm == InteractionHand.OFF_HAND) != (mob.getMainArm() == HumanoidArm.LEFT);
            move(new Motion(Math.floorMod(mob.getId(), 100), age, walk, Math.min(walkAmount, 1), headYaw, headPitch, attackTime, leftSwings,
                MobRenderers.raisesShield(mob, HumanoidArm.RIGHT), MobRenderers.raisesShield(mob, HumanoidArm.LEFT),
                looseHand(mob, -1, age - mob.tickCount), looseHand(mob, 1, age - mob.tickCount), duck(mob, age - mob.tickCount)));
        }

    *///?}

        /** Poses the model, from rest. */
        abstract void move(Motion mob);

        /** Turns what always faces the viewer, by angles as a part's rotation has them. */
        void face(Vector3f viewer) {}

        /** The parts from the model's root to a hand, whose last is where the hand grips. */
        abstract List<ModelPart> hand(HumanoidArm side);

        @Override
        public void translateToHand(/*? if >=26.3 {*/State mob, /*?}*/HumanoidArm side, PoseStack pose) {
            for (var part : hand(side)) part.translateAndRotate(pose);
            // Items are sized for a player, and placed from its shoulder: 10px down the arm, 1px out and 2px ahead.
            pose.scale(0.6F, 0.6F, 0.6F);
            pose.translate((side == HumanoidArm.RIGHT ? 1 : -1) / 16F, -10 / 16F, 2 / 16F);
        }
    }
}
