// The world around the agent: game state, time, weather, the registry, searches, views, stations and what it hears.
// The agent stands at the origin, on the flat world's grass, in Creative + commands, so a case can run a command when the
// world must change while it watches. A command's own result is the game's word, so it serves as a check mid-case.
// Every case starts from a clear arena with the agent at its centre.
const reset = ['fill ~-12 ~ ~-12 ~12 ~6 ~12 minecraft:air', 'fill ~-12 ~-1 ~-12 ~12 ~-1 ~12 minecraft:grass_block',
  'kill @e[type=minecraft:armor_stand,distance=..16]', 'tp {agent} ~ ~ ~ 0 0'];
area({ origin: [400, -60, 0], mode: 'creative_commands', setup: reset });

// Whether a command succeeded, as the game says.
const passes = async command => (await bot.command(command)).results[0]?.success === true;
const value = async command => (await bot.command(command)).results[0]?.result;
// Waits up to ticks for check() to hold.
async function until(check, ticks = 40) {
  for (let t = 0; t < ticks && !check(); t++) await bot.waitForTicks(1);
  return check();
}

test('game reports the dimension, mode, world limits and difficulty', ['bot.game', 'Game.dimension', 'Game.gameMode',
  'Game.difficulty', 'Game.hardcore', 'Game.minY', 'Game.height', 'bot.version'], { setup: reset }, async t => {
  const { dimension, gameMode, difficulty, hardcore, minY, height } = bot.game;
  t.oracle(`execute as {agent} at @s if dimension minecraft:${dimension}`);
  t.oracle('difficulty', ['peaceful', 'easy', 'normal', 'hard'].indexOf(difficulty));
  // The lowest and highest cells are in the world; one more either way is not.
  t.oracle(`execute unless block ~ ${minY} ~ minecraft:structure_void`);
  t.oracle(`execute unless block ~ ${minY - 1} ~ minecraft:structure_void`, false);
  t.oracle(`execute unless block ~ ${minY + height - 1} ~ minecraft:structure_void`);
  t.oracle(`execute unless block ~ ${minY + height} ~ minecraft:structure_void`, false);
  // version names the target, so it is expected to differ between targets.
  return { dimension, gameMode, difficulty, hardcore, minY, height, version: bot.version };
});

test('spawnPoint follows setworldspawn', ['bot.spawnPoint'], { setup: reset }, async t => {
  const before = bot.spawnPoint.clone();
  await bot.command(`setworldspawn ${xyz(at(3, 0, 3))}`);
  await until(() => bot.spawnPoint.equals(at(3, 0, 3)));
  const moved = rel(bot.spawnPoint);
  await bot.command(`setworldspawn ${xyz(before)}`);
  await until(() => bot.spawnPoint.equals(before));
  return { moved, restored: bot.spawnPoint.equals(before) };
});

// Game rules took snake_case names in 1.21.11.
const daylightRule = async () => (await bot.command('gamerule doDaylightCycle')).results.length ? 'doDaylightCycle' : 'advance_time';

test('time follows the daylight clock', ['bot.time', 'Time.timeOfDay', 'Time.isDay', 'Time.day', 'Time.moonPhase',
  'Time.doDaylightCycle', 'Time.age', 'Time.bigAge', 'Time.bigTime', 'bot.waitForTicks'], { setup: reset }, async t => {
  const rule = await daylightRule();
  const cycle = bot.time.doDaylightCycle;
  await bot.command(`gamerule ${rule} false`);
  await until(() => !bot.time.doDaylightCycle);
  const was = String(bot.time.bigTime);
  const read = async daytime => {
    await bot.command(`time set ${daytime}`);
    await until(() => String(bot.time.bigTime) === String(daytime));
    const { timeOfDay, isDay, day, moonPhase, doDaylightCycle } = bot.time;
    // The game's own clock agrees.
    // 26.3 asks the day timeline: where it is in the day, and how many days have passed.
    const [timeQuery, dayQuery] = bot.version === '1.21.1' ? ['time query daytime', 'time query day'] : ['time query day', 'time query day repetition'];
    if (timeOfDay !== await value(timeQuery) || day !== await value(dayQuery))
      throw new Error(`time ${timeOfDay} day ${day} disagrees with /time query`);
    return { timeOfDay, isDay, day, moonPhase, doDaylightCycle, bigTime: String(bot.time.bigTime) };
  };
  const dusk = await read(13000), nextNoon = await read(30000), fifthNight = await read(4 * 24000 + 18000);
  // The world's age counts game ticks whatever the clock does; waitForTicks waits that many of them.
  const age = bot.time.age, gametime = await value('time query gametime');
  await bot.waitForTicks(20);
  const waited = await value('time query gametime') - gametime;
  const ageAgrees = Math.abs(age - gametime) <= 5 && String(bot.time.bigAge) === String(bot.time.age);
  await bot.command(`time set ${was}`);
  await bot.command(`gamerule ${rule} ${cycle}`);
  await until(() => bot.time.doDaylightCycle === cycle);
  return { dusk, nextNoon, fifthNight, ageAgrees, waitedAtLeast20: waited >= 20 && waited < 30, restored: bot.time.doDaylightCycle === cycle };
});

test('weather follows /weather', ['bot.isRaining', 'bot.rainState', 'bot.thunderState'], { setup: reset }, async t => {
  const wasRaining = bot.isRaining;
  await bot.command('weather clear');
  const clear = await until(() => !bot.isRaining && bot.rainState === 0, 200);
  await bot.command('weather thunder');
  const raining = await until(() => bot.isRaining && bot.rainState === 1 && bot.thunderState === 1, 200);
  // An inline predicate names its kind by condition on 1.21.1 and by type on 26.3.
  const predicate = await passes(`execute if predicate {${bot.version === '1.21.1' ? 'condition' : 'type'}:"minecraft:weather_check",raining:true,thundering:true}`);
  const states = { isRaining: bot.isRaining, rainState: bot.rainState, thunderState: bot.thunderState };
  await bot.command(wasRaining ? 'weather rain' : 'weather clear');
  return { clear, raining, predicate, states };
});

test('registry samples agree with the game', ['bot.registry', 'Registry.blocksByName', 'Registry.blocksByName[].id',
  'Registry.blocksByName[].name', 'Registry.blocksByName[].displayName', 'Registry.blocksByName[].boundingBox',
  'Registry.itemsByName', 'Registry.itemsByName[].id', 'Registry.itemsByName[].name', 'Registry.itemsByName[].displayName',
  'Registry.itemsByName[].stackSize', 'Registry.items', 'Registry.items[].id', 'Registry.items[].name',
  'Registry.items[].displayName', 'Registry.items[].stackSize', 'Registry.attributesByName', 'Registry.effects', 'Registry.effects[].id',
  'Registry.effects[].name', 'Registry.effectsByName', 'Registry.effectsByName[].id', 'Registry.effectsByName[].name',
  'Registry.enchantmentsByName', 'Registry.enchantmentsByName[].id', 'Registry.enchantmentsByName[].name',
  'Registry.enchantmentsByName[].maxLevel', 'Registry.entitiesByName', 'Registry.entitiesByName[].id',
  'Registry.entitiesByName[].name', 'Registry.entitiesByName[].type', 'Registry.foodsByName', 'Registry.blockLoot',
  'Registry.entityLoot', 'Block.type'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:stone', 'setblock ~-2 ~ ~ minecraft:chest', 'summon minecraft:armor_stand ~ ~ ~3',
    'item replace entity @e[type=minecraft:armor_stand,distance=..4,limit=1] weapon.mainhand with minecraft:diamond_sword'] },
  async t => {
    const r = bot.registry;
    // Blocks: the observed block's type is its registry id.
    const stone = bot.blockAt(at(2, 0, 0)), stoneEntry = r.blocksByName[stone.name];
    t.oracle(`execute if block ${xyz(stone.position)} minecraft:${stoneEntry.name}`);
    const blocks = { name: stoneEntry.name, idIsType: stoneEntry.id === stone.type, boundingBox: stoneEntry.boundingBox,
      airBox: r.blocksByName.air.boundingBox, displayName: typeof stoneEntry.displayName === 'string' };
    // Items: a stack holds stackSize and no more.
    const pearl = r.itemsByName.ender_pearl, byId = r.items[pearl.id];
    t.oracle(`item replace block ~-2 ~ ~ container.0 with minecraft:${pearl.name} ${pearl.stackSize}`);
    t.oracle(`item replace block ~-2 ~ ~ container.0 with minecraft:${pearl.name} ${pearl.stackSize + 1}`, false);
    const items = { name: pearl.name, stackSize: pearl.stackSize, displayName: typeof pearl.displayName === 'string',
      byId: [byId.id === pearl.id, byId.name, byId.stackSize, byId.displayName === pearl.displayName] };
    // Enchantments: /enchant refuses one level past the maximum.
    const sharpness = r.enchantmentsByName.sharpness;
    const stand = `@e[type=minecraft:armor_stand,distance=..4,limit=1]`;
    t.oracle(`enchant ${stand} minecraft:${sharpness.name} ${sharpness.maxLevel + 1}`, false);
    t.oracle(`enchant ${stand} minecraft:${sharpness.name} ${sharpness.maxLevel}`);
    // Effects: the id the game puts on the agent is the registry's.
    await bot.command(`effect give ${bot.entity.uuid} minecraft:speed 30 0 true`);
    await until(() => Object.keys(bot.entity.effects).length > 0);
    const applied = Object.values(bot.entity.effects)[0];
    await bot.command(`effect clear ${bot.entity.uuid}`);
    const effects = { applied: r.effects[applied.id].name, byName: r.effectsByName.Speed.id === applied.id && r.effectsByName.Speed.name === r.effects[applied.id].name,
      idsAgree: r.effects[applied.id].id === applied.id };
    // Attributes: the resource names one the game knows, with its default as the zombie's base.
    const maxHealth = r.attributesByName.maxHealth;
    t.oracle(`attribute {agent} ${maxHealth.resource} base get`, maxHealth.default);
    const entity = Object.values(bot.entities).find(e => e.name === 'armor_stand');
    const entities = { armorStand: r.entitiesByName[entity.name].name, type: r.entitiesByName.armor_stand.type,
      zombie: r.entitiesByName.zombie.type, id: Number.isInteger(r.entitiesByName.zombie.id) };
    const bread = r.foodsByName.bread;
    return {
      blocks, items, enchantment: [sharpness.name, sharpness.maxLevel, Number.isInteger(sharpness.id)], effects,
      attribute: maxHealth.default, entities, bread: [bread.foodPoints, bread.saturation],
      stoneLoot: r.blockLoot.stone.drops.map(drop => drop.item).sort(), zombieLoot: r.entityLoot.zombie.drops[0].item,
    };
  });

// A table of each shape: silk touch only, a crop by age, an ore with fortune, leaves with saplings and sticks, a rare
// crop drop, a chance drop, a looting-scaled drop and drops only a player's kill gives.
test('vanilla loot flattens alike on every version', ['Registry.blockLoot', 'Registry.entityLoot'],
  { setup: [...reset, 'setblock ~2 ~ ~ minecraft:glass'] }, async t => {
    const drops = (table, names) => Object.fromEntries(names.map(name =>
      [name, table[name].drops.map(drop => JSON.stringify(drop)).sort().map(drop => JSON.parse(drop))]));
    const blocks = drops(bot.registry.blockLoot, ['glass', 'wheat', 'copper_ore', 'oak_leaves', 'potatoes']);
    const entities = drops(bot.registry.entityLoot, ['cod', 'skeleton', 'wither_skeleton', 'blaze']);
    // Glass mined without silk touch drops nothing.
    t.oracle(`loot spawn ~2 ~1 ~ mine ~2 ~ ~ minecraft:stick`, blocks.glass[0].silkTouch ? 0 : 1);
    return { blocks, entities };
  });

test('a block\'s biome is the game\'s', ['Block.biome', 'Block.biome.name'], { setup: reset }, async t => {
  const { name } = bot.blockAt(at(0, -1, 0)).biome;
  t.oracle(`execute if biome ~ ~-1 ~ minecraft:${name}`);
  return { name };
});

// biomesByName is keyed as the other tables are, by the names a block's biome gives.
test('biomesByName finds a block\'s biome', ['Registry.biomesByName', 'Registry.biomesByName[].id', 'Registry.biomesByName[].name'],
  { setup: reset }, async t => {
    const { name } = bot.blockAt(at(0, -1, 0)).biome;
    const entry = bot.registry.biomesByName[name];
    if (!entry) throw new Error(`biomesByName has no ${name}; its keys look like ${Object.keys(bot.registry.biomesByName)[0]}`);
    return { name, entry: entry.name, id: Number.isInteger(entry.id) };
  });

test('nativeRegistries name this world\'s ids', ['bot.nativeRegistries'], { setup: reset }, async t => {
  const native = bot.nativeRegistries;
  // The world numbers enchantments as it sorts them, so the id of one is where it sits in the list.
  const enchantments = native['minecraft:enchantment'], blocks = native['minecraft:block'];
  return {
    registries: ['minecraft:block', 'minecraft:enchantment', 'minecraft:mob_effect', 'minecraft:potion'].map(name => Array.isArray(native[name])),
    sharpness: enchantments.includes('minecraft:sharpness'), speed: native['minecraft:mob_effect'].includes('minecraft:speed'),
    firstBlocks: blocks.slice(0, 2),
  };
});

// Gold blocks at three distances.
const golds = ['setblock ~2 ~ ~ minecraft:gold_block', 'setblock ~-4 ~ ~ minecraft:gold_block', 'setblock ~ ~3 ~6 minecraft:gold_block'];

test('findBlocks finds by name, id, list and function, nearest first', ['bot.findBlocks', 'bot.findBlock', 'SearchBlock.position'],
  { setup: [...reset, ...golds, 'setblock ~ ~ ~-3 minecraft:diamond_block'] }, async t => {
    const gold = bot.registry.blocksByName.gold_block.id;
    const byName = bot.findBlocks({ matching: 'gold_block', count: 10 }).map(rel);
    for (const p of byName) t.oracle(`execute if block ~${p[0]} ~${p[1]} ~${p[2]} minecraft:gold_block`);
    const byId = bot.findBlocks({ matching: gold, count: 10 }).map(rel);
    const byList = bot.findBlocks({ matching: ['gold_block', 'diamond_block'], count: 2 }).map(rel);
    // A function is first tried on each block type, with no position; it sees positions only when it asks for them.
    let typeTests = 0;
    const byFunction = bot.findBlocks({ matching: block => {
      const seen = __wrap(block, 'SearchBlock');
      if (seen.position === null) typeTests++;
      return block.name === 'gold_block' && (block.position === null || block.position.y === origin.y);
    }, count: 10 }).map(rel);
    const near = bot.findBlocks({ matching: 'gold_block', maxDistance: 3, count: 10 }).map(rel);
    const fromElsewhere = bot.findBlocks({ matching: 'gold_block', point: at(0, 3, 6), count: 1 }).map(rel);
    const nearest = bot.findBlock({ matching: 'gold_block' });
    const none = bot.findBlock({ matching: 'emerald_block' });
    return { byName, sameById: JSON.stringify(byId) === JSON.stringify(byName), byList, byFunction, typeTested: typeTests > 0,
      near, fromElsewhere, nearest: [nearest.name, rel(nearest.position)], none };
  });

// structures/world_signs.nbt: a sign reading Gold, and a blank one two blocks east of it.
test('findBlocks loads block entities with useExtraInfo', ['bot.findBlocks', 'Block.blockEntity'],
  { setup: [...reset, 'place template conformance:world_signs ~1 ~ ~2'] }, async t => {
    const signs = bot.findBlocks({ matching: 'oak_sign', useExtraInfo: true, count: 5 }).map(rel).sort();
    // A function filters with each match's block entity loaded.
    const gold = bot.findBlocks({ matching: 'oak_sign', count: 5, useExtraInfo: block => JSON.stringify(block.blockEntity).includes('Gold') }).map(rel);
    for (const p of signs) t.oracle(`execute if block ~${p[0]} ~${p[1]} ~${p[2]} minecraft:oak_sign`);
    // blockAt reads a block entity unless told not to.
    const sign = at(...gold[0]);
    return { signs, gold, blockAt: [!!bot.blockAt(sign).blockEntity, bot.blockAt(sign, false).blockEntity === undefined] };
  });

test('findBlocks refuses an unknown name and an oversized search', ['bot.findBlocks'], { setup: reset }, async t => {
  const refusal = options => { try { bot.findBlocks(options); return null; } catch (e) { return e.name; } };
  // Only the loaded part of the search counts: 65 blocks is past the working distance, so it is fine.
  return { unknownName: refusal({ matching: 'no_such_block' }), beyond64: refusal({ matching: 'stone', maxDistance: 65 }),
    pastLoaded: refusal({ matching: 'stone', maxDistance: 1000 }),
    badCount: refusal({ matching: 'stone', count: -1 }) };
});

test('blockAtCursor follows a line of sight', ['bot.blockAtCursor'],
  { setup: [...reset, 'setblock ~3 ~1 ~ minecraft:glass', 'setblock ~5 ~1 ~ minecraft:gold_block', 'summon minecraft:armor_stand ~ ~ ~-3',
    'tp @e[type=minecraft:armor_stand,distance=..12] ~ ~ ~-3 0 90'] },
  async t => {
    await bot.lookAt(at(5.5, 1.5, 0.5), true);
    const first = bot.blockAtCursor(8);
    const short = bot.blockAtCursor(1);
    const gold = bot.blockAtCursor(8, block => block.name === 'gold_block');
    t.oracle(`execute if block ${xyz(first.position)} minecraft:${first.name}`);
    // Another entity's line of sight: the armor stand looks straight down.
    const stand = Object.values(bot.entities).find(e => e.name === 'armor_stand');
    const below = bot.blockAtCursor(4, null, stand);
    t.oracle(`execute if block ${xyz(below.position)} minecraft:${below.name}`);
    // Out past the loaded world the ray meets an unknown cell and throws.
    await bot.lookAt(at(-100, 1.6, 0.5), true);
    let beyond; try { bot.blockAtCursor(256); } catch (e) { beyond = e.message.includes('unknown'); }
    return { first: [first.name, rel(first.position)], short, gold: [gold.name, rel(gold.position)], below: [below.name, rel(below.position)], beyond };
  });

test('canSeeBlock is blocked by a wall', ['bot.canSeeBlock'],
  { setup: [...reset, 'setblock ~3 ~ ~ minecraft:gold_block', 'setblock ~-3 ~ ~ minecraft:gold_block', 'fill ~-2 ~ ~-1 ~-2 ~2 ~1 minecraft:stone'] },
  async t => ({ open: bot.canSeeBlock(bot.blockAt(at(3, 0, 0))), walled: bot.canSeeBlock(bot.blockAt(at(-3, 0, 0))) }));

test('slice draws planes through and around a point', ['bot.slice'],
  { setup: [...reset, 'setblock ~1 ~ ~ minecraft:gold_block', 'setblock ~1 ~-1 ~1 minecraft:water', 'setblock ~1 ~1 ~ minecraft:oak_log'] },
  async t => {
    const rows = text => text.split('\n').slice(2);
    return {
      top: rows(bot.slice('y', { radius: 2 })),
      side: rows(bot.slice({ z: origin.z }, { radius: 2 })),
      around: rows(bot.slice('x', { radius: 1, around: at(1, 0, 0) })),
      header: bot.slice('y', { radius: 1 }).split('\n')[0].replace(/-?\d+/g, 'n'),
    };
  });

test('slice refuses a bad plane or radius', ['bot.slice'], { setup: reset }, async t => {
  const code = (...args) => { try { bot.slice(...args); return null; } catch (e) { return e.code; } };
  return { plane: code('w'), radius: code('y', { radius: 33 }) };
});

test('camera renders where it is pointed', ['bot.camera'], { setup: [...reset, 'setblock ~4 ~ ~ minecraft:gold_block'] }, async t => {
  const shot = async options => {
    const { file, camera } = await bot.camera(options);
    const { position, direction, up, fov, ortho, width, height } = camera;
    const round = v => [v.x, v.y, v.z].map(n => Math.round(n * 100) / 100);
    return { jpeg: file.endsWith('.jpg'), size: [width, height], position: rel(position), direction: round(direction),
      up: round(up), fov: fov ?? null, ortho: ortho ?? null };
  };
  // The default looks out of the agent's eyes, the way it faces.
  const plain = await shot({});
  const pointed = await shot({ from: at(0.5, 2.5, 0.5), at: at(4.5, 2.5, 0.5), fov: 50, width: 160, height: 120, entities: false });
  const plan = await shot({ from: at(0.5, 10, 0.5), at: at(0.5, 0, 0.5), ortho: 12, cut: true, width: 200, height: 200 });
  let unknown; try { await bot.camera({ zoom: 2 }); } catch (e) { unknown = e.name; }
  return { plain: { jpeg: plain.jpeg, size: plain.size, fov: plain.fov, ortho: plain.ortho }, pointed, plan, unknown };
});

test('waitForChunksToLoad brings in the world after a teleport', ['bot.waitForChunksToLoad'], { setup: reset }, async t => {
  const away = at(0, 0, 160);
  await bot.command(`tp ${bot.entity.uuid} ${xyz(away)}`);
  await until(() => bot.entity.position.distanceTo(away) < 2);
  await bot.waitForChunksToLoad();
  const there = bot.blockAt(away.offset(30, -1, 30));
  t.oracle(`execute if block ${xyz(there.position)} minecraft:${there.name}`);
  await bot.command(`tp ${bot.entity.uuid} ${xyz(origin)}`);
  await until(() => bot.entity.position.distanceTo(origin) < 2);
  return { known: there.name };
});

// A station and a project block; the project block becomes the player's, as if they had placed it.
const stationBlocks = ['setblock ~3 ~ ~ minecraft:air', 'setblock ~3 ~ ~2 minecraft:air', 'setblock ~-3 ~ ~ minecraft:air',
  'setblock ~3 ~ ~ too_many_agents:station', 'setblock ~3 ~ ~2 too_many_agents:project_block', 'setblock ~-3 ~ ~ too_many_agents:project_block',
  'data modify block ~3 ~ ~2 owner set from entity @s UUID'];

test('stations and projectBlocks list those nearby', ['bot.stations', 'bot.projectBlocks', 'ProjectBlock.pos',
  'ProjectBlock.dimension', 'ProjectBlock.projectId', 'ProjectBlock.color'], { setup: [...reset, ...stationBlocks] }, async t => {
  const stations = bot.stations().map(({ pos, dimension, agentId, id }) => ({ pos: rel(pos), dimension, agentId, id: typeof id }));
  const projects = bot.projectBlocks().map(block => ({ pos: rel(block.pos), dimension: block.dimension, projectId: block.projectId, color: block.color }));
  for (const [rows, block] of [[stations, 'station'], [projects, 'project_block']])
    for (const { pos } of rows) t.oracle(`execute if block ~${pos[0]} ~${pos[1]} ~${pos[2]} too_many_agents:${block}`);
  return { stations, projects: projects.sort((a, b) => a.pos[2] - b.pos[2] || a.pos[0] - b.pos[0]) };
});

// proj_personal is BB's own "No project", there in every BB; clearing the block afterwards leaves nothing behind.
test('configureProjectBlock sets and clears a project', ['bot.configureProjectBlock', 'ProjectBlock.projectId', 'ProjectBlock.color'],
  { setup: [...reset, ...stationBlocks] }, async t => {
    const at32 = at(3, 0, 2);
    const set = await bot.configureProjectBlock(at32, { projectId: 'proj_personal' });
    const linked = await passes(`execute if block ${xyz(at32)} too_many_agents:project_block[linked=true]`);
    const listed = bot.projectBlocks().find(block => block.pos.equals(at32)).projectId;
    const cleared = await bot.configureProjectBlock(at32, { projectId: '' });
    t.oracle(`execute if block ${xyz(at32)} too_many_agents:project_block[linked=false]`);
    const refusal = async (pos, settings) => { try { await bot.configureProjectBlock(pos, settings); return null; } catch (e) { return e.message; } };
    return {
      set: [set.projectId, set.color, rel(set.pos)], linked, listed, cleared: [cleared.projectId, cleared.color],
      unknownProject: await refusal(at32, { projectId: 'proj_no_such_project' }),
      noOwner: await refusal(at(-3, 0, 0), { projectId: '' }),
      notProjectBlock: await refusal(at(3, 0, 0), { projectId: '' }),
      unknownSetting: await refusal(at32, { color: 'red' }),
    };
  });

test('soundEffectHeard hears a note block', ['bot.event:soundEffectHeard'], { setup: [...reset, 'setblock ~2 ~ ~ minecraft:note_block[note=12]'] }, async t => {
  const block = bot.blockAt(at(2, 0, 0));
  const heard = nextEvent('soundEffectHeard', { where: name => name.startsWith('block.note_block') });
  await bot.activateBlock(block);
  const [name, position, volume, pitch] = await heard;
  // A click tunes it up a step, and the pitch is the note's: 2^((note - 12) / 12).
  const { note } = bot.blockAt(at(2, 0, 0)).getProperties();
  t.oracle(`execute if block ${xyz(block.position)} minecraft:note_block[note=${note}]`);
  return { name, position: rel(position), volume, pitchMatchesNote: Math.abs(pitch - 2 ** ((note - 12) / 12)) < 1e-4 };
});

test('particle reports a broken armor stand', ['bot.event:particle', 'Particle.id', 'Particle.name', 'Particle.position',
  'Particle.offset', 'Particle.count', 'Particle.movementSpeed', 'Particle.longDistanceRender', 'Registry.particles',
  'Registry.particles[].id', 'Registry.particles[].name'], { setup: [...reset, 'summon minecraft:armor_stand ~1 ~ ~1'] }, async t => {
  const stand = Object.values(bot.entities).find(e => e.name === 'armor_stand');
  const seen = nextEvent('particle');
  bot.attack(stand);
  const [particle] = await seen;
  t.oracle('execute if entity @e[type=minecraft:armor_stand,distance=..4]', false);
  const { id, name, position, offset, count, movementSpeed, longDistanceRender } = particle;
  const round = v => [v.x, v.y, v.z].map(n => Math.round(n * 100) / 100);
  const entry = bot.registry.particles[id];
  return { name, registry: [entry.name === name, entry.id === id], above: rel(position), offset: round(offset), count, movementSpeed, longDistanceRender };
});
