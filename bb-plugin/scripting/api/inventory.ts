import type { Vec3 } from 'vec3';
import type { Block, Entity } from './index.js';

export interface InventoryAPI {
  /** @core */
  heldItem: Item | null;
  /** @core */
  inventory: Window;
  /** open menu, or null @core */
  currentWindow: Window | null;
  /** destination defaults to the hand @core */
  equip(item: Item | number | string, destination?: EquipDestination): Promise<void>;
  unequip(destination: EquipDestination): Promise<void>;
  /** count default 1; flies the way you look, and you pick it up again 2 s later if it lands within a block of you, as when thrown at a wall @core */
  toss(itemType: number | string, metadata: number | null, count?: number): Promise<void>;
  /** walk up to a player, or an agent in view (its name or id), and toss matching items, default all; count is the total across every match. Rejects when they don't reach that player, as when they hit a wall and fall back @core */
  give(player: Entity | string, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;
  /** doesn't walk; approach first @core */
  openContainer(target: Block | Entity, direction?: Vec3, cursorPos?: Vec3): Promise<Window>;
  /** walk to the container and deposit matching items, default all; returns what moved @core */
  store(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;
  /** walk to the container and withdraw matching items, default all; returns what moved @core */
  take(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;
  /** selected hotbar index, 0-8 */
  quickBarSlot: number | null;
  /** mode 0 PICKUP, 1 QUICK_MOVE, 2 SWAP, 3 CLONE, 4 THROW; slot -999 with PICKUP drops the cursor */
  clickWindow(slot: number, button: number, mode: 0 | 1 | 2 | 3 | 4): Promise<void>;
  /** within the open menu, or the inventory */
  moveSlotItem(source: number, destination: number): Promise<void>;
  /** 0-8 */
  setQuickBarSlot(slot: number): void;
  /** drops this exact stack and closes any open menu */
  tossStack(item: Item): Promise<void>;
  /** opens any block's menu, not only storage; doesn't walk */
  openBlock(block: Block, direction?: Vec3, cursorPos?: Vec3): Promise<Window>;
  /** doesn't walk; sneak first for a tamed horse, donkey or llama's inventory: an unsneaked click mounts it */
  openEntity(entity: Entity): Promise<Window>;
}

export interface Item {
  /** @core */
  name: string;
  displayName: string;
  type: number;
  /** @core */
  count: number;
  /** how many this stack can hold, its own max_stack_size component included */
  stackSize: number;
  /** index in its window's slots */
  slot?: number;
  /** text component or null */
  customName: unknown;
  /** text components or null */
  customLore: unknown;
  /** { enchantments: [{ id, level }] } or []; id indexes bot.nativeRegistries['minecraft:enchantment']. Enchanted books keep theirs in componentMap 'stored_enchantments' */
  enchants: unknown;
  /** damage taken; null without durability */
  durabilityUsed: number | null;
  maxDurability?: number;
  metadata: number;
  /** what this stack adds to its item's default components */
  components: unknown[];
  /** default components this stack removes */
  removedComponents: unknown[];
  /** components by type, e.g. 'damage', 'custom_name', 'enchantments'; a potion's 'potion_contents' potionId indexes bot.nativeRegistries['minecraft:potion'] (e.g. 'swiftness', 'long_swiftness'); a shulker box's 'container' contents are the stacks inside, itemId indexing bot.registry.items. A Map, so JSON.stringify shows {}: spread it */
  componentMap: Map<string, { type: string; data: unknown }>;
  /** null: observed stacks keep their data in components */
  nbt: unknown;
  /** extra anvil cost from earlier anvil work */
  repairCost: number;
  spawnEggMobName: string;
  /** from legacy NBT, so empty on observed stacks; see componentMap 'can_break' */
  blocksCanDestroy: unknown;
  /** from legacy NBT, so empty on observed stacks; see componentMap 'can_place_on' */
  blocksCanPlaceOn: unknown;
}

export interface Window {
  /** your inventory part @core */
  items(): Item[];
  /** the container part @core */
  containerItems(): Item[];
  /** in your inventory part @core */
  count(item: number | string | ((item: Item) => boolean), metadata?: number | null): number;
  /** container to inventory, count default 1 @core */
  withdraw(itemType: number | string, metadata: number | null, count?: number, nbt?: unknown): Promise<void>;
  /** inventory to container, count default 1 @core */
  deposit(itemType: number | string, metadata: number | null, count?: number, nbt?: unknown): Promise<void>;
  /** @core */
  close(): Promise<void>;
  type: string;
  /** a string for the inventory, a text component for a menu */
  title: string | { type: string; value: unknown };
  slots: (Item | null)[];
  /** cursor stack */
  selectedItem: Item | null;
  /** first slot of your inventory part */
  inventoryStart: number;
  /** exclusive */
  inventoryEnd: number;
  hotbarStart: number;
  /** -1 when there is none */
  craftingResultSlot: number;
  /** what each clickButton index makes, in order: a stonecutter's cuts ({ name: 'stone_slab', count: 2 }) or a loom's patterns ({ name: 'flower' }); empty for other windows */
  buttons: { name: string; count?: number }[];
  /** press a menu button as a player clicks it: a stonecutter's cut or a loom's pattern by its index in buttons, then take the result from the output slot; a lectern's 1 previous page, 2 next page, 3 take the book */
  clickButton(index: number): Promise<void>;
  containerCount(item: number | string | ((item: Item) => boolean), metadata?: number | null): number;
  /** first match in your inventory part; notFull skips full stacks */
  findInventoryItem(typeOrName: number | string, metadata?: number | null, notFull?: boolean): Item | null;
  /** first match in the container part; notFull skips full stacks */
  findContainerItem(typeOrName: number | string, metadata?: number | null, notFull?: boolean): Item | null;
  /** hotbarFirst defaults to true */
  firstEmptyInventorySlot(hotbarFirst?: boolean): number | null;
  firstEmptyHotbarSlot(): number | null;
  firstEmptyContainerSlot(): number | null;
  /** empty slots in your inventory part */
  emptySlotCount(): number;
  on(event: 'updateSlot', listener: (slot: number, before: Item | null, after: Item | null) => void): Window;
  on(event: 'close' | 'ready', listener: () => void): Window;
  once(event: 'updateSlot' | 'close' | 'ready', listener: (...args: never[]) => void): Window;
  off(event: 'updateSlot' | 'close' | 'ready', listener: (...args: never[]) => void): Window;
}

/** @core */
export type EquipDestination = 'hand' | 'off-hand' | 'head' | 'torso' | 'legs' | 'feet';

/** names or ids, a list of either, or a predicate @core */
export type ItemMatch = string | number | (string | number)[] | ((item: Item) => boolean);
