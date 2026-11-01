import type { Vec3 } from 'vec3';
import type { Block, ItemMatch, Entity } from './index.js';

export interface MovementAPI {
  /** Navigate to the position. Rejects with MovementFailed, MovementStopped or MovementAlreadyRunning. */
  moveTo(position: Vec3): Promise<void>;
  /** walk until the block (that face, kept clear of the body) is within reach and in view */
  approach(block: Block | Vec3, faceVector?: Vec3): Promise<void>;
  /** jump and place underfoot; resolves with the new position */
  pillarUp(height?: number, options?: { matching?: ItemMatch }): Promise<Vec3>;
  /** Pick up matching dropped stacks. */
  collect(options?: { matching?: ItemMatch; maxDistance?: number; count?: number; point?: Vec3 } | Entity | Entity[]): Promise<Gathered>;
  /** stops script movement and controls; keeps creative flight */
  stopMoving(): Promise<void>;
  /** Turn toward a world position. */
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
  /** Net inventory gains by item name. */
  collected: { name: string; count: number }[];
  /** Targets left behind and the reason each was missed. */
  missed: { name: string; count?: number; position: Vec3; reason: string }[];
}
