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

/** A placed station's record. Its settings travel with the item; id and occupant stay with the placed block. */
public final class StationBlockEntity extends BlockEntity {
    private Station station = Station.BLANK;
    private String projectColor = "";
    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    public StationBlockEntity(BlockPos pos, BlockState state) {
        super(Stations.STATION_ENTITY.get(), pos, state);
    }

    public Station station() { return station; }
    public String projectColor() { return projectColor; }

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
            refreshAppearance();
        }
    }

    void refreshAppearance() {
        if (!(level instanceof ServerLevel) || !level.isLoaded(worldPosition)) return;
        projectColor = index().color(station);
        var status = station.projectId().isEmpty() ? StationBlock.Status.UNLINKED
            : station.occupied() ? StationBlock.Status.OCCUPIED : StationBlock.Status.LINKED;
        var state = getBlockState();
        if (state.getValue(StationBlock.STATUS) != status)
            level.setBlock(worldPosition, state.setValue(StationBlock.STATUS, status), Block.UPDATE_ALL);
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
    }

    String dimension() { return level.dimension().location().toString(); }
    MinecraftServer server() { return level.getServer(); }
    private StationIndex index() { return StationIndex.get(server()); }

    @Override public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel) index().added(this);
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        newer = toomanyagents.TooManyAgents.newer(tag) ? tag.copy() : null;
        projectColor = tag.getString("projectColor");
        station = Station.CODEC.parse(NbtOps.INSTANCE, tag.get("station")).result().orElse(Station.BLANK)
            .withProject(tag.getString("projectId"));
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (newer != null) { tag.merge(newer); return; }
        Station.CODEC.encodeStart(NbtOps.INSTANCE, station).ifSuccess(value -> tag.put("station", value));
        tag.putInt("format", toomanyagents.TooManyAgents.SAVE_FORMAT);
    }

    // A placed item brings its settings; the id and occupant come from the index once the block joins the level.
    @Override protected void applyImplicitComponents(DataComponentInput input) {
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
     * settings; anyone else gets what every player sees. A machine or a command breaks it for its owner.
     */
    void drop(ItemStack stack, @Nullable Entity breaker) {
        stack.remove(Stations.STATION_DATA.get());
        stack.remove(Stations.STATION_OWNER.get());
        if (unchanged()) return;
        var owner = owner();
        var actor = Stations.actor(breaker);
        if (actor != null && !actor.equals(owner)) stack.set(Stations.STATION_DATA.get(), station.shown().settings());
        else {
            stack.set(Stations.STATION_DATA.get(), station.settings());
            if (owner != null) stack.set(Stations.STATION_OWNER.get(), owner);
        }
    }

    // Whose it was when the block went: a survival break makes its drops after the index has forgotten it.
    private UUID removedOwner;

    private UUID owner() {
        return removedOwner != null ? removedOwner : Stations.owner(server(), index().owner(station.id()));
    }

    /** Server: the block is gone, so the index forgets it. */
    void removed() {
        removedOwner = owner();
        index().removed(this);
    }

    @Override public void removeComponentsFromTag(CompoundTag tag) { tag.remove("station"); }

    /** Others' clients get only what every player sees. The host's client gets the whole record while no one else can join. */
    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        if (!server().isPublished()) {
            var tag = saveCustomOnly(registries);
            tag.putString("projectId", station.projectId());
            tag.putString("projectColor", projectColor);
            return tag;
        }
        var tag = new CompoundTag();
        Station.CODEC.encodeStart(NbtOps.INSTANCE, station.shown()).ifSuccess(value -> tag.put("station", value));
        tag.putString("projectColor", projectColor);
        return tag;
    }

    @Override public void handleUpdateTag(CompoundTag tag, HolderLookup.Provider registries) {
        super.handleUpdateTag(tag, registries);
        redraw();
    }

    @Override public void onDataPacket(Connection connection, ClientboundBlockEntityDataPacket packet, HolderLookup.Provider registries) {
        super.onDataPacket(connection, packet, registries);
        redraw();
    }

    private void redraw() {
        if (level != null) level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_IMMEDIATE);
    }

    @Override public Packet<ClientGamePacketListener> getUpdatePacket() { return ClientboundBlockEntityDataPacket.create(this); }
}
