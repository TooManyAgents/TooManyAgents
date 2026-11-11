import type { Vec3 } from 'vec3';
import type { Bot, SearchBlock, Block, Entity, ChatMessage, BuildTarget, Schematic, SchematicSource } from './index.js';

export interface BodyAPI {
  /** List loaded stations within 32 blocks of the body. */
  stations(): ({ id: string; agentId: string; pos: Vec3; dimension: string })[];
  /** List loaded project blocks within 32 blocks of the body. */
  projectBlocks(): ProjectBlock[];
  /** Set the project on a nearby block and wait for its observed state. */
  configureProjectBlock(pos: Vec3, settings: { projectId?: string }): Promise<ProjectBlock>;
  /** your NPC body @core */
  entity: Entity;
  /** In-game player name. */
  username: string;
  /** your player's username: the one you work for; others in players are not your user @core */
  owner: string;
  /** entities a player client would track, within the working distance (48 blocks by default); the nearest 128, by id @core */
  entities: Record<number, Entity>;
  /** Whether the body is currently using its held item. */
  usingHeldItem: boolean;
  /** Mount, null when unmounted, or undefined for an unobserved mount. */
  vehicle: Entity | null | undefined;
  /** Latest observed experience totals. */
  experience: Experience;
  /** Your body's health, up to its maximum; it falls only in Adventure and Survival @core */
  health: number;
  /** Hunger from 0 to 20; it falls only in Adventure and Survival @core */
  food: number;
  /** Food saturation, used up before hunger falls. */
  foodSaturation: number;
  /** @core */
  game: Game;
  /** Daylight clock and world age in ticks. */
  time: Time;
  /** Whether rain is active in this world. */
  isRaining: boolean;
  /** null until observed */
  spawnPoint: Vec3 | null;
  /** Game data for this Minecraft version and world. */
  registry: Registry;
  /** null means unknown, not air @core */
  blockAt(position: Vec3, extraInfos?: boolean): Block | null;
  /** positions, nearest first @core */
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
  /** @core */
  waitForTicks(ticks: number): Promise<void>;
  /** how your body moves while nothing else moves it, kept until you change it: 'stand' (the default), 'wander', or 'follow' your player or the one named @core */
  setBehavior(behavior: 'stand' | 'wander' | 'follow', player?: string | { username?: string }): Promise<void>;
  /** text cross-section, radius default 8 @core */
  slice(plane: 'x' | 'y' | 'z' | { x: number } | { y: number } | { z: number }, options?: { radius?: number; around?: Vec3 }): string;
  /** render a JPEG into your Attachments folder and return its path; open it with your image-viewing tool. It shows the loaded world fully lit, creatures, items and other entities as labeled boxes their size, and signs labeled with their text @core */
  camera(options?: {
    from?: Vec3;          // camera position, default your eyes
    at?: Vec3;            // point it looks at, default where you look; looking straight down puts north at the top
    ortho?: number;       // orthographic, this many blocks across; default perspective
    cut?: boolean;        // hide everything between the camera and the plane through at, filling cut blocks with their map color: a floor plan from above, a section from the side
    fov?: number;         // vertical degrees, default 70
    width?: number;       // pixels, default 960
    height?: number;      // pixels, default 540
    entities?: boolean;   // false leaves out the entity boxes and their labels, for a clean look at a build; default true
    plan?: BuildTarget | Schematic | SchematicSource;   // draw a plan alone instead of the world, its lowest corner at 0,0,0 (a target's rotation and mirror apply; its origin doesn't). Without from it is shown whole, isometric from the southeast
  }): Promise<{ file: string; camera: { position: Vec3; direction: Vec3; up: Vec3; fov?: number; ortho?: number; width: number; height: number } }>;
  /** rejects with BugReportsOff, BugReportLimit or BugReportFailed @core */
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
  /** nearest match, or null @core */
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
  /** @core */
  dimension: string;
  /** your own game mode @core */
  gameMode: 'adventure' | 'survival' | 'survival_invulnerable' | 'creative';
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
