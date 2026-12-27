package toomanyagents.mobs;

import java.util.function.Function;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
//? if >=26.3 {
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
//?} else {
/*import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.neoforged.neoforge.client.ClientHooks;
*///?}
//? if >=26.4 {
import net.minecraft.client.renderer.pipeline.variant.EntityRenderPipelineVariant;
//?} else if >=26.3 {
/*import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.oit.OitPipelineSet;
*///?}

/**
 * Draws a model in its texture's own colours, under the light where it stands but without the shading Minecraft gives an
 * entity's sides: glowing parts, and see-through ones that have their shading painted on.
 */
final class Unshaded {
    static final Function<Identifier, RenderType> SOLID = Util.memoize(texture -> type("too_many_agents_unshaded", texture, false));
    static final Function<Identifier, RenderType> CLEAR = Util.memoize(texture -> type("too_many_agents_unshaded_clear", texture, true));

    // See-through parts can pass through one another, so none hides what is behind it.
    //? if >=26.3
    private static final DepthStencilState UNSEEN = new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false);

    private Unshaded() {}

    //? if >=26.4 {
    private static RenderType type(String name, Identifier texture, boolean clear) {
        var variant = new EntityRenderPipelineVariant(name, clear ? new ColorTargetState(BlendFunction.TRANSLUCENT) : ColorTargetState.DEFAULT,
            clear ? UNSEEN : DepthStencilState.DEFAULT, EntityRenderPipelineVariant.Lighting.NONE, clear, true, true, true, false, false, false, false, false);
        var setup = clear ? RenderSetup.builder(stage -> RenderPipelines.entity(new RenderPipelines.EntityParameters(variant, stage))).sortOnUpload()
            : RenderSetup.nonOitBuilder(RenderPipelines.entity(new RenderPipelines.EntityParameters(variant, null)));
    //?} else if >=26.3 {
    /*private static final RenderPipeline SOLID_PIPELINE = pipeline("unshaded", ColorTargetState.DEFAULT, DepthStencilState.DEFAULT);
    private static final RenderPipeline CLEAR_PIPELINE = pipeline("unshaded_clear", new ColorTargetState(BlendFunction.TRANSLUCENT), UNSEEN);
    private static final OitPipelineSet CLEAR_OIT = OitPipelineSet.builder(Identifier.fromNamespaceAndPath("too_many_agents", "unshaded_clear"),
            RenderPipeline.builder(RenderPipelines.OIT_ENTITY_SNIPPET).withShaderDefine("NO_CARDINAL_LIGHTING"))
        .withAccumulateModifier(accumulate -> accumulate.withBindGroupLayout(BindGroupLayouts.SAMPLER1).withBindGroupLayout(BindGroupLayouts.SAMPLER2)).build();

    private static RenderPipeline pipeline(String name, ColorTargetState target, DepthStencilState depth) {
        return RenderPipeline.builder(RenderPipelines.ENTITY_SNIPPET).withLocation(Identifier.fromNamespaceAndPath("too_many_agents", "pipeline/" + name))
            .withShaderDefine("ALPHA_CUTOUT", 0.1F).withShaderDefine("NO_CARDINAL_LIGHTING").withBindGroupLayout(BindGroupLayouts.SAMPLER1)
            .withColorTargetState(target).withDepthStencilState(depth).build();
    }

    private static RenderType type(String name, Identifier texture, boolean clear) {
        var setup = clear ? RenderSetup.builder(CLEAR_PIPELINE).setOitPipelines(CLEAR_OIT).sortOnUpload() : RenderSetup.builder(SOLID_PIPELINE);
    *///?}
    //? if >=26.3 {
        return RenderType.create(name, setup.withTexture("Sampler0", texture).useLightmap().useOverlay().affectsCrumbling()
            .setOutline(RenderSetup.OutlineProperty.AFFECTS_OUTLINE).createRenderSetup());
    }
    //?} else {
    /*private static RenderType type(String name, Identifier texture, boolean clear) {
        return RenderType.create(name, DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 1536, true, clear, RenderType.CompositeState.builder()
            .setShaderState(new RenderStateShard.ShaderStateShard(ClientHooks.ClientEvents::getEntityTranslucentUnlitShader))
            .setTextureState(new RenderStateShard.TextureStateShard(texture, false, false))
            .setTransparencyState(clear ? RenderStateShard.TRANSLUCENT_TRANSPARENCY : RenderStateShard.NO_TRANSPARENCY)
            .setWriteMaskState(clear ? RenderStateShard.COLOR_WRITE : RenderStateShard.COLOR_DEPTH_WRITE)
            .setLightmapState(RenderStateShard.LIGHTMAP).setOverlayState(RenderStateShard.OVERLAY).createCompositeState(true));
    }
    *///?}
}
