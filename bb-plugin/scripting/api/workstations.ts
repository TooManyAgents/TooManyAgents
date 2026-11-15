import type { Block, Item, Window, Entity } from './index.js';

export interface WorkstationsAPI {
  /** also a smoker or blast furnace */
  openFurnace(block: Block): Promise<Furnace>;
  openEnchantmentTable(block: Block): Promise<EnchantmentTable>;
  openAnvil(block: Block): Promise<Anvil>;
  /** villagers only, not wandering traders; trades is set once it resolves */
  openVillager(entity: Entity): Promise<Villager>;
}

export interface Furnace extends Window {
  inputItem(): Item | null;
  fuelItem(): Item | null;
  outputItem(): Item | null;
  /** fraction of the current fuel item's burn left, 0..1 */
  fuel: number;
  /** fraction of the current item done, 0..1 */
  progress: number;
  putInput(itemType: number | string, metadata: number | null, count: number): Promise<void>;
  putFuel(itemType: number | string, metadata: number | null, count: number): Promise<void>;
  takeInput(): Promise<Item>;
  takeFuel(): Promise<Item>;
  takeOutput(): Promise<Item>;
  /** seconds of burn left */
  fuelSeconds: number;
  /** seconds until the current item is done */
  progressSeconds: number;
  /** ticks one item takes */
  totalProgress: number;
}

export interface Villager extends Window {
  trades: Trade[] | null;
  /** times ≤ 256 and ≤ uses left, default all uses left; errors carry completedTrades */
  trade(index: number, times?: number): Promise<void>;
  selectedTrade: Trade | null;
}

export interface Trade {
  /** first payment as priced now: what you pay */
  costA: Item;
  /** second payment, if any */
  inputItem2: Item | null;
  outputItem: Item;
  /** sold out */
  tradeDisabled: boolean;
  /** first payment before price adjustments */
  inputItem1: Item;
  /** uses so far */
  nbTradeUses: number;
  maximumNbTradeUses: number;
  demand: number;
  specialPrice: number;
  priceMultiplier: number;
  /** experience the villager gains */
  xp: number;
  /** whether you also gain experience */
  rewardExp: boolean;
}

export interface EnchantmentTable extends Window {
  /** three offers: level is the XP level it needs, ≤ 0 for no offer; expected is the enchantment the table hints at */
  enchantments: { level: number; expected: { enchant: number; level: number } }[];
  targetItem(): Item | null;
  putTargetItem(item: Item): Promise<void>;
  putLapis(item: Item): Promise<void>;
  /** pays the game's costs and returns the enchanted item */
  enchant(choice: 0 | 1 | 2): Promise<Item>;
  takeTargetItem(): Promise<Item>;
  xpseed: number;
}

export interface Anvil extends Window {
  /** name ≤ 35 chars; takes the result into your inventory */
  rename(item: Item, name: string): Promise<void>;
  /** takes the result into your inventory */
  combine(first: Item, second: Item, name?: string): Promise<void>;
}
