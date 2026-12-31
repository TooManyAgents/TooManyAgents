// Crafting and recipes, in creative. Each case empties the inventory and takes what it needs from a supply chest two
// blocks north; a crafting table, when a case has one, stands two blocks east.
area({
  origin: [1000, -60, 1000],
  mode: 'creative_commands',
  setup: ['fill ~-6 ~ ~-6 ~6 ~4 ~6 minecraft:air'],
});

const supply = (...items) => ['kill @e[type=item,distance=..16]', 'setblock ~2 ~ ~ minecraft:air', 'setblock ~ ~ ~-2 minecraft:air',
  'setblock ~ ~ ~-2 minecraft:chest[facing=south]', ...items.map((item, slot) => `item replace block ~ ~ ~-2 container.${slot} with ${item}`)];
const withTable = (...items) => [...supply(...items), 'setblock ~2 ~ ~ minecraft:crafting_table'];
async function stocked() {
  await bot.creative.clearInventory();
  await bot.take(at(0, 0, -2), () => true);
}
const failure = async promise => { try { await promise; return null; } catch (error) { return error.code ?? error.name; } };
const held = (name, count) => t => t.oracle(`execute if items entity {agent} weapon.mainhand minecraft:${name}`, count);
// A recipe's cells by name, its result and what one craft changes, sorted where the order isn't the recipe's.
const recipe = r => ({ result: [r.result.name, r.result.count], shape: r.inShape?.map(row => row.map(cell => cell.name)) ?? null,
  ingredients: r.ingredients?.map(cell => cell.name).sort() ?? null, delta: r.delta.map(d => [d.name, d.count]).sort(),
  table: r.requiresTable, out: r.outShape });

test('craft makes planks from logs', ['bot.craft'], { setup: supply('minecraft:oak_log 2') }, async t => {
  await stocked();
  await bot.craft('oak_planks', 2);
  const planks = bot.inventory.count('oak_planks');
  await bot.equip('oak_planks');
  held('oak_planks', planks)(t);
  return { planks, logs: bot.inventory.count('oak_log') };
});

test('craft uses the nearest crafting table', ['bot.craft'], { setup: withTable('minecraft:oak_planks 3', 'minecraft:stick 2') }, async t => {
  await stocked();
  await bot.craft('wooden_pickaxe');
  await bot.equip('wooden_pickaxe');
  held('wooden_pickaxe', 1)(t);
  return { planks: bot.inventory.count('oak_planks'), sticks: bot.inventory.count('stick'), open: bot.currentWindow };
});

test('craft takes a Recipe and a table', ['bot.craft', 'bot.recipesFor'], { setup: withTable('minecraft:cobblestone 8') }, async t => {
  await stocked();
  const [furnace] = bot.recipesFor('furnace', null, 1, true);
  await bot.craft(furnace, 1, bot.blockAt(at(2, 0, 0)));
  await bot.equip('furnace');
  held('furnace', 1)(t);
  return { recipe: recipe(furnace), cobblestone: bot.inventory.count('cobblestone') };
});

test('craft says why it cannot', ['bot.craft'], { setup: supply('minecraft:oak_planks 3', 'minecraft:stick 2', 'minecraft:oak_log') }, async () => {
  await stocked();
  return {
    missing: await failure(bot.craft('diamond_pickaxe')),
    noTable: await failure(bot.craft('wooden_pickaxe')),
    noRecipe: await failure(bot.craft('bedrock')),
    tooMany: await failure(bot.craft('oak_planks', 257)),
    notRecipe: await failure(bot.craft({ result: null })),
    // Nothing was used up.
    left: [bot.inventory.count('oak_planks'), bot.inventory.count('stick'), bot.inventory.count('oak_log')],
  };
});

test('recipesAll and recipesFor list recipes', ['bot.recipesAll', 'bot.recipesFor', 'Recipe.result', 'Recipe.inShape', 'Recipe.ingredients',
  'Recipe.delta', 'Recipe.requiresTable', 'Recipe.outShape', 'RecipeItem.id', 'RecipeItem.name', 'RecipeItem.count', 'RecipeItem.metadata'],
  { setup: supply('minecraft:oak_planks 3', 'minecraft:stick 2') }, async () => {
    await stocked();
    const pickaxes = bot.recipesAll('wooden_pickaxe', null, true).map(recipe);
    // One recipe per kind of planks: a fixed sample, since newer versions add woods.
    const pickaxe = pickaxes.filter(r => r.shape[0][0] === 'oak_planks');
    const planks = bot.recipesAll('oak_planks', null, false).map(recipe).filter(r => r.ingredients?.includes('oak_log'));
    const dye = bot.recipesAll(bot.registry.itemsByName.white_dye.id, null, false).map(recipe).filter(r => r.ingredients?.includes('bone_meal'));
    const [first] = bot.recipesAll('wooden_pickaxe', null, true);
    const cell = first.inShape[0][0], empty = first.inShape[1][0];
    return {
      pickaxe, kinds: pickaxes.length >= 11, planks, dye,
      cell: [cell.id === bot.registry.itemsByName.oak_planks.id, cell.name, cell.count, cell.metadata],
      empty: [empty.name, empty.count],
      result: first.result.id === bot.registry.itemsByName.wooden_pickaxe.id,
      // What the inventory can make now, with and without a table.
      canMake: [bot.recipesFor('wooden_pickaxe', null, 1, true).length > 0, bot.recipesFor('wooden_pickaxe', null, 1, false).length,
        bot.recipesFor('wooden_pickaxe', null, 2, true).length, bot.recipesFor('diamond_pickaxe', null, null, true).length,
        bot.recipesFor('stick', null, 1, null).length > 0],
    };
  });
