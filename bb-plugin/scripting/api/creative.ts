import type { Vec3 } from 'vec3';
import type { Item } from './index.js';

export interface CreativeAPI {
  /** Inventory and flight controls that require creative permission. */
  creative: {
    /** Enable creative flight. */
    startFlying(): void;
    /** End creative flight. */
    stopFlying(): void;
    flyTo(position: Vec3): Promise<void>; // routes around obstacles for your hitbox; within 128 blocks
    setInventorySlot(slot: number, item: Item | null, waitTimeout?: number): Promise<void>; // slots 1..45
    /** Remove all stacks from the player inventory. */
    clearInventory(): Promise<void>;
  };
  /** run a command, with or without the leading /; returns what it printed and its result values */
  command(text: string): Promise<{ feedback: string[]; results: { success: boolean; result: number }[] }>;
  /** Update the command and settings on a command block. */
  setCommandBlock(position: Vec3, command: string, options?: { mode?: 0 | 1 | 2; trackOutput?: boolean; conditional?: boolean; alwaysActive?: boolean }): void;
}
