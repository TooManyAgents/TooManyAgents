package toomanyagents.stations;

import com.google.gson.JsonObject;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import toomanyagents.ProjectColor;

/** A portable project marker. Its reference resolves through its owner's BB (StationIndex.Catalog). */
public final class ProjectBlockEntity extends BlockEntity {
    private String id = "", projectRef = "", projectId = "", color = "";
    // Who placed it, as saved: read through owner().
    private UUID owner;
    // Set when a newer version saved this, which is then written back unchanged.
    private CompoundTag newer;

    public ProjectBlockEntity(BlockPos pos, BlockState state) {
        super(Stations.PROJECT_ENTITY.get(), pos, state);
    }

    public String id() { return id; }
    public String projectRef() { return projectRef; }
    public String projectId() { return projectId; }
    public boolean projectMissing() { return !projectRef.isEmpty() && projectId.isEmpty(); }
    public JsonObject json() {
        var result = new JsonObject();
        result.addProperty("id", id);
        result.addProperty("projectRef", projectRef);
        result.addProperty("projectId", projectId);
        result.addProperty("projectMissing", projectMissing());
        result.addProperty("color", color);
        return result;
    }
    public String color() { return color; }
    /** Server: whose it is (Stations.owner). */
    public UUID owner() { return Stations.owner(level.getServer(), owner); }

    /** Server: sets one of the player's BB projects, never a world project, or clears it with a blank id. The tint is its color. */
    public void setProject(UUID player, String projectId) {
        var index = StationIndex.get(level.getServer());
        projectId = projectId.strip();
        projectRef = index.attach(player, projectId);
        binding(projectId, index.color(player, projectId));
        changed();
    }

    /** Server: a player placed it, so it is theirs and resolves through their BB. */
    void placedBy(UUID owner) {
        this.owner = owner;
        setChanged();
        StationIndex.get(level.getServer()).resolve(this);
    }

    void identify() {
        if (!id.isEmpty()) return;
        id = UUID.randomUUID().toString();
        setChanged();
    }

    void binding(String projectId, String color) {
        color = ProjectColor.valid(color) ? color : "";
        if (this.projectId.equals(projectId) && this.color.equals(color)) {
            refreshAppearance();
            return;
        }
        this.projectId = projectId;
        this.color = color;
        changed();
    }

    private void changed() {
        setChanged();
        refreshAppearance();
        if (level != null) level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
    }

    private void refreshAppearance() {
        if (!(level instanceof ServerLevel) || !level.isLoaded(worldPosition)) return;
        var state = getBlockState();
        boolean linked = !projectId.isEmpty();
        if (state.getValue(ProjectBlock.LINKED) != linked)
            level.setBlock(worldPosition, state.setValue(ProjectBlock.LINKED, linked), Block.UPDATE_ALL);
    }

    @Override public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel server) StationIndex.get(server.getServer()).projectBlockLoaded(this);
    }

    @Override public void setRemoved() {
        super.setRemoved();
        if (level instanceof ServerLevel server) StationIndex.get(server.getServer()).projectBlockUnloaded(this);
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        newer = toomanyagents.TooManyAgents.newer(tag) ? tag.copy() : null;
        id = tag.getString("id");
        projectRef = tag.getString("projectRef");
        projectId = tag.getString("projectId");
        color = tag.getString("color");
        owner = tag.hasUUID("owner") ? tag.getUUID("owner") : null;
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (newer != null) { tag.merge(newer); return; }
        tag.putString("id", id);
        tag.putString("projectRef", projectRef);
        tag.putString("color", color);
        if (owner != null) tag.putUUID("owner", owner);
        tag.putInt("format", toomanyagents.TooManyAgents.SAVE_FORMAT);
    }

    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        var tag = saveCustomOnly(registries);
        tag.putString("projectId", projectId);
        return tag;
    }

    @Override public Packet<ClientGamePacketListener> getUpdatePacket() { return ClientboundBlockEntityDataPacket.create(this); }

    /** Redraws the tint when the project changes. */
    @Override public void onDataPacket(Connection connection, ClientboundBlockEntityDataPacket packet, HolderLookup.Provider registries) {
        super.onDataPacket(connection, packet, registries);
        if (level != null) level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_IMMEDIATE);
    }
}
