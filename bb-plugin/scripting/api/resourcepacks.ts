export interface ResourcePacksAPI {
  /** the game's assets as they are now in the game of the player who spawned you: vanilla's, mods' and enabled packs' on top */
  assets: {
    /** the ids of the assets matching a pattern like minecraft:textures/block/*_ore.png: * within a folder name, ** across folders */
    list(pattern: string): Promise<string[]>;
    /** save the matching assets into a folder in your working folder, each at <folder>/<namespace>/<path>; returns the paths written */
    save(pattern: string, folder: string): Promise<string[]>;
  };
  resourcePack: {
    /** install a folder in your working folder (pack.mcmeta and assets/) as a resource pack in that player's game, named after it (or name), replacing that pack whole if it is there, turn it on above their own packs and reload the game's resources */
    apply(folder: string, name?: string): Promise<{ name: string; enabled: boolean }>;
    /** every resource pack in that player's game; ours: installed by an agent, and only those can be replaced, enabled or disabled */
    list(): Promise<{ name: string; enabled: boolean; ours: boolean }[]>;
    enable(name: string): Promise<{ name: string; enabled: boolean }>;
    disable(name: string): Promise<{ name: string; enabled: boolean }>;
  };
}
