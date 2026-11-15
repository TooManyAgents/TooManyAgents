import type { Vec3 } from 'vec3';
import type { Gathered, ItemMatch, Entity } from './index.js';

export interface BlocksAPI {
  /** tool, approach, dig, collect. Digs in to a buried block, clears leaves hiding one, and for one overhead (the top of a tall tree) pillars up on your dirt, cobble, planks or logs and comes back down @core */
  collectBlock: { collect(target: Block | Entity | (Block | Entity)[]): Promise<Gathered> };
  /** equips the fastest tool that still drops it; if none does, keeps the hand as it is, or throws NoHarvestTool with requireHarvest */
  tool: { equipForBlock(block: Block, options?: { requireHarvest?: boolean }): Promise<void> };
  /** diggable and within reach from where you stand now; doesn't check tools */
  canDigBlock(block: Block): boolean;
  /** mines a face you can see; first swaps a held item that doesn't help (a sword on stone) for the best tool @core */
  dig(block: Block, forceLook?: boolean | 'ignore', digFace?: Vec3): Promise<void>;
  /** fill the cell, default the held block (creative takes any block by name, and a state like 'oak_stairs[facing=north]' places exactly that); walks into place @core */
  placeAt(position: Vec3, block?: ItemMatch): Promise<Block>;
  /** put a block down beside you without choosing the cell: a crafting table, furnace, chest, torch. Takes the nearest free cell, or digs one out of a wall when you are boxed in, as down a shaft. Use it instead of placeAt(position.offset(1, 0, 0)), which fails whenever that cell is taken @core */
  placeNearby(block: ItemMatch): Promise<Block>;
  /** places the held block against a face @core */
  placeBlock(referenceBlock: Block, faceVector: Vec3): Promise<void>;
  /** places the held boat, raft, minecart (against a rail), item frame, painting, spawn egg, armor stand or end crystal */
  placeEntity(referenceBlock: Block, faceVector: Vec3): Promise<Entity>;
  /** use it like a right-click; doesn't walk @core */
  activateBlock(block: Block, direction?: Vec3, cursorPos?: Vec3): Promise<void>;
  /** queued; needs the sign editor, which placing the sign or activating it opens for 60 s and one update; ≤4 lines of 45 chars */
  updateSign(block: Block, text: string, back?: boolean): void;
  /** ms estimate, Infinity if unbreakable; native mining decides */
  digTime(block: Block): number;
  /** cancels the active dig, which rejects with DiggingAborted */
  stopDigging(): void;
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
  diggable: boolean;
  biome: { name: string };
  /** simplified NBT of a chest, sign and the like; undefined when blockAt's extraInfos is false */
  blockEntity?: unknown;
  /** @core */
  getProperties(): Record<string, string | number | boolean>;
  stateId: number;
  hardness: number;
  /** 0-15 */
  light: number;
  /** 0-15 */
  skyLight: number;
  transparent: boolean;
  /** undefined for blocks that can't be waterlogged */
  isWaterlogged: boolean | undefined;
  /** which tools mine it faster, e.g. 'mineable/pickaxe' */
  material: string;
  /** 'empty': nothing to collide with */
  boundingBox: 'block' | 'empty';
  /** collision boxes [x0, y0, z0, x1, y1, z1], block-local */
  shapes: number[][];
  drops: unknown[];
  /** truthy if mining with that item type (null: bare hand) gets drops */
  canHarvest(heldItemType: number | null): boolean | 0 | null | undefined;
}

export interface PlaceOptions {
  offhand?: boolean;
  /** 'ignore' keeps the current look; otherwise you turn to the target */
  forceLook?: boolean | 'ignore';
  /** aim at a side face's upper or lower half: 'top' makes a top slab or upside-down stairs */
  half?: 'top' | 'bottom';
  /** block-local hit point, each axis 0..1; overrides half */
  delta?: Vec3;
  swingArm?: 'left' | 'right';
  showHand?: boolean;
}

/** position is null while a search tests a block type @core */
export type SearchBlock = Omit<Block, 'position'> & { position: Vec3 | null };
