# Workstations and recipes

These add to the core interfaces in SKILL.md. Open a workstation with whichever face the body can see after `bot.approach(block)`; `block_face_obstructed` names what is in the way.

```js
const furnace = await bot.openFurnace(bot.findBlock({ matching: 'furnace' }));
await furnace.putFuel('coal', null, 1);
await furnace.putInput('raw_iron', null, 3);
for (let t = 0; t < 700 && (furnace.outputItem()?.count ?? 0) < 3; t += 20) await bot.waitForTicks(20);
await furnace.takeOutput();
await furnace.close();
```

- **Furnaces** (also smokers and blast furnaces): one item takes 10 s of game time (200 ticks), and smelting continues with the window closed. `fuel` and `progress` are fractions; `fuelSeconds` and `progressSeconds` are what remains.
- **Enchanting**: `enchantments` holds three offers `{ level, expected: { enchant, level } }`, which may be unavailable (level -1). `enchant(choice)` takes 0-2, pays the game's costs and returns the item.
- **Anvils** take observed Items; names are at most 35 characters. The game decides the result and its cost.
- **Villagers**: `trades` lists offers with `inputItem1` (base cost), `costA` (actual first payment), optional `inputItem2`, `outputItem` and `tradeDisabled`. `trade(index, times)` runs up to 256 times; omitted means all remaining. Errors carry `completedTrades`.
- **Recipes**: `craft('name')` is enough for almost everything. `recipesFor` and `recipesAll` return planning data whose `delta` is the net inventory change of one craft; the game's menu decides what actually happens.

<!-- api -->
```ts
interface Bot {
  // Workstations
  openFurnace(block: Block): Promise<Furnace>;   // Open a furnace, smoker, or blast furnace.
  openEnchantmentTable(block: Block): Promise<EnchantmentTable>;   // Open the table and observe the available offers.
  openAnvil(block: Block): Promise<Anvil>;   // Open an anvil to rename or combine items.
  openVillager(entity: Entity): Promise<Villager>;   // Open the villager’s trading window.

  // Crafting
  recipesFor(item: number | string, metadata: number | null, minResultCount: number | null, craftingTable: Block | boolean | null): Recipe[];   // affordable now
  recipesAll(item: number | string, metadata: number | null, craftingTable: Block | boolean | null): Recipe[];   // List matching recipes regardless of available ingredients.
}

interface Furnace extends Window {
  inputItem(): Item | null;   // Read the stack being smelted.
  fuelItem(): Item | null;   // Read the stack in the fuel slot.
  outputItem(): Item | null;
  fuel: number;   // Fraction of the current fuel burn remaining.
  progress: number;   // fractions 0..1
  putInput(itemType: number | string, metadata: number | null, count: number): Promise<void>;   // Transfer items into the input slot.
  putFuel(itemType: number | string, metadata: number | null, count: number): Promise<void>;   // Transfer items into the fuel slot.
  takeInput(): Promise<Item>;   // Move the input stack into inventory.
  takeFuel(): Promise<Item>;   // Move the fuel stack into inventory.
  takeOutput(): Promise<Item>;   // Move the finished stack into inventory.
  fuelSeconds: number;   // Seconds of burn time remaining.
  progressSeconds: number;   // remaining
  totalProgress: number;   // ticks
}

interface Villager extends Window {
  trades: Trade[] | null;   // Observed offers, or null until the merchant sends them.
  trade(index: number, times?: number): Promise<void>;   // times ≤ 256; omitted = all remaining
  selectedTrade: Trade | null;   // Currently selected offer, or null.
}

interface Trade {
  costA: Item;   // First payment stack with the current price adjustment.
  inputItem2: Item | null;   // Second payment stack, or null when only one is required.
  outputItem: Item;
  tradeDisabled: boolean;   // Whether the offer is sold out.
  inputItem1: Item;   // Base cost of the first input stack.
  nbTradeUses: number;   // Number of times the offer has been used.
  maximumNbTradeUses: number;   // Maximum uses before the offer sells out.
  demand: number;   // Demand adjustment reported by the merchant.
  specialPrice: number;   // Special price adjustment reported by the merchant.
  priceMultiplier: number;   // Multiplier used to adjust the price for demand.
  xp: number;   // Experience awarded to the merchant.
  rewardExp: boolean;   // Whether the trade also rewards player experience.
}

interface EnchantmentTable extends Window {
  enchantments: { level: number; expected: { enchant: number; level: number } }[];   // 3 offers
  targetItem(): Item | null;   // Read the item in the enchantment slot.
  putTargetItem(item: Item): Promise<void>;   // Move the item to the enchantment slot.
  putLapis(item: Item): Promise<void>;   // Move lapis lazuli to the payment slot.
  enchant(choice: 0 | 1 | 2): Promise<Item>;   // Choose one of the three offers and return the enchanted item.
  takeTargetItem(): Promise<Item>;   // Move the target stack back to inventory.
  xpseed: number;   // Enchantment seed reported by the table.
}

interface Anvil extends Window {
  rename(item: Item, name: string): Promise<void>;   // name ≤ 35 chars
  combine(first: Item, second: Item, name?: string): Promise<void>;   // Combine the two items, optionally naming the result.
}

interface Recipe {
  result: RecipeItem;   // Stack produced by the recipe.
  inShape: RecipeItem[][] | null;   // Input grid of a shaped recipe.
  ingredients: RecipeItem[] | null;   // Inputs of a shapeless recipe.
  delta: RecipeItem[];   // net inventory change of one craft: ingredients negative, result positive
  requiresTable: boolean;   // Whether crafting requires a table.
  outShape: RecipeItem[][] | null;   // Items returned to the crafting grid after one craft.
}

interface RecipeItem {
  id: number;
  name: string | null;   // Registry name, or null for an empty cell.
  count: number;
  metadata: number | null;   // Variant, or null for any variant.
}
```
<!-- /api -->
