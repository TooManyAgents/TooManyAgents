# Movement controls, vehicles and gliding

`moveTo`, `approach` and `pillarUp` cover ordinary travel; creative flight is in [creative.md](creative.md).

- Controls have no local physics: hold one with `setControlState`, then `await bot.waitForTicks(n)` while you act on it. `stopMoving()` or `clearControlStates()` releases them. They act as a player's keys do: `forward` walks the way you face, so `lookAt` where you're going first; a wall stops you, and a full block up takes `jump`. Nothing fails when you don't move, so check your position after. While any control is held, `moveTo`, `approach`, `build`, `pillarUp` and `creative.flyTo` reject, so release first.
- `moveVehicle` steers a boat, a saddled mount you control, or a minecart.
- `fireworkRocketDuration` is the boost left from a rocket used while gliding.

<!-- api -->
```ts
interface Bot {
  // Movement
  mount(entity: Entity): void;   // queued; doesn't walk: approach first
  dismount(): void;   // queued
  look(yaw: number, pitch: number, force?: boolean): Promise<void>;   // radians: yaw 0 faces north (-z), π/2 west, π south; pitch π/2 straight up, -π/2 down
  setControlState(control: Control, state: boolean): void;   // queued; held until released
  getControlState(control: Control): boolean;
  clearControlStates(): void;
  moveVehicle(left: number, forward: number): void;   // queued; each -1 to 1, held until changed; (0, 0) stops
  elytraFly(): Promise<void>;   // needs a working elytra worn and you airborne (not riding or in water); some mobs can't glide
}

type Control = 'forward' | 'back' | 'left' | 'right' | 'jump' | 'sprint' | 'sneak';
```
<!-- /api -->
