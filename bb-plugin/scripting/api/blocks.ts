import type { Vec3 } from 'vec3';
import type { Gathered, ItemMatch, Entity } from './index.js';

export interface BlocksAPI {
  /** tool, approach, dig, collect @core */
  collectBlock: { collect(target: Block | Entity | (Block | Entity)[]): Promise<Gathered> };
  /** fastest tool that still drops it */
  tool: { equipForBlock(block: Block, options?: { requireHarvest?: boolean }): Promise<void> };
  /** Whether the body can reach and mine this block. */
  canDigBlock(block: Block): boolean;
  /** mines a face the body can see @core */
  dig(block: Block, forceLook?: boolean | 'ignore', digFace?: Vec3): Promise<void>;
  /** fill the cell, default the held block (creative takes any block by name, and a state like 'oak_stairs[facing=north]' places exactly that); walks into place @core */
  placeAt(position: Vec3, block?: ItemMatch): Promise<Block>;
  /** places the held block against a face @core */
  placeBlock(referenceBlock: Block, faceVector: Vec3): Promise<void>;
  /** boats, minecarts, item frames, paintings, spawn eggs, armor stands */
  placeEntity(referenceBlock: Block, faceVector: Vec3): Promise<Entity>;
  /** use it like a right-click; doesn't walk @core */
  activateBlock(block: Block, direction?: Vec3, cursorPos?: Vec3): Promise<void>;
  /** open the sign editor first; ≤4 lines of 45 chars */
  updateSign(block: Block, text: string, back?: boolean): void;
  /** ms estimate; native mining decides */
  digTime(block: Block): number;
  /** Request cancellation of the active dig. */
  stopDigging(): void;
  /** Block being mined, or null while idle. */
  targetDigBlock: Block | null;
  /** Use the held item against a face and return the target cell. */
  _genericPlace(reference: Block, face: Vec3, options?: PlaceOptions): Promise<Vec3>;
  /** Place a block using the supplied hit and swing options. */
  _placeBlockWithOptions(reference: Block, face: Vec3, options?: PlaceOptions): Promise<void>;
  /** Place an entity using the supplied hit and swing options. */
  _placeEntityWithOptions(reference: Block, face: Vec3, options?: PlaceOptions): Promise<Entity>;
}

export interface Block {
  /** e.g. 'oak_log' @core */
  name: string;
  displayName: string;
  type: number;
  /** @core */
  position: Vec3;
  /** Whether the block can be mined. */
  diggable: boolean;
  /** Biome observed at this block. */
  biome: { name: string };
  /** Simplified block entity data when loaded. */
  blockEntity?: unknown;
  /** @core */
  getProperties(): Record<string, string | number | boolean>;
  /** Numeric ID of this exact block state. */
  stateId: number;
  /** Mining hardness from the block registry. */
  hardness: number;
  /** Block light at this position. */
  light: number;
  /** Sky light at this position. */
  skyLight: number;
  /** Whether the registry marks the block transparent. */
  transparent: boolean;
  /** Waterlogged state, or undefined when this property is absent. */
  isWaterlogged: boolean | undefined;
  /** Material used to determine mining speed. */
  material: string;
  /** Whether the block has a solid collision box. */
  boundingBox: 'block' | 'empty';
  /** Collision boxes in block-local coordinates. */
  shapes: number[][];
  /** Possible drops listed in the registry. */
  drops: unknown[];
  /** Whether the held tool can obtain drops. */
  canHarvest(heldItemType: number | null): boolean | 0 | null | undefined;
}

export interface PlaceOptions {
  /** Use the off hand for placement. */
  offhand?: boolean;
  /** Control how the body turns before placing. */
  forceLook?: boolean | 'ignore';
  /** Aim at the upper or lower half of the face. */
  half?: 'top' | 'bottom';
  /** block-local hit point, each axis 0..1 */
  delta?: Vec3;
  /** Swing the specified arm. */
  swingArm?: 'left' | 'right';
  /** Whether to show the hand swing. */
  showHand?: boolean;
}

/** position is null while a search tests a block type @core */
export type SearchBlock = Omit<Block, 'position'> & { position: Vec3 | null };
