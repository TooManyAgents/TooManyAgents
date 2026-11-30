# Creative mode

Needs creative mode.

- `creative.flyTo` flies at a player's flight speed (about 11 blocks a second across, 7.5 up or down). While flying, `findPath` plans the same route without moving, and `moveTo` stops flying and walks from where you land; `approach` keeps flying. `stopMoving()` interrupts a flight and keeps hovering. Flight stays on when the script ends: you hover where it left you until a script calls `stopFlying()` or walks, or your behavior is follow or wander.
- Make items for `setInventorySlot` with `new Item('stone', 64)`.
- Commands need Creative + commands or Gamemaster. `command(text)` returns the feedback; `chat('/...')` runs one and returns nothing, and its feedback arrives as a 'system' message. To build, `build` a plan rather than running commands; with commands it places the whole plan at once.

<!-- api -->
```ts
interface Bot {
  // Creative
  creative: {   // creative mode only
    startFlying(): void;   // queued
    stopFlying(): void;   // queued; you fall
    flyTo(position: Vec3): Promise<void>;   // routes around obstacles for your hitbox, within 128 blocks: a target farther away is refused before you move; failing on the way turns flight off
    setInventorySlot(slot: number, item: Item | null, waitTimeout?: number): Promise<void>;   // inventory window slots 1-45 (hotbar 36-44, offhand 45); null empties it
    clearInventory(): Promise<void>;   // on failure, error.completedSlots says how many were cleared
  };
  command(text: string): Promise<{ feedback: string[]; results: { success: boolean; result: number }[] }>;   // run a command, with or without the leading /; returns what it printed and its result values
  setCommandBlock(position: Vec3, command: string, options?: { mode?: 0 | 1 | 2; trackOutput?: boolean; conditional?: boolean; alwaysActive?: boolean }): void;   // queued; edits a command block in reach. mode 0 chain, 1 repeating, 2 impulse (default)
}
```
<!-- /api -->
