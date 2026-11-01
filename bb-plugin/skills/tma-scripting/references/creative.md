# Creative mode

These add to the core interfaces in SKILL.md, and need the body in creative mode.

- `creative.startFlying()` and `stopFlying()` toggle flight. `await creative.flyTo(position)` flies in a straight line, collision checked, at up to 0.5 blocks per tick; it doesn't route around obstacles. A failed flight turns flight off, so the body falls. `stopMoving()` interrupts it but keeps hovering. Script end stops script-started flight.
- `await creative.setInventorySlot(slot, item)` writes slots 1-45; build items with `new Item(type, count)`. `clearInventory()` can fail partway (`completedSlots`).
- Commands need Creative + commands: chat starting with `/`, `setCommandBlock(position, command, { mode, trackOutput, conditional, alwaysActive })`, and `tabComplete(text)`.

<!-- api -->
```ts
interface Bot {
  // Creative
  creative: {   // Inventory and flight controls that require creative permission.
    startFlying(): void;   // Enable creative flight.
    stopFlying(): void;   // End creative flight.
    flyTo(position: Vec3): Promise<void>; // straight line, collision checked; no routing
    setInventorySlot(slot: number, item: Item | null, waitTimeout?: number): Promise<void>; // slots 1..45
    clearInventory(): Promise<void>;   // Remove all stacks from the player inventory.
  };
  setCommandBlock(position: Vec3, command: string, options?: { mode?: 0 | 1 | 2; trackOutput?: boolean; conditional?: boolean; alwaysActive?: boolean }): void;   // Update the command and settings on a command block.
}
```
<!-- /api -->
