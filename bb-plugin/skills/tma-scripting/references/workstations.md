# Workstations and recipes

These don't walk: `bot.approach(block)` first. They open with whichever face the body can see; `block_face_obstructed` names what is in the way.

```js
const furnace = await bot.openFurnace(bot.findBlock({ matching: 'furnace' }));
await furnace.putFuel('coal', null, 1);
await furnace.putInput('raw_iron', null, 3);
for (let t = 0; t < 700 && (furnace.outputItem()?.count ?? 0) < 3; t += 20) await bot.waitForTicks(20);
await furnace.takeOutput();
await furnace.close();
```

- **Furnaces** smelt one item in 10 s (200 ticks), smokers and blast furnaces in 5 s, and keep going with the window closed.
- **Enchanting**: `putTargetItem` and `putLapis`, then `await bot.waitForTicks(1)` before reading `enchantments`. `enchant(choice)` needs an offer whose `level` is above 0.
- **Anvils** take observed Items; the game decides the result and its cost.
- **Recipes**: `craft('name')` is enough for almost everything. `recipesFor` and `recipesAll` list one Recipe per ingredient variant (oak planks, birch planks, ...) for planning; the game's menu decides what actually happens.

<!-- api -->
```ts
interface Bot {
  // Workstations
  openFurnace(block: Block): Promise<Furnace>;   // also a smoker or blast furnace
  openEnchantmentTable(block: Block): Promise<EnchantmentTable>;
  openAnvil(block: Block): Promise<Anvil>;
  openVillager(entity: Entity): Promise<Villager>;   // villagers only, not wandering traders; trades is set once it resolves

  // Crafting
  recipesFor(item: number | string, metadata: number | null, minResultCount: number | null, craftingTable: Block | boolean | null): Recipe[];   // recipes your inventory can make minResultCount (default 1) of now; recipes needing a table only when craftingTable is truthy
  recipesAll(item: number | string, metadata: number | null, craftingTable: Block | boolean | null): Recipe[];   // as recipesFor, ignoring what you have
}

interface Furnace extends Window {
  inputItem(): Item | null;
  fuelItem(): Item | null;
  outputItem(): Item | null;
  fuel: number;   // fraction of the current fuel item's burn left, 0..1
  progress: number;   // fraction of the current item done, 0..1
  putInput(itemType: number | string, metadata: number | null, count: number): Promise<void>;
  putFuel(itemType: number | string, metadata: number | null, count: number): Promise<void>;
  takeInput(): Promise<Item>;
  takeFuel(): Promise<Item>;
  takeOutput(): Promise<Item>;
  fuelSeconds: number;   // seconds of burn left
  progressSeconds: number;   // seconds until the current item is done
  totalProgress: number;   // ticks one item takes
}

interface Villager extends Window {
  trades: Trade[] | null;
  trade(index: number, times?: number): Promise<void>;   // times ≤ 256 and ≤ uses left, default all uses left; errors carry completedTrades
  selectedTrade: Trade | null;
}

interface Trade {
  costA: Item;   // first payment as priced now: what you pay
  inputItem2: Item | null;   // second payment, if any
  outputItem: Item;
  tradeDisabled: boolean;   // sold out
  inputItem1: Item;   // first payment before price adjustments
  nbTradeUses: number;   // uses so far
  maximumNbTradeUses: number;
  demand: number;
  specialPrice: number;
  priceMultiplier: number;
  xp: number;   // experience the villager gains
  rewardExp: boolean;   // whether you also gain experience
}

interface EnchantmentTable extends Window {
  enchantments: { level: number; expected: { enchant: number; level: number } }[];   // three offers: level is the XP level it needs, ≤ 0 for no offer; expected is the enchantment the table hints at
  targetItem(): Item | null;
  putTargetItem(item: Item): Promise<void>;
  putLapis(item: Item): Promise<void>;
  enchant(choice: 0 | 1 | 2): Promise<Item>;   // pays the game's costs and returns the enchanted item
  takeTargetItem(): Promise<Item>;
  xpseed: number;
}

interface Anvil extends Window {
  rename(item: Item, name: string): Promise<void>;   // name ≤ 35 chars; takes the result into your inventory
  combine(first: Item, second: Item, name?: string): Promise<void>;   // takes the result into your inventory
}

interface Recipe {
  result: RecipeItem;
  inShape: RecipeItem[][] | null;   // shaped recipes only
  ingredients: RecipeItem[] | null;   // shapeless recipes only
  delta: RecipeItem[];   // net inventory change of one craft: ingredients negative, result positive
  requiresTable: boolean;   // needs the 3x3 grid of a crafting table
  outShape: RecipeItem[][] | null;   // always null: the server doesn't say what stays in the grid (cake's buckets), and delta leaves it out
}

interface RecipeItem {
  id: number;
  name: string | null;   // null for an empty cell
  count: number;
  metadata: number | null;   // null for any variant
}
```
<!-- /api -->
