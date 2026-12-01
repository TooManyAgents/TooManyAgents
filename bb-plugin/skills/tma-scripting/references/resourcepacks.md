# Resource packs and assets

Any mode. A resource pack changes how the game of the player who spawned you looks and sounds (textures, models, sounds, language) in every world they play, until it is disabled, and never anyone else's game. It doesn't change the world: for that, Gamemaster has [packs.md](packs.md).

Start from what the game has now, edit, and install your own folder:

```js
await bot.assets.list('minecraft:textures/block/*_ore.png');            // ['minecraft:textures/block/coal_ore.png', ...]
await bot.assets.save('minecraft:textures/block/*_ore.png', 'work/ores'); // work/ores/minecraft/textures/block/coal_ore.png ...
// edit the images with your own tools, then lay out the pack:
//   packs/ore_borders/pack.mcmeta                                  the one your instructions give, with "description": "Ore borders"
//   packs/ore_borders/assets/minecraft/textures/block/coal_ore.png
await bot.resourcePack.apply('packs/ore_borders');                     // the game reloads with it on
```

- **Layout**: `pack.mcmeta` (with the resource pack format your instructions give for this game; a datapack's doesn't work) and `assets/<namespace>/...`: `textures/block/`, `textures/item/`, `models/`, `blockstates/`, `lang/en_us.json`, `sounds/<name>.ogg`, `sounds.json`. A file with the game's id replaces it: `assets/minecraft/textures/block/stone.png` is `minecraft:textures/block/stone.png`. Block and item textures are 16x16; an animated one has a `.png.mcmeta` beside it.
- **Sounds** are remapped by sound event in `assets/minecraft/sounds.json`: `{"entity.pig.ambient": {"replace": true, "sounds": ["mob/cat/meow1", "mob/cat/meow2"]}}`. A sound is its path under `sounds/` without `.ogg`, and may be the game's own; without `"replace": true` yours are added to the game's. Events are named like `entity.pig.ambient`, `.hurt`, `.death`, `.step`. `sounds.json` and `lang/` files are layered, each pack adding to those below, so `assets.save` gives only the top layer (with NeoForge, a few entries); find sound files with `assets.list('minecraft:sounds/mob/pig/*')`.
- **Patterns** name the first folder (`minecraft:textures/...`, `*:sounds/**`); a file at a namespace's top, like `minecraft:sounds.json`, goes by its exact id. `assets.save` has no size or count limit, and `minecraft:sounds/**` is about 700 MB: narrow it.
- **Checking**: your camera draws the world from the game's built-in assets, so it never shows resource packs. `assets.save` returns what the game has now, your files included once your pack is on: compare. A texture or model the game can't read shows as missing (purple and black) without an error, so ask the player who spawned you to look.
- **When it fails**: a folder without a valid `pack.mcmeta` isn't installed. If the game can't reload its resources with yours on (a core shader that doesn't compile, textures too large), your pack is turned off, that player's own packs come back, and the call throws. Packs a server or world sends sit above yours.
- `apply` replaces a pack whole: keep your folder.

<!-- api -->
```ts
interface Bot {
  // Resource packs and assets
  assets: {   // the game's assets as they are now in the game of the player who spawned you: vanilla's, mods' and enabled packs' on top
    list(pattern: string): Promise<string[]>;   // the ids of the assets matching a pattern like minecraft:textures/block/*_ore.png: * within a folder name, ** across folders
    save(pattern: string, folder: string): Promise<string[]>;   // save the matching assets into a folder in your working folder, each at <folder>/<namespace>/<path>; returns the paths written
  };
  resourcePack: {
    apply(folder: string, name?: string): Promise<{ name: string; enabled: boolean }>;   // install a folder in your working folder (pack.mcmeta and assets/) as a resource pack in that player's game, named after it (or name), replacing that pack whole if it is there, turn it on above their own packs and reload the game's resources
    list(): Promise<{ name: string; enabled: boolean; ours: boolean }[]>;   // every resource pack in that player's game; ours: installed by an agent, and only those can be replaced, enabled or disabled
    enable(name: string): Promise<{ name: string; enabled: boolean }>;
    disable(name: string): Promise<{ name: string; enabled: boolean }>;
  };
}
```
<!-- /api -->
