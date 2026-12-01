// Reading, breaking and placing blocks, as a Survival agent, so mining takes time, tools matter and blocks drop.
// The agent stands at the origin, on the flat world's grass. Its items come from a supply chest and go back to a bin.
const reset = ['fill ~-10 ~ ~-10 ~10 ~6 ~10 minecraft:air', 'fill ~-10 ~-1 ~-10 ~10 ~-1 ~10 minecraft:grass_block',
  'kill @e[type=minecraft:item,distance=..16]', 'kill @e[type=minecraft:armor_stand,distance=..16]', 'tp {agent} ~ ~ ~ 0 0',
  'setblock ~-3 ~ ~-3 minecraft:chest', 'setblock ~3 ~ ~-3 minecraft:chest', 'gamemode creative @s', 'tp @s ~-6 ~ ~6'];
const ORIGIN = [200, -60, 0];
area({ origin: ORIGIN, mode: 'survival', setup: reset });

const supply = () => at(-3, 0, -3), bin = () => at(3, 0, -3);
// Setup commands that put these items in the supply chest: [['stone_pickaxe', 1], ...].
const stock = items => items.map(([name, count = 1], slot) => `item replace block ~-3 ~ ~-3 container.${slot} with minecraft:${name} ${count}`);
// Empties the inventory, the off hand included, into the bin.
async function emptied() {
  if (bot.inventory.slots[45]) await bot.unequip('off-hand');
  if (bot.inventory.items().length) await bot.store(bin(), () => true);
}
// Empties the inventory, then takes all the supply chest holds.
async function stocked() {
  await emptied();
  await bot.take(supply(), () => true);
}
const held = () => bot.heldItem?.name ?? null;
const code = async promise => { try { await promise; return null; } catch (e) { return e.code ?? e.name; } };

test('blockAt reads a block and its state', ['bot.blockAt', 'Block.name', 'Block.position', 'Block.getProperties'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:oak_stairs[facing=east,half=top]'] }, async t => {
    const stairs = bot.blockAt(at(2, 0, 0));
    const { facing, half } = stairs.getProperties();
    // The game agrees with what was read, and refuses a state that wasn't.
    t.oracle(`execute if block ${xyz(stairs.position)} minecraft:${stairs.name}[facing=${facing},half=${half}]`);
    t.oracle(`execute if block ${xyz(stairs.position)} minecraft:${stairs.name}[facing=west]`, false);
    return { name: stairs.name, position: rel(stairs.position), facing, half };
  });

test('blocks describe themselves as the game sees them', ['Block.displayName', 'Block.type', 'Block.diggable', 'Block.stateId',
  'Block.hardness', 'Block.transparent', 'Block.isWaterlogged', 'Block.material', 'Block.boundingBox', 'Block.shapes', 'Block.drops'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:stone', 'setblock ~2 ~ ~1 minecraft:glass', 'setblock ~2 ~ ~2 minecraft:oak_slab[type=bottom,waterlogged=true]',
    'setblock ~2 ~ ~-1 minecraft:torch', 'setblock ~2 ~ ~-2 minecraft:bedrock',
    // The dirt stands on stone, so grass can't spread onto it.
    'fill ~-3 ~-1 ~-1 ~-1 ~-1 ~1 minecraft:stone', 'setblock ~-2 ~ ~ minecraft:dirt'] }, async t => {
    const names = id => bot.registry.items[id]?.name;
    const read = (dx, dz) => {
      const block = bot.blockAt(at(dx, 0, dz));
      const { name, displayName, type, diggable, stateId, hardness, transparent, isWaterlogged, material, boundingBox, shapes, drops } = block;
      // material names the tag of tools that mine it faster.
      if (material?.startsWith('mineable/')) t.oracle(`execute if block ${xyz(block.position)} #minecraft:${material}`);
      return { name, displayName: typeof displayName === 'string', type: type === bot.registry.blocksByName[name].id, diggable,
        stateId: Number.isInteger(stateId), hardness, transparent, isWaterlogged: isWaterlogged ?? null, material: material ?? null,
        boundingBox, shapes, drops: drops.map(names).sort() };
    };
    t.oracle('execute if block ~2 ~ ~2 minecraft:oak_slab[waterlogged=true]');
    return { stone: read(2, 0), glass: read(2, 1), slab: read(2, 2), torch: read(2, -1), bedrock: read(2, -2), dirt: read(-2, 0) };
  });

// A closed stone box with a light block inside: the light there is its own, and no sky reaches it.
test('light and skyLight read the light at a cell', ['Block.light', 'Block.skyLight'],
  { setup: [...reset, 'fill ~3 ~ ~-1 ~5 ~2 ~1 minecraft:stone', 'setblock ~4 ~1 ~ minecraft:light[level=10]'] }, async t => {
    const inside = bot.blockAt(at(4, 1, 0)), open = bot.blockAt(at(0, 1, 0));
    // An inline predicate names its kind by condition on 1.21.1 and by type on 26.3.
    t.oracle(`execute positioned ~4 ~1 ~ if predicate {${bot.version === '1.21.1' ? 'condition' : 'type'}:"minecraft:location_check",predicate:{light:{light:10}}}`);
    return { inside: [inside.name, inside.light, inside.skyLight], open: [open.light, open.skyLight] };
  });

test('canHarvest and digTime follow the held tool', ['Block.canHarvest', 'bot.digTime'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:snow_block', 'setblock ~2 ~ ~1 minecraft:stone', 'setblock ~2 ~ ~-1 minecraft:bedrock',
    ...stock([['wooden_pickaxe']])] }, async t => {
    await emptied();
    const snow = bot.blockAt(at(2, 0, 0)), stone = bot.blockAt(at(2, 0, 1));
    const shovel = bot.registry.itemsByName.wooden_shovel.id, pickaxe = bot.registry.itemsByName.wooden_pickaxe.id;
    const harvest = { snowByHand: !!snow.canHarvest(null), snowWithShovel: !!snow.canHarvest(shovel), stoneWithPickaxe: !!stone.canHarvest(pickaxe),
      stoneWithShovel: !!stone.canHarvest(shovel) };
    // Mining by hand takes as long as digTime says, in game ticks, and drops nothing that can't be harvested.
    const byHand = bot.digTime(snow), started = bot.time.age;
    await bot.dig(snow);
    const ticks = bot.time.age - started;
    await bot.waitForTicks(10);
    t.oracle(`execute if entity @e[type=minecraft:item,distance=..6]`, false);
    // A pickaxe mines stone faster than a hand.
    const stoneByHand = bot.digTime(stone);
    await stocked();
    await bot.equip('wooden_pickaxe');
    const stoneWithPickaxe = bot.digTime(stone);
    await emptied();
    return { harvest, snowByHand: byHand, tookAsLong: ticks >= byHand / 50 && ticks <= byHand / 50 + 10, stone: [stoneByHand, stoneWithPickaxe],
      bedrock: bot.digTime(bot.blockAt(at(2, 0, -1))) === Infinity };
  });

// Shears, a sword and a pickaxe on blocks each has its own speed for, at x 2 and -2; the vine hangs on stone to its south.
// 26.3 adds wool slabs and stairs, which shears cut as fast as wool.
const DIGS = [['shears', 'white_wool', 2, -2], ['shears', 'oak_leaves[persistent=true]', 2, -1], ['shears', 'cobweb', 2, 0],
  ['shears', 'vine[south=true]', 2, 2], ['iron_sword', 'cobweb', -2, -2], ['iron_sword', 'bamboo', -2, -1],
  ['iron_sword', 'pumpkin', -2, 0], ['iron_pickaxe', 'stone', -2, 1]];
const WOOL_SHAPES = bot.version === '1.21.1' ? [] : [['shears', 'white_wool_slab', 2, 1], ['shears', 'white_wool_stairs', -2, 2]];
test('digTime is how long a dig with shears, a sword or a pickaxe takes', ['bot.digTime', 'bot.dig', 'bot.equip'],
  { setup: [...reset, 'setblock ~2 ~ ~3 minecraft:stone', ...[...DIGS, ...WOOL_SHAPES].map(([, block, dx, dz]) => `setblock ~${dx} ~ ~${dz} minecraft:${block}`),
    ...stock([['shears'], ['iron_sword'], ['iron_pickaxe']])] }, async t => {
    await stocked();
    // Each dig's ticks as digTime has them, and whether the dig took that long: it takes a few ticks more to report,
    // more on a busy computer, where a wrong speed is many ticks out.
    const timed = async digs => {
      const facts = {};
      for (const [tool, , dx, dz] of digs) {
        await bot.equip(tool);
        const target = bot.blockAt(at(dx, 0, dz)), predicted = bot.digTime(target) / 50, started = bot.time.age;
        await bot.dig(target);
        const took = bot.time.age - started;
        facts[`${tool} ${target.name}`] = [predicted, took >= predicted && took <= predicted + 6];
        t.oracle(`execute if block ${xyz(target.position)} minecraft:air`);
      }
      return facts;
    };
    const facts = { ...await timed(DIGS), woolShapes: await timed(WOOL_SHAPES) };
    await bot.waitForTicks(10);
    await emptied();
    return facts;
  });

test('tool.equipForBlock holds the fastest tool that drops the block', ['bot.tool', 'bot.tool.equipForBlock'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:stone', 'setblock ~2 ~ ~1 minecraft:obsidian', 'setblock ~2 ~ ~-1 minecraft:dirt',
    ...stock([['wooden_pickaxe'], ['stone_pickaxe'], ['wooden_shovel']])] }, async t => {
    await stocked();
    await bot.tool.equipForBlock(bot.blockAt(at(2, 0, -1)));
    const forDirt = held();
    // Nothing here mines obsidian so that it drops: the hand stays as it was, or with requireHarvest it throws.
    await bot.tool.equipForBlock(bot.blockAt(at(2, 0, 1)));
    const forObsidian = held();
    const required = await code(bot.tool.equipForBlock(bot.blockAt(at(2, 0, 1)), { requireHarvest: true }));
    // Left in hand for the game to check.
    await bot.tool.equipForBlock(bot.blockAt(at(2, 0, 0)));
    t.oracle(`execute if items entity {agent} weapon.mainhand minecraft:${held()}`);
    return { forStone: held(), forDirt, forObsidian, required };
  });

test('canDigBlock needs a diggable block within reach', ['bot.canDigBlock'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:stone', 'setblock ~8 ~ ~ minecraft:stone', 'setblock ~2 ~ ~1 minecraft:bedrock'] }, async t => ({
    near: bot.canDigBlock(bot.blockAt(at(2, 0, 0))), far: bot.canDigBlock(bot.blockAt(at(8, 0, 0))),
    bedrock: bot.canDigBlock(bot.blockAt(at(2, 0, 1))), air: bot.canDigBlock(bot.blockAt(at(1, 1, 1))),
  }));

test('dig breaks a block and reports the update', ['bot.dig', 'bot.on', 'bot.off', 'bot.event:blockUpdate'],
  { setup: [...reset, 'setblock ~1 ~ ~1 minecraft:dirt'] }, async t => {
    await emptied();
    const block = bot.blockAt(at(1, 0, 1));
    const update = nextEvent('blockUpdate', { where: (before, after) => after?.position.equals(block.position) });
    // forceLook 'ignore' mines without turning first.
    await bot.dig(block, 'ignore');
    const [before, after] = await update;
    t.oracle(`execute if block ${xyz(block.position)} minecraft:air`);
    await bot.waitForTicks(10);
    await emptied();
    return { dug: block.name, before: before?.name ?? null, after: after.name };
  });

test('dig refuses an unbreakable or changed block', ['bot.dig'], { setup: [...reset, 'setblock ~2 ~ ~ minecraft:bedrock', 'setblock ~2 ~ ~1 minecraft:dirt'] },
  async t => {
    await emptied();
    const dirt = bot.blockAt(at(2, 0, 1));
    const unbreakable = await code(bot.dig(bot.blockAt(at(2, 0, 0))));
    t.oracle('execute if block ~2 ~ ~ minecraft:bedrock');
    // A block read before it changed is refused, not dug: here, dirt already dug away.
    await bot.dig(dirt);
    const changed = await code(bot.dig(dirt));
    await bot.waitForTicks(10);
    await emptied();
    return { unbreakable, changed, missing: await code(bot.dig(null)) };
  });

test('stopDigging aborts a dig and leaves the block', ['bot.stopDigging', 'bot.targetDigBlock'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:stone'] }, async t => {
    await emptied();
    const stone = bot.blockAt(at(2, 0, 0));
    const idle = bot.targetDigBlock;
    // Stone by hand takes 7.5 s.
    const digging = bot.dig(stone).then(() => null, e => e.code);
    await bot.waitForTicks(10);
    const target = bot.targetDigBlock && [bot.targetDigBlock.name, rel(bot.targetDigBlock.position)];
    bot.stopDigging();
    const aborted = await digging;
    t.oracle(`execute if block ${xyz(stone.position)} minecraft:stone`);
    return { idle, target, aborted, after: bot.targetDigBlock };
  });

test('collectBlock.collect mines, gathers and reports what it missed', ['bot.collectBlock', 'bot.collectBlock.collect',
  'Gathered.collected', 'Gathered.missed'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:dirt', 'setblock ~2 ~ ~1 minecraft:snow_block', 'summon minecraft:item ~-2 ~ ~2 {Item:{id:"minecraft:apple",count:2}}'] },
  async t => {
    await emptied();
    const apple = Object.values(bot.entities).find(e => e.name === 'item');
    // Snow drops nothing without a shovel, so it is left and reported; dirt and the apple are gathered.
    const { collected, missed } = await bot.collectBlock.collect([bot.blockAt(at(2, 0, 0)), bot.blockAt(at(2, 0, 1)), apple]);
    t.oracle('execute if block ~2 ~ ~ minecraft:air');
    t.oracle('execute if block ~2 ~ ~1 minecraft:snow_block');
    // When every target fails, it throws as Mineflayer's does.
    const allMissed = await code(bot.collectBlock.collect(bot.blockAt(at(2, 0, 1))));
    await emptied();
    return { collected: collected.map(({ name, count }) => [name, count]).sort(), missed: missed.map(({ name, position }) => [name, rel(position)]), allMissed };
  });

test('placeAt fills a cell with the held block or one named', ['bot.placeAt'],
  { setup: [...reset, 'setblock ~3 ~ ~ minecraft:stone', ...stock([['oak_planks', 4], ['cobblestone', 4]])] }, async t => {
    await stocked();
    await bot.equip('oak_planks');
    const plank = await bot.placeAt(at(2, 0, 2));
    const cobble = await bot.placeAt(at(-2, 0, 2), 'cobblestone');
    t.oracle('execute if block ~2 ~ ~2 minecraft:oak_planks');
    t.oracle('execute if block ~-2 ~ ~2 minecraft:cobblestone');
    const occupied = await code(bot.placeAt(at(3, 0, 0), 'cobblestone'));
    const none = await code(bot.placeAt(at(2, 0, -2), 'gold_block'));
    await emptied();
    return { plank: [plank.name, rel(plank.position)], cobble: [cobble.name, rel(cobble.position)], occupied, none };
  });

test('placeBlock places the held block against a face', ['bot.placeBlock', 'Vec3'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:stone', ...stock([['oak_planks', 2]])] }, async t => {
    await stocked();
    await bot.equip('oak_planks');
    await bot.placeBlock(bot.blockAt(at(2, 0, 0)), new Vec3(0, 1, 0));
    // The side facing the body; the others face away from its eyes.
    await bot.placeBlock(bot.blockAt(at(2, 0, 0)), new Vec3(-1, 0, 0));
    t.oracle('execute if block ~2 ~1 ~ minecraft:oak_planks');
    t.oracle('execute if block ~1 ~ ~ minecraft:oak_planks');
    const badFace = await code(bot.placeBlock(bot.blockAt(at(2, 0, 0)), new Vec3(1, 1, 0)));
    await emptied();
    return { badFace };
  });

test('dig and placeBlock need the block in view, not only in reach', ['bot.dig', 'bot.placeBlock', 'Vec3'],
  { setup: [...reset, 'fill ~1 ~ ~1 ~3 ~2 ~3 minecraft:glass', 'setblock ~2 ~ ~ minecraft:stone', 'fill ~ ~ ~ ~ ~2 ~ minecraft:stone',
    'tp {agent} ~ ~3 ~ -90 0', 'setblock ~ ~3 ~1 minecraft:chest', 'item replace block ~ ~3 ~1 container.0 with minecraft:oak_planks 1'] }, async t => {
    await emptied();
    await bot.take(at(0, 3, 1), () => true);
    await bot.equip('oak_planks');
    // A cube of glass three wide: from above, the middle shows none of its faces.
    const buried = await code(bot.dig(bot.blockAt(at(2, 1, 2))));
    t.oracle('execute if block ~2 ~1 ~2 minecraft:glass');
    // From a pillar, the stone's top shows and its far side doesn't, though the cell beyond it does.
    const farSide = await code(bot.placeBlock(bot.blockAt(at(2, 0, 0)), new Vec3(1, 0, 0)));
    t.oracle('execute if block ~3 ~ ~ minecraft:air');
    await bot.placeBlock(bot.blockAt(at(2, 0, 0)), new Vec3(0, 1, 0));
    t.oracle('execute if block ~2 ~1 ~ minecraft:oak_planks');
    return { buried, farSide };
  });

// Options whose members are noted as the API reads them, so a case can claim an input type's members.
const reading = (type, options) => new Proxy(Object.assign(Object.create(null), options), {
  get(target, key) { if (typeof key === 'string' && key in target) __touched.add(`${type}.${key}`); return target[key]; },
});

test('PlaceOptions choose the half, the hit point, the hand and the swing', ['PlaceOptions.half', 'PlaceOptions.delta',
  'PlaceOptions.offhand', 'PlaceOptions.swingArm', 'PlaceOptions.showHand', 'PlaceOptions.forceLook'],
  { setup: [...reset, 'fill ~2 ~ ~-1 ~2 ~ ~1 minecraft:stone', ...stock([['oak_slab', 4], ['cobblestone', 2], ['stone_pickaxe']])] }, async t => {
    await stocked();
    const place = (dz, options) => bot._placeBlockWithOptions(bot.blockAt(at(2, 0, dz)), new Vec3(-1, 0, 0), reading('PlaceOptions', options));
    await bot.equip('oak_slab');
    // A side face's upper half makes a top slab, as does a hit point high on the face; the lower half a bottom one.
    // forceLook 'ignore' places without turning to it.
    const look = () => [bot.entity.yaw, bot.entity.pitch].map(n => n.toFixed(3)).join();
    const before = look();
    await place(-1, { half: 'top', forceLook: 'ignore' });
    const keptLook = look() === before;
    await place(0, { delta: new Vec3(0, 0.9, 0.5) });
    await place(1, { half: 'bottom', swingArm: 'left', showHand: false });
    t.oracle('execute if block ~1 ~ ~-1 minecraft:oak_slab[type=top]');
    t.oracle('execute if block ~1 ~ ~ minecraft:oak_slab[type=top]');
    t.oracle('execute if block ~1 ~ ~1 minecraft:oak_slab[type=bottom]');
    // From the off hand, while the main hand holds a pickaxe.
    await bot.equip('cobblestone', 'off-hand');
    await bot.equip('stone_pickaxe');
    await bot._placeBlockWithOptions(bot.blockAt(at(2, 0, 0)), new Vec3(0, 1, 0), reading('PlaceOptions', { offhand: true }));
    t.oracle('execute if block ~2 ~1 ~ minecraft:cobblestone');
    const badHalf = await code(place(1, { half: 'middle' }));
    await emptied();
    return { keptLook, turnedOtherwise: look() !== before, badHalf };
  });

test('placeEntity places an armor stand', ['bot.placeEntity'],
  { setup: [...reset, ...stock([['armor_stand'], ['dirt']])] }, async t => {
    await stocked();
    await bot.equip('dirt');
    const notAnEntity = await code(bot.placeEntity(bot.blockAt(at(2, -1, 0)), new Vec3(0, 1, 0)));
    await bot.equip('armor_stand');
    const stand = await bot.placeEntity(bot.blockAt(at(2, -1, 0)), new Vec3(0, 1, 0));
    t.oracle('execute positioned ~2 ~ ~ if entity @e[type=minecraft:armor_stand,distance=..1]');
    await emptied();
    return { stand: [stand.name, rel(stand.position)], notAnEntity };
  });

test('updateSign writes either side of a sign', ['bot.updateSign', 'bot.event:blockEntityData', 'bot.event:error'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:stone', ...stock([['oak_sign']])] }, async t => {
    await stocked();
    // Placing a sign opens its editor for one update.
    const sign = await bot.placeAt(at(2, 1, 0), 'oak_sign');
    const data = nextEvent('blockEntityData', { where: block => block.position.equals(sign.position) });
    bot.updateSign(sign, 'Front\nline two');
    await data;
    // Activating it opens the editor again, here for the back.
    await bot.activateBlock(bot.blockAt(sign.position));
    bot.updateSign(bot.blockAt(sign.position), 'Back', true);
    await bot.waitForTicks(5);
    // Five lines are more than a sign holds: the error event says so, and nothing is sent.
    const refused = nextEvent('error');
    bot.updateSign(bot.blockAt(sign.position), 'a\nb\nc\nd\ne');
    const [error] = await refused;
    const text = JSON.stringify(bot.blockAt(sign.position).blockEntity);
    t.oracle(`execute if block ${xyz(sign.position)} #minecraft:signs`);
    await emptied();
    return { front: text.includes('Front') && text.includes('line two'), back: text.includes('Back'), error: error.message.includes('four lines') };
  });

test('activateBlock plays a note block', ['bot.activateBlock', 'bot.event:noteHeard'],
  { setup: [...reset, 'setblock ~2 ~ ~2 minecraft:note_block[note=0]'] }, async t => {
    const block = bot.blockAt(at(2, 0, 2));
    const heard = nextEvent('noteHeard');
    await bot.activateBlock(block);
    const [, instrument, note] = await heard;
    // A click tunes it up one step, then plays it.
    t.oracle(`execute if block ${xyz(block.position)} minecraft:note_block[note=${note}]`);
    return { instrument: instrument.name, note };
  });

// A lever beside a piston: flipping it pushes, flipping it back pulls.
test('pistonMove reports a piston pushing and pulling', ['bot.event:pistonMove', 'bot.once'],
  { setup: [...reset, 'setblock ~3 ~ ~ minecraft:sticky_piston[facing=up]', 'setblock ~3 ~ ~1 minecraft:lever[face=floor,facing=south]'] }, async t => {
    const lever = () => bot.blockAt(at(3, 0, 1));
    // A once listener hears only the first move.
    let heardOnce = 0;
    bot.once('pistonMove', () => heardOnce++);
    const push = nextEvent('pistonMove');
    await bot.activateBlock(lever());
    const [piston, pushAction, pushDirection] = await push;
    const extended = await until(() => bot.blockAt(at(3, 0, 0)).getProperties().extended === true);
    const pull = nextEvent('pistonMove');
    await bot.activateBlock(lever());
    const [, pullAction, pullDirection] = await pull;
    await until(() => bot.blockAt(at(3, 0, 0)).getProperties().extended === false);
    t.oracle('execute if block ~3 ~ ~ minecraft:sticky_piston[extended=false]');
    return { piston: [piston.name, rel(piston.position)], push: [pushAction, pushDirection], extended, pull: [pullAction, pullDirection], heardOnce };
  });

// The player, looking at the top of a stone, mines it by hand for five seconds, two thirds of the way, then lets go.
test('blockBreakProgress events report another\'s mining', ['bot.event:blockBreakProgressObserved', 'bot.event:blockBreakProgressEnd'],
  { setup: [...reset, 'setblock ~2 ~ ~4 minecraft:stone', 'gamemode survival @s', 'tp @s ~2.5 ~ ~2.5',
    { ui: 'dev_look', x: ORIGIN[0] + 2, y: ORIGIN[1], z: ORIGIN[2] + 4 }, { ui: 'dev_press', button: 0, ticks: 100 }] }, async t => {
    const stages = [];
    const listener = (block, stage, breaker) => stages.push([block.name, rel(block.position), stage, breaker?.username ?? null]);
    bot.on('blockBreakProgressObserved', listener);
    const [block, breaker] = await nextEvent('blockBreakProgressEnd', { ms: 9000 });
    bot.off('blockBreakProgressObserved', listener);
    t.oracle('execute if block ~2 ~ ~4 minecraft:stone');
    // Stages climb from 0 to 9 as the block cracks; which ones a script sees depends on when it starts.
    const climbing = stages.every((row, i) => i === 0 || row[2] > stages[i - 1][2]);
    return { observed: stages.length > 0 && stages.every(row => row[0] === 'stone' && row[1].join() === '2,0,4' && row[3] === bot.owner),
      climbing, end: [block.name, rel(block.position), breaker?.username === bot.owner] };
  });

async function until(check, ticks = 40) {
  for (let t = 0; t < ticks && !check(); t++) await bot.waitForTicks(1);
  return check();
}

// What chestLidMove reports as a chest is opened and closed.
async function lid(block) {
  const opened = nextEvent('chestLidMove', { where: (b, n) => n > 0 });
  const window = await bot.openContainer(block);
  const [chest, count, partner] = await opened;
  const closed = nextEvent('chestLidMove', { where: (b, n) => n === 0 });
  await window.close();
  const [, after] = await closed;
  return { chest: [chest.name, rel(chest.position)], count, partner: partner && [partner.name, rel(partner.position)], after };
}

test('chestLidMove reports a chest opening and closing', ['bot.event:chestLidMove'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:chest[facing=west]', 'setblock ~-1 ~ ~2 minecraft:chest[facing=north,type=left]',
    'setblock ~ ~ ~2 minecraft:chest[facing=north,type=right]'] }, async t =>
    // The double chest reports at its right half, with its left half as partner, whichever half was opened.
    ({ single: await lid(bot.blockAt(at(2, 0, 0))), double: await lid(bot.blockAt(at(-1, 0, 2))) }));

// 26.3's copper chests move their lids as chests do. Halves placed at two ages join as one: the game gives both one age.
if (bot.version !== '1.21.1') test('chestLidMove reports copper chests of any age', ['bot.event:chestLidMove'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:waxed_oxidized_copper_chest[facing=west]',
    'setblock ~-1 ~ ~2 minecraft:copper_chest[facing=north,type=left]', 'setblock ~ ~ ~2 minecraft:weathered_copper_chest[facing=north,type=right]'] },
  async t => ({ single: await lid(bot.blockAt(at(2, 0, 0))), double: await lid(bot.blockAt(at(-1, 0, 2))) }));

test('build bridges out from a cliff, placing against its side from the edge', ['bot.build', 'BuildResult.stopped', 'BuildResult.placed'],
  { setup: [...reset, 'fill ~-10 ~7 ~-10 ~10 ~10 ~10 minecraft:air', 'fill ~-3 ~ ~-3 ~-1 ~7 ~3 minecraft:stone', 'tp {agent} ~-2 ~8 ~ -90 0',
    'setblock ~-3 ~8 ~-2 minecraft:chest', 'item replace block ~-3 ~8 ~-2 container.0 with minecraft:cobblestone 5'] }, async t => {
    // A walk out over an eight-block drop: the first block goes against the cliff's side, seen from the edge of its top.
    await emptied().catch(() => null);
    await bot.take(at(-3, 8, -2), () => true);
    const bridge = [0, 1, 2, 3, 4].map(dx => [origin.x + dx, origin.y + 7, origin.z, 'cobblestone']);
    const { stopped, placed } = await bot.build(bridge);
    for (const [x, y, z] of bridge) t.oracle(`execute if block ${x} ${y} ${z} minecraft:cobblestone`);
    return { stopped, placed };
  });

test('build fills a solid block from the ground', ['bot.build', 'BuildResult.stopped', 'BuildResult.placed'],
  { setup: [...reset, ...stock([['cobblestone', 18]])] }, async t => {
    await stocked();
    // Three by three, two high: placed back to front, no block hides the cells behind it.
    const solid = [0, 1].flatMap(y => [2, 3, 4].flatMap(x => [-1, 0, 1].map(z => [origin.x + x, origin.y + y, origin.z + z, 'cobblestone'])));
    const { stopped, placed } = await bot.build(solid);
    for (const [x, y, z] of solid) t.oracle(`execute if block ${x} ${y} ${z} minecraft:cobblestone`);
    await emptied();
    return { stopped, placed };
  });

test('build waits for materials a Survival agent lacks', ['bot.build', 'BuildResult.stopped', 'BuildResult.placed',
  'BuildResult.remaining', 'BuildResult.waiting', 'BuildResult.examples', 'BuildResult.need', 'BuildResult.need[].need',
  'BuildResult.need[].have'], { setup: [...reset, ...stock([['cobblestone', 1]])] }, async t => {
    await stocked();
    const plan = [[2, 0, 2, 'cobblestone'], [3, 0, 2, 'cobblestone'], [4, 0, 2, 'cobblestone']].map(([x, y, z, name]) => [origin.x + x, origin.y + y, origin.z + z, name]);
    const result = await bot.build(plan);
    const placedHere = plan.filter(([x, y, z]) => bot.blockAt(new Vec3(x, y, z)).name === 'cobblestone').map(([x, y, z]) => rel(new Vec3(x, y, z)));
    for (const p of placedHere) t.oracle(`execute if block ~${p[0]} ~${p[1]} ~${p[2]} minecraft:cobblestone`);
    const { stopped, placed, remaining, waiting, examples, need } = result;
    await emptied();
    return { stopped, placed, remaining, waiting, examples: Object.keys(examples).sort(), wants: examples.materials?.[0]?.wants ?? null,
      need: Object.fromEntries(Object.entries(need ?? {}).map(([name, entry]) => [name, [entry.need, entry.have]])), placedHere: placedHere.length };
  });
