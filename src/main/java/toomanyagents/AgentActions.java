package toomanyagents;

import com.google.gson.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Block;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
//? if >=26.3 {
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
//?} else {
/*import net.minecraft.world.entity.vehicle.boat.Boat;
*///?}
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** One body's server-thread action state. Models choose goals; native controls advance each tick. */
final class AgentActions {
    private static final Set<String> TYPES = Set.of("walk", "approach", "look", "mine", "place", "use", "release", "interact", "menu_click", "menu_close", "set_settings", "select_hotbar", "menu_button", "anvil_name", "select_trade", "edit_book", "attack", "swing", "place_entity", "control", "consume", "dismount", "update_sign", "fish", "vehicle_control", "wake", "chat", "tab_complete", "creative_slot", "creative_flying", "creative_fly", "set_command_block", "elytra_fly", "build", "pillar");
    // Building needs placing and breaking; vanilla's own Adventure rules refuse the rest, as for players.
    private static final Set<String> NOT_IN_ADVENTURE = Set.of("build", "pillar");
    private static final Set<String> CONTROLS = Set.of("forward", "back", "left", "right", "jump", "sprint", "sneak");
    private final java.util.function.Function<JsonObject, JsonObject> chatAction;
    private final java.util.function.Function<JsonObject, CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>> tabComplete;
    private CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggestions;
    private long suggestionDeadline;
    private final ArrayDeque<JsonObject> messages = new ArrayDeque<>();
    private int messageSize;
    private record PendingEntityEvent(JsonObject data, java.util.function.BooleanSupplier accepted) {}
    private final ArrayDeque<PendingEntityEvent> entityEvents = new ArrayDeque<>();
    private int entityEventSize;
    private final ArrayDeque<JsonObject> sounds = new ArrayDeque<>();
    private final ArrayDeque<JsonObject> particles = new ArrayDeque<>();
    private final ArrayDeque<JsonObject> blockEvents = new ArrayDeque<>();
    private boolean creativeFlying;
    /** Held agents, shared by this session's controllers so a reloaded body stays held. Server thread only. */
    private final Map<String, Long> holds;

    private boolean ownsElytraFlight;
    private final Set<String> heldControls = new HashSet<>();
    private /*? if >=26.3 {*/ AbstractBoat /*?} else {*/ /*Boat*//*?}*/ controlledBoat;
    private float vehicleLeft, vehicleForward;
    private ScriptVehicleControls mountedControls;
    final Mob mob;
    final AgentHands hands;
    final AmbientBehavior ambient;
    private final String session;
    private final Supplier<ServerPlayer> player;
    private final LinkedHashMap<String, JsonObject> history = new LinkedHashMap<>();
    private JsonObject action;
    private JsonObject args;
    private String kind;
    private int ticks;
    // A walk's progress window: its ticks so far and where it began; the tick and goal of the last walk step.
    private int windowTicks, walkedAt;
    private Vec3 windowStart;
    private BlockPos walkingTo;
    private BlockState original;
    private boolean mining;
    private boolean travelled;
    // Plans loaded by the running script, by id; the build in progress and the cell it is heading for.
    private final Map<String, Schematic> schematics = new HashMap<>();
    // Plans loaded from block lists, oldest first: the first to go when the script needs room.
    private final java.util.LinkedHashSet<String> listPlans = new java.util.LinkedHashSet<>();
    private Building.Job buildJob;
    private BlockPos buildTarget;
    // Survival builds reach high cells from a tower of a spare block, as players do. Its blocks so far are kept across build
    // calls until it is taken down.
    private final List<BlockPos> tower = new ArrayList<>();
    private BlockState towerBlock;
    // While it goes up: where it stands and how many blocks high it is to be; and the cell it was started for.
    private BlockPos towerBase, towerFor;
    private int towerGoal;
    // Coming down: the block being dug, and whether the body has no way back on top. Then the ticks left to gather what dropped.
    private boolean towerDown, towerLost;
    private BlockPos towerDig;
    private int towerSettle;
    // What the build's result says of a tower it had to leave standing.
    private String towerLeft;
    // Pillaring: the cell the next block goes in and the block, and how far through the lift the body is (-1 before it).
    private BlockPos pillarCell;
    private BlockState pillarBlock;
    private int lift = -1;
    private double liftScale;
    // approach: the cell being walked to, and cells that turned out not to work.
    private BlockPos approachCell;
    private final Set<BlockPos> approachRejected = new java.util.HashSet<>();
    // approach: the side of the block underfoot to step to the edge of, when no spot has the face in view.
    private Direction edgeFace;
    // Any flight: the route being planned or flown.
    private final Flight flight;
    private String scriptId, lastScriptId;
    // An idle script runs between turns with no deadline; a turn takes the body from it.
    private boolean idleScript;
    // Its first action keeps the body where the script leaves it, as a turn's hold does.
    private boolean pinned;
    private long scriptDeadline, scriptHeartbeat, scriptStartedWall, scriptStartedGame;
    private int accessLostTicks;
    private CompletableFuture<JsonObject> completion;
    private ScriptStream stateStream;
    private java.util.function.Function<Boolean, JsonObject> stateSnapshot;
    private long snapshotRevision;
    // The game tick the script next needs to see: 0 every tick, -1 only when something happens.
    private long wakeTick, lastFrameTick, lastFrameSequence;
    private boolean listening;
    private float lastFrameHealth;
    private int lastFrameFood;
    private long actionSequence, completedActionSequence;
    ScriptColumns columns;
    /** What this body has seen of the ground, kept from one script to the next, and by GameAccess across its deaths. */
    private final GroundSight sight;

    AgentActions(Mob mob, GroundSight sight, String session, Map<String, Long> holds, Supplier<ServerPlayer> player, Supplier<BodySettings.Mode> mode,
                 java.util.function.Function<JsonObject, JsonObject> chatAction,
                 java.util.function.Function<JsonObject, CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>> tabComplete) {
        this.mob = mob;
        this.sight = sight;
        this.session = session;
        this.holds = holds;
        this.player = player;
        this.chatAction = chatAction;
        this.tabComplete = tabComplete;
        hands = new AgentHands(mob, mode);
        flight = new Flight(mob, this::unseen);
        // Paths may go through wooden doors; walking opens them (Doorways). They may cross water, and steering floats
        // the body up (GameAccess.steer). A body swims about half as fast as it walks, so a block of water costs as three
        // of land, and a walk goes a dry way round when that is not much longer. Land beside water costs as other land,
        // where vanilla's mobs keep off it. A species that keeps out of water or swims cheaper keeps its own cost.
        if (mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.GroundPathNavigation ground) { ground.setCanOpenDoors(true); ground.setCanFloat(true); }
        if (mob.getPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.WATER) > 2) mob.setPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.WATER, 2);
        if (mob.getPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.WATER_BORDER) > 0) mob.setPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.WATER_BORDER, 0);
        searchFar(mob);
        hands.messageSink = (message, overlay) -> recordMessage(GameAccess.chatRecord((ServerLevel) mob.level(), message,
            overlay ? "game_info" : "system", null));
        hands.presentationSink = this::recordMessage;
        hands.soundSink = this::recordSound;
        hands.blockEventSink = this::recordBlockPacket;
        // A tool that wears out during an action is named in it, so its agent hears of it. One that breaks between
        // actions, as armour in a fight while a script waits, shows only as gone from the inventory.
        hands.breakSink = item -> {
            if (!busy()) return;
            if (!action.has("broke")) action.add("broke", new JsonArray());
            action.getAsJsonArray("broke").add(Building.name(item));
        };
        ambient = new AmbientBehavior(mob);
    }

    // When this body last spoke in chat.
    long spokeAt;

    // A world turn owns ambient motion from its first physical work until BB shows the turn finished.
    // The time is compared with BB's read times, so BB must share this machine's clock, as the local bridge does.
    void holdBehavior() { holds.put(agentId(), System.currentTimeMillis()); }
    /** When the latest physical work began; a finished turn must be read after it. */
    long heldSince() { return holds.getOrDefault(agentId(), 0L); }
    /** Ambient behavior resumes from where the turn left the body. */
    void releaseBehavior() { if (holds.remove(agentId()) != null) ambient.restart(); }
    boolean behaviorHeld() { return holds.containsKey(agentId()); }
    private String agentId() { return Nbt.string(mob.getPersistentData(), "too_many_agents_agent"); }

    boolean busy() { return action != null && "running".equals(action.get("status").getAsString()); }
    boolean scripted() { return scriptId != null; }
    /** Whether a turn's script, rather than an idle one, has the body. */
    boolean turnScripted() { return scripted() && !idleScript; }
    String currentScriptId() { return scriptId; }
    boolean controlsScript(String id) { return Objects.equals(scriptId, id); }
    boolean scriptBeganAfter(long nanos) { return scripted() && scriptStartedWall - nanos > 0; }
    /** Whether that script still has its lease, now. */
    boolean holdsScript(String id) { expireScript(); return controlsScript(id); }
    // In mob ticks: when a script last had an action running, last attacked something itself, and was last stopped for an attack.
    private int actedAt = -1000, foughtAt = -1000, interruptedAt = -1000;
    boolean fightsItself() { return mob.tickCount - foughtAt < 100; }

    /**
     * A script that is only waiting, as for a furnace, leaves the body to its reflex. One that fights for itself, steers
     * the body or has just acted keeps it.
     */
    boolean waits() {
        if (busy()) actedAt = mob.tickCount;
        return scripted() && mob.tickCount - actedAt >= 5 && !fightsItself() && heldControls.isEmpty() && !creativeFlying && mountedControls == null && !ownsElytraFlight;
    }

    /**
     * A creature hurting the body stops what its script is doing, as a player stops mining when hit: the action fails
     * saying so, and the script or its agent deals with it. Not while the script fights for itself, looses a drawn bow or
     * blocks with a shield, nor again for ten seconds, so whatever it does about the attack is left alone.
     */
    void interruptWhenAttacked(String reflex) {
        if (!busy() || !mob.isAlive() || reflex.equals("none") || reflex.equals(BodySettings.REFLEXES_OFF) || "attack".equals(kind) || "release".equals(kind) || fightsItself() || mob.isBlocking() || mob.tickCount - interruptedAt < 200) return;
        if (!(mob.getLastHurtByMob() instanceof Mob attacker) || !attacker.isAlive() || mob.tickCount - mob.getLastHurtByMobTimestamp() > 20
            || attacker.getPersistentData().contains("too_many_agents_agent")) return;
        interruptedAt = mob.tickCount;
        finish("failed", String.format("attacked: %s is attacking you (health %d of %.0f), so this stopped.", AmbientBehavior.a(attacker), AmbientBehavior.health(mob), mob.getMaxHealth()), null);
    }

    /** Whether the script has the body. A turn's script always does; an idle script that only waits leaves it to the agent's behavior until it acts. */
    boolean drivesBody() {
        return scripted() && (!idleScript || pinned || busy() || !heldControls.isEmpty() || creativeFlying || mountedControls != null || ownsElytraFlight);
    }
    /** The script chose a behavior, which has the body again until the script's next action. */
    void resumeBehavior() { pinned = false; releaseBehavior(); }

    void claimScript(String id, int timeoutMs, boolean idleScript) {
        expireScript();
        if (scripted() || busy()) throw error("character_already_busy");
        if (idleScript && behaviorHeld()) throw error("character_held_by_turn");
        UUID.fromString(id);
        if (timeoutMs < 1 || timeoutMs > 1_800_000) throw error("invalid_script_deadline");
        this.idleScript = idleScript;
        pinned = false;
        messages.clear(); messageSize = 0;
        entityEvents.clear(); entityEventSize = 0;
        sounds.clear();
        particles.clear();
        blockEvents.clear();
        if (!idleScript) holdBehavior();
        schematics.clear();
        listPlans.clear();
        scriptId = id;
        columns = new ScriptColumns();
        ScriptChunkChangeEvent.watched = true;
        lastScriptId = id;
        snapshotRevision = 0;
        wakeTick = 0;
        listening = true;
        scriptStartedWall = System.nanoTime();
        scriptStartedGame = GameAccess.activeNanos();
        scriptDeadline = idleScript ? Long.MAX_VALUE : scriptStartedGame + timeoutMs * 1_000_000L;
        scriptHeartbeat = scriptStartedGame + 10_000_000_000L;
        stopMotion();
    }

    // The tick its agent's state was first missing, or -1 while it is known.
    private long statelessSince = -1;

    /**
     * Whether the body still waits for its agent's state, as just after its owner joined or made it: at most ten seconds,
     * after which it runs as an agent with no state, which ends its script. A known state resets this.
     */
    boolean awaitsState(long tick) {
        if (statelessSince < 0) statelessSince = tick;
        return tick - statelessSince < 200;
    }

    void stateKnown() { statelessSince = -1; }

    void requireScript(String id) {
        expireScript();
        if (scriptId == null || !scriptId.equals(id)) throw ScriptRequestRejection.leaseUnavailable();
        scriptHeartbeat = GameAccess.activeNanos() + 10_000_000_000L;
    }

    void cadence(long wakeTick, boolean listening) { this.wakeTick = wakeTick; this.listening = listening; }

    /**
     * A script sees a frame at the tick it waits for, when its action ends, when something happens to its own body, or every five seconds.
     * While it only awaits an action it needs none in between: the action's result and the frame after it are what it resumes on.
     * What happens around it (events, sounds, block changes) brings a frame only while it has listeners: otherwise
     * a busy place would wake every script in it on every tick. A queue half full brings one too, before it overflows.
     */
    private boolean frameDue() {
        long now = mob.level().getServer().getTickCount();
        boolean due = wakeTick == 0 || wakeTick > 0 && now >= wakeTick || now - lastFrameTick >= 100
            || completedActionSequence != lastFrameSequence || !heldControls.isEmpty() || mountedControls != null || ownsElytraFlight
            || mob.getHealth() != lastFrameHealth || hands.getFoodData().getFoodLevel() != lastFrameFood
            || columns != null && columns.incomplete()
            // A long dig alone fills a queue with the body's own arm swings well inside five seconds.
            || messages.size() >= 32 || entityEvents.size() >= 32 || blockEvents.size() >= 128 || particles.size() >= 128 || sounds.size() >= 128
            || listening && (!messages.isEmpty() || !entityEvents.isEmpty() || !sounds.isEmpty() || !particles.isEmpty() || !blockEvents.isEmpty()
                || columns != null && columns.hasChanges());
        if (!due) return false;
        // The wake it asked for has come. Its next wait arrives a few ticks later; until then it needs no frames.
        if (wakeTick > 0 && now >= wakeTick) wakeTick = -1;
        lastFrameTick = now;
        lastFrameSequence = completedActionSequence;
        lastFrameHealth = mob.getHealth();
        lastFrameFood = hands.getFoodData().getFoodLevel();
        return true;
    }

    /** How long the game has been paused since the script began; its deadline moves by this much. */
    long scriptPausedMillis() {
        return ((System.nanoTime() - scriptStartedWall) - (GameAccess.activeNanos() - scriptStartedGame)) / 1_000_000L;
    }

    void endScript(String id) {
        if (!Objects.equals(lastScriptId, id) || (scripted() && !controlsScript(id)))
            throw error("script_no_longer_controls_character");
        if (controlsScript(id)) releaseScript();
    }

    // The tick its script was last released on: a release from inside an action's own tick has already ended that action.
    private long releasedTick = -1;

    void releaseScript() {
        releasedTick = mob.level().getServer().getTickCount();
        scriptId = null;
        idleScript = pinned = false;
        schematics.clear();
        listPlans.clear();
        columns = null;
        // Creative flight outlives the script, see hover.
        stopElytraFlight();
        messages.clear(); messageSize = 0;
        entityEvents.clear(); entityEventSize = 0;
        sounds.clear();
        particles.clear();
        blockEvents.clear();
        clearControls();
        cancel("");
        if (stateStream != null) stateStream.finish();
        stateStream = null;
        stateSnapshot = null;
    }

    /**
     * What the body knows of the ground, which its scripts and camera see instead of the ground itself; null when it sees all.
     * A body that plays Survival sees ore as a player does, unless the world lets agents see through rock.
     */
    GroundSight groundSight() {
        return hands.mode().creative || !AgentRules.PREVENT_XRAY.on(mob.level().getServer()) ? null : sight;
    }

    /** Whether this cell is in ground the body hasn't seen. */
    boolean unseen(BlockPos pos) { return groundSight() instanceof GroundSight known && known.hides(mob.level(), pos); }

    // How far off a creature is heard in ground the body hasn't seen, about as far as its sounds carry to a player.
    private static final int HEARING = 16;

    /**
     * Whether the ground lets the body tell this entity is there. In ground it hasn't seen it hears creatures close by, and
     * always knows of players, agents, its player's pets, what it rides with and what last hurt it.
     */
    boolean perceives(Entity entity) {
        return entity instanceof net.minecraft.world.entity.player.Player || AgentRules.agentBody(entity)
            || entity instanceof Mob && mob.distanceToSqr(entity) <= HEARING * HEARING
            || entity instanceof net.minecraft.world.entity.TamableAnimal pet && pet.isOwnedBy(hands)
            || entity.isPassengerOfSameVehicle(mob) || entity == mob.getLastHurtByMob()
            || !unseen(entity.blockPosition());
    }

    void recordMessage(JsonObject message) {
        if (!scripted()) return;
        int size = message.toString().length();
        if (messages.size() >= 64 || messageSize + size > 65536) {
            if (stateStream != null) stateStream.fail(error("script_chat_overflow"));
            releaseScript();
            return;
        }
        messages.addLast(message);
        messageSize += size;
    }

    JsonArray drainMessages() {
        var result = new JsonArray();
        messages.forEach(result::add);
        messages.clear(); messageSize = 0;
        return result;
    }

    void recordEntityEvent(JsonObject event, java.util.function.BooleanSupplier accepted) {
        if (!scripted()) return;
        int size = event.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        if (entityEvents.size() >= 64 || entityEventSize + size > 1024 * 1024) {
            failObservation("script_entity_event_overflow"); return;
        }
        entityEvents.addLast(new PendingEntityEvent(event, accepted)); entityEventSize += size;
    }

    void failObservation(String reason) {
        if (stateStream != null) stateStream.fail(error(reason));
        try { releaseScript(); }
        catch (RuntimeException cleanup) {
            // Native event listeners must not break damage/pickup if cleanup fails.
            com.mojang.logging.LogUtils.getLogger().warn("Script event cleanup failed for body {}", mob.getStringUUID(), cleanup);
        }
    }

    JsonArray drainEntityEvents() {
        var result = new JsonArray();
        for (var event : entityEvents) if (event.accepted().getAsBoolean()) result.add(event.data());
        entityEvents.clear(); entityEventSize = 0;
        return result;
    }

    void recordBlockEvent(ScriptBlockEvent event) {
        if (!scripted() || mob.level() != event.level || !event.level.getServer().isSameThread()
            || !event.level.hasChunkAt(event.position)) return;
        boolean breaking = event.block == null;
        if (breaking && (event.breakerId == mob.getId() || event.breakerId == hands.getId())) return;
        double range = breaking ? 32 : 64;
        if (mob.position().distanceToSqr(Vec3.atLowerCornerOf(event.position)) >= range * range || unseen(event.position)) return;
        if (blockEvents.size() >= 256) { failObservation("script_block_event_overflow"); return; }
        try { blockEvents.addLast(event.snapshot()); }
        catch (RuntimeException invalid) { failObservation("script_invalid_block_event"); }
    }

    private void recordBlockPacket(net.minecraft.network.protocol.Packet<?> packet) {
        // AgentHands is never in the player list: native broadcasts are observed
        // through ServerLevel, and only explicitly addressed packets reach here.
        if (!(hands.level() instanceof ServerLevel level) || !level.getServer().isSameThread()) return;
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundBlockEventPacket event)
            recordBlockEvent(ScriptBlockEvent.action(level, event.getPos(), event.getBlock(), event.getB0(), event.getB1()));
        else if (packet instanceof net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket event)
            recordBlockEvent(ScriptBlockEvent.breaking(level, event.getId(), event.getPos(), event.getProgress()));
    }

    JsonArray drainBlockEvents() {
        var result = new JsonArray();
        blockEvents.forEach(result::add);
        blockEvents.clear();
        return result;
    }

    void recordParticle(JsonObject event) {
        if (!scripted()) return;
        if (particles.size() >= 256) { failObservation("script_particle_event_overflow"); return; }
        particles.addLast(event);
    }

    JsonArray drainParticles() {
        var result = new JsonArray();
        particles.forEach(result::add);
        particles.clear();
        return result;
    }

    /** A sound played in the body's level, heard only within its range as a player would. Its listener runs last, so the volume is final. */
    void recordSound(net.neoforged.neoforge.event.PlayLevelSoundEvent event, Vec3 position) {
        if (!scripted() || event.isCanceled() || event.getSound() == null) return;
        JsonObject value;
        try {
            float volume = event.getNewVolume();
            float range = event.getSound().value().getRange(volume);
            if (!Float.isFinite(range)) throw error("script_invalid_sound_event");
            if (range <= 0 || mob.position().distanceToSqr(position) >= (double) range * range) return;
            value = soundRecord(event.getSound(), position, volume, event.getNewPitch());
        } catch (RuntimeException malformed) {
            failObservation("script_invalid_sound_event"); return;
        }
        if (sounds.size() >= 256) { failObservation("script_sound_event_overflow"); return; }
        sounds.addLast(value);
    }

    private void recordSound(net.minecraft.network.protocol.Packet<?> packet) {
        if (!scripted()) return;
        if (sounds.size() >= 256) { failObservation("script_sound_event_overflow"); return; }
        JsonObject value;
        try {
            if (packet instanceof net.minecraft.network.protocol.game.ClientboundSoundPacket sound) {
                value = soundRecord(sound.getSound(), new Vec3(sound.getX(), sound.getY(), sound.getZ()),
                    sound.getVolume(), sound.getPitch());
            } else if (packet instanceof net.minecraft.network.protocol.game.ClientboundSoundEntityPacket sound) {
                var entity = mob.level().getEntity(sound.getId());
                if (entity == null) return;
                value = soundRecord(sound.getSound(), entity.position(), sound.getVolume(), sound.getPitch());
            } else return;
        } catch (RuntimeException malformed) {
            failObservation("script_invalid_sound_event"); return;
        }
        // Native recipient selection already happened; do not range-filter targeted packets again.
        sounds.addLast(value);
    }

    private static JsonObject soundRecord(net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
                                          Vec3 position, float volume, float pitch) {
        if (!Float.isFinite(volume) || !Float.isFinite(pitch) || !Double.isFinite(position.x)
            || !Double.isFinite(position.y) || !Double.isFinite(position.z)) throw error("script_invalid_sound_event");
        var location = sound.value()./*? if >=1.21.2 {*/ location() /*?} else {*/ /*getLocation()*//*?}*/;
        String name = sound.unwrapKey().isPresent() && location.getNamespace().equals("minecraft")
            ? location.getPath() : location.toString();
        return JsonState.object("name", name, "position", JsonState.object("x", position.x, "y", position.y, "z", position.z),
            "volume", volume, "pitch", pitch);
    }

    JsonArray drainSounds() {
        var result = new JsonArray();
        sounds.forEach(result::add);
        sounds.clear();
        return result;
    }

    long nextSnapshotRevision() { return ++snapshotRevision; }
    long completedActionSequence() { return completedActionSequence; }

    CompletableFuture<JsonObject> stream(ScriptStream stream, java.util.function.Function<Boolean, JsonObject> snapshot) {
        if (stateStream != null) throw error("script_state_stream_already_open");
        stateStream = stream;
        stateSnapshot = snapshot;
        stream.offer(snapshot.apply(false));
        return stream.completion;
    }

    CompletableFuture<JsonObject> awaitAction(String id) {
        var state = status(id);
        if (!"running".equals(text(state, "status"))) return CompletableFuture.completedFuture(state);
        return completion.thenApply(JsonObject::deepCopy);
    }

    private void expireScript() {
        long now = GameAccess.activeNanos();
        if (scripted() && (now >= scriptDeadline || now >= scriptHeartbeat)) {
            if (busy()) finish("interrupted", "script_expired", null);
            if (stateStream != null) stateStream.fail(error(now >= scriptDeadline ? "script_deadline_exceeded" : "script_heartbeat_lapsed"));
            releaseScript();
        }
    }

    JsonObject status(String id) {
        if (id == null || id.isBlank()) return action == null ? JsonState.object("status", "idle") : action.deepCopy();
        var found = history.get(id);
        if (found == null) throw error("unknown_action");
        return found.deepCopy();
    }

    JsonObject startScriptAction(JsonObject request) {
        if (busy()) throw ScriptRequestRejection.beforeStart("action_already_running_cancel_or_wait: your " + kind.replace('_', ' ') + " is still running, so await it or cancel it before starting another");
        String type = text(request, "type");
        if (!TYPES.contains(type)) throw ScriptRequestRejection.beforeStart("unknown_action_type");
        if (hands.mode() == BodySettings.Mode.ADVENTURE && NOT_IN_ADVENTURE.contains(type))
            throw ScriptRequestRejection.beforeStart("adventure_mode_cannot_" + type);
        boolean walking = type.equals("walk") || type.equals("approach") || type.equals("build") || type.equals("pillar");
        if (type.equals("creative_flying") && (!request.has("state") || !request.get("state").isJsonPrimitive()
            || !request.getAsJsonPrimitive("state").isBoolean())) throw ScriptRequestRejection.beforeStart("invalid_flight_state");
        if (type.equals("creative_fly") || type.equals("creative_flying") && request.get("state").getAsBoolean()) requireCreativeFlight();
        if (type.equals("creative_fly") && !heldControls.isEmpty()) throw ScriptRequestRejection.beforeStart("release_manual_controls_before_fly_to");
        if (walking && !heldControls.isEmpty()) throw ScriptRequestRejection.beforeStart("release_manual_controls_before_navigation");
        if (mob.isSleeping() && (walking
            || type.equals("control") && request.has("state") && request.get("state").getAsBoolean())) throw ScriptRequestRejection.beforeStart("wake_before_movement");
        // A walk or approach rides a mount the body steers. Building needs the ground. Otherwise it says why it can't
        // steer, such as a pig wanting a carrot on a stick.
        if (walking && mob.isPassenger()) {
            boolean building = type.equals("build") || type.equals("pillar");
            var why = building || !(mob.getVehicle() instanceof Mob) ? null : ScriptVehicleControls.ineligible(mob, hands, mob.getVehicle());
            if (building || GameAccess.mount(mob) == null) throw ScriptRequestRejection.beforeStart("dismount_before_navigation" + (why == null ? "" : ": " + why));
        }
        if (type.equals("control") && (!CONTROLS.contains(text(request, "control")) || !request.has("state")
            || !request.get("state").isJsonPrimitive() || !request.getAsJsonPrimitive("state").isBoolean())) throw ScriptRequestRejection.beforeStart("invalid_control");
        if (mob.isFallFlying() && (walking || type.equals("creative_fly")))
            throw ScriptRequestRejection.beforeStart("land_before_ground_navigation_or_creative_flight");
        if (request.has("position") && request.has("entity")) throw ScriptRequestRejection.beforeStart("choose_position_or_entity");
        if (List.of("walk", "look", "interact").contains(type) && !request.has("position") && !request.has("entity") && !(type.equals("look") && request.has("yaw") && request.has("pitch"))) throw ScriptRequestRejection.beforeStart("position_or_entity_required");
        if (List.of("mine", "place", "place_entity", "update_sign", "creative_fly", "set_command_block").contains(type) && !request.has("position")) throw ScriptRequestRejection.beforeStart("position_required");
        if (type.equals("approach") && !request.has("position") && !request.has("entity")) throw ScriptRequestRejection.beforeStart("position_or_entity_required");
        if (type.equals("attack") && !request.has("entity")) throw ScriptRequestRejection.beforeStart("entity_required");
        if (type.equals("set_command_block") && (!request.has("command") || !request.get("command").isJsonPrimitive()
            || !request.getAsJsonPrimitive("command").isString() || request.get("command").getAsString().length() > 32767))
            throw ScriptRequestRejection.beforeStart("invalid_command_block_command");
        if (type.equals("set_settings")) mainHandSetting(request);
        args = request.deepCopy();
        if (args.has("position")) {
            var pos = BlockPos.containing(position(args));
            if (List.of("mine", "place", "interact", "place_entity", "update_sign", "set_command_block").contains(type)) {
                var level = (ServerLevel) mob.level();
                if (pos.getY() < level.getMinY() || pos.getY() >= level.getMinY() + level.getHeight()) throw ScriptRequestRejection.beforeStart("outside_build_height");
                if (!level.hasChunkAt(pos) || !level.getWorldBorder().isWithinBounds(pos)) throw ScriptRequestRejection.beforeStart("target_unloaded_or_outside_world");
                // Ground the body doesn't know is rock to its script, and is still the block it means.
                var there = level.getBlockState(pos);
                int expected = integer(args, "expectedStateId", -1);
                if (args.has("expectedStateId") && Block.getId(there) != expected && Block.getId(GroundSight.ground(level, pos.getY())) != expected)
                    throw ScriptRequestRejection.beforeStart("target_changed");
            }
        }
        if (List.of("place", "interact", "place_entity").contains(type) && args.has("position")) blockFace();
        // From here preparation can change native controls before a sequence
        // is published. Failures must remain uncertain, never before-start.
        // Vehicle eligibility syncs the proxy's item use/equipment first.
        if (type.equals("control") && request.get("state").getAsBoolean() && mob.isPassenger()
            && !(text(request, "control").equals("sneak") && !(mob.getVehicle() instanceof /*? if >=26.3 {*/ AbstractBoat /*?} else {*/ /*Boat*//*?}*/))) {
            requireVehicleController();
        }
        // A ridden walk takes the reins from manual vehicle controls.
        if (walking && mob.isPassenger()) clearVehicleControls();
        // An idle script acting between turns must not hold the behavior until the next turn ends; speech moves nothing.
        if (!idleScript) holdBehavior();
        else if (!type.equals("chat") && !type.equals("tab_complete")) pinned = true;
        kind = type;
        completion = new CompletableFuture<>();
        action = JsonState.object("id", UUID.randomUUID().toString(), "type", kind, "status", "running", "phase", "starting", "terminal", false, "session", session);
        action.addProperty("sequence", ++actionSequence);
        history.put(text(action, "id"), action);
        while (history.size() > 32) history.remove(history.keySet().iterator().next());
        ticks = 0;
        walkedAt = -2;
        original = args.has("position") && List.of("mine", "place", "interact", "place_entity").contains(kind)
            ? mob.level().getBlockState(BlockPos.containing(position(args))) : null;
        mining = false;
        approachCell = null; approachRejected.clear(); edgeFace = null;
        flight.reset();
        buildJob = null; buildTarget = null;
        pillarCell = null; lift = -1;
        stopMotion();
        return action.deepCopy();
    }

    JsonObject cancel(String id) {
        if (id != null && !id.isBlank() && (action == null || !id.equals(text(action, "id")))) return status(id);
        if (busy()) finish("interrupted", "cancelled", null);
        // A completed 'use' action can leave a bow or other held item in use.
        hands.cancelUse();
        hands.cancelMine();
        stopMotion();
        return status("");
    }

    // Called only after GameAccess validates the current script lease.
    JsonObject stopScriptMovement(String id) {
        clearControls();
        if (busy() && ("walk".equals(kind) || "approach".equals(kind) || "creative_fly".equals(kind))
            && id != null && id.equals(text(action, "id"))) {
            boolean flying = creativeFlying;
            finish("interrupted", "movement_stopped", null);
            creativeFlying = flying;
        }
        stopMotion();
        return JsonState.object("status", "stopped");
    }

    void close(String reason) {
        close(error(reason), false);
    }

    /** told: what its agent is told of the death, or null if unknown. */
    void closeAfterDeath(String expectedSession, String told) {
        boolean terminalDeath = Objects.equals(session, expectedSession) && mob.isDeadOrDying();
        close(terminalDeath ? ScriptRequestRejection.bodyDead(told) : error("character_unloaded"), terminalDeath);
    }

    private void close(RuntimeException reason, boolean terminalDeath) {
        boolean notifyDeath = terminalDeath && scripted();
        // Revoke mutation authority now; retain columns and queues until the
        // final snapshot has captured native cleanup effects and action status.
        scriptId = null;
        creativeFlying = false;
        try {
            stopElytraFlight();
            clearControls();
            if (busy()) finish("interrupted", reason.getMessage(), null);
            if (mob.getRemovalReason() == Entity.RemovalReason.CHANGED_DIMENSION) hands.closeAfterTransfer();
            else hands.closeHands();
            if (notifyDeath && stateStream != null && stateStream.open() && stateSnapshot != null)
                stateStream.offer(stateSnapshot.apply(true));
        } catch (RuntimeException failure) {
            if (stateStream != null) stateStream.fail(failure);
            com.mojang.logging.LogUtils.getLogger().warn("Script body cleanup failed for {}", mob.getStringUUID(), failure);
        } finally {
            columns = null;
            // ScriptStream drains queued frames before writing this terminal error.
            if (stateStream != null) stateStream.fail(reason);
            stateStream = null;
            stateSnapshot = null;
        }
    }

    void tick(boolean minecraftAccess) {
        travelled = false;
        try {
            expireScript();
            // A guest's state reaches the host a quarter second at a time, so a script its player started just after
            // joining can begin before the host hears its agent has access. Only a loss that lasts ends the script.
            accessLostTicks = minecraftAccess || !scripted() ? 0 : accessLostTicks + 1;
            if (accessLostTicks > 10) releaseScript();
            hands.tickHands();
            // Starvation can kill the body during its hands' tick; the death is handled as any other.
            if (!mob.isAlive()) return;
            // Explicit pickup must collect and report its own target before it disappears.
            if (minecraftAccess) hands.pickupNearby();
            Doorways.shut(mob);
            if (!busy()) return;
            if (++ticks > 1200) {
                // A dig starts over, so running it again can't finish it.
                finish("timeout", "game_time_limit: an action stops after 60 s of game time (1200 ticks), and this one hadn't finished. "
                    + ("mine".equals(kind) ? "Digging this block takes longer than that: use a better tool, standing on the ground and out of water"
                        : "What it did stays done; run it again to carry on from where you are"), null);
                return;
            }
            switch (kind) {
                case "walk" -> {
                    // A creative body still flying, as a build leaves it, stops flying and walks from where it lands.
                    creativeFlying = false;
                    var wanted = target();
                    if (Gait.flies(mob)) { flyTo(wanted); return; }
                    // A goal must reach the requested tile, not just come within distance of it.
                    // Navigation targets whole tiles, so a coordinate goal arrives anywhere in its tile.
                    var tile = BlockPos.containing(wanted);
                    if (standsAt(tile) && (!args.has("entity") || moving().position().distanceTo(wanted) <= 2.0)) finish("completed", "arrived", null);
                    else navigate(wanted);
                }
                case "approach" -> approach();
                case "build" -> build();
                case "pillar" -> pillar();
                case "look" -> {
                    if (!args.has("yaw") || !args.has("pitch")) { face(target()); finish("completed", "looking", null); }
                    else if (lookAngles()) finish("completed", "looking", null);
                }
                case "mine" -> {
                    var pos = checkedBlockTarget();
                    if (!mining && !mob.level().getBlockState(pos).equals(original)) throw error("target_changed");
                    Direction face = args.has("face") ? blockFace() : null;
                    if (!mining) hands.requireBlockReachable(pos, face);
                    stopMotion();
                    if (!ignoreLook()) face(Vec3.atCenterOf(pos));
                    JsonObject result = mining ? hands.tickMine(true) : hands.beginMine(pos, face);
                    mining = true;
                    action.addProperty("phase", "mining");
                    action.add("progress", result.deepCopy());
                    if ("completed".equals(text(result, "status")))
                        finish("completed", result.has("detail") ? text(result, "detail") : "mined", result);
                }
                case "place", "interact", "place_entity" -> {
                    if (args.has("entity")) {
                        Entity entity = entity();
                        if (!hands.canReach(entity)) throw error(hands.unreachable(entity));
                        if (!ignoreLook()) face(entity.getEyePosition());
                        Vec3 hit = args.has("entityAt") ? point(args.getAsJsonObject("entityAt")) : null;
                        var result = hands.interact(entity, hit);
                        // A mount the game turned away, as from a sunk boat or a full vehicle, says so.
                        if (booleanOption(args, "mount") && mob.getVehicle() != entity) throw error("not_mounted: the "
                            + net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath()
                            + (entity instanceof /*? if >=26.3 {*/ AbstractBoat /*?} else {*/ /*Boat*//*?}*/ && entity.isUnderWater()
                                ? " is under water, where no one can get in it, so use a boat floating on the surface"
                                : " didn't let you on, as it may be full or not something you can ride"));
                        finish("completed", "interacted", result);
                    } else {
                        var pos = checkedBlockTarget();
                        if (!mob.level().getBlockState(pos).equals(original)) throw error("target_changed");
                        Direction face = args.has("face") ? blockFace() : null;
                        // Without a named face, use whichever face the body can see, as a player clicks.
                        // Placing against a named face is checked with the item in hand, below.
                        if (!kind.equals("place_entity") && !(kind.equals("place") && face != null)) face = hands.requireBlockReachable(pos, face).getDirection();
                        else if (face == null) face = Direction.UP;
                        Vec3 cursor = null;
                        if (args.has("cursorPos")) {
                            var point = args.getAsJsonObject("cursorPos");
                            cursor = new Vec3(number(point, "x"), number(point, "y"), number(point, "z"));
                        }
                        var aim = Vec3.atLowerCornerOf(pos).add(cursor != null ? cursor
                            : new Vec3(.5 + face.getStepX() * .5, .5 + face.getStepY() * .5, .5 + face.getStepZ() * .5));
                        // A boat goes where the look meets the block, so look at the surface it will meet.
                        if (kind.equals("place_entity")) {
                            // Without a chosen point, the nearest one in reach and in view: approach brings the block, not the face's middle, into reach.
                            var seen = cursor == null ? hands.entityAim(pos, face) : null;
                            aim = seen != null ? seen : hands.facePoint(pos, face, aim);
                        }
                        if (!ignoreLook()) face(aim);
                        InteractionHand hand = args.has("offhand") && args.get("offhand").getAsBoolean() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                        InteractionHand swingHand = args.has("swingArm") && text(args, "swingArm").equals("left") ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                        boolean showHand = !args.has("showHand") || args.get("showHand").getAsBoolean();
                        BlockPos destination = args.has("expectedDestination") ? BlockPos.containing(point(args.getAsJsonObject("expectedDestination"))) : null;
                        // A player sneaks to place a block against one that does something when clicked (a bed, a chest).
                        boolean sneak = mob.isShiftKeyDown() || (args.has("secondaryUse") && args.get("secondaryUse").getAsBoolean())
                            || kind.equals("place") && hands.getItemInHand(hand).getItem() instanceof net.minecraft.world.item.BlockItem;
                        // A full bucket clicked on a face pours there: the block ignores it, so the click becomes the bucket's own use, as a player's does.
                        boolean pour = kind.equals("place") && hands.getItemInHand(hand).getItem() instanceof net.minecraft.world.item.BucketItem bucket
                            && bucket.content != net.minecraft.world.level.material.Fluids.EMPTY;
                        var result = kind.equals("place_entity") ? hands.placeEntity(pos, face, cursor, hand, swingHand, showHand)
                            : pour ? hands.useHeld(hand)
                            : hands.useBlock(pos, face, sneak, cursor,
                                hand, destination, swingHand, showHand);
                        finish("completed", "interaction_finished_check_result", result);
                    }
                }
                case "creative_flying" -> {
                    creativeFlying = args.get("state").getAsBoolean();
                    if (creativeFlying) { requireCreativeFlight(); mob.setJumping(false); mob.setDeltaMovement(Vec3.ZERO); }
                    finish("completed", creativeFlying ? "flying" : "flight_stopped", null);
                }
                case "creative_fly" -> {
                    requireCreativeFlight();
                    creativeFlying = true;
                    travelled = true;
                    if (flyAlong(() -> new FlightRoute(mob, position(args), FlightRoute.CREATIVE, FlightRoute.Arrival.EXACT)))
                        finish("completed", "flight_arrived", null);
                }
                case "set_command_block" -> finish("completed", "command_block_updated", hands.setCommandBlock(
                    checkedBlockTarget(), integer(args, "expectedStateId", -1), text(args, "command"), integer(args, "mode", 2), booleanOption(args, "trackOutput"),
                    booleanOption(args, "conditional"), booleanOption(args, "alwaysActive"), Compat.gamemaster(player.get())));
                case "elytra_fly" -> {
                    if (creativeFlying) throw error("stop_creative_flight_before_gliding");
                    var result = hands.beginElytraFlight();
                    ownsElytraFlight = true;
                    finish("completed", "elytra_started", result);
                }
                case "creative_slot" -> finish("completed", "creative_slot_set", hands.creativeSlot(
                    integer(args, "menuId", -1), menuGeneration(), integer(args, "slot", -1), args.get("stack") instanceof JsonObject stack ? stack : null));
                case "attack" -> {
                    // The detail says how the swing went (hit, no_damage, cooldown, missed_out_of_reach, denied), which a script's result tells of when it isn't a hit.
                    foughtAt = mob.tickCount;
                    var result = hands.attackTarget(entity(), !args.has("swing") || args.get("swing").getAsBoolean());
                    finish("completed", text(result, "status"), result);
                }
                case "swing" -> finish("completed", "swung", hands.swingBody(args.has("showHand") && !args.get("showHand").getAsBoolean()
                    ? InteractionHand.MAIN_HAND : args.has("offhand") && args.get("offhand").getAsBoolean() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND));
                case "use" -> finish("completed", "use_started", hands.useHeld(args.has("offhand") && args.get("offhand").getAsBoolean() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND));
                case "tab_complete" -> {
                    if (ticks == 1) {
                        int timeout = integer(args, "timeout", 5000);
                        if (timeout < 1 || timeout > 300000) throw error("invalid_completion_timeout");
                        suggestionDeadline = GameAccess.activeNanos() + timeout * 1000000L;
                        suggestions = tabComplete.apply(args);
                    }
                    if (suggestions.isDone()) {
                        var matches = new JsonArray();
                        var level = (ServerLevel) mob.level();
                        int size = 0;
                        for (var suggestion : suggestions.join().getList()) {
                            if (matches.size() >= 1000) break; // Same native packet cap.
                            var entry = new JsonObject();
                            entry.addProperty("match", suggestion.getText());
                            if (suggestion.getTooltip() == null) entry.add("tooltip", JsonNull.INSTANCE);
                            else {
                                var component = net.minecraft.network.chat.ComponentUtils.fromMessage(suggestion.getTooltip());
                                var tag = net.minecraft.network.chat.ComponentSerialization.CODEC.encodeStart(
                                    level.registryAccess().createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), component).getOrThrow();
                                entry.add("tooltip", ScriptNbt.typed(tag));
                            }
                            size += entry.toString().length();
                            if (size > 65536) throw error("completion_output_too_large");
                            matches.add(entry);
                        }
                        var result = new JsonObject(); result.add("matches", matches);
                        finish("completed", "suggestions", result);
                    } else if (GameAccess.activeNanos() >= suggestionDeadline) finish("timeout", "command_suggestions_timeout", null);
                }
                case "chat" -> finish("completed", "chat_processed", chatAction.apply(args));
                case "wake" -> finish("completed", "awake", hands.wakeBody());
                case "fish" -> {
                    if (ticks == 1) hands.beginFishing();
                    action.addProperty("phase", "waiting_for_bite");
                    if (hands.tickFishing()) finish("completed", "fishing_retrieved", null);
                }
                case "consume" -> {
                    if (ticks == 1) hands.beginConsume();
                    String state = hands.consumptionStatus();
                    action.addProperty("phase", "consuming");
                    if (!state.equals("using")) finish(state.equals("completed") ? "completed" : "failed", "consumption_" + state, null);
                }
                case "release" -> finish("completed", "released", hands.releaseHeld());
                case "dismount" -> {
                    clearVehicleControls();
                    finish("completed", "dismounted", hands.dismountBody());
                }
                case "update_sign" -> {
                    if (!args.has("lines") || !args.get("lines").isJsonArray() || args.getAsJsonArray("lines").size() != 4)
                        throw error("invalid_sign_lines");
                    var lines = new ArrayList<String>();
                    for (var line : args.getAsJsonArray("lines")) {
                        if (!line.isJsonPrimitive() || !line.getAsJsonPrimitive().isString() || line.getAsString().length() > 45)
                            throw error("invalid_sign_line");
                        lines.add(line.getAsString());
                    }
                    finish("completed", "sign_updated", hands.updateSign(BlockPos.containing(position(args)),
                        !args.has("front") || args.get("front").getAsBoolean(), lines));
                }
                case "menu_click" -> {
                    int menuId = integer(args, "menuId", -1), slot = integer(args, "slot", -1), button = integer(args, "button", 0);
                    var click = ContainerInput.valueOf(text(args, "clickType").toUpperCase(Locale.ROOT));
                    finish("completed", "menu_clicked", hands.clickMenu(menuId, menuGeneration(), slot, button, click));
                }
                case "menu_close" -> finish("completed", "menu_closed", hands.closeMenu(integer(args, "menuId", -1), menuGeneration()));
                case "set_settings" -> {
                    String mainHand = mainHandSetting(args);
                    if (mainHand != null) mob.setLeftHanded(mainHand.equals("left"));
                    finish("completed", "settings_updated", null);
                }
                case "select_hotbar" -> {
                    hands.selectHotbar(integer(args, "slot", -1));
                    finish("completed", "hotbar_selected", null);
                }
                case "vehicle_control" -> {
                    requireVehicleController();
                    float left = (float) Math.clamp(number(args, "left"), -1, 1);
                    float forward = (float) Math.clamp(number(args, "forward"), -1, 1);
                    if (mob.getVehicle() instanceof /*? if >=26.3 {*/ AbstractBoat /*?} else {*/ /*Boat*//*?}*/ boat) {
                        controlledBoat = boat;
                        vehicleLeft = left;
                        vehicleForward = forward;
                    } else mountedInput(left, forward);
                    finish("completed", "vehicle_controls_updated", null);
                }
                case "control" -> {
                    String control = text(args, "control");
                    if (args.get("state").getAsBoolean()) heldControls.add(control);
                    else heldControls.remove(control);
                    if (mob.isPassenger() && !(mob.getVehicle() instanceof /*? if >=26.3 {*/ AbstractBoat /*?} else {*/ /*Boat*//*?}*/)) {
                        if (heldControls.contains("sneak")) {
                            clearControls();
                            hands.dismountBody();
                        } else if (!heldControls.isEmpty() || mountedControls != null) applyControls();
                    } else if (heldControls.isEmpty()) clearControls();
                    finish("completed", "control_updated", null);
                }
                case "menu_button" -> finish("completed", "menu_button", hands.menuButton(integer(args, "menuId", -1), menuGeneration(), integer(args, "button", -1)));
                case "anvil_name" -> finish("completed", "anvil_named", hands.renameAnvil(integer(args, "menuId", -1), menuGeneration(), text(args, "name")));
                case "select_trade" -> finish("completed", "trade_selected", hands.selectTrade(integer(args, "menuId", -1), menuGeneration(), integer(args, "index", -1)));
                case "edit_book" -> {
                    if (!args.has("pages") || !args.get("pages").isJsonArray() || args.getAsJsonArray("pages").size() > 100)
                        throw error("invalid_book_pages");
                    var pages = new ArrayList<String>();
                    for (var page : args.getAsJsonArray("pages")) {
                        if (!page.isJsonPrimitive() || !page.getAsJsonPrimitive().isString()) throw error("invalid_book_page");
                        pages.add(page.getAsString());
                    }
                    String title = null;
                    if (args.has("title") && !args.get("title").isJsonNull()) {
                        if (!args.get("title").isJsonPrimitive() || !args.getAsJsonPrimitive("title").isString())
                            throw error("invalid_book_title");
                        title = args.get("title").getAsString();
                    }
                    finish("completed", "book_edited", hands.editBook(integer(args, "menuId", -1), menuGeneration(),
                        integer(args, "slot", -1), text(args, "expectedItemKey"), pages, title));
                }
            }
        } catch (RuntimeException failure) {
            // A body that just died ends its action with the death once it is gone (closeAfterDeath), not with what failed.
            if (!mob.isAlive()) return;
            if (busy()) finish("failed", failure.getMessage(), null);
            else if (releasedTick != mob.level().getServer().getTickCount()) throw failure;
        } finally {
            if (drivesBody() && !travelled) {
                if (creativeFlying) {
                    try { tickCreativeFlight(); }
                    catch (RuntimeException failure) {
                        creativeFlying = false;
                        clearControls();
                        if (stateStream != null) stateStream.fail(failure);
                    }
                } else {
                    if (mob.isSleeping()) clearControls();
                    else if (!heldControls.isEmpty()) applyControls();
                    // Between steps of a walk (a build waiting to land) no key is held, so the body doesn't run or hop on.
                    else { mob.setJumping(false); mob.setXxa(0); mob.setZza(0); }
                    tickVehicleControls();
                    GameAccess.travelFollowingBody(mob, null);
                }
            }
            if (stateStream != null && mob.isAlive()) {
                if (stateStream.open() && frameDue()) {
                    try { stateStream.offer(stateSnapshot.apply(false)); }
                    catch (RuntimeException failure) { stateStream.fail(failure); }
                }
                if (!stateStream.open()) releaseScript();
            }
        }
    }

    private void requireCreativeFlight() {
        if (mob.isFallFlying()) throw error("land_before_creative_flight");
        if (!hands.mode().creative)
            throw error("creative_mode_required");
        if (mob.isSleeping() || mob.isPassenger()) throw error("wake_and_dismount_before_flying");
    }

    // A flying species goes to a tile, or to an entity, by flying there.
    private void flyTo(Vec3 wanted) {
        if (args.has("entity")) {
            if (mob.position().distanceTo(wanted) <= 2.0) finish("completed", "arrived", null);
            else if (flyAfter(wanted)) finish("completed", "arrived", null);
            return;
        }
        flightInRange(wanted);
        var tile = Vec3.atBottomCenterOf(BlockPos.containing(wanted));
        if (flyAlong(() -> new FlightRoute(mob, tile, flightPace(), FlightRoute.Arrival.CELL))) finish("completed", "arrived", null);
    }

    // Flies as near something that moves as there is room, planning again once it has strayed.
    private boolean flyAfter(Vec3 wanted) {
        flightInRange(wanted);
        flight.chase(wanted, 1.5);
        return flyAlong(() -> new FlightRoute(mob, wanted, flightPace(), FlightRoute.Arrival.NEAR));
    }

    // Checked only from the start, as a way round can lead further off on the way.
    private void flightInRange(Vec3 wanted) {
        travelled = true;
        if (!flight.started() && mob.position().distanceToSqr(wanted) > 64 * 64)
            throw error(tooFar(true, 64));
    }

    // A flying body approaches an entity by flying to it.
    private void flyToEntity(Entity target) {
        var wanted = target.position();
        if (!flyAfter(wanted)) return;
        if (!hands.canReach(target, 0)) throw error(String.format(java.util.Locale.ROOT,
            "unreachable: flew as near as there is room, %.1f blocks from %s at %s, still out of reach", mob.position().distanceTo(wanted),
            target.getName().getString(), at(target.blockPosition())));
        face(target.getEyePosition());
        finish("completed", "in_reach", null);
    }

    // One tick of flight along the planned legs; true on arriving.
    private boolean flyAlong(Supplier<FlightRoute> planner) {
        boolean arrived = flight.tick(planner, flightPace());
        action.addProperty("phase", flight.planning() ? "planning" : "flying");
        hands.syncBody();
        return arrived;
    }

    // Whether the body can start a move from where it is: a walker once on the ground, a flyer anywhere.
    // A walker that has just pushed off for a jump still reads as on the ground for that tick, then rises a block.
    private boolean settled() {
        if (flightPace() != null || !(mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.GroundPathNavigation)) return true;
        var moving = moving();
        return moving.onGround() && !(moving.getDeltaMovement().y > 0 && !moving.isInWater() && !moving.isInLava());
    }

    private Mob moving() { return GameAccess.moving(mob); }

    // How the body flies now: in creative flight, or as its flying species does; null while it walks.
    private FlightRoute.Pace flightPace() { return creativeFlying ? FlightRoute.CREATIVE : Gait.flies(mob) ? Gait.flight(mob) : null; }

    /** Between scripts, a body left in creative flight hovers while it may stay up; true while it does. */
    boolean hover(boolean stays) {
        if (!creativeFlying) return false;
        if (!stays || !hands.mode().creative || mob.isSleeping() || mob.isPassenger() || mob.isFallFlying()) {
            creativeFlying = false;
            return false;
        }
        mob.setJumping(false);
        mob.setDeltaMovement(Vec3.ZERO);
        mob.fallDistance = 0;
        return true;
    }

    private void tickCreativeFlight() {
        requireCreativeFlight();
        int forward = (heldControls.contains("forward") ? 1 : 0) - (heldControls.contains("back") ? 1 : 0);
        int left = (heldControls.contains("left") ? 1 : 0) - (heldControls.contains("right") ? 1 : 0);
        int up = (heldControls.contains("jump") ? 1 : 0) - (heldControls.contains("sneak") ? 1 : 0);
        var input = new Vec3(left, up, forward);
        if (input.lengthSqr() > 1) input = input.normalize();
        double yaw = mob.getYRot() * Math.PI / 180;
        var delta = new Vec3(input.x * Math.cos(yaw) - input.z * Math.sin(yaw), input.y,
            input.z * Math.cos(yaw) + input.x * Math.sin(yaw)).scale(heldControls.contains("sprint") ? 0.2 : 0.1);
        Flight.step(mob, delta);
    }

    private static String mainHandSetting(JsonObject request) {
        if (!request.has("settings") || !request.get("settings").isJsonObject()) throw error("invalid_settings");
        var settings = request.getAsJsonObject("settings");
        if (settings.keySet().stream().anyMatch(key -> !key.equals("mainHand"))) throw error("unsupported_setting");
        if (!settings.has("mainHand")) return null;
        var hand = settings.get("mainHand");
        if (!hand.isJsonPrimitive() || !hand.getAsJsonPrimitive().isString()
            || !(hand.getAsString().equals("left") || hand.getAsString().equals("right"))) throw error("invalid_main_hand");
        return hand.getAsString();
    }

    private void requireVehicleController() {
        if (mob.getVehicle() instanceof /*? if >=26.3 {*/ AbstractBoat /*?} else {*/ /*Boat*//*?}*/ boat) {
            if (boat.getFirstPassenger() != mob) throw error("not_vehicle_controller");
        } else {
            hands.syncBody();
            ScriptVehicleControls.requireEligible(mob, hands, mob.getVehicle());
        }
    }

    private void mountedInput(float left, float forward) {
        requireVehicleController();
        if (mountedControls != null && !mountedControls.matches(mob.getVehicle())) {
            clearControls();
            throw error("vehicle_control_ownership_changed");
        }
        if (mountedControls == null) mountedControls = new ScriptVehicleControls(this, mob.getVehicle(), scriptId);
        mountedControls.input(left, forward, heldControls.contains("jump"), heldControls.contains("sprint"));
    }

    boolean vehicleLeaseActive(String lease) {
        expireScript();
        return lease != null && controlsScript(lease);
    }

    void failVehicleControls(RuntimeException failure) {
        try { clearControls(); }
        finally { if (stateStream != null) stateStream.fail(failure); }
    }

    private void tickVehicleControls() {
        if (mountedControls != null) mountedControls.poll();
        var boat = controlledBoat;
        if (boat == null) return;
        if (boat.isRemoved() || mob.getVehicle() != boat || boat.getFirstPassenger() != mob) {
            clearVehicleControls();
            return;
        }
        boat.setInput(vehicleLeft > 0, vehicleLeft < 0, vehicleForward > 0, vehicleForward < 0);
        // Vanilla performs this in the controlling player's client tick. Our
        // native rider has no client, so apply input once before the next move.
        boat.controlBoat();
        var projected = boat.getBoundingBox().expandTowards(boat.getDeltaMovement()).inflate(0.1);
        var level = (ServerLevel) mob.level();
        if (!level.hasChunksAt(BlockPos.containing(projected.minX, projected.minY, projected.minZ),
                BlockPos.containing(projected.maxX, projected.maxY, projected.maxZ))
            || !level.getWorldBorder().isWithinBounds(projected)) {
            // Stop at the execution boundary without moving or snapping position.
            boat.setDeltaMovement(0, boat.getDeltaMovement().y, 0);
            clearVehicleControls();
            if (stateStream != null) stateStream.fail(error("vehicle_execution_boundary"));
        }
    }

    private void clearVehicleControls() {
        if (mountedControls != null) {
            var previous = mountedControls;
            mountedControls = null;
            previous.close();
        }
        if (controlledBoat != null && controlledBoat.getFirstPassenger() == mob) {
            controlledBoat.setInput(false, false, false, false);
            controlledBoat.setPaddleState(false, false);
        }
        controlledBoat = null;
        vehicleLeft = vehicleForward = 0;
    }

    private void applyControls() {
        if (mob.getVehicle() instanceof /*? if >=26.3 {*/ AbstractBoat /*?} else {*/ /*Boat*//*?}*/ boat && boat.getFirstPassenger() == mob) {
            controlledBoat = boat;
            vehicleLeft = (heldControls.contains("left") ? 1 : 0) - (heldControls.contains("right") ? 1 : 0);
            vehicleForward = (heldControls.contains("forward") ? 1 : 0) - (heldControls.contains("back") ? 1 : 0);
            return;
        }
        if (mob.isPassenger()) {
            try {
                mountedInput((heldControls.contains("left") ? 1 : 0) - (heldControls.contains("right") ? 1 : 0),
                    (heldControls.contains("forward") ? 1 : 0) - (heldControls.contains("back") ? 1 : 0));
            } catch (RuntimeException failure) { failVehicleControls(failure); }
            return;
        }
        if (mountedControls != null) { failVehicleControls(error("vehicle_control_ownership_changed")); return; }
        mob.setSprinting(heldControls.contains("sprint"));
        mob.setShiftKeyDown(heldControls.contains("sneak"));
        double pace = heldControls.contains("sprint") ? Gait.SPRINT : Gait.travel(mob);
        if (heldControls.contains("sneak")) pace *= 0.3;
        float speed = Gait.speed(mob, pace);
        int forward = (heldControls.contains("forward") ? 1 : 0) - (heldControls.contains("back") ? 1 : 0);
        int strafe = (heldControls.contains("left") ? 1 : 0) - (heldControls.contains("right") ? 1 : 0);
        float scale = forward != 0 && strafe != 0 ? 0.70710677F : 1;
        mob.setSpeed(speed);
        mob.setZza(forward * speed * scale);
        mob.setXxa(strafe * speed * scale);
        mob.setYya(0);
        // Normal LivingEntity.aiStep owns jump timing, fluid impulses and the
        // repeat delay even for a NoAI body. Post-tick travel still runs once.
        mob.setJumping(heldControls.contains("jump"));
    }

    private void stopMotion() {
        var velocity = mob.getDeltaMovement();
        GameAccess.stopFollowingMotion(mob);
        // Preserve native gliding momentum while a script controls the body.
        // And what the item it is using just did to it: a Riptide trident's launch.
        if (scripted() && (mob.isFallFlying() || "elytra_fly".equals(kind) && !mob.onGround()) || busy() && ("use".equals(kind) || "release".equals(kind)))
            mob.setDeltaMovement(velocity);
    }

    private void stopElytraFlight() {
        if (ownsElytraFlight) mob.setSharedFlag(7, false);
        ownsElytraFlight = false;
    }

    private void clearControls() {
        clearVehicleControls();
        heldControls.clear();
        mob.setSprinting(false);
        mob.setShiftKeyDown(false);
        mob.setJumping(false);
        mob.setXxa(0); mob.setYya(0); mob.setZza(0);
    }

    private BlockPos checkedBlockTarget() {
        var pos = BlockPos.containing(position(args));
        if (!((ServerLevel) mob.level()).hasChunkAt(pos)) throw error("target_chunk_unloaded");
        return pos;
    }

    private Direction blockFace() {
        Direction face = Direction.byName(args.has("face") ? text(args, "face") : "up");
        if (face == null) throw error("invalid_face");
        return face;
    }

    private Entity entity() {
        String id = text(args, "entity");
        if (id.equals("player")) {
            var owner = player.get();
            if (owner != null && owner.level() == mob.level()) return owner;
            throw error("player_unavailable_in_dimension");
        }
        var entity = ((ServerLevel) mob.level()).getEntity(UUID.fromString(id));
        if (entity == null || !entity.isAlive()) throw error("entity_missing_or_unloaded");
        return entity;
    }
    private Vec3 target() { return args.has("entity") ? (kind.equals("look") ? entity().getEyePosition() : entity().position()) : position(args); }

    private boolean ignoreLook() { return args.has("forceLook") && args.get("forceLook").isJsonPrimitive()
        && args.get("forceLook").getAsString().equals("ignore"); }

    private static Vec3 point(JsonObject value) { return new Vec3(number(value, "x"), number(value, "y"), number(value, "z")); }

    private boolean lookAngles() {
        double yawRadians = number(args, "yaw"), pitchRadians = number(args, "pitch");
        if (Math.abs(pitchRadians) > Math.PI / 2) throw error("invalid_pitch");
        float yaw = Mth.wrapDegrees((float) (180 - Math.toDegrees(yawRadians)));
        float pitch = (float) -Math.toDegrees(pitchRadians);
        // A normal look rotates at most 30 degrees per native tick. Forced looks
        // update the same real body orientation immediately, as does a rider's:
        // a boat turns its rider with it each tick and keeps the view within
        // 105 degrees of its bow (AgentBoatLookMixin), so a gradual turn would
        // never arrive.
        boolean force = args.has("force") && args.get("force").getAsBoolean() || mob.isPassenger();
        float dy = Mth.wrapDegrees(yaw - mob.getYRot()), dp = pitch - mob.getXRot();
        boolean done = force || (Math.abs(dy) <= 30 && Math.abs(dp) <= 30);
        float nextYaw = done ? yaw : mob.getYRot() + Math.clamp(dy, -30, 30);
        float nextPitch = done ? pitch : mob.getXRot() + Math.clamp(dp, -30, 30);
        mob.setYRot(nextYaw); mob.setYHeadRot(nextYaw); mob.setYBodyRot(nextYaw); mob.setXRot(nextPitch);
        hands.syncBody();
        return done;
    }

    private void face(Vec3 target) {
        Flight.face(mob, target);
        hands.syncBody();
    }

    private void navigate(Vec3 target) { navigate(target, 0); }

    // Accuracy 1 is for a chase: a creature can stand where the body can't.
    private void navigate(Vec3 target, int accuracy) {
        var level = (ServerLevel) mob.level();
        // A mount walks the path itself, as for a player it rides; its rider only plans and sets the pace.
        var moving = moving();
        boolean riding = moving != mob;
        if (mob.isPassenger() && !riding) throw error("dismount_before_navigation");
        if (mob.position().distanceToSqr(target) > 64 * 64) throw error(tooFar(false, 64));
        var pos = BlockPos.containing(target);
        // A new walk, or one after a pause (a build placing between walks), is judged afresh. A chase's goal moves.
        if (ticks != walkedAt + 1 || accuracy == 0 && !pos.equals(walkingTo)) { windowTicks = 0; windowStart = mob.position(); }
        walkedAt = ticks;
        walkingTo = pos;
        // A body in the air plans once it lands, since a path planned mid-step starts in the air. Until then it steers
        // along the path it has, as a mob does, or with none just falls; one in water or lava swims from where it is.
        boolean airborne = mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.GroundPathNavigation
            && !moving.onGround() && !moving.isInWater() && !moving.isInLava();
        if (airborne && mob.getNavigation().isDone()) {
            GameAccess.stopInPlace(mob);
            travelled = true;
            GameAccess.travelFollowingBody(mob, null);
            action.addProperty("phase","landing");
            checkProgress(null);
            return;
        }
        if (!level.hasChunkAt(pos) || !level.getWorldBorder().isWithinBounds(pos)) throw error("target_unloaded_or_outside_world");
        if (!level.isPositionEntityTicking(pos)) throw error("target_outside_simulated_chunks");
        if (!airborne && (ticks == 1 || ticks % 10 == 0 || mob.getNavigation().isDone())) {
            // The convenience moveTo overload accepts a neighboring tile (accuracy 1).
            // Coordinate goals need the actual target tile before our arrival check.
            // Use the physical tool's range rather than this mob species' follow range.
            var path = plan(pos, accuracy);
            // A path ending on the target reaches it, though some species' pathfinders (bees beside water) say not.
            // Navigation keeps a path it already has; once walked to its end, the body is there.
            // A chase walks as close as it can get, and gives up only when that is where the body already stands.
            var end = path == null ? null : path.getEndNode();
            boolean reaches = path != null && (path.canReach() || end != null && (end.asBlockPos().equals(pos) || accuracy > 0 && !end.asBlockPos().equals(moving.blockPosition())));
            boolean found = reaches && (mob.getNavigation().moveTo(path, 1.0) || mob.getNavigation().isDone());
            // What the body takes the goal for: null in ground it hasn't seen, where the error doesn't say what is there.
            var there = found ? null : new GroundSight.Reading(level, groundSight()).at(pos);
            if (!found) throw error(unreachable(there == null ? "no walking path to " + at(pos) : switch (net.minecraft.world.level.pathfinder.WalkNodeEvaluator.getPathTypeStatic(mob, pos)) {
                case OPEN -> "nothing to stand on at " + at(pos);
                case POWDER_SNOW, ON_TOP_OF_POWDER_SNOW -> net.minecraft.world.level.block.PowderSnowBlock.canEntityWalkOnPowderSnow(mob)
                    ? "no walking path to " + at(pos) : at(pos) + " is powder snow, which holds you up only in leather boots";
                case BLOCKED -> at(pos) + " is " + net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(there.getBlock()).getPath() + ", which isn't walkable";
                default -> "no walking path to " + at(pos) + (planTooLong ? " within the " + WALK_LENGTH + " blocks a walk goes" : "");
            }, pos, path));
        }
        var path = mob.getNavigation().getPath();
        if (path != null && !path.isDone() && !level.hasChunkAt(path.getNextNodePos())) throw error("path_enters_unloaded_chunk");
        if (path != null && !path.isDone() && !level.isPositionEntityTicking(path.getNextNodePos())) throw error("path_leaves_simulated_chunks");
        mob.getLookControl().setLookAt(target.x,target.y,target.z,30,30);
        // A mount gallops, slowing to its travel pace over the last few blocks so it stops where it means to.
        double pace = Gait.travel(moving);
        if (riding) pace += (Gait.gallop(moving) - pace) * Math.clamp((moving.position().distanceTo(target) - 2) / 4, 0, 1);
        GameAccess.steer(mob, pace);
        // A mount takes its own steps up; it climbs no ladders.
        if (!riding) climb();
        travelled = true;
        GameAccess.travelFollowingBody(mob, null);
        action.addProperty("phase", "approaching");
        action.add("position", Observations.position(mob.position()));
        checkProgress(path);
    }

    /**
     * The moves a mob's own controls don't make, as a player makes them. On a ladder, vines or scaffolding the body holds jump
     * while its next step is above it; going down it lets go and slides, sneaking through scaffolding. It jumps onto honey,
     * which the pathfinder has it walk into as though it were low, and steers a drop to where it means to land.
     */
    private void climb() {
        var path = mob.getNavigation().getPath();
        var next = path == null || path.isDone() ? null : path.getNextNodePos();
        var level = mob.level();
        var feet = mob.blockPosition();
        boolean down = next != null && next.getY() < feet.getY() && (level.getBlockState(feet).is(net.minecraft.world.level.block.Blocks.SCAFFOLDING)
            || next.getX() == feet.getX() && next.getZ() == feet.getZ() && level.getBlockState(feet.below()).is(net.minecraft.world.level.block.Blocks.SCAFFOLDING));
        if (down != descending) mob.setShiftKeyDown(descending = down);
        if (next == null) return;
        // Climbing, a step in its own column is passed once the body is half a block above it.
        boolean column = next.getX() == feet.getX() && next.getZ() == feet.getZ(), climbing = mob.onClimbable();
        if (climbing && (next.getY() > mob.getY() || column && !mob.onGround() && mob.getY() < next.getY() + 0.5)) mob.setJumping(true);
        if (mob.onGround()) {
            var shape = level.getBlockState(next).getCollisionShape(level, next, net.minecraft.world.phys.shapes.CollisionContext.of(mob));
            double top = shape.isEmpty() ? 0 : shape.max(Direction.Axis.Y);
            if (top < 1 && next.getY() + top > mob.getY() + mob.maxUpStep()) mob.setJumping(true);
            // Stepping off onto a ladder, vines or an open hatch below, it heads straight for it rather than turn in an arc and
            // miss, and slows down over it, since a wide body only just fits beside a ladder.
            var below = level.getBlockState(next);
            if (next.getY() < feet.getY() && (below.is(net.minecraft.tags.BlockTags.CLIMBABLE) || ladder(below)))
                mob.setZza(mob.zza * (float) Math.min(1, 4 * turnTo(next)));
            // A drop it couldn't take onto plain ground counts on what it lands on (slime, hay, water), so it edges off.
            // Bouncing on slime, it lands back on it until the bounces are small, rather than fall off one.
            boolean bounces = mob.getBlockStateOn().is(net.minecraft.world.level.block.Blocks.SLIME_BLOCK) && mob.getDeltaMovement().y > 0.1;
            landing = next.getY() < feet.getY() - 1 ? next : bounces ? feet : null;
            if (landing != null && feet.getY() - next.getY() > dropAllowance()) mob.setZza(mob.zza * 0.2f);
            return;
        }
        // Off the ground its own controls keep the way it faced when it left the ground. Climbing or falling straight,
        // or sliding down to where it steps off, it keeps to the middle of its column rather than drift off a ladder's side
        // or push into a wall, which climbs; on a ladder it otherwise faces its next step, and dropping it steers for where
        // it means to land.
        boolean hold = column && (climbing || next.getY() != feet.getY()) || climbing && mob.getY() > next.getY() + 0.5;
        if (hold || !climbing && landing != null) {
            if (turnTo(hold ? feet : landing) < 0.1) { mob.setZza(0); mob.setXxa(0); }
        } else if (climbing) turnTo(next);
    }

    // Whether it is a ladder, or an open hatch, which is as thick and climbs as one.
    private static boolean ladder(BlockState state) {
        return state.getBlock() instanceof net.minecraft.world.level.block.LadderBlock
            || state.getBlock() instanceof net.minecraft.world.level.block.TrapDoorBlock && state.getValue(net.minecraft.world.level.block.TrapDoorBlock.OPEN);
    }

    // Turns the body's walking toward the middle of a cell, and says how far away that is across. In a ladder's cell it is
    // the middle of the room beside the ladder, half its thickness (3/16) off: a wide body heading for the cell's own middle
    // would push into the ladder, which climbs.
    private double turnTo(BlockPos cell) {
        var state = mob.level().getBlockState(cell);
        var middle = Vec3.atBottomCenterOf(cell);
        if (ladder(state)) middle = middle.relative(state.getValue(net.minecraft.world.level.block.HorizontalDirectionalBlock.FACING), 3 / 32.0);
        var to = middle.subtract(mob.position());
        mob.setYRot((float) Math.toDegrees(Math.atan2(to.z, to.x)) - 90);
        return to.horizontalDistance();
    }

    // A walk that gets nowhere in five seconds, standing still, hopping in place or caught in the air, is stuck.
    // A hop rises 1.25 blocks.
    private void checkProgress(net.minecraft.world.level.pathfinder.Path path) {
        if (++windowTicks < 100) return;
        var moved = mob.position().subtract(windowStart);
        if (moved.horizontalDistance() < 1 && Math.abs(moved.y) < 1.5) throw error(stuck(path));
        windowTicks = 0;
        windowStart = mob.position();
    }

    // Where the body is stuck, where it was stepping next, and the block in the way of that step if there is one.
    private String stuck(net.minecraft.world.level.pathfinder.Path path) {
        var level = mob.level();
        var text = "stuck at " + at(mob.blockPosition())
            + (mob.isInWater() ? " in water" : mob.isInLava() ? " in lava" : path == null && !mob.onGround() ? " in the air, held up by something" : "");
        if (path == null || path.isDone()) return text;
        var next = path.getNextNodePos();
        text += ", stepping to " + at(next);
        var toward = Vec3.atBottomCenterOf(next).subtract(mob.position()).multiply(1, 0, 1);
        if (toward.lengthSqr() < 1e-4) return text;
        // The body's box a little way along the step, raised onto the next cell when that is higher.
        var box = mob.getBoundingBox().move(toward.normalize().scale(0.3)).move(0, Math.max(0, next.getY() - mob.getY()), 0);
        for (var cell : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
            var state = level.getBlockState(cell);
            if (state.getCollisionShape(level, cell).move(cell.getX(), cell.getY(), cell.getZ()).toAabbs().stream().anyMatch(box::intersects))
                return text + ": " + Building.name(state.getBlock()) + " at " + at(cell) + " is in the way";
        }
        for (var entity : level.getEntities(mob, box, entity -> entity.isAlive() && (entity.canBeCollidedWith(/*? if >=1.21.6 {*/ mob /*?}*/) || entity.isPushable())))
            return text + ": " + entity.getName().getString() + " is in the way";
        return text;
    }

    /**
     * Whether the body's player is online with operator permissions, as vanilla requires of a player for game master
     * blocks and operator-only block data. In singleplayer that is with cheats on.
     */
    private boolean operator() {
        var owner = hands.owner() == null ? null : mob.level().getServer().getPlayerList().getPlayer(hands.owner());
        return owner != null && Compat.gamemaster(owner);
    }

    /** A plan from a schematic file's bytes, a capture or a block list. GameAccess reads a queued call's file off the server thread. */
    Schematic plan(JsonObject args) {
        requireSchematicRoom();
        var level = (ServerLevel) mob.level();
        var blocks = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
        if (args.has("base64")) return Schematic.read(java.util.Base64.getDecoder().decode(args.get("base64").getAsString()), blocks,
            level.getServer().getFixerUpper(), PLAN_LIMIT);
        if (args.has("from")) return Schematic.capture(level, corner(args.getAsJsonObject("from")), corner(args.getAsJsonObject("to")), groundSight());
        var cells = new ArrayList<Schematic.Cell>();
        for (var value : args.getAsJsonArray("blocks")) {
            var row = value.getAsJsonArray();
            cells.add(new Schematic.Cell(row.get(0).getAsInt(), row.get(1).getAsInt(), row.get(2).getAsInt(), row.get(3).getAsString()));
        }
        return Schematic.of(cells, blocks);
    }

    /** The most a schematic file may unpack to, for every player. A guest's file itself comes within Link's message cap. */
    static final long PLAN_LIMIT = 256L * 1024 * 1024;

    void requireSchematicRoom() {
        if (schematics.size() >= 8 && listPlans.isEmpty()) throw error("too_many_schematics_loaded_8: a script keeps every schematic it loads"
            + " until it ends and holds 8 at most (block lists you build make room by dropping the oldest list). Carry on in a new script");
    }

    /** Keeps a loaded plan for this script, until it ends: its id and summary. */
    JsonObject keep(Schematic plan, boolean list) {
        requireSchematicRoom();
        String dropped = null;
        if (schematics.size() >= 8) {
            dropped = listPlans.iterator().next();
            listPlans.remove(dropped);
            schematics.remove(dropped);
        }
        var id = UUID.randomUUID().toString();
        schematics.put(id, plan);
        if (list) listPlans.add(id);
        var result = Building.summary(plan);
        result.addProperty("id", id);
        // The plugin loads a dropped list again when the script next uses it.
        if (dropped != null) result.addProperty("dropped", dropped);
        return result;
    }

    /** About how much memory this script's plans take. */
    long planBytes() { return schematics.values().stream().mapToLong(Schematic::bytes).sum(); }

    private static BlockPos corner(JsonObject point) {
        return BlockPos.containing(point.get("x").getAsDouble(), point.get("y").getAsDouble(), point.get("z").getAsDouble());
    }

    /** A loaded plan as a vanilla structure file. */
    JsonObject schematicFile(JsonObject args) {
        var plan = schematics.get(text(args, "schematic"));
        if (plan == null) throw error("schematic_not_loaded");
        var result = new JsonObject();
        result.addProperty("base64", java.util.Base64.getEncoder().encodeToString(plan.write()));
        return result;
    }

    /** The plan a camera picture shows alone, turned and mirrored, with its lowest corner at 0,0,0; null for none. */
    CameraCapture.Plan cameraPlan(JsonObject args) {
        if (!args.has("plan") || args.get("plan").isJsonNull()) return null;
        var target = args.getAsJsonObject("plan").deepCopy();
        var plan = schematics.get(text(target, "schematic"));
        if (plan == null) throw error("schematic_not_loaded");
        target.add("origin", Observations.position(Vec3.ZERO));
        return new CameraCapture.Plan(plan, placement(target));
    }

    /** A loaded plan compared with the world where the target places it. */
    JsonObject diff(JsonObject args) {
        var plan = schematics.get(text(args, "schematic"));
        if (plan == null) throw error("schematic_not_loaded");
        return Building.diff((ServerLevel) mob.level(), plan, placement(args), booleanOption(args, "ignoreAir"), hands.getInventory(), groundSight());
    }

    private static Schematic.Placement placement(JsonObject args) {
        var origin = args.getAsJsonObject("origin");
        var rotation = switch (args.has("rotation") ? args.get("rotation").getAsInt() : 0) {
            case 0 -> net.minecraft.world.level.block.Rotation.NONE;
            case 90 -> net.minecraft.world.level.block.Rotation.CLOCKWISE_90;
            case 180 -> net.minecraft.world.level.block.Rotation.CLOCKWISE_180;
            case 270 -> net.minecraft.world.level.block.Rotation.COUNTERCLOCKWISE_90;
            default -> throw error("rotation_must_be_0_90_180_or_270");
        };
        var mirror = switch (args.has("mirror") ? args.get("mirror").getAsString() : "") {
            case "" -> net.minecraft.world.level.block.Mirror.NONE;
            case "x" -> net.minecraft.world.level.block.Mirror.FRONT_BACK;
            case "z" -> net.minecraft.world.level.block.Mirror.LEFT_RIGHT;
            default -> throw error("mirror_must_be_x_or_z");
        };
        return new Schematic.Placement(new BlockPos(origin.get("x").getAsInt(), origin.get("y").getAsInt(), origin.get("z").getAsInt()), rotation, mirror);
    }

    /** The body's own pathfinder asked for a path to goal, as moveTo would, without moving. */
    JsonObject findPath(JsonObject args) {
        var goal = BlockPos.containing(position(args));
        // Vanilla keeps the last planned target in the navigation, which a running action relies on.
        if (busy()) throw error("await_or_stop_the_current_action_first");
        // A goal out of loaded ground still gets the route toward it as far as the ground is loaded.
        if (mob.level().isOutsideBuildHeight(goal) || !mob.level().getWorldBorder().isWithinBounds(goal)) throw error("target_outside_world");
        var pace = flightPace();
        if (pace != null) {
            if (!mob.level().hasChunkAt(goal)) throw error("target_unloaded");
            // Plan to where flyTo or moveTo would go: the exact point, or the requested tile.
            // Answered within one tick: a search that needs longer reports how far it got.
            var route = creativeFlying ? new FlightRoute(mob, position(args), pace, FlightRoute.Arrival.EXACT)
                : new FlightRoute(mob, Vec3.atBottomCenterOf(goal), pace, FlightRoute.Arrival.CELL);
            var plan = route.search(20_000_000);
            if (plan == null) plan = route.unfinished();
            var points = new com.google.gson.JsonArray();
            for (var point : plan.waypoints()) points.add(Observations.position(point));
            var result = new JsonObject();
            result.addProperty("status", plan.reached() ? "success" : plan.waypoints().isEmpty() ? "noPath" : "partial");
            result.add("path", points);
            result.add("end", Observations.position(plan.end()));
            result.addProperty("distance", plan.end().distanceTo(position(args)));
            return result;
        }
        var moving = moving();
        if (mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.GroundPathNavigation && !moving.onGround() && !moving.isInLiquid())
            throw error("not_on_ground: you are in the air at " + at(moving.blockPosition()) + ", falling, jumping or bobbing on water; a walking path starts from where you stand, so wait until you land or are in the water");
        var path = plan(goal, 0);
        var cells = new com.google.gson.JsonArray();
        if (path != null) for (int i = 0; i < path.getNodeCount(); i++) cells.add(cell(path.getNodePos(i)));
        var end = path == null || path.getNodeCount() == 0 ? moving.blockPosition() : path.getEndNode().asBlockPos();
        var result = new JsonObject();
        result.addProperty("status", path == null || path.getNodeCount() == 0 ? "noPath" : path.canReach() ? "success" : "partial");
        result.add("path", cells);
        result.add("end", cell(end));
        result.addProperty("distance", Math.sqrt(end.distSqr(goal)));
        return result;
    }

    private static JsonObject cell(BlockPos pos) {
        var cell = new JsonObject();
        cell.addProperty("x", pos.getX()); cell.addProperty("y", pos.getY()); cell.addProperty("z", pos.getZ());
        return cell;
    }

    // Walk until the block is within reach and one of its faces is in view, as a player steps up to a block to use it.
    // With a face, that face must be in view and the body stays out of the cell in front of it, ready to place there.
    private void approach() {
        if (args.has("entity")) { approachEntity(); return; }
        var pos = checkedBlockTarget();
        Direction face = args.has("face") ? blockFace() : null;
        var pace = flightPace();
        // Walkers finish on the ground: a body still stepping or falling would lose sight of the block.
        boolean settled = settled();
        if (settled && inReach(pos, face)) { finish("completed", "in_reach", null); return; }
        if (pace != null) { approachByAir(pos, face, pace); return; }
        // Close to the edge, step there directly: a hop or a stride could carry the body over it.
        if (edgeFace != null && settled && (standsAt(approachCell) || Math.abs(mob.getY() - approachCell.getY()) < 0.5
            && edgeSpot(pos, edgeFace).subtract(mob.position()).horizontalDistance() < 1.5)) { stepToEdge(pos, edgeFace); return; }
        if (approachCell != null && standsAt(approachCell) && settled) {
            // The prediction from this cell was wrong (a partial block or an entity); try another.
            approachRejected.add(approachCell);
            approachCell = null;
        }
        // Choose where to go from the ground: from mid-hop, paths start in the air.
        if (approachCell == null && !settled) return;
        if (approachCell == null) {
            try {
                if (approachRejected.size() >= 4) throw error(unreachable("you reached several spots near " + at(pos) + " but none had it in view", pos, null));
                // Against the side of a block it can walk onto, the body steps to that block's edge, as a player
                // bridges, rather than climbing down to reach it from below.
                if (!mob.isPassenger() && canStepToEdge(pos, face)) { approachCell = pos.above(); edgeFace = face; }
                else approachCell = approachSpot(pos, face);
            } catch (RuntimeException noWalk) {
                // A creative body takes off when it can't walk there, as a player would.
                if (!hands.mode().creative || mob.isPassenger()) throw noWalk;
                requireCreativeFlight();
                creativeFlying = true;
                mob.getNavigation().stop();
                approachByAir(pos, face, FlightRoute.CREATIVE);
                return;
            }
        }
        navigate(Vec3.atBottomCenterOf(approachCell));
    }

    // Runs a creature or item down until it is close enough to hit or use, planning again as it moves, as a mob chases.
    private void approachEntity() {
        var target = entity();
        var pace = flightPace();
        // A block inside reach, so a creature that moves a little is still in reach for what comes next.
        // A flyer circles what it follows rather than closing in.
        if (hands.canReach(target, 1) || pace != null && mob.position().distanceTo(target.position()) <= 2.0) {
            mob.getNavigation().stop();
            face(target.getEyePosition());
            finish("completed", "in_reach", null);
        } else if (pace != null) flyToEntity(target);
        else {
            try { navigate(target.position(), 1); }
            catch (RuntimeException noWalk) {
                // A creative body takes off when it can't walk there, as a player would.
                if (!hands.mode().creative || mob.isPassenger()) throw noWalk;
                requireCreativeFlight();
                creativeFlying = true;
                mob.getNavigation().stop();
                flyToEntity(target);
            }
        }
    }

    // Places ready cells within reach, one every few ticks, and moves on to the nearest ready cell when none are. On foot it
    // builds all a walk gets to first, then towers up for the rest, and stays up, walking on what it built, while there is more to do there.
    private void build() {
        if (buildJob == null) {
            var plan = schematics.get(text(args, "schematic"));
            if (plan == null) throw error("schematic_not_loaded");
            var clear = switch (args.has("clear") ? text(args, "clear") : "replaceable") {
                case "none" -> Building.Clear.NONE;
                case "replaceable" -> Building.Clear.REPLACEABLE;
                case "all" -> Building.Clear.ALL;
                default -> throw error("clear_must_be_none_replaceable_or_all");
            };
            buildJob = new Building.Job((ServerLevel) mob.level(), plan, placement(args), booleanOption(args, "ignoreAir"), clear, hands, operator());
            // A tower left from an earlier build is only dug back down.
            towerBase = null; towerFor = null; towerDig = null; towerSettle = 0;
            towerDown = !tower.isEmpty(); towerLost = false; towerLeft = null;
            if (hands.mode().commands) { finish("completed", "built", buildJob.writeAll()); return; }
            // Creative bodies build from the air, as players do.
            if (hands.mode().creative && !creativeFlying) { requireCreativeFlight(); creativeFlying = true; mob.getNavigation().stop(); }
        }
        boolean survival = !hands.mode().creative;
        tower.removeIf(cell -> mob.level().getBlockState(cell) != towerBlock);
        // Stop before the action's time limit, leaving time to get back to a tower and take it down; running it again carries on.
        int back = tower.isEmpty() ? 0 : 40 + 25 * tower.size() + 8 * (int) Math.sqrt(tower.getLast().distSqr(mob.blockPosition()));
        boolean late = ticks > 1100 - back;
        if (late && tower.isEmpty() || ticks > 1190) { finish("completed", "built", built("time")); return; }
        // The cell a tower went up for is then left for the next build, not out of reach.
        if (late) { towerDown = true; towerFor = null; }
        var pace = flightPace();
        double range = hands.blockInteractionRange();
        hands.syncBody();
        boolean place = ticks % (hands.mode().creative ? 2 : 4) == 0;
        var ready = towerBase == null && !late && settled() ? buildJob.inReach(mob.getEyePosition(), range, onTower()) : null;
        if (ready != null) {
            face(buildJob.aim(mob.getEyePosition(), ready, range));
            if (place) { buildJob.place(ready); Compat.swing(mob, InteractionHand.MAIN_HAND); }
            buildTarget = null;
            resetMovement();
            if (buildJob.finished() && tower.isEmpty()) finish("completed", "built", built(null));
            return;
        }
        if (towerBase != null) { climbTower(); return; }
        if (towerDown) { digTower(); return; }
        // Then gather the tower's blocks where they fell, before moving on.
        if (towerSettle > 0) { towerSettle--; hands.pickup(2); return; }
        if (buildTarget == null) {
            // Land before planning the next move; paths start from the ground, or from afloat, where a body never lands. A walk
            // under way keeps steering through its jumps, or one up out of a hole would rise and fall back in.
            if (survival && !settled() && !mob.isInLiquid()) return;
            buildTarget = buildJob.next(mob.blockPosition(), pace != null);
            if (buildTarget == null) {
                if (!tower.isEmpty()) towerDown = true;
                else if (!buildJob.retry()) finish("completed", "built", built(null));
                return;
            }
            resetMovement();
            var why = buildJob.whyNoWalk(buildTarget);
            if (why != null) { goUp(buildTarget, range, why); buildTarget = null; return; }
        }
        try {
            // Arriving without it in reach means the spot was misjudged; give the cell up.
            if (reachToBuild(buildTarget, pace, range)) {
                buildJob.unreachable(buildTarget, buildJob.inTheWay(mob.getBoundingBox()) ? "you couldn't step clear of the cells you fill" : "arrived without it in reach and in view");
                buildTarget = null;
            }
        } catch (RuntimeException unreachable) {
            // Out of reach of a walk: it waits for a tower.
            if (survival && pace == null) buildJob.noWalk(buildTarget, whyNot(unreachable));
            else buildJob.unreachable(buildTarget, whyNot(unreachable));
            buildTarget = null;
            resetMovement();
        }
    }

    private static String whyNot(RuntimeException refusal) {
        return Objects.requireNonNullElse(refusal.getMessage(), "no way there").replaceFirst("^unreachable: ", "");
    }

    // The build's result, saying so when it left a tower standing, or is done with a body on foot shut inside it.
    private JsonObject built(String stopped) {
        var result = buildJob.result(stopped, groundSight());
        if (result.get("stopped").getAsString().equals("done") && !hands.mode().creative && flightPace() == null && shutIn())
            result.addProperty("note", "the build is done, and no walk leads out from where you stand");
        else if (towerLeft != null) result.addProperty("note", towerLeft);
        return result;
    }

    // Whether a body on foot inside the plan's bounds has no walk out of them: to none of its four sides, from the ground
    // under the plan to its top layer, can a walk be planned to the nearest spot to stand just beyond it.
    private boolean shutIn() {
        var box = buildJob.bounds();
        var at = mob.blockPosition();
        if (!box.isInside(at)) return false;
        // Worked out once while the body stays put and the build places nothing.
        if (shutIn != null && shutIn.job() == buildJob && shutIn.at().equals(at) && shutIn.placed() == buildJob.placed()) return shutIn.answer();
        boolean answer = walledIn(box, at);
        shutIn = new ShutIn(buildJob, at, buildJob.placed(), answer);
        return answer;
    }

    private record ShutIn(Building.Job job, BlockPos at, int placed, boolean answer) {}
    private ShutIn shutIn;

    private boolean walledIn(net.minecraft.world.level.levelgen.structure.BoundingBox box, BlockPos at) {
        boolean anySpot = false;
        for (var side : Direction.Plane.HORIZONTAL) {
            // The column of cells one step beyond this side.
            int x0 = side == Direction.EAST ? box.maxX() + 1 : side == Direction.WEST ? box.minX() - 1 : box.minX();
            int x1 = side == Direction.EAST ? box.maxX() + 1 : side == Direction.WEST ? box.minX() - 1 : box.maxX();
            int z0 = side == Direction.SOUTH ? box.maxZ() + 1 : side == Direction.NORTH ? box.minZ() - 1 : box.minZ();
            int z1 = side == Direction.SOUTH ? box.maxZ() + 1 : side == Direction.NORTH ? box.minZ() - 1 : box.maxZ();
            BlockPos nearest = null;
            for (var cell : BlockPos.betweenClosed(x0, box.minY() - 1, z0, x1, box.maxY(), z1))
                if ((nearest == null || cell.distSqr(at) < nearest.distSqr(at)) && mob.level().hasChunkAt(cell)
                    && standable(cell)) nearest = cell.immutable();
            if (nearest == null) continue;
            anySpot = true;
            var path = plan(nearest, 0);
            if (path != null && path.canReach()) return false;
        }
        return anySpot;
    }

    private static final int TOWER_MAX = 12;

    // Whether the body stands on top of its tower.
    private boolean onTower() { return !tower.isEmpty() && standsAt(tower.getLast().above()); }

    // For a cell no walk gets to: starts a tower, or raises the one the body is on to get at more, or else takes it down.
    private void goUp(BlockPos cell, double range, String why) {
        if (!tower.isEmpty()) {
            int height = onTower() ? raisedHeight(tower.getFirst(), range) : 0;
            if (height == 0 || !timeFor(height)) { towerDown = true; return; }
            towerBase = tower.getFirst();
            towerGoal = height;
            return;
        }
        why = startTower(cell, range, why);
        if (why == null) {
            if (!timeFor(towerGoal)) { towerBase = null; finish("completed", "built", built("time")); }
            return;
        }
        // A body the build has shut in can't get to a spot for one.
        buildJob.unreachable(cell, shutIn() ? "no walk leads out from where you stand" : why);
        // With no tower to wait for, a walk is tried for each of the others.
        buildJob.moved();
    }

    // Whether there is time left to bring the tower to this height, do something there and take it down again.
    private boolean timeFor(int height) { return ticks <= 1000 - 20 * (height - tower.size()) - 25 * height; }

    // How high to raise the tower for the next cell it brings in reach, or else to step across onto the build and go on from there; 0 for neither.
    private int raisedHeight(BlockPos base, double range) {
        int from = tower.size() + 1, most = Math.min(TOWER_MAX, tower.size() + spareTowerBlocks(towerBlock));
        var cell = buildJob.pick(BlockPos::getY, at -> Math.abs(at.getX() - base.getX()) <= 4 && Math.abs(at.getZ() - base.getZ()) <= 4
            && towerHeight(base, from, most, at, range) > 0);
        if (cell != null) return towerHeight(base, from, most, cell, range);
        if (stepsAcross(base.above(tower.size()))) return 0;
        for (int h = from; h <= most && roomToRise(base, h); h++) if (stepsAcross(base.above(h))) return h;
        return 0;
    }

    // Whether a body with its feet here can step onto something beside it, and back.
    private boolean stepsAcross(BlockPos feet) {
        for (var side : Direction.Plane.HORIZONTAL) for (int up = -1; up <= 1; up++) {
            var beside = feet.relative(side).above(up);
            if (standable(beside) && !buildJob.fills(beside)) return true;
        }
        return false;
    }

    // How high a tower here needs to be, between two heights, for the cell to be in reach and in view from its top; 0 when none is.
    private int towerHeight(BlockPos base, int from, int most, BlockPos cell, double range) {
        for (int h = from; h <= most && roomToRise(base, h); h++) {
            var eye = Vec3.atBottomCenterOf(base.above(h)).add(0, mob.getEyeHeight(), 0);
            // In reach, and high enough to see the top of the block it rests on.
            if (eye.y >= cell.getY() + 0.2 && new AABB(cell).distanceToSqr(eye) < range * range && buildJob.inView(eye, cell, range)) return h;
        }
        return 0;
    }

    // Whether a tower's next block has room to go in here, and the body on top stays clear of planned blocks and anything solid.
    private boolean roomToRise(BlockPos base, int height) {
        var body = mob.getDimensions(mob.getPose()).makeBoundingBox(Vec3.atBottomCenterOf(base.above(height)).add(0, 0.01, 0));
        return mob.level().getBlockState(base.above(height - 1)).canBeReplaced() && !buildJob.inTheWay(body.expandTowards(0, -1, 0)) && mob.level().noCollision(body);
    }

    // How many of a block the body can tower with: what it carries that the plan doesn't need.
    private int spareTowerBlocks(BlockState state) {
        var item = state.getBlock().asItem();
        return hands.getInventory().countItem(item) - buildJob.needs(item);
    }

    // Picks where to tower up for a cell and the spare blocks to do it with: null once it has, else why the cell stays out of reach.
    private String startTower(BlockPos cell, double range, String why) {
        var level = (ServerLevel) mob.level();
        BlockPos base;
        // Search around a point below the cell so the ground under a tall tower is in range, for a spot that brings the most in reach.
        try {
            base = openSpot(cell.below(TOWER_MAX / 2), feet -> towerHeight(BlockPos.containing(feet), 1, TOWER_MAX, cell, range) > 0,
                spot -> Math.sqrt(spot.distSqr(mob.blockPosition())) - buildJob.over(spot, TOWER_MAX), "below " + at(cell));
        } catch (RuntimeException none) { return why; }
        int height = towerHeight(base, 1, TOWER_MAX, cell, range);
        BlockState filler = null;
        float fastest = 0;
        for (var stack : hands.getInventory()./*? if >=1.21.5 {*/ getNonEquipmentItems() /*?} else {*/ /*items*//*?}*/) {
            if (!(stack.getItem() instanceof net.minecraft.world.item.BlockItem item)) continue;
            var state = item.getBlock().defaultBlockState();
            // A full, solid block the plan can spare, which the body can dig back up and keep.
            if (!state.isCollisionShapeFullBlock(level, BlockPos.ZERO) || state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                || state.hasBlockEntity() || !hands.hasCorrectToolForDrops(state)) continue;
            if (spareTowerBlocks(state) < height) continue;
            float speed = state.getDestroyProgress(hands, level, BlockPos.ZERO);
            if (speed > fastest) { fastest = speed; filler = state; }
        }
        if (filler == null) return "out of reach from the ground, and pillaring up takes " + height + " of a full block the plan doesn't need and you can dig back up";
        towerBase = base;
        towerFor = cell;
        towerGoal = height;
        towerBlock = filler;
        return null;
    }

    // Walks to the tower's spot, then pillars up with the spare block until the feet reach the top.
    private void climbTower() {
        var cell = towerBase.above(tower.size());
        try {
            if (lift < 0) {
                // It starts each block standing in place, never mid-step, or the block would land beside the body.
                if (!mob.onGround() || !standsAt(cell)) {
                    if (tower.isEmpty()) navigate(Vec3.atBottomCenterOf(towerBase));
                    else if (mob.onGround()) { towerBase = null; towerDown = true; }
                    return;
                }
                if (tower.size() >= towerGoal) { towerBase = null; buildJob.moved(); return; }
            }
            if (pillarStep(cell, towerBlock)) tower.add(cell);
        } catch (RuntimeException stuck) {
            // Something overhead, or no way there after all: give the cell up and take down what's there.
            buildJob.unreachable(towerFor, tower.isEmpty() ? whyNot(stuck) : "something overhead stopped the tower");
            towerBase = null; towerFor = null; towerDown = !tower.isEmpty();
        }
    }

    /**
     * One block of a pillar at cell, under the body: rise as a jump does, set the block underfoot once the feet clear it, land on it. True once landed.
     * It replays a player's jump (Doorways.JUMP) instead of timing a real one, so every body clears the block, whatever its jump, gravity or AI.
     */
    private boolean pillarStep(BlockPos cell, BlockState block) {
        var level = (ServerLevel) mob.level();
        mob.getNavigation().stop();
        mob.setJumping(false);
        mob.setZza(0); mob.setXxa(0);
        face(Vec3.atCenterOf(cell));
        if (lift < 0) {
            // Straight up from the middle of the cell, or the block lands beside the body instead of under it.
            centre(cell);
            // Higher than a jump when the body starts low in the cell (standing on a slab under it).
            liftScale = Math.max(1, cell.getY() + 1.05 - mob.getY());
            lift = 0;
        }
        boolean placed = !level.getBlockState(cell).canBeReplaced();
        if (!placed && mob.getY() >= cell.getY() + 1) {
            if (toomanyagents.wards.Wards.locked(level, cell)) { lift = -1; throw error("block_is_warded: " + at(cell) + " is inside a ward"); }
            if (block.getBlock() instanceof net.minecraft.world.level.block.GameMasterBlock && !(hands.mode().creative && operator())) {
                lift = -1;
                throw error("game_master_block: only a creative agent whose player is an operator places it");
            }
            Compat.swing(mob, InteractionHand.MAIN_HAND);
            Building.set(level, hands, cell, block, hands.mode().creative);
            placed = true;
        }
        if (lift < Doorways.JUMP.length) { mob.setDeltaMovement(0, Doorways.JUMP[lift++] * liftScale, 0); return false; }
        if (!placed) { lift = -1; throw error("pillar_blocked_overhead: you couldn't rise above " + at(cell)); }
        if (mob.onGround()) { lift = -1; return true; }
        // Settle onto the block; this lands flying and floating bodies too.
        mob.setDeltaMovement(0, -0.2, 0);
        if (++lift > Doorways.JUMP.length + 40) { lift = -1; throw error("pillar_did_not_land on " + at(cell)); }
        return false;
    }

    // Moves the body to the middle of the cell's column, if there is room.
    private void centre(BlockPos cell) {
        var middle = new Vec3(cell.getX() + 0.5, mob.getY(), cell.getZ() + 0.5);
        if (mob.level().noCollision(mob, mob.getBoundingBox().move(middle.subtract(mob.position())))) mob.setPos(middle);
    }

    // Pillars one block up with the held block.
    private void pillar() {
        if (pillarCell == null) {
            if (creativeFlying) throw error("stop_creative_flight_before_pillaring");
            var held = hands.getMainHandItem();
            if (!(held.getItem() instanceof net.minecraft.world.item.BlockItem item)) throw error("hold_a_block_to_pillar_with");
            var state = item.getBlock().defaultBlockState();
            var level = (ServerLevel) mob.level();
            if (!state.isCollisionShapeFullBlock(level, BlockPos.ZERO)) throw error(held.getItem() + " isn't a full block to stand on");
            // A body still falling lands first.
            if (!mob.onGround() && ticks < 40) return;
            var cell = mob.blockPosition();
            if (!level.getBlockState(cell).canBeReplaced()) cell = cell.above();
            // Room above the middle of the cell, where the lift starts.
            var room = mob.getBoundingBox().move(cell.getX() + 0.5 - mob.getX(), cell.getY() + 1 - mob.getY(), cell.getZ() + 0.5 - mob.getZ());
            if (!level.noCollision(mob, room)) throw error("blocked_overhead: no room for you above " + at(cell));
            pillarCell = cell;
            pillarBlock = state;
        }
        if (pillarStep(pillarCell, pillarBlock)) finish("completed", "pillared", null);
    }

    // Gets back on top of the tower and digs it down from under the body's feet; the blocks drop and are picked up as it comes down.
    private void digTower() {
        if (tower.isEmpty()) {
            // A cell still missing once the tower is down isn't reached this way.
            if (towerFor != null) buildJob.unreachable(towerFor, "out of reach even from a tower");
            towerFor = null; towerDig = null; towerDown = false; towerLost = false; towerSettle = 20;
            buildJob.moved();
            return;
        }
        var top = tower.getLast();
        // On top of it, or falling onto it from the block just dug.
        boolean over = standsAt(top.above()) || standsAt(top.above(2));
        if (!over) {
            // With no way back on, it digs from wherever it gets it in reach, or leaves it standing.
            try { if (!towerLost) { towerDig = null; navigate(Vec3.atBottomCenterOf(top.above())); return; } }
            catch (RuntimeException noWay) { towerLost = true; resetMovement(); }
            if (!mob.onGround() || !hands.canWork(top, null)) {
                boolean leave;
                try { leave = reachToBuild(top, null, hands.blockInteractionRange()); }
                catch (RuntimeException unreachable) { leave = true; }
                if (leave) {
                    towerLeft = "you found no way back to the tower you built from, so it still stands from " + at(tower.getFirst()) + " up to " + at(top);
                    tower.clear();
                }
                return;
            }
        }
        mob.setJumping(false);
        if (!mob.onGround()) return;
        mob.getNavigation().stop();
        // Off centre, it would catch on what stands beside the tower on the way down.
        if (over) centre(top);
        face(Vec3.atCenterOf(top));
        var result = top.equals(towerDig) ? hands.tickMine() : hands.beginMine(top, null);
        towerDig = top;
        if (!"completed".equals(text(result, "status"))) return;
        tower.remove(top);
        towerDig = null; approachCell = null;
    }

    // One tick toward a spot with the cell in reach and in view and the body clear of cells still to fill; true on arriving.
    private boolean reachToBuild(BlockPos cell, FlightRoute.Pace pace, double range) {
        if (pace != null) {
            travelled = true;
            return flyAlong(() -> new FlightRoute(mob, Vec3.atCenterOf(cell), (int) Math.ceil(range) + 1, feet -> buildsFrom(feet, cell, range), pace));
        }
        if (approachCell == null) approachCell = openSpot(cell, feet -> buildSpot(feet, cell, range) != null, spot -> spot.distSqr(mob.blockPosition()), "with " + at(cell) + " in reach and in view");
        double span = (int) (mob.getBbWidth() + 1);
        var middle = new Vec3(approachCell.getX() + span / 2, mob.getY(), approachCell.getZ() + span / 2);
        // Out at the spot's edge, the body still rests on it.
        boolean onSpot = standsAt(approachCell) || Math.abs(mob.getY() - approachCell.getY()) < 1
            && middle.subtract(mob.position()).horizontalDistance() < 0.5 + mob.getBbWidth() / 2;
        if (onSpot && mob.onGround()) {
            // Paths end short of the spot's middle; step the rest, or out to its edge, until from here the body is clear
            // of cells it must fill and has the cell in reach and in view.
            var spot = buildSpot(middle, cell, range);
            if (spot == null || buildsFrom(mob.position(), cell, range)) return true;
            var left = spot.subtract(mob.position()).multiply(1, 0, 1);
            if (left.length() < 0.01) return true;
            mob.getNavigation().stop();
            var before = mob.position();
            mob.move(net.minecraft.world.entity.MoverType.SELF, left.length() > 0.1 ? left.normalize().scale(0.1) : left);
            hands.syncBody();
            return mob.position().distanceToSqr(before) < 1e-6;
        }
        navigate(Vec3.atBottomCenterOf(approachCell));
        return false;
    }

    // A spot to build from: one the finished build would shut the body in at only when no other will do.
    private BlockPos openSpot(BlockPos pos, java.util.function.Predicate<Vec3> works, java.util.function.ToDoubleFunction<BlockPos> cost, String what) {
        try { return standingSpot(pos, feet -> works.test(feet) && !buildJob.shutsIn(BlockPos.containing(feet)), cost, what); }
        catch (RuntimeException none) { return standingSpot(pos, works, cost, what); }
    }

    // Whether eyes over these feet have the cell in reach and in view, with the body clear of cells still to fill.
    private boolean buildsFrom(Vec3 feet, BlockPos cell, double range) {
        var eye = feet.add(0, mob.getEyeHeight(), 0);
        return new AABB(cell).distanceToSqr(eye) < range * range && !buildJob.inTheWay(mob.getDimensions(mob.getPose()).makeBoundingBox(feet))
            && buildJob.inView(eye, cell, range);
    }

    // Where on a spot a walker builds the cell from: the middle, or else the edge toward the cell, as a player steps to
    // the edge of the block underfoot to place against its side; null if neither.
    private Vec3 buildSpot(Vec3 middle, BlockPos cell, double range) {
        if (buildsFrom(middle, cell, range)) return middle;
        if (mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.FlyingPathNavigation) return null;
        double dx = cell.getX() + 0.5 - middle.x, dz = cell.getZ() + 0.5 - middle.z;
        if (Math.abs(dx) < 0.5 && Math.abs(dz) < 0.5) return null;
        var toward = Math.abs(dx) > Math.abs(dz) ? (dx > 0 ? Direction.EAST : Direction.WEST) : (dz > 0 ? Direction.SOUTH : Direction.NORTH);
        // As far out as the body can go while its box still rests on the block, as edgeSpot steps.
        double out = 0.5 + mob.getBbWidth() / 2 - 0.05;
        var edge = middle.add(toward.getStepX() * out, 0, toward.getStepZ() * out);
        return mob.level().noCollision(mob, mob.getDimensions(mob.getPose()).makeBoundingBox(edge)) && buildsFrom(edge, cell, range) ? edge : null;
    }

    // Whether the body stands in the cell as its pathfinder counts it: a body wider than a block
    // has its middle on the far corner of the cell, at the middle of the blocks it spans, and
    // navigation calls it there once within half its width. On a chest or slab the feet are
    // partway up the cell below.
    private boolean standsAt(BlockPos cell) {
        var moving = moving();
        double span = (int) (moving.getBbWidth() + 1), near = Math.max(0.5, moving.getBbWidth() / 2);
        return Math.abs(moving.getX() - cell.getX() - span / 2) < near && Math.abs(moving.getZ() - cell.getZ() - span / 2) < near
            && Math.abs(moving.getY() - cell.getY()) < 1 && !(moving.onClimbable() && moving.getY() < cell.getY());
    }

    private void resetMovement() {
        approachCell = null; edgeFace = null;
        flight.reset();
        mob.getNavigation().stop();
    }

    private boolean inReach(BlockPos pos, Direction face) {
        return hands.canWork(pos, face, AgentHands.APPROACH_SLACK) && (face == null || !mob.getBoundingBox().intersects(new AABB(pos.relative(face))));
    }

    // Fly to the nearest point with the block in reach and in view (and, given a face, the box clear of the cell in front).
    private void approachByAir(BlockPos pos, Direction face, FlightRoute.Pace pace) {
        travelled = true;
        int range = (int) Math.ceil(hands.blockInteractionRange()) + 1;
        if (!flyAlong(() -> new FlightRoute(mob, Vec3.atCenterOf(pos), range, feet ->
            (face == null || !mob.getDimensions(mob.getPose()).makeBoundingBox(feet).intersects(new AABB(pos.relative(face))))
                && hands.canWorkFrom(feet.add(0, mob.getEyeHeight(), 0), pos, face), pace))) return;
        if (inReach(pos, face)) finish("completed", "in_reach", null);
        else throw error("unreachable: you flew to a spot near " + at(pos) + " but it was not in view");
    }

    // A player reaches the side of the block underfoot by stepping to its edge until the eyes are past it.
    // The body steps out as far as it can while its box still rests on the block, so it never falls.
    private Vec3 edgeSpot(BlockPos pos, Direction face) {
        double out = 0.5 + mob.getBbWidth() / 2 - 0.05;
        return Vec3.atBottomCenterOf(pos.above()).add(face.getStepX() * out, 0, face.getStepZ() * out);
    }

    private boolean canStepToEdge(BlockPos pos, Direction face) {
        // Bodies that fly or hover just go out over the gap.
        if (face == null || !face.getAxis().isHorizontal() || flightPace() != null
            || mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.FlyingPathNavigation) return false;
        if (!standable(pos.above())) return false;
        var path = plan(pos.above(), 0);
        if (path == null || !path.canReach()) return false;
        var feet = edgeSpot(pos, face);
        return mob.level().noCollision(mob, mob.getDimensions(mob.getPose()).makeBoundingBox(feet))
            && hands.canWorkFrom(feet.add(0, mob.getEyeHeight(), 0), pos, face);
    }

    // Steps toward the edge a little each tick, looking down at where the block goes.
    private void stepToEdge(BlockPos pos, Direction face) {
        var left = edgeSpot(pos, face).subtract(mob.position()).multiply(1, 0, 1);
        face(Vec3.atCenterOf(pos.relative(face)));
        mob.setDeltaMovement(0, mob.getDeltaMovement().y, 0);
        if (left.length() > 0.01) {
            var before = mob.position();
            mob.move(net.minecraft.world.entity.MoverType.SELF, left.length() > 0.1 ? left.normalize().scale(0.1) : left);
            if (mob.position().distanceToSqr(before) < 1e-6) throw error("unreachable: something stopped you stepping to the edge of " + at(pos));
            hands.syncBody();
            return;
        }
        if (inReach(pos, face)) finish("completed", "in_reach", null);
        else throw error("unreachable: stepped to the edge of " + at(pos) + " but its " + face.getName() + " face was not in view");
    }

    // The nearest cell the body can walk to and stand in with the block within reach and in view.
    private BlockPos approachSpot(BlockPos pos, Direction face) {
        return standingSpot(pos, feet -> (face == null || !mob.getDimensions(mob.getPose()).makeBoundingBox(feet).intersects(new AABB(pos.relative(face))))
            && hands.canWorkFrom(feet.add(0, mob.getEyeHeight(), 0), pos, face), "with " + (face == null ? "" : "the " + face.getName() + " face of ") + at(pos) + " in reach and in view");
    }

    // A cell near pos whose feet position the test accepts: of the 16 nearest the body the one with the shortest walk, or
    // else of the nearest 128.
    // Species with their own flying navigation (allays, bees, parrots) may also hover in open air.
    private BlockPos standingSpot(BlockPos pos, java.util.function.Predicate<Vec3> works, String what) {
        return standingSpot(pos, works, cell -> cell.distSqr(mob.blockPosition()), what);
    }

    // The same, with the 16 and 128 of least cost.
    private BlockPos standingSpot(BlockPos pos, java.util.function.Predicate<Vec3> works, java.util.function.ToDoubleFunction<BlockPos> cost, String what) {
        int range = (int) Math.ceil(hands.blockInteractionRange()) + 1;
        boolean hovers = mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
        var spots = new ArrayList<BlockPos>();
        for (var cell : BlockPos.betweenClosed(pos.offset(-range, -range - 1, -range), pos.offset(range, range, range))) {
            if (approachRejected.contains(cell)) continue;
            var type = net.minecraft.world.level.pathfinder.WalkNodeEvaluator.getPathTypeStatic(mob, cell);
            // Scaffolding holds the body up, on top of it or inside a tower of it, as its walks count it.
            boolean scaffolding = type == net.minecraft.world.level.pathfinder.PathType.OPEN
                && mob.level().getBlockState(cell.below()).is(net.minecraft.world.level.block.Blocks.SCAFFOLDING);
            if (!standable(type) && !scaffolding && !(hovers && type == net.minecraft.world.level.pathfinder.PathType.OPEN)) continue;
            if (works.test(Vec3.atBottomCenterOf(cell))) spots.add(cell.immutable());
        }
        var costs = new java.util.HashMap<BlockPos, Double>();
        for (var spot : spots) costs.put(spot, cost.applyAsDouble(spot));
        spots.sort(java.util.Comparator.comparingDouble(costs::get));
        net.minecraft.world.level.pathfinder.Path path = null;
        for (int few : new int[] {16, 128}) {
            path = plan(java.util.Set.copyOf(spots.subList(0, Math.min(few, spots.size()))), 0);
            if (path != null && path.canReach() && !(stayUp() && crossesPlan(path))) return path.getTarget();
            if (few >= spots.size()) break;
        }
        // Spots in ground it hasn't seen are walked to all the same, but not told of.
        if (path != null && unseen(path.getTarget())) path = null;
        spots.removeIf(this::unseen);
        if (spots.isEmpty()) throw error(unreachable((groundSight() == null ? "nowhere to stand " : "nowhere you know of to stand ") + what, pos, null));
        var nearest = path == null ? spots.getFirst() : path.getTarget();
        throw error(unreachable("no walking path to a spot " + what + ", the nearest being " + at(nearest), nearest, path));
    }

    // Whether the path leads through a cell the build still has to fill, which would close the way back.
    private boolean crossesPlan(net.minecraft.world.level.pathfinder.Path path) {
        for (int i = 0; i < path.getNodeCount(); i++) if (buildJob.fills(path.getNodePos(i))) return true;
        return false;
    }

    private boolean standable(BlockPos cell) { return standable(net.minecraft.world.level.pathfinder.WalkNodeEvaluator.getPathTypeStatic(mob, cell)); }

    // Ground the body can stand on; the pathfinder marks ground beside water, lava, fire or cacti, and rails, apart from other ground.
    private static boolean standable(net.minecraft.world.level.pathfinder.PathType type) {
        return switch (type) {
            case WALKABLE, WATER_BORDER, FIRE_IN_NEIGHBOR, DAMAGING_IN_NEIGHBOR, RAIL -> true;
            default -> false;
        };
    }

    /** Refuses a goal farther than one walk or flight goes; the code names the limit, a flight route's or navigation's. */
    static String tooFar(boolean flight, int radius) {
        return "target_outside_" + (radius == FlightRoute.RANGE ? "flight" : "navigation") + "_radius_" + radius + ": a " + (flight ? "flight" : "walk")
            + " goes at most " + radius + " blocks, so go there in legs of up to " + radius + " blocks" + (flight ? " each" : ", each ending on ground you can stand on");
    }

    // Why walking can't get there, and the closest the body can get.
    private String unreachable(String why, BlockPos goal, net.minecraft.world.level.pathfinder.Path path) {
        var from = path == null || path.getNodeCount() == 0 ? mob.blockPosition() : path.getEndNode().asBlockPos();
        var text = String.format("unreachable: %s; the closest walkable cell is %s, %.1f blocks away",
            why, at(from), Math.sqrt(from.distSqr(goal)));
        if (!(mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.GroundPathNavigation)) return text;
        // What a walk can't get past, which a player's eye on the terrain otherwise has to guess.
        int drop = dropAllowance();
        // The pathfinder lays a body out on whole blocks, so one over a block wide needs a way wider than itself.
        int tall = net.minecraft.util.Mth.ceil(mob.getBbHeight()), wide = net.minecraft.util.Mth.floor(mob.getBbWidth() + 1);
        return text + String.format(" (a walk steps up at most %d, climbs ladders, vines and scaffolding, %s and needs %d block%s of headroom%s)",
            net.minecraft.util.Mth.floor(Math.max(1, mob.maxUpStep())),
            drop >= mob.level().getHeight() ? "drops from any height" : "drops at most " + drop + (hands.mortal.getAsBoolean() ? " at your health, more onto slime, hay or honey or into water" : ""),
            tall, tall == 1 ? "" : "s", wide > 1 ? " and a way " + wide + " blocks wide" : "");
    }

    /** The controller planning a walk right now, whose body takes the drops it can afford. */
    static AgentActions planning;
    // Whether the walk has the body sneaking down through scaffolding, and where a drop it has stepped off lands.
    private boolean descending;
    private BlockPos landing;
    private long droppedAt = -1;
    private int drop;

    /** How far a walk goes on its way to a goal at most 64 blocks off, so it can wind round walls and water. */
    static final int WALK_LENGTH = 96;
    // Whether the last plan left out a way for being longer than a walk goes (AgentWalkLengthMixin).
    boolean planTooLong;

    // Search as many cells as a 64-block follow range gives, whatever this species' own.
    private static void searchFar(Mob mob) {
        var follow = mob.getAttribute(Attributes.FOLLOW_RANGE);
        if (follow != null && follow.getValue() > 0) mob.getNavigation().setMaxVisitedNodesMultiplier((float) Math.max(1, 64 / follow.getValue()));
    }

    // The body's own pathfinder, or its mount's, planning a walk.
    private net.minecraft.world.level.pathfinder.Path plan(BlockPos goal, int accuracy) { return plan(java.util.Set.of(goal), accuracy); }

    // The same to whichever of the goals is nearest.
    private net.minecraft.world.level.pathfinder.Path plan(java.util.Set<BlockPos> goals, int accuracy) {
        // A mount searches as far as the body would.
        if (moving() != mob) searchFar(moving());
        planning = this;
        planTooLong = false;
        try { return ((toomanyagents.mixin.PathNavigationAccess) mob.getNavigation()).pathToNearest(goals, 8, false, accuracy, WALK_LENGTH); } finally { planning = null; }
    }

    /**
     * The highest drop a walk takes. A body that can be hurt takes one whose fall costs at most a quarter of its full
     * health and leaves it at least half, so hurt it takes only the drops that don't hurt; any other takes any drop.
     */
    int dropAllowance() {
        // Up on a tower and what it built from there, it takes only steps it can take back, so the tower stays its way down.
        if (stayUp()) return 1;
        long now = mob.level().getGameTime();
        if (droppedAt == now) return drop;
        droppedAt = now;
        int most = mob.level().getHeight();
        if (!hands.mortal.getAsBoolean()) return drop = most;
        int height = 0;
        while (height < most && fallDamage(height + 1, 1) <= spare()) height++;
        return drop = height;
    }

    /** Whether a walk takes this drop: one it affords anywhere, or one whose landing takes the fall (slime, water) or some of it. */
    boolean takesDrop(int height, BlockState landing, boolean water) {
        if (stayUp()) return height <= dropAllowance();
        return water || height <= dropAllowance() || dropDamage(height, landing) <= spare();
    }

    private boolean stayUp() { return busy() && "build".equals(kind) && !tower.isEmpty() && !towerDown; }

    /** The damage a drop does to the body, counting the block it lands on: slime takes all of it, hay and honey most, a bed half. */
    float dropDamage(int height, BlockState landing) {
        if (!hands.mortal.getAsBoolean()) return 0;
        var block = landing.getBlock();
        float multiplier = block instanceof net.minecraft.world.level.block.SlimeBlock ? 0
            : block instanceof net.minecraft.world.level.block.HayBlock || block instanceof net.minecraft.world.level.block.HoneyBlock ? 0.2f : 1;
        return fallDamage(block instanceof net.minecraft.world.level.block.BedBlock ? height * 0.5f : height, multiplier);
    }

    // The most a fall may cost: a quarter of full health, leaving at least half.
    private float spare() { return Math.max(0, Math.min(mob.getMaxHealth() / 4, mob.getHealth() - mob.getMaxHealth() / 2)); }

    // The damage a fall does, as hurting counts it: after Feather Falling, Protection and Resistance. Armor doesn't stop a fall.
    private float fallDamage(float distance, float multiplier) {
        float damage = ((toomanyagents.mixin.FallDamage) mob).tooManyAgents$fallDamage(distance, multiplier);
        if (damage <= 0) return 0;
        var resistance = mob.getEffect(net.minecraft.world.effect.MobEffects.RESISTANCE);
        if (resistance != null) damage *= Math.max(0, 25 - (resistance.getAmplifier() + 1) * 5) / 25f;
        return net.minecraft.world.damagesource.CombatRules.getDamageAfterMagicAbsorb(damage,
            net.minecraft.world.item.enchantment.EnchantmentHelper.getDamageProtection((ServerLevel) mob.level(), mob, mob.damageSources().fall()));
    }

    private static String at(BlockPos pos) { return pos.getX() + "," + pos.getY() + "," + pos.getZ(); }

    private void finish(String status, String detail, JsonObject result) {
        if ("creative_fly".equals(kind) && !"completed".equals(status)) creativeFlying = false;
        if (suggestions != null) { suggestions.cancel(false); suggestions = null; }
        if ("fish".equals(kind)) hands.cancelFishing();
        if (descending) mob.setShiftKeyDown(descending = false);
        landing = null;
        hands.cancelMine();
        hands.show(null);
        stopMotion();
        action.addProperty("terminal",true); action.addProperty("status",status); action.addProperty("detail",detail == null ? "action_failed" : detail);
        action.addProperty("ticks",ticks);
        completedActionSequence = action.get("sequence").getAsLong();
        action.add("position", Observations.position(mob.position()));
        if (result != null) action.add("result",result.deepCopy());
        completion.complete(action.deepCopy());
    }
    private long menuGeneration() {
        if (!args.has("generation") || !args.get("generation").isJsonPrimitive()
            || !args.getAsJsonPrimitive("generation").isNumber()) throw error("menu_generation_required");
        double value = args.get("generation").getAsDouble();
        if (!Double.isFinite(value) || value < 0 || value > 9_007_199_254_740_991L || value != Math.rint(value))
            throw error("invalid_menu_generation");
        return (long) value;
    }

    static Vec3 position(JsonObject args) {
        if (!args.has("position") || !args.get("position").isJsonObject()) throw error("position_must_be_xyz_object");
        var p = args.getAsJsonObject("position");
        double x = number(p,"x"), y = number(p,"y"), z = number(p,"z");
        return new Vec3(x,y,z);
    }
    private static double number(JsonObject args,String key) {
        if (!args.has(key) || !args.get(key).isJsonPrimitive() || !args.getAsJsonPrimitive(key).isNumber()) throw error("invalid_"+key);
        double value = args.get(key).getAsDouble();
        if (!Double.isFinite(value) || Math.abs(value)>30_000_000) throw error("invalid_"+key);
        return value;
    }
    private static int integer(JsonObject args,String key,int fallback) { if (!args.has(key)) return fallback; double n=number(args,key); if(n!=Math.rint(n)) throw error("invalid_"+key); return (int)n; }
    private static boolean booleanOption(JsonObject args, String key) {
        if (!args.has(key)) return false;
        if (!args.get(key).isJsonPrimitive() || !args.getAsJsonPrimitive(key).isBoolean()) throw error("invalid_" + key);
        return args.get(key).getAsBoolean();
    }
    private static String text(JsonObject args,String key) { return args.has(key) ? args.get(key).getAsString() : ""; }
    private static IllegalStateException error(String message) { return new IllegalStateException(message); }
}
