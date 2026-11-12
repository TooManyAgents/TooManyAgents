# Building and mining

These add to the core interfaces in SKILL.md. `placeAt` covers most building; use these for control over the face, half or hand.

- `placeBlock(reference, face)` places the held block against `reference`'s face; face vectors are unit vectors such as `new Vec3(0, 1, 0)` for the top. `approach(reference, face)` walks to where that face is in reach and in view, keeping the body out of the target cell.
- `_placeBlockWithOptions(reference, face, options)` places with `offhand`, `half` (`'top'` or `'bottom'`, for slabs and stairs), `delta` (block-local hit point) or `forceLook`; it resolves once the target cell changed. `_placeEntityWithOptions` does the same for entities, and `_genericPlace` uses the held item without checking the result.
- `placeEntity` places boats, rafts, minecarts (against a rail), item frames, paintings, spawn eggs, armor stands and end crystals, returning the new Entity. A boat goes where the body's look meets the face, on water's surface too, and needs room clear of every body, yours included.
- `updateSign(block, text, back?)` needs the sign editor open (place the sign, or activate it); at most 4 lines of 45 characters.
- `dig(block, forceLook)` mines a visible face. `digTime(block)` estimates from tools and effects; the game decides. `stopDigging()` cancels, and the dig rejects.

<!-- api -->
```ts
interface Bot {
  // Blocks
  tool: { equipForBlock(block: Block, options?: { requireHarvest?: boolean }): Promise<void> };   // fastest tool that still drops it
  canDigBlock(block: Block): boolean;   // Whether the body can reach and mine this block.
  placeEntity(referenceBlock: Block, faceVector: Vec3): Promise<Entity>;   // boats, minecarts, item frames, paintings, spawn eggs, armor stands
  updateSign(block: Block, text: string, back?: boolean): void;   // open the sign editor first; ≤4 lines of 45 chars
  digTime(block: Block): number;   // ms estimate; native mining decides
  stopDigging(): void;   // Request cancellation of the active dig.
  targetDigBlock: Block | null;   // Block being mined, or null while idle.
}

interface Block {
  displayName: string;
  type: number;
  diggable: boolean;   // Whether the block can be mined.
  biome: { name: string };   // Biome observed at this block.
  blockEntity?: unknown;   // Simplified block entity data when loaded.
  stateId: number;   // Numeric ID of this exact block state.
  hardness: number;   // Mining hardness from the block registry.
  light: number;   // Block light at this position.
  skyLight: number;   // Sky light at this position.
  transparent: boolean;   // Whether the registry marks the block transparent.
  isWaterlogged: boolean | undefined;   // Waterlogged state, or undefined when this property is absent.
  material: string;   // Material used to determine mining speed.
  boundingBox: 'block' | 'empty';   // Whether the block has a solid collision box.
  shapes: number[][];   // Collision boxes in block-local coordinates.
  drops: unknown[];   // Possible drops listed in the registry.
  canHarvest(heldItemType: number | null): boolean | 0 | null | undefined;   // Whether the held tool can obtain drops.
}

interface PlaceOptions {
  offhand?: boolean;   // Use the off hand for placement.
  forceLook?: boolean | 'ignore';   // Control how the body turns before placing.
  half?: 'top' | 'bottom';   // Aim at the upper or lower half of the face.
  delta?: Vec3;   // block-local hit point, each axis 0..1
  swingArm?: 'left' | 'right';   // Swing the specified arm.
  showHand?: boolean;   // Whether to show the hand swing.
}

type SchematicSource = string | [number, number, number, string][] | { from: Vec3; to: Vec3 };   // A file in your working folder, your own blocks, or a box of the world.

type BuildTarget = {   // Where a plan goes. Blocks are [x, y, z, 'oak_stairs[facing=east]'] relative to any corner you like.
  schematic: Schematic | SchematicSource;   // a .schem, .litematic or .nbt file in your working folder, a loaded Schematic, or your own blocks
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
};

type BuildDiff = {
  size: Vec3; origin: Vec3;
  cells: number; done: number;   // cells the plan cares about, and how many already match
  missing: number;   // a block is wanted where there is air, water or grass
  wrongState: number;   // the right block, facing or set up differently
  conflicts: number;   // another block is in the way (or any block where air is wanted)
  floating: number;   // bottom-layer blocks with nothing under them
  unanchored: number;   // missing blocks no chain of faces joins to the world: placing this plan alone can never reach them
  unloaded: number;   // cells in chunks that aren't loaded
  conflicting: Record<string, number>;   // what the conflicts are, most common first
  materials: Record<string, { need: number; have: number }>;   // for the blocks not yet done
  examples: Record<'missing' | 'wrongState' | 'conflicts', { at: Vec3; has?: string; wants: string }[]>;
};

type BuildResult = {
  stopped: 'done' | 'time' | 'needMaterials' | 'blocked' | 'protected' | 'unreachable' | 'occupied' | 'unsupported' | 'unanchored';   // done; time (it ran out of action time: build again to carry on); or what is waiting on you
  placed: number; remaining: number;   // cells set this run, cleared ones included, and cells left
  waiting: Record<string, number>;   // cells left, by why they wait: materials, blocked (another block there), protected, unreachable, occupied (an entity), unsupported (nothing to place against yet), unanchored (nothing in the world or the rest of this plan can ever hold them: they wait on another build, or the plan must change)
  examples: Record<string, { at: Vec3; has?: string; wants: string; why?: string; by?: string }[]>;   // a few cells per reason; why: what stopped the body reaching an unreachable cell; by: who is in an occupied cell
  need?: Record<string, { need: number; have: number }>;
};
```
<!-- /api -->
