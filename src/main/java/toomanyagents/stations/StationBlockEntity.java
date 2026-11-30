package toomanyagents.stations;

import com.google.gson.JsonObject;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import toomanyagents.Nbt;
//? if >=1.21.6 {
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
//?}

/** A placed station's record. Its settings travel with the item; id, occupant and owner stay with the placed block. */
public final class StationBlockEntity extends BlockEntity {
    private Station station = Station.BLANK;
    private String projectColor = "";
    // Who placed it, as saved: read through owner().
    private UUID owner;
    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    public StationBlockEntity(BlockPos pos, BlockState state) {
        super(Stations.STATION_ENTITY.get(), pos, state);
    }

    public Station station() { return station; }
    public String projectColor() { return projectColor; }

    /** Whose it is, or null for no one's. */
    public UUID owner() { return owner; }

    void ownedBy(UUID owner) {
        this.owner = owner;
        setChanged();
    }

    /**
     * Server: applies a configuration request. Names must be unique, and a project must be one of BB's, never a
     * world project of the player's BB. Area and behaviors apply at once; the project can't change while occupied.
     */
    public Station configure(java.util.UUID player, JsonObject request) {
        var updated = station.configure(request);
        if (request.has("name")) updated = updated.withName(index().requireName(updated.name(), station.id()));
        if (request.has("projectId") && (!updated.projectId().equals(station.projectId())
            || updated.projectId().isEmpty() && !station.projectRef().isEmpty()))
            updated = updated.withProjectRef(index().attach(player, updated.projectId()));
        if (!updated.equals(station)) {
            adopt(updated);
            index().update(this);
        }
        return station;
    }

    /** Takes a record without consulting the index. */
    void adopt(Station station) {
        this.station = station;
        // A resident block can be outside the loaded-ticket range during a canceled unload.
        // Its record must still change, but neighbor notifications must not load that chunk.
        if (level != null && level.isLoaded(worldPosition)) {
            setChanged();
            show(true);
        }
    }

    /** Its owner's BB changed: clients hear only if its project's colour did. */
    void refreshAppearance() { show(false); }

    /** Shows the record's colour and status, and sends the block to clients when the record changed or the colour did. */
    private void show(boolean changed) {
        if (!(level instanceof ServerLevel) || !level.isLoaded(worldPosition)) return;
        String color = index().color(owner(), station.projectId());
        changed |= !color.equals(projectColor);
        projectColor = color;
        var status = station.projectId().isEmpty() ? StationBlock.Status.UNLINKED
            : station.occupied() ? StationBlock.Status.OCCUPIED : StationBlock.Status.LINKED;
        var state = getBlockState();
        if (state.getValue(StationBlock.STATUS) != status)
            level.setBlock(worldPosition, state.setValue(StationBlock.STATUS, status), Block.UPDATE_ALL);
        if (changed) level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
    }

    String dimension() { return level.dimension().identifier().toString(); }
    MinecraftServer server() { return level.getServer(); }
    private StationIndex index() { return StationIndex.get(server()); }

    @Override public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel) index().added(this);
    }

    //? if >=1.21.6 {
    @Override protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        load(Nbt.read(input));
    }

    @Override protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        var tag = new CompoundTag();
        save(tag);
        Nbt.write(output, tag);
    }
    //?} else {
    /*@Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        load(tag);
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        save(tag);
    }
    *///?}

    private void load(CompoundTag tag) {
        newer = toomanyagents.TooManyAgents.newer(tag) ? tag.copy() : null;
        projectColor = Nbt.string(tag, "projectColor");
        station = Station.CODEC.parse(NbtOps.INSTANCE, tag.get("station")).result().orElse(Station.BLANK);
        owner = Nbt.uuid(tag, "owner");
    }

    private void save(CompoundTag tag) {
        if (newer != null) { tag.merge(newer); return; }
        Station.CODEC.encodeStart(NbtOps.INSTANCE, station).ifSuccess(value -> tag.put("station", value));
        if (owner != null) Nbt.putUuid(tag, "owner", owner);
        tag.putInt("format", toomanyagents.TooManyAgents.SAVE_FORMAT);
    }

    // A placed item brings its settings; the id and occupant come from the index once the block joins the level.
    //? if >=1.21.5 {
    @Override protected void applyImplicitComponents(DataComponentGetter input) {
    //?} else {
    /*@Override protected void applyImplicitComponents(DataComponentInput input) {
    *///?}
        // Whose they are, the index records as it is placed (StationBlock.setPlacedBy). Read here, so the block doesn't
        // keep it among its leftover components, which a pick would copy.
        input.get(Stations.STATION_OWNER.get());
        var settings = input.get(Stations.STATION_DATA.get());
        if (settings != null) station = settings.withIdentity(station.id(), station.agentId());
    }

    // A creative pick, which the host fills in from this: what every player sees, and the station's id, so its owner's
    // inventory can be given the rest (StationItem.owned). An otherwise default station picks blank, so it stacks with fresh ones.
    @Override protected void collectImplicitComponents(DataComponentMap.Builder components) {
        if (!unchanged()) components.set(Stations.STATION_DATA.get(), station.shown().withIdentity(station.id(), ""));
    }

    private boolean unchanged() { return station.settings().withName("").equals(Station.BLANK); }

    /**
     * Server: makes stack the item this station drops when breaker breaks it. Its owner, or their agent, keeps all its
     * settings, and a machine breaks it for its owner; anyone else gets a plain station, since stations are tied to their owner.
     */
    void drop(ItemStack stack, @Nullable Entity breaker) {
        stack.remove(Stations.STATION_DATA.get());
        stack.remove(Stations.STATION_OWNER.get());
        var owner = owner();
        var actor = Stations.actor(breaker);
        if (unchanged() || actor != null && !actor.equals(owner)) return;
        stack.set(Stations.STATION_DATA.get(), station.settings());
        if (owner != null) stack.set(Stations.STATION_OWNER.get(), owner);
    }

    /** Server: the block is gone, so the index forgets it. */
    void removed() { index().removed(this); }

    //? if >=1.21.5 {
    /** However the block goes, including commands, the index forgets it. Unloading isn't removal. */
    @Override public void preRemoveSideEffects(BlockPos pos, BlockState state) {
        super.preRemoveSideEffects(pos, state);
        removed();
    }
    //?}

    // Neither travels in an item or a creative pick: whoever places one owns the new station.
    //? if >=1.21.6 {
    @Override public void removeComponentsFromTag(ValueOutput output) { output.discard("station"); output.discard("owner"); }
    //?} else
    //@Override public void removeComponentsFromTag(CompoundTag tag) { tag.remove("station"); tag.remove("owner"); }

    /** Every client gets only what every player sees; its owner's client reads the rest from the world info. */
    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        var tag = new CompoundTag();
        Station.CODEC.encodeStart(NbtOps.INSTANCE, station.shown()).ifSuccess(value -> tag.put("station", value));
        tag.putString("projectColor", projectColor);
        return tag;
    }

    //? if >=1.21.6 {
    @Override public void handleUpdateTag(ValueInput input) {
        super.handleUpdateTag(input);
        redraw();
    }

    @Override public void onDataPacket(Connection connection, ValueInput input) {
        super.onDataPacket(connection, input);
        redraw();
    }
    //?} else {
    /*@Override public void handleUpdateTag(CompoundTag tag, HolderLookup.Provider registries) {
        super.handleUpdateTag(tag, registries);
        redraw();
    }

    @Override public void onDataPacket(Connection connection, ClientboundBlockEntityDataPacket packet, HolderLookup.Provider registries) {
        super.onDataPacket(connection, packet, registries);
        redraw();
    }
    *///?}

    private void redraw() {
        if (level != null) level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_IMMEDIATE);
    }

    @Override public Packet<ClientGamePacketListener> getUpdatePacket() { return ClientboundBlockEntityDataPacket.create(this); }
}
