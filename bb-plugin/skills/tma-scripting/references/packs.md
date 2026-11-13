# Packs

Gamemaster only. A pack changes the game itself for everyone in this world: recipes, loot, advancements, tags, functions, structures, world generation. Write its files in a folder in your working folder, then install it:

```js
const result = await bot.pack.apply('packs/cheap_torches');   // the world's pack cheap_torches, replaced if it is there
if (!result.applied) return result.errors;                     // nothing changed: fix the files and apply again
await bot.craft('torch');                                      // this script already sees the new recipes
return result;
```

Other scripts already running, your own idle script included, keep the recipes they started with until they start again.

A pack folder for 1.21.1. Folder names are singular; 1.20's `recipes/`, `loot_tables/`, `functions/` and the like are ignored without an error:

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

A pack's name is its folder's (or `name`): 1-64 of `a-z 0-9 _ - .`, not ending in `.` or `.zip`, and not a name Windows keeps such as `con` or `nul`. `pack.mcmeta` is written for you; one of your own may not have `filter`, which would hide other packs' files. Use your own lowercase namespace for new things; a file with a vanilla id (`data/minecraft/recipe/torch.json`) replaces vanilla's. Names starting with `.`, and files outside `data/` such as a README, are left out.

- **Results**: `errors` mean nothing was installed; each names its file. `live` files are in effect now. `reopen` files (worldgen, dimensions, enchantments, damage types and other registries) load when your player next leaves and opens the world: tell them, and that Minecraft then warns once that the world uses experimental settings, which is expected. `restart` files need the game restarted. Read `warnings` too: a warned file usually does nothing.
- **Tags** add to the same tag from vanilla and other packs; `"replace": true` replaces them. An entry that doesn't resolve breaks the whole tag, vanilla's entries included, for everyone: write any entry you aren't sure of as `{ "id": "minecraft:x", "required": false }`. That includes a tag entry naming something your pack adds under `reopen`, until the world is reopened.
- **Adding drops** while keeping a vanilla loot table as it is: you can't read vanilla's files, so don't rewrite them. Add a table of your own with a loot modifier, `data/<namespace>/loot_modifiers/<name>.json`: `{ "type": "neoforge:add_table", "conditions": [{ "condition": "neoforge:loot_table_id", "loot_table_id": "minecraft:entities/zombie" }], "table": "<namespace>:<your table>" }`, listed in `data/neoforge/loot_modifiers/global_loot_modifiers.json` as `{ "replace": false, "entries": ["<namespace>:<name>"] }`.
- **Removing a recipe** (or loot table, advancement): override its id with `{ "neoforge:conditions": [{ "type": "neoforge:false" }] }`.
- **Functions** are only checked for syntax. A missing name inside a command fails when it runs; check with `await bot.command('function <namespace>:<name>')`. Functions in `#minecraft:load` run after every reload, `#minecraft:tick` every tick.
- **Structures** saved in this world with a structure block take the place of a pack's with the same id; give yours your own namespace.
- **A pack that stops the world opening** (a file changed after apply, another pack it needs turned off) is left out as the world opens: put back to its last version that opened, or turned off if it never opened. You are told, `list()` shows it under `launchErrors`, and the next apply warns once; fix it and apply again.
- **The world's packs, not yours**: `list()` shows them all. `apply` replaces a pack whole, so to change another agent's, `pull` it into a folder, edit and apply that. `disable` turns a pack off without deleting it; `enable` turns it back on. What a disabled pack's `reopen` files added is gone for good once the world reopens: items lose its enchantments, its biomes become plains, and its dimensions close (anyone in one lands in the overworld at the same coordinates), except a dimension that names only what the game or other packs still have.

## KubeJS

When your player has KubeJS (2101, for 1.21.1) installed, a pack may carry KubeJS files next to `data/`; without it a pack with them is refused. New blocks and items need it.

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

- **Startup scripts** run only as the game starts, so they come back under `restart`: tell your player to quit and start the game again. `apply` catches syntax errors; an error inside a registry event shows only at the next start. One that fails at the start is left out and the game starts without it; you are told when the world next opens, and `list()` shows it under `launchErrors`. Fix it and apply again. If an earlier version of it had started cleanly, that version is put back.
- **Until that restart** the new blocks and items don't exist, so a recipe or tag naming them is refused, in `server_scripts/` or `data/`. Apply the startup scripts and assets first and the recipes after the restart, or apply all at once with each `data/` file naming them wrapped in `"neoforge:conditions": [{ "type": "neoforge:item_exists", "item": "ruby:ruby" }]` (it comes back as a warning, skipped until it holds).
- **Drops** of a block a startup script makes come from KubeJS's own loot table, which beats a `data/` one: change them with `BlockEvents.drops` in a server script, as above.
- **Textures**: `event.create('ns:id')` uses `kubejs/assets/ns/textures/block/id.png` (blocks) or `textures/item/id.png` (items) without saying so. `displayName` names it; a lang file works too.
- **Server scripts** have `ServerEvents.recipes` (add, `event.remove({ id: '...' })`), `ServerEvents.tags('item', e => e.add('ns:tag', 'ns:id'))`, `BlockEvents.drops` and the like. There are no loot table or worldgen events: those go in `data/`.
- **Errors**: KubeJS's own come back as `errors` with the file and line, and nothing changes.
- **Traps**: every line starting with `//` is read as a header, and `// priority: <not a number>` fails the file, so keep comments plain words. All files of one type share one global scope: wrap code that declares names in `(() => { ... })()` so they don't collide with other packs' (a plain `{ }` block doesn't separate them here). KubeJS has no per-world scripts: your pack's scripts and assets act in every world of this game until it is disabled. `disable` takes them out, as does turning the pack off any other way; startup scripts' blocks and items then leave every world at the next start.

<!-- api -->
```ts
interface Bot {
  // Packs
  pack: {   // The world's packs, which change the game itself. Gamemaster mode only.
    apply(folder: string, name?: string): Promise<PackResult>;   // install a folder in your working folder as the world's pack named after it (or name), replacing that pack if it is there, and reload
    list(): Promise<{ name: string; enabled: boolean; ours: boolean; scripts: boolean; launchErrors?: { file: string; message: string }[] }[]>;   // every pack in the world; ours: installed through bot.pack; scripts: it has kubejs/; launchErrors: what last stopped the game starting (its scripts, taken out) or the world opening (the pack, turned off or put back)
    pull(name: string, folder?: string): Promise<string[]>;   // copy an installed pack's files into a folder in your working folder (default: its name); returns the paths written
    enable(name: string): Promise<PackResult>;
    disable(name: string): Promise<PackResult>;
  };
}

type PackResult = {   // What installing, enabling or disabling a pack did. Files are paths within the pack.
  name: string;
  applied: boolean;   // false when anything is in errors: then nothing changed
  live: string[];   // in effect now
  reopen: string[];   // take effect when your player next opens the world: worldgen, dimensions, enchantments and the like
  restart: string[];   // take effect when the game restarts: KubeJS startup scripts
  errors: { file: string; message: string }[];
  warnings: { file: string; message: string }[];   // installed anyway; read them, they usually mean the file does nothing
};
```
<!-- /api -->
