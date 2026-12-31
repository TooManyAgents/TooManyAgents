// Creative powers and commands. The agent stands at the origin, on the flat world's grass, in Creative + commands: Creative
// with commands.
const reset = ['fill ~-10 ~ ~-10 ~10 ~8 ~10 minecraft:air', 'fill ~-10 ~-1 ~-10 ~10 ~-1 ~10 minecraft:grass_block',
  'kill @e[type=minecraft:item,distance=..16]', 'tp {agent} ~ ~ ~ 0 0'];
area({ origin: [600, -60, 0], mode: 'creative_commands', setup: reset });

const code = async promise => { try { await promise; return null; } catch (e) { return e.code ?? e.name; } };
const codeNow = run => { try { run(); return null; } catch (e) { return e.code ?? e.name; } };
async function until(check, ticks = 40) {
  for (let t = 0; t < ticks && !check(); t++) await bot.waitForTicks(1);
  return check();
}

test('command runs a command and returns what it printed', ['bot.command'], { setup: reset }, async t => {
  const placed = await bot.command(`setblock ${xyz(at(2, 0, 0))} minecraft:gold_block`);
  t.oracle('execute if block ~2 ~ ~ minecraft:gold_block');
  // A leading slash is optional; a test that fails still runs, and reports it.
  const passed = await bot.command(`/execute if block ${xyz(at(2, 0, 0))} minecraft:gold_block`);
  const failed = await bot.command(`execute if block ${xyz(at(2, 0, 0))} minecraft:stone`);
  // One that doesn't parse runs nothing: it has no results.
  const unknown = await bot.command('no_such_command');
  return { placed: placed.results, passed: passed.results, failed: failed.results, unknown: unknown.results,
    feedback: [placed, passed, failed, unknown].map(reply => reply.feedback.length > 0), notText: await code(bot.command(7)) };
});

test('setCommandBlock writes a command block that runs', ['bot.setCommandBlock'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:command_block', 'setblock ~2 ~ ~2 minecraft:command_block', 'setblock ~-2 ~ ~ minecraft:stone'] },
  async t => {
    // Impulse and always active: it runs as soon as it is set.
    bot.setCommandBlock(at(2, 0, 0), `setblock ${xyz(at(2, 1, 0))} minecraft:gold_block`, { alwaysActive: true, trackOutput: false });
    // Repeating and conditional, tracking its output; nothing powers it, so it waits.
    bot.setCommandBlock(at(2, 0, 2), 'say ready', { mode: 1, conditional: true, trackOutput: true });
    await until(() => bot.blockAt(at(2, 1, 0)).name === 'gold_block');
    t.oracle('execute if block ~2 ~1 ~ minecraft:gold_block');
    t.oracle(`execute if data block ~2 ~ ~ {auto:1b,TrackOutput:0b}`);
    t.oracle('execute if block ~2 ~ ~2 minecraft:repeating_command_block[conditional=true]');
    t.oracle(`execute if data block ~2 ~ ~2 {Command:"say ready",auto:0b,TrackOutput:1b}`);
    return {
      ran: bot.blockAt(at(2, 1, 0)).name, repeating: bot.blockAt(at(2, 0, 2)).name,
      badMode: codeNow(() => bot.setCommandBlock(at(2, 0, 2), 'say hi', { mode: 3 })),
      notACommandBlock: codeNow(() => bot.setCommandBlock(at(-2, 0, 0), 'say hi')),
    };
  });

// The inventory as the world sees it: deposited into a chest, where the game counts it.
test('creative.setInventorySlot puts items in a slot', ['bot.creative', 'bot.creative.setInventorySlot', 'Item'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:chest'] }, async t => {
    await bot.creative.clearInventory();
    await bot.creative.setInventorySlot(36, new Item('cobblestone', 64));
    await bot.creative.setInventorySlot(37, new Item('oak_planks', 5));
    await bot.creative.setInventorySlot(45, new Item('torch', 3));
    const slots = [36, 37, 45].map(slot => bot.inventory.slots[slot] && [bot.inventory.slots[slot].name, bot.inventory.slots[slot].count]);
    // null empties a slot.
    await bot.creative.setInventorySlot(37, null);
    await bot.store(at(2, 0, 0), ['cobblestone', 'oak_planks']);
    t.oracle('execute if items block ~2 ~ ~ container.* minecraft:cobblestone', 64);
    t.oracle('execute if items block ~2 ~ ~ container.* minecraft:oak_planks', 0);
    const slotZero = await code(bot.creative.setInventorySlot(0, new Item('stone', 1)));
    const notAnItem = await code(bot.creative.setInventorySlot(36, { name: 'stone', count: 1 }));
    await bot.creative.clearInventory();
    return { slots, slotZero, notAnItem };
  });

// Text as plain strings and styled compounds, and as a 1.21.1 command writes it: JSON.
const plainText = node => node.type === 'string' ? node.value : { text: node.value.text.value, bold: !!node.value.bold?.value };
const json = node => `'${JSON.stringify(plainText(node))}'`;
const snbt = node => node.type === 'string' ? JSON.stringify(node.value) : `{text:"${node.value.text.value}",bold:${!!node.value.bold?.value}}`;
const textForm = bot.version === '1.21.1' ? json : snbt;

test('a lore of plain and styled lines is set as written', ['Item.customLore', 'Item.components', 'bot.creative.setInventorySlot'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:chest'] }, async t => {
    await bot.creative.clearInventory();
    const stick = new Item('stick', 1);
    stick.components.push({ type: 'lore', data: [{ type: 'string', value: 'plain' },
      { type: 'compound', value: { text: { type: 'string', value: 'bold' }, bold: { type: 'byte', value: 1 } } }] });
    await bot.creative.setInventorySlot(36, stick);
    const lore = bot.inventory.slots[36].customLore;
    await bot.store(at(2, 0, 0), ['stick']);
    t.oracle(`execute if items block ~2 ~ ~ container.* minecraft:stick[lore=[${lore.map(textForm)}]]`, 1);
    return { lore: lore.map(plainText) };
  });

test('a book of plain and styled pages decodes', ['Item.componentMap', 'bot.openContainer', 'Window.containerItems'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:chest', `item replace block ~2 ~ ~ container.0 with minecraft:written_book[written_book_content={title:"T",author:"A",pages:${
    bot.version === '1.21.1' ? `['"plain"','{"text":"bold","bold":true}']` : '["plain",{text:"bold",bold:true}]'}}]`] }, async t => {
    const window = await bot.openContainer(bot.blockAt(at(2, 0, 0)));
    const [book] = window.containerItems();
    await window.close();
    const pages = book.componentMap.get('written_book_content').data.pages.map(page => page.content);
    t.oracle(`execute if items block ~2 ~ ~ container.0 minecraft:written_book[written_book_content={title:"T",author:"A",pages:[${pages.map(textForm)}]}]`, 1);
    return { pages: pages.map(plainText) };
  });

test('creative.clearInventory empties every slot', ['bot.creative.clearInventory'], { setup: [...reset, 'setblock ~2 ~ ~ minecraft:chest'] }, async t => {
  for (const [slot, name] of [[9, 'stone'], [36, 'dirt'], [45, 'torch'], [5, 'iron_helmet']]) await bot.creative.setInventorySlot(slot, new Item(name, 1));
  const before = bot.inventory.slots.filter(Boolean).length;
  await bot.creative.clearInventory();
  // Nothing is left to deposit.
  const stored = await bot.store(at(2, 0, 0), () => true).catch(e => e.code);
  t.oracle('execute if items block ~2 ~ ~ container.* *', 0);
  return { before, after: bot.inventory.slots.filter(Boolean).length, stored };
});

// A stone cube with one empty cell inside, which no flight can reach.
test('creative flight takes off, flies to a point, hovers and lands', ['bot.creative.startFlying', 'bot.creative.flyTo', 'bot.creative.stopFlying'],
  { setup: [...reset, 'fill ~6 ~ ~-1 ~8 ~2 ~1 minecraft:stone', 'setblock ~7 ~1 ~ minecraft:air'] }, async t => {
    bot.creative.startFlying();
    await bot.waitForTicks(2);
    await bot.creative.flyTo(at(3.5, 4, 0.5));
    const arrived = rel(bot.entity.position);
    // Flying, it stays up.
    await bot.waitForTicks(20);
    const hovering = rel(bot.entity.position);
    bot.creative.stopFlying();
    const landed = await until(() => bot.entity.onGround, 60);
    const ground = rel(bot.entity.position);
    // Too far is refused before it starts, and the agent keeps hovering.
    bot.creative.startFlying();
    await bot.creative.flyTo(at(-2.5, 3, 0.5));
    const tooFar = await code(bot.creative.flyTo(at(400, 4, 0)));
    await bot.waitForTicks(10);
    const stillUp = rel(bot.entity.position);
    // A flight that fails on the way turns flight off, so the agent falls.
    const shut = await code(bot.creative.flyTo(at(7.5, 1, 0.5)));
    const fell = await until(() => bot.entity.onGround, 60);
    t.oracle(`execute as {agent} if entity @s[x=${origin.x - 3},y=${origin.y},z=${origin.z},dx=0.99,dy=0.5,dz=0.99]`);
    return { arrived, hovering, landed, ground, tooFar, stillUp, shut, fell, after: rel(bot.entity.position) };
  });

test('placeAt takes any block by name, or an exact state', ['bot.placeAt'], { setup: reset }, async t => {
  await bot.creative.clearInventory();
  const gold = await bot.placeAt(at(2, 0, 0), 'gold_block');
  const stairs = await bot.placeAt(at(2, 0, 2), 'oak_stairs[facing=north,half=top]');
  t.oracle('execute if block ~2 ~ ~ minecraft:gold_block');
  t.oracle('execute if block ~2 ~ ~2 minecraft:oak_stairs[facing=north,half=top]');
  await bot.creative.clearInventory();
  return { gold: gold.name, stairs: [stairs.name, stairs.getProperties().facing, stairs.getProperties().half] };
});

// With commands, build writes the whole plan at once, replacing what is in the way when told to.
test('build writes a plan at once with commands', ['bot.build', 'BuildResult.stopped', 'BuildResult.placed', 'BuildResult.remaining',
  'BuildResult.waiting'], { setup: [...reset, 'setblock ~4 ~ ~ minecraft:dirt'] }, async t => {
  const cells = [];
  for (let x = 2; x <= 4; x++) for (let y = 0; y <= 2; y++) cells.push([origin.x + x, origin.y + y, origin.z, y === 2 ? 'oak_slab[type=top]' : 'stone_bricks']);
  const kept = await bot.build(cells, { clear: 'none' });
  const all = await bot.build(cells, { clear: 'all' });
  t.oracle('execute if block ~4 ~ ~ minecraft:stone_bricks');
  t.oracle('execute if block ~3 ~2 ~ minecraft:oak_slab[type=top]');
  const summary = ({ stopped, placed, remaining, waiting }) => ({ stopped, placed, remaining, waiting });
  return { kept: summary(kept), all: summary(all) };
});
