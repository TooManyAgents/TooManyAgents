import type { Vec3 } from 'vec3';
import type { Bot, SearchBlock, Block, Entity, ChatMessage } from './index.js';

export interface BodyAPI {
  /** List loaded stations within 32 blocks of the body. */
  stations(): ({ id: string; agentId: string; pos: Vec3; dimension: string })[];
  /** List loaded project blocks within 32 blocks of the body. */
  projectBlocks(): ProjectBlock[];
  /** Set the project on a nearby block and wait for its observed state. */
  configureProjectBlock(pos: Vec3, settings: { projectId?: string }): Promise<ProjectBlock>;
  /** your NPC body */
  entity: Entity;
  /** In-game player name. */
  username: string;
  /** observed entities by id */
  entities: Record<number, Entity>;
  /** Whether the body is currently using its held item. */
  usingHeldItem: boolean;
  /** Mount, null when unmounted, or undefined for an unobserved mount. */
  vehicle: Entity | null | undefined;
  /** Latest observed experience totals. */
  experience: Experience;
  /** Dimension and game rules observed by the body. */
  game: Game;
  /** Daylight clock and world age in ticks. */
  time: Time;
  /** Whether rain is active in this world. */
  isRaining: boolean;
  /** null until observed */
  spawnPoint: Vec3 | null;
  /** Game data for this Minecraft version and world. */
  registry: Registry;
  /** Read a loaded block at this position. */
  blockAt(position: Vec3, extraInfos?: boolean): Block | null;
  /** positions, nearest first */
  findBlocks(options: {
    matching: string | number | (string | number)[] | ((block: SearchBlock) => boolean);   // block names or ids
    /** Request block entities, or filter with their data available. */
    useExtraInfo?: boolean | ((block: Block) => boolean);
    maxDistance?: number;            // default 16, at most 64
    count?: number;                  // default 1
    point?: Vec3;                    // default: your position
  }): Vec3[];
  /** Trace the entity’s line of sight to the nearest matching block. */
  blockAtCursor(maxDistance?: number, matcher?: (block: Block) => boolean, entity?: Entity): Block | null;
  /** Test whether this block is visible from the body’s eyes. */
  canSeeBlock(block: Block): boolean;
  /** Wait for nearby observed columns to finish loading. */
  waitForChunksToLoad(): Promise<void>;
  /** Wait for this many subsequent physics ticks. */
  waitForTicks(ticks: number): Promise<void>;
  /** text cross-section, radius default 8 */
  slice(plane: 'x' | 'y' | 'z' | { x: number } | { y: number } | { z: number }, options?: { radius?: number; around?: Vec3 }): string;
  /** rejects with BugReportsOff, BugReportLimit or BugReportFailed */
  reportBug(report: {
    attempted: string;          // what you did: the call and its arguments
    result: string;             // what happened, including error.code and details
    reason: string;             // why it's the API's fault: the type, doc line or Mineflayer behaviour you relied on
    workaround: string | null;  // what you did instead, or null if you're blocked
    repro?: string;             // the smallest script that shows it
  }): Promise<{ id: string }>;
  /** Observed body preferences. */
  settings: { mainHand: 'left' | 'right' };
  /** Queue a change to the body’s preferred hand. */
  setSettings(options: { mainHand: 'left' | 'right' }): void;
  /** Remaining ticks of firework boost while gliding. */
  fireworkRocketDuration: number;
  /** Rain strength from zero to one, or null if unavailable. */
  rainState: number | null;
  /** Thunder strength from zero to one, or null if unavailable. */
  thunderState: number | null;
  /** Minecraft version used by this body. */
  version: string;
  /** world-specific component holder IDs */
  nativeRegistries: Record<string, string[]>;
  /** Return the nearest matching block. */
  findBlock(options: Parameters<Bot['findBlocks']>[0]): Block | null;
  /** Player list indexed by username. */
  players: Record<string, { username: string; uuid: string; displayName: ChatMessage; entity: Entity | null }>;
}

export interface Experience {
  /** Current experience level. */
  level?: number;
  /** Total experience points earned. */
  points?: number;
  /** Fraction of progress to the next level. */
  progress?: number;
}

export interface Game {
  /** Dimension name. */
  dimension: string;
  /** Current survival or creative mode. */
  gameMode: 'survival' | 'creative';
  /** Difficulty when reported by the world. */
  difficulty?: string;
  /** Whether the world is hardcore, when reported. */
  hardcore?: boolean;
  /** Lowest buildable Y coordinate. */
  minY: number;
  /** Height in blocks. */
  height: number;
}

export interface Time {
  /** Daylight clock modulo 24,000 ticks. */
  timeOfDay: number;
  /** Whether the daylight clock indicates daytime. */
  isDay: boolean;
  /** Day number on the daylight clock. */
  day: number;
  /** Moon phase from zero to seven. */
  moonPhase: number;
  /** Whether daylight time advances. */
  doDaylightCycle: boolean;
  /** World age as a number of ticks. */
  age: number;
  /** Exact world age in ticks. */
  bigAge: bigint;
  /** Exact daylight clock in ticks. */
  bigTime: bigint;
}

export interface Registry {
  /** Block definitions indexed by registry name. */
  blocksByName: Record<string, { id: number; name: string; displayName: string; boundingBox: string }>;
  /** Item definitions indexed by registry name. */
  itemsByName: Record<string, { id: number; name: string; displayName: string; stackSize: number }>;
  /** Items indexed or listed in this view. */
  items: Record<number, { id: number; name: string; displayName: string; stackSize: number }>;
  /** Attribute definitions indexed by name. */
  attributesByName: Record<string, unknown>;
  /** World biome definitions indexed by resource name. */
  biomesByName: Record<string, { id: number; name: string }>;
  /** Status effect definitions indexed by numeric ID. */
  effects: Record<number, { id: number; name: string }>;
  /** Status effect definitions indexed by name. */
  effectsByName: Record<string, { id: number; name: string }>;
  /** Enchantment definitions indexed by name. */
  enchantmentsByName: Record<string, { id: number; name: string; maxLevel: number }>;
  /** Entity definitions indexed by registry name. */
  entitiesByName: Record<string, { id: number; name: string; type: string }>;
  /** Food definitions indexed by item name. */
  foodsByName: Record<string, unknown>;
  /** Loot entries indexed by block name. */
  blockLoot: Record<string, unknown>;
  /** Loot entries indexed by entity name. */
  entityLoot: Record<string, unknown>;
  /** Particle definitions indexed by numeric ID. */
  particles: Record<number, { id: number; name: string }>;
}

export interface ProjectBlock {
  /** Block coordinates in its dimension. */
  pos: Vec3;
  /** Dimension name. */
  dimension: string;
  /** Assigned project, or an empty string for an unconfigured block. */
  projectId: string;
  /** Configured display color. */
  color: string;
}
