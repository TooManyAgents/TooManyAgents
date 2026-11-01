import type { Vec3 } from 'vec3';
import type { Block, Item, ChatMessage } from './index.js';

export interface EntitiesAPI {
  /** Find the nearest observed entity matching the predicate. */
  nearestEntity(predicate?: (entity: Entity) => boolean): Entity | null;
  /** Attack an observed entity, optionally swinging the arm. */
  attack(entity: Entity, swing?: boolean): void;
  /** Use or interact with an entity. */
  activateEntity(entity: Entity): Promise<void>;
  /** Start using the selected hand. */
  activateItem(offhand?: boolean): void;
  /** Stop using the held item. */
  deactivateItem(): void;
  /** Use the held consumable until the action finishes. */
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

export interface Entity {
  /** Numeric identifier. */
  id: number;
  /** Persistent identifier. */
  uuid: string;
  /** registry name, e.g. 'cow' */
  name: string;
  /** Display name shown in game. */
  displayName: string;
  /** Type of this object. */
  type: 'player' | 'mob' | 'animal' | 'hostile' | 'passive' | 'water_creature' | 'ambient' | 'living' | 'projectile' | 'object' | 'orb' | 'other';
  /** players */
  username?: string;
  /** Position in world coordinates. */
  position: Vec3;
  /** Observed health. */
  health?: number;
  /** Whether the entity is standing on the ground. */
  onGround: boolean;
  /** still observed */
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
  /** another too-many-agents NPC */
  agent?: { id: string };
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
  /** Metadata associated with this value. */
  metadata: unknown[];
  /** Observed attribute values and modifiers. */
  attributes?: Record<string, unknown>;
  /** experience orb value */
  count?: number;
}

export interface Particle {
  /** Numeric identifier. */
  id: number;
  /** Registry or protocol name. */
  name: string;
  /** Position in world coordinates. */
  position: Vec3;
  /** Spread of particles on each axis. */
  offset: Vec3;
  /** Number of items or occurrences. */
  count: number;
  /** Speed supplied by the particle event. */
  movementSpeed: number;
  /** Whether the effect renders at long range. */
  longDistanceRender: boolean;
}
