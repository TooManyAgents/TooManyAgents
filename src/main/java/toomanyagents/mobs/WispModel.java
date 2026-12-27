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
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * A Wisp or an Elder Wisp: how it hovers, leans into its flight and holds things, whatever its shape. A shape has a body
 * with a head and eyes, and either sleeved arms or loose hands, each with an empty part named grip, placed so that the
 * handle of a tool runs through the middle of the hand. It may have a skirt and a cape, a glass box that turns round its
 * head, and a flat halo that faces the viewer.
 */
//? if >=26.3 {
final class WispModel extends VariantRenderer.Model {
//?} else
//final class WispModel extends VariantRenderer.Model<Wisp> {
    private final ModelPart body, head, eyes, rightArm, leftArm;
    // Null without them.
    private final ModelPart skirt, cape, glass, halo;
    private final boolean sleeves;

    WispModel(ModelPart root) {
        // The cloth of one in a cloak takes the light; the wisp itself gives its own.
        super(root, root.getChild("body").hasChild("skirt") ? /*? if >=26.3 {*/RenderTypes::entityCutout/*?} else {*//*RenderType::entityCutoutNoCull*//*?}*/ : Unshaded.SOLID);
        body = root.getChild("body");
        head = body.getChild("head");
        eyes = head.getChild("eyes");
        sleeves = body.hasChild("right_arm");
        rightArm = body.getChild(sleeves ? "right_arm" : "right_hand");
        leftArm = body.getChild(sleeves ? "left_arm" : "left_hand");
        skirt = body.hasChild("skirt") ? body.getChild("skirt") : null;
        cape = body.hasChild("cape") ? body.getChild("cape") : null;
        glass = head.hasChild("glass") ? head.getChild("glass") : null;
        halo = root.hasChild("halo") ? root.getChild("halo") : null;
    }

    /** The shape of a mob's variant, such as "elder_wisp/teal". */
    static LayerDefinition shape(String name) {
        return name.startsWith("elder_wisp/") ? LayerDefinition.create(elder(), 64, 64) : LayerDefinition.create(wisp(), 64, 32);
    }

    /** A Wisp, a 6px cube 4px off the ground, inside a glass box that stands on its corner, before a halo. */
    private static MeshDefinition wisp() {
        var mesh = new MeshDefinition();
        var middle = PartPose.offset(0, 17, 0);
        mesh.getRoot().addOrReplaceChild("halo", CubeListBuilder.create().texOffs(0, 16).addBox(-6, -6, 0, 12, 12, 0), middle);
        var body = mesh.getRoot().addOrReplaceChild("body", CubeListBuilder.create(), middle);
        var head = body.addOrReplaceChild("head", CubeListBuilder.create().texOffs(0, 0).addBox(-3, -3, -3, 6, 6, 6), PartPose.ZERO);
        head.addOrReplaceChild("glass", CubeListBuilder.create(), PartPose.ZERO).addOrReplaceChild("box", CubeListBuilder.create()
            .texOffs(32, 0).addBox(-4, -4, -4, 8, 8, 8), PartPose.rotation(-Mth.PI / 4, 0, 0.6155F));
        // Just proud of the face.
        head.addOrReplaceChild("eyes", CubeListBuilder.create()
            .texOffs(24, 4).addBox(-2, 0, 0, 4, 2, 0), PartPose.offset(0, -1, -3.06F));
        for (int side : new int[] {-1, 1}) {
            body.addOrReplaceChild(side < 0 ? "right_hand" : "left_hand", CubeListBuilder.create()
                .texOffs(24, 0).addBox(-1, -1, -1, 2, 2, 2), PartPose.offset(side * 6, 2, -1))
                .addOrReplaceChild("grip", CubeListBuilder.create(), PartPose.offsetAndRotation(0, 0.8F, -0.4F, -0.3F, 0, 0));
        }
        return mesh;
    }

    /** An Elder Wisp, 19px tall and a pixel off the ground: a wisp looking out of a hood, over a cloak, sleeves and a cape. */
    private static MeshDefinition elder() {
        var mesh = new MeshDefinition();
        var body = mesh.getRoot().addOrReplaceChild("body", CubeListBuilder.create()
            .texOffs(32, 20).addBox(-4, 0, -3, 8, 6, 6), PartPose.offset(0, 14, 0));
        body.addOrReplaceChild("skirt", CubeListBuilder.create()
            .texOffs(0, 36).addBox(-3, 0, -2, 6, 6, 4), PartPose.offset(0, 3, 0));
        body.addOrReplaceChild("cape", CubeListBuilder.create()
            .texOffs(20, 36).addBox(-5, 0, 0, 10, 10, 1), PartPose.offsetAndRotation(0, -1, 3, 0.16F, 0, 0));
        // The hood, its dark inside, and the wisp.
        var head = body.addOrReplaceChild("head", CubeListBuilder.create()
            .texOffs(0, 0).addBox(-5, -9, -5, 10, 10, 10)
            .texOffs(0, 20).addBox(-4, -8, -4, 8, 8, 8)
            .texOffs(40, 0).addBox(-3, -7, -4, 6, 6, 6), PartPose.offset(0, -1, 0));
        head.addOrReplaceChild("eyes", CubeListBuilder.create()
            .texOffs(48, 12).addBox(-2, 0, 0, 4, 2, 0), PartPose.offset(0, -5, -4.06F));
        for (int side : new int[] {-1, 1}) {
            body.addOrReplaceChild(side < 0 ? "right_arm" : "left_arm", CubeListBuilder.create()
                .texOffs(side < 0 ? 42 : 0, side < 0 ? 36 : 47).addBox(-1.5F, 0, -1.5F, 3, 5, 3)
                .texOffs(40, 12).addBox(-1, 4.5F, -1, 2, 2, 2), PartPose.offsetAndRotation(side * 4.5F, 0.8F, 0, -0.3F, 0, -side * 0.3F))
                .addOrReplaceChild("grip", CubeListBuilder.create(), PartPose.offset(0, 7, -0.4F));
        }
        return mesh;
    }

    @Override
    void move(VariantRenderer.Motion mob) {
        float flight = mob.stride(), hover = mob.age() * 0.1F + mob.id(), duck = mob.duck();
        body.y += duck * 5 - Mth.sin(hover) * 0.7F * (1 - duck);
        body.xRot = flight * 0.22F;
        head.yRot = mob.headYaw() * Mth.DEG_TO_RAD;
        head.xRot = mob.headPitch() * Mth.DEG_TO_RAD;

        // What hangs from it trails behind in flight, and stirs a beat after the hover.
        if (skirt != null) {
            // Ducking, it's drawn up behind, off the ground.
            skirt.xRot += Math.max(flight * 0.5F, duck) + Mth.sin(hover - 1.5F) * 0.05F;
            // A hood looks ahead, however the cloak leans.
            head.xRot -= flight * 0.15F;
        }
        if (cape != null) cape.xRot += Math.max(flight * 0.6F, duck * 0.8F) + Mth.sin(hover - 1) * 0.04F + Mth.sin(mob.walk() * 1.4F) * 0.08F * flight;

        if (glass != null) {
            glass.yRot = mob.age() * 0.05F + mob.id();
            // Turned inside out, so that only its far side shows and it never covers the face.
            glass.getChild("box").xScale = -1;
        }
        if (halo != null) halo.y = body.y;

        float hit = MobRenderers.swing(mob.swing());
        var swinging = mob.leftSwings() ? leftArm : rightArm;
        for (var arm : List.of(rightArm, leftArm)) {
            if (sleeves) {
                arm.xRot += flight * 0.6F * (1 - duck) - duck * 0.9F;
            } else {
                arm.y -= Mth.sin(hover - 0.9F) * 0.4F;
                arm.z += flight * 3;
            }
        }
        if (sleeves) {
            swinging.xRot -= hit * 1.1F;
        } else {
            swinging.z -= hit * 6;
            swinging.y -= hit * 2.5F;
            // What it holds chops up and over.
            swinging.xRot -= hit * 1.2F;
            if (mob.rightLoose() != null) drift(rightArm, mob.rightLoose(), mob, mob.leftSwings() ? 0 : hit);
            if (mob.leftLoose() != null) drift(leftArm, mob.leftLoose(), mob, mob.leftSwings() ? hit : 0);
        }
        if (mob.rightShield()) raise(rightArm, -1);
        if (mob.leftShield()) raise(leftArm, 1);

        // A blink leaves the bottom pixel of each two-pixel eye.
        if ((mob.age() + mob.id() * 37) % 100 < 3) {
            eyes.yScale = 0.5F;
            eyes.y += 1;
        }
    }

    // Puts a loose hand where the wisp has it, tumbling. A swing, from 0 to 1, calls it back.
    private static void drift(ModelPart hand, Vec3 place, VariantRenderer.Motion mob, float swing) {
        float turn = mob.age() * 0.05F + mob.id(), away = 1 - swing;
        hand.x = Mth.lerp(away, hand.x, (float) place.x);
        hand.y = Mth.lerp(away, hand.y, (float) place.y);
        hand.z = Mth.lerp(away, hand.z, (float) place.z);
        hand.xRot += turn * 0.8F * away;
        hand.yRot += turn * 1.1F * away;
    }

    @Override
    void face(Vector3f viewer) {
        if (halo != null) halo.setRotation(viewer.x, viewer.y, viewer.z);
    }

    // Brings a shield across the front, turned as a player's is. side: -1 for the right arm, 1 for the left.
    private void raise(ModelPart arm, int side) {
        if (!sleeves) arm.setPos(side * 2.5F, -1, -6);
        arm.setRotation(-1.1F, side * 0.52F, 0);
        var grip = arm.getChild("grip");
        grip.xRot = 0;
        // The hand stays behind the shield.
        grip.z -= 0.5F;
    }

    @Override
    List<ModelPart> hand(HumanoidArm side) {
        var arm = side == HumanoidArm.RIGHT ? rightArm : leftArm;
        return List.of(body, arm, arm.getChild("grip"));
    }
}
