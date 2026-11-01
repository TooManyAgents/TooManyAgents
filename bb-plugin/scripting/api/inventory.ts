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
  /** Move the equipped stack back to inventory. */
  unequip(destination: EquipDestination): Promise<void>;
  /** count default 1 @core */
  toss(itemType: number | string, metadata: number | null, count?: number): Promise<void>;
  /** walk up to the player and toss matching items, default all @core */
  give(player: Entity | string, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;
  /** doesn't walk; approach first @core */
  openContainer(target: Block | Entity, direction?: Vec3, cursorPos?: Vec3): Promise<Window>;
  /** walk to the container and deposit matching items, default all; returns what moved @core */
  store(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;
  /** walk to the container and withdraw matching items, default all; returns what moved @core */
  take(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;
  /** Selected hotbar index, from 0 to 8. */
  quickBarSlot: number | null;
  /** PICKUP, QUICK_MOVE, SWAP, CLONE, THROW */
  clickWindow(slot: number, button: number, mode: 0 | 1 | 2 | 3 | 4): Promise<void>;
  /** Move a stack between slots in the current window. */
  moveSlotItem(source: number, destination: number): Promise<void>;
  /** 0..8 */
  setQuickBarSlot(slot: number): void;
  /** Drop the entire observed stack. */
  tossStack(item: Item): Promise<void>;
  /** Open the menu belonging to a block. */
  openBlock(block: Block, direction?: Vec3, cursorPos?: Vec3): Promise<Window>;
  /** Open the menu belonging to an entity. */
  openEntity(entity: Entity): Promise<Window>;
}

export interface Item {
  /** @core */
  name: string;
  displayName: string;
  type: number;
  /** @core */
  count: number;
  /** Maximum count in one stack. */
  stackSize: number;
  /** Slot containing this stack. */
  slot?: number;
  /** text component or null */
  customName: unknown;
  /** text components or null */
  customLore: unknown;
  /** native enchantment component data */
  enchants: unknown;
  /** Damage already taken, or null for items without durability. */
  durabilityUsed: number | null;
  /** Total durability when this item can take damage. */
  maxDurability?: number;
  metadata: number;
  /** Components added by the stack’s native patch. */
  components: unknown[];
  /** Components removed by the stack’s native patch. */
  removedComponents: unknown[];
  /** Look up a component by its protocol name. */
  componentMap: Map<string, { type: string; data: unknown }>;
  /** Legacy NBT attached to this stack. */
  nbt: unknown;
  /** Cost from previous anvil work. */
  repairCost: number;
  /** Mob registry name derived from the spawn egg name. */
  spawnEggMobName: string;
  /** Block names in the stack’s CanDestroy tag. */
  blocksCanDestroy: unknown;
  /** Block names in the stack’s CanPlaceOn tag. */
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
  /** Plain inventory title or the native text component for an open menu. */
  title: string | { type: string; value: unknown };
  /** All slots in menu order. Empty slots contain null. */
  slots: (Item | null)[];
  /** cursor stack */
  selectedItem: Item | null;
  /** First player inventory slot in this window. */
  inventoryStart: number;
  /** exclusive */
  inventoryEnd: number;
  /** First hotbar slot in this window. */
  hotbarStart: number;
  /** Result slot, or -1 when absent. */
  craftingResultSlot: number;
  /** Count matching items in the container part of the window. */
  containerCount(item: number | string | ((item: Item) => boolean), metadata?: number | null): number;
  /** Find the first matching player stack, or null. */
  findInventoryItem(typeOrName: number | string, metadata?: number | null, notFull?: boolean): Item | null;
  /** Find the first matching container stack, or null. */
  findContainerItem(typeOrName: number | string, metadata?: number | null, notFull?: boolean): Item | null;
  /** Find a free player slot, optionally searching the hotbar first. */
  firstEmptyInventorySlot(hotbarFirst?: boolean): number | null;
  /** Return a free hotbar slot, or null if full. */
  firstEmptyHotbarSlot(): number | null;
  /** Return a free container slot, or null if full. */
  firstEmptyContainerSlot(): number | null;
  /** Count free player inventory slots. */
  emptySlotCount(): number;
  on(event: 'updateSlot', listener: (slot: number, before: Item | null, after: Item | null) => void): Window;
  on(event: 'close' | 'ready', listener: () => void): Window;
  /** Listen for the next matching event. */
  once(event: 'updateSlot' | 'close' | 'ready', listener: (...args: never[]) => void): Window;
  /** Remove a listener. */
  off(event: 'updateSlot' | 'close' | 'ready', listener: (...args: never[]) => void): Window;
}

/** @core */
export type EquipDestination = 'hand' | 'off-hand' | 'head' | 'torso' | 'legs' | 'feet';

/** names or ids, a list of either, or a predicate @core */
export type ItemMatch = string | number | (string | number)[] | ((item: Item) => boolean);
