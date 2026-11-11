# Entities, combat and items in hand

These add to the core interfaces in SKILL.md.

- `attack`, `activateItem`, `deactivateItem` and `swingArm` are queued: `await bot.waitForTicks(1)` before checking. Misuse emits an `error` event rather than throwing.
- `activateItem()` starts using the held item (shield, bow); `deactivateItem()` releases it. `consume()` eats or drinks until done.
- `activateEntityAt(entity, point)` interacts at a world-space point on the entity.
- `fight(entity)` draws your best sword or axe (else what you hold), chases the creature and swings as fast as the weapon recharges. It resolves `'killed'`, `'gone'` (out of view), `'unreachable'` (three failed approaches), `'unharmed'` (ten swings that did nothing) or `'hurt'` once your health is at or below `untilHealth`; what to do then, eat, run or go on, is yours:

```js
for (let foe; foe = bot.nearestEntity(e => e.type === 'hostile' && e.position.distanceTo(bot.entity.position) < 16);) {
  if (await bot.fight(foe, { untilHealth: 8 }) !== 'killed') break;
}
```
- What you tame belongs to your player: it follows, sits for and defends them, not you.
- `sleep(bed)` and `wake()`; sleeping needs night or a storm. `fish()` casts the held rod and resolves when the catch is reeled in.
- `entityAtCursor()` is the nearest entity in your line of sight, blocked by solid blocks.
- Entity fields are observations: `velocity` in blocks per tick, `yaw` and `pitch` in radians, `equipment` as [mainHand, offHand, feet, legs, chest, head], `effects` by effect id.

<!-- api -->
```ts
interface Bot {
  // Entities and items in hand
  activateItem(offhand?: boolean): void;   // Start using the selected hand.
  deactivateItem(): void;   // Stop using the held item.
  fish(): Promise<void>;   // Cast the held fishing rod and wait for the catch.
  sleep(bed: Block): Promise<void>;   // Use the specified bed to sleep.
  wake(): Promise<void>;   // Leave the bed.
  entityAtCursor(maxDistance?: number): Entity | null;   // default 3.5
  activateEntityAt(entity: Entity, position: Vec3): Promise<void>;   // Interact with the entity at a specific point.
  swingArm(arm?: 'left' | 'right', showHand?: boolean): void;   // Swing the specified arm.
}

interface Entity {
  uuid: string;   // Persistent identifier.
  displayName: string;
  onGround: boolean;   // Whether the entity is standing on the ground.
  alive?: boolean;   // Whether the entity is alive.
  crouching?: boolean;   // Whether the entity is crouched.
  isSleeping?: boolean;   // Whether the entity is asleep.
  isInWater?: boolean;   // Whether the entity is in water.
  isInLava?: boolean;   // Whether the entity is in lava.
  elytraFlying?: boolean;   // Whether the entity is gliding.
  airSupply?: number;   // Remaining air in ticks.
  maxAirSupply?: number;   // Maximum air supply in ticks.
  equipment: (Item | null)[];   // [mainHand, offHand, feet, legs, chest, head]
  effects: Record<number, { id: number; amplifier: number; duration: number }>;   // Active status effects indexed by effect ID.
  agent?: { id: string; owner?: string };   // a too-many-agents agent's body; owner is its player's username, when known
  getCustomName(): ChatMessage | null;   // Read the custom name component, or null.
  getDroppedItem(): Item | null;   // for dropped item entities
  velocity: Vec3;   // Velocity in blocks per tick.
  yaw: number;   // Horizontal rotation in radians.
  pitch: number;   // Vertical rotation in radians.
  width: number;   // Width of the collision box in blocks.
  height: number;   // Height in blocks.
  eyePosition?: { x: number; y: number; z: number };   // Observed eye coordinates.
  heldItem: Item | null;   // Stack in the main hand.
  mainHand?: 'left' | 'right';   // Preferred hand, when observed.
  passengers: (Entity | undefined)[];   // Riders in seat order. Unobserved riders leave an undefined entry.
  vehicle: Entity | null | undefined;   // Mount, null when unmounted, or undefined for an unobserved mount.
  metadata: unknown[];
  attributes?: Record<string, unknown>;   // Observed attribute values and modifiers.
  count?: number;   // experience orb value
}

interface Particle {
  id: number;
  name: string;
  position: Vec3;
  offset: Vec3;   // Spread of particles on each axis.
  count: number;
  movementSpeed: number;   // Speed supplied by the particle event.
  longDistanceRender: boolean;   // Whether the effect renders at long range.
}
```
<!-- /api -->
