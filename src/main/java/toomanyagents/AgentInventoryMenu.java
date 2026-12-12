package toomanyagents;

//? if <1.21.4
//import com.mojang.datafixers.util.Pair;
import java.util.function.BooleanSupplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Both inventories are real server containers; vanilla packets handle every transfer. */
public final class AgentInventoryMenu extends AbstractContainerMenu {
    public static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, "too_many_agents");
    public static final DeferredHolder<MenuType<?>, MenuType<AgentInventoryMenu>> TYPE =
        MENUS.register("agent_inventory", () -> IMenuTypeExtension.create(AgentInventoryMenu::new));
    public static final int PLAYER_START = 41;
    public static final int PLAYER_X = 0;
    public static final int PLAYER_Y = 107;
    public final String agentId;
    private final BooleanSupplier valid;
    private final Runnable save;
    /** Health, max health and food, synced as a furnace syncs its progress; max health is 0 for a body that can't be hurt. */
    public final ContainerData vitals;

    private AgentInventoryMenu(int id, Inventory player, RegistryFriendlyByteBuf data) {
        this(id, player, new SimpleContainer(41), data.readVarInt(), data.readUtf(), () -> true, () -> {}, new SimpleContainerData(3));
    }

    AgentInventoryMenu(int id, Inventory player, Container agent, int entityId, String agentId, BooleanSupplier valid, Runnable save, ContainerData vitals) {
        super(TYPE.get(), id);
        this.agentId = agentId;
        this.valid = valid;
        this.save = save;
        this.vitals = vitals;
        addDataSlots(vitals);
        var entity = player.player.level().getEntity(entityId);
        LivingEntity owner = agent instanceof Inventory inventory ? inventory.player
            : entity instanceof LivingEntity living ? living : player.player;
        addAgentInventory(agent, owner);
        for (int index = 0; index < 36; index++) {
            int slotY = index < 9 ? 72 : 14 + (index / 9 - 1) * 18;
            addSlot(new Slot(player, index, PLAYER_X + 8 + index % 9 * 18, PLAYER_Y + slotY/*? if >=26.4 {*/, index < 9 ? Slot.Section.HOTBAR : Slot.Section.INVENTORY/*?}*/));
        }
    }

    private void addAgentInventory(Container inventory, LivingEntity owner) {
        for (int index = 0; index < 36; index++) {
            int slotY = index < 9 ? 72 : 18 + (index / 9 - 1) * 18;
            addSlot(new Slot(inventory, index, 8 + index % 9 * 18, slotY/*? if >=26.4 {*/, Slot.Section.CONTAINER/*?}*/));
        }
        for (int index = 36; index < 40; index++) {
            EquipmentSlot armor = switch (index) { case 36 -> EquipmentSlot.FEET; case 37 -> EquipmentSlot.LEGS;
                case 38 -> EquipmentSlot.CHEST; default -> EquipmentSlot.HEAD; };
            Identifier icon = switch (armor) {
                case FEET -> InventoryMenu.EMPTY_ARMOR_SLOT_BOOTS;
                case LEGS -> InventoryMenu.EMPTY_ARMOR_SLOT_LEGGINGS;
                case CHEST -> InventoryMenu.EMPTY_ARMOR_SLOT_CHESTPLATE;
                default -> InventoryMenu.EMPTY_ARMOR_SLOT_HELMET;
            };
            addSlot(new Slot(inventory, index, 8 + (39 - index) * 18, 90/*? if >=26.4 {*/, Slot.Section.EQUIPMENT/*?}*/) {
                @Override public int getMaxStackSize() { return 1; }
                @Override public boolean mayPlace(ItemStack stack) { return stack.canEquip(armor, owner); }
                @Override public boolean mayPickup(Player player) {
                    return player.isCreative() || !EnchantmentHelper.has(getItem(), EnchantmentEffectComponents.PREVENT_ARMOR_CHANGE);
                }
                @Override public void setByPlayer(ItemStack stack, ItemStack previous) {
                    owner.onEquipItem(armor, previous, stack);
                    super.setByPlayer(stack, previous);
                }
                //? if >=1.21.4 {
                @Override public Identifier getNoItemIcon() { return icon; }
                //?} else {
                /*@Override public Pair<Identifier, Identifier> getNoItemIcon() {
                    return Pair.of(InventoryMenu.BLOCK_ATLAS, icon);
                }
                *///?}
            });
        }
        addSlot(new Slot(inventory, 40, 80, 90/*? if >=26.4 {*/, Slot.Section.EQUIPMENT/*?}*/) {
            //? if >=1.21.4 {
            @Override public Identifier getNoItemIcon() { return InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD; }
            //?} else {
            /*@Override public Pair<Identifier, Identifier> getNoItemIcon() {
                return Pair.of(InventoryMenu.BLOCK_ATLAS, InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD);
            }
            *///?}
        });
    }

    @Override public boolean stillValid(Player player) { return valid.getAsBoolean(); }

    @Override public void clicked(int slot, int button, ContainerInput click, Player player) {
        if (!stillValid(player)) return;
        super.clicked(slot, button, click, player);
        if (!player.level().isClientSide()) save.run();
    }

    @Override public ItemStack quickMoveStack(Player player, int index) {
        if (index < 0 || index >= slots.size() || !stillValid(player)) return ItemStack.EMPTY;
        Slot source = slots.get(index);
        if (!source.hasItem() || !source.mayPickup(player)) return ItemStack.EMPTY;
        ItemStack stack = source.getItem(), original = stack.copy();
        // Shift-click transfers to storage, never silently replaces somebody's equipment.
        int start = index < PLAYER_START ? PLAYER_START : 0;
        if (!moveItemStackTo(stack, start, start + 36, false)) return ItemStack.EMPTY;
        if (stack.isEmpty()) source.setByPlayer(ItemStack.EMPTY);
        else source.setChanged();
        source.onTake(player, stack);
        return original;
    }

    @Override public void removed(Player player) {
        super.removed(player); // Vanilla returns the cursor stack to the viewer, dropping overflow safely.
        if (!player.level().isClientSide()) save.run();
    }
}
