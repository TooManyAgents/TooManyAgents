package toomanyagents.mobs;

import java.util.List;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.renderer.rendertype.RenderType;
//? if >=26.3
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;

/**
 * A little robot with a big head: how it moves and holds things, whatever its shape. A shape has a head, a body, and arms
 * and legs on each side, each arm with an empty part named hand where it grips.
 */
//? if >=26.3 {
final class RobotModel extends VariantRenderer.Model {
//?} else
//final class RobotModel extends VariantRenderer.Model<Robot> {
    private final ModelPart body, head, rightArm, leftArm, rightLeg, leftLeg;
    // Null without long ears.
    private final ModelPart leftEar;

    RobotModel(ModelPart root) {
        super(root, /*? if >=26.3 {*/RenderTypes::entityCutout/*?} else {*//*RenderType::entityCutoutNoCull*//*?}*/);
        body = root.getChild("body");
        head = root.getChild("head");
        rightArm = root.getChild("right_arm");
        leftArm = root.getChild("left_arm");
        rightLeg = root.getChild("right_leg");
        leftLeg = root.getChild("left_leg");
        leftEar = head.hasChild("left_ear") ? head.getChild("left_ear") : null;
    }

    /** The shape of a mob or its variant, such as "codex" or "clanker/coastal". */
    static LayerDefinition shape(String name) {
        return LayerDefinition.create(switch (name) {
            case "clanker/handheld" -> ears();
            case "clanker/coastal" -> rod();
            case "clanker/sentry" -> earpads();
            case "clanker/radio" -> handle();
            case "clanker/headphones" -> earmuffs();
            default -> name.startsWith("clinker/") ? clinker() : codex();
        }, 64, 32);
    }

    /**
     * Codex, 18px tall. Its screen is set a pixel back in a frame, with the eyes painted on it, as the ">_" is on its
     * chest. The arms hang from the neck line, since any higher they come through the screen when the head turns.
     */
    private static MeshDefinition codex() {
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

    /** Codex with two small ears. */
    private static MeshDefinition ears() {
        var mesh = codex();
        mesh.getRoot().getChild("head").addOrReplaceChild("ears", CubeListBuilder.create()
            .texOffs(50, 15).addBox(-5, -10, -1, 3, 2, 2)
            .texOffs(50, 19).addBox(2, -10, -1, 3, 2, 2), PartPose.ZERO);
        return mesh;
    }

    /** Codex with a cube on a short rod, as a copper golem has. */
    private static MeshDefinition rod() {
        var mesh = codex();
        mesh.getRoot().getChild("head").addOrReplaceChild("rod", CubeListBuilder.create()
            .texOffs(50, 15).addBox(-1, -10, -1, 2, 2, 2)
            .texOffs(20, 24).addBox(-2, -14, -2, 4, 4, 4), PartPose.ZERO);
        return mesh;
    }

    /** Codex with a pad on each side of its head and two ears, taller and narrower than the small ones. */
    private static MeshDefinition earpads() {
        var mesh = codex();
        mesh.getRoot().getChild("head").addOrReplaceChild("earpads", CubeListBuilder.create()
            .texOffs(20, 24).addBox(-7, -6, -2, 1, 4, 4)
            .texOffs(30, 24).addBox(6, -6, -2, 1, 4, 4)
            .texOffs(50, 15).addBox(-4, -11, -1, 2, 3, 2)
            .texOffs(50, 20).addBox(2, -11, -1, 2, 3, 2), PartPose.ZERO);
        return mesh;
    }

    /** Codex with a handle to carry it by. */
    private static MeshDefinition handle() {
        var mesh = codex();
        mesh.getRoot().getChild("head").addOrReplaceChild("handle", CubeListBuilder.create()
            .texOffs(20, 24).addBox(-3, -10, -1, 6, 1, 2)
            .texOffs(36, 24).addBox(-3, -9, -1, 1, 1, 2)
            .texOffs(42, 24).addBox(2, -9, -1, 1, 1, 2), PartPose.ZERO);
        return mesh;
    }

    /** Codex in headphones, whose band runs over its head. */
    private static MeshDefinition earmuffs() {
        var mesh = codex();
        mesh.getRoot().getChild("head").addOrReplaceChild("earmuffs", CubeListBuilder.create()
            .texOffs(20, 29).addBox(-7, -9, -1, 14, 1, 2)
            .texOffs(20, 23).addBox(-7, -8, -1, 1, 2, 2)
            .texOffs(50, 11).addBox(-8, -6, -2, 2, 4, 4)
            .texOffs(26, 23).addBox(6, -8, -1, 1, 2, 2)
            .texOffs(50, 19).addBox(6, -6, -2, 2, 4, 4), PartPose.ZERO);
        return mesh;
    }

    /** A Clinker, 20px tall under long ears, with a nose, a stepped cap round a smaller core, and big feet. */
    private static MeshDefinition clinker() {
        var mesh = new MeshDefinition();
        var root = mesh.getRoot();
        var head = root.addOrReplaceChild("head", CubeListBuilder.create()
            .texOffs(0, 0).addBox(-4, -6, -3.5F, 8, 6, 7)
            .texOffs(36, 21).addBox(-1, -3, -4.5F, 2, 2, 1)
            .texOffs(0, 21).addBox(-3, -7, -2.5F, 6, 1, 5)
            .texOffs(0, 13).addBox(-4, -7, -3.5F, 8, 1, 7)
            .texOffs(30, 13).addBox(-3, -8, -3, 6, 1, 6), PartPose.offset(0, 12, 0));
        root.addOrReplaceChild("body", CubeListBuilder.create()
            .texOffs(30, 0).addBox(-2.5F, 0, -2, 5, 7, 4), PartPose.offset(0, 12, 0));
        for (int side : new int[] {-1, 1}) {
            boolean left = side > 0;
            String name = left ? "left" : "right";
            // Its ears and arms can differ from side to side. Its feet mirror each other.
            head.addOrReplaceChild(name + "_ear", CubeListBuilder.create()
                .texOffs(left ? 42 : 48, left ? 21 : 0).addBox(-1, -6, -1, 2, 7, 2), PartPose.offsetAndRotation(side * 4, -3, 0, -0.28F, 0, side * 0.31F));
            root.addOrReplaceChild(name + "_arm", CubeListBuilder.create()
                .texOffs(left ? 50 : 56, left ? 20 : 0).addBox(-1, -1, -1, 2, 8, 2), PartPose.offset(side * 3.45F, 13.6F, 0))
                .addOrReplaceChild("hand", CubeListBuilder.create(), PartPose.offset(0, 7, -1));
            // The legs reach a pixel up into the body, as Codex's do.
            root.addOrReplaceChild(name + "_leg", CubeListBuilder.create()
                .texOffs(54, 13).addBox(-1, -1, -1, 2, 5, 2)
                .texOffs(22, 21).mirror(left).addBox(-1.5F, 2, -2.5F, 3, 3, 4), PartPose.offset(side * 1.6F, 19, 0));
        }
        return mesh;
    }

    @Override
    void move(VariantRenderer.Motion mob) {
        // Short legs take quick steps.
        float step = mob.walk() * 1.1F, stride = mob.stride();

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
        float idle = Mth.sin(mob.age() * 0.09F + mob.id());
        head.y += (1 + idle) * 0.2F;
        rightArm.zRot += idle * 0.05F;
        leftArm.zRot -= idle * 0.05F;

        // A swing brings the arm up and over, as a player's does.
        var swinging = mob.leftSwings() ? leftArm : rightArm;
        swinging.xRot -= MobRenderers.swing(mob.swing()) * 1.4F;
        swinging.zRot += Mth.sin(mob.swing() * Mth.PI) * (mob.leftSwings() ? -0.3F : 0.3F);

        if (mob.rightShield()) raise(rightArm, -1);
        if (mob.leftShield()) raise(leftArm, 1);

        head.yRot = mob.headYaw() * Mth.DEG_TO_RAD;
        head.xRot = mob.headPitch() * Mth.DEG_TO_RAD * 0.6F;

        // A tilted head settles onto the body, at most 7px by 5px, so no gap opens under the side that lifts.
        head.y += Math.abs(Mth.sin(head.xRot)) * 2.5F + Math.abs(Mth.sin(head.zRot)) * 3.5F;

        // Now and then a long ear twitches.
        if (leftEar != null) leftEar.zRot += Math.max(0, 1 - Math.abs((mob.age() + mob.id() * 37) % 103 - 5) / 5) * 0.36F;
    }

    // Brings the arm up across the front, as a player's does behind a shield. side: -1 for the right arm, 1 for the left.
    private static void raise(ModelPart arm, int side) {
        arm.xRot = arm.xRot * 0.5F - 1.1F;
        arm.yRot = side * 0.52F;
    }

    @Override
    List<ModelPart> hand(HumanoidArm side) {
        var arm = side == HumanoidArm.RIGHT ? rightArm : leftArm;
        return List.of(arm, arm.getChild("hand"));
    }
}
