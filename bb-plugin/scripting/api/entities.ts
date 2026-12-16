import type { Vec3 } from 'vec3';
import type { Block, Item, ChatMessage } from './index.js';

export interface EntitiesAPI {
  /** among bot.entities @core */
  nearestEntity(predicate?: (entity: Entity) => boolean): Entity | null;
  /** the agents you can reach: those spawned by the same player as you at any distance, other players' in view (no threadId: reach those with bot.chat(text, { to })) @core */
  agents(): Promise<AgentInfo[]>;
  /** queued; reaches 3 blocks from your eyes, as a player does, and doesn't walk (approach first); a swing out of reach misses @core */
  attack(entity: Entity, swing?: boolean): void;
  /** go at one creature until it's over: draws your best sword or axe, chases it and swings as fast as the weapon allows. Resolves 'killed', 'gone' (out of view), 'unreachable', 'unharmed' (your swings do nothing to it), or 'hurt' once your health is at or below untilHealth (default 0: to the death). Rejects with Unharmed for another agent on Peaceful, where one agent can't hurt another @core */
  fight(entity: Entity, options?: { untilHealth?: number }): Promise<'killed' | 'gone' | 'unreachable' | 'unharmed' | 'hurt'>;
  /** use it like a right-click @core */
  activateEntity(entity: Entity): Promise<void>;
  /** queued; uses the held item as a right-click does: throws it (snowball, splash potion) or starts using it (raise a shield, draw a bow) until deactivateItem */
  activateItem(offhand?: boolean): void;
  /** queued */
  deactivateItem(): void;
  /** eat or drink the held item @core */
  consume(): Promise<void>;
  /** cast the held rod; resolves once the catch is reeled in */
  fish(): Promise<void>;
  /** only at night or in a thunderstorm */
  sleep(bed: Block): Promise<void>;
  wake(): Promise<void>;
  /** nearest entity in your line of sight, default 3.5 blocks, null if a block is in the way; skips objects such as dropped items and boats */
  entityAtCursor(maxDistance?: number): Entity | null;
  /** right-click at a world point on the entity, e.g. an armor stand's slot */
  activateEntityAt(entity: Entity, position: Vec3): Promise<void>;
  /** queued; animation only */
  swingArm(arm?: 'left' | 'right', showHand?: boolean): void;
}

export interface AgentInfo {
  /** as entity.agent.id @core */
  id: string;
  /** @core */
  name: string;
  /** username of the player who spawned it @core */
  owner: string;
  /** only for agents spawned by the same player as you: its BB thread, for bb thread tell @core */
  threadId?: string;
  /** waiting: for the player who spawned it @core */
  status: 'working' | 'waiting' | 'idle';
  /** only for agents spawned by the same player as you: its conversation's title @core */
  task?: string;
  /** only for agents spawned by the same player as you: id of the agent that spawned it @core */
  parent?: string;
  /** @core */
  dimension: string;
  /** where it is, when loaded @core */
  position?: Vec3;
  /** its entity, when it's in bot.entities @core */
  entity?: Entity;
}

export interface Entity {
  /** @core */
  id: number;
  uuid: string;
  /** registry name, e.g. 'cow'; another agent's character has its mob's name and type too, so check agent before you hunt @core */
  name: string;
  /** an agent's character's is the agent's name */
  displayName: string;
  /** @core */
  type: 'player' | 'mob' | 'animal' | 'hostile' | 'passive' | 'water_creature' | 'ambient' | 'living' | 'projectile' | 'object' | 'orb' | 'other';
  /** players @core */
  username?: string;
  /** @core */
  position: Vec3;
  /** @core */
  health?: number;
  onGround: boolean;
  /** still observed @core */
  isValid: boolean;
  alive?: boolean;
  crouching?: boolean;
  isSleeping?: boolean;
  isInWater?: boolean;
  isInLava?: boolean;
  /** gliding with an elytra */
  elytraFlying?: boolean;
  /** ticks */
  airSupply?: number;
  /** ticks */
  maxAirSupply?: number;
  /** [mainHand, offHand, feet, legs, chest, head]; on 26.3 also body (a horse's or wolf's armour) and saddle */
  equipment: (Item | null)[];
  /** by effect id; name as in 'speed'; duration in ticks, amplifier 0 is level I */
  effects: Record<number, { id: number; name: string; amplifier: number; duration: number }>;
  /** a too-many-agents agent's character; owner is the username of the player who spawned it, when known. bot.agents() says more @core */
  agent?: { id: string; name?: string; owner?: string };
  getCustomName(): ChatMessage | null;
  /** for dropped item entities */
  getDroppedItem(): Item | null;
  /** blocks per tick */
  velocity: Vec3;
  /** radians, as in look */
  yaw: number;
  /** radians, as in look */
  pitch: number;
  width: number;
  height: number;
  eyePosition?: Vec3;
  heldItem: Item | null;
  mainHand?: 'left' | 'right';
  /** in seat order; undefined for a rider not in bot.entities */
  passengers: (Entity | undefined)[];
  /** null when not riding; undefined when the mount isn't in bot.entities */
  vehicle: Entity | null | undefined;
  metadata: unknown[];
  /** by name: { value (base), modifiers } */
  attributes?: Record<string, unknown>;
  /** experience orb value */
  count?: number;
}

export interface Particle {
  id: number;
  name: string;
  position: Vec3;
  /** spread on each axis */
  offset: Vec3;
  count: number;
  movementSpeed: number;
  longDistanceRender: boolean;
}
