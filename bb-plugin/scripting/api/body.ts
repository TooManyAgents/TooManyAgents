import type { Vec3 } from 'vec3';
import type { Bot, SearchBlock, Block, Entity, ChatMessage, BuildTarget, Schematic, SchematicSource } from './index.js';

export interface BodyAPI {
  /** loaded ones within 32 blocks */
  stations(): ({ id: string; agentId: string; pos: Vec3; dimension: string })[];
  /** loaded ones within 32 blocks */
  projectBlocks(): ProjectBlock[];
  /** set a BB project on a project block of the player who spawned you within 32 blocks; resolves once the world shows it */
  configureProjectBlock(pos: Vec3, settings: { projectId?: string }): Promise<ProjectBlock>;
  /** your character @core */
  entity: Entity;
  /** your character's name */
  username: string;
  /** username of the player who spawned you: the one you answer to, not others in players @core */
  owner: string;
  /** entities a player client would track, within the working distance (48 blocks by default); the nearest 128, by id @core */
  entities: Record<number, Entity>;
  usingHeldItem: boolean;
  /** null when not riding; undefined when the mount isn't in bot.entities */
  vehicle: Entity | null | undefined;
  experience: Experience;
  /** falls only in Adventure and Survival @core */
  health: number;
  /** 0-20; falls only in Adventure and Survival @core */
  food: number;
  /** used up before food falls */
  foodSaturation: number;
  /** @core */
  game: Game;
  time: Time;
  isRaining: boolean;
  /** the world's spawn; null until observed */
  spawnPoint: Vec3 | null;
  registry: Registry;
  /** null means unknown, not air: beyond your working distance (48 blocks by default) or not loaded @core */
  blockAt(position: Vec3, extraInfos?: boolean): Block | null;
  /** positions, nearest first @core */
  findBlocks(options: {
    matching: string | number | (string | number)[] | ((block: SearchBlock) => boolean);   // block names or ids
    /** true loads each match's blockEntity; a function filters with it loaded */
    useExtraInfo?: boolean | ((block: Block) => boolean);
    maxDistance?: number;            // default 16, at most 64
    count?: number;                  // default 1
    point?: Vec3;                    // default: your position
  }): Vec3[];
  /** first block (or first matching one) along entity's line of sight, default yours; maxDistance default 256; throws if the ray meets an unloaded cell first */
  blockAtCursor(maxDistance?: number, matcher?: (block: Block) => boolean, entity?: Entity): Block | null;
  /** clear line from your eyes to the block's center */
  canSeeBlock(block: Block): boolean;
  /** resolves once every chunk in your working distance has arrived; after you travel far they take a few ticks, and until then blockAt is null there and findBlocks misses some */
  waitForChunksToLoad(): Promise<void>;
  /** @core */
  waitForTicks(ticks: number): Promise<void>;
  /** how your character moves between turns (see Between turns); default 'stand'; 'follow' follows the player who spawned you @core */
  setBehavior(behavior: 'stand' | 'wander' | 'follow'): Promise<void>;
  /** what your character does by itself when a creature is after it and no script of yours is running (see Reflex): 'flee' runs, 'fight' hits back, 'none' stands there; default 'flee'; kept until you change it @core */
  setReflex(reflex: 'flee' | 'fight' | 'none'): Promise<void>;
  /** text cross-section, radius default 8 @core */
  slice(plane: 'x' | 'y' | 'z' | { x: number } | { y: number } | { z: number }, options?: { radius?: number; around?: Vec3 }): string;
  /** render a JPEG and return its path: open it with your image-viewing tool. Shows the loaded world fully lit, signs with their text. Entities (creatures, items, agents) aren't modeled: each is a solid flat-colored box its hitbox's size, labeled when there's room, so a plain colored box is an entity, not a block. Seen from elsewhere (from), you are the box labeled '<name> (you)' @core */
  camera(options?: {
    from?: Vec3;          // camera position, default your eyes
    at?: Vec3;            // point it looks at, default where you look; looking straight down puts north at the top
    ortho?: number;       // orthographic, this many blocks across; default perspective
    cut?: boolean;        // hide everything between the camera and the plane through at, filling cut blocks with their map color: a floor plan from above, a section from the side, a map under a roof (the Nether's, a cave's) with at below it
    fov?: number;         // vertical degrees, default 70
    width?: number;       // pixels, default 960
    height?: number;      // pixels, default 540
    entities?: boolean;   // false leaves out the entity boxes and their labels, except your own, for a clean look at a build; default true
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
  settings: { mainHand: 'left' | 'right' };
  /** queued */
  setSettings(options: { mainHand: 'left' | 'right' }): void;
  /** ticks of firework boost left while gliding */
  fireworkRocketDuration: number;
  /** 0-1 */
  rainState: number | null;
  /** 0-1 */
  thunderState: number | null;
  version: string;
  /** names by this world's numeric id, for ids found in item components, e.g. nativeRegistries['minecraft:enchantment'][id]; not the ids in registry */
  nativeRegistries: Record<string, string[]>;
  /** nearest match, or null @core */
  findBlock(options: Parameters<Bot['findBlocks']>[0]): Block | null;
  /** online players by username; entity is null when not in bot.entities */
  players: Record<string, { username: string; uuid: string; displayName: ChatMessage; entity: Entity | null }>;
}

export interface Experience {
  level?: number;
  /** total, not within the level */
  points?: number;
  /** 0-1 toward the next level */
  progress?: number;
}

export interface Game {
  /** @core */
  dimension: string;
  /** your own game mode @core */
  gameMode: 'adventure' | 'survival' | 'survival_invulnerable' | 'creative';
  difficulty?: string;
  hardcore?: boolean;
  /** lowest block Y */
  minY: number;
  /** blocks from minY to the build limit */
  height: number;
}

export interface Time {
  /** 0-23999; 0 is sunrise, 6000 noon, 18000 midnight */
  timeOfDay: number;
  /** timeOfDay below 13000 */
  isDay: boolean;
  day: number;
  /** 0-7, 0 is full moon */
  moonPhase: number;
  doDaylightCycle: boolean;
  /** world age in ticks */
  age: number;
  /** exact age; convert to a string before returning it */
  bigAge: bigint;
  /** exact daylight clock, all days; convert to a string before returning it */
  bigTime: bigint;
}

export interface Registry {
  blocksByName: Record<string, { id: number; name: string; displayName: string; boundingBox: string }>;
  itemsByName: Record<string, { id: number; name: string; displayName: string; stackSize: number }>;
  items: Record<number, { id: number; name: string; displayName: string; stackSize: number }>;
  attributesByName: Record<string, unknown>;
  biomesByName: Record<string, { id: number; name: string }>;
  /** by the id in entity.effects */
  effects: Record<number, { id: number; name: string }>;
  effectsByName: Record<string, { id: number; name: string }>;
  enchantmentsByName: Record<string, { id: number; name: string; maxLevel: number }>;
  entitiesByName: Record<string, { id: number; name: string; type: string }>;
  foodsByName: Record<string, unknown>;
  blockLoot: Record<string, unknown>;
  entityLoot: Record<string, unknown>;
  particles: Record<number, { id: number; name: string }>;
}

export interface ProjectBlock {
  pos: Vec3;
  dimension: string;
  /** '' when unconfigured or another player's */
  projectId: string;
  color: string;
}
