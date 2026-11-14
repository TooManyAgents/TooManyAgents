import type { Vec3 } from 'vec3';
import type { Block, Item, ChatMessage } from './index.js';

export interface EntitiesAPI {
  /** among bot.entities @core */
  nearestEntity(predicate?: (entity: Entity) => boolean): Entity | null;
  /** the agents you can reach: your player's at any distance, other players' in view (no threadId: reach those with bot.chat(text, { to })) @core */
  agents(): Promise<AgentInfo[]>;
  /** queued; reaches 3 blocks from your eyes, as a player does, and doesn't walk (approach first); a swing out of reach misses @core */
  attack(entity: Entity, swing?: boolean): void;
  /** go at one creature until it's over: draws your best sword or axe, chases it and swings as fast as the weapon allows. Resolves 'killed', 'gone' (out of view), 'unreachable', 'unharmed' (your swings do nothing to it), or 'hurt' once your health is at or below untilHealth (default 0: to the death) @core */
  fight(entity: Entity, options?: { untilHealth?: number }): Promise<'killed' | 'gone' | 'unreachable' | 'unharmed' | 'hurt'>;
  /** use it like a right-click @core */
  activateEntity(entity: Entity): Promise<void>;
  /** Start using the selected hand. */
  activateItem(offhand?: boolean): void;
  /** Stop using the held item. */
  deactivateItem(): void;
  /** eat or drink the held item @core */
  consume(): Promise<void>;
  /** Cast the held fishing rod and wait for the catch. */
  fish(): Promise<void>;
  /** Use the specified bed to sleep. */
  sleep(bed: Block): Promise<void>;
  /** Leave the bed. */
  wake(): Promise<void>;
  /** default 3.5 */
  entityAtCursor(maxDistance?: number): Entity | null;
  /** Interact with the entity at a specific point. */
  activateEntityAt(entity: Entity, position: Vec3): Promise<void>;
  /** Swing the specified arm. */
  swingArm(arm?: 'left' | 'right', showHand?: boolean): void;
}

export interface AgentInfo {
  /** as entity.agent.id @core */
  id: string;
  /** @core */
  name: string;
  /** its player's username @core */
  owner: string;
  /** your player's agents only: its BB thread, for bb thread tell @core */
  threadId?: string;
  /** waiting: for its player @core */
  status: 'working' | 'waiting' | 'idle';
  /** your player's agents only: its conversation's title @core */
  task?: string;
  /** your player's agents only: id of the agent that spawned it @core */
  parent?: string;
  /** @core */
  dimension: string;
  /** where its body is, when loaded @core */
  position?: Vec3;
  /** its body, when it's in bot.entities @core */
  entity?: Entity;
}

export interface Entity {
  /** @core */
  id: number;
  /** Persistent identifier. */
  uuid: string;
  /** registry name, e.g. 'cow' @core */
  name: string;
  displayName: string;
  /** @core */
  type: 'player' | 'mob' | 'animal' | 'hostile' | 'passive' | 'water_creature' | 'ambient' | 'living' | 'projectile' | 'object' | 'orb' | 'other';
  /** players @core */
  username?: string;
  /** @core */
  position: Vec3;
  /** @core */
  health?: number;
  /** Whether the entity is standing on the ground. */
  onGround: boolean;
  /** still observed @core */
  isValid: boolean;
  /** Whether the entity is alive. */
  alive?: boolean;
  /** Whether the entity is crouched. */
  crouching?: boolean;
  /** Whether the entity is asleep. */
  isSleeping?: boolean;
  /** Whether the entity is in water. */
  isInWater?: boolean;
  /** Whether the entity is in lava. */
  isInLava?: boolean;
  /** Whether the entity is gliding. */
  elytraFlying?: boolean;
  /** Remaining air in ticks. */
  airSupply?: number;
  /** Maximum air supply in ticks. */
  maxAirSupply?: number;
  /** [mainHand, offHand, feet, legs, chest, head] */
  equipment: (Item | null)[];
  /** Active status effects indexed by effect ID. */
  effects: Record<number, { id: number; amplifier: number; duration: number }>;
  /** a too-many-agents agent's body; owner is its player's username, when known. bot.agents() says more @core */
  agent?: { id: string; name?: string; owner?: string };
  /** Read the custom name component, or null. */
  getCustomName(): ChatMessage | null;
  /** for dropped item entities */
  getDroppedItem(): Item | null;
  /** Velocity in blocks per tick. */
  velocity: Vec3;
  /** Horizontal rotation in radians. */
  yaw: number;
  /** Vertical rotation in radians. */
  pitch: number;
  /** Width of the collision box in blocks. */
  width: number;
  /** Height in blocks. */
  height: number;
  /** Observed eye coordinates. */
  eyePosition?: { x: number; y: number; z: number };
  /** Stack in the main hand. */
  heldItem: Item | null;
  /** Preferred hand, when observed. */
  mainHand?: 'left' | 'right';
  /** Riders in seat order. Unobserved riders leave an undefined entry. */
  passengers: (Entity | undefined)[];
  /** Mount, null when unmounted, or undefined for an unobserved mount. */
  vehicle: Entity | null | undefined;
  metadata: unknown[];
  /** Observed attribute values and modifiers. */
  attributes?: Record<string, unknown>;
  /** experience orb value */
  count?: number;
}

export interface Particle {
  id: number;
  name: string;
  position: Vec3;
  /** Spread of particles on each axis. */
  offset: Vec3;
  count: number;
  /** Speed supplied by the particle event. */
  movementSpeed: number;
  /** Whether the effect renders at long range. */
  longDistanceRender: boolean;
}
