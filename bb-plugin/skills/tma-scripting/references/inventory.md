# Inventory and slots

`store`, `take`, `equip` and `toss` cover most needs; use exact slots for a specific stack or an unusual menu.

Inventory calls run one at a time, in call order. A failed one tries to put the cursor stack back without tossing it, and sets `error.recoveryError` if that fails too; completed steps are not rolled back. After an unknown outcome every inventory call fails.

- **Slots** in the player inventory: armor 5-8 (head to feet), main 9-35, hotbar 36-44, offhand 45. An open menu has its own layout; its `inventoryStart` and `inventoryEnd` say where your part is.
- `clickWindow` buttons: 0 (left) or 1 (right); SWAP takes a hotbar index 0-8, or 40 for the offhand; CLONE takes 2.
- **Variants**: pass `null` metadata. A name or type matches every component variant of an item (any enchanted sword, say); to choose one, use its exact slot.
- As a short mob, pass `openBlock` a visible face and hit point, e.g. `openBlock(block, new Vec3(-1, 0, 0), new Vec3(0, 0.5, 0.5))`.
- Window events: `updateSlot(slot, before, after)`, `close()` and `ready()`, each time an enchanting table's offers arrive for the item put in it (a villager's trades are already there when `openVillager` returns).

<!-- api -->
```ts
interface Bot {
  // Inventory and containers
  unequip(destination: EquipDestination): Promise<void>;
  quickBarSlot: number | null;   // selected hotbar index, 0-8
  clickWindow(slot: number, button: number, mode: 0 | 1 | 2 | 3 | 4): Promise<void>;   // mode 0 PICKUP, 1 QUICK_MOVE, 2 SWAP, 3 CLONE, 4 THROW; slot -999 with PICKUP drops the cursor
  moveSlotItem(source: number, destination: number): Promise<void>;   // within the open menu, or the inventory
  setQuickBarSlot(slot: number): void;   // 0-8
  tossStack(item: Item): Promise<void>;   // drops this exact stack and closes any open menu
  openBlock(block: Block, direction?: Vec3, cursorPos?: Vec3): Promise<Window>;   // opens any block's menu, not only storage; doesn't walk
  openEntity(entity: Entity): Promise<Window>;   // doesn't walk; sneak first for a tamed horse, donkey or llama's inventory: an unsneaked click mounts it
}

interface Item {
  displayName: string;
  type: number;
  stackSize: number;   // how many this stack can hold, its own max_stack_size component included
  slot?: number;   // index in its window's slots
  customName: unknown;   // text component or null
  customLore: unknown;   // text components or null
  enchants: unknown;   // { enchantments: [{ id, level }] } or []; id indexes bot.nativeRegistries['minecraft:enchantment']. Enchanted books keep theirs in componentMap 'stored_enchantments'
  durabilityUsed: number | null;   // damage taken; null without durability
  maxDurability?: number;
  metadata: number;
  components: unknown[];   // what this stack adds to its item's default components
  removedComponents: unknown[];   // default components this stack removes
  componentMap: Map<string, { type: string; data: unknown }>;   // components by type, e.g. 'damage', 'custom_name', 'enchantments'; a potion's 'potion_contents' potionId indexes bot.nativeRegistries['minecraft:potion'] (e.g. 'swiftness', 'long_swiftness'); a shulker box's 'container' contents are the stacks inside, itemId indexing bot.registry.items. A Map, so JSON.stringify shows {}: spread it
  nbt: unknown;   // null: observed stacks keep their data in components
  repairCost: number;   // extra anvil cost from earlier anvil work
  spawnEggMobName: string;
  blocksCanDestroy: unknown;   // from legacy NBT, so empty on observed stacks; see componentMap 'can_break'
  blocksCanPlaceOn: unknown;   // from legacy NBT, so empty on observed stacks; see componentMap 'can_place_on'
}

interface Window {
  type: string;
  title: string | { type: string; value: unknown };   // a string for the inventory, a text component for a menu
  slots: (Item | null)[];
  selectedItem: Item | null;   // cursor stack
  inventoryStart: number;   // first slot of your inventory part
  inventoryEnd: number;   // exclusive
  hotbarStart: number;
  craftingResultSlot: number;   // -1 when there is none
  buttons: { name: string; count?: number }[];   // what each clickButton index makes, in order: a stonecutter's cuts ({ name: 'stone_slab', count: 2 }) or a loom's patterns ({ name: 'flower' }); empty for other windows
  clickButton(index: number): Promise<void>;   // press a menu button as a player clicks it: a stonecutter's cut or a loom's pattern by its index in buttons, then take the result from the output slot; a lectern's 1 previous page, 2 next page, 3 take the book
  containerCount(item: number | string | ((item: Item) => boolean), metadata?: number | null): number;
  findInventoryItem(typeOrName: number | string, metadata?: number | null, notFull?: boolean): Item | null;   // first match in your inventory part; notFull skips full stacks
  findContainerItem(typeOrName: number | string, metadata?: number | null, notFull?: boolean): Item | null;   // first match in the container part; notFull skips full stacks
  firstEmptyInventorySlot(hotbarFirst?: boolean): number | null;   // hotbarFirst defaults to true
  firstEmptyHotbarSlot(): number | null;
  firstEmptyContainerSlot(): number | null;
  emptySlotCount(): number;   // empty slots in your inventory part
  on(event: 'updateSlot', listener: (slot: number, before: Item | null, after: Item | null) => void): Window;
  on(event: 'close' | 'ready', listener: () => void): Window;
  once(event: 'updateSlot' | 'close' | 'ready', listener: (...args: never[]) => void): Window;
  off(event: 'updateSlot' | 'close' | 'ready', listener: (...args: never[]) => void): Window;
}
```
<!-- /api -->
