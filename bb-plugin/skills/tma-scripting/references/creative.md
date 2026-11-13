# Creative mode

These add to the core interfaces in SKILL.md, and need the body in creative mode.

- `creative.startFlying()` and `stopFlying()` toggle flight. `await creative.flyTo(position)` plans a route with room for your body's hitbox and flies it at a player's flight speed (about 11 blocks a second across, 7.5 up or down), within 128 blocks. While flying, `findPath` plans the same route without moving. A failed flight turns flight off, so the body falls. `stopMoving()` interrupts it but keeps hovering. Script end stops script-started flight.
- `await creative.setInventorySlot(slot, item)` writes slots 1-45; build items with `new Item(type, count)`. `clearInventory()` can fail partway (`completedSlots`).
- Commands need Creative + commands or Gamemaster: `await command(text)` runs one and returns its feedback (chat starting with `/` runs one too, without feedback), `setCommandBlock(position, command, { mode, trackOutput, conditional, alwaysActive })`, and `tabComplete(text)`. To build, `build` a plan instead; with commands it places it all at once.

<!-- api -->
```ts
interface Bot {
  // Creative
  creative: {   // Inventory and flight controls that require creative permission.
    startFlying(): void;   // Enable creative flight.
    stopFlying(): void;   // End creative flight.
    flyTo(position: Vec3): Promise<void>; // routes around obstacles for your hitbox; within 128 blocks
    setInventorySlot(slot: number, item: Item | null, waitTimeout?: number): Promise<void>; // slots 1..45
    clearInventory(): Promise<void>;   // Remove all stacks from the player inventory.
  };
  command(text: string): Promise<{ feedback: string[]; results: { success: boolean; result: number }[] }>;   // run a command, with or without the leading /; returns what it printed and its result values
  setCommandBlock(position: Vec3, command: string, options?: { mode?: 0 | 1 | 2; trackOutput?: boolean; conditional?: boolean; alwaysActive?: boolean }): void;   // Update the command and settings on a command block.
}
```
<!-- /api -->
