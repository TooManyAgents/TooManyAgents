# Building and mining

These add to the core interfaces in SKILL.md. `placeAt` covers most building; use these for control over the face, half or hand.

- `placeBlock(reference, face)` places the held block against `reference`'s face; face vectors are unit vectors such as `new Vec3(0, 1, 0)` for the top. `approach(reference, face)` walks to where that face is in reach and in view, keeping the body out of the target cell.
- `_placeBlockWithOptions(reference, face, options)` places with `offhand`, `half` (`'top'` or `'bottom'`, for slabs and stairs), `delta` (block-local hit point) or `forceLook`; it resolves once the target cell changed. `_placeEntityWithOptions` does the same for entities, and `_genericPlace` uses the held item without checking the result.
- `placeEntity` places boats, rafts, spawn eggs, armor stands and end crystals, returning the new Entity.
- `updateSign(block, text, back?)` needs the sign editor open (place the sign, or activate it); at most 4 lines of 45 characters.
- `dig(block, forceLook)` mines a visible face. `digTime(block)` estimates from tools and effects; the game decides. `stopDigging()` cancels, and the dig rejects.

<!-- api -->
```ts
interface Bot {
  // Blocks
  tool: { equipForBlock(block: Block, options?: { requireHarvest?: boolean }): Promise<void> };   // fastest tool that still drops it
  canDigBlock(block: Block): boolean;   // Whether the body can reach and mine this block.
  placeEntity(referenceBlock: Block, faceVector: Vec3): Promise<Entity>;   // boats, spawn eggs, armor stands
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
```
<!-- /api -->
