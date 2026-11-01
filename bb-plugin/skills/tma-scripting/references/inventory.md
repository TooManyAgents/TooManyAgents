# Inventory and slots

These add to the core interfaces in SKILL.md. `store`, `take`, `equip` and `toss` cover most needs; use exact slots for a specific stack or an unusual menu.

Inventory operations run one at a time. Between clicks the menu and cursor are checked against the game; a known failure tries to put the cursor back without tossing, and attaches any recovery failure as `error.recoveryError`. An unknown outcome blocks further inventory work. Completed steps are not rolled back.

- **Slots** in the player inventory: hotbar 36-44, offhand 45, armor 5-8. Open menus have their own layout; read `window.slots`, `inventoryStart`, `inventoryEnd` (exclusive), `hotbarStart` and `selectedItem` (the cursor).
- `clickWindow(slot, button, mode)` supports PICKUP (0), QUICK_MOVE (1), SWAP (2), CLONE (3) and THROW (4); button is 0 or 1, SWAP takes a hotbar index or 40 for the offhand. Slot -999 drops the cursor. `moveSlotItem(from, to)` moves an exact stack within the current menu.
- `setQuickBarSlot(0..8)` selects the hotbar slot. `tossStack(item)` drops that exact stack.
- **Variants**: use `null` metadata for modern items. Type or name matches can hit several component variants; pick exact slots to choose one. `components` and `removedComponents` are the stack's serialized patch; `componentMap` indexes it.
- `openBlock` and `openEntity` open any menu; with a short body, pass a visible face and hit point, e.g. `openBlock(block, new Vec3(-1, 0, 0), new Vec3(0, 0.5, 0.5))`.
- Window events: `updateSlot(slot, before, after)`, `close()` and, for workstations, `ready()`.

<!-- api -->
```ts
interface Bot {
  // Inventory and containers
  unequip(destination: EquipDestination): Promise<void>;   // Move the equipped stack back to inventory.
  quickBarSlot: number | null;   // Selected hotbar index, from 0 to 8.
  clickWindow(slot: number, button: number, mode: 0 | 1 | 2 | 3 | 4): Promise<void>;   // PICKUP, QUICK_MOVE, SWAP, CLONE, THROW
  moveSlotItem(source: number, destination: number): Promise<void>;   // Move a stack between slots in the current window.
  setQuickBarSlot(slot: number): void;   // 0..8
  tossStack(item: Item): Promise<void>;   // Drop the entire observed stack.
  openBlock(block: Block, direction?: Vec3, cursorPos?: Vec3): Promise<Window>;   // Open the menu belonging to a block.
  openEntity(entity: Entity): Promise<Window>;   // Open the menu belonging to an entity.
}

interface Item {
  displayName: string;
  type: number;
  stackSize: number;   // Maximum count in one stack.
  slot?: number;   // Slot containing this stack.
  customName: unknown;   // text component or null
  customLore: unknown;   // text components or null
  enchants: unknown;   // native enchantment component data
  durabilityUsed: number | null;   // Damage already taken, or null for items without durability.
  maxDurability?: number;   // Total durability when this item can take damage.
  metadata: number;
  components: unknown[];   // Components added by the stack’s native patch.
  removedComponents: unknown[];   // Components removed by the stack’s native patch.
  componentMap: Map<string, { type: string; data: unknown }>;   // Look up a component by its protocol name.
  nbt: unknown;   // Legacy NBT attached to this stack.
  repairCost: number;   // Cost from previous anvil work.
  spawnEggMobName: string;   // Mob registry name derived from the spawn egg name.
  blocksCanDestroy: unknown;   // Block names in the stack’s CanDestroy tag.
  blocksCanPlaceOn: unknown;   // Block names in the stack’s CanPlaceOn tag.
}

interface Window {
  type: string;
  title: string | { type: string; value: unknown };   // Plain inventory title or the native text component for an open menu.
  slots: (Item | null)[];   // All slots in menu order. Empty slots contain null.
  selectedItem: Item | null;   // cursor stack
  inventoryStart: number;   // First player inventory slot in this window.
  inventoryEnd: number;   // exclusive
  hotbarStart: number;   // First hotbar slot in this window.
  craftingResultSlot: number;   // Result slot, or -1 when absent.
  containerCount(item: number | string | ((item: Item) => boolean), metadata?: number | null): number;   // Count matching items in the container part of the window.
  findInventoryItem(typeOrName: number | string, metadata?: number | null, notFull?: boolean): Item | null;   // Find the first matching player stack, or null.
  findContainerItem(typeOrName: number | string, metadata?: number | null, notFull?: boolean): Item | null;   // Find the first matching container stack, or null.
  firstEmptyInventorySlot(hotbarFirst?: boolean): number | null;   // Find a free player slot, optionally searching the hotbar first.
  firstEmptyHotbarSlot(): number | null;   // Return a free hotbar slot, or null if full.
  firstEmptyContainerSlot(): number | null;   // Return a free container slot, or null if full.
  emptySlotCount(): number;   // Count free player inventory slots.
  on(event: 'updateSlot', listener: (slot: number, before: Item | null, after: Item | null) => void): Window;
  on(event: 'close' | 'ready', listener: () => void): Window;
  once(event: 'updateSlot' | 'close' | 'ready', listener: (...args: never[]) => void): Window;   // Listen for the next matching event.
  off(event: 'updateSlot' | 'close' | 'ready', listener: (...args: never[]) => void): Window;   // Remove a listener.
}
```
<!-- /api -->
