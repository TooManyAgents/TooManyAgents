package toomanyagents.ui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Quaternionf;
//? if >=26.3 {
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.util.ARGB;
import org.joml.Vector4f;
//?} else {
/*import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.neoforged.neoforge.client.GlStateBackup;
import org.joml.Matrix4f;
import org.joml.Vector3f;
*///?}

/**
 * Still profile images of any mob, vanilla or modded, generated once per mob for the whole game without reading any
 * agent's world entity. Every view shares them.
 */
final class AgentPortraits {
    private static final int SIZE = 96;
    private static final Map<String, Identifier> IMAGES = new HashMap<>();
    private static Identifier placeholder;
    //? if >=26.3 {
    // The backdrop behind every mob, as RGBA from 0 to 1.
    private static final Vector4f BACKDROP = new Vector4f(17 / 255F, 23 / 255F, 25 / 255F, 1);
    private static ProjectionMatrixBuffer projection;
    private static int made;
    //?}

    private AgentPortraits() {}

    static void render(GuiGraphicsExtractor graphics, String mob, int x, int y, int size) {
        var image = IMAGES.get(mob);
        // A model needs a level to be made in, so without one the placeholder stands in until there is.
        if (image == null && Minecraft.getInstance().level == null) image = placeholder();
        if (image == null) {
            Draw.flush(graphics);
            /*? if >=26.3 {*/AbstractTexture/*?} else {*//*NativeImage*//*?}*/ pixels;
            try { pixels = capture(mob); }
            catch (RuntimeException failure) {
                LogUtils.getLogger().warn("Could not create profile image for {}", mob, failure);
                pixels = null;
            }
            image = pixels == null ? placeholder() : register(pixels);
            IMAGES.put(mob, image);
        }
        //? if >=26.3 {
        // Pictures the GPU renders are stored from their bottom row up, so every picture here is.
        graphics.blit(image, x, y, x + size, y + size, 0, 1, 1, 0);
        //?} else
        //graphics.blit(image, x, y, size, size, 0, 0, SIZE, SIZE, SIZE, SIZE);
    }

    /** The mob's image, or null for a mob that isn't a living entity this game knows. */
    //? if >=26.3 {
    private static AbstractTexture capture(String mob) {
    //?} else
    //private static NativeImage capture(String mob) {
        var client = Minecraft.getInstance();
        var id = Identifier.tryParse(mob);
        var type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        if (type == null || !(toomanyagents.Compat.create(type, client.level) instanceof LivingEntity model)) return null;
        // This temporary model is never spawned or ticked. Only its image is retained.
        //? if >=26.3
        model.setId(-1);
        model.yBodyRot = model.yHeadRot = model.yHeadRotO = 180;
        model.setYRot(180);
        float scale = SIZE * 0.85F / Math.max(0.5F, model.getBbWidth());
        //? if >=26.3 {
        var device = RenderSystem.getDevice();
        // Depth as the main target has it, as NeoForge gives picture-in-picture renderers, for mods that use its stencil.
        var depthFormat = client.gameRenderer.mainRenderTarget().getDepthTexture().getFormat();
        var picture = new Picture(device.createTexture(() -> "Agent portrait",
            GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT, GpuFormat.RGBA8_UNORM, SIZE, SIZE, 1, 1));
        var matrices = RenderSystem.getModelViewStack();
        matrices.pushMatrix();
        try (var depth = device.createTexture(() -> "Agent portrait depth", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_RENDER_ATTACHMENT, depthFormat, SIZE, SIZE, 1, 1);
             var depthView = device.createTextureView(depth)) {
            device.createCommandEncoder().clearColorAndDepthTextures(picture.getTexture(), BACKDROP, depth, 0);
            if (projection == null) projection = new ProjectionMatrixBuffer("Agent portrait");
            var ortho = new Projection();
            ortho.setupOrtho(-1000, 1000, SIZE, SIZE, true);
            RenderSystem.setProjectionMatrix(projection.getBuffer(ortho), ProjectionType.ORTHOGRAPHIC);
            var state = client.getEntityRenderDispatcher().getRenderer(model).createRenderState(model, 1);
            state.shadowPieces.clear();
            state.outlineColor = 0;
            state.lightCoords = 0xF000F0;
            // Facing you, a little above the middle, scaled to its width.
            var pose = new PoseStack();
            pose.translate(SIZE / 2F, SIZE * 0.42F, 50);
            pose.scale(scale, scale, -scale);
            pose.translate(0, model.getEyeHeight(), 0);
            pose.rotate(new Quaternionf().rotateZ((float) Math.PI));
            client.gameRenderer.lighting().setupFor(Lighting.Entry.ENTITY_IN_UI);
            var camera = new CameraRenderState();
            camera.orientation = new Quaternionf().rotateY((float) Math.PI);
            var submits = new SubmitNodeStorage();
            client.getEntityRenderDispatcher().submit(state, camera, 0, 0, 0, pose, submits);
            try (var frame = client.gameRenderer.featureRenderDispatcher().prepareFrame(submits);
                 var pass = device.createCommandEncoder().createRenderPass(() -> "Agent portrait", picture.getTextureView(), Optional.empty(), depthView, OptionalDouble.empty())) {
                RenderSystem.bindDefaultUniforms(pass);
                FeatureRenderDispatcher.renderAllFeatures(pass, frame);
            }
            return picture;
        } catch (RuntimeException failure) {
            picture.close();
            throw failure;
        } finally {
            matrices.popMatrix();
        }
        //?} else {
        /*var state = new GlStateBackup();
        RenderSystem.backupGlState(state);
        var projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        var sorting = RenderSystem.getVertexSorting();
        var lights = RenderSystem.shaderLightDirections.clone();
        var camera = new Quaternionf(client.getEntityRenderDispatcher().cameraOrientation());
        var matrices = RenderSystem.getModelViewStack();
        matrices.pushMatrix();
        TextureTarget target = null;
        try {
            RenderSystem.disableScissor();
            target = new TextureTarget(SIZE, SIZE, true, Minecraft.ON_OSX);
            target.setClearColor(17 / 255F, 23 / 255F, 25 / 255F, 1);
            target.clear(Minecraft.ON_OSX);
            target.bindWrite(true);
            matrices.identity();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, SIZE, SIZE, 0, -1000, 1000), VertexSorting.ORTHOGRAPHIC_Z);
            var graphics = new GuiGraphicsExtractor(client, client.renderBuffers().bufferSource());
            InventoryScreen.renderEntityInInventory(graphics, SIZE / 2F, SIZE * 0.42F, scale,
                new Vector3f(0, model.getEyeHeight(), 0), new Quaternionf().rotateZ((float)Math.PI), new Quaternionf(), model);
            return Screenshot.takeScreenshot(target);
        } finally {
            if (target != null) target.destroyBuffers();
            client.getMainRenderTarget().bindWrite(true);
            matrices.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(projection, sorting);
            RenderSystem.setShaderLights(lights[0], lights[1]);
            client.getEntityRenderDispatcher().overrideCameraOrientation(camera);
            client.getEntityRenderDispatcher().setRenderShadow(true);
            RenderSystem.restoreGlState(state);
        }
        *///?}
    }

    //? if >=26.3 {
    /** A mob's picture, rendered once into its own texture. */
    private static final class Picture extends AbstractTexture {
        Picture(GpuTexture texture) {
            this.texture = texture;
            this.textureView = RenderSystem.getDevice().createTextureView(texture);
        }
    }

    private static Identifier register(NativeImage pixels) { return register(new DynamicTexture(() -> "Agent portrait placeholder", pixels)); }

    private static Identifier register(AbstractTexture texture) {
        var id = Identifier.fromNamespaceAndPath("too_many_agents", "agent_profile/" + made++);
        Minecraft.getInstance().getTextureManager().register(id, texture);
        return id;
    }
    //?} else {
    /*private static Identifier register(NativeImage pixels) {
        return Minecraft.getInstance().getTextureManager().register("agent_profile", new DynamicTexture(pixels));
    }
    *///?}

    private static Identifier placeholder() {
        if (placeholder != null) return placeholder;
        var image = new NativeImage(SIZE, SIZE, false);
        fill(image, 0, 0, SIZE, SIZE, 0xFF191711);
        fill(image, 34, 18, 28, 28, 0xFF9C9E92);
        fill(image, 22, 54, 52, 30, 0xFF9C9E92);
        return placeholder = register(image);
    }

    /** Fills a rectangle of the picture, its corner x, y from the top left; abgr has red in its low byte. */
    private static void fill(NativeImage image, int x, int y, int width, int height, int abgr) {
        //? if >=26.3 {
        image.fillRect(x, SIZE - y - height, width, height, ARGB.fromABGR(abgr));
        //?} else
        //image.fillRect(x, y, width, height, abgr);
    }
}
