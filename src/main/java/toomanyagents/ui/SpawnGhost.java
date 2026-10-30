package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import toomanyagents.ProjectColor;
import toomanyagents.SpawnSpot;

/**
 * Where a new agent will stand. Holding the quick key outlines the block a right-click would spawn on; while a draft
 * shows, its body stands as a ghost where it will appear: at its station, where a summoning rod's cast landed, or beside the
 * player where the server will put it.
 */
public final class SpawnGhost {
    private static final Map<String, Entity> GHOSTS = new HashMap<>();
    private static long spotTick = -1;
    private static Entity spotGhost;
    private static BlockPos nearPlayer;

    private SpawnGhost() {}

    public static void register() { NeoForge.EVENT_BUS.addListener(SpawnGhost::render); }

    /** The space on top of the block under the crosshair, as the server picks it for a new body. */
    static BlockPos lookedAt() {
        var client = Minecraft.getInstance();
        if (client.player == null) return null;
        float partial = client.getTimer().getGameTimeDeltaPartialTick(true);
        return client.player.pick(64, partial, false) instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK ? hit.getBlockPos().above() : null;
    }

    private static void render(RenderLevelStageEvent event) {
        var client = Minecraft.getInstance();
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || client.level == null || client.player == null) return;
        var pose = new PoseStack();
        pose.mulPose(event.getModelViewMatrix());
        Vec3 camera = event.getCamera().getPosition();
        var buffers = client.renderBuffers().bufferSource();
        var access = AgentQuickCard.spawnAccess();
        if (client.screen == null && access != null && AgentModels.bbConnected(access)) {
            var spot = lookedAt();
            if (spot == null) return;
            LevelRenderer.renderLineBox(pose, buffers.getBuffer(RenderType.lines()), new AABB(spot).move(-camera.x, -camera.y, -camera.z).deflate(0.02), 1, 1, 1, 0.6F);
            buffers.endBatch(RenderType.lines());
            return;
        }
        var draft = InventoryAgents.shownDraft();
        var ghost = draft == null ? null : ghost(AgentModels.text(draft, "body"));
        var spot = ghost == null ? null : spot(draft, ghost);
        if (spot == null) return;
        Vec3 at = Vec3.atBottomCenterOf(spot);
        // Face the player, as the spawned body will.
        float yaw = (float) Math.toDegrees(Math.atan2(client.player.getZ() - at.z, client.player.getX() - at.x)) - 90;
        ghost.moveTo(at.x, at.y, at.z, yaw, 0);
        if (ghost instanceof LivingEntity living) { living.yBodyRot = living.yBodyRotO = living.yHeadRot = living.yHeadRotO = yaw; }
        int light = LevelRenderer.getLightColor(client.level, spot);
        client.getEntityRenderDispatcher().render(ghost, at.x - camera.x, at.y - camera.y, at.z - camera.z, yaw, 1, pose, buffers, light);
        int rgb = ProjectColor.rgb(ProjectColor.of(project(draft)));
        LevelRenderer.renderLineBox(pose, buffers.getBuffer(RenderType.lines()), ghost.getBoundingBox().move(-camera.x, -camera.y, -camera.z).inflate(0.02),
            (rgb >> 16 & 255) / 255F, (rgb >> 8 & 255) / 255F, (rgb & 255) / 255F, 1);
        buffers.endBatch();
    }

    /** On its station's block, in this dimension, or the spot the server would choose near the cast or the player, found once a tick. */
    private static BlockPos spot(JsonObject draft, Entity ghost) {
        String stationId = AgentModels.text(draft, "stationId");
        if (stationId.isBlank()) {
            var client = Minecraft.getInstance();
            long tick = client.level.getGameTime();
            if (tick != spotTick || ghost != spotGhost) {
                spotTick = tick;
                spotGhost = ghost;
                var target = draft.get("spawnAt") instanceof JsonObject at
                    ? new BlockPos(at.get("x").getAsInt(), at.get("y").getAsInt(), at.get("z").getAsInt()) : lookedAt();
                nearPlayer = ghost instanceof Mob mob && SpawnSpot.find(client.level, client.player, target, mob) ? mob.blockPosition() : null;
            }
            return nearPlayer;
        }
        var access = InventoryAgents.access();
        if (access == null) return null;
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "stations")) {
            var station = item.getAsJsonObject();
            if (!AgentModels.text(station, "id").equals(stationId)) continue;
            if (!AgentModels.text(station, "dimension").equals(Minecraft.getInstance().level.dimension().location().toString())) return null;
            var p = station.getAsJsonArray("pos");
            return new BlockPos(p.get(0).getAsInt(), p.get(1).getAsInt() + 1, p.get(2).getAsInt());
        }
        return null;
    }

    private static JsonObject project(JsonObject draft) {
        var access = InventoryAgents.access();
        String id = AgentModels.text(draft, "projectId");
        if (access != null) for (var item : AgentModels.array(access.projects(), "projects"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(id)) return item.getAsJsonObject();
        return new JsonObject();
    }

    /** One model per body type, never added to the world. */
    private static Entity ghost(String body) {
        var level = Minecraft.getInstance().level;
        var cached = GHOSTS.get(body);
        if (cached != null && cached.level() == level) return cached;
        var id = ResourceLocation.tryParse(body);
        var type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        var entity = type == null ? null : type.create(level);
        if (entity == null) return null;
        GHOSTS.put(body, entity);
        return entity;
    }
}
