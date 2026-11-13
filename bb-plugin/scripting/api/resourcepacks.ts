export interface ResourcePacksAPI {
  /** The game's assets as your player's game has them now: vanilla's, mods', and any enabled pack's on top. */
  assets: {
    /** the ids of the assets matching a pattern like minecraft:textures/block/*_ore.png: * within a folder name, ** across folders */
    list(pattern: string): Promise<string[]>;
    /** save the matching assets into a folder in your working folder, each at <folder>/<namespace>/<path>; returns the paths written */
    save(pattern: string, folder: string): Promise<string[]>;
  };
  /** Your player's own resource packs: they change how their game looks and sounds, in every world, and nobody else's. Any mode. */
  resourcePack: {
    /** install a resource pack folder in your working folder (its own pack.mcmeta and assets/) as your player's resource pack named after it (or name), replacing that pack if it is there, turn it on on top of theirs and reload the game's resources */
    apply(folder: string, name?: string): Promise<{ name: string; enabled: boolean }>;
    /** every resource pack in your player's game; ours: installed through bot.resourcePack */
    list(): Promise<{ name: string; enabled: boolean; ours: boolean }[]>;
    enable(name: string): Promise<{ name: string; enabled: boolean }>;
    disable(name: string): Promise<{ name: string; enabled: boolean }>;
  };
}
