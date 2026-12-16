# Entities, combat and items in hand

- A queued call the game refuses (`attack`, `activateItem`, `mount`, …) throws from your next `bot` call, `waitForTicks` included; `dismount()` while not riding does nothing.
- `fight` draws your best sword or axe, else fights with what you hold. `'unreachable'` means three failed approaches in a row, `'unharmed'` ten landed swings that did nothing. Then it's your call whether to eat, run or go on:

```js
for (let foe; foe = bot.nearestEntity(e => e.type === 'hostile' && !e.agent && e.position.distanceTo(bot.entity.position) < 16);) {
  if (await bot.fight(foe, { untilHealth: 8 }) !== 'killed') break;
}
```
- **Buckets** fill and pour along your look, within reach, as a player's right-click does; `approach` doesn't aim it. An empty bucket fills from a water or lava source block (`getProperties().level === 0`; flowing water can't be picked up), so look at a point of the source you can see, such as the middle of its surface: `await bot.lookAt(source.position.offset(0.5, 0.85, 0.5)); bot.activateItem()`. Its centre is often hidden by the rim of the hole it lies in. A full bucket pours into the cell in front of the block face you look at. A refused use says what your look met.
- What you tame belongs to the player who spawned you: it follows and defends them, not you. You can handle their pets as they do: sit or stand one with `activateEntity`, dye its collar, fit a wolf's armour.
- An untamed horse, donkey or mule is tamed by riding it: `mount` it again each time it throws you until it keeps you on. It steers only once tamed and saddled.
- An entity's state beyond position and health is in `metadata`: the values the game syncs, by index, `null` where still the default. An animal is a baby when `metadata[16]` is true. A wolf, cat or parrot's `metadata[17]` has 4 set when tame and 1 when sitting, with its owner's UUID at 18; a horse's `metadata[17]` has 2 set when tame and 4 when saddled. Love mode and exact age aren't synced: a player sees only the hearts.

<!-- api -->
```ts
interface Bot {
  // Entities and items in hand
  activateItem(offhand?: boolean): void;   // queued; uses the held item as a right-click does: throws it (snowball, splash potion) or starts using it (raise a shield, draw a bow) until deactivateItem
  deactivateItem(): void;   // queued
  fish(): Promise<void>;   // cast the held rod; resolves once the catch is reeled in
  sleep(bed: Block): Promise<void>;   // only at night or in a thunderstorm
  wake(): Promise<void>;
  entityAtCursor(maxDistance?: number): Entity | null;   // nearest entity in your line of sight, default 3.5 blocks, null if a block is in the way; skips objects such as dropped items and boats
  activateEntityAt(entity: Entity, position: Vec3): Promise<void>;   // right-click at a world point on the entity, e.g. an armor stand's slot
  swingArm(arm?: 'left' | 'right', showHand?: boolean): void;   // queued; animation only
}

interface Entity {
  uuid: string;
  displayName: string;   // an agent's character's is the agent's name
  onGround: boolean;
  alive?: boolean;
  crouching?: boolean;
  isSleeping?: boolean;
  isInWater?: boolean;
  isInLava?: boolean;
  elytraFlying?: boolean;   // gliding with an elytra
  airSupply?: number;   // ticks
  maxAirSupply?: number;   // ticks
  equipment: (Item | null)[];   // [mainHand, offHand, feet, legs, chest, head]; on 26.3 also body (a horse's or wolf's armour) and saddle
  effects: Record<number, { id: number; name: string; amplifier: number; duration: number }>;   // by effect id; name as in 'speed'; duration in ticks, amplifier 0 is level I
  getCustomName(): ChatMessage | null;
  getDroppedItem(): Item | null;   // for dropped item entities
  velocity: Vec3;   // blocks per tick
  yaw: number;   // radians, as in look
  pitch: number;   // radians, as in look
  width: number;
  height: number;
  eyePosition?: Vec3;
  heldItem: Item | null;
  mainHand?: 'left' | 'right';
  passengers: (Entity | undefined)[];   // in seat order; undefined for a rider not in bot.entities
  vehicle: Entity | null | undefined;   // null when not riding; undefined when the mount isn't in bot.entities
  metadata: unknown[];
  attributes?: Record<string, unknown>;   // by name: { value (base), modifiers }
  count?: number;   // experience orb value
}

interface Particle {
  id: number;
  name: string;
  position: Vec3;
  offset: Vec3;   // spread on each axis
  count: number;
  movementSpeed: number;
  longDistanceRender: boolean;
}
```
<!-- /api -->
