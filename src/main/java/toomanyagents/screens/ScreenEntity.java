package toomanyagents.screens;

import java.util.UUID;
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
import net.minecraft.world.level.Level;
//? if >=26.3 {
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
//?}
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import toomanyagents.AgentRules;
import toomanyagents.Nbt;
import toomanyagents.stations.StationIndex;

/**
 * A placed screen: a thin panel attached to a block face. pos is its bottom-left cell as seen from the
 * front, and it extends right and up from there. Its id, name and owner reach every client as synced entity data;
 * its page never does.
 */
public final class ScreenEntity extends HangingEntity {
    public static final int MAX_SIZE = 16;
    /** Two pixels: the page is recessed one pixel into it. */
    static final double DEPTH = 2 / 16.0;
    /** One texel of the bezel, in blocks: screens are laid out on Minecraft's 16-per-block pixel grid. */
    static final double PX = 1 / 16.0;
    static final int PIXELS_PER_BLOCK = 256;
    static final int MAX_PIXELS = 1920 * 1080;

    private static final EntityDataAccessor<Direction> UP = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.DIRECTION);
    private static final EntityDataAccessor<String> ID = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> NAME = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
    /** Who placed it, null for no one. Its page is theirs alone; others see it only while they share it, as pictures or as its address. */
    private static final EntityDataAccessor<String> OWNER = SynchedEntityData.defineId(ScreenEntity.class, EntityDataSerializers.STRING);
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
        //? if >=26.3 {
        super.defineSynchedData(builder);
        //?}
        builder.define(UP, Direction.UP).define(ID, "").define(NAME, "").define(OWNER, "").define(WIDTH, 1).define(HEIGHT, 1).define(HOLDER, "").define(COLOR, "");
    }

    @Override public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        if (WIDTH.equals(key) || HEIGHT.equals(key) || UP.equals(key)) recalculateBoundingBox();
    }

    /** Its id and name. Its page is in its owner's records: the server's index for the host, a guest's own client otherwise. */
    public Screen record() { return new Screen(entityData.get(ID), entityData.get(NAME), "", ""); }

    /** Who placed it, or null for no one. */
    public UUID owner() {
        String owner = entityData.get(OWNER);
        try { return owner.isBlank() ? null : UUID.fromString(owner); }
        catch (IllegalArgumentException invalid) { return new UUID(0, 0); }
    }

    void setOwner(UUID owner) { entityData.set(OWNER, owner == null ? "" : owner.toString()); }
    public int width() { return entityData.get(WIDTH); }
    public int height() { return entityData.get(HEIGHT); }
    String holder() { return entityData.get(HOLDER); }
    void setHolder(String holder) { entityData.set(HOLDER, holder); }
    String color() { return entityData.get(COLOR); }

    @Override public void tick() {
        super.tick();
        // Stations and their projects change without telling screens, so each screen looks for its own once a second.
        if (tickCount % 20 != 1 || !(level() instanceof ServerLevel server)) return;
        toomanyagents.Contained.run("a screen finding its station", () -> {
            var stations = StationIndex.get(server.getServer());
            var linked = ScreenTools.linked(server.getServer(), stations, server.dimension().identifier().toString(), getBoundingBox(), owner());
            entityData.set(COLOR, linked == null ? "" : stations.color(linked));
        });
    }
    public Direction facing() { return getDirection(); }
    public Direction up() { return entityData.get(UP); }
    /** Page-right is page-up crossed with the outward normal. */
    static Direction right(Direction facing, Direction up) {
        int x = up.getStepY() * facing.getStepZ() - up.getStepZ() * facing.getStepY(),
            y = up.getStepZ() * facing.getStepX() - up.getStepX() * facing.getStepZ(),
            z = up.getStepX() * facing.getStepY() - up.getStepY() * facing.getStepX();
        //? if >=26.3 {
        return Direction.getNearest(x, y, z, null);
        //?} else
        //return Direction.fromDelta(x, y, z);
    }

    @Override protected void setDirection(Direction facing) {
        //? if >=26.3 {
        setDirectionRaw(facing);
        //?} else
        //direction = facing;
        setYRot(facing.getAxis().isHorizontal() ? facing.get2DDataValue() * 90 : 0);
        yRotO = getYRot();
        recalculateBoundingBox();
    }

    /** Server only: changes the id and name, and keeps the world's index in step. */
    void setRecord(Screen record) {
        String id = record.id(), name = record.name();
        if (level() instanceof ServerLevel server && isAddedToLevel()) {
            id = getUUID().toString();
            name = ScreenIndex.get(server.getServer()).requireName(name, id);
        }
        entityData.set(ID, id);
        entityData.set(NAME, name);
        if (level() instanceof ServerLevel server && isAddedToLevel()) ScreenIndex.get(server.getServer()).update(this);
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

    /** The chin grows a pixel each time the screen's shorter side doubles, from 3 to 7. */
    static int chinPixels(int blocksWide, int blocksHigh) {
        int shorter = Math.min(blocksWide, blocksHigh);
        return Math.min(3 + 31 - Integer.numberOfLeadingZeros(shorter), 7);
    }

    static double pageHeight(int blocksHigh, int chinPixels) { return blocksHigh - (1 + chinPixels) * PX; }

    /**
     * Whether some keys stand in a rail up the page's right side, because one bar of nine keys, a pixel apart, would
     * leave the address narrower than five keys. That is every screen a block wide, and two wide and two or more high.
     */
    static boolean rail(int blocksWide, int blocksHigh) {
        int key = chinPixels(blocksWide, blocksHigh) - 2;
        return blocksWide * 16 - 2 - 9 * (key + 1) < 5 * key;
    }

    /** The page's width in blocks: a pixel of bezel each side, and a rail's key and pixel more. */
    static double pageWidth(int blocksWide, int blocksHigh) {
        return blocksWide - (2 + (rail(blocksWide, blocksHigh) ? chinPixels(blocksWide, blocksHigh) - 1 : 0)) * PX;
    }

    /** The page's size in pixels for a screen this many blocks across and high. */
    static int[] viewport(int blocksWide, int blocksHigh) {
        double width = pageWidth(blocksWide, blocksHigh), height = pageHeight(blocksHigh, chinPixels(blocksWide, blocksHigh));
        double scale = Math.min(1, Math.sqrt(MAX_PIXELS / (width * height * PIXELS_PER_BLOCK * PIXELS_PER_BLOCK)));
        return new int[] {(int) Math.round(width * PIXELS_PER_BLOCK * scale), (int) Math.round(height * PIXELS_PER_BLOCK * scale)};
    }

    static AABB bounds(BlockPos pos, Direction facing, Direction up, int width, int height) {
        var far = pos.relative(right(facing, up), width - 1).relative(up, height - 1);
        var cells = AABB.encapsulatingFullBlocks(pos, far);
        Vec3 center = cells.getCenter().relative(facing, -0.5 + DEPTH / 2);
        var axis = facing.getAxis();
        return AABB.ofSize(center, axis == Direction.Axis.X ? DEPTH : cells.getXsize(),
            axis == Direction.Axis.Y ? DEPTH : cells.getYsize(), axis == Direction.Axis.Z ? DEPTH : cells.getZsize());
    }

    /** Screens break like this block. */
    static final net.minecraft.world.level.block.state.BlockState MINED_LIKE = net.minecraft.world.level.block.Blocks.DEEPSLATE.defaultBlockState();

    /** Players mine a screen like a block (see ScreenMining); a hit alone never breaks it. */
    @Override public boolean skipAttackInteraction(Entity attacker) {
        return attacker instanceof Player || super.skipAttackInteraction(attacker);
    }

    /** Nor does anything a player shoots or throws. */
    //? if >=26.3 {
    @Override public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        return !(source.getEntity() instanceof Player) && super.hurtServer(level, source, amount);
    }
    @Override public boolean hurtClient(DamageSource source) {
        return !(source.getEntity() instanceof Player) && super.hurtClient(source);
    }
    //?} else {
    /*@Override public boolean hurt(DamageSource source, float amount) {
        return !(source.getEntity() instanceof Player) && super.hurt(source, amount);
    }
    *///?}

    /** Server: mined like deepslate, so it drops only for a pickaxe. Removing it closes its page, fails waiting calls and ends its lease. */
    void mined(Player player) {
        if (player.hasCorrectToolForDrops(MINED_LIKE)) dropItem(/*? if >=26.3 {*/(ServerLevel) level(), /*?}*/player);
        else playSound(SoundEvents.COPPER.breakSound().orElseThrow().value(), 1, 1);
        kill(/*? if >=26.3 {*/(ServerLevel) level()/*?}*/);
    }

    //? if >=26.3 {
    @Override public void dropItem(ServerLevel level, @Nullable Entity breaker) {
    //?} else
    //@Override public void dropItem(@Nullable Entity breaker) {
        if (!AgentRules.ENTITY_DROPS.on(level().getServer())) return;
        playSound(SoundEvents.COPPER.breakSound().orElseThrow().value(), 1, 1);
        if (breaker instanceof Player player && player.hasInfiniteMaterials()) return;
        // A ceiling drop must start below the remaining support blocks.
        var item = new ItemStack(Screens.ITEM.get());
        float drop = getDirection() == Direction.DOWN ? -0.3F : 0;
        //? if >=26.3 {
        spawnAtLocation(level, item, drop);
        //?} else
        //spawnAtLocation(item, drop);
    }

    @Override public void playPlacementSound() { playSound(SoundEvents.COPPER.placeSound().orElseThrow().value(), 1, 1); }

    //? if >=26.3 {
    // The saved fields as one tag, as 1.21.1 saved them.
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        if (newer != null) { Nbt.write(out, newer); return; }
        var tag = new CompoundTag();
        write(tag);
        Nbt.write(out, tag);
        super.addAdditionalSaveData(out);
    }

    @Override protected void readAdditionalSaveData(ValueInput in) { read(Nbt.read(in)); }
    //?} else {
    /*@Override public void addAdditionalSaveData(CompoundTag tag) {
        if (newer != null) { tag.merge(newer); return; }
        write(tag);
        super.addAdditionalSaveData(tag);
    }

    @Override public void readAdditionalSaveData(CompoundTag tag) { read(tag); }
    *///?}

    private void write(CompoundTag tag) {
        Screen.CODEC.encodeStart(NbtOps.INSTANCE, record()).ifSuccess(value -> tag.put("screen", value));
        tag.putString("face", getDirection().getName());
        tag.putString("up", up().getName());
        tag.putInt("width", width());
        tag.putInt("height", height());
        if (owner() != null) Nbt.putUuid(tag, "owner", owner());
        tag.putInt("format", toomanyagents.TooManyAgents.SAVE_FORMAT);
    }

    private void read(CompoundTag tag) {
        newer = toomanyagents.TooManyAgents.newer(tag) ? tag.copy() : null;
        setOwner(Nbt.uuid(tag, "owner"));
        // Vanilla rejects an anchor more than 16 blocks from the entity's center, which a large screen's corner can be.
        var tile = new BlockPos(Nbt.integer(tag, "TileX", 0), Nbt.integer(tag, "TileY", 0), Nbt.integer(tag, "TileZ", 0));
        //? if >=26.3 {
        // A screen saved by 1.21.1 has only the tile coordinates.
        pos = Nbt.pos(tag, "block_pos").orElse(tile);
        //?} else
        //pos = tile;
        entityData.set(WIDTH, Math.clamp(Nbt.integer(tag, "width", 0), 1, MAX_SIZE));
        entityData.set(HEIGHT, Math.clamp(Nbt.integer(tag, "height", 0), 1, MAX_SIZE));
        var face = Direction.byName(Nbt.string(tag, "face"));
        if (face == null) face = Direction.NORTH;
        var up = Direction.byName(Nbt.string(tag, "up"));
        if (up == null || up.getAxis() == face.getAxis()) up = face.getAxis().isHorizontal() ? Direction.UP : Direction.NORTH;
        entityData.set(UP, up);
        setDirection(face);
        // Last, as it also puts the size and place read above in the world's index.
        Screen.CODEC.parse(NbtOps.INSTANCE, tag.get("screen")).ifSuccess(this::setRecord);
    }

    // Like a painting, a screen never moves once placed.
    @Override public void snapTo(double x, double y, double z, float yRot, float xRot) { setPos(x, y, z); }
    //? if <26.3
    //@Override public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) { setPos(x, y, z); }
    @Override public Vec3 trackingPosition() { return Vec3.atLowerCornerOf(pos); }

    /** Commands such as /tp still move one, and the world's index has to follow. */
    @Override public void setPos(double x, double y, double z) {
        var from = getPos();
        super.setPos(x, y, z);
        if (level() instanceof ServerLevel server && isAddedToLevel() && !getPos().equals(from)) ScreenIndex.get(server.getServer()).update(this);
    }

    @Override public Packet<ClientGamePacketListener> getAddEntityPacket(ServerEntity entity) {
        // Carry both axes so the first rendered frame already has its orientation.
        return new ClientboundAddEntityPacket(this, getDirection().get3DDataValue() + 6 * up().get3DDataValue(), getPos());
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
