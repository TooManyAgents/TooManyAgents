package toomanyagents.stations;

import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** A native one-for-one operation. Only taking the preview consumes input; closing returns all unused input. */
public final class StationItemMenu extends AbstractContainerMenu {
    private final BooleanSupplier valid;
    private final UnaryOperator<ItemStack> convert;
    private final boolean server;
    /** A station's container width, which its screen draws at. */
    public static final int STATION_WIDTH = 230;
    private final SimpleContainer input = new SimpleContainer(1) {
        @Override public void setChanged() { super.setChanged(); StationItemMenu.this.slotsChanged(this); }
    };
    private final SimpleContainer output = new SimpleContainer(1);
    /** The block this was opened for, which the server tells the client. A project block has no station id. */
    private final BlockPos pos;
    private final String stationId;

    /** The client's copy; the server's result arrives as slot updates. */
    public StationItemMenu(MenuType<StationItemMenu> type, int id, Inventory inventory, RegistryFriendlyByteBuf opened) {
        this(type, id, inventory, opened.readBlockPos(), opened.readUtf(), () -> true, stack -> ItemStack.EMPTY);
    }

    /**
     * A project block's container is vanilla's width. A station's is as wide as its area row, like a beacon's, with the slots
     * centred, and has its name, a row more of buttons and its area above them.
     */
    public StationItemMenu(MenuType<StationItemMenu> type, int id, Inventory inventory, BlockPos pos, String stationId, BooleanSupplier valid, UnaryOperator<ItemStack> convert) {
        super(type, id);
        this.pos = pos;
        this.stationId = stationId;
        boolean station = type == Stations.ITEM_MENU.get();
        int below = station ? 46 : 0, across = station ? STATION_WIDTH - 176 >> 1 : 0;
        int inX = 62 + across, outX = 114 + across, slotY = 68 + below, invX = 8 + across, invY = 100 + below;
        this.valid = valid;
        this.convert = convert;
        server = !inventory.player.level().isClientSide();
        addSlot(new Slot(input, 0, inX, slotY/*? if >=26.4 {*/, Slot.Section.INPUT/*?}*/) {
            @Override public boolean mayPlace(ItemStack stack) { return stack.is(Stations.STATION_ITEM.get()); }
        });
        addSlot(new Slot(output, 0, outX, slotY/*? if >=26.4 {*/, Slot.Section.RESULT/*?}*/) {
            @Override public boolean mayPlace(ItemStack stack) { return false; }
            @Override public boolean mayPickup(Player player) { return stillValid(player) && !input.isEmpty(); }
            @Override public void onTake(Player player, ItemStack stack) {
                input.removeItem(0, 1);
                refreshResult();
                super.onTake(player, stack);
            }
        });
        for (int row=0; row<3; row++) for (int col=0; col<9; col++)
            addSlot(new Slot(inventory, 9+row*9+col, invX+col*18, invY+row*18/*? if >=26.4 {*/, Slot.Section.INVENTORY/*?}*/));
        for (int col=0; col<9; col++) addSlot(new Slot(inventory, col, invX+col*18, invY+58/*? if >=26.4 {*/, Slot.Section.HOTBAR/*?}*/));
    }

    public BlockPos pos() { return pos; }
    public String stationId() { return stationId; }

    private void refreshResult() {
        if (!server) return;
        var stack = input.getItem(0);
        output.setItem(0, valid.getAsBoolean() && stack.is(Stations.STATION_ITEM.get()) ? convert.apply(stack.copyWithCount(1)) : ItemStack.EMPTY);
    }
    @Override public void slotsChanged(Container container) { refreshResult(); }
    @Override public void broadcastChanges() { refreshResult(); super.broadcastChanges(); }
    @Override public boolean stillValid(Player player) { return valid.getAsBoolean(); }
    @Override public void clicked(int slot, int button, ContainerInput type, Player player) {
        if (!stillValid(player)) return;
        refreshResult();
        super.clicked(slot, button, type, player);
    }
    @Override public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) { return slot.container != output && super.canTakeItemForPickAll(stack, slot); }
    @Override public ItemStack quickMoveStack(Player player, int index) {
        if (index<0 || index>=slots.size() || !stillValid(player)) return ItemStack.EMPTY;
        var slot=slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        var stack=slot.getItem(); var original=stack.copy();
        boolean moved=index<2 ? moveItemStackTo(stack,2,38,index==1)
            : stack.is(Stations.STATION_ITEM.get()) ? moveItemStackTo(stack,0,1,false)
            : index<29 ? moveItemStackTo(stack,29,38,false) : moveItemStackTo(stack,2,29,false);
        if (!moved || stack.getCount()==original.getCount()) return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY); else slot.setChanged();
        slot.onTake(player,stack);
        broadcastChanges();
        return original;
    }
    @Override public void removed(Player player) {
        super.removed(player);
        if (server) { output.clearContent(); clearContainer(player,input); }
    }

    /** Retains all unrelated item components, replacing only carried station settings, which are owner's. */
    public static ItemStack copy(ItemStack input, Station station, java.util.UUID owner) {
        input.set(Stations.STATION_DATA.get(),station.settings());
        input.set(Stations.STATION_OWNER.get(),owner);
        return input;
    }
    public static ItemStack project(ItemStack input, ProjectBlockEntity project, java.util.UUID owner) {
        // Of someone else's item, only what they would keep holding it.
        var settings=StationItem.owned(input,input.getOrDefault(Stations.STATION_DATA.get(),Station.BLANK),project.getLevel().getServer(),owner);
        return copy(input,settings.withProject(project.projectId()).withProjectRef(project.projectRef()),owner);
    }
}
