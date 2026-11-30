package toomanyagents.mobs;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.ArmedModel;
//? if >=26.3 {
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
//?} else
/*import net.minecraft.client.model.HierarchicalModel;*/
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;

/**
 * Codex: a blue robot with a cloud-shaped head, a recessed dark screen for a face, stubby legs and arms splayed 18
 * degrees at rest. The eyes and the ">_" on its chest are painted into the texture. It stands 25px tall.
 */
//? if >=26.3 {
final class CodexRenderer extends MobRenderer<Codex, CodexRenderer.State, CodexRenderer.Model> {
//?} else
/*final class CodexRenderer extends MobRenderer<Codex, CodexRenderer.Model> {*/
    static final ModelLayerLocation LAYER = new ModelLayerLocation(
        Identifier.fromNamespaceAndPath("too_many_agents", "codex"), "main");
    private static final Identifier TEXTURE =
        Identifier.fromNamespaceAndPath("too_many_agents", "textures/entity/codex.png");
    private static final float ARM_SPLAY = 18 * Mth.DEG_TO_RAD;

    CodexRenderer(EntityRendererProvider.Context context) {
        super(context, new Model(context.bakeLayer(LAYER)), 0.4F);
        //? if >=26.3 {
        addLayer(new ItemInHandLayer<>(this));
        //?} else
        /*addLayer(new ItemInHandLayer<>(this, context.getItemInHandRenderer()));*/
    }

    //? if >=26.3 {
    @Override
    public State createRenderState() {
        return new State();
    }

    @Override
    public void extractRenderState(Codex codex, State state, float partialTick) {
        super.extractRenderState(codex, state, partialTick);
        ArmedEntityRenderState.extractArmedEntityRenderState(codex, state, itemModelResolver, partialTick);
        state.id = codex.getId();
    }

    @Override
    public Identifier getTextureLocation(State codex) {
        return TEXTURE;
    }

    /** A Codex's id, which sets its idle bob apart from others', with what it holds. */
    static final class State extends ArmedEntityRenderState {
        int id;
    }
    //?} else {
    /*@Override
    public Identifier getTextureLocation(Codex codex) {
        return TEXTURE;
    }
    *///?}

    static LayerDefinition layer() {
        var mesh = new MeshDefinition();
        var root = mesh.getRoot();
        root.addOrReplaceChild("body", CubeListBuilder.create()
            .texOffs(22, 20).addBox(-5, 0, -3, 10, 8, 6), PartPose.offset(0, 11, 0));
        // The head pivots at the neck. A 1px frame in front of the core leaves the screen recessed, and lumps of
        // cloud sit on top and to each side.
        root.addOrReplaceChild("head", CubeListBuilder.create()
            .texOffs(44, 0).addBox(-7, -10, -4, 14, 10, 9)
            .texOffs(92, 35).addBox(-7, -10, -5, 14, 2, 1)
            .texOffs(0, 46).addBox(-7, -2, -5, 14, 2, 1)
            .texOffs(84, 35).addBox(-7, -8, -5, 1, 6, 1)
            .texOffs(88, 35).addBox(6, -8, -5, 1, 6, 1)
            .texOffs(30, 46).addBox(-6, -8, -5, 1, 1, 1)
            .texOffs(34, 46).addBox(5, -8, -5, 1, 1, 1)
            .texOffs(38, 46).addBox(-6, -3, -5, 1, 1, 1)
            .texOffs(42, 46).addBox(5, -3, -5, 1, 1, 1)
            .texOffs(0, 35).addBox(-7, -12, -5, 6, 1, 10)
            .texOffs(78, 20).addBox(-7, -11, -5, 8, 1, 10)
            .texOffs(32, 35).addBox(2, -11, -5, 4, 1, 10)
            .texOffs(0, 0).addBox(-8, -10, -5, 1, 10, 10)
            .texOffs(90, 0).addBox(-9, -8, -5, 1, 5, 10)
            .texOffs(22, 0).addBox(7, -10, -5, 1, 10, 10)
            .texOffs(0, 20).addBox(8, -6, -5, 1, 5, 10), PartPose.offset(0, 11, 0));
        root.addOrReplaceChild("right_arm", CubeListBuilder.create()
            .texOffs(54, 20).addBox(-3, 0, -1.5F, 3, 9, 3), PartPose.offsetAndRotation(-3.5F, 11, 0, 0, 0, ARM_SPLAY));
        root.addOrReplaceChild("left_arm", CubeListBuilder.create()
            .texOffs(66, 20).addBox(0, 0, -1.5F, 3, 9, 3), PartPose.offsetAndRotation(3.5F, 11, 0, 0, 0, -ARM_SPLAY));
        root.addOrReplaceChild("right_leg", CubeListBuilder.create()
            .texOffs(60, 35).addBox(-1.5F, 0, -1.5F, 3, 5, 3), PartPose.offset(-2.5F, 19, 0));
        root.addOrReplaceChild("left_leg", CubeListBuilder.create()
            .texOffs(72, 35).addBox(-1.5F, 0, -1.5F, 3, 5, 3), PartPose.offset(2.5F, 19, 0));
        return LayerDefinition.create(mesh, 128, 64);
    }

    //? if >=26.3 {
    static final class Model extends EntityModel<State> implements ArmedModel<State> {
        private final ModelPart body, head, rightArm, leftArm, rightLeg, leftLeg;
    //?} else {
    /*static final class Model extends HierarchicalModel<Codex> implements ArmedModel {
        private final ModelPart root, body, head, rightArm, leftArm, rightLeg, leftLeg;
    *///?}

        Model(ModelPart root) {
            //? if >=26.3 {
            super(root);
            //?} else
            /*this.root = root;*/
            body = root.getChild("body");
            head = root.getChild("head");
            rightArm = root.getChild("right_arm");
            leftArm = root.getChild("left_arm");
            rightLeg = root.getChild("right_leg");
            leftLeg = root.getChild("left_leg");
        }

        //? if >=26.3 {
        @Override
        public void setupAnim(State codex) {
            super.setupAnim(codex);
            float walk = codex.walkAnimationPos, walkAmount = codex.walkAnimationSpeed, age = codex.ageInTicks;
            float headYaw = codex.yRot, headPitch = codex.xRot, attackTime = codex.swingAnimation;
            int id = codex.id;
        //?} else {
        /*@Override
        public ModelPart root() {
            return root;
        }

        @Override
        public void setupAnim(Codex codex, float walk, float walkAmount, float age, float headYaw, float headPitch) {
            root.getAllParts().forEach(ModelPart::resetPose);
            int id = codex.getId();
        *///?}
            // Short legs take quick steps.
            float step = walk * 1.1F;
            float stride = Math.min(walkAmount, 1);

            rightLeg.xRot = Mth.cos(step) * 1.1F * stride;
            leftLeg.xRot = -rightLeg.xRot;
            rightArm.xRot = -rightLeg.xRot * 0.6F;
            leftArm.xRot = rightLeg.xRot * 0.6F;

            // Everything above the legs bounces once per step, and the heavy head rocks side to side a beat behind.
            float bounce = Math.abs(Mth.sin(step)) * 1.2F * stride;
            body.y -= bounce;
            head.y -= bounce;
            rightArm.y -= bounce;
            leftArm.y -= bounce;
            body.zRot = Mth.sin(step) * 0.04F * stride;
            head.zRot = Mth.sin(step - 0.6F) * 0.1F * stride;

            // At rest the head bobs gently and the arms sway in and out with it.
            float idle = Mth.sin(age * 0.09F + id);
            head.y += idle * 0.3F;
            rightArm.zRot += idle * 0.05F;
            leftArm.zRot -= idle * 0.05F;

            // A swing brings the right arm up and over, as a player's does.
            float back = 1 - attackTime;
            rightArm.xRot -= Mth.sin((1 - back * back * back * back) * Mth.PI) * 1.4F;
            rightArm.zRot += Mth.sin(attackTime * Mth.PI) * 0.3F;

            head.yRot = headYaw * Mth.DEG_TO_RAD;
            head.xRot = headPitch * Mth.DEG_TO_RAD * 0.6F;
        }

        // Held items are placed and sized for a player's 12px arm; this one is 9px and a little narrower.
        @Override
        public void translateToHand(/*? if >=26.3 {*/State codex, /*?}*/HumanoidArm arm, PoseStack pose) {
            (arm == HumanoidArm.RIGHT ? rightArm : leftArm).translateAndRotate(pose);
            pose.translate((arm == HumanoidArm.RIGHT ? -0.5F : 0.5F) / 16, 0, 0);
            pose.scale(0.75F, 0.75F, 0.75F);
        }
    }
}
