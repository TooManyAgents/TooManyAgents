/** What installing, enabling or disabling a pack did. Files are paths within the pack. */
export type PackResult = {
  name: string;
  /** false when anything is in errors: then nothing changed */
  applied: boolean;
  /** in effect now */
  live: string[];
  /** take effect when your player next opens the world: worldgen, dimensions, enchantments and the like */
  reopen: string[];
  /** take effect when the game restarts: KubeJS startup scripts */
  restart: string[];
  errors: { file: string; message: string }[];
  /** installed anyway; read them, they usually mean the file does nothing */
  warnings: { file: string; message: string }[];
};

export interface PacksAPI {
  /** The world's packs, which change the game itself. Gamemaster mode only. */
  pack: {
    /** install a folder in your working folder as the world's pack named after it (or name), replacing that pack if it is there, and reload */
    apply(folder: string, name?: string): Promise<PackResult>;
    /** every pack in the world; ours: installed through bot.pack; scripts: it has kubejs/; launchErrors: what last stopped the game starting (its scripts, taken out) or the world opening (the pack, turned off or put back) */
    list(): Promise<{ name: string; enabled: boolean; ours: boolean; scripts: boolean; launchErrors?: { file: string; message: string }[] }[]>;
    /** copy an installed pack's files into a folder in your working folder (default: its name); returns the paths written */
    pull(name: string, folder?: string): Promise<string[]>;
    enable(name: string): Promise<PackResult>;
    disable(name: string): Promise<PackResult>;
  };
}
