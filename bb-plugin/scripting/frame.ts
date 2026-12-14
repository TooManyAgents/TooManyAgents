// Serialized observations from GameAccess.scriptSnapshot, after scripts.ts decodes item transport.
import type { Bot, Entity, ProjectBlock, Window } from './api/index.js';
import type { installColumns } from './columns.js';
import type { installInventory } from './inventory.js';
import type { installState } from './state.js';
import type { installBossBars } from './boss-bars.js';
import type { installScoreboards } from './scoreboard.js';
import type { installBlockEvents } from './block-events.js';
import type { createParticleClass } from './particle.js';
import type { ServerRecipe } from './recipes.js';

export type Point = { x: number; y: number; z: number };
export interface StackObservation {
  item: unknown;
  itemKey: string;
  count: number;
  slot?: number;
}
export interface MetadataFrame { values: unknown; nonDefaultKeys: number[] }
export interface EntityObservation extends Partial<Pick<Entity, 'width' | 'height' | 'onGround' | 'eyePosition' | 'alive' |
  'isInWater' | 'isInLava' | 'crouching' | 'elytraFlying' | 'health' | 'mainHand' | 'isSleeping' | 'airSupply' |
  'maxAirSupply' | 'attributes' | 'agent' | 'effects'>> {
  id: number; uuid: string; name: string; type: string;
  position: Point; velocity: Point; yaw: number; pitch: number;
  rawMetadata: MetadataFrame;
  equipment?: StackObservation[]; passengers?: number[]; vehicle?: number | null;
  experienceValue?: number; fireworkAttachedTo?: number; fireworkTicksRemaining?: number;
  // For a dropped item, the id of whoever threw it, when known.
  thrower?: number;
}
type Slotted = StackObservation & { slot: number; role?: string; inventorySlot?: number };
type Located<T> = Omit<T, 'pos'> & { pos: [number, number, number] };
type Menu = Parameters<ReturnType<typeof installInventory>['syncWindow']>[1];
type Hands = ReturnType<Parameters<typeof installInventory>[1]['snapshot']>['hands'];

export interface Frame {
  revision: number; completedActionSequence: number; session: string; tick: number;
  minY: number; height: number; dimension: string;
  body: EntityObservation & { mainHand: 'left' | 'right' };
  localPlayer: { name: string };   // the body's owner
  entities: EntityObservation[];
  players: { username: string; uuid: string; displayName: string }[];
  stationBlocks: { stations: Located<ReturnType<Bot['stations']>[number]>[]; projectBlocks: Located<ProjectBlock>[] };
  hands: Hands & { menu: Menu & { type: string; title?: string | null; titleNbt?: Exclude<Window['title'], string> | null; generation: number; carried: StackObservation; slots: Slotted[] };
    inventory: Slotted[]; selected: number; blockInteractionRange: number; mode: string; usingItem: boolean; food: number; foodSaturation: number;
    experience?: { level: number; progress: number; total: number }; tablist?: { header: string; footer: string } };
  worldState: Parameters<ReturnType<typeof installState>>[0]['worldState'] &
    { spawnPoint?: Point; difficulty?: string; hardcore?: boolean };
  entityEvents?: { name: string; entities: EntityObservation[]; subject: number; cause?: number }[];
  sounds?: { name: string; position: Point; volume: number; pitch: number }[];
  particles?: (Omit<Parameters<ReturnType<typeof createParticleClass>['fromNetwork']>[0], 'particle'> & { name: string })[];
  messages?: { kind: string; message: string; position: string; type: string; sender?: string; verified: boolean; fadeIn: number; stay: number; fadeOut: number }[];
  columnView: Parameters<ReturnType<typeof installColumns>['update']>[0];
  blockEvents: Parameters<ReturnType<typeof installBlockEvents>['update']>[0];
  scoreboard: Parameters<ReturnType<typeof installScoreboards>['update']>[0];
  bossBars: Parameters<ReturnType<typeof installBossBars>['update']>[0];
}

// A streamed frame: the sections equal to the previous frame's are named, and an unchanged entity is its id.
export type FrameChanges = Omit<Partial<Frame>, 'entities'> & { unchanged: (keyof Frame)[]; entities: (EntityObservation | number)[] };

export interface InitialFrame extends Frame {
  /** The game's Minecraft version, as the world said when it attached. */
  version: string;
  itemRegistries: { items: (string | null)[]; references: Record<string, string[]> };
  /** The server's crafting recipes when the script began. */
  recipes: ServerRecipe[];
  registryCodecs: unknown;
}
