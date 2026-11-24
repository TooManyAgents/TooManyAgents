package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.model.data.ModelData;
import toomanyagents.wards.WardBlock;
import toomanyagents.wards.WardBlockEntity;
import toomanyagents.wards.Wards;

/**
 * A ward's crystal, like an end crystal but slower and kept to its block: a cube of amethyst set in stone, balanced on one
 * corner, floating, bobbing and turning. A ward that's off is the same crystal drained of its colour.
 */
public final class WardRenderer implements BlockEntityRenderer<WardBlockEntity> {
    private static final ModelResourceLocation ON = model("ward_crystal"), OFF = model("ward_crystal_off");
    // Degrees and radians a tick: a turn takes 15 seconds and a bob 4, where an end crystal's take 6 and 1.6.
    private static final float SPIN = 1.2F, BOB = Mth.TWO_PI / 80;
    // In its model the cube runs from 4 to 12 pixels and its setting a pixel beyond; on the setting's corner its centre stands
    // half that diagonal high.
    private static final float MIDDLE = 8F / 16, HEIGHT = 5 * Mth.sqrt(3) / 16;
    // Tipping a cube's corner straight down: a quarter of a turn about one axis, then this about another.
    private static final float TIP = (float) Math.toDegrees(Math.atan(1 / Math.sqrt(2)));

    public static void register(IEventBus modBus) {
        modBus.addListener((ModelEvent.RegisterAdditional event) -> List.of(ON, OFF).forEach(event::register));
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> event.registerBlockEntityRenderer(Wards.WARD_ENTITY.get(), context -> new WardRenderer()));
    }

    private static ModelResourceLocation model(String name) {
        return ModelResourceLocation.standalone(ResourceLocation.fromNamespaceAndPath("too_many_agents", "block/" + name));
    }

    @Override public void render(WardBlockEntity ward, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        toomanyagents.ui.ContainedDraw.run(pose, "drawing a ward", () -> draw(ward, partialTick, pose, buffers, light, overlay));
    }

    private void draw(WardBlockEntity ward, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        if (ward.getLevel() == null) return;
        double time = ward.getLevel().getGameTime() + partialTick;
        // Placed or loaded, it starts turned its own way so neighbors don't move in step.
        if (ward.lastTime < 0) {
            ward.angle = Math.floorMod(ward.getBlockPos().hashCode(), 360);
            ward.phase = ward.angle * Mth.DEG_TO_RAD;
        }
        float ticks = ward.lastTime < 0 ? 0 : (float) Math.clamp(time - ward.lastTime, 0, 5);
        ward.lastTime = time;
        ward.angle = (ward.angle + ticks * SPIN) % 360;
        ward.phase = (ward.phase + ticks * BOB) % Mth.TWO_PI;
        // It floats a quarter of a pixel to a pixel and a quarter above its block's floor.
        float lift = (0.75F + 0.5F * Mth.sin(ward.phase)) / 16;

        var client = Minecraft.getInstance();
        var models = client.getModelManager();
        var blocks = client.getBlockRenderer().getModelRenderer();
        var cutout = buffers.getBuffer(Sheets.cutoutBlockSheet());
        pose.pushPose();
        pose.translate(0.5, HEIGHT + lift, 0.5);
        pose.mulPose(Axis.YP.rotationDegrees(ward.angle));
        pose.mulPose(Axis.XP.rotationDegrees(-TIP));
        pose.mulPose(Axis.ZP.rotationDegrees(45));
        pose.translate(-MIDDLE, -MIDDLE, -MIDDLE);
        var crystal = models.getModel(ward.getBlockState().getValue(WardBlock.ACTIVE) ? ON : OFF);
        blocks.renderModel(pose.last(), cutout, null, crystal, 1, 1, 1, light, overlay, ModelData.EMPTY, RenderType.cutout());
        pose.popPose();
    }
}
