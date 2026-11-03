package toomanyagents;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.GlStateBackup;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

/** Bounded Minecraft world renders from a body's eyes or a free camera. The displayed player camera is never changed. */
public final class CameraCapture {
    // Terrain this far around the body is meshed and waited for; elsewhere the player's compiled sections are used as they are.
    private static final int BODY_RADIUS = 64, MAX_WAITING = 16;
    /** A camera. Without from and at it is the body's eyes and gaze; ortho is blocks across, 0 for perspective. */
    public record View(Vec3 from, Vec3 at, float fov, double ortho, boolean cut, int width, int height, Plan plan) {
        public static final View EYES = new View(null, null, 70, 0, false, 960, 540, null);
        public View {
            if (width < 64 || width > 1920 || height < 64 || height > 1080)
                throw new IllegalArgumentException("width must be 64-1920 and height 64-1080 pixels");
            if (!(fov >= 10 && fov <= 120)) throw new IllegalArgumentException("fov must be 10-120 degrees");
            if (!(ortho == 0 || ortho >= 1 && ortho <= 1024)) throw new IllegalArgumentException("ortho must be 1-1024 blocks across");
            if (cut && at == null) throw new IllegalArgumentException("cut needs at: it hides everything between the camera and the plane through at");
            if (from != null && at != null && from.distanceToSqr(at) < 1e-4) throw new IllegalArgumentException("from and at must differ");
        }

        static View of(JsonObject args, Plan plan) {
            Vec3 from = point(args, "from"), at = point(args, "at");
            double ortho = number(args, "ortho", 0);
            int width = (int) number(args, "width", 960), height = (int) number(args, "height", 540);
            // A plan without a viewpoint is shown whole, isometric from the southeast.
            if (plan != null && from == null) {
                var size = plan.size();
                if (at == null) at = size.scale(0.5);
                from = at.add(new Vec3(1, 1, 1).normalize().scale(size.length() * 2 + 8));
                double across = size.x + size.z;
                if (!args.has("ortho")) ortho = Math.max(1, 1.15 * Math.max(0.7071 * across, (0.8165 * size.y + 0.4082 * across) * width / height));
            } else if (plan != null && at == null) at = plan.size().scale(0.5);
            return new View(from, at, (float) number(args, "fov", 70), ortho, args.has("cut") && args.get("cut").getAsBoolean(), width, height, plan);
        }

        private static Vec3 point(JsonObject args, String key) {
            if (!args.has(key) || args.get(key).isJsonNull()) return null;
            if (!args.get(key).isJsonObject()) throw new IllegalArgumentException(key + " must be a position {x, y, z}");
            var p = args.getAsJsonObject(key);
            var point = new Vec3(number(p, "x", Double.NaN), number(p, "y", Double.NaN), number(p, "z", Double.NaN));
            if (!Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z) || point.length() > 30_000_000)
                throw new IllegalArgumentException(key + " must be a position {x, y, z}");
            return point;
        }

        private static double number(JsonObject args, String key, double fallback) {
            if (!args.has(key) || args.get(key).isJsonNull()) return fallback;
            if (!args.get(key).isJsonPrimitive() || !args.getAsJsonPrimitive(key).isNumber()) throw new IllegalArgumentException(key + " must be a number");
            return args.get(key).getAsDouble();
        }
    }

    /** A plan drawn alone instead of the world, turned and mirrored as placed, with its lowest corner at 0,0,0. */
    record Plan(Schematic schematic, Schematic.Placement placement) {
        Vec3 size() {
            var size = placement.size(schematic);
            return new Vec3(size.getX(), size.getY(), size.getZ());
        }
    }

    private final Supplier<String> worldSession;
    private final ConcurrentLinkedQueue<Request> queue = new ConcurrentLinkedQueue<>();
    private boolean rendering;

    private static final class Request {
        final UUID body;
        final String session;
        final View view;
        final CompletableFuture<JsonObject> result = new CompletableFuture<>();
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        ClientLevel level;
        boolean preparing, encoding;
        Request(UUID body, String session, View view) { this.body = body; this.session = session; this.view = view; }
    }

    public CameraCapture(Supplier<String> worldSession) {
        this.worldSession = Objects.requireNonNull(worldSession);
        NeoForge.EVENT_BUS.addListener(this::frame);
        NeoForge.EVENT_BUS.addListener(this::afterWeather);
    }

    /** Prepares and renders one image at a time, in request order: the remote terrain cache holds one body's surroundings. */
    public CompletableFuture<JsonObject> capture(UUID bodyUuid, String expectedWorldSession, View view) {
        if (bodyUuid == null || expectedWorldSession == null || expectedWorldSession.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("A body and current world session are required."));
        }
        var request = new Request(bodyUuid, expectedWorldSession, Objects.requireNonNull(view));
        if (queue.size() >= MAX_WAITING)
            return CompletableFuture.failedFuture(new IllegalStateException("Too many camera images are waiting; await some before asking for more."));
        queue.add(request);
        request.result.orTimeout(31, TimeUnit.SECONDS).whenComplete((result, failure) -> queue.remove(request));
        return request.result;
    }

    private void prepare(Request request) {
        request.preparing = true;
        RemoteTerrain.prepare(request.body, () -> !request.result.isDone() && request.session.equals(worldSession.get()))
            .whenComplete((ready, failure) -> Minecraft.getInstance().execute(() -> {
                if (request.result.isDone()) return;
                if (failure != null) { request.result.completeExceptionally(failure); return; }
                try {
                request.level = Minecraft.getInstance().level;
                body(request);
                } catch (Exception unavailable) { request.result.completeExceptionally(unavailable); }
            }));
    }

    private Entity body(Request request) {
        var client = Minecraft.getInstance();
        if (!request.session.equals(worldSession.get()) || request.level == null || client.level != request.level) {
            throw new IllegalStateException("World changed before the camera image was captured.");
        }
        if (!client.hasSingleplayerServer() || client.player == null || client.noRender || client.getOverlay() != null) {
            throw new IllegalStateException("An active local world is required for a camera image.");
        }
        Entity body = request.level.getEntities().get(request.body);
        if (body == null) body = RemoteTerrain.entity(request.body);
        if (body == null || body.isRemoved() || !body.isAlive()) {
            throw new IllegalStateException("The NPC body is not loaded in the player's current dimension.");
        }
        return body;
    }

    private void frame(RenderFrameEvent.Pre event) {
        RemoteTerrain.tick();
        Request request = queue.peek();
        if (request == null || request.result.isDone() || request.encoding) return;
        if (!request.preparing) { prepare(request); return; }
        if (request.level == null) return;
        try {
            if (System.nanoTime() > request.deadline) throw new IllegalStateException("Camera image expired while waiting for loaded terrain.");
            Entity body = body(request);
            var client = Minecraft.getInstance();
            var renderer = client.levelRenderer;
            // Let the ordinary frame finish renderer rebuilds or reposition the player's chunk cache first.
            if (renderer.viewArea == null || renderer.sectionRenderDispatcher == null
                    || renderer.lastViewDistance != client.options.getEffectiveRenderDistance()
                    || renderer.lastCameraSectionX != SectionPos.posToSectionCoord(client.player.getX())
                    || renderer.lastCameraSectionY != SectionPos.posToSectionCoord(client.player.getY())
                    || renderer.lastCameraSectionZ != SectionPos.posToSectionCoord(client.player.getZ())) return;
            var view = request.view;
            boolean alone = view.plan() != null;
            var camera = new ViewCamera(request.level, body, view);
            var eye = camera.getPosition();
            var look = camera.getLookVector();
            float near = 0.05F;
            if (view.cut()) near = (float) Math.max(near, cutPoint(view.at(), look).subtract(eye).dot(new Vec3(look)));
            var rotation = new Matrix4f().rotation(camera.rotation().conjugate(new Quaternionf()));
            // Cull with a distant far plane, then fit the far plane to the terrain found.
            var frustum = new Frustum(rotation, projection(view, near, 4096));
            frustum.prepare(eye.x, eye.y, eye.z);
            List<SectionRenderDispatcher.RenderSection> sections = alone ? List.of() : sections(renderer, eye, frustum, body.blockPosition());
            if (sections == null) return;
            float far = near + 16;
            for (var section : sections) far = (float) Math.max(far, Math.sqrt(section.getBoundingBox().getCenter().distanceToSqr(eye)) + 14);
            var plan = view.plan() == null ? null : new PlanBlocks(request.level, view.plan(), body.blockPosition());
            if (plan != null) far = (float) Math.max(far, view.plan().size().scale(0.5).distanceTo(eye) + view.plan().size().length() / 2 + 2);
            var projection = projection(view, near, far);
            frustum = new Frustum(rotation, projection);
            frustum.prepare(eye.x, eye.y, eye.z);
            RemoteTerrain.sortTransparency(sections, eye);
            var cutAt = eye.add(new Vec3(look).scale(near));
            var cut = view.cut() && !alone ? cutBlocks(request.level, sections, cutAt, new Vec3(look)) : List.<BlockPos>of();
            var planCut = view.cut() && plan != null ? plan.cut(cutAt, new Vec3(look)) : List.<BlockPos>of();
            NativeImage image = render(client, camera, projection, rotation, frustum, sections, view, far, cut, plan, planCut);
            request.encoding = true;
            var numbers = new JsonObject();
            numbers.add("position", rounded(eye));
            numbers.add("direction", rounded(new Vec3(look)));
            numbers.add("up", rounded(new Vec3(camera.getUpVector())));
            if (view.ortho() > 0) numbers.addProperty("ortho", view.ortho());
            else numbers.addProperty("fov", view.fov());
            numbers.addProperty("width", view.width());
            numbers.addProperty("height", view.height());
            var metadata = new JsonObject();
            metadata.addProperty("capturedAtMs", System.currentTimeMillis());
            metadata.add("camera", numbers);
            Util.ioPool().execute(() -> encode(request, image, metadata));
        } catch (Exception failure) { request.result.completeExceptionally(failure); }
    }

    /** A straight cut through a block position (a whole coordinate) runs through the middle of that block, not along its face. */
    private static Vec3 cutPoint(Vec3 at, org.joml.Vector3f look) {
        double x = at.x, y = at.y, z = at.z;
        if (Math.abs(look.x()) > 0.9999 && x == Math.floor(x)) x += 0.5;
        if (Math.abs(look.y()) > 0.9999 && y == Math.floor(y)) y += 0.5;
        if (Math.abs(look.z()) > 0.9999 && z == Math.floor(z)) z += 0.5;
        return new Vec3(x, y, z);
    }

    private static JsonObject rounded(Vec3 v) {
        return Observations.position(new Vec3(Math.round(v.x * 1e4) / 1e4, Math.round(v.y * 1e4) / 1e4, Math.round(v.z * 1e4) / 1e4));
    }

    private static Matrix4f projection(View view, float near, float far) {
        float aspect = (float) view.width() / view.height();
        if (view.ortho() == 0) return new Matrix4f().perspective((float) Math.toRadians(view.fov()), aspect, near, far);
        float x = (float) view.ortho() / 2, y = x / aspect;
        return new Matrix4f().setOrtho(-x, x, -y, y, near, far);
    }

    /**
     * Real compiled meshes, independent of the player's visibility/occlusion graph: everything the player has compiled
     * in view, plus the body's surroundings, which may be loaded only on the server. No chunk loads or unbounded scans.
     */
    private List<SectionRenderDispatcher.RenderSection> sections(LevelRenderer renderer, Vec3 eye, Frustum frustum, BlockPos body) {
        var client = Minecraft.getInstance();
        var chosen = new HashMap<BlockPos, SectionRenderDispatcher.RenderSection>();
        for (var section : renderer.viewArea.sections) {
            if (section.isDirty() || section.getCompiled() == SectionRenderDispatcher.CompiledSection.UNCOMPILED
                || RemoteTerrain.remoteOnly(section.getOrigin()) || !frustum.isVisible(section.getBoundingBox())) continue;
            chosen.put(section.getOrigin().immutable(), section);
        }
        var center = SectionPos.of(body);
        var middle = Vec3.atCenterOf(body);
        var regionCache = new RenderRegionCache();
        boolean waiting = false;
        int scheduled = 0, reach = BODY_RADIUS >> 4;
        for (int x = -reach; x <= reach; x++) for (int y = -reach; y <= reach; y++) for (int z = -reach; z <= reach; z++) {
            var origin = new BlockPos((center.x() + x) * 16, (center.y() + y) * 16, (center.z() + z) * 16);
            if (chosen.containsKey(origin) || client.level.isOutsideBuildHeight(origin)) continue;
            var box = new net.minecraft.world.phys.AABB(origin.getX(), origin.getY(), origin.getZ(), origin.getX() + 16, origin.getY() + 16, origin.getZ() + 16);
            if (box.distanceToSqr(middle) > BODY_RADIUS * BODY_RADIUS || !frustum.isVisible(box)) continue;
            if (client.level.getChunkSource().getChunk(origin.getX() >> 4, origin.getZ() >> 4,
                net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false) == null) continue;
            var section = renderer.viewArea.getRenderSectionAt(origin);
            if (section == null || !section.getOrigin().equals(origin) || RemoteTerrain.remoteOnly(origin)) section = RemoteTerrain.mesh(origin);
            if (section.isDirty() || section.getCompiled() == SectionRenderDispatcher.CompiledSection.UNCOMPILED) {
                // Vanilla cancels rebuilds without neighboring chunks; waiting cannot produce a mesh.
                if (!section.hasAllNeighbors()) continue;
                waiting = true;
                if (section.isDirty() && scheduled++ < 16) {
                    section.rebuildSectionAsync(renderer.sectionRenderDispatcher, regionCache);
                    section.setNotDirty();
                }
            } else chosen.put(origin, section);
        }
        if (waiting) return null;
        var sections = new ArrayList<>(chosen.values());
        sections.sort(java.util.Comparator.comparingDouble(section -> section.getBoundingBox().getCenter().distanceToSqr(eye)));
        return sections;
    }

    /** Solid blocks the cut passes through. Terrain meshes are hollow, so without a fill cut ground shows through to the sky. */
    private static List<BlockPos> cutBlocks(ClientLevel level, List<SectionRenderDispatcher.RenderSection> sections, Vec3 point, Vec3 normal) {
        double offset = normal.dot(point), half = (Math.abs(normal.x) + Math.abs(normal.y) + Math.abs(normal.z)) / 2;
        var cut = new ArrayList<BlockPos>();
        for (var section : sections) {
            var origin = section.getOrigin();
            if (Math.abs(normal.dot(section.getBoundingBox().getCenter()) - offset) > half * 16) continue;
            for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                // Strictly inside, so a cut along a block face leaves that face as it is.
                double distance = normal.x * (origin.getX() + x + .5) + normal.y * (origin.getY() + y + .5) + normal.z * (origin.getZ() + z + .5) - offset;
                if (Math.abs(distance) >= half - 1e-4) continue;
                var pos = origin.offset(x, y, z);
                if (level.getBlockState(pos).isSolidRender(level, pos)) cut.add(pos.immutable());
                if (cut.size() >= 200_000) return cut;
            }
        }
        return cut;
    }

    /** Fills each cut block's cross-section with its map color by drawing the inner faces the cut exposes. */
    private static void drawCut(net.minecraft.world.level.BlockGetter level, List<BlockPos> cut, Vec3 eye, Vec3 look, boolean ortho) {
        var buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (var pos : cut) {
            int color = level.getBlockState(pos).getMapColor(level, pos).col;
            if (color == 0) color = 0x707070;
            int r = (color >> 16 & 255) * 3 / 4, g = (color >> 8 & 255) * 3 / 4, b = (color & 255) * 3 / 4;
            float x0 = (float) (pos.getX() - eye.x), y0 = (float) (pos.getY() - eye.y), z0 = (float) (pos.getZ() - eye.z);
            float x1 = x0 + 1, y1 = y0 + 1, z1 = z0 + 1;
            for (var face : net.minecraft.core.Direction.values()) {
                var n = face.getNormal();
                float cx = (x0 + x1) / 2 + n.getX() * (x1 - x0) / 2, cy = (y0 + y1) / 2 + n.getY() * (y1 - y0) / 2, cz = (z0 + z1) / 2 + n.getZ() * (z1 - z0) / 2;
                // Only faces turned away from the camera: the inside of the block, seen through the cut.
                double facing = ortho ? n.getX() * look.x + n.getY() * look.y + n.getZ() * look.z : n.getX() * cx + n.getY() * cy + n.getZ() * cz;
                if (facing <= 0) continue;
                float[][] corners = switch (face.getAxis()) {
                    case X -> new float[][] { {cx, y0, z0}, {cx, y1, z0}, {cx, y1, z1}, {cx, y0, z1} };
                    case Y -> new float[][] { {x0, cy, z0}, {x1, cy, z0}, {x1, cy, z1}, {x0, cy, z1} };
                    case Z -> new float[][] { {x0, y0, cz}, {x1, y0, cz}, {x1, y1, cz}, {x0, y1, cz} };
                };
                for (var c : corners) buffer.addVertex(c[0], c[1], c[2]).setColor(r, g, b, 255);
            }
        }
        var mesh = buffer.build();
        if (mesh == null) return;
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();
        // Win depth ties with real faces on the same plane without opening seams between blocks.
        RenderSystem.enablePolygonOffset();
        RenderSystem.polygonOffset(-1, -4);
        BufferUploader.drawWithShader(mesh);
        RenderSystem.polygonOffset(0, 0);
        RenderSystem.disablePolygonOffset();
    }

    /** Draws the plan's blocks with their own models and block entity renderers, as falling blocks are drawn. */
    private static void drawPlan(Minecraft client, PlanBlocks plan, Vec3 eye) {
        var dispatcher = client.getBlockRenderer();
        var buffers = client.renderBuffers().bufferSource();
        var pose = new com.mojang.blaze3d.vertex.PoseStack();
        var random = net.minecraft.util.RandomSource.create();
        com.mojang.blaze3d.platform.Lighting.setupLevel();
        for (var entry : plan.states.entrySet()) {
            var pos = entry.getKey();
            var state = entry.getValue();
            pose.pushPose();
            pose.translate(pos.getX() - eye.x, pos.getY() - eye.y, pos.getZ() - eye.z);
            if (state.getRenderShape() == net.minecraft.world.level.block.RenderShape.MODEL) {
                var model = dispatcher.getBlockModel(state);
                long seed = state.getSeed(pos);
                for (var type : model.getRenderTypes(state, net.minecraft.util.RandomSource.create(seed), ModelData.EMPTY))
                    dispatcher.getModelRenderer().tesselateBlock(plan, model, state, pos, pose,
                        buffers.getBuffer(net.neoforged.neoforge.client.RenderTypeHelper.getMovingBlockRenderType(type)), true, random, seed,
                        net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, ModelData.EMPTY, type);
            }
            // Liquids write section-local positions without the pose, so they are offset from the section's corner.
            var fluid = state.getFluidState();
            if (!fluid.isEmpty()) {
                var type = net.neoforged.neoforge.client.RenderTypeHelper.getMovingBlockRenderType(net.minecraft.client.renderer.ItemBlockRenderTypes.getRenderLayer(fluid));
                dispatcher.renderLiquid(pos, plan, new Offset(buffers.getBuffer(type), (float) ((pos.getX() & ~15) - eye.x),
                    (float) ((pos.getY() & ~15) - eye.y), (float) ((pos.getZ() & ~15) - eye.z)), state, fluid);
            }
            if (state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block) {
                try {
                    var entity = block.newBlockEntity(pos, state);
                    if (entity != null) {
                        // Without a level, renderers draw item forms: chests facing south, beds whole from each half.
                        entity.setLevel(client.level);
                        var tag = plan.data.get(pos);
                        if (tag != null) entity.loadWithComponents(tag, client.level.registryAccess());
                        client.getBlockEntityRenderDispatcher().renderItem(entity, pose, buffers,
                            net.minecraft.client.renderer.LightTexture.FULL_BRIGHT, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
                    }
                } catch (RuntimeException needsLevel) {
                    // A renderer that needs a real level leaves the block as its model alone.
                }
            }
            pose.popPose();
        }
        buffers.endBatch();
    }

    private record Offset(com.mojang.blaze3d.vertex.VertexConsumer to, float x, float y, float z) implements com.mojang.blaze3d.vertex.VertexConsumer {
        @Override public com.mojang.blaze3d.vertex.VertexConsumer addVertex(float x, float y, float z) { to.addVertex(this.x + x, this.y + y, this.z + z); return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setColor(int r, int g, int b, int a) { to.setColor(r, g, b, a); return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv(float u, float v) { to.setUv(u, v); return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv1(int u, int v) { to.setUv1(u, v); return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv2(int u, int v) { to.setUv2(u, v); return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setNormal(float x, float y, float z) { to.setNormal(x, y, z); return this; }
    }

    /** A plan's blocks where the picture puts them, lit as by daylight whatever the time. Render thread only. */
    private static final class PlanBlocks implements net.minecraft.world.level.BlockAndTintGetter {
        private static final int MAX_BLOCKS = 1 << 18;
        final ClientLevel level;
        final BlockPos tint;
        final java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> states = new HashMap<>();
        final java.util.Map<BlockPos, net.minecraft.nbt.CompoundTag> data = new HashMap<>();

        PlanBlocks(ClientLevel level, Plan plan, BlockPos body) {
            this.level = level;
            this.tint = body;
            var schematic = plan.schematic();
            for (int y = 0; y < schematic.sizeY; y++) for (int z = 0; z < schematic.sizeZ; z++) for (int x = 0; x < schematic.sizeX; x++) {
                int index = schematic.index(x, y, z);
                var state = schematic.at(index);
                if (state == null || state.isAir()) continue;
                if (states.size() >= MAX_BLOCKS) throw new IllegalArgumentException("The plan has over " + MAX_BLOCKS + " blocks to draw; show part of it.");
                var pos = plan.placement().world(schematic, x, y, z);
                states.put(pos, plan.placement().state(state));
                var tag = schematic.blockEntities.get(index);
                if (tag != null) data.put(pos, tag);
            }
        }

        /** Solid blocks the cut passes through, as cutBlocks finds them in the world. */
        List<BlockPos> cut(Vec3 point, Vec3 normal) {
            double offset = normal.dot(point), half = (Math.abs(normal.x) + Math.abs(normal.y) + Math.abs(normal.z)) / 2;
            var cut = new ArrayList<BlockPos>();
            for (var entry : states.entrySet()) {
                var pos = entry.getKey();
                double distance = normal.x * (pos.getX() + .5) + normal.y * (pos.getY() + .5) + normal.z * (pos.getZ() + .5) - offset;
                if (Math.abs(distance) < half - 1e-4 && entry.getValue().isSolidRender(this, pos)) cut.add(pos);
            }
            return cut;
        }

        @Override public net.minecraft.world.level.block.state.BlockState getBlockState(BlockPos pos) {
            return states.getOrDefault(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        }
        @Override public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public int getHeight() { return level.getHeight(); }
        @Override public int getMinBuildHeight() { return level.getMinBuildHeight(); }
        @Override public float getShade(net.minecraft.core.Direction side, boolean shade) { return level.getShade(side, shade); }
        @Override public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() { return level.getLightEngine(); }
        // Grass and leaf colors come from where the body stands.
        @Override public int getBlockTint(BlockPos pos, net.minecraft.world.level.ColorResolver resolver) { return level.getBlockTint(tint, resolver); }
        @Override public int getBrightness(net.minecraft.world.level.LightLayer layer, BlockPos pos) { return 15; }
        @Override public int getRawBrightness(BlockPos pos, int darkening) { return 15; }
    }

    private void afterWeather(RenderLevelStageEvent event) {
        // The fixed frustum is only a visibility lock; suppress vanilla's captured-frustum debug mesh.
        if (rendering && event.getStage() == RenderLevelStageEvent.Stage.AFTER_WEATHER) {
            event.getLevelRenderer().capturedFrustum = null;
        }
    }

    private NativeImage render(Minecraft client, Camera camera, Matrix4f projection, Matrix4f rotation, Frustum frustum,
                               List<SectionRenderDispatcher.RenderSection> sections, View view, float far, List<BlockPos> cut,
                               PlanBlocks plan, List<BlockPos> planCut) {
        // The isolated target also bounds GPU readback. No normal framebuffer pixels are overwritten.
        NativeImage image = null;
        try (var state = new RenderState(client)) {
            state.target = new TextureTarget(view.width(), view.height(), true, Minecraft.ON_OSX);
            client.mainRenderTarget = state.target;
            state.target.bindWrite(true);
            client.profiler = InactiveProfiler.INSTANCE;
            client.hitResult = null;
            client.crosshairPickEntity = null;
            client.gameRenderer.setPanoramicMode(true); // Vanilla's capture mode suppresses hand/outline postprocessing.
            // Fog fades the far edge of a perspective view; an orthographic view has no far edge to fade.
            client.gameRenderer.renderDistance = view.ortho() > 0 ? far * 4 : far;
            // Clouds only hide the world from a camera above them.
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            // Draw every loaded entity in view, however far the camera is from it.
            Entity.setViewScale(Math.max(Entity.getViewScale(), far / 32));
            client.gameRenderer.mainCamera = camera;
            var renderer = client.levelRenderer;
            renderer.cloudBuffer = null;
            renderer.generateClouds = true;
            renderer.transparencyChain = null;
            renderer.itemEntityTarget = null;
            renderer.translucentTarget = null;
            renderer.weatherTarget = null;
            renderer.capturedFrustum = frustum;
            renderer.captureFrustum = false;
            renderer.frustumPos.set(camera.getPosition().x, camera.getPosition().y, camera.getPosition().z);
            renderer.visibleSections.clear();
            renderer.visibleSections.addAll(sections);
            // Avoid changing or asynchronously rebuilding the player's occlusion/transparency caches.
            renderer.prevCamX = Math.floor(camera.getPosition().x / 8);
            renderer.prevCamY = Math.floor(camera.getPosition().y / 8);
            renderer.prevCamZ = Math.floor(camera.getPosition().z / 8);
            renderer.xTransparentOld = camera.getPosition().x;
            renderer.yTransparentOld = camera.getPosition().y;
            renderer.zTransparentOld = camera.getPosition().z;
            RenderSystem.modelViewStack = new Matrix4fStack(16);
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(projection, view.ortho() > 0 ? VertexSorting.ORTHOGRAPHIC_Z : VertexSorting.DISTANCE_TO_ORIGIN);
            rendering = true;
            RemoteTerrain.drawing(true);
            var extra = RemoteTerrain.globalEntities();
            synchronized (renderer.globalBlockEntities) {
                extra.removeAll(renderer.globalBlockEntities);
                renderer.globalBlockEntities.addAll(extra);
            }
            state.restore.add(() -> { synchronized (renderer.globalBlockEntities) { renderer.globalBlockEntities.removeAll(extra); } });
            if (plan != null) {
                // A plan alone, on a plain ground of light.
                RenderSystem.clearColor(0.82F, 0.85F, 0.88F, 1);
                RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
                FogRenderer.setupNoFog();
            } else renderer.renderLevel(DeltaTracker.ONE, false, camera, client.gameRenderer, client.gameRenderer.lightTexture(), rotation, projection);
            if (plan != null || !cut.isEmpty()) {
                state.target.bindWrite(false);
                RenderSystem.setProjectionMatrix(projection, view.ortho() > 0 ? VertexSorting.ORTHOGRAPHIC_Z : VertexSorting.DISTANCE_TO_ORIGIN);
                RenderSystem.getModelViewStack().pushMatrix().set(rotation);
                RenderSystem.applyModelViewMatrix();
                var eye = camera.getPosition();
                var look = new Vec3(camera.getLookVector());
                if (plan != null) drawPlan(client, plan, eye);
                if (!cut.isEmpty()) drawCut(client.level, cut, eye, look, view.ortho() > 0);
                if (!planCut.isEmpty()) drawCut(plan, planCut, eye, look, view.ortho() > 0);
                RenderSystem.getModelViewStack().popMatrix();
                RenderSystem.applyModelViewMatrix();
            }
            image = Screenshot.takeScreenshot(state.target);
            return image;
        } catch (RuntimeException failure) {
            if (image != null) image.close();
            throw failure;
        } finally { rendering = false; RemoteTerrain.drawing(false); }
    }

    private void encode(Request request, NativeImage image, JsonObject metadata) {
        try (image) {
            if (request.result.isDone()) return;
            metadata.addProperty("imageDataUrl", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg(image)));
            Minecraft.getInstance().execute(() -> {
                if (request.result.isDone()) return;
                try { body(request); request.result.complete(metadata); }
                catch (Exception failure) { request.result.completeExceptionally(failure); }
            });
        } catch (Exception failure) { request.result.completeExceptionally(failure); }
    }

    /** Block textures are noisy: as PNG a large view can pass the 5 MB image limit models accept; as JPEG it stays well under. */
    private static byte[] jpeg(NativeImage image) throws java.io.IOException {
        var rgb = new java.awt.image.BufferedImage(image.getWidth(), image.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            int abgr = image.getPixelRGBA(x, y);
            rgb.setRGB(x, y, (abgr & 0xFF) << 16 | (abgr & 0xFF00) | (abgr >> 16 & 0xFF));
        }
        var writer = javax.imageio.ImageIO.getImageWritersByFormatName("jpeg").next();
        var options = writer.getDefaultWriteParam();
        options.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
        options.setCompressionQuality(0.9F);
        var bytes = new java.io.ByteArrayOutputStream();
        try (var output = javax.imageio.ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(output);
            writer.write(null, new javax.imageio.IIOImage(rgb, null, null), options);
        } finally { writer.dispose(); }
        return bytes.toByteArray();
    }

    private static final class ViewCamera extends Camera {
        ViewCamera(ClientLevel level, Entity body, View view) {
            // Away from the eyes the body is part of the picture.
            setup(level, body, view.from() != null, false, 1);
            var from = view.from() != null ? view.from() : body.getEyePosition();
            setPosition(from);
            if (view.at() == null) { setRotation(body.getViewYRot(1), body.getViewXRot(1), 0); return; }
            var d = view.at().subtract(from).normalize();
            double horizontal = Math.sqrt(d.x * d.x + d.z * d.z);
            // Straight down or up has no heading of its own; face north so north is at the top.
            float yaw = horizontal < 1e-6 ? 180 : (float) Math.toDegrees(Math.atan2(-d.x, d.z));
            setRotation(yaw, (float) Math.toDegrees(Math.atan2(-d.y, horizontal)), 0);
        }
    }

    /** Snapshot mutable render state before calling vanilla or third-party render hooks. */
    private static final class RenderState implements AutoCloseable {
        final Minecraft client;
        final List<Runnable> restore = new ArrayList<>();
        TextureTarget target;

        RenderState(Minecraft client) {
            this.client = client;
            var renderer = client.levelRenderer;
            RenderTarget main = client.getMainRenderTarget();
            var profiler = client.profiler;
            var hit = client.hitResult;
            var crosshair = client.crosshairPickEntity;
            boolean panoramic = client.gameRenderer.isPanoramicMode();
            double viewScale = Entity.getViewScale();
            var clouds = client.options.cloudStatus().get();
            float distance = client.gameRenderer.renderDistance;
            var mainCamera = client.gameRenderer.getMainCamera();
            restore.add(() -> {
                client.mainRenderTarget = main;
                client.profiler = profiler;
                client.hitResult = hit;
                client.crosshairPickEntity = crosshair;
                client.gameRenderer.setPanoramicMode(panoramic);
                client.gameRenderer.renderDistance = distance;
                client.gameRenderer.mainCamera = mainCamera;
                Entity.setViewScale(viewScale);
                client.options.cloudStatus().set(clouds);
            });
            var visible = new ArrayList<>(renderer.visibleSections);
            var frustum = renderer.capturedFrustum;
            var frustumPosition = new Vector3d(renderer.frustumPos);
            boolean captureFrustum = renderer.captureFrustum;
            var sectionCamera = renderer.sectionRenderDispatcher.getCameraPosition();
            double px = renderer.prevCamX, py = renderer.prevCamY, pz = renderer.prevCamZ;
            double tx = renderer.xTransparentOld, ty = renderer.yTransparentOld, tz = renderer.zTransparentOld;
            var chain = renderer.transparencyChain;
            var items = renderer.itemEntityTarget;
            var translucent = renderer.translucentTarget;
            var weather = renderer.weatherTarget;
            restore.add(() -> {
                renderer.visibleSections.clear();
                renderer.visibleSections.addAll(visible);
                renderer.capturedFrustum = frustum;
                renderer.captureFrustum = captureFrustum;
                renderer.frustumPos.set(frustumPosition);
                renderer.sectionRenderDispatcher.setCamera(sectionCamera);
                renderer.prevCamX = px; renderer.prevCamY = py; renderer.prevCamZ = pz;
                renderer.xTransparentOld = tx; renderer.yTransparentOld = ty; renderer.zTransparentOld = tz;
                renderer.transparencyChain = chain;
                renderer.itemEntityTarget = items;
                renderer.translucentTarget = translucent;
                renderer.weatherTarget = weather;
            });
            var cloudBuffer = renderer.cloudBuffer;
            boolean generateClouds = renderer.generateClouds;
            int cloudX = renderer.prevCloudX, cloudY = renderer.prevCloudY, cloudZ = renderer.prevCloudZ;
            var cloudColor = renderer.prevCloudColor;
            var cloudsType = renderer.prevCloudsType;
            int renderedEntities = renderer.renderedEntities, culledEntities = renderer.culledEntities;
            boolean outlineRequested = renderer.outlineEffectRequested;
            restore.add(() -> {
                var temporaryCloudBuffer = renderer.cloudBuffer;
                renderer.cloudBuffer = cloudBuffer;
                renderer.generateClouds = generateClouds;
                renderer.prevCloudX = cloudX; renderer.prevCloudY = cloudY; renderer.prevCloudZ = cloudZ;
                renderer.prevCloudColor = cloudColor; renderer.prevCloudsType = cloudsType;
                renderer.renderedEntities = renderedEntities; renderer.culledEntities = culledEntities;
                renderer.outlineEffectRequested = outlineRequested;
                if (temporaryCloudBuffer != null && temporaryCloudBuffer != cloudBuffer) temporaryCloudBuffer.close();
            });
            var entities = client.getEntityRenderDispatcher();
            var entityCamera = entities.camera;
            var entityCrosshair = entities.crosshairPickEntity;
            var orientation = entities.cameraOrientation();
            var blocks = client.getBlockEntityRenderDispatcher();
            var blockCamera = blocks.camera;
            var blockHit = blocks.cameraHitResult;
            restore.add(() -> {
                entities.camera = entityCamera;
                entities.crosshairPickEntity = entityCrosshair;
                entities.overrideCameraOrientation(orientation);
                blocks.camera = blockCamera;
                blocks.cameraHitResult = blockHit;
            });
            float red = FogRenderer.fogRed, green = FogRenderer.fogGreen, blue = FogRenderer.fogBlue;
            int targetFog = FogRenderer.targetBiomeFog, previousFog = FogRenderer.previousBiomeFog;
            long biomeTime = FogRenderer.biomeChangedTime;
            restore.add(() -> {
                FogRenderer.fogRed = red; FogRenderer.fogGreen = green; FogRenderer.fogBlue = blue;
                FogRenderer.targetBiomeFog = targetFog; FogRenderer.previousBiomeFog = previousFog;
                FogRenderer.biomeChangedTime = biomeTime;
            });
            var gl = new GlStateBackup();
            RenderSystem.backupGlState(gl);
            var projection = new Matrix4f(RenderSystem.getProjectionMatrix());
            var sorting = RenderSystem.getVertexSorting();
            var matrixStack = RenderSystem.getModelViewStack();
            var texture = new Matrix4f(RenderSystem.getTextureMatrix());
            var shader = RenderSystem.getShader();
            var color = RenderSystem.getShaderColor().clone();
            var fogColor = RenderSystem.getShaderFogColor().clone();
            float fogStart = RenderSystem.getShaderFogStart(), fogEnd = RenderSystem.getShaderFogEnd();
            var fogShape = RenderSystem.getShaderFogShape();
            float gameTime = RenderSystem.getShaderGameTime(), lineWidth = RenderSystem.getShaderLineWidth();
            var lights = RenderSystem.shaderLightDirections.clone();
            int[] textures = new int[12];
            for (int i = 0; i < textures.length; i++) textures[i] = RenderSystem.getShaderTexture(i);
            int[] viewport = new int[4];
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            float[] clearColor = new float[4];
            GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, clearColor);
            int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            int[] boundTextures = new int[12];
            for (int i = 0; i < boundTextures.length; i++) {
                RenderSystem.activeTexture(GL13.GL_TEXTURE0 + i);
                boundTextures[i] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            }
            RenderSystem.activeTexture(activeTexture);
            int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            int vertexArray = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            int arrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            int readFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            int drawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            restore.add(() -> {
                RenderSystem.restoreGlState(gl);
                RenderSystem.setProjectionMatrix(projection, sorting);
                RenderSystem.modelViewStack = matrixStack;
                RenderSystem.applyModelViewMatrix();
                RenderSystem.setTextureMatrix(texture);
                RenderSystem.setShader(() -> shader);
                RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
                RenderSystem.setShaderFogColor(fogColor[0], fogColor[1], fogColor[2], fogColor[3]);
                RenderSystem.setShaderFogStart(fogStart); RenderSystem.setShaderFogEnd(fogEnd);
                RenderSystem.setShaderFogShape(fogShape);
                RenderSystem.shaderGameTime = gameTime;
                RenderSystem.lineWidth(lineWidth);
                RenderSystem.shaderLightDirections[0] = lights[0]; RenderSystem.shaderLightDirections[1] = lights[1];
                for (int i = 0; i < textures.length; i++) RenderSystem.setShaderTexture(i, textures[i]);
                for (int i = 0; i < boundTextures.length; i++) {
                    RenderSystem.activeTexture(GL13.GL_TEXTURE0 + i);
                    RenderSystem.bindTexture(boundTextures[i]);
                }
                RenderSystem.activeTexture(activeTexture);
                GlStateManager._glUseProgram(program);
                GlStateManager._glBindVertexArray(vertexArray);
                GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, arrayBuffer);
                RenderSystem.clearColor(clearColor[0], clearColor[1], clearColor[2], clearColor[3]);
                GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
                GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
                RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            });
        }

        @Override public void close() {
            // A failed entity renderer may leave a batch or matrix push unfinished.
            try { client.renderBuffers().bufferSource().endBatch(); } catch (RuntimeException ignored) {}
            try { client.renderBuffers().crumblingBufferSource().endBatch(); } catch (RuntimeException ignored) {}
            try { client.renderBuffers().outlineBufferSource().endOutlineBatch(); } catch (RuntimeException ignored) {}
            RuntimeException failure = null;
            try { if (target != null) target.destroyBuffers(); } catch (RuntimeException e) { failure = e; }
            for (Runnable step : restore) {
                try { step.run(); }
                catch (RuntimeException e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
            }
            if (failure != null) throw failure;
        }
    }
}
