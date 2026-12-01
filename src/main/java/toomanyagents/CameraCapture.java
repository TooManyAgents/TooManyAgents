package toomanyagents;

import com.google.gson.JsonObject;
import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.util.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.entity.SignBlockEntity;
//? if >=26.3
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.locating.IModFile;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import toomanyagents.bluemap.map.TextureGallery;
import toomanyagents.bluemap.map.hires.ArrayTileModel;
import toomanyagents.bluemap.map.hires.RenderSettings;
import toomanyagents.bluemap.map.hires.TileModelView;
import toomanyagents.bluemap.map.hires.block.BlockRendererType;
import toomanyagents.bluemap.map.hires.block.BlockStateModelRenderer;
import toomanyagents.bluemap.resources.pack.PackVersion;
import toomanyagents.bluemap.resources.pack.datapack.DataPack;
import toomanyagents.bluemap.resources.pack.resourcepack.ResourcePack;
import toomanyagents.bluemap.resources.pack.resourcepack.blockstate.VariantSet;
import toomanyagents.bluemap.util.Direction;
import toomanyagents.bluemap.world.BlockState;
import toomanyagents.bluemap.world.block.Block;
import toomanyagents.bluemap.world.block.BlockNeighborhood;

/**
 * Camera images, independent of the game's renderer and whatever mods change it: the server copies the blocks in view,
 * BlueMap meshes the ones some ray reaches, and the picture is drawn on the CPU, fully lit. Things are their hitboxes, labeled.
 */
final class CameraCapture {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final int MAX_WAITING = 16;
    // One image at a time: each spreads over every core, and copies the world only when its turn comes.
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "Too Many Agents camera");
        thread.setDaemon(true);
        return thread;
    });
    // Images waiting, by the player whose agent asked. Each player may hold their share of MAX_WAITING.
    private static final java.util.Map<String, Integer> WAITING = new java.util.HashMap<>();
    private static boolean warmed;
    private record Resources(ResourcePack pack, DataPack data, RenderSettings settings, Raster.Texture[] atlas, ThreadLocal<BlockStateModelRenderer> blocks,
                             Function<BlockState, Sight.Cube> cubes) {}
    /** Something named in the picture: an entity, drawn as a box of its color, or a sign, which is drawn as itself. */
    private record Thing(AABB box, String label, int color) {
        static final int UNBOXED = -1;
    }
    /** What one image shows, copied on the server thread. */
    private record Scene(WorldCopy world, List<Thing> things, Vec3 eye, Vector3f look, Vector3f up, Matrix4f matrix, boolean sky) {}

    /** A camera. Without from and at it is the body's eyes and gaze; ortho is blocks across, 0 for perspective. */
    public record View(Vec3 from, Vec3 at, float fov, double ortho, boolean cut, int width, int height, Plan plan, boolean entities) {
        public static final View EYES = new View(null, null, 70, 0, false, 960, 540, null, true);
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
            return new View(from, at, (float) number(args, "fov", 70), ortho, flag(args, "cut", false), width, height, plan, flag(args, "entities", true));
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

        private static boolean flag(JsonObject args, String key, boolean fallback) {
            if (!args.has(key) || args.get(key).isJsonNull()) return fallback;
            if (!args.get(key).isJsonPrimitive() || !args.getAsJsonPrimitive(key).isBoolean()) throw new IllegalArgumentException(key + " must be true or false");
            return args.get(key).getAsBoolean();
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

    private static CompletableFuture<Resources> resources;

    private static synchronized CompletableFuture<Resources> resources() {
        if (resources == null || resources.isCompletedExceptionally()) resources = CompletableFuture.supplyAsync(CameraCapture::load, Util.backgroundExecutor());
        return resources;
    }

    /**
     * Loads the resources and draws pictures of the spawn nobody sees, from above, at eye height and square on, so an
     * agent's first picture comes from compiled code instead of a cold start that is many times slower.
     */
    static void prepare(ServerLevel level) {
        resources();
        // The code stays compiled across worlds, so only the first world of a launch warms it up.
        if (warmed) return;
        warmed = true;
        var spawn = Vec3.atCenterOf(level./*? if >=1.21.9 {*/getRespawnData().pos()/*?} else {*//*getSharedSpawnPos()*//*?}*/);
        var views = List.of(new View(spawn.add(-24, 16, -24), spawn, 70, 0, false, 960, 540, null, true),
            new View(spawn.add(0, 1.2, 0), spawn.add(10, 0.5, 4), 70, 0, false, 960, 540, null, true),
            new View(spawn.add(30, 30, 30), spawn, 70, 40, false, 960, 540, null, true));
        try {
            //? if >=1.21.9 {
            // Spawn chunks aren't kept loaded, so load what the views look at.
            for (var view : views) level.getChunk(BlockPos.containing(view.at()));
            //?}
            for (var view : views) {
                var scene = copy(level, null, view, null);
                WORKER.execute(() -> {
                    try { draw(resources().join(), scene, view); }
                    catch (Exception failure) { LOG.warn("Camera warm-up failed", failure); }
                });
            }
        } catch (RuntimeException failure) { LOG.warn("Camera warm-up failed", failure); }
    }

    /** One body's camera image, copied now on the server thread and drawn in request order. sight is what the body knows of the ground, or null when it sees all. */
    static CompletableFuture<JsonObject> capture(ServerLevel level, UUID body, View view, GroundSight sight) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Camera images are copied on the server thread");
        if (ClientAssets.off()) return CompletableFuture.failedFuture(new IllegalStateException(ClientAssets.OFF));
        var entity = level.getEntity(body);
        if (entity == null || entity.isRemoved() || !entity.isAlive()) return CompletableFuture.failedFuture(new IllegalStateException("Your character is not loaded."));
        String owner = String.valueOf(AgentHands.owner(entity));
        if (!waiting(owner, 1)) return CompletableFuture.failedFuture(new IllegalStateException("Too many camera images are waiting; await some before asking for more."));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        Scene scene;
        try { scene = copy(level, entity, view, sight); }
        catch (RuntimeException failure) { waiting(owner, -1); return CompletableFuture.failedFuture(failure); }
        return CompletableFuture.supplyAsync(() -> {
            var resources = await(resources(), deadline);
            try { return draw(resources, scene, view); }
            catch (Exception | LinkageError failure) {
                LOG.warn("Camera image failed", failure);
                throw new IllegalStateException("Camera image failed: " + failure, failure);
            }
        }, WORKER).orTimeout(31, TimeUnit.SECONDS).whenComplete((image, failure) -> waiting(owner, -1));
    }

    /** Counts an image in (1) or out (-1). An image is refused when all are taken, or its player already has their share. */
    private static synchronized boolean waiting(String owner, int change) {
        if (change > 0) {
            int total = WAITING.values().stream().mapToInt(Integer::intValue).sum();
            int players = WAITING.size() + (WAITING.containsKey(owner) ? 0 : 1);
            if (total >= MAX_WAITING || WAITING.getOrDefault(owner, 0) >= Math.max(1, MAX_WAITING / players)) return false;
        }
        WAITING.merge(owner, change, Integer::sum);
        WAITING.remove(owner, 0);
        return true;
    }

    private static <T> T await(CompletableFuture<T> step, long deadline) {
        try { return step.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (TimeoutException late) { throw new IllegalStateException("Camera image expired while loading its resources."); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("Camera image was interrupted."); }
        catch (ExecutionException failed) {
            throw failed.getCause() instanceof RuntimeException cause ? cause : new IllegalStateException(failed.getCause());
        }
    }

    /** The camera and everything loaded in its view, out to the server's view distance from what it looks at. */
    private static Scene copy(ServerLevel level, Entity body, View view, GroundSight sight) {
        var eye = view.from() != null ? view.from() : body.getEyePosition();
        float yaw, pitch;
        if (view.at() == null) { yaw = body.getYHeadRot(); pitch = body.getXRot(); }
        else {
            var d = view.at().subtract(eye).normalize();
            double horizontal = Math.sqrt(d.x * d.x + d.z * d.z);
            // Straight down or up has no heading of its own; face north so north is at the top.
            yaw = horizontal < 1e-6 ? 180 : (float) Math.toDegrees(Math.atan2(-d.x, d.z));
            pitch = (float) Math.toDegrees(Math.atan2(-d.y, horizontal));
        }
        var look = direction(yaw, pitch);
        var up = direction(yaw, pitch - 90);
        float near = 0.05F;
        if (view.cut()) near = (float) Math.max(near, cutPoint(view.at(), look).subtract(eye).dot(new Vec3(look)));
        var camera = new Matrix4f().setLookAt(0, 0, 0, look.x, look.y, look.z, up.x, up.y, up.z);
        WorldCopy world;
        var things = new ArrayList<Thing>();
        double far;
        if (view.plan() != null) {
            world = WorldCopy.of(level, view.plan(), body.blockPosition());
            far = view.plan().size().scale(0.5).distanceTo(eye) + view.plan().size().length() / 2 + 2;
        } else {
            // Around what it looks at, out to the view distance.
            var center = BlockPos.containing(view.at() != null ? view.at() : eye);
            int radius = level.getServer().getPlayerList().getViewDistance(), cx = center.getX() >> 4, cz = center.getZ() >> 4;
            if (level.getChunkSource().getChunkNow(cx, cz) == null) throw new IllegalStateException("view_unloaded: the world isn't loaded where the camera looks - look nearer to where you are");
            var range = new AABB((cx - radius) * 16, level.getMinY(), (cz - radius) * 16, (cx + radius + 1) * 16, level.getMinY() + level.getHeight(), (cz + radius + 1) * 16);
            var corner = new Vec3(Math.max(Math.abs(range.minX - eye.x), Math.abs(range.maxX - eye.x)),
                Math.max(Math.abs(range.minY - eye.y), Math.abs(range.maxY - eye.y)), Math.max(Math.abs(range.minZ - eye.z), Math.abs(range.maxZ - eye.z)));
            var frustum = new FrustumIntersection(projection(view, near, (float) corner.length() + 1).mul(camera));
            world = WorldCopy.of(level, cx - radius, cz - radius, cx + radius, cz + radius, frustum, eye, sight);
            far = world.reach(eye) + 1;
            UUID viewer = body == null ? null : AgentHands.owner(body);
            // Without entities, the body still marks itself; nor are there creatures where it takes the ground for rock.
            for (var entity : level.getEntities((Entity) null, range, e -> (view.entities() || e == body) && !e.isInvisible() && !e.isSpectator())) {
                if (entity == body && view.from() == null) continue;
                var box = entity.getBoundingBox().move(-eye.x, -eye.y, -eye.z);
                if (!frustum.testAab((float) box.minX, (float) box.minY, (float) box.minZ, (float) box.maxX, (float) box.maxY, (float) box.maxZ)) continue;
                if (entity != body && hidden(level, sight, entity.blockPosition())) continue;
                // Seen from elsewhere, the body is in its own picture and should know itself.
                things.add(new Thing(entity.getBoundingBox(), entity == body ? label(entity, viewer) + " (you)" : label(entity, viewer), color(entity)));
                far = Math.max(far, entity.getBoundingBox().getCenter().distanceTo(eye) + entity.getBoundingBox().getSize() + 1);
            }
            signs(level, range, frustum, eye, things, sight);
        }
        var matrix = projection(view, near, (float) Math.max(far, near + 16)).mul(camera);
        return new Scene(world, things, eye, look, up, matrix, view.plan() == null && level.dimensionType().hasSkyLight());
    }

    /** Whether the body takes this cell for rock it hasn't seen into. */
    private static boolean hidden(ServerLevel level, GroundSight sight, BlockPos pos) {
        if (sight == null) return false;
        // Never loads a chunk: one that isn't loaded has no ground in the picture either.
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return true;
        var state = chunk.getBlockState(pos);
        return sight.shown(chunk, pos, state) != state;
    }

    /** Signs say what they say over themselves: their text is too small to read at most distances. */
    private static void signs(ServerLevel level, AABB range, FrustumIntersection frustum, Vec3 eye, List<Thing> things, GroundSight sight) {
        for (int cx = (int) range.minX >> 4; cx < (int) range.maxX >> 4; cx++) for (int cz = (int) range.minZ >> 4; cz < (int) range.maxZ >> 4; cz++) {
            float x = (float) (cx * 16 - eye.x), z = (float) (cz * 16 - eye.z);
            if (!frustum.testAab(x, (float) (range.minY - eye.y), z, x + 16, (float) (range.maxY - eye.y), z + 16)) continue;
            var chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) continue;
            for (var entity : chunk.getBlockEntities().values()) {
                if (!(entity instanceof SignBlockEntity sign) || hidden(level, sight, sign.getBlockPos())) continue;
                var pos = sign.getBlockPos();
                var shape = sign.getBlockState().getShape(level, pos);
                var box = (shape.isEmpty() ? new AABB(0, 0, 0, 1, 1, 1) : shape.bounds()).move(pos);
                var seen = box.move(-eye.x, -eye.y, -eye.z);
                if (!frustum.testAab((float) seen.minX, (float) seen.minY, (float) seen.minZ, (float) seen.maxX, (float) seen.maxY, (float) seen.maxZ)) continue;
                var text = Stream.of(/*? if >=26.3 {*/sign.getText(SignTextSlot.FRONT), sign.getText(SignTextSlot.BACK)/*?} else {*//*sign.getFrontText(), sign.getBackText()*//*?}*/).flatMap(side -> /*? if >=1.21.5 {*/side.getMessages(false).stream()/*?} else {*//*Stream.of(side.getMessages(false))*//*?}*/)
                    .map(line -> line.getString().strip()).filter(line -> !line.isEmpty()).collect(Collectors.joining(" "));
                if (text.isEmpty()) continue;
                things.add(new Thing(box, "\"" + text + "\"", Thing.UNBOXED));
            }
        }
    }

    /** viewer is the player whose agent looks, or null for no one's. */
    private static String label(Entity entity, UUID viewer) {
        String type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath().replace('_', ' ');
        if (entity instanceof net.minecraft.world.entity.LivingEntity living && AgentRules.isAgent(living) || entity instanceof Player) return entity.getName().getString();
        if (entity instanceof ItemEntity item) return item.getItem().getHoverName().getString() + (item.getItem().getCount() > 1 ? " x" + item.getItem().getCount() : "");
        if (entity instanceof ItemFrame frame && !frame.getItem().isEmpty()) return type + " - " + frame.getItem().getHoverName().getString();
        if (entity instanceof toomanyagents.screens.ScreenEntity screen) {
            // Pages aren't drawn, so a screen says which one it shows: only to its owner's agents, as only they may see it.
            var record = screen.record();
            String page = toomanyagents.screens.ScreenServer.page(screen.level().getServer(), screen, viewer);
            String url = page.length() > 60 ? page.substring(0, 57) + "..." : page;
            return type + " " + record.name() + (url.isEmpty() ? "" : " - " + url);
        }
        return entity.hasCustomName() ? entity.getCustomName().getString() + " (" + type + ")" : type;
    }

    private static int color(Entity entity) {
        float hue = (BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).hashCode() & 0xFFFF) / 65536F;
        return Color.HSBtoRGB(hue, 0.55F, 0.85F) & 0xFFFFFF;
    }

    private static JsonObject draw(Resources resources, Scene scene, View view) throws Exception {
        scene.world().hideUnseen();
        var world = scene.world().biomes(resources.data());
        var eye = scene.eye();
        // Mesh only what some pixel's ray reaches, a section at a time on whichever thread picks it up.
        var stopped = Sight.cast(world, resources.cubes(), scene.matrix(), eye, view.width(), view.height(), view.cut());
        int baseX = (int) Math.floor(eye.x), baseY = (int) Math.floor(eye.y), baseZ = (int) Math.floor(eye.z);
        var sections = new ArrayList<int[]>();
        for (int cx = world.minChunkX; cx < world.minChunkX + world.chunksX; cx++) for (int cz = world.minChunkZ; cz < world.minChunkZ + world.chunksZ; cz++) {
            var column = world.column(cx, cz);
            if (column != null) for (int s = 0; s < world.sections; s++) if (column.seen[s] != null) sections.add(new int[] {cx, cz, s});
        }
        var meshes = sections.parallelStream().map(section -> {
            var seenBits = world.column(section[0], section[1]).seen[section[2]];
            var block = new BlockNeighborhood(new Block(world, 0, 0, 0), resources.pack(), resources.settings());
            var renderer = resources.blocks().get();
            var model = new ArrayTileModel(256);
            var tile = new TileModelView(model);
            int x0 = section[0] * 16, y0 = world.minY + section[2] * 16, z0 = section[1] * 16;
            for (int word = 0; word < 64; word++) for (long bits = seenBits.get(word); bits != 0; bits &= bits - 1) {
                int index = word << 6 | Long.numberOfTrailingZeros(bits);
                int x = x0 + (index & 15), y = y0 + (index >> 8), z = z0 + (index >> 4 & 15);
                block.set(x, y, z);
                renderer.render(block, tile.initialize());
                tile.translate(x - baseX, y - baseY, z - baseZ);
            }
            return model;
        }).toList();

        // BlueMap's faces with their tint; everything is fully lit, since darkness hides things from agents.
        float dx = (float) (baseX - eye.x), dy = (float) (baseY - eye.y), dz = (float) (baseZ - eye.z);
        var all = new ArrayList<Raster.Mesh>();
        for (var mesh : meshes) all.add(new Raster.Mesh(mesh.size(), mesh.positions(), mesh.uvs(), mesh.aos(), mesh.colors(), mesh.materials(), dx, dy, dz, Raster.CULL | Raster.SHADE));
        if (view.cut()) all.add(cut(world, cutPoint(view.at(), scene.look()), new Vec3(scene.look()), eye, view.ortho() > 0));
        var boxes = new Raster.Quads();
        for (var thing : scene.things()) if (thing.color() != Thing.UNBOXED) box(boxes, thing, eye);
        all.add(boxes.mesh(Raster.CULL | Raster.SHADE));

        int width = view.width(), height = view.height();
        var background = new int[height];
        for (int y = 0; y < height; y++) {
            float t = (float) y / height;
            background[y] = view.plan() != null ? 0xD1D9E0 : scene.sky() ? rgb(0.53F + 0.29F * t, 0.68F + 0.2F * t, 0.92F + 0.05F * t) : 0x24242A;
        }
        var frame = Raster.draw(all, scene.matrix(), width, height, resources.atlas(), background);
        mend(frame, stopped);

        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] rgb = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();
        System.arraycopy(frame.rgb(), 0, rgb, 0, rgb.length);
        labels(image, frame, scene.matrix(), scene.things(), eye);

        var numbers = new JsonObject();
        numbers.add("position", rounded(eye));
        numbers.add("direction", rounded(new Vec3(scene.look())));
        numbers.add("up", rounded(new Vec3(scene.up())));
        if (view.ortho() > 0) numbers.addProperty("ortho", view.ortho());
        else numbers.addProperty("fov", view.fov());
        numbers.addProperty("width", width);
        numbers.addProperty("height", height);
        var metadata = new JsonObject();
        metadata.addProperty("capturedAtMs", System.currentTimeMillis());
        metadata.add("camera", numbers);
        metadata.addProperty("imageDataUrl", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(Jpeg.encode(rgb, width, height, 90)));
        return metadata;
    }

    /** A straight cut through a block position (a whole coordinate) runs through the middle of that block, not along its face. */
    static Vec3 cutPoint(Vec3 at, org.joml.Vector3f look) {
        double x = at.x, y = at.y, z = at.z;
        if (Math.abs(look.x()) > 0.9999 && x == Math.floor(x)) x += 0.5;
        if (Math.abs(look.y()) > 0.9999 && y == Math.floor(y)) y += 0.5;
        if (Math.abs(look.z()) > 0.9999 && z == Math.floor(z)) z += 0.5;
        return new Vec3(x, y, z);
    }

    static Matrix4f projection(View view, float near, float far) {
        float aspect = (float) view.width() / view.height();
        if (view.ortho() == 0) return new Matrix4f().perspective((float) Math.toRadians(view.fov()), aspect, near, far);
        float x = (float) view.ortho() / 2, y = x / aspect;
        return new Matrix4f().setOrtho(-x, x, -y, y, near, far);
    }

    /**
     * A ray and the rasterizer can round a pixel's center to opposite sides of an edge: the ray stops at one block's face
     * while the drawn faces just miss the center, most often far off, where the neighbor across the edge went unmeshed.
     * Such a pixel would show the background, so it takes the color of a neighbor that was drawn.
     */
    private static void mend(Raster.Frame frame, boolean[] stopped) {
        int width = frame.width(), height = frame.height();
        int[] rgb = frame.rgb();
        float[] depth = frame.depth();
        for (int i = 0; i < stopped.length; i++) {
            if (!stopped[i] || depth[i] != Float.POSITIVE_INFINITY) continue;
            int x = i % width, y = i / width;
            for (int from : new int[] {x > 0 ? i - 1 : -1, y > 0 ? i - width : -1, x + 1 < width ? i + 1 : -1, y + 1 < height ? i + width : -1}) {
                if (from < 0 || depth[from] == Float.POSITIVE_INFINITY) continue;
                rgb[i] = rgb[from];
                depth[i] = depth[from];
                break;
            }
        }
    }

    private static JsonObject rounded(Vec3 v) {
        return Observations.position(new Vec3(Math.round(v.x * 1e4) / 1e4, Math.round(v.y * 1e4) / 1e4, Math.round(v.z * 1e4) / 1e4));
    }

    /** Fills each seen solid block the cut passes through with its map color, by drawing the inner faces the cut exposes. */
    private static Raster.Mesh cut(WorldCopy world, Vec3 point, Vec3 normal, Vec3 eye, boolean ortho) {
        var quads = new Raster.Quads();
        double offset = normal.dot(point), half = (Math.abs(normal.x) + Math.abs(normal.y) + Math.abs(normal.z)) / 2;
        for (int cx = world.minChunkX; cx < world.minChunkX + world.chunksX; cx++) for (int cz = world.minChunkZ; cz < world.minChunkZ + world.chunksZ; cz++) {
            var column = world.column(cx, cz);
            if (column != null) for (int section = 0; section < world.sections; section++) {
                var seen = column.seen[section];
                int x0 = cx * 16, y0 = world.minY + section * 16, z0 = cz * 16;
                if (seen == null || Math.abs(normal.x * (x0 + 8) + normal.y * (y0 + 8) + normal.z * (z0 + 8) - offset) > half * 16) continue;
                for (int word = 0; word < 64; word++) for (long bits = seen.get(word); bits != 0; bits &= bits - 1) {
                    int index = word << 6 | Long.numberOfTrailingZeros(bits);
                    int x = x0 + (index & 15), y = y0 + (index >> 8), z = z0 + (index >> 4 & 15);
                    // Strictly inside, so a cut along a block face leaves that face as it is.
                    if (Math.abs(normal.x * (x + .5) + normal.y * (y + .5) + normal.z * (z + .5) - offset) >= half - 1e-4) continue;
                    var state = column.states[section].get(x & 15, y & 15, z & 15);
                    if (!WorldCopy.opaque(state)) continue;
                    int color = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
                    if (color == 0) color = 0x707070;
                    float r = (color >> 16 & 255) * 0.75F / 255, g = (color >> 8 & 255) * 0.75F / 255, b = (color & 255) * 0.75F / 255;
                    float bx = (float) (x - eye.x), by = (float) (y - eye.y), bz = (float) (z - eye.z);
                    for (var face : net.minecraft.core.Direction.values()) {
                        var n = face.getUnitVec3i();
                        float fx = bx + .5F + n.getX() * .5F, fy = by + .5F + n.getY() * .5F, fz = bz + .5F + n.getZ() * .5F;
                        // Only faces turned away from the camera: the inside of the block, seen through the cut.
                        double facing = ortho ? n.getX() * normal.x + n.getY() * normal.y + n.getZ() * normal.z : n.getX() * fx + n.getY() * fy + n.getZ() * fz;
                        if (facing <= 0) continue;
                        var corners = faceCorners(face, bx, by, bz, 1, 1, 1);
                        quads.add(r, g, b, corners[0], corners[1], corners[2], corners[3]);
                    }
                }
            }
        }
        return quads.mesh(0);
    }

    private static void box(Raster.Quads quads, Thing thing, Vec3 eye) {
        var box = thing.box();
        float x = (float) (box.minX - eye.x), y = (float) (box.minY - eye.y), z = (float) (box.minZ - eye.z);
        float r = (thing.color() >> 16 & 255) / 255F, g = (thing.color() >> 8 & 255) / 255F, b = (thing.color() & 255) / 255F;
        for (var face : net.minecraft.core.Direction.values()) {
            var corners = faceCorners(face, x, y, z, (float) box.getXsize(), (float) box.getYsize(), (float) box.getZsize());
            quads.add(r, g, b, corners[0], corners[1], corners[2], corners[3]);
        }
    }

    /** The corners of one face of a box, counterclockwise seen from outside. */
    private static float[][] faceCorners(net.minecraft.core.Direction face, float x, float y, float z, float w, float h, float d) {
        float x1 = x + w, y1 = y + h, z1 = z + d;
        return switch (face) {
            case UP -> new float[][] {{x, y1, z}, {x, y1, z1}, {x1, y1, z1}, {x1, y1, z}};
            case DOWN -> new float[][] {{x, y, z}, {x1, y, z}, {x1, y, z1}, {x, y, z1}};
            case NORTH -> new float[][] {{x, y, z}, {x, y1, z}, {x1, y1, z}, {x1, y, z}};
            case SOUTH -> new float[][] {{x, y, z1}, {x1, y, z1}, {x1, y1, z1}, {x, y1, z1}};
            case WEST -> new float[][] {{x, y, z}, {x, y, z1}, {x, y1, z1}, {x, y1, z}};
            case EAST -> new float[][] {{x1, y, z}, {x1, y1, z}, {x1, y1, z1}, {x1, y, z1}};
        };
    }

    /** Names things over their heads, where their tops are in sight, kept inside the picture. Nearer names win where they would overlap. */
    private static void labels(BufferedImage image, Raster.Frame frame, Matrix4f matrix, List<Thing> things, Vec3 eye) {
        var canvas = image.createGraphics();
        canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        canvas.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
        var metrics = canvas.getFontMetrics();
        var outline = new Color(0, 0, 0, 200);
        int width = frame.width(), height = frame.height();
        var placed = new ArrayList<java.awt.Rectangle>();
        var nearest = new ArrayList<>(things);
        nearest.sort(java.util.Comparator.comparingDouble(thing -> thing.box().getCenter().distanceToSqr(eye)));
        for (var thing : nearest) {
            var box = thing.box();
            var point = new Vector4f((float) ((box.minX + box.maxX) / 2 - eye.x), (float) (box.maxY - eye.y), (float) ((box.minZ + box.maxZ) / 2 - eye.z), 1);
            matrix.transform(point);
            if (point.w <= 0 || point.z < -point.w) continue;
            float sx = (point.x / point.w * 0.5F + 0.5F) * width, sy = (0.5F - point.y / point.w * 0.5F) * height, sz = point.z / point.w;
            int px = (int) sx, py = Math.min(height - 1, (int) sy + 1);
            if (px < 0 || px >= width || py < 0) continue;
            // Hidden if something nearer than its box covers the top of it.
            float front = sz;
            for (int corner = 0; corner < 8; corner++) {
                var c = new Vector4f((float) ((corner & 1) == 0 ? box.minX - eye.x : box.maxX - eye.x),
                    (float) ((corner & 2) == 0 ? box.minY - eye.y : box.maxY - eye.y), (float) ((corner & 4) == 0 ? box.minZ - eye.z : box.maxZ - eye.z), 1);
                matrix.transform(c);
                if (c.w > 0) front = Math.min(front, c.z / c.w);
            }
            if (frame.depth()[py * width + px] < front - 1e-5F) continue;
            int advance = metrics.stringWidth(thing.label());
            int x = Math.clamp(Math.round(sx - advance / 2F), 3, Math.max(3, width - advance - 3));
            int y = Math.clamp(Math.round(sy - 4), metrics.getAscent() + 3, height - metrics.getDescent() - 3);
            var bounds = new java.awt.Rectangle(x - 2, y - metrics.getAscent() - 1, advance + 4, metrics.getAscent() + metrics.getDescent() + 2);
            if (placed.stream().anyMatch(bounds::intersects)) continue;
            placed.add(bounds);
            canvas.setColor(outline);
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) if (dx != 0 || dy != 0) canvas.drawString(thing.label(), x + dx, y + dy);
            canvas.setColor(Color.WHITE);
            canvas.drawString(thing.label(), x, y);
        }
        canvas.dispose();
    }

    private static Vector3f direction(float yaw, float pitch) {
        double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
        return new Vector3f((float) (-Math.sin(y) * Math.cos(p)), (float) -Math.sin(p), (float) (Math.cos(y) * Math.cos(p)));
    }

    private static int rgb(float r, float g, float b) { return Math.round(r * 255) << 16 | Math.round(g * 255) << 8 | Math.round(b * 255); }

    /** A texture's pixels as stored. Java takes grayscale PNGs for linear light and would brighten them. */
    private static int[] pixels(BufferedImage image) {
        int w = image.getWidth(), h = image.getHeight();
        if (image.getColorModel().getColorSpace().getType() != java.awt.color.ColorSpace.TYPE_GRAY) return image.getRGB(0, 0, w, h, null, 0, w);
        var raster = image.getRaster();
        boolean alpha = raster.getNumBands() > 1;
        var argb = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int gray = raster.getSample(x, y, 0) * 255 / ((1 << image.getColorModel().getComponentSize(0)) - 1);
            int a = alpha ? raster.getSample(x, y, 1) * 255 / ((1 << image.getColorModel().getComponentSize(1)) - 1) : 255;
            argb[y * w + x] = a << 24 | gray << 16 | gray << 8 | gray;
        }
        return argb;
    }

    /**
     * A block BlueMap draws as one unrotated full cube with the default texture layout and solid or cutout textures, so a
     * ray can tell from the texel where it comes in whether it goes on; null for anything else.
     */
    private static Sight.Cube cube(ResourcePack pack, TextureGallery gallery, Raster.Texture[] atlas, BlockState state) {
        var resource = pack.getBlockState(state);
        if (resource == null || resource.getMultipart() != null || resource.getVariants() == null || pack.getBlockProperties(state).isRandomOffset()) return null;
        // The variant set BlueMap picks for this state; one with a weighted choice would depend on the position.
        VariantSet chosen = resource.getVariants().getDefaultVariant();
        for (var set : resource.getVariants().getVariants()) if (set.getCondition().matches(state)) { chosen = set; break; }
        if (chosen == null && resource.getVariants().getVariants().length > 0) chosen = resource.getVariants().getVariants()[0];
        if (chosen == null || chosen.getVariants().length != 1) return null;
        var variant = chosen.getVariants()[0];
        if (variant.isTransformed() || variant.getRenderer() != BlockRendererType.DEFAULT) return null;
        var model = variant.getModel().getResource(pack.getModels()::get);
        if (model == null || model.getElements() == null || model.getElements().length != 1) return null;
        var element = model.getElements()[0];
        var from = element.getFrom();
        var to = element.getTo();
        var rotation = element.getRotation();
        if (from.getX() != 0 || from.getY() != 0 || from.getZ() != 0 || to.getX() != 16 || to.getY() != 16 || to.getZ() != 16
            || rotation.getX() != 0 || rotation.getY() != 0 || rotation.getZ() != 0) return null;
        var faces = new Raster.Texture[6];
        var order = new Direction[] {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
        for (int i = 0; i < 6; i++) {
            var face = element.getFaces().get(order[i]);
            if (face == null || face.getRotation() != 0) return null;
            var uv = face.getUv();
            if (uv.getX() != 0 || uv.getY() != 0 || uv.getZ() != 16 || uv.getW() != 16) return null;
            var path = face.getTexture().getTexturePath(model.getTextures()::get);
            int id = path == null ? -1 : gallery.get(path);
            if (id < 0 || id >= atlas.length || atlas[id].translucent()) return null;
            faces[i] = atlas[id];
        }
        return new Sight.Cube(faces);
    }

    /** Where a mod file's resources are: its folders as they are, its jars opened and added to opened for the caller to close. */
    private static List<Path> roots(IModFile file, List<java.nio.file.FileSystem> opened) throws java.io.IOException {
        //? if >=26.1 {
        var roots = new ArrayList<Path>();
        for (var root : file.getContents().getContentRoots()) {
            if (Files.isDirectory(root)) roots.add(root);
            else {
                opened.add(java.nio.file.FileSystems.newFileSystem(root));
                roots.add(opened.getLast().getPath("/"));
            }
        }
        return roots;
        //?} else
        //return List.of(file.getSecureJar().getRootPath());
    }

    /** The game's own pack format for type. */
    private static PackVersion pack(PackType type) {
        //? if >=1.21.9 {
        var format = SharedConstants.getCurrentVersion().packVersion(type);
        return new PackVersion(format.major(), format.minor());
        //?} else
        //return new PackVersion(SharedConstants.getCurrentVersion().getPackVersion(type), 0);
    }

    /**
     * Loads other mods' resources, the camera's own models, this mod's, then Minecraft's; the first of each wins. A
     * dedicated server's Minecraft has no client assets: they come from the client file (ClientAssets), if allowed.
     */
    private static Resources load() {
        // Every resource is read into memory, so the jars opened for it close after.
        var opened = new ArrayList<java.nio.file.FileSystem>();
        try {
            // Models for blocks the game draws in code: BlueMap's for block entities.
            // They are kept outside assets/ so the game itself never loads them.
            var ownFile = ModList.get().getModFileById("too_many_agents");
            var own = roots(ownFile.getFile(), opened);
            var roots = new ArrayList<Path>();
            var vanilla = new ArrayList<Path>();
            for (var file : ModList.get().getModFiles()) {
                if (file == ownFile) continue;
                (file.getMods().stream().anyMatch(mod -> mod.getModId().equals("minecraft")) ? vanilla : roots).addAll(roots(file.getFile(), opened));
            }
            if (net.neoforged.fml.loading.FMLEnvironment.getDist().isDedicatedServer()) vanilla.add(0, ClientAssets.root());
            else if (vanilla.stream().noneMatch(root -> Files.isDirectory(root.resolve("assets/minecraft/textures/block"))))
                throw new IllegalStateException("camera images need Minecraft's client assets, which this game does not have");
            own.stream().map(root -> root.resolve("too_many_agents/camera")).filter(Files::isDirectory).forEach(roots::add);
            roots.addAll(own);
            roots.addAll(vanilla);
            var pack = new ResourcePack(pack(PackType.CLIENT_RESOURCES));
            pack.loadResources(roots);
            var data = new DataPack(pack(PackType.SERVER_DATA));
            data.loadResources(roots);
            var gallery = new TextureGallery();
            gallery.put(pack.getTextures());
            var textures = new ArrayList<Raster.Texture>();
            for (var entry : pack.getTextures().entrySet()) {
                int id = gallery.get(entry.getKey());
                var texture = entry.getValue();
                if (texture == null) continue;
                var image = texture.getTextureImage();
                int w = image.getWidth(), h = image.getHeight();
                var argb = pixels(image);
                while (textures.size() <= id) textures.add(null);
                // Animated textures are a strip of square frames; the first is enough.
                textures.set(id, new Raster.Texture(argb, w, h > w && h % w == 0 ? w : h, texture.isHalfTransparent()));
            }
            var missing = new Raster.Texture(new int[] {0xFFF800F8, 0xFF000000, 0xFF000000, 0xFFF800F8}, 2, 2, false);
            var atlas = textures.isEmpty() ? new Raster.Texture[] {missing} : textures.stream().map(t -> t == null ? missing : t).toArray(Raster.Texture[]::new);
            RenderSettings settings = new RenderSettings() {
                @Override public int getRemoveCavesBelowY() { return Integer.MIN_VALUE; }
                @Override public int getCaveDetectionOceanFloor() { return Integer.MIN_VALUE; }
                @Override public boolean isCaveDetectionUsesBlockLight() { return false; }
                @Override public float getAmbientLight() { return 1; }
                @Override public boolean isRenderTopOnly() { return false; }
            };
            // Every block state up front, so rays only ever read the table.
            var cubes = new IdentityHashMap<BlockState, Sight.Cube>();
            for (var state : net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY) {
                var converted = WorldCopy.convert(state);
                var cube = cube(pack, gallery, atlas, converted);
                if (cube != null) cubes.put(converted, cube);
            }
            LOG.info("Camera resources loaded: {} textures, {} plain cubes", atlas.length, cubes.size());
            return new Resources(pack, data, settings, atlas, ThreadLocal.withInitial(() -> new BlockStateModelRenderer(pack, gallery, settings)), cubes::get);
        } catch (Exception | LinkageError failure) {
            // Off is the operator's choice, said once as the server starts.
            if (ClientAssets.OFF.equals(failure.getMessage())) throw (IllegalStateException) failure;
            LOG.warn("Camera resources could not load", failure);
            throw new IllegalStateException("Camera resources could not load: " + failure, failure);
        } finally {
            for (var jar : opened) {
                try { jar.close(); }
                catch (java.io.IOException ignored) {}
            }
        }
    }
}
