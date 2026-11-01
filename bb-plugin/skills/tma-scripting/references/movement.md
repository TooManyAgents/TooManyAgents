# Movement controls, vehicles and gliding

These add to the core interfaces in SKILL.md. `moveTo`, `approach` and `pillarUp` cover ordinary travel.

- `look(yaw, pitch)` uses radians (pitch -π/2 to π/2); `lookAt(point)` turns toward a world point.
- `setControlState(control, state)` holds forward, back, left, right, jump, sprint or sneak; `await bot.waitForTicks(n)` lets it act. There is no local physics. `stopMoving()` and `clearControlStates()` release them; don't start `moveTo` with controls held.
- `mount(entity)` and `dismount()` are queued. `moveVehicle(left, forward)` steers boats, saddled mounts and minecarts, each input in [-1, 1].
- `elytraFly()` starts gliding when eligible; `fireworkRocketDuration` is the remaining rocket boost.
- Creative flight is in [creative.md](creative.md).

<!-- api -->
```ts
interface Bot {
  // Movement
  mount(entity: Entity): void;   // Ride a nearby entity.
  dismount(): void;   // Leave the current mount.
  look(yaw: number, pitch: number, force?: boolean): Promise<void>;   // radians
  setControlState(control: Control, state: boolean): void;   // Queue a change to a movement control.
  getControlState(control: Control): boolean;   // Read the last requested state of a control.
  clearControlStates(): void;   // Release all held movement controls.
  moveVehicle(left: number, forward: number): void;   // each in [-1, 1]
  elytraFly(): Promise<void>;   // Start gliding with an elytra.
}

type Control = 'forward' | 'back' | 'left' | 'right' | 'jump' | 'sprint' | 'sneak';
```
<!-- /api -->
