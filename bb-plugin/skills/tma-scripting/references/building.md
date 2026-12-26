# Building and mining

`placeAt` covers most building; use these for control over the face, half or hand.

- `placeBlock(reference, face)` places the held block against `reference`'s face, a unit vector such as `new Vec3(0, 1, 0)` for the top. `approach(reference, face)` first brings that face into reach.
- `_placeBlockWithOptions(reference, face, options)` takes `PlaceOptions` and resolves once the target cell changed; `_placeEntityWithOptions` does the same for entities, and `_genericPlace` uses the held item without checking the result. In survival, `half` is how to place top slabs and upside-down stairs by hand.
- A boat from `placeEntity` goes where your look meets the face, on water's surface too, and needs room clear of every mob and player, you included.

<!-- api -->
```ts
interface Bot {
  // Blocks
  tool: { equipForBlock(block: Block, options?: { requireHarvest?: boolean }): Promise<void> };   // equips the fastest tool that still drops it; if none does, keeps the hand as it is, or throws NoHarvestTool with requireHarvest
  canDigBlock(block: Block): boolean;   // diggable and within reach from where you stand now; doesn't check tools
  placeEntity(referenceBlock: Block, faceVector: Vec3): Promise<Entity>;   // places the held boat, raft, minecart (against a rail), item frame, painting, spawn egg, armor stand or end crystal
  updateSign(block: Block, text: string, back?: boolean): void;   // queued; needs the sign editor, which placing the sign or activating it opens for 60 s and one update; ≤4 lines of 45 chars
  digTime(block: Block): number;   // ms estimate, Infinity if unbreakable; native mining decides
  stopDigging(): void;   // cancels the active dig, which rejects with DiggingAborted; a dig stopped a tick after it starts (await bot.waitForTicks(1)) hits the block without breaking it, which plays a note block
  targetDigBlock: Block | null;
}

interface Block {
  displayName: string;
  type: number;
  diggable: boolean;
  biome: { name: string };
  blockEntity?: unknown;   // simplified NBT of a chest, sign and the like; undefined when blockAt's extraInfos is false
  entity?: unknown;   // the same block entity as prismarine-nbt typed NBT, { type: 'compound', value }
  stateId: number;
  hardness: number;
  light: number;   // 0-15
  skyLight: number;   // 0-15
  transparent: boolean;
  isWaterlogged: boolean | undefined;   // undefined for blocks that can't be waterlogged
  material: string;   // which tools mine it faster, e.g. 'mineable/pickaxe'
  boundingBox: 'block' | 'empty';   // 'empty': nothing to collide with
  shapes: number[][];   // collision boxes [x0, y0, z0, x1, y1, z1], block-local
  drops: unknown[];
  canHarvest(heldItemType: number | null): boolean | 0 | null | undefined;   // truthy if mining with that item type (null: bare hand) gets drops
}

interface PlaceOptions {
  offhand?: boolean;
  forceLook?: boolean | 'ignore';   // 'ignore' keeps the current look; otherwise you turn to the target
  half?: 'top' | 'bottom';   // aim at a side face's upper or lower half: 'top' makes a top slab or upside-down stairs
  delta?: Vec3;   // block-local hit point, each axis 0..1; overrides half
  swingArm?: 'left' | 'right';
  showHand?: boolean;
}

type SchematicSource = string | [number, number, number, string][] | { from: Vec3; to: Vec3 };   // A file in your working folder, your own blocks, or a box of the world.

type BuildTarget = {   // Where a plan goes. Blocks are [x, y, z, 'oak_stairs[facing=east]'] relative to any corner you like.
  schematic: Schematic | SchematicSource;
  origin: Vec3;   // the build's min corner (lowest x, y and z) after turning
  rotation?: 0 | 90 | 180 | 270;   // clockwise seen from above, default 0
  mirror?: 'x' | 'z';   // flip along this axis before turning
  ignoreAir?: boolean;   // air in the plan means "don't care" instead of "must be empty"
};

type Schematic = {
  size: Vec3;
  blocks: number;   // non-air blocks
  materials: Record<string, number>;   // items to place all of it, by name
  unknown: string[];   // block names this game doesn't know (other versions or mods); those cells are skipped
  unseen: number;   // cells a capture skipped because they are in ground you haven't seen
};

type BuildDiff = {
  size: Vec3; origin: Vec3;
  cells: number; done: number;   // cells the plan cares about, and how many already match
  missing: number;   // a block is wanted where there is air, water or grass
  wrongState: number;   // the right block, facing or set up differently
  conflicts: number;   // another block is in the way (or any block where air is wanted)
  floating: number;   // bottom-layer blocks with nothing solid under them
  unanchored: number;   // missing blocks no chain of faces joins to the world: placing this plan alone can never reach them
  unloaded: number;   // cells in chunks that aren't loaded
  unseen: number;   // cells in ground you haven't seen: they may be done or not
  conflicting: Record<string, number>;   // what the conflicts are, most common first
  materials: Record<string, { need: number; have: number }>;   // for the blocks not yet done, and all those unseen
  examples: Record<'missing' | 'wrongState' | 'conflicts', { at: Vec3; has?: string; wants: string }[]>;
};

type BuildResult = {
  stopped: 'done' | 'time' | 'needMaterials' | 'blocked' | 'protected' | 'covered' | 'unpaired' | 'unreachable' | 'occupied' | 'unsupported' | 'unanchored';   // done; time (it ran out of action time: build again to carry on); or what is waiting on you
  placed: number; remaining: number;   // cells set this run, cleared ones included, and cells left
  waiting: Record<string, number>;   // cells left, by why they wait: materials, blocked (another block there), protected (a ward), covered (shut in by blocks on every side, so you can't see it), unpaired (a bed's, door's or tall plant's two halves don't line up in the plan, so neither goes in), unreachable (nowhere to stand with it in reach and in view), occupied (an entity), unsupported (nothing to place against yet), unanchored (nothing in the world or the rest of this plan can ever hold them: they wait on another build, or the plan must change)
  examples: Record<string, { at: Vec3; has?: string; wants: string; why?: string; by?: string }[]>;   // a few cells per reason; has: the block there, if you have seen that ground; why: what keeps an unreachable, covered, unpaired, unsupported or unanchored cell waiting, once for cells that share it; by: who is in an occupied cell
  need?: Record<string, { need: number; have: number }>;   // items to fetch for the cells waiting on materials
  note?: string;   // said when a build done on foot leaves you no walk out, or a tower it climbed still standing
};
```
<!-- /api -->
