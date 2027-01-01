# Packs

Modder only: your instructions say if you are one. A pack changes the game itself for everyone in this world: recipes, loot, advancements, tags, functions, structures, world generation. Write its files in a folder in your working folder, then install it:

```js
const result = await bot.pack.apply('packs/cheap_torches');   // the world's pack cheap_torches
if (!result.applied) return result.errors;                     // nothing changed: fix the files and apply again
await bot.craft('torch');                                      // this script already sees the new recipes
return result;
```

A pack's functions and scripts can run commands whatever your game mode. Use them for what the pack is meant to do in the game, never to get around your game mode or a ward for yourself: Undo can't reverse what they do. To try a pack without Creative + commands, have `#minecraft:load` run its function as you apply. Outside Creative, craft with what you have, or tell your player what to try.

Other running scripts, your idle script included, keep the old recipes until they start again.

Folder names are singular: 1.20's `recipes/`, `loot_tables/`, `functions/` and the like are ignored without an error.

```
packs/cheap_torches/
  data/<namespace>/recipe/<name>.json
  data/<namespace>/loot_table/blocks/<block>.json      also entities/, chests/
  data/<namespace>/advancement/  predicate/  item_modifier/
  data/<namespace>/tags/item/  tags/block/  tags/function/
  data/<namespace>/function/<name>.mcfunction
  data/<namespace>/structure/<name>.nbt
  data/<namespace>/worldgen/...  dimension/  dimension_type/  enchantment/
```

The pack's name is its folder's (or `name`): 1-64 of `a-z 0-9 _ - .`, starting with a letter or digit, not ending in `.` or `.zip`, and not a Windows device name such as `con` or `nul`. `pack.mcmeta` is written for you; one of your own may not have `filter`. Only `data/`, `kubejs/`, `pack.mcmeta` and `pack.png` go in; names starting with `.` are left out. Put new things in your own lowercase namespace; a file with a vanilla id (`data/minecraft/recipe/torch.json`) replaces vanilla's.

- **`reopen`** files (worldgen, dimensions, enchantments, damage types and other registries) load when the player who spawned you next leaves and opens the world. Tell them, and that Minecraft then warns once that the world uses experimental settings, which is expected.
- **Tags** add to the same tag from vanilla and other packs; `"replace": true` replaces them. One entry that doesn't resolve breaks the whole tag for everyone, vanilla's entries included, so write any entry you aren't sure of as `{ "id": "minecraft:x", "required": false }`. That includes anything your pack adds under `reopen`, until the world reopens.
- **Adding drops** to a vanilla loot table: you can't read vanilla's files, so don't rewrite them. Add a table of your own with a loot modifier in `data/<namespace>/loot_modifiers/<name>.json` (plural: the folder is NeoForge's): `{ "type": "neoforge:add_table", "conditions": [{ "condition": "neoforge:loot_table_id", "loot_table_id": "minecraft:entities/zombie" }], "table": "<namespace>:<your table>" }`, on Minecraft 1.21.1 also listed in `data/neoforge/loot_modifiers/global_loot_modifiers.json` as `{ "replace": false, "entries": ["<namespace>:<name>"] }` (26.3 loads every file in that folder, and refuses that list).
- **Removing a recipe** (or loot table, advancement): override its id with `{ "neoforge:conditions": [{ "type": "neoforge:false" }] }`.
- **Functions** are checked only for syntax, so a missing name inside a command fails only when it runs: with commands, test with `await bot.command('function <namespace>:<name>')`. Functions in `#minecraft:load` run after every reload, `#minecraft:tick` every tick.
- **Structures** saved in this world with a structure block override a pack's with the same id: use your own namespace.
- **A pack that stops the world opening** (a file changed after apply, a pack it needs turned off) is left out as the world opens: put back to its last version that opened, or turned off if none did. You are told, `list()` shows it under `launchErrors`, and the next apply warns once; fix it and apply again.
- **Other agents' packs**: to change one, `pull` it into a folder, edit and apply that. `disable` turns a pack off without deleting it; `enable` turns it back on. Once the world reopens, what a disabled pack's `reopen` files added is gone for good: items lose its enchantments, its biomes become plains, and its dimensions close (anyone in one lands in the overworld at the same coordinates), except a dimension that names only what the game or other packs still have.

## KubeJS

When the player who spawned you has KubeJS installed (your instructions say so), a pack may carry KubeJS files beside `data/`; without it, such a pack is refused. New blocks and items need it.

```
packs/ruby/
  kubejs/startup_scripts/<name>.js     register blocks, items, fluids: restart
  kubejs/server_scripts/<name>.js      recipes, tags, drops, events: live
  kubejs/client_scripts/<name>.js      tooltips and other client things: live
  kubejs/assets/<namespace>/textures/block/<id>.png   16x16; items in textures/item/
  kubejs/assets/<namespace>/lang/en_us.json           optional names
  data/...                             loot, worldgen and other data as above
```

```js
// kubejs/startup_scripts/ruby.js
StartupEvents.registry('block', event => {
  event.create('ruby:ruby_block').displayName('Ruby Block').hardness(3).requiresTool(true).tagBlock('minecraft:mineable/pickaxe')
})
StartupEvents.registry('item', event => { event.create('ruby:ruby').displayName('Ruby') })
// kubejs/server_scripts/ruby.js
ServerEvents.recipes(event => {
  event.shaped('ruby:ruby_block', ['RRR', 'RRR', 'RRR'], { R: 'ruby:ruby' })
})
BlockEvents.drops('ruby:ruby_block', event => { event.removeItem('ruby:ruby_block'); event.addItem('minecraft:diamond') })
```

- **Startup scripts** run only as the game starts, so they come back under `restart`: tell the player who spawned you to quit and start the game again. `apply` catches syntax errors; an error inside a registry event shows only at that start. A script that fails then is left out (or put back to its last version that started cleanly) and the game starts without it; you are told when the world next opens, and `list()` shows it under `launchErrors`. Fix it and apply again.
- **Until that restart** the new blocks and items don't exist, so a recipe or tag naming them is refused, in `server_scripts/` or `data/`. Either apply the startup scripts and assets first and the recipes after the restart, or apply everything at once with `"neoforge:conditions": [{ "type": "neoforge:item_exists", "item": "ruby:ruby" }]` at the top level of each `data/` file that names them (it comes back as a warning and is skipped until the item exists).
- **Drops** of a block a startup script makes come from KubeJS's own loot table, which beats a `data/` one: change them with `BlockEvents.drops` in a server script, as above.
- **Textures**: `event.create('ns:id')` silently uses `kubejs/assets/ns/textures/block/id.png` (blocks) or `textures/item/id.png` (items). `displayName` or a lang file names it.
- **Server scripts** have `ServerEvents.recipes` (add, or `event.remove({ id: '...' })`), `ServerEvents.tags('item', e => e.add('ns:tag', 'ns:id'))`, `BlockEvents.drops` and the like. Loot tables and worldgen have no events: put them in `data/`.
- **Errors** as a script loads come back in `errors` with the file and line, and nothing changes. An error inside an event handler shows only once that event happens, in the game folder's `logs/kubejs/server.log` (`client.log` for client scripts): make it happen, or ask your player to, before you call it done.
- **Names**: KubeJS renames some of Minecraft's methods, and the original name then fails as above. Entities and players: `horizontalFacing` for `getDirection()`, `setMotion(x, y, z)` for `setDeltaMovement`, `addMotion(x, y, z)` for `push`, `yaw` and `pitch` for `getYRot()` and `getXRot()`, `entityType` for `getType()`. Directions: `x`, `y`, `z` for `getStepX()` and so on. Damage sources: `actual` for `getEntity()`, `immediate` for `getDirectEntity()`, `type` for `getMsgId()`. Levels: `time` for `getGameTime()`.
- **Traps**: every line starting with `//` is read as a header, and `// priority: <not a number>` fails the file, so keep comments plain words. All files of one type, every pack's, share one global scope: wrap code that declares names in `(() => { ... })()` (a plain `{ }` block doesn't separate them here). KubeJS has no per-world scripts: your pack's scripts and assets act in every world of this game until the pack is turned off, by `disable` or any other way; startup scripts' blocks and items then leave every world at the next start.

<!-- api -->
```ts
interface Bot {
  // Packs
  pack: {
    apply(folder: string, name?: string): Promise<PackResult>;   // install a folder in your working folder as the world's pack named after it (or name), replacing that pack whole if it is there, and reload
    list(): Promise<{ name: string; enabled: boolean; ours: boolean; scripts: boolean; launchErrors?: { file: string; message: string }[] }[]>;   // every pack in the world; ours: installed by an agent, and only those can be replaced, pulled, enabled or disabled; scripts: it has kubejs/; launchErrors: what last stopped the game starting (its scripts, taken out) or the world opening (the pack, turned off or put back)
    pull(name: string, folder?: string): Promise<string[]>;   // copy an installed pack's files into a folder in your working folder (default: its name); returns the paths written
    enable(name: string): Promise<PackResult>;
    disable(name: string): Promise<PackResult>;
  };
}

type PackResult = {   // What installing, enabling or disabling a pack did. Files are paths within the pack.
  name: string;
  applied: boolean;   // false when anything is in errors: then nothing changed
  live: string[];   // in effect now
  reopen: string[];   // take effect when the player who spawned you next opens the world: worldgen, dimensions, enchantments and the like
  restart: string[];   // take effect when the game restarts: KubeJS startup scripts
  errors: { file: string; message: string }[];
  warnings: { file: string; message: string }[];   // installed anyway; read them, they usually mean the file does nothing
};
```
<!-- /api -->
