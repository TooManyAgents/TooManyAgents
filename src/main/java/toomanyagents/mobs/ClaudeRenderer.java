package toomanyagents.mobs;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.HumanoidArmorModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.HumanoidArm;

/**
 * A player-shaped Claude: a white face set in a flat ring of orange spark rays, a purple long-sleeved shirt, jeans
 * and brown shoes. Small Claude is its own smaller model in a blue shirt and khakis, drawn at the same pixel size
 * rather than a shrunken adult. Both keep the vanilla humanoid skeleton, so walking, arm swings and held items work as they do for
 * players.
 */
final class ClaudeRenderer extends HumanoidMobRenderer<Claude, ClaudeRenderer.Model> {
    static final ModelLayerLocation LAYER = new ModelLayerLocation(
        ResourceLocation.fromNamespaceAndPath("too_many_agents", "claude"), "main");
    static final ModelLayerLocation BABY_LAYER = new ModelLayerLocation(
        ResourceLocation.fromNamespaceAndPath("too_many_agents", "small_claude"), "main");
    private final ResourceLocation texture;

    ClaudeRenderer(EntityRendererProvider.Context context, boolean baby) {
        super(context, new Model(context.bakeLayer(baby ? BABY_LAYER : LAYER), baby), baby ? 0.3F : 0.45F);
        texture = ResourceLocation.fromNamespaceAndPath("too_many_agents",
            baby ? "textures/entity/small_claude.png" : "textures/entity/claude.png");
        addLayer(new HumanoidArmorLayer<>(this, new HumanoidArmorModel<>(context.bakeLayer(ModelLayers.PLAYER_INNER_ARMOR)),
            new HumanoidArmorModel<>(context.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)), context.getModelManager()));
    }

    @Override
    public ResourceLocation getTextureLocation(Claude claude) {
        return texture;
    }

    // Scaled like a player model.
    @Override
    protected void scale(Claude claude, PoseStack pose, float partialTick) {
        pose.scale(0.9375F, 0.9375F, 0.9375F);
    }

    static LayerDefinition layer() {
        var mesh = HumanoidModel.createMesh(CubeDeformation.NONE, 0);
        var root = mesh.getRoot();
        // An orange head with a 1px white face in front, its corners cut so the face reads round.
        var head = root.addOrReplaceChild("head", CubeListBuilder.create()
            .texOffs(0, 0).addBox(-4.5F, -9, -3.5F, 9, 9, 8)
            .texOffs(36, 0).addBox(-4.5F, -8, -4.5F, 9, 7, 1)
            .texOffs(36, 8).addBox(-3.5F, -9, -4.5F, 7, 1, 1)
            .texOffs(36, 10).addBox(-3.5F, -1, -4.5F, 7, 1, 1), PartPose.ZERO);
        // The spark is a flat plane behind the face, a hair in front of the head so the cut corners show its orange
        // without flickering, and its rays clear the body. Its front and back faces share a depth, so the model culls
        // back faces to keep them from flickering against each other.
        head.addOrReplaceChild("halo", CubeListBuilder.create()
            .texOffs(64, 0).addBox(-13, -13, 0, 26, 26, 0), PartPose.offset(0, -4.5F, -3.55F));
        root.addOrReplaceChild("hat", CubeListBuilder.create(), PartPose.ZERO);
        root.addOrReplaceChild("body", CubeListBuilder.create()
            .texOffs(0, 24).addBox(-4, 0, -2, 8, 12, 4), PartPose.ZERO);
        root.addOrReplaceChild("right_arm", CubeListBuilder.create()
            .texOffs(24, 24).addBox(-2, -2, -2, 3, 12, 4), PartPose.offset(-5, 2, 0));
        root.addOrReplaceChild("left_arm", CubeListBuilder.create()
            .texOffs(24, 24).mirror().addBox(-1, -2, -2, 3, 12, 4), PartPose.offset(5, 2, 0));
        root.addOrReplaceChild("right_leg", CubeListBuilder.create()
            .texOffs(40, 24).addBox(-2, 0, -2, 4, 12, 4), PartPose.offset(-1.9F, 12, 0));
        root.addOrReplaceChild("left_leg", CubeListBuilder.create()
            .texOffs(40, 24).mirror().addBox(-2, 0, -2, 4, 12, 4), PartPose.offset(1.9F, 12, 0));
        return LayerDefinition.create(mesh, 128, 64);
    }

    // The baby has a 7px head and an 18px spark on a 6px body, with short arms and legs; it stands 18px tall.
    static LayerDefinition babyLayer() {
        var mesh = HumanoidModel.createMesh(CubeDeformation.NONE, 0);
        var root = mesh.getRoot();
        var head = root.addOrReplaceChild("head", CubeListBuilder.create()
            .texOffs(0, 0).addBox(-3.5F, -7, -2.5F, 7, 7, 6)
            .texOffs(28, 0).addBox(-3.5F, -6, -3.5F, 7, 5, 1)
            .texOffs(28, 6).addBox(-2.5F, -7, -3.5F, 5, 1, 1)
            .texOffs(28, 8).addBox(-2.5F, -1, -3.5F, 5, 1, 1), PartPose.ZERO);
        head.addOrReplaceChild("halo", CubeListBuilder.create()
            .texOffs(0, 14).addBox(-9, -9, 0, 18, 18, 0), PartPose.offset(0, -3.5F, -2.55F));
        root.addOrReplaceChild("hat", CubeListBuilder.create(), PartPose.ZERO);
        root.addOrReplaceChild("body", CubeListBuilder.create()
            .texOffs(0, 34).addBox(-3, 0, -1.5F, 6, 6, 3), PartPose.ZERO);
        root.addOrReplaceChild("right_arm", CubeListBuilder.create()
            .texOffs(20, 34).addBox(-1, -1, -1, 2, 6, 2), PartPose.ZERO);
        root.addOrReplaceChild("left_arm", CubeListBuilder.create()
            .texOffs(20, 34).mirror().addBox(-1, -1, -1, 2, 6, 2), PartPose.ZERO);
        root.addOrReplaceChild("right_leg", CubeListBuilder.create()
            .texOffs(30, 34).addBox(-1.5F, 0, -1.5F, 3, 5, 3), PartPose.offset(-1.5F, 0, 0));
        root.addOrReplaceChild("left_leg", CubeListBuilder.create()
            .texOffs(30, 34).mirror().addBox(-1.5F, 0, -1.5F, 3, 5, 3), PartPose.offset(1.5F, 0, 0));
        return LayerDefinition.create(mesh, 64, 64);
    }

    static final class Model extends HumanoidModel<Claude> {
        private final boolean baby;

        Model(ModelPart root, boolean baby) {
            super(root, RenderType::entityCutout);
            this.baby = baby;
        }

        @Override
        public void setupAnim(Claude claude, float walk, float walkAmount, float age, float headYaw, float headPitch) {
            super.setupAnim(claude, walk, walkAmount, age, headYaw, headPitch);
            if (baby) {
                // The humanoid animation places the joints for a player-sized body; move them onto the baby's.
                head.y += 13;
                body.y += 13;
                rightArm.y += 12;
                leftArm.y += 12;
                rightLeg.y += 7;
                leftLeg.y += 7;
                rightArm.x *= 0.8F;
                rightArm.z *= 0.8F;
                leftArm.x *= 0.8F;
                leftArm.z *= 0.8F;
            }
        }

        // Armour is shaped for a player's 8px head, 8x12x4 body and 4x12x4 limbs; each piece is scaled to fit this model's.
        @Override
        public void copyPropertiesTo(HumanoidModel<Claude> armor) {
            super.copyPropertiesTo(armor);
            if (baby) {
                scale(armor.head, 0.875F, 0.875F);
                scale(armor.body, 0.75F, 0.5F);
                scale(armor.rightArm, 0.5F, 0.5F);
                scale(armor.leftArm, 0.5F, 0.5F);
                scale(armor.rightLeg, 0.75F, 5 / 12F);
                scale(armor.leftLeg, 0.75F, 5 / 12F);
            } else scale(armor.head, 1.125F, 1.125F);
            armor.hat.copyFrom(armor.head);
        }

        private static void scale(ModelPart part, float across, float tall) {
            part.xScale = part.zScale = across;
            part.yScale = tall;
        }

        // Held items are placed for a player's 10px reach to the hand; at half size they sit in the baby's 5px one.
        @Override
        public void translateToHand(HumanoidArm arm, PoseStack pose) {
            super.translateToHand(arm, pose);
            if (baby) pose.scale(0.5F, 0.5F, 0.5F);
        }
    }
}
