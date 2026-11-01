import type { Block, Item, Window, Entity } from './index.js';

export interface WorkstationsAPI {
  /** Open a furnace, smoker, or blast furnace. */
  openFurnace(block: Block): Promise<Furnace>;
  /** Open the table and observe the available offers. */
  openEnchantmentTable(block: Block): Promise<EnchantmentTable>;
  /** Open an anvil to rename or combine items. */
  openAnvil(block: Block): Promise<Anvil>;
  /** Open the villager’s trading window. */
  openVillager(entity: Entity): Promise<Villager>;
}

export interface Furnace extends Window {
  /** Read the stack being smelted. */
  inputItem(): Item | null;
  /** Read the stack in the fuel slot. */
  fuelItem(): Item | null;
  /** Stack produced by the operation. */
  outputItem(): Item | null;
  /** Fraction of the current fuel burn remaining. */
  fuel: number;
  /** fractions 0..1 */
  progress: number;
  /** Transfer items into the input slot. */
  putInput(itemType: number, metadata: number | null, count: number): Promise<void>;
  /** Transfer items into the fuel slot. */
  putFuel(itemType: number, metadata: number | null, count: number): Promise<void>;
  /** Move the input stack into inventory. */
  takeInput(): Promise<Item>;
  /** Move the fuel stack into inventory. */
  takeFuel(): Promise<Item>;
  /** Move the finished stack into inventory. */
  takeOutput(): Promise<Item>;
  /** Seconds of burn time remaining. */
  fuelSeconds: number;
  /** remaining */
  progressSeconds: number;
  /** ticks */
  totalProgress: number;
}

export interface Villager extends Window {
  /** Observed offers, or null until the merchant sends them. */
  trades: Trade[] | null;
  /** times ≤ 256; omitted = all remaining */
  trade(index: number, times?: number): Promise<void>;
  /** Currently selected offer, or null. */
  selectedTrade: Trade | null;
}

export interface Trade {
  /** First payment stack with the current price adjustment. */
  costA: Item;
  /** Second payment stack, or null when only one is required. */
  inputItem2: Item | null;
  /** Stack produced by the operation. */
  outputItem: Item;
  /** Whether the offer is sold out. */
  tradeDisabled: boolean;
  /** Base cost of the first input stack. */
  inputItem1: Item;
  /** Number of times the offer has been used. */
  nbTradeUses: number;
  /** Maximum uses before the offer sells out. */
  maximumNbTradeUses: number;
  /** Demand adjustment reported by the merchant. */
  demand: number;
  /** Special price adjustment reported by the merchant. */
  specialPrice: number;
  /** Multiplier used to adjust the price for demand. */
  priceMultiplier: number;
  /** Experience awarded to the merchant. */
  xp: number;
  /** Whether the trade also rewards player experience. */
  rewardExp: boolean;
}

export interface EnchantmentTable extends Window {
  /** 3 offers */
  enchantments: { level: number; expected: { enchant: number; level: number } }[];
  /** Read the item in the enchantment slot. */
  targetItem(): Item | null;
  /** Move the item to the enchantment slot. */
  putTargetItem(item: Item): Promise<void>;
  /** Move lapis lazuli to the payment slot. */
  putLapis(item: Item): Promise<void>;
  /** Choose one of the three offers and return the enchanted item. */
  enchant(choice: 0 | 1 | 2): Promise<Item>;
  /** Move the target stack back to inventory. */
  takeTargetItem(): Promise<Item>;
  /** Enchantment seed reported by the table. */
  xpseed: number;
}

export interface Anvil extends Window {
  /** name ≤ 35 chars */
  rename(item: Item, name: string): Promise<void>;
  /** Combine the two items, optionally naming the result. */
  combine(first: Item, second: Item, name?: string): Promise<void>;
}
