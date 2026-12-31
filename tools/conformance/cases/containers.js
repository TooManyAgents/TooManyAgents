// Container windows. The agent stands at the origin with a chest two blocks east.
area({
  origin: [200, -60, 1000],
  mode: 'creative_commands',
  setup: ['fill ~-6 ~ ~-6 ~6 ~4 ~6 minecraft:air'],
});

const chest = () => bot.blockAt(at(2, 0, 0));
const fill = ['setblock ~2 ~ ~ minecraft:air', 'setblock ~2 ~ ~ minecraft:chest[facing=west]',
  'item replace block ~2 ~ ~ container.0 with minecraft:apple 5'];

test('openContainer withdraws from a chest', ['bot.openContainer', 'Window.containerItems', 'Window.withdraw', 'Window.count',
  'Window.close', 'Item.name', 'Item.count'], { setup: fill }, async t => {
  const window = await bot.openContainer(chest());
  const inside = window.containerItems().map(item => [item.name, item.count]);
  const before = window.count('apple');
  await window.withdraw('apple', null, 2);
  const after = window.count('apple');
  await window.close();
  // The chest holds what was there less what was taken, as the game counts it.
  t.oracle(`execute if items block ~2 ~ ~ container.* minecraft:apple`, inside[0][1] - (after - before));
  return { inside, took: after - before };
});

// structures/containers_barrel_and_sign.nbt: a barrel holding 3 bread and 7 torches, and a sign reading Front and Back beside it.
test('a templated barrel and sign read back', ['Window.containerItems', 'Block.blockEntity', 'Block.entity', 'Window.type'],
  { setup: ['place template conformance:containers_barrel_and_sign ~-2 ~ ~2'] }, async t => {
    const barrel = bot.blockAt(at(-2, 0, 2));
    const window = await bot.openContainer(barrel);
    const inside = window.containerItems().map(item => [item.name, item.count]).sort();
    const type = window.type;
    await window.close();
    for (const [name, count] of inside) t.oracle(`execute if items block ~-2 ~ ~2 container.* minecraft:${name}`, count);
    const block = bot.blockAt(at(-1, 0, 2), true);
    const sign = JSON.stringify(block.blockEntity);
    // The typed NBT that blockEntity simplifies.
    const raw = block.entity;
    return { inside, type, front: sign.includes('Front'), back: sign.includes('Back'),
      entity: [raw.type, JSON.stringify(raw).includes('Front'), Object.keys(raw.value).includes('front_text')] };
  });

// The rest of the area's cases take what they need from a supply chest two blocks north, starting with an empty
// inventory, and work a station block three blocks south, set up by each case. An item with data comes from the chest
// of structures/inventory_items.nbt, five blocks northwest, by its slot there: { from: 0 } is its enchanted diamond sword.
const supply = (...items) => ['kill @e[type=item,distance=..16]', 'setblock ~ ~ ~-2 minecraft:air', 'setblock ~ ~ ~-2 minecraft:chest[facing=south]',
  'setblock ~-5 ~ ~-5 minecraft:air', 'place template conformance:inventory_items ~-5 ~ ~-5',
  ...items.map((item, slot) => `item replace block ~ ~ ~-2 container.${slot} ${item.from === undefined ? `with ${item}` : `from block ~-5 ~ ~-5 container.${item.from}`}`)];
const mine = (window, name) => window.slots.findIndex((item, slot) => slot >= window.inventoryStart && item?.name === name);
const station = (...blocks) => ['fill ~-1 ~ ~3 ~1 ~1 ~3 minecraft:air', ...blocks.map(([dx, block]) => `setblock ~${dx} ~ ~3 ${block}`)];
async function stocked() {
  await bot.creative.clearInventory();
  await bot.take(at(0, 0, -2), () => true);
  await bot.moveTo(at(0, 0, 1));
}
const stationBlock = (dx = 0) => bot.blockAt(at(dx, 0, 3));
const find = name => bot.inventory.items().find(item => item.name === name);
const failure = async promise => { try { await promise; return null; } catch (error) { return error.code ?? error.name; } };
const layout = window => ({ type: window.type, slots: window.slots.length, start: window.inventoryStart, end: window.inventoryEnd,
  hotbar: window.hotbarStart, result: window.craftingResultSlot });

test('a double chest is one window of 54', ['Window.deposit', 'Window.containerCount', 'Window.findContainerItem',
  'Window.firstEmptyContainerSlot', 'Window.on', 'Window.off', 'Window.event:updateSlot', 'Window.once', 'Window.event:close'],
  { setup: [...supply('minecraft:apple 20', 'minecraft:bread 5'),
    ...station([0, 'minecraft:chest[facing=north,type=left]'], [1, 'minecraft:chest[facing=north,type=right]']),
    'item replace block ~ ~ ~3 container.0 with minecraft:stone 3'] }, async t => {
    await stocked();
    const window = await bot.openContainer(stationBlock());
    const updates = [];
    const listener = (slot, before, after) => updates.push([slot, after?.name ?? null]);
    window.on('updateSlot', listener);
    await window.deposit('apple', null, 12);
    window.off('updateSlot', listener);
    await window.deposit('bread', null, 5);
    const closed = new Promise(resolve => window.once('close', () => resolve(true)));
    const facts = { layout: layout(window), apples: window.containerCount('apple'), stone: window.findContainerItem('stone')?.slot,
      bread: window.findContainerItem(bot.registry.itemsByName.bread.id, null, true)?.count, free: window.firstEmptyContainerSlot(),
      // Both parts of the window changed while listening, and nothing was heard after off.
      updates: updates.some(([slot]) => slot < window.inventoryStart) && updates.some(([slot]) => slot >= window.inventoryStart),
      afterOff: updates.some(([, name]) => name === 'bread') };
    await window.close();
    facts.closed = await closed;
    // The window's first 27 slots are the right half's; the left half, holding the stone, follows.
    t.oracle('execute if items block ~1 ~ ~3 container.* minecraft:apple', facts.apples);
    t.oracle('execute if items block ~1 ~ ~3 container.* minecraft:bread', 5);
    t.oracle(`execute if items block ~ ~ ~3 container.${facts.stone - 27} minecraft:stone`, 3);
    return facts;
  });

for (const [name, block, type] of [['shulker box', 'minecraft:shulker_box[facing=up]', 'minecraft:shulker_box'],
  ['hopper', 'minecraft:hopper[facing=down,enabled=false]', 'minecraft:hopper'], ['dispenser', 'minecraft:dispenser[facing=up]', 'minecraft:generic_3x3'],
  ['dropper', 'minecraft:dropper[facing=up]', 'minecraft:generic_3x3'], ['trapped chest', 'minecraft:trapped_chest[facing=north]', 'minecraft:generic_9x3'],
  ['red shulker box', 'minecraft:red_shulker_box[facing=up]', 'minecraft:shulker_box']])
  test(`a ${name} takes a deposit`, ['bot.openContainer', 'Window.deposit', 'Window.type'],
    { setup: [...supply('minecraft:oak_planks 9'), ...station([0, block])] }, async t => {
      await stocked();
      const window = await bot.openContainer(stationBlock());
      await window.deposit('oak_planks', null, 4);
      const facts = { layout: layout(window), inside: window.containerItems().map(item => [item.slot, item.name, item.count]) };
      await window.close();
      t.oracle(`execute if items block ~ ~ ~3 container.* minecraft:oak_planks`, 4);
      return { ...facts, expected: facts.layout.type === type };
    });

// 26.3's copper chests of any age, waxed or not, are chests. Halves placed at two ages join as one double chest: the
// game gives both one age. The window's first 27 slots are its right half.
if (bot.version !== '1.21.1') test('copper chests of any age store, take and open as chests', ['bot.openContainer', 'bot.store', 'bot.take', 'Window.type'],
  { setup: ['setblock ~-3 ~ ~3 minecraft:air', 'setblock ~3 ~ ~3 minecraft:air',
    ...station([0, 'minecraft:copper_chest[facing=north,type=left]'], [1, 'minecraft:oxidized_copper_chest[facing=north,type=right]']),
    ...supply('minecraft:oak_planks 9'), 'setblock ~-3 ~ ~3 minecraft:copper_chest[facing=north]', 'setblock ~3 ~ ~3 minecraft:waxed_oxidized_copper_chest[facing=north]'] }, async t => {
    await stocked();
    const facts = {};
    for (const [name, dx, held] of [['single', -3, -3], ['waxed', 3, 3], ['double', 0, 1]]) {
      const block = bot.blockAt(at(dx, 0, 3));
      const moved = [await bot.store(block, 'oak_planks', 3), await bot.take(block, 'oak_planks', 1)];
      const window = await bot.openContainer(block);
      const planks = window.containerCount('oak_planks');
      facts[name] = { blocks: [block.name, bot.blockAt(at(held, 0, 3)).name], layout: layout(window), planks, moved };
      await window.close();
      t.oracle(`execute if items block ~${held} ~ ~3 container.* minecraft:oak_planks`, planks);
    }
    return facts;
  });

test('openContainer refuses blocks that are not storage', ['bot.openContainer'],
  { setup: [...supply(), ...station([-1, 'minecraft:furnace[facing=north]'], [0, 'minecraft:stone'], [1, 'minecraft:crafting_table'])] }, async () => {
    await stocked();
    return { furnace: await failure(bot.openContainer(stationBlock(-1))), stone: await failure(bot.openContainer(stationBlock(0))),
      table: await failure(bot.openContainer(stationBlock(1))) };
  });

test('openBlock opens a crafting table and a crafter', ['bot.openBlock'],
  { setup: [...supply('minecraft:oak_planks 4'), ...station([-1, 'minecraft:crafting_table'], [1, 'minecraft:crafter[orientation=up_north]'])] }, async t => {
    await stocked();
    const table = await bot.openBlock(stationBlock(-1));
    const crafting = layout(table);
    await table.close();
    const crafter = await bot.openBlock(stationBlock(1), new Vec3(0, 0, -1), new Vec3(0.5, 0.5, 0));
    await bot.moveSlotItem(mine(crafter, 'oak_planks'), 0);
    const placed = crafter.slots[0] && [crafter.slots[0].name, crafter.slots[0].count];
    const facts = { crafting, crafter: layout(crafter), placed, open: bot.currentWindow?.type };
    await crafter.close();
    t.oracle('execute if items block ~1 ~ ~3 container.0 minecraft:oak_planks', 4);
    return facts;
  });

test('clickWindow clones a stack in creative', ['bot.clickWindow', 'bot.currentWindow'],
  { setup: [...supply('minecraft:apple 3'), ...station([0, 'minecraft:barrel[facing=north]'])] }, async t => {
    await stocked();
    const window = await bot.openContainer(stationBlock());
    await bot.clickWindow(mine(window, 'apple'), 2, 3);
    const cursor = window.selectedItem && [window.selectedItem.name, window.selectedItem.count];
    await bot.clickWindow(4, 0, 0);
    const open = bot.currentWindow === window;
    await window.close();
    t.oracle('execute if items block ~ ~ ~3 container.4 minecraft:apple', cursor?.[1] ?? 0);
    return { cursor, open };
  });

test('a lectern turns pages', ['bot.openBlock', 'Window.clickButton'],
  { setup: [...supply(), 'fill ~-1 ~ ~3 ~1 ~1 ~3 minecraft:air', 'place template conformance:containers_lectern ~ ~ ~3'] }, async t => {
    await stocked();
    const lectern = await bot.openBlock(stationBlock());
    const facts = { layout: layout(lectern), book: lectern.slots[0]?.name };
    await lectern.clickButton(2);
    await lectern.clickButton(2);
    await lectern.clickButton(1);
    await lectern.close();
    t.oracle('execute if block ~ ~ ~3 minecraft:lectern[has_book=true]');
    t.oracle('data get block ~ ~ ~3 Page', 1);
    return facts;
  });

test('a lectern hands its book over', ['Window.clickButton'],
  { setup: [...supply(), 'fill ~-1 ~ ~3 ~1 ~1 ~3 minecraft:air', 'place template conformance:containers_lectern ~ ~ ~3'] }, async t => {
    await stocked();
    const lectern = await bot.openBlock(stationBlock());
    await lectern.clickButton(3);
    await bot.waitForTicks(2);
    t.oracle('execute if block ~ ~ ~3 minecraft:lectern[has_book=false]');
    return { open: bot.currentWindow?.type ?? null, book: bot.inventory.count('written_book') };
  });

test('a stonecutter lists its cuts and makes one', ['Window.buttons', 'Window.clickButton'],
  { setup: [...supply('minecraft:stone 3'), ...station([0, 'minecraft:stonecutter[facing=north]'])] }, async t => {
    await stocked();
    const cutter = await bot.openBlock(stationBlock());
    const early = await failure(cutter.clickButton(0));
    await bot.moveSlotItem(mine(cutter, 'stone'), 0);
    await bot.waitForTicks(2);
    const cuts = cutter.buttons.map(button => [button.name, button.count]);
    const slab = cutter.buttons.findIndex(button => button.name === 'stone_slab');
    await cutter.clickButton(slab);
    await bot.waitForTicks(1);
    const output = cutter.slots[1] && [cutter.slots[1].name, cutter.slots[1].count];
    await bot.clickWindow(1, 0, 1);                      // a quick-move cuts all the stone at once
    const tooMany = await failure(cutter.clickButton(cuts.length + 3));
    await cutter.close();
    const slabs = bot.inventory.count('stone_slab');
    await bot.equip('stone_slab');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:stone_slab', slabs);
    return { early, cuts: cuts.sort(), output, slabs, stone: bot.inventory.count('stone'), tooMany, layout: layout(cutter) };
  });

test('a loom weaves a pattern into a banner', ['Window.buttons', 'Window.clickButton'],
  { setup: [...supply('minecraft:white_banner', 'minecraft:red_dye'), ...station([0, 'minecraft:loom[facing=north]'])] }, async t => {
    await stocked();
    const loom = await bot.openBlock(stationBlock());
    const early = await failure(loom.clickButton(0));
    await bot.moveSlotItem(mine(loom, 'white_banner'), 0);
    await bot.moveSlotItem(mine(loom, 'red_dye'), 1);
    await bot.waitForTicks(2);
    const patterns = loom.buttons.map(button => button.name);
    await loom.clickButton(patterns.indexOf('stripe_top') >= 0 ? patterns.indexOf('stripe_top') : 0);
    await bot.waitForTicks(1);
    const woven = loom.slots[3];
    const layers = woven?.componentMap.get('banner_patterns')?.data.layers.map(l => bot.nativeRegistries['minecraft:banner_pattern'][l.pattern.patternId]);
    await bot.clickWindow(3, 0, 1);
    await loom.close();
    await bot.equip('white_banner');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:white_banner[banner_patterns]', 1);
    return { early, layout: layout(loom), patterns: patterns.length > 10, stripe: patterns.includes('stripe_top'), layers };
  });

test('a grindstone takes the enchantments off a sword', ['bot.openBlock'],
  { setup: [...supply({ from: 0 }), ...station([0, 'minecraft:grindstone[face=floor,facing=north]'])] }, async t => {
    await stocked();
    const grindstone = await bot.openBlock(stationBlock());
    await bot.moveSlotItem(mine(grindstone, 'diamond_sword'), 0);
    await bot.waitForTicks(2);
    const output = grindstone.slots[2];
    const facts = { layout: layout(grindstone), output: output?.name, enchants: output?.enchants?.enchantments?.length ?? 0 };
    await bot.clickWindow(2, 0, 1);
    await grindstone.close();
    await bot.equip('diamond_sword');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:diamond_sword', 1);
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:diamond_sword[enchantments~[{enchantments:"minecraft:sharpness"}]]', false);
    return facts;
  });

test('a smithing table upgrades a sword to netherite', ['bot.openBlock'],
  { setup: [...supply('minecraft:netherite_upgrade_smithing_template', 'minecraft:diamond_sword', 'minecraft:netherite_ingot'),
    ...station([0, 'minecraft:smithing_table'])] }, async t => {
    await stocked();
    const table = await bot.openBlock(stationBlock());
    await bot.moveSlotItem(mine(table, 'netherite_upgrade_smithing_template'), 0);
    await bot.moveSlotItem(mine(table, 'diamond_sword'), 1);
    await bot.moveSlotItem(mine(table, 'netherite_ingot'), 2);
    await bot.waitForTicks(2);
    const output = table.slots[3]?.name;
    await bot.clickWindow(3, 0, 1);
    await table.close();
    await bot.equip('netherite_sword');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:netherite_sword', 1);
    return { layout: layout(table), output };
  });

test('a cartography table copies a map', ['bot.openBlock'],
  { setup: [...supply('minecraft:map', 'minecraft:map'), ...station([0, 'minecraft:cartography_table'])] }, async t => {
    await stocked();
    await bot.equip('map');
    bot.activateItem();
    for (let i = 0; i < 20 && !find('filled_map'); i++) await bot.waitForTicks(2);
    const table = await bot.openBlock(stationBlock());
    await bot.moveSlotItem(mine(table, 'filled_map'), 0);
    await bot.moveSlotItem(mine(table, 'map'), 1);
    await bot.waitForTicks(2);
    const output = table.slots[2] && [table.slots[2].name, table.slots[2].count];
    await bot.clickWindow(2, 0, 1);
    await table.close();
    const maps = bot.inventory.count('filled_map');
    await bot.equip('filled_map');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:filled_map[map_id]', 2);
    return { layout: layout(table), output, maps };
  });

test('a brewing stand takes potions, an ingredient and fuel', ['bot.openBlock'],
  { setup: [...supply('minecraft:potion 1', 'minecraft:nether_wart', 'minecraft:blaze_powder 2'),
    ...station([0, 'minecraft:brewing_stand'])] }, async t => {
    await stocked();
    const stand = await bot.openBlock(stationBlock());
    await bot.moveSlotItem(mine(stand, 'potion'), 0);
    await bot.moveSlotItem(mine(stand, 'nether_wart'), 3);
    await bot.moveSlotItem(mine(stand, 'blaze_powder'), 4);
    // On its next tick the stand burns one blaze powder as fuel, and the window shows it.
    await bot.waitForTicks(5);
    const inside = stand.containerItems().map(item => [item.slot, item.name, item.count]);
    await stand.close();
    for (const [slot, name, count] of inside) t.oracle(`execute if items block ~ ~ ~3 container.${slot} minecraft:${name}`, count);
    return { layout: layout(stand), inside };
  });

test('a beacon takes a payment', ['bot.openBlock'],
  { setup: [...supply('minecraft:iron_ingot 2'), ...station([0, 'minecraft:beacon'])] }, async () => {
    await stocked();
    const beacon = await bot.openBlock(stationBlock());
    await bot.moveSlotItem(mine(beacon, 'iron_ingot'), 0);
    const paid = beacon.slots[0] && [beacon.slots[0].name, beacon.slots[0].count];
    await beacon.close();
    return { layout: layout(beacon), paid, back: bot.inventory.count('iron_ingot') };
  });

test('a tamed donkey with a chest opens as a window', ['bot.openEntity'],
  { setup: [...supply('minecraft:apple 4'), 'kill @e[type=donkey,distance=..16]', 'fill ~-1 ~ ~3 ~1 ~1 ~3 minecraft:air',
    'summon minecraft:donkey ~ ~ ~3 {Tame:1b,NoAI:1b}', 'item replace entity @e[type=donkey,distance=..8,limit=1] horse.chest with minecraft:chest'] }, async t => {
    await stocked();
    const donkey = Object.values(bot.entities).find(entity => entity.name === 'donkey');
    bot.setControlState('sneak', true);
    await bot.waitForTicks(2);
    const window = await bot.openEntity(donkey);
    bot.setControlState('sneak', false);
    const facts = { layout: layout(window), saddle: window.slots[0]?.name ?? null };
    await window.deposit('apple', null, 4);
    await window.close();
    t.oracle('execute if items entity @e[type=donkey,distance=..8,limit=1] horse.* minecraft:apple', 4);
    return { ...facts, mounted: !!bot.vehicle };
  });

// The menu's type is minecraft:cartography_table, and its result comes from slot 2.
test('a cartography table names its result slot', ['Window.craftingResultSlot'],
  { setup: [...supply(), ...station([0, 'minecraft:cartography_table'])] }, async () => {
    await stocked();
    const table = await bot.openBlock(stationBlock());
    const facts = { type: table.type, result: table.craftingResultSlot };
    await table.close();
    if (facts.result !== 2) throw new Error(`craftingResultSlot is ${facts.result}, but a ${facts.type} takes its result from slot 2`);
    return facts;
  });
