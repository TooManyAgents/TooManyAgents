package toomanyagents.ui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import com.google.gson.JsonObject;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import toomanyagents.Nbt;
import toomanyagents.mobs.Mobs;
import toomanyagents.mobs.Robot;
import org.joml.Quaternionf;
import org.joml.Vector3f;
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
//? if >=26.4
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.ARGB;
import org.joml.Vector4f;
//?} else {
/*import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.neoforged.neoforge.client.GlStateBackup;
import org.joml.Matrix4f;
*///?}

/**
 * Still profile images of any mob, vanilla or modded, generated once for each variant of a mob that is shown, for the
 * whole game, and once for each modded agent's own look. Every view shares them.
 */
final class AgentPortraits {
    private static final int SIZE = 96;
    // Kept for the whole game: one per mob and variant, and one per modded agent shown, about 37 KB each.
    private static final Map<String, Identifier> IMAGES = new HashMap<>();
    // Modded agents with no portrait of their own yet, and when to look for one again.
    private static final Map<String, Long> UNKNOWN = new HashMap<>();
    private static Identifier placeholder;
    //? if >=26.3 {
    // The backdrop behind every mob, as RGBA from 0 to 1.
    private static final Vector4f BACKDROP = new Vector4f(17 / 255F, 23 / 255F, 25 / 255F, 1);
    private static ProjectionMatrixBuffer projection;
    //?}
    private static int ids;

    private AgentPortraits() {}

    /** A mob as the game first makes it. */
    static void render(GuiGraphicsExtractor graphics, String mob, int x, int y, int size) { blit(graphics, image(graphics, mob, mob, "", null), x, y, size); }

    /**
     * An agent's portrait: its mob with its body's variants (Variants.of). Another mod's mob keeps its looks in fields
     * of its own, so its agent's portrait copies its body's look once this client sees the body. Until then it wears
     * the look the server would give that agent's body where the body was last, and the mob's own before that.
     */
    static void render(GuiGraphicsExtractor graphics, JsonObject agent, int x, int y, int size) {
        String mob = AgentModels.text(agent, "mob"), variants = AgentModels.text(agent, "variant");
        var image = toomanyagents.Variants.modded(mob) ? agentImage(graphics, agent, mob) : null;
        blit(graphics, image != null ? image : image(graphics, mob + variants, mob, variants, null), x, y, size);
    }

    /** Whether this mob's own portrait is made, which takes a moment the first time. */
    static boolean made(String mob) { return IMAGES.containsKey(mob); }

    /** A vanilla or our own mob's portrait in these variants (Variants.of). */
    static void render(GuiGraphicsExtractor graphics, String mob, String variants, int x, int y, int size) { blit(graphics, image(graphics, mob + variants, mob, variants, null), x, y, size); }

    /** A body drawn live, turned a little to its right and seen from a little above, looking toward the mouse. It fits between these bounds. */
    static void body(GuiGraphicsExtractor graphics, LivingEntity body, int x0, int y0, int x1, int y1, int mouseX, int mouseY) {
        float centerX = (x0 + x1) / 2F, centerY = (y0 + y1) / 2F;
        // Animals are about twice as long as they are wide.
        float size = Math.min((y1 - y0) / (body.getBbHeight() * 1.25F), (x1 - x0) / (body.getBbWidth() * 1.9F));
        float turn = 35, look = (float) Math.toDegrees(Math.atan((centerX - mouseX) / 80)) * 0.6F - turn / 2, down = (float) Math.toDegrees(Math.atan((mouseY - centerY) / 80)) * 0.4F;
        var tilt = new Quaternionf().rotateX((float) Math.toRadians(-18));
        var rotation = new Quaternionf().rotateZ((float) Math.PI).mul(tilt);
        var middle = new Vector3f(0, body.getBbHeight() / 2, 0);
        int ticks = body.tickCount;
        body.tickCount = (int) (Minecraft.getInstance().level.getGameTime() % 100_000);
        //? if >=26.3 {
        var state = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(body).createRenderState(body, 1);
        state.shadowPieces.clear();
        state.outlineColor = 0;
        if (state instanceof LivingEntityRenderState living) {
            living.bodyRot = 180 + turn;
            living.yRot = look;
            living.xRot = down;
        }
        // It is drawn apart from the pose, so it takes screen coordinates, with room around it for what sticks out.
        float scale = Draw.poseScale(graphics), left = Draw.poseX(graphics), top = Draw.poseY(graphics);
        graphics.entity(state, size * scale, middle, rotation, tilt, Math.round(left + (x0 - 16) * scale), Math.round(top + (y0 - 16) * scale),
            Math.round(left + (x1 + 16) * scale), Math.round(top + (y1 + 16) * scale));
        //?} else {
        /*float pitch = body.getXRot();
        body.yBodyRot = body.yBodyRotO = 180 + turn;
        body.yHeadRot = body.yHeadRotO = 180 + turn + look;
        body.setYRot(180 + turn);
        body.setXRot(down);
        body.xRotO = down;
        InventoryScreen.renderEntityInInventory(graphics, centerX, centerY, size, middle, rotation, tilt, body);
        // The ghost in the world is this same body. It turns itself to you, but not its head up or down.
        body.setXRot(pitch);
        body.xRotO = pitch;
        *///?}
        body.tickCount = ticks;
    }

    private static void blit(GuiGraphicsExtractor graphics, Identifier image, int x, int y, int size) {
        //? if >=26.3 {
        // Pictures the GPU renders are stored from their bottom row up, so every picture here is.
        graphics.blit(image, x, y, x + size, y + size, 0, 1, 1, 0);
        //?} else
        //graphics.blit(image, x, y, size, size, 0, 0, SIZE, SIZE, SIZE, SIZE);
    }

    /** A modded agent's own portrait, from its body when seen, else as rolled for it; null until either is known. */
    private static Identifier agentImage(GuiGraphicsExtractor graphics, JsonObject agent, String mob) {
        String key = mob + " " + AgentModels.text(agent, "id");
        var image = IMAGES.get(key);
        if (image != null) return image;
        // Kept apart, so the body's own look replaces it once the body is seen.
        var rolled = IMAGES.get(key + " rolled");
        // Without either, looked for again each second rather than every frame.
        if (rolled == null && System.currentTimeMillis() < UNKNOWN.getOrDefault(key, 0L)) return null;
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        var body = level.getEntities().get(uuid(AgentModels.text(AgentModels.object(agent, "body"), "entityUuid")));
        if (body != null) return image(graphics, key, mob, "", () -> look(body));
        if (rolled != null) return rolled;
        // Only a loaded body has a height, and the server rolls it in your dimension.
        var at = AgentModels.object(agent, "position");
        boolean askable = at.has("x") && at.has("y") && at.has("z") && AgentModels.text(at, "dimension").equals(level.dimension().identifier().toString());
        var look = !askable ? null : SpawnGhost.look(mob, AgentModels.text(agent, "id"),
            BlockPos.containing(at.get("x").getAsDouble(), at.get("y").getAsDouble(), at.get("z").getAsDouble()));
        if (look != null && !look.isDone()) return null;
        if (look != null && !look.join().isEmpty()) return image(graphics, key + " rolled", mob, "", look::join);
        // The server can't roll it where it isn't loaded, so it's asked again next time.
        if (look != null) SpawnGhost.forget(look);
        UNKNOWN.put(key, System.currentTimeMillis() + 1_000);
        return null;
    }

    /** The body's look, without its being hurt, dying or on fire, which its portrait would keep for good. */
    private static CompoundTag look(Entity body) {
        var look = Nbt.save(body);
        for (String passing : new String[]{"HurtTime", "DeathTime", "Fire"}) look.remove(passing);
        return look;
    }

    private static UUID uuid(String text) {
        try { return UUID.fromString(text); } catch (IllegalArgumentException none) { return new UUID(0, 0); }
    }

    /** The image stored under key: the mob with these variants, or wearing this look. */
    private static Identifier image(GuiGraphicsExtractor graphics, String key, String mob, String variants, Supplier<CompoundTag> look) {
        var image = IMAGES.get(key);
        if (image != null) return image;
        // A model needs a level to be made in, so without one the placeholder stands in until there is.
        if (Minecraft.getInstance().level == null) return placeholder();
        Draw.flush(graphics);
        try {
            var model = model(mob);
            if (model != null && look != null) {
                SpawnGhost.wear(model, look.get());
                // The body alone: no name over it, and nothing in its hands or on it but what its mod gave it.
                model.setCustomName(null);
                for (var slot : EquipmentSlot.values()) if (slot != EquipmentSlot.BODY) model.setItemSlot(slot, ItemStack.EMPTY);
            } else if (model != null) toomanyagents.Variants.apply(model, variants);
            image = model == null ? placeholder() : register(capture(model));
        } catch (RuntimeException failure) {
            LogUtils.getLogger().warn("Could not create profile image for {}", mob, failure);
            image = placeholder();
        }
        IMAGES.put(key, image);
        return image;
    }

    /** A model of the mob, never spawned or ticked, or null for a mob that isn't a living entity this game knows. */
    private static LivingEntity model(String mob) {
        var id = Identifier.tryParse(mob);
        var type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        return type != null && toomanyagents.Compat.create(type, Minecraft.getInstance().level) instanceof LivingEntity model ? model : null;
    }

    /** How high its face is: at its eyes, but a robot with a screen sees from over the ones on it. */
    private static float faceHeight(LivingEntity model) {
        return model instanceof Robot && model.getType() != Mobs.CLINKER.get() ? 0.875F : model.getEyeHeight();
    }

    /** The model's image. */
    //? if >=26.3 {
    private static GpuTexture capture(LivingEntity model) {
    //?} else
    //private static NativeImage capture(LivingEntity model) {
        var client = Minecraft.getInstance();
        model.setId(-1);
        model.yBodyRot = model.yHeadRot = model.yHeadRotO = 180;
        model.setYRot(180);
        float scale = SIZE * 0.85F / Math.max(0.5F, model.getBbWidth());
        //? if >=26.3 {
        var device = RenderSystem.getDevice();
        // Depth as the main target has it, as NeoForge gives picture-in-picture renderers, for mods that use its stencil.
        var depthFormat = client.gameRenderer.mainRenderTarget().getDepthTexture().getFormat();
        var picture = device.createTexture(() -> "Agent portrait",
            GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT, GpuFormat.RGBA8_UNORM, SIZE, SIZE, 1, 1);
        var matrices = RenderSystem.getModelViewStack();
        matrices.pushMatrix();
        try (var depth = device.createTexture(() -> "Agent portrait depth", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_RENDER_ATTACHMENT, depthFormat, SIZE, SIZE, 1, 1);
             var depthView = device.createTextureView(depth);
             var view = device.createTextureView(picture)) {
            device.createCommandEncoder().clearColorAndDepthTextures(picture, BACKDROP, depth, 0);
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
            pose.translate(0, faceHeight(model), 0);
            pose.rotate(new Quaternionf().rotateZ((float) Math.PI));
            client.gameRenderer.lighting().setupFor(Lighting.Entry.ENTITY_IN_UI);
            var camera = new CameraRenderState();
            camera.orientation = new Quaternionf().rotateY((float) Math.PI);
            var submits = new SubmitNodeStorage();
            client.getEntityRenderDispatcher().submit(state, camera, 0, 0, 0, pose, submits);
            try (var frame = client.gameRenderer.featureRenderDispatcher().prepareFrame(submits);
                 var pass = device.createCommandEncoder().createRenderPass(() -> "Agent portrait", /*? if >=26.4 {*/RenderPassLayouts.COLOR_DEPTH, /*?}*/view, Optional.empty(), depthView, OptionalDouble.empty())) {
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
                new Vector3f(0, faceHeight(model), 0), new Quaternionf().rotateZ((float)Math.PI), new Quaternionf(), model);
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

    private static Identifier register(NativeImage pixels) {
        var id = id();
        Textures.register(id, pixels);
        return id;
    }

    //? if >=26.3 {
    private static Identifier register(GpuTexture picture) {
        var id = id();
        Textures.register(id, picture);
        return id;
    }
    //?}

    private static Identifier id() { return Identifier.fromNamespaceAndPath("too_many_agents", "agent_profile/" + ids++); }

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
