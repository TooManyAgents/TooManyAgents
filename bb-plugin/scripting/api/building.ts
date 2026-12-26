import type { Vec3 } from 'vec3';

/** A file in your working folder, your own blocks, or a box of the world. */
export type SchematicSource = string | [number, number, number, string][] | { from: Vec3; to: Vec3 };

/** Where a plan goes. Blocks are [x, y, z, 'oak_stairs[facing=east]'] relative to any corner you like. */
export type BuildTarget = {
  schematic: Schematic | SchematicSource;
  /** the build's min corner (lowest x, y and z) after turning */
  origin: Vec3;
  /** clockwise seen from above, default 0 */
  rotation?: 0 | 90 | 180 | 270;
  /** flip along this axis before turning */
  mirror?: 'x' | 'z';
  /** air in the plan means "don't care" instead of "must be empty" */
  ignoreAir?: boolean;
};

export type Schematic = {
  size: Vec3;
  /** non-air blocks */
  blocks: number;
  /** items to place all of it, by name */
  materials: Record<string, number>;
  /** block names this game doesn't know (other versions or mods); those cells are skipped */
  unknown: string[];
  /** cells a capture skipped because they are in ground you haven't seen */
  unseen: number;
};

export type BuildDiff = {
  size: Vec3; origin: Vec3;
  /** cells the plan cares about, and how many already match */
  cells: number; done: number;
  /** a block is wanted where there is air, water or grass */
  missing: number;
  /** the right block, facing or set up differently */
  wrongState: number;
  /** another block is in the way (or any block where air is wanted) */
  conflicts: number;
  /** bottom-layer blocks with nothing solid under them */
  floating: number;
  /** missing blocks no chain of faces joins to the world: placing this plan alone can never reach them */
  unanchored: number;
  /** cells in chunks that aren't loaded */
  unloaded: number;
  /** cells in ground you haven't seen: they may be done or not */
  unseen: number;
  /** what the conflicts are, most common first */
  conflicting: Record<string, number>;
  /** for the blocks not yet done, and all those unseen */
  materials: Record<string, { need: number; have: number }>;
  examples: Record<'missing' | 'wrongState' | 'conflicts', { at: Vec3; has?: string; wants: string }[]>;
};

export type BuildResult = {
  /** done; time (it ran out of action time: build again to carry on); or what is waiting on you */
  stopped: 'done' | 'time' | 'needMaterials' | 'blocked' | 'protected' | 'covered' | 'unpaired' | 'unreachable' | 'occupied' | 'unsupported' | 'unanchored';
  /** cells set this run, cleared ones included, and cells left */
  placed: number; remaining: number;
  /** cells left, by why they wait: materials, blocked (another block there), protected (a ward), covered (shut in by blocks on every side, so you can't see it), unpaired (a bed's, door's or tall plant's two halves don't line up in the plan, so neither goes in), unreachable (nowhere to stand with it in reach and in view), occupied (an entity), unsupported (nothing to place against yet), unanchored (nothing in the world or the rest of this plan can ever hold them: they wait on another build, or the plan must change) */
  waiting: Record<string, number>;
  /** a few cells per reason; has: the block there, if you have seen that ground; why: what keeps an unreachable, covered, unpaired, unsupported or unanchored cell waiting, once for cells that share it; by: who is in an occupied cell */
  examples: Record<string, { at: Vec3; has?: string; wants: string; why?: string; by?: string }[]>;
  /** items to fetch for the cells waiting on materials */
  need?: Record<string, { need: number; have: number }>;
  /** said when a build done on foot leaves you no walk out, or a tower it climbed still standing */
  note?: string;
};

export interface BuildingAPI {
  /** @core */
  schematic: {
    /** load a .schem, .litematic or .nbt file (up to 2 MB, 1M cells), check your own blocks (with suggestions for bad names), or capture the world in a box, corner to corner */
    (source: SchematicSource): Promise<Schematic>;
    /** write a plan as a vanilla structure .nbt (what structure blocks and /place template read) */
    save(path: string, plan: Schematic | SchematicSource): Promise<void>;
  };
  /** compare a plan with the world where target puts it; changes nothing @core */
  diff(target: BuildTarget | [number, number, number, string][]): Promise<BuildDiff>;
  /** place what's missing (a bare [x, y, z, 'block'] list builds where it says), from the ground up, each block once what it rests on is there, until done, about 55 s pass or something needs you; run again to continue. Survival walks, uses the inventory and towers up on a spare block it digs back (dirt is best); creative flies; creative + commands writes it all at once. clear: what may be replaced, default 'replaceable' (grass, flowers); 'all' (creative only) replaces anything @core */
  build(target: BuildTarget | [number, number, number, string][], options?: { clear?: 'none' | 'replaceable' | 'all' }): Promise<BuildResult>;
}
