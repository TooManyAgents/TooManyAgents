import type { Vec3 } from 'vec3';
import type { Block, ItemMatch, Entity } from './index.js';

export interface MovementAPI {
  /** rejects with MovementFailed, MovementStopped or MovementAlreadyRunning @core */
  moveTo(position: Vec3): Promise<void>;
  /** plan with your mob's own pathfinder without moving; end is where the path stops, distance how far that is from goal @core */
  findPath(goal: Vec3): Promise<{ status: 'success' | 'partial' | 'noPath'; path: Vec3[]; end: Vec3; distance: number }>;
  /** go until the block (that face, kept clear of you) is within reach and in view, or chase an entity until it's close enough to hit or use; flyers fly, creative takes off if it can't walk there @core */
  approach(target: Block | Vec3 | Entity, faceVector?: Vec3): Promise<void>;
  /** jump and place underfoot; resolves with the new position @core */
  pillarUp(height?: number, options?: { matching?: ItemMatch }): Promise<Vec3>;
  /** walk onto dropped items, nearest first, until count match; leaves what you threw or dropped yourself, unless passed it. Arrows and tridents stuck in the ground aren't dropped items: walk onto one (moveTo its position) to take it back @core */
  collect(options?: { matching?: ItemMatch; maxDistance?: number; count?: number; point?: Vec3 } | Entity | Entity[]): Promise<Gathered>;
  /** stops script movement and controls; keeps creative flight @core */
  stopMoving(): Promise<void>;
  /** @core */
  lookAt(point: Vec3, force?: boolean): Promise<void>;
  /** queued; doesn't walk: approach first */
  mount(entity: Entity): void;
  /** queued */
  dismount(): void;
  /** radians: yaw 0 faces north (-z), π/2 west, π south; pitch π/2 straight up, -π/2 down */
  look(yaw: number, pitch: number, force?: boolean): Promise<void>;
  /** queued; held until released */
  setControlState(control: Control, state: boolean): void;
  getControlState(control: Control): boolean;
  clearControlStates(): void;
  /** queued; each -1 to 1, held until changed; (0, 0) stops */
  moveVehicle(left: number, forward: number): void;
  /** needs a working elytra worn and you airborne (not riding or in water); some mobs can't glide */
  elytraFly(): Promise<void>;
}

export type Control = 'forward' | 'back' | 'left' | 'right' | 'jump' | 'sprint' | 'sneak';

export interface Gathered {
  /** net inventory gains @core */
  collected: { name: string; count: number }[];
  /** @core */
  missed: { name: string; count?: number; position: Vec3; reason: string }[];
  /** said when collecting blocks left you below with no walk back up @core */
  note?: string;
}
