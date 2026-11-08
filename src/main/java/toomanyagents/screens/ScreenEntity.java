package toomanyagents.screens;

import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import toomanyagents.stations.StationIndex;

/**
 * A placed screen: a thin panel attached to a block face. pos is its bottom-left cell as seen from the
 * front, and it extends right and up from there. Its record reaches the client as ordinary synced entity data.
 */
public final class ScreenEntity extends HangingEntity {
    public static final int MAX_SIZE = 16;
    /** Two pixels: the page is recessed one pixel into it. */
    static final double DEPTH = 2 / 16.0;

    private static final EntityDataAccessor<Direction> UP = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.DIRECTION);
    private static final EntityDataAccessor<String> ID = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> NAME = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> URL = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> OPENED_BY = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Long> REVISION = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.LONG);
    private static final EntityDataAccessor<String> EDITOR = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Integer> WIDTH = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> HEIGHT = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.INT);
    /** The name of whoever holds the screen's lease, for its bar. Never saved: leases live in memory. */
    private static final EntityDataAccessor<String> HOLDER = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
    /** The project color of the station the screen is linked to, for its name and veins. Never saved: it follows the stations. */
    private static final EntityDataAccessor<String> COLOR = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    public ScreenEntity(EntityType<? extends ScreenEntity> type, Level level) {
        super(type, level);
    }

    ScreenEntity(Level level, BlockPos pos, Direction facing, Direction up, int width, int height, Screen record) {
        super(Screens.ENTITY.get(), level, pos);
        entityData.set(UP, up);
        entityData.set(WIDTH, width);
        entityData.set(HEIGHT, height);
        setRecord(record);
        setDirection(facing);
    }

    @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(UP, Direction.UP).define(ID, "").define(NAME, "").define(URL, "").define(OPENED_BY, "").define(REVISION, 0L).define(EDITOR, "").define(WIDTH, 1).define(HEIGHT, 1).define(HOLDER, "").define(COLOR, "");
    }

    @Override public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        if (WIDTH.equals(key) || HEIGHT.equals(key) || UP.equals(key)) recalculateBoundingBox();
    }

    public Screen record() {
        return new Screen(entityData.get(ID), entityData.get(NAME), entityData.get(URL), entityData.get(OPENED_BY), entityData.get(REVISION), entityData.get(EDITOR));
    }
    public int width() { return entityData.get(WIDTH); }
    public int height() { return entityData.get(HEIGHT); }
    String holder() { return entityData.get(HOLDER); }
    void setHolder(String holder) { entityData.set(HOLDER, holder); }
    String color() { return entityData.get(COLOR); }

    @Override public void tick() {
        super.tick();
        // Stations and their projects change without telling screens, so each screen looks for its own once a second.
        if (tickCount % 20 != 1 || !(level() instanceof ServerLevel server)) return;
        var stations = StationIndex.get(server.getServer());
        var linked = ScreenTools.linked(server.dimension().location().toString(), getBoundingBox(), stations.entries());
        entityData.set(COLOR, linked == null ? "" : stations.color(linked.station().projectId()));
    }
    public Direction facing() { return direction; }
    public Direction up() { return entityData.get(UP); }
    /** Page-right is page-up crossed with the outward normal. */
    static Direction right(Direction facing, Direction up) {
        return Direction.fromDelta(up.getStepY() * facing.getStepZ() - up.getStepZ() * facing.getStepY(),
            up.getStepZ() * facing.getStepX() - up.getStepX() * facing.getStepZ(),
            up.getStepX() * facing.getStepY() - up.getStepY() * facing.getStepX());
    }

    @Override protected void setDirection(Direction facing) {
        direction = facing;
        setYRot(facing.getAxis().isHorizontal() ? facing.get2DDataValue() * 90 : 0);
        yRotO = getYRot();
        recalculateBoundingBox();
    }

    /** Server only: changes the record and keeps the world's index in step. */
    void setRecord(Screen record) {
        if (level() instanceof ServerLevel server && isAddedToLevel()) {
            String id = getUUID().toString();
            String name = ScreenIndex.get(server.getServer()).requireName(record.name(), id);
            record = new Screen(id, name, record.url(), record.openedBy(), record.revision(), record.editor());
        }
        boolean closed = !entityData.get(URL).isEmpty() && record.url().isEmpty();
        entityData.set(ID, record.id());
        entityData.set(NAME, record.name());
        entityData.set(URL, record.url());
        entityData.set(OPENED_BY, record.openedBy());
        entityData.set(REVISION, record.revision());
        entityData.set(EDITOR, record.editor());
        if (level() instanceof ServerLevel server && isAddedToLevel()) {
            var index = ScreenIndex.get(server.getServer());
            index.update(this);
            // Closing the page, by a player or an agent, ends its lease.
            if (closed) index.release(server.getServer(), record.id());
        }
    }

    @Override public void onAddedToLevel() {
        super.onAddedToLevel();
        // Uses the entity's UUID and reserves a unique, readable name.
        if (level() instanceof ServerLevel server) ScreenIndex.get(server.getServer()).added(this);
    }

    @Override public void remove(RemovalReason reason) {
        super.remove(reason);
        // Unloading keeps a screen listed; only breaking or discarding it takes it out.
        if (level() instanceof ServerLevel server && reason.shouldDestroy()) ScreenIndex.get(server.getServer()).removed(this);
    }

    @Override protected AABB calculateBoundingBox(BlockPos pos, Direction facing) {
        var up = up();
        // During spawn, the face and synced page-up arrive separately.
        if (up.getAxis() == facing.getAxis()) up = facing.getAxis().isHorizontal() ? Direction.UP : Direction.NORTH;
        return bounds(pos, facing, up, width(), height());
    }

    static AABB bounds(BlockPos pos, Direction facing, Direction up, int width, int height) {
        var far = pos.relative(right(facing, up), width - 1).relative(up, height - 1);
        var cells = AABB.encapsulatingFullBlocks(pos, far);
        Vec3 center = cells.getCenter().relative(facing, -0.5 + DEPTH / 2);
        var axis = facing.getAxis();
        return AABB.ofSize(center, axis == Direction.Axis.X ? DEPTH : cells.getXsize(),
            axis == Direction.Axis.Y ? DEPTH : cells.getYsize(), axis == Direction.Axis.Z ? DEPTH : cells.getZsize());
    }

    /** Players mine a screen like a block (see ScreenMining); a hit alone never breaks it. */
    @Override public boolean skipAttackInteraction(Entity attacker) {
        return attacker instanceof Player || super.skipAttackInteraction(attacker);
    }

    /** Nor does anything a player shoots or throws. */
    @Override public boolean hurt(DamageSource source, float amount) {
        return !(source.getEntity() instanceof Player) && super.hurt(source, amount);
    }

    /** Server: mined like deepslate, so it drops only for a pickaxe. Removing it closes its page, fails waiting calls and ends its lease. */
    void mined(Player player) {
        if (player.hasCorrectToolForDrops(ScreenMining.LIKE)) dropItem(player);
        else playSound(SoundEvents.COPPER_BREAK, 1, 1);
        kill();
    }

    @Override public void dropItem(@Nullable Entity breaker) {
        if (!level().getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS)) return;
        playSound(SoundEvents.COPPER_BREAK, 1, 1);
        if (breaker instanceof Player player && player.hasInfiniteMaterials()) return;
        // A ceiling drop must start below the remaining support blocks.
        spawnAtLocation(new ItemStack(Screens.ITEM.get()), direction == Direction.DOWN ? -0.3F : 0);
    }

    @Override public void playPlacementSound() { playSound(SoundEvents.COPPER_PLACE, 1, 1); }

    @Override public void addAdditionalSaveData(CompoundTag tag) {
        if (newer != null) { tag.merge(newer); return; }
        Screen.CODEC.encodeStart(NbtOps.INSTANCE, record()).ifSuccess(value -> tag.put("screen", value));
        tag.putString("face", direction.getName());
        tag.putString("up", up().getName());
        tag.putInt("width", width());
        tag.putInt("height", height());
        tag.putInt("format", toomanyagents.TooManyAgents.SAVE_FORMAT);
        super.addAdditionalSaveData(tag);
    }

    @Override public void readAdditionalSaveData(CompoundTag tag) {
        newer = toomanyagents.TooManyAgents.newer(tag) ? tag.copy() : null;
        Screen.CODEC.parse(NbtOps.INSTANCE, tag.get("screen")).ifSuccess(this::setRecord);
        // Vanilla rejects an anchor more than 16 blocks from the entity's center, which a large screen's corner can be.
        pos = new BlockPos(tag.getInt("TileX"), tag.getInt("TileY"), tag.getInt("TileZ"));
        entityData.set(WIDTH, Math.clamp(tag.getInt("width"), 1, MAX_SIZE));
        entityData.set(HEIGHT, Math.clamp(tag.getInt("height"), 1, MAX_SIZE));
        direction = Direction.byName(tag.getString("face"));
        if (direction == null) direction = Direction.NORTH;
        var up = Direction.byName(tag.getString("up"));
        if (up == null || up.getAxis() == direction.getAxis()) up = direction.getAxis().isHorizontal() ? Direction.UP : Direction.NORTH;
        entityData.set(UP, up);
        setDirection(direction);
    }

    // Like a painting, a screen never moves once placed.
    @Override public void moveTo(double x, double y, double z, float yRot, float xRot) { setPos(x, y, z); }
    @Override public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) { setPos(x, y, z); }
    @Override public Vec3 trackingPosition() { return Vec3.atLowerCornerOf(pos); }

    @Override public Packet<ClientGamePacketListener> getAddEntityPacket(ServerEntity entity) {
        // Carry both axes so the first rendered frame already has its orientation.
        return new ClientboundAddEntityPacket(this, direction.get3DDataValue() + 6 * up().get3DDataValue(), getPos());
    }

    @Override public void recreateFromPacket(ClientboundAddEntityPacket packet) {
        super.recreateFromPacket(packet);
        entityData.set(UP, Direction.from3DDataValue(packet.getData() / 6));
        setDirection(Direction.from3DDataValue(packet.getData() % 6));
    }

    @Override public ItemStack getPickResult() { return new ItemStack(Screens.ITEM.get()); }

    /** Large screens stay drawn from as far as their pages are worth seeing. */
    @Override public boolean shouldRenderAtSqrDistance(double distance) { return distance < 128 * 128; }
}
