package toomanyagents.mobs;

//? if >=26.3 {
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
//?} else
//import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

/**
 * Clawd as drawn in the terminal, one quadrant to a pixel wide and two tall, with eyes and legs fattened to 2px:
 * <pre>
 *  ▐▛███▜▌
 * ▝▜█████▛▘
 *   ▘▘ ▝▝
 * </pre>
 * The four legs are staggered front and back so it can walk on them, and a pixel longer so the walk reads.
 */
//? if >=26.3 {
final class ClawdRenderer extends MobRenderer<Clawd, ClawdRenderer.State, ClawdRenderer.Model> {
//?} else
//final class ClawdRenderer extends MobRenderer<Clawd, ClawdRenderer.Model> {
    static final ModelLayerLocation LAYER = new ModelLayerLocation(
        Identifier.fromNamespaceAndPath("too_many_agents", "clawd"), "main");
    private static final Identifier TEXTURE =
        Identifier.fromNamespaceAndPath("too_many_agents", "textures/entity/clawd.png");

    ClawdRenderer(EntityRendererProvider.Context context) {
        super(context, new Model(context.bakeLayer(LAYER)), 0.4F);
        //? if >=26.3 {
        addLayer(new HeldItemLayer<>(this, "right_arm", 0.9F, 3));
        //?} else
        //addLayer(new HeldItemLayer<>(this, context.getItemInHandRenderer(), "right_arm", 0.9F, 3));
    }

    //? if >=26.3 {
    @Override
    public State createRenderState() {
        return new State();
    }

    @Override
    public void extractRenderState(Clawd clawd, State state, float partialTick) {
        super.extractRenderState(clawd, state, partialTick);
        state.id = clawd.getId();
        state.attackTime = clawd.getSwingAnimation(partialTick);
    }

    @Override
    public Identifier getTextureLocation(State clawd) {
        return TEXTURE;
    }

    /** A Clawd's id, which sets when it blinks, and how far through a swing it is. */
    static final class State extends LivingEntityRenderState {
        int id;
        float attackTime;
    }
    //?} else {
    /*@Override
    public Identifier getTextureLocation(Clawd clawd) {
        return TEXTURE;
    }
    *///?}

    // Leg x positions under the 12px body, and whether each stands at the front.
    private static final float[] LEG_X = {-6, -3, 1, 4};
    private static final boolean[] LEG_FRONT = {true, false, false, true};

    static LayerDefinition layer() {
        var mesh = new MeshDefinition();
        var root = mesh.getRoot();
        // The body pivots at its bottom centre so it can waddle without lifting off its legs.
        var body = root.addOrReplaceChild("body", CubeListBuilder.create()
            .texOffs(0, 0).addBox(-6, -8, -4, 12, 8, 8), PartPose.offset(0, 21, 0));
        body.addOrReplaceChild("right_arm", CubeListBuilder.create()
            .texOffs(40, 0).addBox(-2, -1, -1, 2, 2, 2), PartPose.offset(-6, -3, 0));
        body.addOrReplaceChild("left_arm", CubeListBuilder.create()
            .texOffs(40, 0).mirror().addBox(0, -1, -1, 2, 2, 2), PartPose.offset(6, -3, 0));
        // Eyes sit just proud of the face so they can blink; the face behind them is plain.
        body.addOrReplaceChild("right_eye", CubeListBuilder.create()
            .texOffs(48, 0).addBox(-1, -1, 0, 2, 2, 0), PartPose.offset(-3, -5, -4.1F));
        body.addOrReplaceChild("left_eye", CubeListBuilder.create()
            .texOffs(48, 0).addBox(-1, -1, 0, 2, 2, 0), PartPose.offset(3, -5, -4.1F));
        for (int i = 0; i < 4; i++) {
            body.addOrReplaceChild("leg" + i, CubeListBuilder.create()
                .texOffs(40, 4).addBox(0, 0, -1, 2, 3, 2), PartPose.offset(LEG_X[i], 0, LEG_FRONT[i] ? -2 : 2));
        }
        return LayerDefinition.create(mesh, 64, 32);
    }

    //? if >=26.3 {
    static final class Model extends EntityModel<State> {
        private final ModelPart body, rightArm, leftArm, rightEye, leftEye;
    //?} else {
    /*static final class Model extends HierarchicalModel<Clawd> {
        private final ModelPart root, body, rightArm, leftArm, rightEye, leftEye;
    *///?}
        private final ModelPart[] legs = new ModelPart[4];

        Model(ModelPart root) {
            //? if >=26.3 {
            super(root);
            //?} else
            //this.root = root;
            body = root.getChild("body");
            rightArm = body.getChild("right_arm");
            leftArm = body.getChild("left_arm");
            rightEye = body.getChild("right_eye");
            leftEye = body.getChild("left_eye");
            for (int i = 0; i < 4; i++) legs[i] = body.getChild("leg" + i);
        }

        //? if >=26.3 {
        @Override
        public void setupAnim(State clawd) {
            super.setupAnim(clawd);
            float walk = clawd.walkAnimationPos, walkAmount = clawd.walkAnimationSpeed, age = clawd.ageInTicks;
            float headYaw = clawd.yRot, headPitch = clawd.xRot, attackTime = clawd.attackTime;
            int id = clawd.id;
        //?} else {
        /*@Override
        public ModelPart root() {
            return root;
        }

        @Override
        public void setupAnim(Clawd clawd, float walk, float walkAmount, float age, float headYaw, float headPitch) {
            root.getAllParts().forEach(ModelPart::resetPose);
            int id = clawd.getId();
        *///?}
            float step = walk * 0.9F;
            float stride = Math.min(walkAmount, 1);

            // Diagonal pairs step together: front-left with back-right.
            for (int i = 0; i < 4; i++) {
                legs[i].xRot = Mth.cos(step + (i % 2 == 0 ? 0 : Mth.PI)) * 1.2F * stride;
            }
            body.zRot = Mth.sin(step) * 0.07F * stride;
            body.y -= Math.abs(Mth.sin(step)) * 1.0F * stride;

            // The arms bob a little while idle.
            float arms = Mth.sin(age * 0.08F) * 0.25F;
            rightArm.y += arms;
            leftArm.y += arms;
            rightArm.zRot = Mth.sin(step) * 0.5F * stride;
            leftArm.zRot = Mth.sin(step) * 0.5F * stride;

            // A swing jabs the right claw up and lunges the body after it.
            float jab = Mth.sin(Mth.sqrt(attackTime) * Mth.PI);
            rightArm.zRot += jab * 1.1F;
            rightArm.y -= jab * 2;
            body.zRot += jab * 0.12F;

            // The whole body is its head.
            body.yRot = headYaw * Mth.DEG_TO_RAD * 0.3F;
            body.xRot = headPitch * Mth.DEG_TO_RAD * 0.3F;

            // A blink leaves the bottom pixel of each two-pixel eye.
            if ((age + id * 37) % 90 < 3) {
                rightEye.yScale = leftEye.yScale = 0.5F;
                rightEye.y += 0.5F;
                leftEye.y += 0.5F;
            }
        }
    }
}
