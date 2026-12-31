// Files, datapacks, resource packs and assets. Every case leaves its packs turned off. The agent stands at the origin
// with a supply chest two blocks north.
area({
  origin: [1200, -60, 1000],
  mode: 'creative_commands',
  setup: ['fill ~-6 ~ ~-6 ~6 ~4 ~6 minecraft:air'],
});

const failure = async promise => { try { await promise; return null; } catch (error) { return error.code ?? error.name; } };
const DIR = 'conformance/packs';
// A datapack with a function, a recipe, a registry file that waits for the world to reopen, and a file in a folder
// the game doesn't read.
async function writePack(name) {
  const json = value => JSON.stringify(value);
  // An ingredient is an object on 1.21.1 and an item id since 1.21.2.
  const ingredient = item => bot.version === '1.21.1' ? { item } : item;
  await fs.writeFile(`${DIR}/${name}/data/conformance/function/ping.mcfunction`, 'return 1\n');
  await fs.writeFile(`${DIR}/${name}/data/conformance/recipe/gravel.json`, json({ type: 'minecraft:crafting_shapeless',
    ingredients: [ingredient('minecraft:dirt'), ingredient('minecraft:sand')], result: { id: 'minecraft:gravel', count: 3 } }));
  await fs.writeFile(`${DIR}/${name}/data/conformance/damage_type/zap.json`, json({ message_id: 'zap', scaling: 'never', exhaustion: 0 }));
  await fs.writeFile(`${DIR}/${name}/data/conformance/recipes/old.json`, json({ type: 'minecraft:crafting_shapeless',
    ingredients: [ingredient('minecraft:dirt')], result: { id: 'minecraft:stone', count: 1 } }));
}
const outcome = result => ({ name: result.name, applied: result.applied, live: [...result.live].sort(), reopen: result.reopen,
  restart: result.restart, errors: result.errors.map(e => e.file), warnings: result.warnings.map(w => w.file) });

test('fs writes and reads text and bytes', ['fs', 'Files.writeFile', 'Files.readFile(path)', 'Files.readFile(path, encoding)'], async () => {
  await fs.writeFile('conformance/files/deep/note.txt', 'héllo\nworld');
  await fs.writeFile('conformance/files/bytes.bin', new Uint8Array([0, 1, 254, 255]));
  const text = await fs.readFile('conformance/files/deep/note.txt', 'utf8');
  const bytes = await fs.readFile('conformance/files/bytes.bin');
  const utf8 = await fs.readFile('conformance/files/deep/note.txt');
  return { text, bytes: [...bytes], utf8: utf8.length, isBytes: bytes instanceof Uint8Array,
    missing: await failure(fs.readFile('conformance/files/none.txt', 'utf8')), outside: await failure(fs.readFile('../outside.txt')) };
});

test('pack.apply installs a datapack the game uses at once', ['bot.pack', 'bot.pack.apply', 'PackResult.name', 'PackResult.applied',
  'PackResult.live', 'PackResult.reopen', 'PackResult.restart', 'PackResult.errors', 'PackResult.warnings'],
  { setup: ['setblock ~ ~ ~-2 minecraft:air', 'setblock ~ ~ ~-2 minecraft:chest', 'item replace block ~ ~ ~-2 container.0 with minecraft:dirt',
    'item replace block ~ ~ ~-2 container.1 with minecraft:sand'] }, async t => {
    await writePack('conformance');
    const result = await bot.pack.apply(`${DIR}/conformance`);
    // This script already has the new recipe.
    const recipes = bot.recipesAll('gravel', null, false).filter(r => r.ingredients?.some(i => i.name === 'sand')).length;
    await bot.creative.clearInventory();
    await bot.take(bot.blockAt(at(0, 0, -2)), () => true);
    await bot.craft('gravel');
    await bot.equip('gravel');
    await bot.pack.disable('conformance');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:gravel', 3);
    t.oracle('function conformance:ping', false);
    return { result: outcome(result), recipes };
  });

test('pack.apply refuses a broken pack and changes nothing', ['bot.pack.apply', 'PackResult.applied', 'PackResult.errors'], async t => {
  await fs.writeFile(`${DIR}/broken/data/conformance_broken/function/ok.mcfunction`, 'return 1\n');
  await fs.writeFile(`${DIR}/broken/data/conformance_broken/recipe/bad.json`, '{ "type": "minecraft:crafting_shapeless", ');
  const result = await bot.pack.apply(`${DIR}/broken`, 'conformance-broken');
  t.oracle('function conformance_broken:ok', false);
  return { result: outcome(result), missing: await failure(bot.pack.apply(`${DIR}/no_such_folder`)),
    badName: await failure(bot.pack.apply(`${DIR}/broken`, 'Not A Name!')), notOurs: await failure(bot.pack.disable('vanilla')),
    listed: (await bot.pack.list()).some(pack => pack.name === 'conformance-broken') };
});

test('pack.list, pull, disable and enable', ['bot.pack.list', 'bot.pack.pull', 'bot.pack.disable', 'bot.pack.enable'], async t => {
  await writePack('conformance');
  await bot.pack.apply(`${DIR}/conformance`);
  const listed = (await bot.pack.list()).filter(pack => pack.name === 'conformance' || pack.name === 'vanilla')
    .map(({ name, enabled, ours, scripts }) => ({ name, enabled, ours, scripts })).sort((a, b) => a.name.localeCompare(b.name));
  // pull never writes into a folder that has files, and scripts can't delete, so each run pulls into a new one.
  const into = `conformance/pulled/${Date.now()}`;
  const pulled = (await bot.pack.pull('conformance', into)).map(path => path.slice(into.length + 1)).sort();
  const recipe = JSON.parse(await fs.readFile(`${into}/data/conformance/recipe/gravel.json`, 'utf8')).result;
  const twice = await failure(bot.pack.pull('conformance', into));
  const off = outcome(await bot.pack.disable('conformance'));
  const offListed = (await bot.pack.list()).find(pack => pack.name === 'conformance').enabled;
  const gone = bot.recipesAll('gravel', null, false).filter(r => r.ingredients?.some(i => i.name === 'sand')).length;
  const on = outcome(await bot.pack.enable('conformance'));
  const back = bot.recipesAll('gravel', null, false).filter(r => r.ingredients?.some(i => i.name === 'sand')).length;
  await bot.pack.disable('conformance');
  t.oracle('function conformance:ping', false);
  return { listed, pulled, recipe, twice, off, offListed, gone, on, back, noPack: await failure(bot.pack.pull('no_such_pack')) };
});

// Resource packs describe their format, which each version numbers differently.
const RESOURCE_PACK_META = { '1.21.1': { pack: { pack_format: 34, description: 'Conformance' } },
  '26.3': { pack: { min_format: [97, 1], max_format: [97, 1], description: 'Conformance' } },
  '26.4': { pack: { min_format: [104, 0], max_format: [104, 0], description: 'Conformance' } } };
const same = (a, b) => a.length === b.length && a.every((value, i) => value === b[i]);
const asset = async (id, folder) => { await bot.assets.save(id, folder); return fs.readFile(`${folder}/${id.replace(':', '/')}`); };

test('assets.list and assets.save read the game\'s assets', ['bot.assets', 'bot.assets.list', 'bot.assets.save'], async () => {
  const ores = await bot.assets.list('minecraft:textures/block/*_ore.png');
  const deep = await bot.assets.list('minecraft:textures/**/diamond_*.png');
  const saved = await bot.assets.save('minecraft:textures/block/*iron_ore.png', 'conformance/assets/ores');
  const png = await fs.readFile('conformance/assets/ores/minecraft/textures/block/iron_ore.png');
  return { ores: ['minecraft:textures/block/diamond_ore.png', 'minecraft:textures/block/nether_quartz_ore.png'].every(id => ores.includes(id)),
    allOres: ores.every(id => /^minecraft:textures\/block\/[a-z_]+_ore\.png$/.test(id)),
    deep: ['minecraft:textures/block/diamond_block.png', 'minecraft:textures/item/diamond_sword.png'].every(id => deep.includes(id)),
    saved: saved.sort(), png: [...png.slice(1, 4)].map(c => String.fromCharCode(c)).join(''), none: await bot.assets.list('minecraft:textures/block/no_such_*.png') };
});

test('resourcePack.apply, list, disable and enable change the game\'s assets', ['bot.resourcePack', 'bot.resourcePack.apply',
  'bot.resourcePack.list', 'bot.resourcePack.disable', 'bot.resourcePack.enable', 'bot.version'], async () => {
  const meta = RESOURCE_PACK_META[bot.version];
  if (!meta) throw new Error(`No resource pack format for ${bot.version}: add it to RESOURCE_PACK_META`);
  // A pack that draws dirt with the stone texture.
  const stone = await asset('minecraft:textures/block/stone.png', 'conformance/assets/stone');
  await fs.writeFile('conformance/rp/conformance/pack.mcmeta', JSON.stringify(meta));
  await fs.writeFile('conformance/rp/conformance/assets/minecraft/textures/block/dirt.png', stone);
  await fs.writeFile('conformance/rp/no_meta/assets/minecraft/textures/block/dirt.png', stone);
  const dirt = () => asset('minecraft:textures/block/dirt.png', 'conformance/assets/dirt');
  const applied = await bot.resourcePack.apply('conformance/rp/conformance');
  const onApply = same(await dirt(), stone);
  const listed = (await bot.resourcePack.list()).filter(pack => pack.name === 'conformance' || pack.name === 'vanilla')
    .sort((a, b) => a.name.localeCompare(b.name));
  const disabled = await bot.resourcePack.disable('conformance');
  const onDisable = same(await dirt(), stone);
  const enabled = await bot.resourcePack.enable('conformance');
  const onEnable = same(await dirt(), stone);
  const off = await bot.resourcePack.disable('conformance');
  const afterAll = same(await dirt(), stone);
  return { applied, onApply, listed, disabled, onDisable, enabled, onEnable, off, afterAll,
    noMeta: await failure(bot.resourcePack.apply('conformance/rp/no_meta')), notOurs: await failure(bot.resourcePack.disable('vanilla')),
    unknown: await failure(bot.resourcePack.enable('no_such_pack')) };
});
