package toomanyagents.mobs;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.ArmedModel;
//? if >=26.3 {
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
//?} else
//import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
//? if <26.3
//import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Mob;

/**
 * A little robot with a big head: how it moves and holds things, whatever its shape. A shape has a head, a body, and arms
 * and legs on each side, each arm with an empty part named hand where it grips. Codex's is here.
 */
//? if >=26.3 {
final class RobotRenderer<T extends Mob> extends MobRenderer<T, RobotRenderer.State, RobotRenderer.Model> {
//?} else
//final class RobotRenderer<T extends Mob> extends MobRenderer<T, RobotRenderer.Model<T>> {
    private final Identifier texture;

    /** The robot whose model layer and texture go by this name. */
    RobotRenderer(EntityRendererProvider.Context context, String name) {
        super(context, new Model/*? if <26.3 {*//*<>*//*?}*/(context.bakeLayer(layer(name))), 0.35F);
        texture = Identifier.fromNamespaceAndPath("too_many_agents", "textures/entity/" + name + ".png");
        //? if >=26.3 {
        addLayer(new ItemInHandLayer<>(this));
        //?} else
        //addLayer(new ItemInHandLayer<>(this, context.getItemInHandRenderer()));
    }

    static ModelLayerLocation layer(String name) {
        return new ModelLayerLocation(Identifier.fromNamespaceAndPath("too_many_agents", name), "main");
    }

    //? if >=26.3 {
    @Override
    public State createRenderState() {
        return new State();
    }

    @Override
    public void extractRenderState(T robot, State state, float partialTick) {
        super.extractRenderState(robot, state, partialTick);
        ArmedEntityRenderState.extractArmedEntityRenderState(robot, state, itemModelResolver, partialTick);
        state.id = robot.getId();
        state.rightShield = MobRenderers.raisesShield(robot, HumanoidArm.RIGHT);
        state.leftShield = MobRenderers.raisesShield(robot, HumanoidArm.LEFT);
    }

    @Override
    public Identifier getTextureLocation(State robot) {
        return texture;
    }

    /** A robot's id, which sets its idle bob apart from others', with what it holds and whether that is a raised shield. */
    static final class State extends ArmedEntityRenderState {
        int id;
        boolean rightShield, leftShield;
    }
    //?} else {
    /*@Override
    public Identifier getTextureLocation(T robot) {
        return texture;
    }
    *///?}

    /**
     * Codex, 18px tall. Its screen is set a pixel back in a frame, with the eyes painted on it, as the ">_" is on its
     * chest. The arms hang from the neck line, since any higher they come through the screen when the head turns.
     */
    static MeshDefinition codex() {
        var mesh = new MeshDefinition();
        var root = mesh.getRoot();
        root.addOrReplaceChild("head", CubeListBuilder.create()
            .texOffs(0, 0).addBox(-6, -8, -3, 12, 8, 7)
            .texOffs(0, 15).addBox(-6, -8, -4, 12, 1, 1)
            .texOffs(0, 17).addBox(-6, -1, -4, 12, 1, 1)
            .texOffs(26, 15).addBox(-6, -7, -4, 1, 6, 1)
            .texOffs(30, 15).addBox(5, -7, -4, 1, 6, 1), PartPose.offset(0, 14, 0));
        root.addOrReplaceChild("body", CubeListBuilder.create()
            .texOffs(38, 0).addBox(-3.5F, 0, -2.5F, 7, 6, 5), PartPose.offset(0, 14, 0));
        root.addOrReplaceChild("right_arm", CubeListBuilder.create()
            .texOffs(34, 15).addBox(-2, 0, -1, 2, 6, 2), PartPose.offsetAndRotation(-3.2F, 14, 0, 0, 0, 0.12F))
            .addOrReplaceChild("hand", CubeListBuilder.create(), PartPose.offset(-1, 6, -1));
        root.addOrReplaceChild("left_arm", CubeListBuilder.create()
            .texOffs(42, 15).addBox(0, 0, -1, 2, 6, 2), PartPose.offsetAndRotation(3.2F, 14, 0, 0, 0, -0.12F))
            .addOrReplaceChild("hand", CubeListBuilder.create(), PartPose.offset(1, 6, -1));
        // The legs reach a pixel up into the body, which bounces that far off them.
        root.addOrReplaceChild("right_leg", CubeListBuilder.create()
            .texOffs(0, 19).addBox(-1, -1, -1.5F, 2, 5, 3), PartPose.offset(-1.8F, 20, 0));
        root.addOrReplaceChild("left_leg", CubeListBuilder.create()
            .texOffs(10, 19).addBox(-1, -1, -1.5F, 2, 5, 3), PartPose.offset(1.8F, 20, 0));
        return mesh;
    }

    //? if >=26.3 {
    static final class Model extends EntityModel<State> implements ArmedModel<State> {
        private final ModelPart body, head, rightArm, leftArm, rightLeg, leftLeg;
    //?} else {
    /*static final class Model<T extends Mob> extends HierarchicalModel<T> implements ArmedModel {
        private final ModelPart root, body, head, rightArm, leftArm, rightLeg, leftLeg;
    *///?}

        Model(ModelPart root) {
            //? if >=26.3 {
            super(root);
            //?} else
            //this.root = root;
            body = root.getChild("body");
            head = root.getChild("head");
            rightArm = root.getChild("right_arm");
            leftArm = root.getChild("left_arm");
            rightLeg = root.getChild("right_leg");
            leftLeg = root.getChild("left_leg");
        }

        //? if >=26.3 {
        @Override
        public void setupAnim(State robot) {
            super.setupAnim(robot);
            float walk = robot.walkAnimationPos, walkAmount = robot.walkAnimationSpeed, age = robot.ageInTicks;
            float headYaw = robot.yRot, headPitch = robot.xRot, attackTime = robot.swingAnimation;
            int id = robot.id;
            boolean rightShield = robot.rightShield, leftShield = robot.leftShield;
            boolean leftSwings = robot.currentSwing != null && robot.currentSwing.hand().asArm(robot.mainArm) == HumanoidArm.LEFT;
        //?} else {
        /*@Override
        public ModelPart root() {
            return root;
        }

        @Override
        public void setupAnim(T robot, float walk, float walkAmount, float age, float headYaw, float headPitch) {
            root.getAllParts().forEach(ModelPart::resetPose);
            int id = robot.getId();
            boolean rightShield = MobRenderers.raisesShield(robot, HumanoidArm.RIGHT), leftShield = MobRenderers.raisesShield(robot, HumanoidArm.LEFT);
            boolean leftSwings = (robot.swingingArm == InteractionHand.OFF_HAND) != (robot.getMainArm() == HumanoidArm.LEFT);
        *///?}
            // Short legs take quick steps.
            float step = walk * 1.1F;
            float stride = Math.min(walkAmount, 1);

            rightLeg.xRot = Mth.cos(step) * 1.1F * stride;
            leftLeg.xRot = -rightLeg.xRot;
            rightArm.xRot = -rightLeg.xRot * 0.6F;
            leftArm.xRot = rightLeg.xRot * 0.6F;

            // Everything above the legs bounces once per step, and the heavy head rocks side to side a beat behind.
            float bounce = Math.abs(Mth.sin(step)) * 0.9F * stride;
            body.y -= bounce;
            head.y -= bounce;
            rightArm.y -= bounce;
            leftArm.y -= bounce;
            body.zRot = Mth.sin(step) * 0.04F * stride;
            head.zRot = Mth.sin(step - 0.6F) * 0.1F * stride;

            // At rest the head bobs gently, never up off the shoulders, and the arms sway in and out with it.
            float idle = Mth.sin(age * 0.09F + id);
            head.y += (1 + idle) * 0.2F;
            rightArm.zRot += idle * 0.05F;
            leftArm.zRot -= idle * 0.05F;

            // A swing brings the arm up and over, as a player's does.
            var swinging = leftSwings ? leftArm : rightArm;
            swinging.xRot -= MobRenderers.swing(attackTime) * 1.4F;
            swinging.zRot += Mth.sin(attackTime * Mth.PI) * (leftSwings ? -0.3F : 0.3F);

            if (rightShield) raise(rightArm, -1);
            if (leftShield) raise(leftArm, 1);

            head.yRot = headYaw * Mth.DEG_TO_RAD;
            head.xRot = headPitch * Mth.DEG_TO_RAD * 0.6F;

            // A tilted head settles onto the body, about 7px by 5px, so no gap opens under the side that lifts.
            head.y += Math.abs(Mth.sin(head.xRot)) * 2.5F + Math.abs(Mth.sin(head.zRot)) * 3.5F;
        }

        // Brings the arm up across the front, as a player's does behind a shield. side: -1 for the right arm, 1 for the left.
        private static void raise(ModelPart arm, int side) {
            arm.xRot = arm.xRot * 0.5F - 1.1F;
            arm.yRot = side * 0.52F;
        }

        @Override
        public void translateToHand(/*? if >=26.3 {*/State robot, /*?}*/HumanoidArm side, PoseStack pose) {
            var arm = side == HumanoidArm.RIGHT ? rightArm : leftArm;
            arm.translateAndRotate(pose);
            arm.getChild("hand").translateAndRotate(pose);
            // Items are sized for a player, and placed from its shoulder: 10px down the arm, 1px out and 2px ahead.
            pose.scale(0.6F, 0.6F, 0.6F);
            pose.translate((side == HumanoidArm.RIGHT ? 1 : -1) / 16F, -10 / 16F, 2 / 16F);
        }
    }
}
