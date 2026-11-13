# Resource packs and assets

Any mode. A resource pack changes how your player's own game looks and sounds: textures, models, sounds, language. It acts in every world they play, until it is disabled, and never in anyone else's game. It does nothing to the world: for that, Gamemaster has [packs.md](packs.md).

Start from what the game has now, edit, and install your own folder:

```js
await bot.assets.list('minecraft:textures/block/*_ore.png');            // ['minecraft:textures/block/coal_ore.png', ...]
await bot.assets.save('minecraft:textures/block/*_ore.png', 'work/ores'); // work/ores/minecraft/textures/block/coal_ore.png ...
// edit the images with your own tools, then lay out the pack:
//   packs/ore_borders/pack.mcmeta                                  {"pack": {"pack_format": 34, "description": "Ore borders"}}
//   packs/ore_borders/assets/minecraft/textures/block/coal_ore.png
const result = await bot.resourcePack.apply('packs/ore_borders');      // on, on top of your player's own packs; the game reloads
```

- **Layout**: `pack.mcmeta` (1.21.1's resource `pack_format` is 34; the datapack number doesn't work here) and `assets/<namespace>/...`: `textures/block/`, `textures/item/`, `models/`, `blockstates/`, `lang/en_us.json`, `sounds/<name>.ogg`, `sounds.json`. A file with the same id as the game's replaces it: `assets/minecraft/textures/block/stone.png` is `minecraft:textures/block/stone.png`. The game's block and item textures are 16x16; an animated one has a `.png.mcmeta` beside it.
- **Sounds** are remapped in `assets/minecraft/sounds.json`, by sound event: `{"entity.pig.ambient": {"replace": true, "sounds": ["mob/cat/meow1", "mob/cat/meow2"]}}`. A sound is its path under `sounds/` without `.ogg`, and may be the game's own. Without `"replace": true` yours are added to the game's. Events are named like `entity.pig.ambient`, `.hurt`, `.death`, `.step`. `sounds.json` and `lang/` files are layered, each pack's adding to those below, so the one `assets.save` gives is only the top layer (with NeoForge, a few entries); list the sound files with `assets.list('minecraft:sounds/mob/pig/*')`.
- **Patterns** name the first folder (`minecraft:textures/...`, `*:sounds/**`); a file at a namespace's top, like `minecraft:sounds.json`, goes by its exact id. `assets.save` writes any size and count, but `minecraft:sounds/**` is about 700 MB: narrow it.
- **Checking**: your camera draws the world from the game's built-in assets, so it never shows resource packs. `bot.assets.save` gives back what the game has now, your files included once your pack is on: compare. A texture or model the game can't read shows as missing (purple and black) without an error, so ask your player to look.
- **When it fails**: a folder the game doesn't take as a pack (no or broken `pack.mcmeta`) isn't installed. If the game can't reload its resources with yours on (a core shader that doesn't compile, textures too large), your pack is turned off, your player's own packs come back, and the call throws. Resource packs a server or world sends sit above yours.
- Only packs installed through `bot.resourcePack` are replaced, enabled or disabled; `list()` shows your player's others too. A pack you replace goes whole: keep your folder.

<!-- api -->
```ts
interface Bot {
  // Resource packs and assets
  assets: {   // The game's assets as your player's game has them now: vanilla's, mods', and any enabled pack's on top.
    list(pattern: string): Promise<string[]>;   // the ids of the assets matching a pattern like minecraft:textures/block/*_ore.png: * within a folder name, ** across folders
    save(pattern: string, folder: string): Promise<string[]>;   // save the matching assets into a folder in your working folder, each at <folder>/<namespace>/<path>; returns the paths written
  };
  resourcePack: {   // Your player's own resource packs: they change how their game looks and sounds, in every world, and nobody else's. Any mode.
    apply(folder: string, name?: string): Promise<{ name: string; enabled: boolean }>;   // install a resource pack folder in your working folder (its own pack.mcmeta and assets/) as your player's resource pack named after it (or name), replacing that pack if it is there, turn it on on top of theirs and reload the game's resources
    list(): Promise<{ name: string; enabled: boolean; ours: boolean }[]>;   // every resource pack in your player's game; ours: installed through bot.resourcePack
    enable(name: string): Promise<{ name: string; enabled: boolean }>;
    disable(name: string): Promise<{ name: string; enabled: boolean }>;
  };
}
```
<!-- /api -->
