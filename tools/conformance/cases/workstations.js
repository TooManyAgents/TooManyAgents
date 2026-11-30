// Furnaces, the enchanting table, the anvil and a villager, in creative, so nothing costs levels. Each case empties the
// inventory, takes what it needs from a supply chest two blocks north, and works a station block three blocks south.
area({
  origin: [800, -60, 1000],
  mode: 'gamemaster',
  setup: ['fill ~-6 ~ ~-6 ~6 ~4 ~6 minecraft:air', 'kill @e[type=villager,distance=..16]'],
});

const supply = (...items) => ['kill @e[type=item,distance=..16]', 'setblock ~ ~ ~-2 minecraft:air', 'setblock ~ ~ ~-2 minecraft:chest[facing=south]',
  ...items.map((item, slot) => `item replace block ~ ~ ~-2 container.${slot} with ${item}`)];
const station = block => ['fill ~-2 ~ ~1 ~2 ~2 ~5 minecraft:air', `setblock ~ ~ ~3 ${block}`];
async function stocked() {
  await bot.creative.clearInventory();
  await bot.take(at(0, 0, -2), () => true);
  await bot.moveTo(at(0, 0, 1));
}
const stationBlock = () => bot.blockAt(at(0, 0, 3));
const find = name => bot.inventory.items().find(item => item.name === name);
const failure = async promise => { try { await promise; return null; } catch (error) { return error.code ?? error.name; } };
const round = value => Math.round(value * 100) / 100;

test('a furnace takes fuel and input and gives them back', ['bot.openFurnace', 'Furnace.putFuel', 'Furnace.putInput', 'Furnace.inputItem',
  'Furnace.fuelItem', 'Furnace.outputItem', 'Furnace.fuel', 'Furnace.progress', 'Furnace.fuelSeconds', 'Furnace.progressSeconds',
  'Furnace.totalProgress', 'Furnace.takeInput', 'Furnace.takeFuel'],
  { setup: [...supply('minecraft:coal 2', 'minecraft:raw_iron 3'), ...station('minecraft:furnace[facing=north]')] }, async t => {
    await stocked();
    const furnace = await bot.openFurnace(stationBlock());
    const cold = [furnace.fuel, furnace.progress, furnace.inputItem(), furnace.fuelItem(), furnace.outputItem()];
    await furnace.putFuel('coal', null, 2);
    await furnace.putInput('raw_iron', null, 3);
    await bot.waitForTicks(20);
    const lit = { input: [furnace.inputItem().name, furnace.inputItem().count], fuelLeft: furnace.fuelItem()?.count ?? 0,
      burning: furnace.fuel > 0 && furnace.fuel <= 1, cooking: furnace.progress > 0 && furnace.progress < 1,
      fuelSeconds: furnace.fuelSeconds > 70 && furnace.fuelSeconds <= 80, progressSeconds: furnace.progressSeconds > 0 && furnace.progressSeconds < 10,
      totalProgress: furnace.totalProgress };
    const input = await furnace.takeInput();
    const fuel = await furnace.takeFuel();
    const empty = await failure(furnace.takeOutput());
    await furnace.close();
    t.oracle('execute if items block ~ ~ ~3 container.0 *', false);
    t.oracle('execute if items block ~ ~ ~3 container.1 *', false);
    t.oracle('execute if block ~ ~ ~3 minecraft:furnace[lit=true]');
    return { cold, lit, took: [input.name, input.count, fuel.name, fuel.count], empty, back: bot.inventory.count('raw_iron') };
  });

test('a blast furnace smelts and gives up its output', ['bot.openFurnace', 'Furnace.takeOutput', 'Furnace.totalProgress'],
  { setup: [...supply('minecraft:coal', 'minecraft:raw_iron'), ...station('minecraft:blast_furnace[facing=north]')] }, async t => {
    await stocked();
    const furnace = await bot.openFurnace(stationBlock());
    await furnace.putFuel('coal', null, 1);
    await furnace.putInput('raw_iron', null, 1);
    for (let tick = 0; tick < 200 && !furnace.outputItem(); tick += 10) await bot.waitForTicks(10);
    const total = furnace.totalProgress;
    const output = await furnace.takeOutput();
    await furnace.close();
    await bot.equip('iron_ingot');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:iron_ingot', 1);
    t.oracle('execute if items block ~ ~ ~3 container.2 *', false);
    return { total, output: [output.name, output.count] };
  });

test('a smoker opens as a furnace, a chest does not', ['bot.openFurnace', 'Furnace.totalProgress'],
  { setup: [...supply('minecraft:coal', 'minecraft:beef 2'), ...station('minecraft:smoker[facing=north]'), 'setblock ~2 ~ ~3 minecraft:chest'] }, async t => {
    await stocked();
    const smoker = await bot.openFurnace(stationBlock());
    await smoker.putFuel('coal', null, 1);
    await smoker.putInput('beef', null, 2);
    await bot.waitForTicks(5);
    const facts = { type: smoker.type, total: smoker.totalProgress, cooking: smoker.progress > 0 };
    await smoker.close();
    t.oracle('execute if items block ~ ~ ~3 container.0 minecraft:beef', 2);
    return { ...facts, chest: await failure(bot.openFurnace(bot.blockAt(at(2, 0, 3)))) };
  });

// Thirty bookshelves around the table, with a way in from the north, give the table's top offers.
const shelves = ['fill ~-2 ~ ~1 ~2 ~2 ~5 minecraft:air', 'fill ~-2 ~ ~1 ~2 ~1 ~5 minecraft:bookshelf', 'fill ~-1 ~ ~2 ~1 ~1 ~4 minecraft:air',
  'fill ~ ~ ~1 ~ ~1 ~1 minecraft:air', 'setblock ~ ~ ~3 minecraft:enchanting_table'];

test('an enchanting table offers and enchants', ['bot.openEnchantmentTable', 'EnchantmentTable.putTargetItem', 'EnchantmentTable.putLapis',
  'EnchantmentTable.targetItem', 'EnchantmentTable.enchantments', 'EnchantmentTable.xpseed', 'EnchantmentTable.enchant',
  'EnchantmentTable.takeTargetItem'],
  { setup: [...supply('minecraft:iron_sword', 'minecraft:lapis_lazuli 3'), ...shelves] }, async t => {
    await stocked();
    await bot.moveTo(at(0, 0, 2));
    const table = await bot.openEnchantmentTable(stationBlock());
    const early = await failure(table.enchant(0));
    // An empty table's offers are already there, all 0, so ready has fired before this listens.
    const ready = new Promise(resolve => table.once('ready', () => resolve(true)));
    await table.putTargetItem(find('iron_sword'));
    await table.putLapis(find('lapis_lazuli'));
    const fired = await Promise.race([ready, bot.waitForTicks(40).then(() => false)]);
    const offers = table.enchantments.map(offer => ({ level: offer.level > 0, hinted: offer.expected.enchant >= 0 }));
    const top = table.enchantments[2].level;
    const target = table.targetItem()?.name;
    const enchanted = await table.enchant(2);
    const enchants = enchanted.enchants.enchantments.length;
    const taken = await table.takeTargetItem();
    await table.close();
    await bot.equip('iron_sword');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:iron_sword[enchantments~[{levels:{min:1}}]]', 1);
    return { early, fired, offers, top, target, seed: Number.isInteger(table.xpseed), enchanted: enchants > 0, taken: taken.name,
      lapis: bot.inventory.count('lapis_lazuli') };
  });

test('openEnchantmentTable takes only an enchanting table', ['bot.openEnchantmentTable'],
  { setup: [...supply(), ...station('minecraft:stone')] }, async () => {
    await stocked();
    return { stone: await failure(bot.openEnchantmentTable(stationBlock())) };
  });

test('an anvil renames and combines', ['bot.openAnvil', 'Anvil.rename', 'Anvil.combine'],
  { setup: [...supply('minecraft:iron_sword[damage=200]', 'minecraft:iron_sword[damage=150]', 'minecraft:stick', 'minecraft:apple'),
    ...station('minecraft:anvil[facing=east]')] }, async t => {
    await stocked();
    const anvil = await bot.openAnvil(stationBlock());
    const swords = () => bot.inventory.items().filter(item => item.name === 'iron_sword');
    await anvil.rename(find('stick'), 'Conformance wand');
    const tooLong = await failure(anvil.rename(swords()[0], 'x'.repeat(36)));
    const nothing = await failure(anvil.combine(swords()[0], find('apple')));
    const alone = await failure(anvil.combine(swords()[0]));
    await anvil.combine(...swords());
    await anvil.close();
    const sword = find('iron_sword');
    const named = find('stick');
    await bot.equip(sword);
    await bot.equip(named, 'off-hand');
    t.oracle(`execute if items entity {agent} weapon.mainhand minecraft:iron_sword[damage=${sword.durabilityUsed}]`, 1);
    t.oracle('execute if items entity {agent} weapon.offhand minecraft:stick[custom_name]', 1);
    return { name: named.customName?.value?.text?.value ?? named.customName?.value ?? named.customName, damage: sword.durabilityUsed,
      swords: bot.inventory.count('iron_sword'), tooLong, nothing, alone };
  });

// A farmer that sells 3 bread for an emerald and a cake for 20 wheat and an emerald, and doesn't wander or restock.
const VILLAGER = 'summon minecraft:villager ~ ~ ~3 {NoAI:1b,VillagerData:{profession:"minecraft:farmer",level:2,type:"minecraft:plains"},'
  + 'Offers:{Recipes:[{buy:{id:"minecraft:emerald",count:1},sell:{id:"minecraft:bread",count:3},maxUses:4,xp:2,rewardExp:1b,priceMultiplier:0.05f},'
  + '{buy:{id:"minecraft:wheat",count:20},buyB:{id:"minecraft:emerald",count:1},sell:{id:"minecraft:cake",count:1},maxUses:2,xp:5}]}}';

test('a villager trades its fixed offers', ['bot.openVillager', 'Villager.trades', 'Villager.trade', 'Villager.selectedTrade', 'Trade.costA',
  'Trade.inputItem1', 'Trade.inputItem2', 'Trade.outputItem', 'Trade.tradeDisabled', 'Trade.nbTradeUses', 'Trade.maximumNbTradeUses',
  'Trade.demand', 'Trade.specialPrice', 'Trade.priceMultiplier', 'Trade.xp', 'Trade.rewardExp'],
  { setup: [...supply('minecraft:emerald 5', 'minecraft:wheat 20'), ...station('minecraft:air'), 'kill @e[type=villager,distance=..16]', VILLAGER] }, async t => {
    await stocked();
    const villager = Object.values(bot.entities).find(entity => entity.name === 'villager');
    const window = await bot.openVillager(villager);
    const describe = trade => ({ costA: [trade.costA.name, trade.costA.count], first: [trade.inputItem1.name, trade.inputItem1.count],
      second: trade.inputItem2 && [trade.inputItem2.name, trade.inputItem2.count], output: [trade.outputItem.name, trade.outputItem.count],
      disabled: trade.tradeDisabled, uses: trade.nbTradeUses, max: trade.maximumNbTradeUses, demand: trade.demand,
      special: trade.specialPrice, multiplier: round(trade.priceMultiplier), xp: trade.xp, rewardExp: trade.rewardExp });
    const offered = window.trades.map(describe);
    await window.trade(0, 2);
    await window.trade(1, 1);
    const errors = [await failure(window.trade(7)), await failure(window.trade(0, 9))];
    // Without the wheat, the last cake can't be paid for; no trade completes.
    let unpaid;
    try { await window.trade(1); } catch (error) { unpaid = [error.code, error.completedTrades]; }
    const after = window.trades.map(trade => [trade.nbTradeUses, trade.tradeDisabled]);
    const selected = window.selectedTrade && window.trades.indexOf(window.selectedTrade);
    await window.close();
    t.oracle('data get entity @e[type=villager,distance=..8,limit=1] Offers.Recipes[0].uses', after[0][0]);
    t.oracle('data get entity @e[type=villager,distance=..8,limit=1] Offers.Recipes[1].uses', after[1][0]);
    return { offered, after, selected, errors, unpaid, bread: bot.inventory.count('bread'), cake: bot.inventory.count('cake'),
      emeralds: bot.inventory.count('emerald') };
  });

test('openVillager takes only a villager', ['bot.openVillager'],
  { setup: [...supply(), ...station('minecraft:air'), 'kill @e[type=pig,distance=..16]', 'summon minecraft:pig ~ ~ ~3 {NoAI:1b}'] }, async () => {
    await stocked();
    const pig = Object.values(bot.entities).find(entity => entity.name === 'pig');
    const refused = await failure(bot.openVillager(pig));
    return { refused };
  });

// Known 1.21.1 bug: a window emits ready while it is first synced, before the open call returns it, and never again,
// so a script's listener can't hear it, though the docs say it comes once the table's offers arrive.
test('an enchanting table says when its offers are ready', ['Window.event:ready'],
  { setup: [...supply('minecraft:iron_sword', 'minecraft:lapis_lazuli 3'), ...shelves] }, async () => {
    await stocked();
    await bot.moveTo(at(0, 0, 2));
    const table = await bot.openEnchantmentTable(stationBlock());
    const ready = nextEvent('ready', { emitter: table, ms: 3000 });
    await table.putTargetItem(find('iron_sword'));
    await table.putLapis(find('lapis_lazuli'));
    try { await ready; } finally { await table.close(); }
    return { ready: true };
  });
