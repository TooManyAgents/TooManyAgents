// Plans: loading and saving schematics, comparing them with the world, and building them. The agent stands at the
// origin, on the flat world's grass, in Creative without commands, so build flies and places block by block.
const reset = ['fill ~-12 ~ ~-12 ~12 ~8 ~12 minecraft:air', 'fill ~-12 ~-1 ~-12 ~12 ~-1 ~12 minecraft:grass_block', 'tp {agent} ~ ~ ~ 0 0'];
area({ origin: [800, -60, 0], mode: 'creative', setup: reset });

const code = async promise => { try { await promise; return null; } catch (e) { return e.code ?? e.name; } };
const point = v => [v.x, v.y, v.z];
// Options whose members are noted as the API reads them, so a case can claim an input type's members.
const reading = (type, options) => new Proxy(Object.assign(Object.create(null), options), {
  get(target, key) { if (typeof key === 'string' && key in target) __touched.add(`${type}.${key}`); return target[key]; },
});
// A plan of a small porch, corner at 0,0,0: a stone floor, a step facing east, a post, and air the plan wants kept clear.
const porch = [[0, 0, 0, 'stone'], [1, 0, 0, 'stone'], [0, 0, 1, 'stone'], [1, 0, 1, 'stone'],
  [2, 0, 0, 'oak_stairs[facing=east,half=bottom]'], [0, 1, 0, 'oak_fence'], [1, 1, 1, 'air']];

// An uncompressed vanilla structure file (DataVersion of 1.21.1, which later versions upgrade): a row of blocks along x.
function structureFile(names) {
  const out = [];
  const int = n => out.push(n >>> 24 & 255, n >>> 16 & 255, n >>> 8 & 255, n & 255);
  const text = s => { out.push(s.length >> 8, s.length & 255); for (const c of s) out.push(c.charCodeAt(0)); };
  const tag = (type, name) => { out.push(type); text(name); };
  const ints = values => { out.push(3); int(values.length); values.forEach(int); };
  tag(10, '');
  tag(9, 'size'); ints([names.length, 1, 1]);
  tag(9, 'palette'); out.push(10); int(names.length);
  for (const name of names) { tag(8, 'Name'); text(name); out.push(0); }
  tag(9, 'blocks'); out.push(10); int(names.length);
  names.forEach((_, x) => { tag(9, 'pos'); ints([x, 0, 0]); tag(3, 'state'); int(x); out.push(0); });
  tag(3, 'DataVersion'); int(3955);
  out.push(0);
  return new Uint8Array(out);
}

test('schematic reads a block list', ['bot.schematic', 'Schematic.size', 'Schematic.blocks', 'Schematic.materials', 'Schematic.unknown'],
  { setup: reset }, async t => {
    const { size, blocks, materials, unknown } = await bot.schematic(porch);
    // In a file, a block the game doesn't know (another version's or a mod's) is skipped and listed.
    await fs.writeFile('conformance/building_foreign.nbt', structureFile(['minecraft:stone', 'othermod:widget']));
    const foreign = await bot.schematic('conformance/building_foreign.nbt');
    // In your own list, a misspelt name is refused, with a suggestion.
    let misspelt; try { await bot.schematic([[0, 0, 0, 'stone_brick']]); } catch (e) { misspelt = [e.name, e.message.includes('stone_bricks')]; }
    const shape = await code(bot.schematic([[0, 0, 'stone']]));
    return { size: point(size), blocks, materials, unknown, foreign: [foreign.blocks, foreign.unknown], misspelt, shape };
  });

test('schematic captures a box of the world, and save writes it as a structure', ['bot.schematic', 'bot.schematic.save', 'Schematic.size',
  'Schematic.blocks', 'Schematic.materials'],
  { setup: [...reset, 'fill ~2 ~ ~2 ~4 ~ ~3 minecraft:stone_bricks', 'setblock ~3 ~1 ~2 minecraft:lantern', 'place template conformance:world_signs ~2 ~1 ~3'] },
  async t => {
    const box = { from: at(2, 0, 2), to: at(4, 1, 3) };
    const captured = await bot.schematic(box);
    await bot.schematic.save('conformance/building_capture.nbt', box);
    // The saved file loads back as the same plan, and matches the world where it was captured.
    const loaded = await bot.schematic('conformance/building_capture.nbt');
    const there = await bot.diff({ schematic: 'conformance/building_capture.nbt', origin: at(2, 0, 2) });
    const signs = JSON.stringify(bot.blockAt(at(2, 1, 3)).blockEntity).includes('Gold');
    const same = JSON.stringify([point(loaded.size), loaded.blocks, loaded.materials]) === JSON.stringify([point(captured.size), captured.blocks, captured.materials]);
    const badPath = await code(bot.schematic.save('', box));
    return { size: point(captured.size), blocks: captured.blocks, materials: captured.materials, same, matches: [there.cells, there.done], signs, badPath };
  });

// The porch half built: one floor block missing, the step facing west, dirt where the plan wants air, and a fence post.
const halfBuilt = ['setblock ~2 ~ ~2 minecraft:stone', 'setblock ~3 ~ ~2 minecraft:stone', 'setblock ~2 ~ ~3 minecraft:stone',
  'setblock ~4 ~ ~2 minecraft:oak_stairs[facing=west]', 'setblock ~3 ~1 ~3 minecraft:dirt'];

test('diff compares a plan with the world', ['bot.diff', 'BuildTarget.schematic', 'BuildTarget.origin', 'BuildDiff.size', 'BuildDiff.origin',
  'BuildDiff.cells', 'BuildDiff.done', 'BuildDiff.missing', 'BuildDiff.wrongState', 'BuildDiff.conflicts', 'BuildDiff.floating',
  'BuildDiff.unanchored', 'BuildDiff.unloaded', 'BuildDiff.conflicting', 'BuildDiff.materials', 'BuildDiff.materials[].need',
  'BuildDiff.materials[].have', 'BuildDiff.examples'], { setup: [...reset, ...halfBuilt] }, async t => {
    const diff = await bot.diff(reading('BuildTarget', { schematic: porch, origin: at(2, 0, 2) }));
    const { size, cells, done, missing, wrongState, conflicts, floating, unanchored, unloaded, conflicting, materials, examples } = diff;
    // What each example says is there is what the game has there.
    for (const rows of Object.values(examples)) for (const { at: cell, has } of rows)
      if (has) t.oracle(`execute if block ${xyz(cell)} minecraft:${has.replace(/\[.*/, '')}`);
    const shown = Object.fromEntries(Object.entries(examples).map(([kind, rows]) => [kind, rows.map(row => [rel(row.at), row.has ?? null, row.wants])]));
    return { size: point(size), origin: rel(diff.origin), cells, done, missing, wrongState, conflicts, floating, unanchored, unloaded, conflicting,
      materials: Object.fromEntries(Object.entries(materials).map(([name, { need, have }]) => [name, [need, have]])), examples: shown };
  });

test('diff turns, mirrors and ignores air as the target says', ['bot.diff', 'BuildTarget.rotation', 'BuildTarget.mirror', 'BuildTarget.ignoreAir'],
  { setup: [...reset, 'setblock ~2 ~ ~2 minecraft:oak_stairs[facing=south]', 'setblock ~2 ~ ~3 minecraft:stone', 'setblock ~2 ~1 ~3 minecraft:dirt'] },
  async t => {
    // An east-facing step with stone east of it and air above the stone, turned a quarter clockwise: south-facing, stone south.
    const step = [[0, 0, 0, 'oak_stairs[facing=east]'], [1, 0, 0, 'stone'], [1, 1, 0, 'air']];
    const turned = await bot.diff(reading('BuildTarget', { schematic: step, origin: at(2, 0, 2), rotation: 90 }));
    const ignoring = await bot.diff(reading('BuildTarget', { schematic: step, origin: at(2, 0, 2), rotation: 90, ignoreAir: true }));
    // Mirrored along x, the step faces west and the stone is west of it.
    const mirrored = await bot.diff(reading('BuildTarget', { schematic: step, origin: at(1, 0, 2), mirror: 'x' }));
    const counts = d => ({ cells: d.cells, done: d.done, conflicts: d.conflicts, wrongState: d.wrongState, missing: d.missing });
    return { turned: counts(turned), ignoring: counts(ignoring), mirrored: counts(mirrored) };
  });

test('diff counts floating, unanchored and unloaded cells', ['bot.diff', 'BuildDiff.floating', 'BuildDiff.unanchored', 'BuildDiff.unloaded'],
  { setup: reset }, async t => {
    const counts = ({ cells, floating, unanchored, unloaded, missing }) => ({ cells, floating, unanchored, unloaded, missing });
    // Two blocks hung three above the ground: nothing holds them, and nothing they join reaches the world.
    const hung = await bot.diff({ schematic: [[0, 0, 0, 'stone'], [1, 0, 0, 'stone']], origin: at(2, 3, 2) });
    // Far from any loaded chunk.
    const far = await bot.diff({ schematic: [[0, 0, 0, 'stone']], origin: at(5000, 0, 5000) });
    const noOrigin = await code(bot.diff({ schematic: [[0, 0, 0, 'stone']] }));
    const extra = await code(bot.diff({ schematic: [[0, 0, 0, 'stone']], origin: at(2, 0, 2), turn: 90 }));
    return { hung: counts(hung), far: counts(far), noOrigin, extra };
  });

test('build places what is missing, flying', ['bot.build', 'BuildResult.stopped', 'BuildResult.placed', 'BuildResult.remaining',
  'BuildResult.waiting', 'BuildResult.examples'], { setup: [...reset, ...halfBuilt] }, async t => {
    // The dirt is in the way of the air the plan wants, and only clear: 'all' removes what isn't replaceable.
    const first = await bot.build({ schematic: porch, origin: at(2, 0, 2) });
    const second = await bot.build({ schematic: porch, origin: at(2, 0, 2) }, { clear: 'all' });
    for (const [x, y, z, name] of porch) t.oracle(`execute if block ~${2 + x} ~${y} ~${2 + z} minecraft:${name}`);
    const summary = ({ stopped, placed, remaining, waiting, examples }) => ({ stopped, placed, remaining, waiting,
      examples: Object.fromEntries(Object.entries(examples).map(([kind, rows]) => [kind, rows.map(row => [rel(row.at), row.has ?? null, row.wants])])) });
    const badClear = await code(bot.build({ schematic: porch, origin: at(2, 0, 2) }, { replace: 'all' }));
    return { first: summary(first), second: summary(second), badClear };
  });

test('build reaches only cells in view', ['bot.build', 'BuildResult.stopped', 'BuildResult.placed', 'BuildResult.waiting', 'BuildResult.examples'],
  // A pool of glass three deep, and beside it two layers with air between, so the lower one's top faces only the gap.
  { setup: [...reset, 'fill ~2 ~-3 ~2 ~4 ~-1 ~4 minecraft:glass', 'fill ~-4 ~-3 ~2 ~-2 ~-1 ~4 minecraft:glass', 'fill ~-4 ~-2 ~2 ~-2 ~-2 ~4 minecraft:air'] },
  async t => {
    const layer = (x, y, name) => [0, 1, 2].flatMap(dx => [0, 1, 2].map(dz => [origin.x + x + dx, origin.y + y, origin.z + 2 + dz, name]));
    const summary = ({ stopped, placed, waiting, examples }) => ({ stopped, placed, waiting, kinds: Object.keys(examples).sort() });
    // The middle layer is shut in by glass on every side.
    const covered = await bot.build(layer(2, -2, 'red_stained_glass'), { clear: 'all' });
    for (const [x, y, z] of layer(2, -2)) t.oracle(`execute if block ${x} ${y} ${z} minecraft:glass`);
    // The lower layer under the gap faces open air, but none a body can see into.
    const hidden = await bot.build(layer(-4, -3, 'red_stained_glass'), { clear: 'all' });
    for (const [x, y, z] of layer(-4, -3)) t.oracle(`execute if block ${x} ${y} ${z} minecraft:glass`);
    // The top layer is in view.
    const top = await bot.build(layer(2, -1, 'red_stained_glass'), { clear: 'all' });
    for (const [x, y, z] of layer(2, -1)) t.oracle(`execute if block ${x} ${y} ${z} minecraft:red_stained_glass`);
    return { covered: summary(covered), hidden: summary(hidden), top: summary(top) };
  });

test('build clears water in view', ['bot.build', 'BuildResult.stopped', 'BuildResult.placed'],
  { setup: [...reset, 'setblock ~2 ~-1 ~2 minecraft:water'] }, async t => {
    const { stopped, placed } = await bot.build([[origin.x + 2, origin.y - 1, origin.z + 2, 'air']], { clear: 'all' });
    t.oracle('execute if block ~2 ~-1 ~2 minecraft:air');
    return { stopped, placed };
  });

test('build leaves a door whose halves don\'t line up', ['bot.build', 'BuildResult.stopped', 'BuildResult.placed', 'BuildResult.waiting'],
  { setup: reset }, async t => {
    // The upper half beside the lower one, not above it: neither goes in.
    const door = [[0, 0, 0, 'oak_door[half=lower]'], [1, 0, 0, 'oak_door[half=upper]']];
    const { stopped, placed, remaining, waiting } = await bot.build({ schematic: door, origin: at(2, 0, 2) });
    for (const [dx, dy] of [[2, 0], [2, 1], [3, 0], [3, 1]]) t.oracle(`execute if block ~${dx} ~${dy} ~2 minecraft:air`);
    return { stopped, placed, remaining, waiting };
  });

test('build turns and mirrors a plan', ['bot.build', 'BuildTarget.rotation', 'BuildTarget.mirror'], { setup: reset }, async t => {
  const step = [[0, 0, 0, 'oak_stairs[facing=east]'], [1, 0, 0, 'stone']];
  const turned = await bot.build(reading('BuildTarget', { schematic: step, origin: at(2, 0, 2), rotation: 90 }));
  const mirrored = await bot.build(reading('BuildTarget', { schematic: step, origin: at(-3, 0, 2), mirror: 'x' }));
  t.oracle('execute if block ~2 ~ ~2 minecraft:oak_stairs[facing=south]');
  t.oracle('execute if block ~2 ~ ~3 minecraft:stone');
  t.oracle('execute if block ~-2 ~ ~2 minecraft:oak_stairs[facing=west]');
  t.oracle('execute if block ~-3 ~ ~2 minecraft:stone');
  return { turned: turned.stopped, mirrored: mirrored.stopped };
});

test('camera draws a plan alone', ['bot.camera'], { setup: reset }, async t => {
  const { camera } = await bot.camera({ plan: { schematic: porch, origin: at(2, 0, 2), rotation: 180 }, width: 240, height: 160 });
  const { file } = await bot.camera({ plan: porch, from: new Vec3(6, 4, 6), at: new Vec3(1, 0, 1) });
  const round = v => point(v).map(n => Math.round(n * 100) / 100);
  return { size: [camera.width, camera.height], direction: round(camera.direction), ortho: camera.ortho ?? null, jpeg: file.endsWith('.jpg') };
});
