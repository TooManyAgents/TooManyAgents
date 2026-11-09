import type { Vec3 } from 'vec3';
import type { Block, ItemMatch, Entity } from './index.js';

export interface MovementAPI {
  /** rejects with MovementFailed, MovementStopped or MovementAlreadyRunning @core */
  moveTo(position: Vec3): Promise<void>;
  /** plan with your body's own pathfinder without moving; end is where the path stops, distance how far that is from goal @core */
  findPath(goal: Vec3): Promise<{ status: 'success' | 'partial' | 'noPath'; path: Vec3[]; end: Vec3; distance: number }>;
  /** go until the block (that face, kept clear of the body) is within reach and in view, or chase an entity until it's close enough to hit or use; flyers fly, creative takes off if it can't walk there @core */
  approach(target: Block | Vec3 | Entity, faceVector?: Vec3): Promise<void>;
  /** jump and place underfoot; resolves with the new position @core */
  pillarUp(height?: number, options?: { matching?: ItemMatch }): Promise<Vec3>;
  /** walk onto dropped items, nearest first, until count match @core */
  collect(options?: { matching?: ItemMatch; maxDistance?: number; count?: number; point?: Vec3 } | Entity | Entity[]): Promise<Gathered>;
  /** stops script movement and controls; keeps creative flight @core */
  stopMoving(): Promise<void>;
  /** @core */
  lookAt(point: Vec3, force?: boolean): Promise<void>;
  /** Ride a nearby entity. */
  mount(entity: Entity): void;
  /** Leave the current mount. */
  dismount(): void;
  /** radians */
  look(yaw: number, pitch: number, force?: boolean): Promise<void>;
  /** Queue a change to a movement control. */
  setControlState(control: Control, state: boolean): void;
  /** Read the last requested state of a control. */
  getControlState(control: Control): boolean;
  /** Release all held movement controls. */
  clearControlStates(): void;
  /** each in [-1, 1] */
  moveVehicle(left: number, forward: number): void;
  /** Start gliding with an elytra. */
  elytraFly(): Promise<void>;
}

export type Control = 'forward' | 'back' | 'left' | 'right' | 'jump' | 'sprint' | 'sneak';

export interface Gathered {
  /** net inventory gains @core */
  collected: { name: string; count: number }[];
  /** @core */
  missed: { name: string; count?: number; position: Vec3; reason: string }[];
}
