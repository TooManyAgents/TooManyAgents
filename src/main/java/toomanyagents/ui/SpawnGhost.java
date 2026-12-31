package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.common.NeoForge;
//? if >=26.3 {
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
//?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
*///?}
import toomanyagents.Nbt;
import toomanyagents.ProjectColor;
import toomanyagents.stations.Stations;
import toomanyagents.SpawnSpot;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * Where a new agent will stand, marked by stars rising in its project's color. Holding the agent key marks the tile a
 * right-click would put the next agent on, as the server would choose it: near the block you look at, or at your station. A new agent placed in
 * the world, by that right-click, a summoning bow's cast or a station, waits there as a ghost for its first message: talk to it,
 * mention it in chat, or right-click it to type in its composer. Punching it, placing another, or walking out of earshot lets it go, with its draft.
 * A ghost with no room to stand where you can see it is never placed, and its composer won't spawn it.
 * The ghost is a body only this client sees, so it has an agent's nametag and glow, and it stays until the real body replaces it.
 * A draft started from the agent sidebar instead has its body drawn beside the player while its composer shows.
 * Either wears the look its agent's body will have: each draft chooses its agent's id, which seeds how the server dresses
 * the body, and the server dresses one ahead for the ghost to wear.
 */
public final class SpawnGhost {
    /** As far as voice carries; a ghost you can't talk to is gone. */
    public static final double EARSHOT = 16;
    // How long a ghost waits for its real body before giving up on it.
    private static final long ARRIVAL_MS = 15_000;
    // The body drawn beside the player: the mob and agent it was made as, the look it wears, and the look asked for the block it stands in.
    private static Entity drawn;
    private static String drawnAs, drawnVariants = "";
    private static CompletableFuture<CompoundTag> drawnLook, asked;
    private static BlockPos askedAt;
    // The looks asked of the server, by mob, agent and biome, for the level they were asked in.
    private static final Map<String, CompletableFuture<CompoundTag>> LOOKS = new HashMap<>();
    private static Level looksIn;
    private static long spotTick = -1;
    private static Entity spotGhost;
    private static Vec3 spotFound;
    // The ghost waiting for its first message: its draft as placed, the dimension it waits in, and its body in this client's level.
    private static JsonObject waiting;
    private static ResourceKey<Level> waitingIn;
    private static Entity standing;
    // Its body dressed as the mob and agent it was made as, which stands once there is room, and when it next looks for room.
    private static Entity body;
    private static String bodyAs;
    private static long roomAt;
    private static long placements;
    private static int ids;
    // Once spawning, the agent it becomes ("" until BB names it), and when to stop waiting for that agent's body.
    private static String becoming;
    private static long arrivalBy;
    // The agent key's next agent, picked ahead so its stars show where it would stand: what it was picked for, and its body (null while BB is asked).
    private static JsonObject nextFor;
    private static Mob next;

    private SpawnGhost() {}

    public static void register() {
        //? if >=26.3 {
        toomanyagents.Contained.listen(SubmitCustomGeometryEvent.class, event -> {
            var camera = event.getLevelRenderState().cameraRenderState;
            render(new SurveyMode.Overlay(event.getPoseStack(), event.getSubmitNodeCollector()), camera.pos, camera);
        });
        //?} else
        //toomanyagents.Contained.listen(RenderLevelStageEvent.class, SpawnGhost::render);
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, SpawnGhost::tick);
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, SpawnGhost::stars);
        toomanyagents.Contained.listen(InputEvent.InteractionKeyMappingTriggered.class, SpawnGhost::click);
    }

    /** Places the one waiting ghost on this spot, replacing any other, once BB says which provider it would get. */
    public static void place(JsonObject settings, BlockPos at) {
        clear();
        var access = InventoryAgents.access();
        if (access == null) return;
        var draft = InventoryAgents.withDefaultProject(settings, access).deepCopy();
        draft.add("spawnAt", spawnAt(at));
        newAgentId(draft);
        var client = Minecraft.getInstance();
        var level = client.level;
        long placement = placements;
        // And the mobs there are, as a station can name one that is gone.
        var choice = provider(access, draft).thenCompose(id -> access.catalog(id, "", AgentModels.text(draft, "machine"))
            .thenApply(catalog -> Map.entry(id, AgentModels.array(catalog, "allMobs"))));
        choice.whenComplete((chosenBy, failure) -> client.execute(() -> {
            if (placement != placements || client.level != level) return;
            String id = chosenBy == null ? "" : chosenBy.getKey();
            if (!id.isBlank()) draft.addProperty("providerId", id);
            // Chosen now, so the ghost already is the agent it will become.
            if (AgentModels.text(draft, "name").isBlank()) {
                var taken = new java.util.HashSet<String>();
                for (var agent : access.worldAgents()) taken.add(AgentModels.text(agent.getAsJsonObject(), "name"));
                draft.addProperty("name", TooManyAgentsClientSettings.get().newName(taken));
            }
            // A station's pinned mob, else one of the player's.
            String mob = AgentModels.text(draft, "mob");
            if (mob.isBlank()) mob = TooManyAgentsClientSettings.get().fallbackMob(id);
            var all = new java.util.ArrayList<String>();
            if (chosenBy != null) for (var item : chosenBy.getValue()) all.add(item.getAsString());
            draft.addProperty("mob", all.isEmpty() || all.contains(mob) ? mob : TooManyAgentsClientSettings.get().fallbackMob(id));
            // A station's own behaviors stand; only loose spawns take the world defaults.
            if (!draft.has("stationId")) TooManyAgentsClientSettings.get().addSpawnDefaults(draft);
            waiting = draft;
            waitingIn = level.dimension();
        }));
    }

    /** The provider BB would choose for a draft, as its composer finds it, so the ghost is the mob the agent will be. */
    private static CompletableFuture<String> provider(AgentUiAccess access, JsonObject draft) {
        String chosen = AgentModels.text(draft, "providerId");
        return !chosen.isBlank() ? CompletableFuture.completedFuture(chosen)
            : access.backendConfig().thenCombine(access.projectExecutionOptions(AgentModels.text(draft, "projectId")), (config, defaults) -> {
                String id = AgentModels.text(defaults, "providerId");
                return id.isBlank() ? AgentModels.text(AgentModels.object(config, "generalSettings"), "defaultProviderId") : id;
            });
    }

    /** The agent key's right-click: places its next agent where its stars are, at your station or near the block you look at. */
    static void placeHeld() {
        var access = InventoryAgents.access();
        var station = StationSpawn.aimed();
        var settings = heldSettings(station, access);
        var spot = station != null ? StationSpawn.pos(station).above() : inReach();
        if (spot == null) return;
        if (next != null && settings.equals(nextFor)) {
            // Its mob has no room here, so it shows no stars and places nothing.
            if (nextSpot(access) == null) return;
            // The mob its stars were for, so it stands where they were.
            if (AgentModels.text(settings, "mob").isBlank()) settings.addProperty("mob", BuiltInRegistries.ENTITY_TYPE.getKey(next.getType()).toString());
        }
        nextFor = null;
        place(settings, spot);
    }

    /** The agent key's next agent: at the station it's aimed at with that station's settings, else with none of its own. */
    private static JsonObject heldSettings(JsonObject station, AgentUiAccess access) {
        return InventoryAgents.withDefaultProject(station != null ? StationSpawn.settings(station) : new JsonObject(), access);
    }

    /** Where the agent key's next agent would stand, picking it first when what it's for changed; null while BB is asked or there's no room. */
    private static Vec3 nextSpot(AgentUiAccess access) {
        var station = StationSpawn.aimed();
        var settings = heldSettings(station, access);
        if (!settings.equals(nextFor)) {
            nextFor = settings;
            next = null;
            var picking = settings;
            var level = Minecraft.getInstance().level;
            provider(access, settings).whenComplete((provider, failure) -> Minecraft.getInstance().execute(() -> {
                if (picking != nextFor || Minecraft.getInstance().level != level) return;
                String mob = AgentModels.text(picking, "mob");
                if (mob.isBlank()) mob = TooManyAgentsClientSettings.get().fallbackMob(provider == null ? "" : provider);
                next = newEntity(mob) instanceof Mob body ? body : null;
            }));
        }
        if (next == null) return null;
        if (station != null) return stand(settings, next, null);
        var target = inReach();
        return target == null ? null : SpawnSpot.find(Minecraft.getInstance().level, Minecraft.getInstance().player, target, next) ? next.position() : null;
    }

    /**
     * Each tick, stars in the project's color mark where a new agent will stand: sparks crackle on the tile the agent
     * key's next agent would stand on while the key is held, and a slow few drift up from the feet of the waiting ghost
     * and of a draft's body drawn beside the player.
     */
    private static void stars(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        var access = InventoryAgents.access();
        if (client.level == null || client.player == null || client.isPaused() || access == null) return;
        var held = AgentKey.spawnAccess();
        if (held == null) {
            nextFor = null;
            next = null;
        } else if (client.gui.screen() == null && AgentModels.bbConnected(held) && !aimed() && !BowCasting.hovering()) {
            var spot = nextSpot(held);
            if (spot != null) {
                int rgb = rgb(nextFor);
                for (int i = 0; i < 2; i++) spark(spot, rgb);
            }
        }
        var ghost = standing();
        if (ghost != null) drift(ghost, ghost.position(), waiting());
        var shown = InventoryAgents.shownDraft();
        if (shown != null && shown != InventoryAgents.placedDraft()) {
            var body = drawn(shown);
            var spot = body == null ? null : spot(shown, body);
            if (spot != null) drift(body, spot, shown);
        }
    }

    /** A spark crackling somewhere in the block above the feet at spot, jolted a little sideways. */
    private static void spark(Vec3 spot, int rgb) {
        var random = Minecraft.getInstance().level.getRandom();
        emit(Stations.SPAWN_SPARK.get(), rgb, spot.x + (random.nextDouble() - 0.5) * 0.8, spot.y + random.nextDouble() * 0.9,
            spot.z + (random.nextDouble() - 0.5) * 0.8, (random.nextDouble() - 0.5) * 0.12, random.nextDouble() * 0.06, (random.nextDouble() - 0.5) * 0.12);
    }

    /** Now and then a star drifts a little way up from around a body standing at spot, more often for a bigger body. */
    private static void drift(Entity body, Vec3 spot, JsonObject draft) {
        var random = Minecraft.getInstance().level.getRandom();
        if (random.nextFloat() >= 0.35F * Math.max(1, body.getBbWidth())) return;
        double half = body.getBbWidth() / 2 + 0.4;
        emit(Stations.SPAWN_STAR.get(), rgb(draft), spot.x + (random.nextDouble() * 2 - 1) * half, spot.y + 0.05,
            spot.z + (random.nextDouble() * 2 - 1) * half, 0, 0.03, 0);
    }

    private static int rgb(JsonObject draft) { return 0xFF000000 | ProjectColor.rgb(color(draft)); }

    private static void emit(ParticleType<ColorParticleOption> type, int rgb, double x, double y, double z, double xa, double ya, double za) {
        Minecraft.getInstance().level.addParticle(ColorParticleOption.create(type, rgb), x, y, z, xa, ya, za);
    }

    /** The waiting ghost's draft, as its composer last left it; null when none waits. */
    public static JsonObject waiting() {
        if (waiting == null) return null;
        var edited = InventoryAgents.placedDraft();
        return edited != null ? edited : waiting;
    }

    /** Lets the waiting ghost go, with its draft, and any placement still asking BB. */
    public static void clear() {
        placements++;
        waiting = null;
        becoming = null;
        remove();
        InventoryAgents.forgetPlaced();
    }

    /** Which ghost waits now; it stays the same for as long as that ghost does. */
    public static long placement() { return placements; }

    /** Takes the waiting ghost to spawn its agent, once; false once it's gone or taken. */
    private static boolean claim(long placement) {
        if (placement != placements || waiting == null || becoming != null) return false;
        becoming = "";
        arrivalBy = System.currentTimeMillis() + ARRIVAL_MS;
        return true;
    }

    /**
     * Spawns this ghost's agent without its composer, to hear what you say to it. It takes your first message only once
     * it's here, so if that fails there is an agent to send it to again, and no ghost to spawn a second. Null once the ghost is gone or spawning.
     */
    public static CompletableFuture<String> wake(long placement) {
        var access = InventoryAgents.access();
        if (access == null || placement != placements || waiting == null || becoming != null) return null;
        var draft = InventoryAgents.placedSpawn();
        var request = (draft != null ? draft : waiting).deepCopy();
        request.remove("initialTask");
        return spawn(placement, () -> access.spawn(request)).thenApplyAsync(id -> {
            became(placement, id);
            return id;
        }, Minecraft.getInstance());
    }

    /** The ghost is gone or already becoming its agent. */
    static final class Taken extends IllegalStateException {
        Taken() { super("This ghost is gone or already becoming its agent."); }
    }

    /** Spawns this ghost's agent. If that fails the ghost waits again, so you can try once more. */
    static CompletableFuture<String> spawn(long placement, Supplier<CompletableFuture<String>> spawn) {
        if (!claim(placement)) return CompletableFuture.failedFuture(new Taken());
        return spawn.get().whenComplete((id, failure) -> {
            if (failure != null) Minecraft.getInstance().execute(() -> { if (placement == placements) becoming = null; });
        });
    }

    /** This ghost became this agent; it goes once the agent's body is here. */
    static void became(long placement, String agentId) {
        if (placement != placements || waiting == null) return;
        InventoryAgents.placedBecame(agentId);
        becoming = agentId;
        arrivalBy = System.currentTimeMillis() + ARRIVAL_MS;
    }

    /** The waiting ghost's body, while you can talk to it; null once it's spawning. */
    public static Entity standing() { return becoming == null ? standing : null; }

    /** The ghost's nametag, as an agent's would show, while its body stands. */
    public static Map.Entry<UUID, AgentNameTags.NameTag> tag() {
        var draft = waiting();
        if (standing == null || draft == null) return null;
        return Map.entry(standing.getUUID(), new AgentNameTags.NameTag(AgentModels.text(draft, "name"),
            AgentModels.text(draft, "providerId"), color(draft), "", "", "", false, 0, "", false));
    }

    /** Whether the crosshair is on the waiting ghost, before any block. */
    static boolean aimed() {
        var ghost = standing();
        if (ghost == null) return false;
        var player = Minecraft.getInstance().player;
        var eye = player.getEyePosition();
        var hit = ghost.getBoundingBox().clip(eye, eye.add(player.getViewVector(1).scale(EARSHOT)));
        if (hit.isEmpty()) return false;
        var block = player.pick(EARSHOT, 1, false);
        return block.getType() != HitResult.Type.BLOCK || hit.get().distanceToSqr(eye) <= block.getLocation().distanceToSqr(eye);
    }

    /** The draft's project color name. */
    public static String color(JsonObject draft) { return ProjectColor.of(project(draft)); }

    /** The space in front of the block face under the crosshair, as the server picks it for a new body. */
    static BlockPos lookedAt() { return lookedAt(64); }

    /** Where the agent key spawns: the space in front of the block face under the crosshair, within the player's reach, unless the ghost already waits there. */
    static BlockPos inReach() {
        var player = Minecraft.getInstance().player;
        var spot = player == null ? null : lookedAt(player.blockInteractionRange());
        var ghost = standing();
        return spot != null && ghost != null && new AABB(spot).intersects(ghost.getBoundingBox()) ? null : spot;
    }

    private static BlockPos lookedAt(double range) {
        var hit = hit(range);
        return hit == null ? null : hit.getBlockPos().relative(hit.getDirection());
    }

    /** The block under the crosshair within range; null for none. */
    static BlockPos picked(double range) {
        var hit = hit(range);
        return hit == null ? null : hit.getBlockPos();
    }

    private static BlockHitResult hit(double range) {
        var client = Minecraft.getInstance();
        if (client.player == null) return null;
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        return client.player.pick(range, partial, false) instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK ? hit : null;
    }

    private static void tick(ClientTickEvent.Post event) {
        if (waiting == null) return;
        var client = Minecraft.getInstance();
        if (client.level == null || client.player == null || !client.level.dimension().equals(waitingIn)) { clear(); return; }
        if (becoming != null) {
            if (arrived() || System.currentTimeMillis() > arrivalBy) clear();
            return;
        }
        if (distance() > EARSHOT) { clear(); return; }
        // Its composer may have changed its mob, and wears the look of the agent its composer would spawn.
        String mob = AgentModels.text(waiting(), "mob"), agentId = AgentModels.text(waiting(), "newAgentId");
        if (body == null || body.level() != client.level || !(mob + " " + agentId).equals(bodyAs)) {
            remove();
            body = create(mob, agentId);
            bodyAs = mob + " " + agentId;
            roomAt = 0;
        }
        // With no room a ghost just placed goes, while one whose composer you opened waits for room, looking again each second.
        if (body != null && standing == null && client.level.getGameTime() >= roomAt) {
            if (stand(body)) standing = body;
            else if (InventoryAgents.placedDraft() == null) { clear(); return; }
            else roomAt = client.level.getGameTime() + 20;
        }
        if (standing != null) face(standing);
    }

    /** Whether this draft's agent has room where its ghost stands, or would stand beside you: its body appears only there. */
    static boolean room(JsonObject draft) {
        // A placed ghost looks for room as it stands, so once dressed and not standing it has none.
        if (draft.has("spawnAt")) return body == null || standing != null;
        // At a station, which may be in another dimension, the server says when its area is full.
        if (!AgentModels.text(draft, "stationId").isBlank()) return true;
        var client = Minecraft.getInstance();
        return !(newEntity(AgentModels.text(draft, "mob")) instanceof Mob mob) || SpawnSpot.find(client.level, client.player, lookedAt(), mob);
    }

    /** Whether the agent it became has its body in this level yet. */
    private static boolean arrived() {
        var access = InventoryAgents.access();
        if (becoming.isBlank() || access == null) return false;
        String uuid = AgentModels.text(AgentModels.object(access.snapshot(becoming), "body"), "entityUuid");
        if (uuid.isBlank()) return false;
        for (var entity : Minecraft.getInstance().level.entitiesForRendering()) if (entity.getUUID().toString().equals(uuid)) return true;
        return false;
    }

    /** A body for this client's level alone, once it can wear its agent's look. */
    private static Entity create(String mob, String agentId) {
        // Dressed where the server dresses it, then stood as dressed, since a mod's look may change its size.
        var look = look(mob, agentId, waitingAt());
        if (!look.isDone()) return null;
        var entity = newEntity(mob);
        if (entity == null) return null;
        wear(entity, look.join());
        // Ids the server never hands out.
        entity.setId(Integer.MIN_VALUE + ids++);
        return entity;
    }

    /** Stands the ghost's body where the server would put it, in this client's level; false when there is no room. */
    private static boolean stand(Entity entity) {
        var target = waitingAt();
        var spot = entity instanceof Mob mob ? stand(waiting, mob, target) : Vec3.atBottomCenterOf(target);
        if (spot == null) return false;
        // The agent spawns where its ghost stands, however you move meanwhile: from the block its feet are in, which holds the same floor.
        for (var draft : new JsonObject[]{waiting, InventoryAgents.placedDraft()}) if (draft != null) draft.add("spawnAt", spawnAt(BlockPos.containing(spot)));
        entity.snapTo(spot.x, spot.y, spot.z, 0, 0);
        face(entity);
        Minecraft.getInstance().level.addEntity(entity);
        return true;
    }

    private static JsonObject spawnAt(BlockPos at) {
        var spot = new JsonObject();
        spot.addProperty("x", at.getX());
        spot.addProperty("y", at.getY());
        spot.addProperty("z", at.getZ());
        return spot;
    }

    private static void remove() {
        if (standing != null && standing.level() == Minecraft.getInstance().level && Minecraft.getInstance().level != null)
            Minecraft.getInstance().level.removeEntity(standing.getId(), Entity.RemovalReason.DISCARDED);
        standing = null;
        body = null;
    }

    private static double distance() {
        return Math.sqrt(Minecraft.getInstance().player.distanceToSqr(Vec3.atBottomCenterOf(waitingAt())));
    }

    /** Where the waiting ghost will spawn. */
    private static BlockPos waitingAt() {
        var at = waiting.getAsJsonObject("spawnAt");
        return new BlockPos(at.get("x").getAsInt(), at.get("y").getAsInt(), at.get("z").getAsInt());
    }

    /** Right-click the waiting ghost to type to it; punch it to let it go. */
    private static void click(InputEvent.InteractionKeyMappingTriggered event) {
        if (Minecraft.getInstance().gui.screen() != null || !aimed()) return;
        if (event.isAttack()) {
            event.setCanceled(true);
            clear();
        } else if (event.isUseItem()) {
            event.setCanceled(true);
            InventoryAgents.spawn(waiting());
        }
    }

    //? if <26.3 {
    /*private static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var pose = new PoseStack();
        pose.mulPose(event.getModelViewMatrix());
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        render(new SurveyMode.Overlay(pose, buffers), event.getCamera().getPosition(), null);
        buffers.endBatch();
    }
    *///?}

    /** A draft's body drawn beside the player while its composer shows. The camera is 26.3's, to draw it with; 1.21.1 draws it without one. */
    private static void render(SurveyMode.Overlay overlay, Vec3 camera, /*? if >=26.3 {*/ CameraRenderState /*?} else {*/ /*Object*//*?}*/ cameraState) {
        var client = Minecraft.getInstance();
        if (client.level == null || client.player == null) return;
        var shown = InventoryAgents.shownDraft();
        if (shown == null || shown == InventoryAgents.placedDraft()) return;
        var ghost = drawn(shown);
        var at = ghost == null ? null : spot(shown, ghost);
        if (at == null) return;
        ghost.snapTo(at.x, at.y, at.z, 0, 0);
        face(ghost);
        var dispatcher = client.getEntityRenderDispatcher();
        //? if >=26.3 {
        var state = dispatcher.extractEntity(ghost, 1);
        dispatcher.submit(state, cameraState, at.x - camera.x, at.y - camera.y, at.z - camera.z, overlay.pose(), overlay.collector());
        //?} else
        //dispatcher.render(ghost, at.x - camera.x, at.y - camera.y, at.z - camera.z, ghost.getYRot(), 1, overlay.pose(), overlay.buffers(), dispatcher.getPackedLightCoords(ghost, 1));
    }

    /** Faces the player, as the spawned body will. */
    private static void face(Entity ghost) {
        var player = Minecraft.getInstance().player;
        float yaw = (float) Math.toDegrees(Math.atan2(player.getZ() - ghost.getZ(), player.getX() - ghost.getX())) - 90;
        ghost.setYRot(yaw);
        ghost.yRotO = yaw;
        if (ghost instanceof LivingEntity living) { living.yBodyRot = living.yBodyRotO = living.yHeadRot = living.yHeadRotO = yaw; }
    }

    /** The spot the server would choose, found once a tick; null when there is none here. */
    private static Vec3 spot(JsonObject draft, Entity ghost) {
        if (!(ghost instanceof Mob mob)) return null;
        long tick = Minecraft.getInstance().level.getGameTime();
        if (tick != spotTick || ghost != spotGhost) {
            spotTick = tick;
            spotGhost = ghost;
            spotFound = stand(draft, mob, lookedAt());
        }
        return spotFound;
    }

    /** Where the server would stand this body's feet: inside its station's area, else near the player around target. */
    private static Vec3 stand(JsonObject draft, Mob mob, BlockPos target) {
        var client = Minecraft.getInstance();
        String stationId = AgentModels.text(draft, "stationId");
        if (stationId.isBlank()) return SpawnSpot.find(client.level, client.player, target, mob) ? mob.position() : null;
        var access = InventoryAgents.access();
        if (access == null) return null;
        for (var item : AgentModels.array(AgentModels.object(access.projects(), "world"), "stations")) {
            var station = item.getAsJsonObject();
            if (!AgentModels.text(station, "id").equals(stationId)) continue;
            if (!AgentModels.text(station, "dimension").equals(client.level.dimension().identifier().toString())) return null;
            return SpawnSpot.find(client.level, StationSpawn.pos(station).above(), mob, station) ? mob.position() : null;
        }
        return null;
    }

    private static JsonObject project(JsonObject draft) {
        var access = InventoryAgents.access();
        if (access == null) return new JsonObject();
        String id = AgentModels.text(draft, "projectId");
        // "world" names this world's project in requests. Read once, as each read copies the world's.
        var projects = access.projects();
        if (AgentModels.worldProject(projects, id)) id = AgentModels.text(AgentModels.object(projects, "world"), "worldProjectId");
        for (var item : AgentModels.array(projects, "projects"))
            if (AgentModels.text(item.getAsJsonObject(), "id").equals(id)) return item.getAsJsonObject();
        return new JsonObject();
    }

    /**
     * The body drawn for a draft, never added to the world, shown once it wears its agent's look where it would stand.
     * Its look changes with the biome there, as the body's will.
     */
    private static Entity drawn(JsonObject draft) {
        String mob = AgentModels.text(draft, "mob"), agentId = AgentModels.text(draft, "newAgentId");
        make(mob, agentId);
        var spot = drawn == null ? null : spot(draft, drawn);
        return spot == null ? null : dressed(mob, agentId, BlockPos.containing(spot));
    }

    /** The body drawn, once it wears the look it would have at this block. */
    private static Entity dressed(String mob, String agentId, BlockPos at) {
        // Asked again only once it stands in another block.
        if (asked == null || !at.equals(askedAt)) { askedAt = at; asked = look(mob, agentId, at); }
        var look = asked;
        if (look == drawnLook) return drawn;
        // Until a new look arrives, the old one stays.
        if (!look.isDone()) return drawnLook == null ? null : drawn;
        wear(drawn, look.join());
        drawnLook = look;
        drawnVariants = toomanyagents.Variants.of(drawn);
        return drawn;
    }

    private static void make(String mob, String agentId) {
        if (drawn != null && drawn.level() == Minecraft.getInstance().level && (mob + " " + agentId).equals(drawnAs)) return;
        drawn = newEntity(mob);
        drawnAs = mob + " " + agentId;
        drawnLook = asked = null;
        drawnVariants = "";
    }

    /** The body a draft's agent will have, for its page, also where it has no room to stand; null until it has its look. */
    static LivingEntity body(JsonObject draft) {
        var player = Minecraft.getInstance().player;
        if (player == null || Minecraft.getInstance().level == null) return null;
        String mob = AgentModels.text(draft, "mob"), agentId = AgentModels.text(draft, "newAgentId");
        make(mob, agentId);
        if (!(drawn instanceof LivingEntity)) return null;
        // A placed ghost stands where it was placed, any other beside you.
        var spot = draft.has("spawnAt") ? null : spot(draft, drawn);
        var at = spot != null ? BlockPos.containing(spot) : draft.has("spawnAt") && waiting != null ? waitingAt() : player.blockPosition();
        return dressed(mob, agentId, at) instanceof LivingEntity living ? living : null;
    }

    /** The variants that body wears, as Variants.of writes them. */
    static String bodyVariants() { return drawnVariants; }

    /** Gives a new agent's draft the id its agent will have, unless it has one. */
    public static void newAgentId(JsonObject draft) {
        if (AgentModels.text(draft, "newAgentId").isBlank()) draft.addProperty("newAgentId", UUID.randomUUID().toString());
    }

    /**
     * The look the server will give this agent's body of this mob standing at spot, asked of it once for the spot's
     * biome, which some mobs' looks come from: done once it answers, empty when it can't tell.
     */
    static CompletableFuture<CompoundTag> look(String mob, String agentId, BlockPos spot) {
        var level = Minecraft.getInstance().level;
        if (looksIn != level) { looksIn = level; LOOKS.clear(); }
        var access = InventoryAgents.access();
        if (access == null || agentId.isBlank()) return CompletableFuture.completedFuture(new CompoundTag());
        return LOOKS.computeIfAbsent(mob + " " + agentId + " " + level.getBiome(spot).getRegisteredName(),
            key -> access.look(mob, agentId, spot).thenApply(Nbt::parse).exceptionally(failure -> new CompoundTag()));
    }

    /** Forgets a look the server couldn't tell, so the next ask for it goes to the server again. */
    static void forget(CompletableFuture<CompoundTag> look) { LOOKS.values().remove(look); }

    /** Puts a look on a body where it stands. A mod's data this client can't read leaves the body as the mod draws it. */
    static void wear(Entity body, CompoundTag look) {
        if (look.isEmpty()) return;
        var at = body.position();
        var worn = look.copy();
        worn.remove("UUID");
        try { Nbt.load(body, worn); }
        catch (RuntimeException | LinkageError unreadable) { LogUtils.getLogger().debug("Could not dress a ghost", unreadable); }
        body.snapTo(at.x, at.y, at.z, 0, 0);
    }

    /** A new entity of this mob in this client's level; null for an unknown type. */
    private static Entity newEntity(String mob) {
        var id = Identifier.tryParse(mob);
        var type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        var entity = type == null ? null : toomanyagents.Compat.create(type, Minecraft.getInstance().level);
        //? if >=26.3 {
        // Never added to the level, so it takes the id vanilla gives display entities, which drawing needs.
        if (entity != null) entity.setId(-1);
        //?}
        return entity;
    }
}
